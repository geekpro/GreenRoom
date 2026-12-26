#import "Bridge.h"

#include <atomic>
#include <chrono>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <thread>

#include <libtorrent/add_torrent_params.hpp>
#include <libtorrent/alert_types.hpp>
#include <libtorrent/announce_entry.hpp>
#include <libtorrent/bdecode.hpp>
#include <libtorrent/bencode.hpp>
#include <libtorrent/create_torrent.hpp>
#include <libtorrent/error_code.hpp>
#include <libtorrent/fingerprint.hpp>
#include <libtorrent/hex.hpp>
#include <libtorrent/load_torrent.hpp>
#include <libtorrent/magnet_uri.hpp>
#include <libtorrent/peer_info.hpp>
#include <libtorrent/read_resume_data.hpp>
#include <libtorrent/session.hpp>
#include <libtorrent/session_params.hpp>
#include <libtorrent/session_stats.hpp>
#include <libtorrent/torrent_info.hpp>
#include <libtorrent/torrent_status.hpp>
#include <libtorrent/version.hpp>
#include <libtorrent/write_resume_data.hpp>

using namespace lt;

// MARK: - Helpers

static NSString *str(std::string const &s) {
    NSString *res = [[NSString alloc] initWithBytes:s.data() length:s.size() encoding:NSUTF8StringEncoding];
    // Names in torrents and messages of trackers can contain anything
    return res ?: ([[NSString alloc] initWithBytes:s.data() length:s.size() encoding:NSISOLatin1StringEncoding] ?: @"");
}

static NSString *str(char const *s) { return s ? str(std::string(s)) : @""; }

static NSString *hexHash(sha1_hash const &h) { return str(aux::to_hex(h)); }

static NSString *bestHash(info_hash_t const &h) { return hexHash(h.get_best()); }

static NSData *bytes(std::vector<char> const &v) { return [NSData dataWithBytes:v.data() length:v.size()]; }

static span<char const> view(NSData *data) { return {static_cast<char const *>(data.bytes), std::ptrdiff_t(data.length)}; }

static NSError *makeError(NSString *text, int code = 1) {
    return [NSError errorWithDomain:@"libtorrent" code:code userInfo:@{NSLocalizedDescriptionKey: text}];
}

static bool fail(NSError **error, error_code const &ec) {
    if (error) *error = makeError(str(ec.message()), ec.value());
    return false;
}

static bool fail(NSError **error, std::exception const &e) {
    if (error) *error = makeError(str(e.what()));
    return false;
}

static load_torrent_limits limits() {
    load_torrent_limits l;
    l.max_buffer_size = 32 * 1024 * 1024;
    return l;
}

static torrent_flags_t toLib(GRFlags flags) {
    torrent_flags_t f{};
    if (flags & GRFlagPaused) f |= torrent_flags::paused;
    if (flags & GRFlagAutoManaged) f |= torrent_flags::auto_managed;
    if (flags & GRFlagSequential) f |= torrent_flags::sequential_download;
    if (flags & GRFlagStopWhenReady) f |= torrent_flags::stop_when_ready;
    return f;
}

static GRFlags fromLib(torrent_flags_t f) {
    GRFlags flags = 0;
    if (f & torrent_flags::paused) flags |= GRFlagPaused;
    if (f & torrent_flags::auto_managed) flags |= GRFlagAutoManaged;
    if (f & torrent_flags::sequential_download) flags |= GRFlagSequential;
    if (f & torrent_flags::stop_when_ready) flags |= GRFlagStopWhenReady;
    return flags;
}

static void setRunFlags(add_torrent_params &p, GRFlags flags) {
    auto const all = torrent_flags::paused | torrent_flags::auto_managed
        | torrent_flags::sequential_download | torrent_flags::stop_when_ready;
    p.flags = (p.flags & ~all) | toLib(flags);
}

static NSArray<NSString *> *strings(std::vector<std::string> const &v) {
    auto res = [NSMutableArray<NSString *> arrayWithCapacity:v.size()];
    for (auto const &s : v) [res addObject:str(s)];
    return res;
}

