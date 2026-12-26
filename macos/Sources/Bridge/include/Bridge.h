// The only part of GreenRoom that knows libtorrent. It turns the engine's objects and events into
// plain copies. All rules are in Swift, in Sources/Engine.
//
// "Waits": the call is answered by the engine's network thread. It must never be made on the main thread.

#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

typedef NS_ENUM(NSInteger, GRState) {
    GRStateUnknown = 0,
    GRStateCheckingFiles = 1,
    GRStateDownloadingMetadata = 2,
    GRStateDownloading = 3,
    GRStateFinished = 4,
    GRStateSeeding = 5,
    GRStateCheckingResumeData = 7,
};

typedef NS_OPTIONS(NSUInteger, GRFlags) {
    GRFlagPaused = 1 << 0,
    GRFlagAutoManaged = 1 << 1,
    GRFlagSequential = 1 << 2,
    GRFlagStopWhenReady = 1 << 3,
};

typedef NS_ENUM(NSInteger, GREventType) {
    GREventTorrentAdded,
    GREventStateChanged,
    GREventFinished,
    GREventRemoved,
    GREventPaused,
    GREventResumed,
    GREventResumeData,
    GREventResumeDataFailed,
    GREventStorageMoved,
    GREventStorageMoveFailed,
    GREventPieceFinished,
    GREventMetadataReceived,
    GREventMetadataFailed,
    GREventTorrentError,
    GREventFileError,
    GREventResumeRejected,
    GREventChecked,
    GREventStats,
    GREventStateUpdate,
    GREventListenSucceeded,
    GREventListenFailed,
    GREventSessionError,
    GREventPortMapError,
};

typedef NS_ENUM(NSInteger, GRTorrentVersion) {
    GRTorrentVersionHybrid = 0,
    GRTorrentVersionV1 = 1,
    GRTorrentVersionV2 = 2,
};

@interface GRFile : NSObject
/// Inside the torrent
@property (readonly) NSString *path;
@property (readonly) int64_t size;
@property (readonly) int64_t offset;
/// Filler between files that some torrents contain. It never exists on the disk
@property (readonly) BOOL isPad;
@end

/// What a .torrent file contains
@interface GRInfo : NSObject
@property (readonly) NSString *name;
/// The hash that names the torrent in the whole app
@property (readonly) NSString *hashString;
/// The same torrent can be known under its older hash too
@property (readonly, nullable) NSString *hashV1;
/// The full hash of version 2
@property (readonly, nullable) NSString *hashV2;
@property (readonly) NSString *comment;
@property (readonly) NSString *creator;
/// Seconds since 1970, 0 if unknown
@property (readonly) int64_t creationDate;
@property (readonly) int64_t totalSize;
@property (readonly) int pieceLength;
@property (readonly) int numPieces;
@property (readonly) NSArray<GRFile *> *files;
@property (readonly) NSArray<NSString *> *trackers;
@property (readonly) NSArray<NSNumber *> *trackerTiers;
@property (readonly) NSArray<NSString *> *webSeeds;
+ (nullable GRInfo *)infoWithTorrentData:(NSData *)data error:(NSError **)error;
@end

@interface GRMagnet : NSObject
@property (readonly) NSString *hashString;
@property (readonly, nullable) NSString *hashV1;
@property (readonly) NSString *name;
@property (readonly) NSArray<NSString *> *trackers;
@property (readonly) NSArray<NSString *> *webSeeds;
+ (nullable GRMagnet *)magnetWithURI:(NSString *)uri error:(NSError **)error;
@end

/// Copy of the engine's numbers for one torrent
@interface GRStatus : NSObject
@property (readonly) NSString *id;
@property (readonly) GRState state;
@property (readonly) GRFlags flags;
@property (readonly) BOOL isFinished;
@property (readonly) BOOL isSeeding;
@property (readonly) BOOL hasMetadata;
@property (readonly) int progressPpm;
@property (readonly) int64_t totalDone;
@property (readonly) int64_t totalWanted;
@property (readonly) int64_t totalWantedDone;
@property (readonly) int64_t totalPayloadDownload;
@property (readonly) int64_t allTimeUpload;
@property (readonly) int64_t allTimeDownload;
@property (readonly) int downloadRate;
@property (readonly) int uploadRate;
@property (readonly) int numPeers;
@property (readonly) int numSeeds;
@property (readonly) int numComplete;
@property (readonly) int numIncomplete;
@property (readonly) int listPeers;
@property (readonly) int listSeeds;
@property (readonly) int connectCandidates;
@property (readonly) int numPieces;
@property (readonly) int64_t activeSeconds;
@property (readonly) int64_t seedingSeconds;
@end

/// How one network interface got along with a tracker
@interface GRAnnounce : NSObject
@property (readonly) BOOL updating;
@property (readonly) int fails;
@property (readonly) NSString *message;
@property (readonly) NSString *lastError;
@end

@interface GRTracker : NSObject
@property (readonly) NSString *url;
@property (readonly) int tier;
@property (readonly) BOOL verified;
@property (readonly) NSArray<GRAnnounce *> *announces;
@end

@interface GRPeer : NSObject
@property (readonly) NSString *ip;
@property (readonly) int port;
@property (readonly) NSString *client;
@property (readonly) int64_t totalDownload;
@property (readonly) int64_t totalUpload;
@property (readonly) int downSpeed;
@property (readonly) int upSpeed;
@property (readonly) int progressPpm;
@property (readonly) BOOL isUtp;
@property (readonly) BOOL isWebSeed;
/// False while the connection is still being made. Only then it is known if it is encrypted
@property (readonly) BOOL isConnected;
/// Everything that is sent and received. Not a connection of which only the beginning is hidden
@property (readonly) BOOL isEncrypted;
/// We called the peer, so its port is the one to call again
@property (readonly) BOOL isOutgoing;
/// Which part of the missing pieces the peer has, 0 to 1
@property (readonly) double relevance;
@end

