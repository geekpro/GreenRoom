// The only part of GreenRoom for Windows that knows libtorrent. It hands plain copies to the C# side,
// packed into one block of bytes each. All rules are in C#, in Sources/Engine.
//
// Whatever starts with "gr_" is called from Sources/Engine/Bridge.cs, which reads the blocks in the same
// order in which they are written here. Texts are UTF-8, numbers little endian.

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <future>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <thread>
#include <vector>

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

#define WIN32_LEAN_AND_MEAN
#include <windows.h>

using namespace lt;

#define API extern "C" __declspec(dllexport)

// A torrent can disappear at any moment. The engine then throws, which means the same as "nothing"
#define GUARD(...) try { __VA_ARGS__ } catch (...) {}

// ---- Blocks of bytes ------------------------------------------------------------------------------

struct Writer {
    std::vector<char> v = std::vector<char>(4);
    void raw(void const *p, std::size_t n) { auto const *c = static_cast<char const *>(p); v.insert(v.end(), c, c + n); }
    void i32(std::int64_t x) { auto const n = std::int32_t(x); raw(&n, 4); }
    void i64(std::int64_t x) { raw(&x, 8); }
    void f64(double x) { raw(&x, 8); }
    void flag(bool x) { v.push_back(x ? 1 : 0); }
    void str(std::string const &s) { i32(std::int64_t(s.size())); raw(s.data(), s.size()); }
    void str(char const *s) { str(std::string(s ? s : "")); }
    void bytes(std::vector<char> const &b) { i32(std::int64_t(b.size())); raw(b.data(), b.size()); }
    void strs(std::vector<std::string> const &l) { i32(std::int64_t(l.size())); for (auto const &s : l) str(s); }
    // Freed by the C# side with gr_free
    char *done() {
        auto const n = std::int32_t(v.size() - 4);
        std::memcpy(v.data(), &n, 4);
        auto *p = static_cast<char *>(std::malloc(v.size()));
        if (p) std::memcpy(p, v.data(), v.size());
        return p;
    }
};

API void gr_free(char *p) { std::free(p); }

// Results that can fail: first a yes or no, after a no the code and the text of the error
static char *failure(std::string const &text, int code = 1) { Writer w; w.flag(false); w.i32(code); w.str(text); return w.done(); }
static char *failure(error_code const &ec) { return failure(ec.message(), ec.value()); }
static char *success() { Writer w; w.flag(true); return w.done(); }

#define TRY(...) try { __VA_ARGS__ } catch (std::exception const &e) { return failure(e.what()); } catch (...) { return failure("Unknown error"); }

// ---- Helpers --------------------------------------------------------------------------------------

static std::string hexHash(sha1_hash const &h) { return aux::to_hex(h); }
static std::string bestHash(info_hash_t const &h) { return hexHash(h.get_best()); }

static load_torrent_limits limits() {
    load_torrent_limits l;
    l.max_buffer_size = 32 * 1024 * 1024;
    return l;
}

enum { Paused = 1, AutoManaged = 2, Sequential = 4, StopWhenReady = 8 };

static torrent_flags_t toLib(int flags) {
    torrent_flags_t f{};
    if (flags & Paused) f |= torrent_flags::paused;
    if (flags & AutoManaged) f |= torrent_flags::auto_managed;
    if (flags & Sequential) f |= torrent_flags::sequential_download;
    if (flags & StopWhenReady) f |= torrent_flags::stop_when_ready;
    return f;
}

static int fromLib(torrent_flags_t f) {
    int flags = 0;
    if (f & torrent_flags::paused) flags |= Paused;
    if (f & torrent_flags::auto_managed) flags |= AutoManaged;
    if (f & torrent_flags::sequential_download) flags |= Sequential;
    if (f & torrent_flags::stop_when_ready) flags |= StopWhenReady;
    return flags;
}

static void setRunFlags(add_torrent_params &p, int flags) {
    auto const all = torrent_flags::paused | torrent_flags::auto_managed
        | torrent_flags::sequential_download | torrent_flags::stop_when_ready;
    p.flags = (p.flags & ~all) | toLib(flags);
}