// The name a torrent has in the app must stay the same for its whole life. The hash of the engine can
// change: a magnet link may name only one of the two hashes that a torrent has. So every torrent
// carries its name with it. These texts live as long as the app
static client_data_t tag(NSString *identifier) {
    static std::mutex lock;
    static std::set<std::string> names;
    std::lock_guard<std::mutex> l(lock);
    return client_data_t(const_cast<std::string *>(&*names.insert(identifier.UTF8String).first));
}

static NSString *tagOf(client_data_t data) {
    auto const *s = data.get<std::string>();
    return s ? str(*s) : @"";
}

static NSString *idOf(torrent_handle const &h) {
    if (!h.is_valid()) return @"";
    NSString *s = tagOf(h.userdata());
    return s.length ? s : bestHash(h.info_hashes());
}

// MARK: - Files and info

@implementation GRFile
- (instancetype)initWithPath:(NSString *)path size:(int64_t)size offset:(int64_t)offset pad:(BOOL)pad {
    if ((self = [super init])) { _path = path; _size = size; _offset = offset; _isPad = pad; }
    return self;
}
@end

@implementation GRInfo
- (instancetype)initWithInfo:(torrent_info const &)ti params:(add_torrent_params const *)p {
    if ((self = [super init])) {
        _name = str(ti.name());
        auto const hashes = ti.info_hashes();
        _hashString = bestHash(hashes);
        _hashV1 = hashes.has_v1() ? hexHash(hashes.v1) : nil;
        _hashV2 = hashes.has_v2() ? str(aux::to_hex(hashes.v2)) : nil;
        _totalSize = ti.total_size();
        _pieceLength = ti.piece_length();
        _numPieces = ti.num_pieces();
        auto const &fs = ti.layout();
        auto files = [NSMutableArray<GRFile *> arrayWithCapacity:NSUInteger(fs.num_files())];
        for (auto const i : fs.file_range()) {
            [files addObject:[[GRFile alloc] initWithPath:str(fs.file_path(i)) size:fs.file_size(i)
                                                  offset:fs.file_offset(i) pad:fs.pad_file_at(i)]];
        }
        _files = files;
        _comment = p ? str(p->comment) : @"";
        _creator = p ? str(p->created_by) : @"";
        _creationDate = p ? int64_t(p->creation_date) : 0;
        _trackers = p ? strings(p->trackers) : @[];
        _webSeeds = p ? strings(p->url_seeds) : @[];
        auto tiers = [NSMutableArray<NSNumber *> array];
        if (p) for (int t : p->tracker_tiers) [tiers addObject:@(t)];
        _trackerTiers = tiers;
    }
    return self;
}

+ (GRInfo *)infoWithTorrentData:(NSData *)data error:(NSError **)error {
    try {
        error_code ec;
        auto p = load_torrent_buffer(view(data), ec, limits());
        if (ec || !p.ti) { fail(error, ec); return nil; }
        return [[GRInfo alloc] initWithInfo:*p.ti params:&p];
    } catch (std::exception const &e) { fail(error, e); return nil; }
}
@end

@implementation GRMagnet
+ (GRMagnet *)magnetWithURI:(NSString *)uri error:(NSError **)error {
    try {
        error_code ec;
        auto p = parse_magnet_uri(uri.UTF8String, ec);
        if (ec) { fail(error, ec); return nil; }
        GRMagnet *m = [GRMagnet new];
        m->_hashString = bestHash(p.info_hashes);
        m->_hashV1 = p.info_hashes.has_v1() ? hexHash(p.info_hashes.v1) : nil;
        m->_name = str(p.name);
        m->_trackers = strings(p.trackers);
        m->_webSeeds = strings(p.url_seeds);
        return m;
    } catch (std::exception const &e) { fail(error, e); return nil; }
}
@end

// MARK: - Status, trackers, peers