/// The state of a torrent, as the engine handed it over. Turning it into bytes is slow, so that
/// happens only when asked for, on the caller's thread
@interface GRResumeData : NSObject
- (NSData *)data;
/// The .torrent file, or nil without metadata
- (nullable NSData *)torrentFile;
+ (nullable NSArray<NSString *> *)filePathsInData:(NSData *)data;
@end

@interface GRTorrent : NSObject
@property (readonly) NSString *id;
@property (readonly) BOOL isValid;
- (GRStatus *)status;              // Waits
- (nullable GRInfo *)info;         // Waits
@property (readonly) NSString *name;       // Waits
@property (readonly) NSString *savePath;   // Waits
@property (readonly) GRFlags flags;        // Waits
- (void)setFlags:(GRFlags)flags;
- (void)unsetFlags:(GRFlags)flags;
- (void)pause;
- (void)resume;
- (BOOL)needsSaveResumeData;       // Waits
- (void)saveResumeData;
- (void)forceRecheck;
@property (nonatomic) int queuePosition;   // Reading waits. -1 when finished
- (void)setMaxConnections:(int)count;
- (void)setMaxUploads:(int)count;
- (NSArray<GRTracker *> *)trackers;        // Waits
- (void)addTracker:(NSString *)url tier:(int)tier;
- (void)replaceTrackers:(NSArray<NSString *> *)urls;
- (void)addWebSeed:(NSString *)url;
- (void)announceToTracker:(int)index;
- (void)announceToDHT;
- (NSArray<GRPeer *> *)peers;              // Waits
- (void)connectPeer:(NSString *)ip port:(int)port;
/// How often each piece exists, here and at the connected peers
- (NSArray<NSNumber *> *)pieceAvailability;    // Waits
- (NSArray<NSNumber *> *)fileProgress;         // Waits
@property (copy) NSArray<NSNumber *> *filePriorities;   // Reading waits
@property (copy) NSArray<NSNumber *> *piecePriorities;  // Reading waits
- (void)moveStorageTo:(NSString *)path;
@end

@interface GREvent : NSObject
@property (readonly) GREventType type;
/// Empty if it isn't about a torrent
@property (readonly) NSString *id;
@property (readonly, nullable) GRTorrent *torrent;
@property (readonly) GRState state;
@property (readonly) GRState previousState;
/// 0 if there is no error
@property (readonly) int errorCode;
@property (readonly) NSString *errorMessage;
@property (readonly) BOOL isFileSizeMismatch;
@property (readonly) NSString *fileName;
@property (readonly) NSString *operation;
@property (readonly, nullable) GRResumeData *resumeData;
@property (readonly) NSArray<GRStatus *> *statuses;
@property (readonly) int port;
@property (readonly) int64_t sentBytes;
@property (readonly) int64_t sentPayloadBytes;
@property (readonly) int64_t receivedBytes;
@property (readonly) int64_t dhtNodes;
@end

@interface GRSession : NSObject
+ (NSString *)libraryVersion;
/// Two letters and the version, as other peers see it
+ (NSString *)fingerprint:(NSString *)letters major:(int)major minor:(int)minor tiny:(int)tiny;
+ (BOOL)isKnownSetting:(NSString *)name;

/// The handler is called on the thread that delivers all events, so it must be quick
- (instancetype)initWithSettings:(NSDictionary<NSString *, id> *)settings
                        dhtState:(nullable NSData *)state
                         handler:(void (^)(GREvent *))handler;
/// Only what is contained changes. Doesn't wait
- (void)applySettings:(NSDictionary<NSString *, id> *)settings;
- (NSData *)dhtState;              // Waits
- (void)requestStatusUpdates;
- (void)reopenNetworkSockets;
/// For the tests: peers in the own network count for the speed limits too
- (void)limitLocalPeers;

- (nullable GRTorrent *)findTorrent:(NSString *)hash;   // Waits
- (BOOL)addTorrentData:(NSData *)data
                    id:(NSString *)identifier
              savePath:(NSString *)savePath
        filePriorities:(nullable NSArray<NSNumber *> *)priorities
                 flags:(GRFlags)flags
                 error:(NSError **)error;
- (BOOL)addMagnet:(NSString *)uri
               id:(NSString *)identifier
         savePath:(NSString *)savePath
            flags:(GRFlags)flags
            error:(NSError **)error;
/// Everything comes from the saved data, except whether it runs
- (BOOL)addResumeData:(NSData *)data
                   id:(NSString *)identifier
                flags:(GRFlags)flags
                error:(NSError **)error;
- (void)removeTorrent:(GRTorrent *)torrent deleteFiles:(BOOL)deleteFiles;
/// Tells the trackers and ends all connections. Waits, at most as long as given
- (void)stopWithTimeout:(NSTimeInterval)seconds;
@end

@interface GRTorrentBuilder : NSObject
@property (copy) NSString *path;
/// 0: as fits
@property int pieceSize;
@property GRTorrentVersion version;
@property BOOL isPrivate;
@property (copy) NSString *comment;
@property (copy) NSString *creator;
@property (copy) NSArray<NSString *> *trackers;
@property (copy) NSArray<NSString *> *webSeeds;
/// Decides by its path whether a file belongs to the torrent
@property (copy, nullable) BOOL (^accept)(NSString *path);
@property (copy, nullable) void (^progress)(int piece, int count);
- (nullable NSData *)buildWithError:(NSError **)error;
@end

NS_ASSUME_NONNULL_END