// The name a torrent has in the app must stay the same for its whole life. The hash of the engine can
// change: a magnet link may name only one of the two hashes that a torrent has. So every torrent
// carries its name with it. These texts live as long as the app
static client_data_t tag(char const *identifier) {
    static std::mutex lock;
    static std::set<std::string> names;
    std::lock_guard<std::mutex> l(lock);
    return client_data_t(const_cast<std::string *>(&*names.insert(identifier).first));
}

static std::string tagOf(client_data_t data) {
    auto const *s = data.get<std::string>();
    return s ? *s : std::string();
}

static std::string idOf(torrent_handle const &h) {
    if (!h.is_valid()) return {};
    auto const s = tagOf(h.userdata());
    return s.empty() ? bestHash(h.info_hashes()) : s;
}

// ---- What is written into the blocks --------------------------------------------------------------

static void put(Writer &w, torrent_info const &ti, add_torrent_params const *p) {
    auto const hashes = ti.info_hashes();
    w.str(ti.name());
    w.str(bestHash(hashes));
    w.str(hashes.has_v1() ? hexHash(hashes.v1) : std::string());
    w.str(hashes.has_v2() ? aux::to_hex(hashes.v2) : std::string());
    w.i64(ti.total_size());
    w.i32(ti.piece_length());
    w.i32(ti.num_pieces());
    auto const &fs = ti.layout();
    w.i32(fs.num_files());
    for (auto const i : fs.file_range()) {
        w.str(fs.file_path(i));
        w.i64(fs.file_size(i));
        w.i64(fs.file_offset(i));
        w.flag(fs.pad_file_at(i));
    }
    w.str(p ? p->comment : std::string());
    w.str(p ? p->created_by : std::string());
    w.i64(p ? std::int64_t(p->creation_date) : 0);
    w.strs(p ? p->trackers : std::vector<std::string>());
    w.strs(p ? p->url_seeds : std::vector<std::string>());
    w.i32(p ? std::int64_t(p->tracker_tiers.size()) : 0);
    if (p) for (int t : p->tracker_tiers) w.i32(t);
}

static void put(Writer &w, torrent_status const &s) {
    w.str(idOf(s.handle));
    w.i32(int(s.state));
    w.i32(fromLib(s.flags));
    w.flag(s.is_finished);
    w.flag(s.is_seeding);
    w.flag(s.has_metadata);
    w.i32(s.progress_ppm);
    w.i64(s.total_done);
    w.i64(s.total_wanted);
    w.i64(s.total_wanted_done);
    w.i64(s.total_payload_download);
    w.i64(s.all_time_upload);
    w.i64(s.all_time_download);
    w.i32(s.download_payload_rate);
    w.i32(s.upload_payload_rate);
    w.i32(s.num_peers);
    w.i32(s.num_seeds);
    w.i32(s.num_complete);
    w.i32(s.num_incomplete);
    w.i32(s.list_peers);
    w.i32(s.list_seeds);
    w.i32(s.connect_candidates);
    w.i32(s.num_pieces);
    w.i64(s.active_duration.count());
    w.i64(s.seeding_duration.count());
}

static void put(Writer &w, announce_infohash const &a) {
    w.flag(a.updating);
    w.i32(a.fails);
    w.str(a.message);
    w.str(a.last_error ? a.last_error.message() : std::string());
}

static void put(Writer &w, announce_entry const &e) {
    w.str(e.url);
    w.i32(e.tier);
    w.flag(e.verified);
    w.i32(std::int64_t(e.endpoints.size() * 2));
    for (auto const &ep : e.endpoints) {
        put(w, ep.info_hashes[protocol_version::V1]);
        put(w, ep.info_hashes[protocol_version::V2]);
    }
}

static void put(Writer &w, peer_info const &p, typed_bitfield<piece_index_t> const &ours) {
    auto const ep = p.remote_endpoint();
    w.str(ep.address().to_string());
    w.i32(ep.port());
    w.str(p.client);
    w.i64(p.total_download);
    w.i64(p.total_upload);
    w.i32(p.down_speed);
    w.i32(p.up_speed);
    w.i32(p.progress_ppm);
    w.flag(bool(p.flags & peer_info::utp_socket));
    w.flag(p.connection_type == peer_info::web_seed || p.connection_type == peer_info::http_seed);
    w.flag(!(p.flags & (peer_info::connecting | peer_info::handshake)));
    w.flag(bool(p.flags & (peer_info::rc4_encrypted | peer_info::ssl_socket)));
    w.flag(bool(p.flags & peer_info::outgoing_connection));
    int missing = 0, has = 0;
    for (auto const i : ours.range()) {
        if (ours[i]) continue;
        ++missing;
        if (i < p.pieces.end_index() && p.pieces[i]) ++has;
    }
    w.f64(missing ? double(has) / missing : 0);
}