@implementation GRStatus
- (instancetype)initWithStatus:(torrent_status const &)s {
    if ((self = [super init])) {
        _id = idOf(s.handle);
        _state = GRState(int(s.state));
        _flags = fromLib(s.flags);
        _isFinished = s.is_finished;
        _isSeeding = s.is_seeding;
        _hasMetadata = s.has_metadata;
        _progressPpm = s.progress_ppm;
        _totalDone = s.total_done;
        _totalWanted = s.total_wanted;
        _totalWantedDone = s.total_wanted_done;
        _totalPayloadDownload = s.total_payload_download;
        _allTimeUpload = s.all_time_upload;
        _allTimeDownload = s.all_time_download;
        _downloadRate = s.download_payload_rate;
        _uploadRate = s.upload_payload_rate;
        _numPeers = s.num_peers;
        _numSeeds = s.num_seeds;
        _numComplete = s.num_complete;
        _numIncomplete = s.num_incomplete;
        _listPeers = s.list_peers;
        _listSeeds = s.list_seeds;
        _connectCandidates = s.connect_candidates;
        _numPieces = s.num_pieces;
        _activeSeconds = s.active_duration.count();
        _seedingSeconds = s.seeding_duration.count();
    }
    return self;
}
@end

@implementation GRAnnounce
- (instancetype)initWith:(announce_infohash const &)a {
    if ((self = [super init])) {
        _updating = a.updating;
        _fails = a.fails;
        _message = str(a.message);
        _lastError = a.last_error ? str(a.last_error.message()) : @"";
    }
    return self;
}
@end

@implementation GRTracker
- (instancetype)initWith:(announce_entry const &)e {
    if ((self = [super init])) {
        _url = str(e.url);
        _tier = e.tier;
        _verified = e.verified;
        auto list = [NSMutableArray<GRAnnounce *> array];
        for (auto const &ep : e.endpoints) {
            [list addObject:[[GRAnnounce alloc] initWith:ep.info_hashes[protocol_version::V1]]];
            [list addObject:[[GRAnnounce alloc] initWith:ep.info_hashes[protocol_version::V2]]];
        }
        _announces = list;
    }
    return self;
}
@end

@implementation GRPeer
- (instancetype)initWith:(peer_info const &)p pieces:(typed_bitfield<piece_index_t> const &)ours {
    if ((self = [super init])) {
        auto const ep = p.remote_endpoint();
        _ip = str(ep.address().to_string());
        _port = ep.port();
        _client = str(p.client);
        _totalDownload = p.total_download;
        _totalUpload = p.total_upload;
        _downSpeed = p.down_speed;
        _upSpeed = p.up_speed;
        _progressPpm = p.progress_ppm;
        _isUtp = bool(p.flags & peer_info::utp_socket);
        _isWebSeed = p.connection_type == peer_info::web_seed || p.connection_type == peer_info::http_seed;
        _isConnected = !(p.flags & (peer_info::connecting | peer_info::handshake));
        _isEncrypted = bool(p.flags & (peer_info::rc4_encrypted | peer_info::ssl_socket));
        _isOutgoing = bool(p.flags & peer_info::outgoing_connection);
        int missing = 0, has = 0;
        for (auto const i : ours.range()) {
            if (ours[i]) continue;
            ++missing;
            if (i < p.pieces.end_index() && p.pieces[i]) ++has;
        }
        _relevance = missing ? double(has) / missing : 0;
    }
    return self;
}
@end

// MARK: - Resume data

@implementation GRResumeData {
    std::shared_ptr<add_torrent_params> _params;
}
- (instancetype)initWith:(add_torrent_params const &)p {
    if ((self = [super init])) _params = std::make_shared<add_torrent_params>(p);
    return self;
}
- (NSData *)data { return bytes(write_resume_data_buf(*_params)); }
- (NSData *)torrentFile {
    try {
        return _params->ti ? bytes(write_torrent_file_buf(*_params, write_flags::allow_missing_piece_layer)) : nil;
    } catch (std::exception const &) { return nil; }
}
+ (NSArray<NSString *> *)filePathsInData:(NSData *)data {
    try {
        error_code ec;
        auto const p = read_resume_data(view(data), ec, limits());
        if (ec || !p.ti) return nil;
        auto res = [NSMutableArray<NSString *> array];
        auto const &fs = p.ti->layout();
        for (auto const i : fs.file_range())
            if (!fs.pad_file_at(i)) [res addObject:str(fs.file_path(i, p.save_path))];
        return res;
    } catch (std::exception const &) { return nil; }
}
@end

// MARK: - Torrent

@implementation GRTorrent {
@public
    torrent_handle _h;
}
// A torrent can disappear at any moment. The engine then throws, which means the same as "nothing"
#define GUARD(body) try { body } catch (std::exception const &) {}