template <class List> static char *numbers(List const &l) {
    Writer w;
    w.i32(std::int64_t(l.size()));
    for (auto const &x : l) w.i64(static_cast<std::int64_t>(x));
    return w.done();
}

static std::vector<std::int64_t> plain(std::vector<download_priority_t> const &l) {
    std::vector<std::int64_t> v;
    for (auto const p : l) v.push_back(static_cast<std::uint8_t>(p));
    return v;
}

static std::vector<download_priority_t> priorities(unsigned char const *list, int count) {
    std::vector<download_priority_t> v;
    for (int i = 0; i < count; ++i) v.emplace_back(list[i]);
    return v;
}

// ---- Torrent files and magnet links ---------------------------------------------------------------

API char *gr_info(char const *data, int size) {
    TRY(
        error_code ec;
        auto const p = load_torrent_buffer({data, size}, ec, limits());
        if (ec || !p.ti) return failure(ec);
        Writer w;
        w.flag(true);
        put(w, *p.ti, &p);
        return w.done();
    )
}

API char *gr_magnet(char const *uri) {
    TRY(
        error_code ec;
        auto const p = parse_magnet_uri(uri, ec);
        if (ec) return failure(ec);
        Writer w;
        w.flag(true);
        w.str(bestHash(p.info_hashes));
        w.str(p.info_hashes.has_v1() ? hexHash(p.info_hashes.v1) : std::string());
        w.str(p.name);
        w.strs(p.trackers);
        w.strs(p.url_seeds);
        return w.done();
    )
}

// ---- Resume data ----------------------------------------------------------------------------------
// The state of a torrent, as the engine handed it over. Turning it into bytes is slow, so that happens
// only when asked for, on the caller's thread

API void gr_resume_free(add_torrent_params *p) { delete p; }

API char *gr_resume_data(add_torrent_params const *p) {
    Writer w;
    GUARD(w.bytes(write_resume_data_buf(*p)); return w.done();)
    return nullptr;
}

// The .torrent file, or nothing without metadata
API char *gr_resume_torrent(add_torrent_params const *p) {
    GUARD(
        if (!p->ti) return nullptr;
        Writer w;
        w.bytes(write_torrent_file_buf(*p, write_flags::allow_missing_piece_layer));
        return w.done();
    )
    return nullptr;
}

API char *gr_resume_paths(char const *data, int size) {
    GUARD(
        error_code ec;
        auto const p = read_resume_data({data, size}, ec, limits());
        if (ec || !p.ti) return nullptr;
        auto const &fs = p.ti->layout();
        std::vector<std::string> list;
        for (auto const i : fs.file_range()) if (!fs.pad_file_at(i)) list.push_back(fs.file_path(i, p.save_path));
        Writer w;
        w.strs(list);
        return w.done();
    )
    return nullptr;
}

// ---- Torrent --------------------------------------------------------------------------------------

using Torrent = torrent_handle;

API void gr_t_free(Torrent *t) { delete t; }
API int gr_t_valid(Torrent *t) { return t->is_valid(); }

API char *gr_t_status(Torrent *t) {
    torrent_status s;
    GUARD(s = t->status(torrent_handle::query_accurate_download_counters);)
    Writer w;
    GUARD(put(w, s); return w.done();)
    return nullptr;
}

API char *gr_t_info(Torrent *t) {
    GUARD(
        auto const ti = t->torrent_file();
        if (!ti || !ti->is_valid()) return nullptr;
        auto const p = t->get_resume_data();
        Writer w;
        put(w, *ti, &p);
        return w.done();
    )
    return nullptr;
}

static char *text(std::string const &s) { Writer w; w.str(s); return w.done(); }