- (instancetype)initWithHandle:(torrent_handle const &)h id:(NSString *)identifier {
    if ((self = [super init])) { _h = h; _id = identifier; }
    return self;
}
- (BOOL)isValid { return _h.is_valid(); }
- (GRStatus *)status {
    GUARD(return [[GRStatus alloc] initWithStatus:_h.status(torrent_handle::query_accurate_download_counters)];)
    return [[GRStatus alloc] initWithStatus:torrent_status{}];
}
- (GRInfo *)info {
    GUARD(
        auto const ti = _h.torrent_file();
        if (!ti || !ti->is_valid()) return nil;
        auto const p = _h.get_resume_data();
        return [[GRInfo alloc] initWithInfo:*ti params:&p];
    )
    return nil;
}
- (NSString *)name { GUARD(return str(_h.status(torrent_handle::query_name).name);) return @""; }
- (NSString *)savePath { GUARD(return str(_h.status(torrent_handle::query_save_path).save_path);) return @""; }
- (GRFlags)flags { GUARD(return fromLib(_h.flags());) return 0; }
- (void)setFlags:(GRFlags)flags { GUARD(_h.set_flags(toLib(flags));) }
- (void)unsetFlags:(GRFlags)flags { GUARD(_h.unset_flags(toLib(flags));) }
- (void)pause { GUARD(_h.pause();) }
- (void)resume { GUARD(_h.resume();) }
- (BOOL)needsSaveResumeData {
    GUARD(return _h.need_save_resume_data(torrent_handle::only_if_modified);)
    return NO;
}
- (void)saveResumeData { GUARD(_h.save_resume_data(torrent_handle::save_info_dict);) }
- (void)forceRecheck { GUARD(_h.force_recheck();) }
- (int)queuePosition { GUARD(return static_cast<int>(_h.queue_position());) return -1; }
- (void)setQueuePosition:(int)position { GUARD(_h.queue_position_set(queue_position_t(position));) }
- (void)setMaxConnections:(int)count { GUARD(_h.set_max_connections(count);) }
- (void)setMaxUploads:(int)count { GUARD(_h.set_max_uploads(count);) }
- (NSArray<GRTracker *> *)trackers {
    auto res = [NSMutableArray<GRTracker *> array];
    GUARD(for (auto const &t : _h.trackers()) [res addObject:[[GRTracker alloc] initWith:t]];)
    return res;
}
- (void)addTracker:(NSString *)url tier:(int)tier {
    GUARD(
        announce_entry e(url.UTF8String);
        e.tier = std::uint8_t(std::min(tier, 255));
        e.fail_limit = 0;
        _h.add_tracker(e);
    )
}
- (void)replaceTrackers:(NSArray<NSString *> *)urls {
    GUARD(
        std::vector<announce_entry> list;
        for (NSString *url in urls) list.emplace_back(url.UTF8String);
        _h.replace_trackers(list);
    )
}
- (void)addWebSeed:(NSString *)url { GUARD(_h.add_url_seed(url.UTF8String);) }
- (void)announceToTracker:(int)index { GUARD(_h.force_reannounce(0, index);) }
- (void)announceToDHT { GUARD(_h.force_dht_announce();) }
- (NSArray<GRPeer *> *)peers {
    auto res = [NSMutableArray<GRPeer *> array];
    GUARD(
        std::vector<peer_info> v;
        _h.get_peer_info(v);
        auto const ours = _h.status(torrent_handle::query_pieces).pieces;
        for (auto const &p : v) {
            if (p.flags & peer_info::i2p_socket) continue;
            [res addObject:[[GRPeer alloc] initWith:p pieces:ours]];
        }
    )
    return res;
}
- (void)connectPeer:(NSString *)ip port:(int)port {
    GUARD(
        error_code ec;
        auto const a = make_address(ip.UTF8String, ec);
        if (!ec) _h.connect_peer(tcp::endpoint(a, std::uint16_t(port)), peer_info::tracker);
    )
}
- (NSArray<NSNumber *> *)pieceAvailability {
    auto res = [NSMutableArray<NSNumber *> array];
    GUARD(
        auto const ours = _h.status(torrent_handle::query_pieces).pieces;
        std::vector<int> count(std::size_t(ours.size()), 0);
        for (auto const i : ours.range()) if (ours[i]) ++count[std::size_t(static_cast<int>(i))];
        std::vector<peer_info> v;
        _h.get_peer_info(v);
        for (auto const &p : v)
            for (auto const i : p.pieces.range())
                if (p.pieces[i] && std::size_t(static_cast<int>(i)) < count.size()) ++count[std::size_t(static_cast<int>(i))];
        for (int c : count) [res addObject:@(c)];
    )
    return res;
}
- (NSArray<NSNumber *> *)fileProgress {
    auto res = [NSMutableArray<NSNumber *> array];
    GUARD(for (auto const b : _h.file_progress(torrent_handle::piece_granularity)) [res addObject:@(b)];)
    return res;
}
- (NSArray<NSNumber *> *)filePriorities {
    auto res = [NSMutableArray<NSNumber *> array];
    GUARD(for (auto const p : _h.get_file_priorities()) [res addObject:@(static_cast<std::uint8_t>(p))];)
    return res;
}
- (void)setFilePriorities:(NSArray<NSNumber *> *)list {
    GUARD(
        std::vector<download_priority_t> v;
        for (NSNumber *n in list) v.emplace_back(std::uint8_t(n.intValue));
        _h.prioritize_files(v);
    )
}
- (NSArray<NSNumber *> *)piecePriorities {
    auto res = [NSMutableArray<NSNumber *> array];
    GUARD(for (auto const p : _h.get_piece_priorities()) [res addObject:@(static_cast<std::uint8_t>(p))];)
    return res;
}
- (void)setPiecePriorities:(NSArray<NSNumber *> *)list {
    GUARD(
        std::vector<download_priority_t> v;
        for (NSNumber *n in list) v.emplace_back(std::uint8_t(n.intValue));
        _h.prioritize_pieces(v);
    )
}
- (void)moveStorageTo:(NSString *)path {
    GUARD(_h.move_storage(path.fileSystemRepresentation, move_flags_t::always_replace_files);)
}
@end

// MARK: - Events

@implementation GREvent
- (instancetype)initWithType:(GREventType)type {
    if ((self = [super init])) {
        _type = type;
        _id = @"";
        _errorMessage = @"";
        _fileName = @"";
        _operation = @"";
        _statuses = @[];
    }
    return self;
}
- (void)setError:(error_code const &)ec {
    _errorCode = ec.value();
    _errorMessage = ec ? str(ec.message()) : @"";
    _isFileSizeMismatch = ec == error_code(errors::mismatching_file_size, libtorrent_category());
}

+ (GREvent *)eventWithAlert:(alert const *)a {
    static int const sentIdx = find_metric_idx("net.sent_bytes");
    static int const payloadIdx = find_metric_idx("net.sent_payload_bytes");
    static int const receivedIdx = find_metric_idx("net.recv_bytes");
    static int const nodesIdx = find_metric_idx("dht.dht_nodes");
    GREvent *e = nil;
    auto make = [&](GREventType t) { return e = [[GREvent alloc] initWithType:t]; };

    switch (a->type()) {
        case add_torrent_alert::alert_type: {
            auto const *x = static_cast<add_torrent_alert const *>(a);
            make(GREventTorrentAdded);
            e->_id = tagOf(x->params.userdata);
            if (x->error) [e setError:x->error];
            else e->_torrent = [[GRTorrent alloc] initWithHandle:x->handle id:e->_id];
            return e;
        }
        case torrent_removed_alert::alert_type: {
            auto const *x = static_cast<torrent_removed_alert const *>(a);
            make(GREventRemoved);
            e->_id = tagOf(x->userdata);
            return e;
        }
        case state_changed_alert::alert_type: {
            auto const *x = static_cast<state_changed_alert const *>(a);
            make(GREventStateChanged);
            e->_state = GRState(int(x->state));
            e->_previousState = GRState(int(x->prev_state));
            break;
        }
        case torrent_finished_alert::alert_type: make(GREventFinished); break;
        case torrent_paused_alert::alert_type: make(GREventPaused); break;
        case torrent_resumed_alert::alert_type: make(GREventResumed); break;
        case torrent_checked_alert::alert_type: make(GREventChecked); break;
        case storage_moved_alert::alert_type: make(GREventStorageMoved); break;
        case piece_finished_alert::alert_type: make(GREventPieceFinished); break;
        case metadata_received_alert::alert_type: make(GREventMetadataReceived); break;
        case save_resume_data_alert::alert_type:
            make(GREventResumeData);
            e->_resumeData = [[GRResumeData alloc] initWith:static_cast<save_resume_data_alert const *>(a)->params];
            break;
        case save_resume_data_failed_alert::alert_type:
            make(GREventResumeDataFailed);
            [e setError:static_cast<save_resume_data_failed_alert const *>(a)->error];
            break;
        case storage_moved_failed_alert::alert_type: {
            auto const *x = static_cast<storage_moved_failed_alert const *>(a);
            make(GREventStorageMoveFailed);
            [e setError:x->error];
            e->_fileName = str(x->file_path());
            break;
        }
        case metadata_failed_alert::alert_type:
            make(GREventMetadataFailed);
            [e setError:static_cast<metadata_failed_alert const *>(a)->error];
            break;
        case torrent_error_alert::alert_type: {
            auto const *x = static_cast<torrent_error_alert const *>(a);
            make(GREventTorrentError);
            [e setError:x->error];
            e->_fileName = str(x->filename());
            break;
        }
        case file_error_alert::alert_type: {
            auto const *x = static_cast<file_error_alert const *>(a);
            make(GREventFileError);
            [e setError:x->error];
            e->_fileName = str(x->filename());
            e->_operation = str(operation_name(x->op));
            break;
        }
        case fastresume_rejected_alert::alert_type:
            make(GREventResumeRejected);
            [e setError:static_cast<fastresume_rejected_alert const *>(a)->error];
            break;
        case state_update_alert::alert_type: {
            make(GREventStateUpdate);
            auto list = [NSMutableArray<GRStatus *> array];
            for (auto const &s : static_cast<state_update_alert const *>(a)->status)
                [list addObject:[[GRStatus alloc] initWithStatus:s]];
            e->_statuses = list;
            return e;
        }
        case session_stats_alert::alert_type: {
            auto const c = static_cast<session_stats_alert const *>(a)->counters();
            make(GREventStats);
            e->_sentBytes = c[sentIdx];
            e->_sentPayloadBytes = c[payloadIdx];
            e->_receivedBytes = c[receivedIdx];
            e->_dhtNodes = c[nodesIdx];
            return e;
        }
        case listen_succeeded_alert::alert_type: {
            auto const *x = static_cast<listen_succeeded_alert const *>(a);
            if (x->socket_type != socket_type_t::tcp && x->socket_type != socket_type_t::utp) return nil;
            make(GREventListenSucceeded);
            e->_port = x->port;
            return e;
        }
        case listen_failed_alert::alert_type: {
            auto const *x = static_cast<listen_failed_alert const *>(a);
            make(GREventListenFailed);
            [e setError:x->error];
            e->_port = x->port;
            return e;
        }
        case session_error_alert::alert_type:
            make(GREventSessionError);
            [e setError:static_cast<session_error_alert const *>(a)->error];
            return e;
        case portmap_error_alert::alert_type:
            make(GREventPortMapError);
            [e setError:static_cast<portmap_error_alert const *>(a)->error];
            return e;
        default:
            return nil;
    }
    e->_id = idOf(static_cast<torrent_alert const *>(a)->handle);
    return e;
}
@end