API char *gr_t_name(Torrent *t) { GUARD(return text(t->status(torrent_handle::query_name).name);) return nullptr; }
API char *gr_t_save_path(Torrent *t) { GUARD(return text(t->status(torrent_handle::query_save_path).save_path);) return nullptr; }
API int gr_t_flags(Torrent *t) { GUARD(return fromLib(t->flags());) return 0; }
API void gr_t_set_flags(Torrent *t, int flags) { GUARD(t->set_flags(toLib(flags));) }
API void gr_t_unset_flags(Torrent *t, int flags) { GUARD(t->unset_flags(toLib(flags));) }
API void gr_t_pause(Torrent *t) { GUARD(t->pause();) }
API void gr_t_resume(Torrent *t) { GUARD(t->resume();) }
API int gr_t_needs_save(Torrent *t) { GUARD(return t->need_save_resume_data(torrent_handle::only_if_modified);) return 0; }
API void gr_t_save(Torrent *t) { GUARD(t->save_resume_data(torrent_handle::save_info_dict);) }
API void gr_t_recheck(Torrent *t) { GUARD(t->force_recheck();) }
API int gr_t_queue(Torrent *t) { GUARD(return static_cast<int>(t->queue_position());) return -1; }
API void gr_t_set_queue(Torrent *t, int position) { GUARD(t->queue_position_set(queue_position_t(position));) }
API void gr_t_max_connections(Torrent *t, int count) { GUARD(t->set_max_connections(count);) }
API void gr_t_max_uploads(Torrent *t, int count) { GUARD(t->set_max_uploads(count);) }

API char *gr_t_trackers(Torrent *t) {
    GUARD(
        auto const list = t->trackers();
        Writer w;
        w.i32(std::int64_t(list.size()));
        for (auto const &e : list) put(w, e);
        return w.done();
    )
    return nullptr;
}

API void gr_t_add_tracker(Torrent *t, char const *url, int tier) {
    GUARD(
        announce_entry e{std::string(url)};
        e.tier = std::uint8_t(std::min(tier, 255));
        e.fail_limit = 0;
        t->add_tracker(e);
    )
}

// One address per line
API void gr_t_replace_trackers(Torrent *t, char const *urls) {
    GUARD(
        std::vector<announce_entry> list;
        std::string const s(urls);
        for (std::size_t a = 0; a < s.size();) {
            auto const b = std::min(s.find('\n', a), s.size());
            if (b > a) list.emplace_back(s.substr(a, b - a));
            a = b + 1;
        }
        t->replace_trackers(list);
    )
}

API void gr_t_add_web_seed(Torrent *t, char const *url) { GUARD(t->add_url_seed(url);) }
API void gr_t_announce(Torrent *t, int index) { GUARD(t->force_reannounce(0, index);) }
API void gr_t_announce_dht(Torrent *t) { GUARD(t->force_dht_announce();) }

API char *gr_t_peers(Torrent *t) {
    GUARD(
        std::vector<peer_info> v;
        t->get_peer_info(v);
        v.erase(std::remove_if(v.begin(), v.end(), [](peer_info const &p) { return bool(p.flags & peer_info::i2p_socket); }), v.end());
        auto const ours = t->status(torrent_handle::query_pieces).pieces;
        Writer w;
        w.i32(std::int64_t(v.size()));
        for (auto const &p : v) put(w, p, ours);
        return w.done();
    )
    return nullptr;
}

API void gr_t_connect(Torrent *t, char const *ip, int port) {
    GUARD(
        error_code ec;
        auto const a = make_address(ip, ec);
        if (!ec) t->connect_peer(tcp::endpoint(a, std::uint16_t(port)), peer_info::tracker);
    )
}

API char *gr_t_availability(Torrent *t) {
    GUARD(
        auto const ours = t->status(torrent_handle::query_pieces).pieces;
        std::vector<int> count(std::size_t(ours.size()), 0);
        for (auto const i : ours.range()) if (ours[i]) ++count[std::size_t(static_cast<int>(i))];
        std::vector<peer_info> v;
        t->get_peer_info(v);
        for (auto const &p : v)
            for (auto const i : p.pieces.range())
                if (p.pieces[i] && std::size_t(static_cast<int>(i)) < count.size()) ++count[std::size_t(static_cast<int>(i))];
        return numbers(count);
    )
    return nullptr;
}