// MARK: - Session

@implementation GRSession {
    std::unique_ptr<session> _s;
    std::thread _events;
    std::atomic<bool> _stopping;
    void (^_handler)(GREvent *);
}

+ (NSString *)libraryVersion { return str(lt::version()); }

+ (NSString *)fingerprint:(NSString *)letters major:(int)major minor:(int)minor tiny:(int)tiny {
    return str(generate_fingerprint(letters.UTF8String, major, minor, tiny, 0));
}

+ (BOOL)isKnownSetting:(NSString *)name { return setting_by_name(name.UTF8String) >= 0; }

static settings_pack toPack(NSDictionary<NSString *, id> *settings) {
    settings_pack pack;
    for (NSString *name in settings) {
        int const s = setting_by_name(name.UTF8String);
        id const value = settings[name];
        if (s < 0) { NSLog(@"GreenRoom: unknown engine setting %@", name); continue; }
        switch (s & settings_pack::type_mask) {
            case settings_pack::string_type_base: pack.set_str(s, [value UTF8String]); break;
            case settings_pack::int_type_base: pack.set_int(s, [value intValue]); break;
            case settings_pack::bool_type_base: pack.set_bool(s, [value boolValue]); break;
        }
    }
    return pack;
}

- (instancetype)initWithSettings:(NSDictionary<NSString *, id> *)settings
                        dhtState:(NSData *)state
                         handler:(void (^)(GREvent *))handler {
    if (!(self = [super init])) return nil;
    _handler = [handler copy];
    session_params params;
    if (state) {
        try { params = read_session_params(view(state), session_handle::save_dht_state); }
        catch (std::exception const &e) { NSLog(@"GreenRoom: unable to read the engine state: %s", e.what()); }
    }
    auto pack = toPack(settings);
    // Only what is used. The rest would be made and thrown away many times per second
    pack.set_int(settings_pack::alert_mask, alert_category_t(alert_category::error | alert_category::status
        | alert_category::storage | alert_category::piece_progress | alert_category::port_mapping));
    params.settings = pack;
    _s = std::make_unique<session>(std::move(params));

    __unsafe_unretained GRSession *me = self;   // The thread is joined before the object goes away
    _events = std::thread([me] {
        pthread_setname_np("EngineEvents");
        auto lastStats = std::chrono::steady_clock::now();
        std::vector<alert *> alerts;
        while (!me->_stopping) {
            me->_s->wait_for_alert(std::chrono::milliseconds(500));
            @autoreleasepool {
                me->_s->pop_alerts(&alerts);
                for (auto const *a : alerts) {
                    GREvent *e = [GREvent eventWithAlert:a];
                    if (e) me->_handler(e);
                }
            }
            auto const now = std::chrono::steady_clock::now();
            if (now - lastStats >= std::chrono::seconds(1)) {
                lastStats = now;
                me->_s->post_session_stats();
            }
        }
    });
    return self;
}

- (void)dealloc { [self stopWithTimeout:0]; }

- (void)applySettings:(NSDictionary<NSString *, id> *)settings { if (_s) _s->apply_settings(toPack(settings)); }

- (NSData *)dhtState {
    if (!_s) return [NSData data];
    return bytes(write_session_params_buf(_s->session_state(session_handle::save_dht_state), session_handle::save_dht_state));
}

- (void)requestStatusUpdates { if (_s) _s->post_torrent_updates(torrent_handle::query_accurate_download_counters); }

- (void)reopenNetworkSockets { if (_s) _s->reopen_network_sockets(); }

- (void)limitLocalPeers {
    if (!_s) return;
    ip_filter all;
    all.add_rule(make_address("0.0.0.0"), make_address("255.255.255.255"), 1u << static_cast<std::uint32_t>(session::global_peer_class_id));
    all.add_rule(make_address("::"), make_address("ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff"), 1u << static_cast<std::uint32_t>(session::global_peer_class_id));
    _s->set_peer_class_filter(all);
}

- (GRTorrent *)findTorrent:(NSString *)hash {
    sha1_hash h;
    if (!_s || hash.length != 40 || !aux::from_hex({hash.UTF8String, 40}, h.data())) return nil;
    auto const th = _s->find_torrent(h);
    return th.is_valid() ? [[GRTorrent alloc] initWithHandle:th id:idOf(th)] : nil;
}

- (BOOL)addTorrentData:(NSData *)data id:(NSString *)identifier savePath:(NSString *)savePath
        filePriorities:(NSArray<NSNumber *> *)priorities flags:(GRFlags)flags error:(NSError **)error {
    try {
        error_code ec;
        auto p = load_torrent_buffer(view(data), ec, limits());
        if (ec) return fail(error, ec);
        p.save_path = savePath.fileSystemRepresentation;
        for (NSNumber *n in priorities) p.file_priorities.emplace_back(std::uint8_t(n.intValue));
        setRunFlags(p, flags);
        p.flags |= torrent_flags::need_save_resume;
        p.userdata = tag(identifier);
        _s->async_add_torrent(std::move(p));
        return YES;
    } catch (std::exception const &e) { return fail(error, e); }
}