API char *gr_t_file_progress(Torrent *t) { GUARD(return numbers(t->file_progress(torrent_handle::piece_granularity));) return nullptr; }
API char *gr_t_file_priorities(Torrent *t) { GUARD(return numbers(plain(t->get_file_priorities()));) return nullptr; }
API char *gr_t_piece_priorities(Torrent *t) { GUARD(return numbers(plain(t->get_piece_priorities()));) return nullptr; }
API void gr_t_set_file_priorities(Torrent *t, unsigned char const *l, int n) { GUARD(t->prioritize_files(priorities(l, n));) }
API void gr_t_set_piece_priorities(Torrent *t, unsigned char const *l, int n) { GUARD(t->prioritize_pieces(priorities(l, n));) }
API void gr_t_move(Torrent *t, char const *path) { GUARD(t->move_storage(path, move_flags_t::always_replace_files);) }

// ---- Events ---------------------------------------------------------------------------------------

// The numbers are those of the enum GREventType in Bridge.cs
enum EventType {
    TorrentAdded, StateChanged, Finished, Removed, IsPaused, Resumed, ResumeData, ResumeDataFailed, StorageMoved, StorageMoveFailed,
    PieceFinished, MetadataReceived, MetadataFailed, TorrentError, FileError, ResumeRejected, Checked, Stats, StateUpdate,
    ListenSucceeded, ListenFailed, SessionError, PortMapError
};

struct Event {
    int type = -1;
    std::string id, fileName, operation;
    int state = 0, previous = 0, port = 0;
    error_code error;
    std::int64_t sent = 0, sentPayload = 0, received = 0, nodes = 0;
    std::vector<torrent_status> const *statuses = nullptr;
    Torrent *torrent = nullptr;              // Belongs to the C# side afterwards
    add_torrent_params *resume = nullptr;    // As well
};

static bool read(alert const *a, Event &e) {
    static int const sentIdx = find_metric_idx("net.sent_bytes");
    static int const payloadIdx = find_metric_idx("net.sent_payload_bytes");
    static int const receivedIdx = find_metric_idx("net.recv_bytes");
    static int const nodesIdx = find_metric_idx("dht.dht_nodes");

    switch (a->type()) {
        case add_torrent_alert::alert_type: {
            auto const *x = static_cast<add_torrent_alert const *>(a);
            e.type = TorrentAdded;
            e.id = tagOf(x->params.userdata);
            if (x->error) e.error = x->error;
            else e.torrent = new Torrent(x->handle);
            return true;
        }
        case torrent_removed_alert::alert_type:
            e.type = Removed;
            e.id = tagOf(static_cast<torrent_removed_alert const *>(a)->userdata);
            return true;
        case state_changed_alert::alert_type: {
            auto const *x = static_cast<state_changed_alert const *>(a);
            e.type = StateChanged;
            e.state = int(x->state);
            e.previous = int(x->prev_state);
            break;
        }
        case torrent_finished_alert::alert_type: e.type = Finished; break;
        case torrent_paused_alert::alert_type: e.type = IsPaused; break;
        case torrent_resumed_alert::alert_type: e.type = Resumed; break;
        case torrent_checked_alert::alert_type: e.type = Checked; break;
        case storage_moved_alert::alert_type: e.type = StorageMoved; break;
        case piece_finished_alert::alert_type: e.type = PieceFinished; break;
        case metadata_received_alert::alert_type: e.type = MetadataReceived; break;
        case save_resume_data_alert::alert_type:
            e.type = ResumeData;
            e.resume = new add_torrent_params(static_cast<save_resume_data_alert const *>(a)->params);
            break;
        case save_resume_data_failed_alert::alert_type:
            e.type = ResumeDataFailed;
            e.error = static_cast<save_resume_data_failed_alert const *>(a)->error;
            break;
        case storage_moved_failed_alert::alert_type: {
            auto const *x = static_cast<storage_moved_failed_alert const *>(a);
            e.type = StorageMoveFailed;
            e.error = x->error;
            e.fileName = x->file_path();
            break;
        }
        case metadata_failed_alert::alert_type:
            e.type = MetadataFailed;
            e.error = static_cast<metadata_failed_alert const *>(a)->error;
            break;
        case torrent_error_alert::alert_type: {
            auto const *x = static_cast<torrent_error_alert const *>(a);
            e.type = TorrentError;
            e.error = x->error;
            e.fileName = x->filename();
            break;
        }
        case file_error_alert::alert_type: {
            auto const *x = static_cast<file_error_alert const *>(a);
            e.type = FileError;
            e.error = x->error;
            e.fileName = x->filename();
            e.operation = operation_name(x->op);
            break;
        }
        case fastresume_rejected_alert::alert_type:
            e.type = ResumeRejected;
            e.error = static_cast<fastresume_rejected_alert const *>(a)->error;
            break;
        case state_update_alert::alert_type:
            e.type = StateUpdate;
            e.statuses = &static_cast<state_update_alert const *>(a)->status;
            return true;
        case session_stats_alert::alert_type: {
            auto const c = static_cast<session_stats_alert const *>(a)->counters();
            e.type = Stats;
            e.sent = c[sentIdx];
            e.sentPayload = c[payloadIdx];
            e.received = c[receivedIdx];
            e.nodes = c[nodesIdx];
            return true;
        }
        case listen_succeeded_alert::alert_type: {
            auto const *x = static_cast<listen_succeeded_alert const *>(a);
            if (x->socket_type != socket_type_t::tcp && x->socket_type != socket_type_t::utp) return false;
            e.type = ListenSucceeded;
            e.port = x->port;
            return true;
        }
        case listen_failed_alert::alert_type: {
            auto const *x = static_cast<listen_failed_alert const *>(a);
            e.type = ListenFailed;
            e.error = x->error;
            e.port = x->port;
            return true;
        }
        case session_error_alert::alert_type:
            e.type = SessionError;
            e.error = static_cast<session_error_alert const *>(a)->error;
            return true;
        case portmap_error_alert::alert_type:
            e.type = PortMapError;
            e.error = static_cast<portmap_error_alert const *>(a)->error;
            return true;
        default:
            return false;
    }
    e.id = idOf(static_cast<torrent_alert const *>(a)->handle);
    return true;
}