- (BOOL)addMagnet:(NSString *)uri id:(NSString *)identifier savePath:(NSString *)savePath
            flags:(GRFlags)flags error:(NSError **)error {
    try {
        error_code ec;
        auto p = parse_magnet_uri(uri.UTF8String, ec);
        if (ec) return fail(error, ec);
        p.save_path = savePath.fileSystemRepresentation;
        if (p.name.empty()) p.name = identifier.UTF8String;
        setRunFlags(p, flags);
        p.userdata = tag(identifier);
        _s->async_add_torrent(std::move(p));
        return YES;
    } catch (std::exception const &e) { return fail(error, e); }
}

- (BOOL)addResumeData:(NSData *)data id:(NSString *)identifier flags:(GRFlags)flags error:(NSError **)error {
    try {
        error_code ec;
        auto p = read_resume_data(view(data), ec, limits());
        if (ec) return fail(error, ec);
        auto const sequential = p.flags & torrent_flags::sequential_download;
        setRunFlags(p, flags);
        p.flags |= sequential;
        p.flags &= ~torrent_flags::need_save_resume;
        p.userdata = tag(identifier);
        _s->async_add_torrent(std::move(p));
        return YES;
    } catch (std::exception const &e) { return fail(error, e); }
}

- (void)removeTorrent:(GRTorrent *)torrent deleteFiles:(BOOL)deleteFiles {
    GUARD(if (_s && torrent->_h.is_valid())
        _s->remove_torrent(torrent->_h, deleteFiles ? session_handle::delete_files : session_handle::delete_partfile);)
}

- (void)stopWithTimeout:(NSTimeInterval)seconds {
    if (!_s) return;
    _stopping = true;
    if (_events.joinable()) _events.join();
    auto *proxy = new session_proxy(_s->abort());
    _s.reset();
    dispatch_semaphore_t done = dispatch_semaphore_create(0);
    dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{
        delete proxy;   // Returns when the trackers have answered
        dispatch_semaphore_signal(done);
    });
    dispatch_semaphore_wait(done, dispatch_time(DISPATCH_TIME_NOW, int64_t(seconds * NSEC_PER_SEC)));
}
@end

// MARK: - Creating torrents

@implementation GRTorrentBuilder
- (instancetype)init {
    if ((self = [super init])) {
        _path = @""; _comment = @""; _creator = @""; _trackers = @[]; _webSeeds = @[];
    }
    return self;
}

- (NSData *)buildWithError:(NSError **)error {
    try {
        create_flags_t flags{};
        if (_version == GRTorrentVersionV1) flags |= create_torrent::v1_only;
        if (_version == GRTorrentVersionV2) flags |= create_torrent::v2_only;
        std::string const path = _path.fileSystemRepresentation;
        BOOL (^accept)(NSString *) = _accept;
        auto files = list_files(path, [accept](std::string const &f) { return !accept || accept(str(f)); }, flags);
        std::int64_t total = 0;
        for (auto const &f : files) total += f.size;
        if (total == 0) {
            if (error) *error = makeError(@"content total size can't be 0");
            return nil;
        }
        create_torrent t(std::move(files), _pieceSize, flags);
        settings_pack settings;
        settings.set_int(settings_pack::hashing_threads, 4);
        error_code ec;
        void (^progress)(int, int) = _progress;
        int const count = t.num_pieces();
        auto const parent = path.substr(0, path.find_last_of('/'));
        set_piece_hashes(t, parent.empty() ? "/" : parent, settings,
            [progress, count](piece_index_t i) { if (progress) progress(static_cast<int>(i), count); }, ec);
        if (ec) { fail(error, ec); return nil; }
        if (_comment.length) t.set_comment(_comment.UTF8String);
        if (_creator.length) t.set_creator(_creator.UTF8String);
        for (NSString *url in _webSeeds) t.add_url_seed(url.UTF8String);
        int tier = 0;
        for (NSString *url in _trackers) t.add_tracker(url.UTF8String, tier++);
        t.set_priv(_isPrivate);
        return bytes(t.generate_buf());
    } catch (std::exception const &e) { fail(error, e); return nil; }
}
@end