// The block is only valid during the call
using Handler = void(__stdcall *)(char const *block, Torrent *torrent, add_torrent_params *resume);

static void send(alert const *a, Handler handler) {
    Event e;
    if (!read(a, e)) return;
    Writer w;
    w.i32(e.type);
    w.str(e.id);
    w.i32(e.state);
    w.i32(e.previous);
    w.i32(e.error.value());
    w.str(e.error ? e.error.message() : std::string());
    w.flag(e.error == error_code(errors::mismatching_file_size, libtorrent_category()));
    w.str(e.fileName);
    w.str(e.operation);
    w.i32(e.port);
    w.i64(e.sent);
    w.i64(e.sentPayload);
    w.i64(e.received);
    w.i64(e.nodes);
    w.i32(e.statuses ? std::int64_t(e.statuses->size()) : 0);
    if (e.statuses) for (auto const &s : *e.statuses) put(w, s);
    auto const n = std::int32_t(w.v.size() - 4);
    std::memcpy(w.v.data(), &n, 4);
    handler(w.v.data(), e.torrent, e.resume);
}

// ---- Session --------------------------------------------------------------------------------------

struct Session {
    std::unique_ptr<session> s;
    std::thread events;
    std::atomic<bool> stopping{false};
    Handler handler = nullptr;
};

API char *gr_version() { return text(lt::version()); }

// Two letters and the version, as other peers see it
API char *gr_fingerprint(char const *letters, int major, int minor, int tiny) {
    GUARD(return text(generate_fingerprint(letters, major, minor, tiny, 0));)
    return nullptr;
}

API int gr_known_setting(char const *name) { return setting_by_name(name) >= 0; }

// One setting per line: name=value, with 1 and 0 for yes and no
static settings_pack toPack(char const *settings) {
    settings_pack pack;
    std::string const all(settings);
    for (std::size_t a = 0; a < all.size();) {
        auto const b = std::min(all.find('\n', a), all.size());
        auto const line = all.substr(a, b - a);
        a = b + 1;
        auto const eq = line.find('=');
        if (eq == std::string::npos) continue;
        auto const value = line.substr(eq + 1);
        int const s = setting_by_name(line.substr(0, eq));
        if (s < 0) { OutputDebugStringA(("GreenRoom: unknown engine setting " + line + "\n").c_str()); continue; }
        switch (s & settings_pack::type_mask) {
            case settings_pack::string_type_base: pack.set_str(s, value); break;
            case settings_pack::int_type_base: pack.set_int(s, std::atoi(value.c_str())); break;
            case settings_pack::bool_type_base: pack.set_bool(s, std::atoi(value.c_str()) != 0); break;
        }
    }
    return pack;
}

// The handler is called on the thread that delivers all events, so it must be quick
API Session *gr_s_new(char const *settings, char const *state, int size, Handler handler) {
    GUARD(
        session_params params;
        if (size > 0) GUARD(params = read_session_params({state, size}, session_handle::save_dht_state);)
        auto pack = toPack(settings);
        // Only what is used. The rest would be made and thrown away many times per second
        pack.set_int(settings_pack::alert_mask, alert_category_t(alert_category::error | alert_category::status
            | alert_category::storage | alert_category::piece_progress | alert_category::port_mapping));
        params.settings = pack;
        auto me = std::make_unique<Session>();
        me->handler = handler;
        me->s = std::make_unique<session>(std::move(params));
        me->events = std::thread([me = me.get()] {
            SetThreadDescription(GetCurrentThread(), L"EngineEvents");
            auto lastStats = std::chrono::steady_clock::now();
            std::vector<alert *> alerts;
            while (!me->stopping) {
                me->s->wait_for_alert(std::chrono::milliseconds(500));
                me->s->pop_alerts(&alerts);
                for (auto const *a : alerts) GUARD(send(a, me->handler);)
                auto const now = std::chrono::steady_clock::now();
                if (now - lastStats >= std::chrono::seconds(1)) {
                    lastStats = now;
                    me->s->post_session_stats();
                }
            }
        });
        return me.release();
    )
    return nullptr;
}

API void gr_s_apply(Session *me, char const *settings) { GUARD(if (me->s) me->s->apply_settings(toPack(settings));) }

API char *gr_s_dht_state(Session *me) {
    GUARD(
        if (!me->s) return nullptr;
        Writer w;
        w.bytes(write_session_params_buf(me->s->session_state(session_handle::save_dht_state), session_handle::save_dht_state));
        return w.done();
    )
    return nullptr;
}

API void gr_s_request_status(Session *me) { GUARD(if (me->s) me->s->post_torrent_updates(torrent_handle::query_accurate_download_counters);) }
API void gr_s_reopen_sockets(Session *me) { GUARD(if (me->s) me->s->reopen_network_sockets();) }

// For the tests: peers in the own network count for the speed limits too
API void gr_s_limit_local(Session *me) {
    GUARD(
        if (!me->s) return;
        auto const global = 1u << static_cast<std::uint32_t>(session::global_peer_class_id);
        ip_filter all;
        all.add_rule(make_address("0.0.0.0"), make_address("255.255.255.255"), global);
        all.add_rule(make_address("::"), make_address("ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff"), global);
        me->s->set_peer_class_filter(all);
    )
}

API Torrent *gr_s_find(Session *me, char const *hash) {
    GUARD(
        sha1_hash h;
        if (!me->s || std::strlen(hash) != 40 || !aux::from_hex({hash, 40}, h.data())) return nullptr;
        auto const th = me->s->find_torrent(h);
        return th.is_valid() ? new Torrent(th) : nullptr;
    )
    return nullptr;
}

API char *gr_t_id(Torrent *t) { GUARD(return text(idOf(*t));) return nullptr; }

API char *gr_s_add_torrent(Session *me, char const *data, int size, char const *id, char const *path,
                           unsigned char const *files, int count, int flags) {
    TRY(
        error_code ec;
        auto p = load_torrent_buffer({data, size}, ec, limits());
        if (ec) return failure(ec);
        p.save_path = path;
        p.file_priorities = priorities(files, count);
        setRunFlags(p, flags);
        p.flags |= torrent_flags::need_save_resume;
        p.userdata = tag(id);
        me->s->async_add_torrent(std::move(p));
        return success();
    )
}

API char *gr_s_add_magnet(Session *me, char const *uri, char const *id, char const *path, int flags) {
    TRY(
        error_code ec;
        auto p = parse_magnet_uri(uri, ec);
        if (ec) return failure(ec);
        p.save_path = path;
        if (p.name.empty()) p.name = id;
        setRunFlags(p, flags);
        p.userdata = tag(id);
        me->s->async_add_torrent(std::move(p));
        return success();
    )
}

// Everything comes from the saved data, except whether it runs
API char *gr_s_add_resume(Session *me, char const *data, int size, char const *id, int flags) {
    TRY(
        error_code ec;
        auto p = read_resume_data({data, size}, ec, limits());
        if (ec) return failure(ec);
        auto const sequential = p.flags & torrent_flags::sequential_download;
        setRunFlags(p, flags);
        p.flags |= sequential;
        p.flags &= ~torrent_flags::need_save_resume;
        p.userdata = tag(id);
        me->s->async_add_torrent(std::move(p));
        return success();
    )
}

API void gr_s_remove(Session *me, Torrent *t, int deleteFiles) {
    GUARD(if (me->s && t->is_valid())
        me->s->remove_torrent(*t, deleteFiles ? session_handle::delete_files : session_handle::delete_partfile);)
}

// Tells the trackers and ends all connections. Waits, at most as long as given
API void gr_s_stop(Session *me, int milliseconds) {
    if (!me->s) return;
    me->stopping = true;
    if (me->events.joinable()) me->events.join();
    auto *proxy = new session_proxy(me->s->abort());
    me->s.reset();
    auto done = std::make_shared<std::promise<void>>();
    auto finished = done->get_future();
    std::thread([proxy, done] {
        delete proxy;   // Returns when the trackers have answered
        done->set_value();
    }).detach();
    finished.wait_for(std::chrono::milliseconds(milliseconds));
}

API void gr_s_free(Session *me) { gr_s_stop(me, 0); delete me; }

// ---- Creating torrents ----------------------------------------------------------------------------

API char *gr_build(char const *path, int pieceSize, int version, int isPrivate, char const *comment, char const *creator,
                   char const *trackers, char const *webSeeds, int(__stdcall *accept)(char const *), void(__stdcall *progress)(int, int)) {
    TRY(
        auto const lines = [](std::string const &s) {
            std::vector<std::string> l;
            for (std::size_t a = 0; a < s.size();) {
                auto const b = std::min(s.find('\n', a), s.size());
                if (b > a) l.push_back(s.substr(a, b - a));
                a = b + 1;
            }
            return l;
        };
        create_flags_t flags{};
        if (version == 1) flags |= create_torrent::v1_only;
        if (version == 2) flags |= create_torrent::v2_only;
        std::string const root(path);
        auto files = list_files(root, [accept](std::string const &f) { return !accept || accept(f.c_str()) != 0; }, flags);
        std::int64_t total = 0;
        for (auto const &f : files) total += f.size;
        if (total == 0) return failure("content total size can't be 0");
        create_torrent t(std::move(files), pieceSize, flags);
        settings_pack settings;
        settings.set_int(settings_pack::hashing_threads, 4);
        error_code ec;
        int const count = t.num_pieces();
        auto const slash = root.find_last_of("\\/");
        auto parent = slash == std::string::npos ? std::string(".") : root.substr(0, slash);
        if (!parent.empty() && parent.back() == ':') parent += '\\';   // "C:" alone is not the root of the drive
        set_piece_hashes(t, parent, settings,
            [progress, count](piece_index_t i) { if (progress) progress(static_cast<int>(i), count); }, ec);
        if (ec) return failure(ec);
        if (*comment) t.set_comment(comment);
        if (*creator) t.set_creator(creator);
        for (auto const &url : lines(webSeeds)) t.add_url_seed(url);
        int tier = 0;
        for (auto const &url : lines(trackers)) t.add_tracker(url, tier++);
        t.set_priv(isPrivate != 0);
        Writer w;
        w.flag(true);
        w.bytes(t.generate_buf());
        return w.done();
    )
}
