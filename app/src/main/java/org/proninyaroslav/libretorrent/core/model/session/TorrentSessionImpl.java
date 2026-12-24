/*
 * Copyright (C) 2016-2025 Yaroslav Pronin <proninyaroslav@mail.ru>
 *
 * This file is part of LibreTorrent.
 *
 * LibreTorrent is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LibreTorrent is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LibreTorrent.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.proninyaroslav.libretorrent.core.model.session;

import android.net.Uri;
import android.os.Process;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;

import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import org.libtorrent4j.AlertListener;
import org.libtorrent4j.AnnounceEntry;
import org.libtorrent4j.BDecodeNode;
import org.libtorrent4j.ErrorCode;
import org.libtorrent4j.Pair;
import org.libtorrent4j.SessionHandle;
import org.libtorrent4j.SessionManager;
import org.libtorrent4j.SessionParams;
import org.libtorrent4j.SettingsPack;
import org.libtorrent4j.Sha1Hash;
import org.libtorrent4j.TorrentFlags;
import org.libtorrent4j.TorrentHandle;
import org.libtorrent4j.TorrentInfo;
import org.libtorrent4j.Vectors;
import org.libtorrent4j.alerts.Alert;
import org.libtorrent4j.alerts.AlertType;
import org.libtorrent4j.TorrentStatus;
import org.libtorrent4j.alerts.ListenFailedAlert;
import org.libtorrent4j.alerts.ListenSucceededAlert;
import org.libtorrent4j.alerts.SocketType;
import org.libtorrent4j.alerts.StateUpdateAlert;
import org.libtorrent4j.alerts.MetadataReceivedAlert;
import org.libtorrent4j.alerts.PortmapErrorAlert;
import org.libtorrent4j.alerts.SaveResumeDataAlert;
import org.libtorrent4j.alerts.SessionErrorAlert;
import org.libtorrent4j.alerts.SessionStatsAlert;
import org.libtorrent4j.alerts.TorrentAlert;
import org.libtorrent4j.swig.add_torrent_params;
import org.libtorrent4j.swig.alert;
import org.libtorrent4j.swig.alert_category_t;
import org.libtorrent4j.swig.announce_entry;
import org.libtorrent4j.swig.bdecode_node;
import org.libtorrent4j.swig.byte_vector;
import org.libtorrent4j.swig.entry;
import org.libtorrent4j.swig.error_code;
import org.libtorrent4j.swig.ip_filter;
import org.libtorrent4j.swig.libtorrent;
import org.libtorrent4j.swig.session_params;
import org.libtorrent4j.swig.settings_pack;
import org.libtorrent4j.swig.sha1_hash;
import org.libtorrent4j.swig.string_vector;
import org.libtorrent4j.swig.torrent_flags_t;
import org.libtorrent4j.swig.torrent_handle;
import org.proninyaroslav.libretorrent.core.exception.DecodeException;
import org.proninyaroslav.libretorrent.core.exception.TorrentAlreadyExistsException;
import org.proninyaroslav.libretorrent.core.exception.UnknownUriException;
import org.proninyaroslav.libretorrent.core.model.AddTorrentParams;
import org.proninyaroslav.libretorrent.core.model.TorrentEngineListener;
import org.proninyaroslav.libretorrent.core.model.data.MagnetInfo;
import org.proninyaroslav.libretorrent.core.model.data.Priority;
import org.proninyaroslav.libretorrent.core.model.data.SessionStats;
import org.proninyaroslav.libretorrent.core.model.data.entity.FastResume;
import org.proninyaroslav.libretorrent.core.model.data.entity.Torrent;
import org.proninyaroslav.libretorrent.core.model.data.metainfo.TorrentMetaInfo;
import org.proninyaroslav.libretorrent.core.settings.SessionSettings;
import org.proninyaroslav.libretorrent.core.storage.TorrentRepository;
import org.proninyaroslav.libretorrent.core.system.FileDescriptorWrapper;
import org.proninyaroslav.libretorrent.core.system.FileSystemFacade;
import org.proninyaroslav.libretorrent.core.system.SystemFacade;
import org.proninyaroslav.libretorrent.core.utils.Perf;
import org.proninyaroslav.libretorrent.core.utils.Utils;

import org.proninyaroslav.libretorrent.BuildConfig;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.ToIntFunction;

import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

public class TorrentSessionImpl extends SessionManager
        implements TorrentSession {
    private static final String TAG = TorrentSession.class.getSimpleName();

    private static final int[] INNER_LISTENER_TYPES = new int[]{
            AlertType.ADD_TORRENT.swig(),
            AlertType.METADATA_RECEIVED.swig(),
            AlertType.SESSION_ERROR.swig(),
            AlertType.PORTMAP_ERROR.swig(),
            AlertType.LISTEN_FAILED.swig(),
            AlertType.LOG.swig(),
            AlertType.DHT_LOG.swig(),
            AlertType.PEER_LOG.swig(),
            AlertType.PORTMAP_LOG.swig(),
            AlertType.TORRENT_LOG.swig(),
            AlertType.SESSION_STATS.swig(),
            AlertType.SAVE_RESUME_DATA.swig(),
            AlertType.STATE_UPDATE.swig(),
            AlertType.LISTEN_SUCCEEDED.swig(),
    };

    /* Base unit in KiB. Used for create torrent */
    private static final int[] pieceSize = {0, 16, 32, 64, 128, 256, 512, 1024, 2048, 4096, 8192, 16384, 32768};
    /* Possible torrent versions to create. Zero is hybrid */
    private static final int[] torrentVersions = {0, 1, 2};
    private static final String PEER_FINGERPRINT = "Gr"; /* called peer id. "GR" is GetRight */
    private static final int SAVE_STATE_DELAY = 1000; /* ms */
    private static final int SAVE_STATE_INTERVAL = 10; /* minutes */
    /* How long to trust the button more than the engine */
    private static final long MAX_PAUSE_TIME = 30000; /* ms */
    private static final long MIN_PAUSE_TIME = 1500; /* ms */
    private static final String USER_AGENT = "GreenRoom %s";

    private final InnerListener innerListener;
    private final ConcurrentLinkedQueue<TorrentEngineListener> listeners = new ConcurrentLinkedQueue<>();
    private SessionSettings settings = new SessionSettings();
    private final ReentrantLock settingsLock = new ReentrantLock();
    private final Queue<LoadTorrentTask> restoreTorrentsQueue = new LinkedList<>();
    private final ExecutorService loadTorrentsExec;
    private final ConcurrentHashMap<String, TorrentDownload> torrentTasks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, TorrentSnapshot> snapshots = new ConcurrentHashMap<>();
    private volatile int listenPort = -1;
    /* Wait list for non added magnets */
    private final HashSet<String> magnets = new HashSet<>();
    private final ConcurrentHashMap<String, byte[]> loadedMagnets = new ConcurrentHashMap<>();
    private final ArrayList<String> addTorrentsList = new ArrayList<>();
    /* Files of completed torrents that were removed from the list. They must never be deleted */
    private final Map<String, Set<String>> keptFiles = new ConcurrentHashMap<>();
    /* Torrents that are being deleted with their files, so they don't protect each other's files */
    private final Set<String> deletedWithFiles = ConcurrentHashMap.newKeySet();
    private final ReentrantLock syncMagnet = new ReentrantLock();
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final TorrentRepository repo;
    private final FileSystemFacade fs;
    private final SystemFacade system;
    private final SessionLogger sessionLogger;
    private boolean started;
    private final AtomicBoolean stopRequested;
    private Thread parseIpFilterThread;

    /* Pause or resume was pressed, but the engine hasn't reported it yet */
    private record PauseRequest(boolean paused, long time) {
    }

    private final ConcurrentHashMap<String, PauseRequest> pauseRequests = new ConcurrentHashMap<>();
    /* Asking for the state and writing it is slow, so it never happens on the caller's thread */
    private final ScheduledExecutorService stateSaver = Executors.newSingleThreadScheduledExecutor((r) -> {
        var t = new Thread(r, "SessionStateSaver");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean saveScheduled = new AtomicBoolean();
    private final Object saveLock = new Object();
    private final UploadOverhead uploadOverhead = new UploadOverhead();
    private final FastReconnect fastReconnect = new FastReconnect(this, stateSaver,
            () -> isEncryptionRequired(getSettings()));

    public TorrentSessionImpl(@NonNull TorrentRepository repo,
                              @NonNull FileSystemFacade fs,
                              @NonNull SystemFacade system) {
        super(false);

        this.stopRequested = new AtomicBoolean(false);
        this.started = false;
        this.sessionLogger = new SessionLogger();
        this.repo = repo;
        this.fs = fs;
        this.system = system;
        innerListener = new InnerListener();
        loadTorrentsExec = Executors.newCachedThreadPool();
        stateSaver.scheduleWithFixedDelay(this::saveSettings,
                SAVE_STATE_INTERVAL, SAVE_STATE_INTERVAL, TimeUnit.MINUTES);
    }

    @Override
    public SessionLogger getLogger() {
        return sessionLogger;
    }

    @Override
    public void addListener(TorrentEngineListener listener) {
        listeners.add(listener);
    }

    @Override
    public void removeListener(TorrentEngineListener listener) {
        listeners.remove(listener);
    }

    @Override
    public TorrentDownload getTask(String id) {
        return torrentTasks.get(id);
    }

    public void setSettings(@NonNull SessionSettings settings) {
        setSettings(settings, true);
    }

    @Override
    public void setSettings(@NonNull SessionSettings settings, boolean keepPort) {
        boolean encryptionRequired;
        boolean encryptionReleased;
        settingsLock.lock();

        try {
            encryptionRequired = !isEncryptionRequired(this.settings) && isEncryptionRequired(settings);
            encryptionReleased = isEncryptionRequired(this.settings) && !isEncryptionRequired(settings);
            this.settings = settings;
            applySettings(settings, keepPort);

        } finally {
            settingsLock.unlock();
        }
        if (encryptionRequired && !operationNotAllowed()) {
            /* The engine applies it only to new connections, so close the existing ones */
            for (var task : torrentTasks.values()) {
                task.renewConnections();
            }
        } else if (encryptionReleased && !operationNotAllowed()) {
            /* By itself the engine would call the peers that were refused only after minutes */
            for (var task : torrentTasks.values()) {
                task.reconnect();
            }
            fastReconnect.allowAll();
        }
    }

    private static boolean isEncryptionRequired(SessionSettings settings) {
        return settings.encryptModeOutcoming == SessionSettings.EncryptMode.FORCED
                || settings.encryptModeIncoming == SessionSettings.EncryptMode.FORCED;
    }

    @Override
    public SessionSettings getSettings() {
        settingsLock.lock();

        try {
            return new SessionSettings(settings);

        } finally {
            settingsLock.unlock();
        }
    }

    @Override
    public byte[] getLoadedMagnet(String hash) {
        return loadedMagnets.get(hash);
    }

    @Override
    public void removeLoadedMagnet(String hash) {
        loadedMagnets.remove(hash);
    }

    private boolean operationNotAllowed() {
        return swig() == null || stopRequested.get();
    }

    @Override
    public Torrent addTorrent(
            @NonNull AddTorrentParams params,
            boolean removeFile
    ) throws
            IOException,
            TorrentAlreadyExistsException,
            DecodeException,
            UnknownUriException {
        if (operationNotAllowed())
            return null;

        Torrent torrent = new Torrent(
                params.sha1hash,
                params.downloadPath,
                params.name,
                params.addPaused, System.currentTimeMillis(),
                params.sequentialDownload,
                params.firstLastPiecePriority
        );

        byte[] bencode = null;
        if (params.fromMagnet) {
            bencode = getLoadedMagnet(params.sha1hash);
            removeLoadedMagnet(params.sha1hash);
            if (bencode == null)
                torrent.setMagnetUri(params.source);
        }

        /* The user downloads it again and may want to delete it again */
        keptFiles.remove(torrent.id);
        deletedWithFiles.remove(torrent.id);

        if (repo.getTorrentById(torrent.id) != null) {
            mergeTorrent(torrent.id, params, bencode);
            throw new TorrentAlreadyExistsException();
        }

        repo.addTorrent(torrent);
        if (!params.tags.isEmpty()) {
            repo.replaceTags(torrent.id, params.tags);
        }

        if (!torrent.isDownloadingMetadata()) {
            /*
             * This is possible if the magnet data came after Torrent object
             * has already been created and nothing is known about the received data
             */
            if (params.filePriorities.length == 0) {
                try (FileDescriptorWrapper w = fs.getFD(Uri.parse(params.source))) {
                    FileDescriptor outFd = w.open("r");
                    try (FileInputStream is = new FileInputStream(outFd)) {
                        TorrentMetaInfo info = new TorrentMetaInfo(is);
                        params.filePriorities = new Priority[info.fileCount];
                        Arrays.fill(params.filePriorities, Priority.DEFAULT);
                    }
                } catch (FileNotFoundException e) {
                    /* Ignore */
                }
            }
        }

        try {
            download(torrent.id, params, bencode);

        } catch (Exception e) {
            repo.deleteTorrent(torrent);
            throw e;
        } finally {
            if (removeFile && !params.fromMagnet) {
                try {
                    fs.deleteFile(Uri.parse(params.source));
                } catch (UnknownUriException e) {
                    // Ignore
                }
            }
        }

        return torrent;
    }

    private void download(String id, AddTorrentParams params, byte[] bencode) throws IOException, UnknownUriException {
        if (operationNotAllowed())
            return;

        cancelFetchMagnet(id);

        Torrent torrent = repo.getTorrentById(id);
        if (torrent == null)
            throw new IOException("Torrent " + id + " is null");

        addTorrentsList.add(params.sha1hash);

        String path = fs.makeFileSystemPath(params.downloadPath);
        File saveDir = new File(path);
        if (torrent.isDownloadingMetadata()) {
            download(params.source, saveDir, params.addPaused, params.sequentialDownload);
            return;
        }

        TorrentDownload task = torrentTasks.get(torrent.id);
        if (task != null)
            task.remove(false);

        if (params.fromMagnet) {
            download(bencode,
                    saveDir,
                    params.filePriorities,
                    params.sequentialDownload,
                    params.addPaused
            );
        } else {
            try (FileDescriptorWrapper w = fs.getFD(Uri.parse(params.source))) {
                FileDescriptor fd = w.open("r");
                try (FileInputStream fin = new FileInputStream(fd)) {
                    download(IOUtils.toByteArray(fin),
                            saveDir,
                            params.filePriorities,
                            params.sequentialDownload,
                            params.addPaused
                    );
                }
            }
        }
    }

    @Override
    public void deleteTorrent(@NonNull String id, boolean withFiles) {
        if (operationNotAllowed())
            return;

        TorrentDownload task = getTask(id);
        if (task == null) {
            Torrent torrent = repo.getTorrentById(id);
            var files = withFiles ? getFiles(id) : Collections.<String, File>emptyMap();
            if (torrent != null)
                repo.deleteTorrent(torrent);
            if (!files.isEmpty())
                DownloadedFiles.delete(getUnsharedFiles(id, files), new File(torrent.downloadPath.getPath()));

            notifyListeners((listener) ->
                    listener.onTorrentRemoved(id));
            return;
        }

        /* The torrent may have been completed while the user was deciding */
        var snapshot = snapshots.get(id);
        if (snapshot != null && snapshot.finished()) {
            keptFiles.put(id, task.getFiles().keySet());
            withFiles = false;
        }
        if (!withFiles) {
            task.remove(false);
            return;
        }

        deletedWithFiles.add(id);
        var files = task.getFiles();
        var unshared = getUnsharedFiles(id, files);
        if (unshared.size() == files.size()) {
            task.remove(true);
        } else {
            /* Some files belong to another torrent too, so the engine must not delete all of them */
            task.removeWithFiles(unshared);
        }
    }

    /*
     * Files that no other torrent uses
     */

    private Map<String, File> getUnsharedFiles(String id, Map<String, File> files) {
        var res = new HashMap<>(files);
        for (var torrent : repo.getAllTorrents()) {
            if (torrent != null && !torrent.id.equals(id) && !deletedWithFiles.contains(torrent.id)) {
                res.keySet().removeAll(getFiles(torrent.id).keySet());
            }
        }
        for (var kept : keptFiles.values()) {
            res.keySet().removeAll(kept);
        }
        return res;
    }

    @NonNull
    private Map<String, File> getFiles(String id) {
        var task = torrentTasks.get(id);
        if (task != null) {
            return task.getFiles();
        }
        /* Not loaded because of an error, but its files may still be there */
        try {
            var fastResume = repo.getFastResumeById(id);
            if (fastResume != null) {
                var ec = new error_code();
                var node = new bdecode_node();
                if (bdecode_node.bdecode(Vectors.bytes2byte_vector(fastResume.data), node, ec) == 0) {
                    var p = libtorrent.read_resume_data(node, ec);
                    var ti = p.ti_ptr();
                    if (ec.value() == 0 && ti != null && ti.is_valid()) {
                        return DownloadedFiles.list(new TorrentInfo(ti).files(), p.getSave_path());
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Unable to get files of " + id, e);
        }
        return Collections.emptyMap();
    }

    @Override
    public void restoreTorrents() {
        if (operationNotAllowed())
            return;

        for (Torrent torrent : repo.getAllTorrents()) {
            if (torrent == null || isTorrentAlreadyRunning(torrent.id))
                continue;

            String path = null;
            try {
                path = fs.makeFileSystemPath(torrent.downloadPath);
            } catch (UnknownUriException e) {
                Log.e(TAG, "Unable to restore torrent:");
                Log.e(TAG, Log.getStackTraceString(e));
            }
            LoadTorrentTask loadTask = new LoadTorrentTask(torrent.id);
            if (path != null && torrent.isDownloadingMetadata()) {
                loadTask.putMagnet(
                        torrent.getMagnet(),
                        new File(path),
                        torrent.manuallyPaused,
                        torrent.sequentialDownload
                );
            }
            restoreTorrentsQueue.add(loadTask);
        }
        runNextLoadTorrentTask();
    }

    @Override
    public MagnetInfo fetchMagnet(@NonNull String uri) throws Exception {
        if (operationNotAllowed())
            return null;

        org.libtorrent4j.AddTorrentParams params = parseMagnetUri(uri);
        org.libtorrent4j.AddTorrentParams resParams = fetchMagnet(params);
        if (resParams == null)
            return null;

        List<Priority> priorities = Arrays.asList(PriorityConverter.convert(resParams.filePriorities()));

        return new MagnetInfo(uri, resParams.getInfoHashes().getBest().toHex(),
                resParams.getName(), priorities);
    }

    @Override
    public MagnetInfo parseMagnet(@NonNull String uri) {
        org.libtorrent4j.AddTorrentParams p = org.libtorrent4j.AddTorrentParams.parseMagnetUri(uri);
        String sha1hash = p.getInfoHashes().getBest().toHex();
        String name = (TextUtils.isEmpty(p.getName()) ? sha1hash : p.getName());

        return new MagnetInfo(uri, sha1hash, name,
                Arrays.asList(PriorityConverter.convert(p.filePriorities())));
    }

    private org.libtorrent4j.AddTorrentParams fetchMagnet(org.libtorrent4j.AddTorrentParams params) throws Exception {
        if (operationNotAllowed())
            return null;

        add_torrent_params p = params.swig();

        sha1_hash hash = p.getInfo_hashes().get_best();
        if (hash == null)
            return null;
        String strHash = hash.to_hex();
        torrent_handle th = null;
        boolean add = false;

        try {
            syncMagnet.lock();

            try {
                th = swig().find_torrent(hash);
                if (th != null && th.is_valid()) {
                    // Fetch bencode asynchronously in AlertListener
                    th.save_resume_data(torrent_handle.save_info_dict);
                } else {
                    add = true;
                }

                if (add) {
                    magnets.add(strHash);

                    if (TextUtils.isEmpty(p.getName()))
                        p.setName(strHash);

                    p.setSave_path(File.createTempFile("libretorrent-magnets", strHash).getAbsolutePath());

                    torrent_flags_t flags = p.getFlags();
                    flags = flags.and_(TorrentFlags.AUTO_MANAGED.inv());
                    flags = flags.or_(TorrentFlags.UPLOAD_MODE);
                    flags = flags.or_(TorrentFlags.STOP_WHEN_READY);
                    p.setFlags(flags);

                    addDefaultTrackers(p);

                    error_code ec = new error_code();
                    th = swig().add_torrent(p, ec);
                    if (!th.is_valid() || ec.failed())
                        magnets.remove(strHash);
                    th.resume();
                }

            } finally {
                syncMagnet.unlock();
            }

        } catch (Exception e) {
            if (add && th != null && th.is_valid())
                swig().remove_torrent(th);

            throw new Exception(e);
        }

        return new org.libtorrent4j.AddTorrentParams(p);
    }

    private org.libtorrent4j.AddTorrentParams parseMagnetUri(String uri) {
        error_code ec = new error_code();
        add_torrent_params p = libtorrent.parse_magnet_uri(uri, ec);

        if (ec.value() != 0)
            throw new IllegalArgumentException(ec.message());

        return new org.libtorrent4j.AddTorrentParams(p);
    }

    @Override
    public void cancelFetchMagnet(@NonNull String infoHash) {
        if (operationNotAllowed() || !magnets.contains(infoHash))
            return;

        magnets.remove(infoHash);
        TorrentHandle th = find(Sha1Hash.parseHex(infoHash));
        if (th != null && th.isValid())
            remove(th, SessionHandle.DELETE_FILES);
    }

    private void mergeTorrent(String id, AddTorrentParams params, byte[] bencode) {
        if (operationNotAllowed()) {
            return;
        }

        var task = torrentTasks.get(id);
        if (task == null) {
            return;
        }

        task.setSequentialDownload(params.sequentialDownload);
        if (params.filePriorities != null) {
            task.prioritizeFiles(params.filePriorities);
        }
        task.setFirstLastPiecePriority(params.firstLastPiecePriority);

        try {
            mergeTrackersAndSeeds(id, params, bencode);
            task.saveResumeData(true);
        } catch (Exception e) {
            Log.e(TAG, "Unable to merge trackers and seeds:", e);
        }

        if (params.addPaused) {
            task.pauseManually();
        } else {
            task.resumeManually();
        }
    }

    private void mergeTrackersAndSeeds(String id, AddTorrentParams params, byte[] bencode) throws IOException {
        var th = find(Sha1Hash.parseHex(id));
        if (th != null) {
            byte[] b;
            if (bencode == null) {
                b = FileUtils.readFileToByteArray(new File(Objects.requireNonNull(Uri.parse(params.source).getPath())));
            } else {
                b = bencode;
            }
            bdecode_node n = BDecodeNode.bdecode(b).swig();

            for (var tracker : extractTrackers(n, params.fromMagnet)) {
                th.addTracker(tracker);
            }
            for (var webSeed : extractUrlSeeds(n)) {
                th.addUrlSeed(webSeed);
            }
        }
    }

    private List<AnnounceEntry> extractTrackers(bdecode_node n, boolean fromMagnet) {
        var announceNode = n.dict_find_list_ex("announce-list");
        if (!announceNode.type().equals(bdecode_node.type_t.list_t)) {
            var urls = new ArrayList<AnnounceEntry>(1);
            AnnounceEntry e = new AnnounceEntry(n.dict_find_string_value_ex("announce"));
            e.failLimit((short) 0);
            if (fromMagnet) {
                e.swig().setSource((short) announce_entry.tracker_source.source_magnet_link.swigValue());
            } else {
                e.swig().setSource((short) announce_entry.tracker_source.source_torrent.swigValue());
            }
            if (!e.url().isEmpty()) {
                urls.add(e);
            }
            return urls;
        } else {
            var urls = new ArrayList<AnnounceEntry>(announceNode.list_size());
            for (var i = 0; i < announceNode.list_size(); i++) {
                var tier = announceNode.list_at(i);
                if (!tier.type().equals(bdecode_node.type_t.list_t)) {
                    continue;
                }
                for (var j = 0; j < tier.list_size(); j++) {
                    AnnounceEntry e = new AnnounceEntry(tier.list_string_value_at_ex(j));
                    if (e.url().isEmpty()) {
                        continue;
                    }
                    e.tier((short) j);
                    e.failLimit((short) 0);
                    if (fromMagnet) {
                        e.swig().setSource((short) announce_entry.tracker_source.source_magnet_link.swigValue());
                    } else {
                        e.swig().setSource((short) announce_entry.tracker_source.source_torrent.swigValue());
                    }
                    urls.add(e);
                }
            }

            // Shuffle each tier
            Collections.shuffle(urls);
            urls.sort(Comparator.comparingInt(AnnounceEntry::tier));

            return urls;
        }
    }

    private List<String> extractUrlSeeds(bdecode_node n) {
        var urls = new ArrayList<String>();

        var urlSeeds = n.dict_find_list_ex("url-list");
        if (urlSeeds.type().equals(bdecode_node.type_t.string_t) && urlSeeds.string_length() > 0) {
            urls.add(urlSeeds.string_value_ex());
        } else if (urlSeeds.type().equals(bdecode_node.type_t.list_t)) {
            // Only add a URL once
            var unique = new HashSet<String>();
            for (var i = 0; i < urlSeeds.list_size(); i++) {
                var url = urlSeeds.list_at(i);
                if (!url.type().equals(bdecode_node.type_t.string_t) || url.string_length() == 0) {
                    continue;
                }
                var urlStr = url.string_value_ex();
                if (!unique.add(urlStr)) {
                    continue;
                }
                urls.add(urlStr);
            }
        }

        return urls;
    }

    @Override
    public long getDownloadSpeed() {
        return stats().downloadRate();
    }

    @Override
    public long getUploadSpeed() {
        return stats().uploadRate();
    }

    @Override
    public long getTotalDownload() {
        return stats().totalDownload();
    }

    @Override
    public long getTotalUpload() {
        return stats().totalUpload();
    }

    @Override
    public int getDownloadSpeedLimit() {
        SettingsPack settingsPack = settings();

        return (settingsPack == null ? -1 : settingsPack.downloadRateLimit());
    }

    @Override
    public int getUploadSpeedLimit() {
        SettingsPack settingsPack = settings();

        return (settingsPack == null ? -1 : settingsPack.uploadRateLimit());
    }

    @Override
    public int getListenPort() {
        return (swig() == null ? -1 : swig().listen_port());
    }

    @Override
    public long getDhtNodes() {
        return stats().dhtNodes();
    }

    @Override
    public void enableIpFilter(@NonNull Uri path) {
        if (operationNotAllowed())
            return;

        if (parseIpFilterThread != null && !parseIpFilterThread.isInterrupted())
            parseIpFilterThread.interrupt();

        parseIpFilterThread = new Thread(() -> {
            if (operationNotAllowed() || Thread.interrupted())
                return;

            IPFilterImpl filter = new IPFilterImpl();
            int ruleCount = new IPFilterParser().parseFile(path, fs, filter);
            if (Thread.interrupted())
                return;
            if (ruleCount != 0 && swig() != null && !operationNotAllowed())
                swig().set_ip_filter(filter.getFilter());

            notifyListeners((listener) ->
                    listener.onIpFilterParsed(ruleCount));
        });
        parseIpFilterThread.start();
    }

    @Override
    public void disableIpFilter() {
        if (operationNotAllowed())
            return;

        if (parseIpFilterThread != null && !parseIpFilterThread.isInterrupted())
            parseIpFilterThread.interrupt();

        swig().set_ip_filter(new ip_filter());
    }

    @Override
    public void pauseAll() {
        if (operationNotAllowed())
            return;

        for (TorrentDownload task : torrentTasks.values()) {
            if (task == null)
                continue;
            task.pause();
        }
    }

    @Override
    public void resumeAll() {
        if (operationNotAllowed())
            return;

        for (TorrentDownload task : torrentTasks.values()) {
            if (task == null)
                continue;
            task.resume();
        }
    }

    @Override
    public void pauseAllManually() {
        if (operationNotAllowed())
            return;

        for (TorrentDownload task : torrentTasks.values()) {
            if (task == null)
                continue;
            task.pauseManually();
        }
    }

    @Override
    public void resumeAllManually() {
        if (operationNotAllowed())
            return;

        for (TorrentDownload task : torrentTasks.values()) {
            if (task == null)
                continue;
            task.resumeManually();
        }
    }

    @Override
    public void setMaxConnectionsPerTorrent(int connections) {
        if (operationNotAllowed())
            return;

        settings.connectionsLimitPerTorrent = connections;
        for (TorrentDownload task : torrentTasks.values()) {
            if (task == null)
                continue;
            task.setMaxConnections(connections);
        }
    }

    @Override
    public void setMaxUploadsPerTorrent(int uploads) {
        if (operationNotAllowed())
            return;

        settings.uploadsLimitPerTorrent = uploads;
        for (TorrentDownload task : torrentTasks.values()) {
            if (task == null)
                continue;
            task.setMaxUploads(uploads);
        }
    }

    @Override
    public void setAutoManaged(boolean autoManaged) {
        if (operationNotAllowed())
            return;

        settings.autoManaged = autoManaged;
        for (TorrentDownload task : torrentTasks.values())
            task.setAutoManaged(autoManaged);
    }

    @Override
    public boolean isDHTEnabled() {
        return settings.dhtEnabled;
    }

    @Override
    public boolean isPeXEnabled() {
        /* PeX enabled by default in session_handle.session_flags_t::add_default_plugins */
        return true;
    }

    @Override
    public void start() {
        if (isRunning())
            return;

        SessionParams params = loadSettings();
        SettingsPack settingsPack = params.getSettings();
        settings_pack sp = settingsPack.swig();

        if (settings.posixDiskIo) {
            // Internally set the session to use a simple posix disk I/O back-end, used
            // for systems that don't have a 64-bit virtual address space or don't support
            // memory mapped files. This option only to use in particular situations, like
            // Android devices with faulty drivers.
            params.setPosixDiskIO();
        } else {
            params.setDefaultDiskIO();
        }

        sp.set_str(settings_pack.string_types.dht_bootstrap_nodes.swigValue(), dhtBootstrapNodes());
        sp.set_bool(settings_pack.bool_types.enable_ip_notifier.swigValue(), false);
        sp.set_int(settings_pack.int_types.alert_queue_size.swigValue(), 5000);
        sp.set_bool(settings_pack.bool_types.announce_to_all_trackers.swigValue(), true);
        sp.set_bool(settings_pack.bool_types.announce_to_all_tiers.swigValue(), true);
        if (settings.posixDiskIo || !Process.is64Bit()) {
            /*
             * Without memory mapped files (always on 32 bit) the engine reads and checks files on
             * its only thread and does nothing else meanwhile. By default that is 32 MB at a time
             */
            sp.set_int(settings_pack.int_types.checking_mem_usage.swigValue(), 128); /* 2 MB */
        }

        /* What trackers and other peers see */
        String versionName = BuildConfig.VERSION_NAME;
        {
            int[] version = Utils.getVersionComponents(versionName);

            String fingerprint = libtorrent.generate_fingerprint(PEER_FINGERPRINT,
                    version[0], version[1], version[2], 0);
            sp.set_str(settings_pack.string_types.peer_fingerprint.swigValue(), fingerprint);

            String userAgent = String.format(USER_AGENT, Utils.getAppVersionNumber(versionName));
            sp.set_str(settings_pack.string_types.user_agent.swigValue(), userAgent);

            Log.i(TAG, "Peer fingerprint: " + sp.get_str(settings_pack.string_types.peer_fingerprint.swigValue()));
            Log.i(TAG, "User agent: " + sp.get_str(settings_pack.string_types.user_agent.swigValue()));
        }

        /* Zero if a fixed port hasn't been chosen yet */
        if (settings.useRandomPort || settings.portRangeFirst <= 0) {
            setRandomPort(settings);
        }
        settingsToSettingsPack(settings, params.getSettings());

        super.start(params);
    }

    @Override
    public void requestStop() {
        if (stopRequested.getAndSet(true))
            return;

        saveAllResumeData();
        stopTasks();
    }

    private void stopTasks() {
        disposables.add(Observable.fromIterable(torrentTasks.values())
                .filter(Objects::nonNull)
                .map(TorrentDownload::requestStop)
                .toList()
                .flatMapCompletable(Completable::merge) /* Wait for all torrents */
                .subscribe(
                        this::handleStoppingTasks,
                        (err) -> {
                            Log.e(TAG, "Error stopping torrents: " +
                                    Log.getStackTraceString(err));
                            handleStoppingTasks();
                        }
                ));
    }

    private void handleStoppingTasks() {
        /* Handles must be destructed before the session is destructed */
        torrentTasks.clear();
        snapshots.clear();
        checkStop();
    }

    private void checkStop() {
        if (stopRequested.get() && torrentTasks.isEmpty() && addTorrentsList.isEmpty())
            super.stop();
    }

    private void saveAllResumeData() {
        for (TorrentDownload task : torrentTasks.values()) {
            if (task == null || task.hasMissingFiles())
                continue;
            task.saveResumeData(false);
        }
    }

    @Override
    public boolean isRunning() {
        return super.isRunning() && started;
    }

    @Override
    public long dhtNodes() {
        return super.dhtNodes();
    }

    @Override
    public int[] getPieceSizeList() {
        return pieceSize;
    }

    @Override
    public int[] getTorrentVersionList() {
        return torrentVersions;
    }

    @Override
    protected void onBeforeStart() {
        addListener(torrentTaskListener);
        addListener(innerListener);
    }

    @Override
    protected void onAfterStart() {
        /*
         * Overwrite default behaviour of super.start()
         * and enable logging in onAfterStart()
         */
        if (settings.logging) {
            SettingsPack sp = new SettingsPack();
            sp.setInteger(settings_pack.int_types.alert_mask.swigValue(), getAlertMask(settings).to_int());
            applySettings(sp);

            enableSessionLogger(true);
        }

        started = true;
        disposables.add(Completable.fromRunnable(() ->
                        notifyListeners(TorrentEngineListener::onSessionStarted))
                .subscribeOn(Schedulers.io())
                .subscribe());
    }

    private void enableSessionLogger(boolean enable) {
        if (enable) {
            sessionLogger.resume();

        } else {
            sessionLogger.stopRecording();
            sessionLogger.pause();
            sessionLogger.clean();
        }
    }

    @Override
    protected void onBeforeStop() {
        disposables.clear();
        saveSettings();
        synchronized (saveLock) {
            started = false;
        }
        pauseRequests.clear();
        uploadOverhead.reset();
        fastReconnect.reset();
        enableSessionLogger(false);
        parseIpFilterThread = null;
        magnets.clear();
        loadedMagnets.clear();
        removeListener(torrentTaskListener);
        removeListener(innerListener);
    }

    @Override
    protected void onAfterStop() {
        notifyListeners(TorrentEngineListener::onSessionStopped);
        stopRequested.set(false);
    }

    @Override
    protected void onApplySettings(SettingsPack sp) {
        if (saveScheduled.compareAndSet(false, true)) {
            stateSaver.schedule(() -> {
                saveScheduled.set(false);
                saveSettings();
            }, SAVE_STATE_DELAY, TimeUnit.MILLISECONDS);
        }
    }

    private final TorrentEngineListener torrentTaskListener = new TorrentEngineListener() {
        @Override
        public void onTorrentRemoved(@NonNull String id) {
            torrentTasks.remove(id);
            snapshots.remove(id);
        }
    };

    private final class InnerListener implements AlertListener {
        @Override
        public int[] types() {
            return INNER_LISTENER_TYPES;
        }

        @Override
        public void alert(Alert<?> alert) {
            switch (alert.type()) {
                case ADD_TORRENT:
                    TorrentAlert<?> torrentAlert = (TorrentAlert<?>) alert;
                    TorrentHandle th = find(torrentAlert.handle().infoHash());
                    if (th == null)
                        break;
                    String hash = th.infoHash().toHex();
                    if (magnets.contains(hash))
                        break;
                    torrentTasks.put(hash, newTask(th, hash));
                    snapshots.put(hash, TorrentSnapshot.from(th.status(true).swig()));
                    if (addTorrentsList.contains(hash))
                        notifyListeners((listener) ->
                                listener.onTorrentAdded(hash));
                    else
                        notifyListeners((listener) ->
                                listener.onTorrentLoaded(hash));
                    addTorrentsList.remove(hash);
                    checkStop();
                    runNextLoadTorrentTask();
                    break;
                case METADATA_RECEIVED:
                    handleMetadataReceived((MetadataReceivedAlert) alert);
                    break;
                case SESSION_STATS:
                    raiseUploadLimit((SessionStatsAlert) alert);
                    handleStats();
                    break;
                case STATE_UPDATE:
                    handleStateUpdate((StateUpdateAlert) alert);
                    break;
                case LISTEN_SUCCEEDED:
                    var socketType = ((ListenSucceededAlert) alert).socketType();
                    if (socketType == SocketType.TCP || socketType == SocketType.UTP) {
                        listenPort = ((ListenSucceededAlert) alert).port();
                    }
                    break;
                case SAVE_RESUME_DATA:
                    handleSaveMetadata((SaveResumeDataAlert) alert);
                default:
                    checkError(alert);
                    if (settings.logging)
                        sessionLogger.send(alert);
                    break;
            }
        }
    }

    private void checkError(Alert<?> alert) {
        notifyListeners((listener) -> {
            String msg = null;
            switch (alert.type()) {
                case SESSION_ERROR: {
                    SessionErrorAlert sessionErrorAlert = (SessionErrorAlert) alert;
                    ErrorCode error = sessionErrorAlert.error();
                    msg = SessionErrors.getErrorMsg(error);
                    if (!SessionErrors.isNonCritical(error))
                        listener.onSessionError(msg);
                    break;
                }
                case LISTEN_FAILED: {
                    ListenFailedAlert listenFailedAlert = (ListenFailedAlert) alert;
                    msg = SessionErrors.getErrorMsg(listenFailedAlert.error());
                    ErrorCode error = listenFailedAlert.error();
                    if (!SessionErrors.isNonCritical(error))
                        listener.onSessionError(msg);
                    break;
                }
                case PORTMAP_ERROR: {
                    PortmapErrorAlert portmapErrorAlert = (PortmapErrorAlert) alert;
                    ErrorCode error = portmapErrorAlert.error();
                    msg = SessionErrors.getErrorMsg(error);
                    if (!SessionErrors.isNonCritical(error))
                        listener.onNatError(msg);
                    break;
                }
            }

            if (msg != null)
                Log.e(TAG, "Session error: " + msg);
        });
    }

    private void handleMetadataReceived(MetadataReceivedAlert alert) {
        TorrentHandle th = alert.handle();
        String hash = th.infoHash().toHex();
        if (magnets.contains(hash)) {
            th.saveResumeData(TorrentHandle.SAVE_INFO_DICT);
        }
    }

    private void handleSaveMetadata(SaveResumeDataAlert alert) {
        TorrentHandle th = alert.handle();
        String hash = th.infoHash().toHex();
        if (!magnets.contains(hash)) {
            return;
        }

        byte_vector bytes = libtorrent.write_torrent_file_buf_ex(alert.params().swig());
        loadedMagnets.put(hash, Vectors.byte_vector2bytes(bytes));
        remove(th, SessionHandle.DELETE_FILES);

        notifyListeners((listener) ->
                listener.onMagnetLoaded(hash, loadedMagnets.get(hash)));
    }

    private void handleStats() {
        if (operationNotAllowed())
            return;

        long start = System.nanoTime();
        notifyListeners((listener) -> listener.onSessionStats(
                new SessionStats(dhtNodes(),
                        getTotalDownload(),
                        getTotalUpload(),
                        getDownloadSpeed(),
                        getUploadSpeed(),
                        listenPort))
        );
        Perf.onStatsHandled(start);
    }

    private void raiseUploadLimit(SessionStatsAlert alert) {
        int limit = settings.uploadRateLimit;
        if (uploadOverhead.update(alert, SystemClock.elapsedRealtime()) && limit > 0 && !operationNotAllowed()) {
            var sp = new SettingsPack();
            sp.uploadRateLimit(limit + uploadOverhead.get());
            swig().apply_settings(sp.swig());
        }
    }

    /*
     * Runs on the alerts thread, which delivers every engine event. Only copies the values,
     * the list itself is built in TorrentInfoProvider on its own thread.
     */
    private void handleStateUpdate(StateUpdateAlert alert) {
        for (TorrentStatus status : alert.status()) {
            var hash = status.swig().getInfo_hashes().get_best();
            if (hash != null) {
                /* Skip removed torrents and magnets that are only being looked up */
                torrentTasks.computeIfPresent(hash.to_hex(), (id, task) -> {
                    snapshots.put(id, TorrentSnapshot.from(status.swig()));
                    return task;
                });
            }
        }
        notifyListeners(TorrentEngineListener::onTorrentsUpdated);
    }

    @NonNull
    @Override
    public List<TorrentDownload> getTasks() {
        return new ArrayList<>(torrentTasks.values());
    }

    @Override
    public void reopenNetworkSockets() {
        if (!operationNotAllowed())
            super.reopenNetworkSockets();
    }

    @Override
    public void waitUntilSaved() {
        TorrentDownloadImpl.flushResumeData();
    }

    @Override
    public void requestTorrentUpdates() {
        var s = swig();
        if (s != null && !stopRequested.get()) {
            /*
             * Skips the expensive fields that the list doesn't show. Without the accurate counters
             * the amount leaves out unfinished pieces, and sometimes jumps back
             */
            s.post_torrent_updates(torrent_handle.query_accurate_download_counters);
        }
    }

    @Override
    public TorrentSnapshot getSnapshot(@NonNull String id) {
        var snapshot = snapshots.get(id);
        var request = pauseRequests.get(id);
        if (snapshot == null || request == null) {
            return snapshot;
        }
        long age = SystemClock.elapsedRealtime() - request.time();
        if (age > MAX_PAUSE_TIME || age > MIN_PAUSE_TIME && snapshot.paused() == request.paused()) {
            pauseRequests.remove(id, request);
            return snapshot;
        }
        return snapshot.withPaused(request.paused());
    }

    @Override
    public void notifyTorrentsUpdated() {
        notifyListeners(TorrentEngineListener::onTorrentsUpdated);
    }

    @Override
    public void applyPriorities(@NonNull ToIntFunction<String> priority) {
        record Queued(TorrentDownload task, int position, int priority) {
        }
        if (operationNotAllowed()) {
            return;
        }
        var queue = new ArrayList<Queued>();
        for (var task : torrentTasks.values()) {
            int value = priority.applyAsInt(task.getTorrentId());
            int connections = settings.connectionsLimitPerTorrent;
            int uploads = settings.uploadsLimitPerTorrent;
            if (value > 0) {
                connections *= 2;
                uploads *= 2;
            } else if (value < 0) {
                connections = Math.max(5, connections / 4);
                uploads = Math.max(2, uploads / 4);
            }
            task.setMaxConnections(connections);
            task.setMaxUploads(uploads);
            int position = task.getQueuePosition();
            /* Finished torrents have none */
            if (position >= 0) {
                queue.add(new Queued(task, position, value));
            }
        }
        var wanted = new ArrayList<>(queue);
        queue.sort(Comparator.comparingInt(Queued::position));
        wanted.sort(Comparator.comparingInt((Queued q) -> -q.priority()).thenComparingInt(Queued::position));
        if (!wanted.equals(queue)) {
            for (int i = 0; i < wanted.size(); i++) {
                wanted.get(i).task().setQueuePosition(i);
            }
        }
    }

    @Override
    public void setPausedManually(@NonNull List<String> ids, boolean paused) {
        /* Show it at once. The engine can be busy with other work for seconds */
        long now = SystemClock.elapsedRealtime();
        for (var id : ids) {
            if (torrentTasks.containsKey(id)) {
                pauseRequests.put(id, new PauseRequest(paused, now));
            }
        }
        notifyListeners(TorrentEngineListener::onTorrentsUpdated);
        for (var id : ids) {
            var task = torrentTasks.get(id);
            if (task == null) {
                continue;
            }
            try {
                if (paused) {
                    task.pauseManually();
                } else {
                    task.resumeManually();
                }
            } catch (Exception e) {
                Log.e(TAG, "Unable to pause or resume " + id, e);
            }
        }
    }

    private static String dhtBootstrapNodes() {
        return "dht.libtorrent.org:25401" + "," +
                "router.bittorrent.com:6881" + "," +
                "router.utorrent.com:6881" + "," +
                "dht.transmissionbt.com:6881" + "," +
                /* For IPv6 DHT */
                "router.silotis.us:6881";
    }

    private SessionParams loadSettings() {
        try {
            String sessionPath = repo.getSessionFile();
            if (sessionPath == null)
                return new SessionParams(defaultSettingsPack());

            File sessionFile = new File(sessionPath);
            if (sessionFile.exists()) {
                byte[] data = FileUtils.readFileToByteArray(sessionFile);
                byte_vector buffer = Vectors.bytes2byte_vector(data);
                bdecode_node n = new bdecode_node();
                error_code ec = new error_code();
                int ret = bdecode_node.bdecode(buffer, n, ec);
                if (ret == 0) {
                    session_params params = session_params.read_session_params(n);
                    /* Prevents GC */
                    buffer.clear();

                    return new SessionParams(params);
                } else {
                    throw new IllegalArgumentException("Can't decode data: " + ec.message());
                }

            } else {
                return new SessionParams(defaultSettingsPack());
            }

        } catch (Exception e) {
            Log.e(TAG, "Error loading session state: ");
            Log.e(TAG, Log.getStackTraceString(e));

            return new SessionParams(defaultSettingsPack());
        }
    }

    /*
     * Besides the settings it contains the known DHT nodes, so the next start finds peers faster.
     * Waits for the engine, never call it from the UI thread
     */

    private void saveSettings() {
        try {
            byte[] b;
            synchronized (saveLock) {
                /* The session must not be destroyed while it answers */
                if (!started || swig() == null) {
                    return;
                }
                session_params params = swig().session_state();
                entry e = session_params.write_session_params(params);
                b = Vectors.byte_vector2bytes(e.bencode());
            }
            repo.saveSession(b);

        } catch (Exception e) {
            Log.e(TAG, "Error saving session state: ");
            Log.e(TAG, Log.getStackTraceString(e));
        }
    }

    private SettingsPack defaultSettingsPack() {
        SettingsPack sp = new SettingsPack();
        settingsToSettingsPack(settings, sp);

        return sp;
    }

    private void settingsToSettingsPack(SessionSettings settings, SettingsPack sp) {
        sp.activeDownloads(settings.activeDownloads);
        sp.activeSeeds(settings.activeSeeds);
        sp.activeLimit(settings.activeLimit);
        sp.maxPeerlistSize(settings.maxPeerListSize);
        sp.tickInterval(settings.tickInterval);
        sp.inactivityTimeout(settings.inactivityTimeout);
        sp.connectionsLimit(settings.connectionsLimit);
        sp.listenInterfaces(getIface(settings.inetAddress, settings.portRangeFirst));
        sp.setInteger(settings_pack.int_types.max_retry_port_bind.swigValue(),
                settings.portRangeSecond - settings.portRangeFirst);
        /*
         * DHT, LSD, UPnP and NAT-PMP can't be routed through a proxy, so they're forced
         * off when the user requires all connections to go through the proxy, to avoid
         * leaking the real IP address and DNS queries.
         */
        boolean proxyKillSwitch = settings.proxyType != SessionSettings.ProxyType.NONE
                && settings.proxyRequireAllConnections;
        sp.setEnableDht(settings.dhtEnabled && !proxyKillSwitch);
        sp.setBoolean(settings_pack.bool_types.enable_lsd.swigValue(), settings.lsdEnabled && !proxyKillSwitch);
        sp.setBoolean(settings_pack.bool_types.enable_incoming_utp.swigValue(), settings.utpEnabled);
        sp.setBoolean(settings_pack.bool_types.enable_outgoing_utp.swigValue(), settings.utpEnabled);
        sp.setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), settings.upnpEnabled && !proxyKillSwitch);
        sp.setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), settings.natPmpEnabled && !proxyKillSwitch);
        var encryptModeOutcoming = convertEncryptMode(settings.encryptModeOutcoming);
        var encryptModeIncoming = convertEncryptMode(settings.encryptModeIncoming);
        /* The other level hides only the beginning of a connection and sends the data unencrypted */
        int encLevel = settings_pack.enc_level.pe_rc4.swigValue();
        sp.setInteger(settings_pack.int_types.in_enc_policy.swigValue(), encryptModeIncoming);
        sp.setInteger(settings_pack.int_types.out_enc_policy.swigValue(), encryptModeOutcoming);
        sp.setInteger(settings_pack.int_types.allowed_enc_level.swigValue(), encLevel);
        sp.uploadRateLimit(settings.uploadRateLimit > 0
                ? settings.uploadRateLimit + uploadOverhead.get()
                : settings.uploadRateLimit);
        sp.downloadRateLimit(settings.downloadRateLimit);
        /*
         * By default libtorrent also charges estimated TCP/IP overhead to the limits. The
         * acknowledgements for a fast download then use up a low upload limit and libtorrent
         * slows the download down to keep it.
         */
        sp.setBoolean(settings_pack.bool_types.rate_limit_ip_overhead.swigValue(), false);
        sp.setBoolean(settings_pack.bool_types.prefer_rc4.swigValue(), true);
        /*
         * By default libtorrent limits all TCP peers together to their share of the connections, as
         * soon as uTP peers are connected too. With many slow uTP peers and a few fast TCP peers the
         * limit follows the falling speed, second by second, down to 30 kB/s, and stays there.
         */
        sp.setInteger(settings_pack.int_types.mixed_mode_algorithm.swigValue(),
                settings_pack.bandwidth_mixed_algo_t.prefer_tcp.swigValue());
        /* Use exactly the port that is shown to the user */
        sp.setBoolean(settings_pack.bool_types.listen_system_port_fallback.swigValue(), false);
        sp.anonymousMode(settings.anonymousMode);
        sp.seedingOutgoingConnections(settings.seedingOutgoingConnections);
        sp.setInteger(settings_pack.int_types.alert_mask.swigValue(), getAlertMask(settings).to_int());
        sp.setBoolean(settings_pack.bool_types.validate_https_trackers.swigValue(), settings.validateHttpsTrackers);

        applyProxy(settings, sp);
    }

    private void applyProxy(SessionSettings settings, SettingsPack sp) {
        int proxyType = convertProxyType(settings.proxyType, settings.proxyRequiresAuth);
        sp.setInteger(settings_pack.int_types.proxy_type.swigValue(), proxyType);
        if (settings.proxyType != SessionSettings.ProxyType.NONE) {
            sp.setInteger(settings_pack.int_types.proxy_port.swigValue(), settings.proxyPort);
            sp.setString(settings_pack.string_types.proxy_hostname.swigValue(), settings.proxyAddress);
            if (settings.proxyRequiresAuth) {
                sp.setString(settings_pack.string_types.proxy_username.swigValue(), settings.proxyLogin);
                sp.setString(settings_pack.string_types.proxy_password.swigValue(), settings.proxyPassword);
            }
            sp.setBoolean(settings_pack.bool_types.proxy_peer_connections.swigValue(),
                    settings.proxyPeersToo || settings.proxyRequireAllConnections);
            sp.setBoolean(settings_pack.bool_types.proxy_tracker_connections.swigValue(), true);
            sp.setBoolean(settings_pack.bool_types.proxy_hostnames.swigValue(), true);
        }
    }

    private alert_category_t getAlertMask(SessionSettings settings) {
        alert_category_t mask = alert.all_categories;
        if (!settings.logging) {
            alert_category_t log_mask = alert.session_log_notification;
            log_mask = log_mask.or_(alert.torrent_log_notification);
            log_mask = log_mask.or_(alert.peer_log_notification);
            log_mask = log_mask.or_(alert.dht_log_notification);
            log_mask = log_mask.or_(alert.port_mapping_log_notification);
            log_mask = log_mask.or_(alert.picker_log_notification);

            mask = mask.and_(log_mask.inv());
        }

        return mask;
    }

    private int convertEncryptMode(SessionSettings.EncryptMode mode) {
        return switch (mode) {
            case ENABLED -> settings_pack.enc_policy.pe_enabled.swigValue();
            case FORCED -> settings_pack.enc_policy.pe_forced.swigValue();
            default -> settings_pack.enc_policy.pe_disabled.swigValue();
        };
    }

    private int convertProxyType(SessionSettings.ProxyType mode, boolean authRequired) {
        return switch (mode) {
            case SOCKS4 -> settings_pack.proxy_type_t.socks4.swigValue();
            case SOCKS5 -> (authRequired ?
                    settings_pack.proxy_type_t.socks5_pw.swigValue() :
                    settings_pack.proxy_type_t.socks5.swigValue());
            case HTTP -> (authRequired ?
                    settings_pack.proxy_type_t.http_pw.swigValue() :
                    settings_pack.proxy_type_t.http.swigValue());
            default -> settings_pack.proxy_type_t.none.swigValue();
        };
    }

    private String getIface(String inetAddress, int portRangeFirst) {
        String iface;
        if (inetAddress.equals(SessionSettings.DEFAULT_INETADDRESS)) {
            iface = "0.0.0.0:%1$d,[::]:%1$d";

        } else {
            /* IPv6 test */
            if (inetAddress.contains(":"))
                iface = "[" + inetAddress + "]";
            else
                iface = inetAddress;

            iface = iface + ":%1$d";
        }

        return String.format(iface, portRangeFirst);
    }

    private void applySettings(SessionSettings settings, boolean keepPort) {
        applyMaxStoredLogs(settings);
        applySessionLoggerFilters(settings);
        enableSessionLogger(settings.logging);

        if (!keepPort && settings.useRandomPort) {
            setRandomPort(settings);
        }

        if (swig() != null) {
            /* Reading the current settings first would wait for the engine. It ignores equal values */
            SettingsPack sp = new SettingsPack();
            settingsToSettingsPack(settings, sp);
            applySettings(sp);
        }
    }

    private void setRandomPort(SessionSettings settings) {
        int port = SessionSettings.getRandomPort();
        settings.portRangeFirst = port;
        settings.portRangeSecond = port;
    }

    private void applyMaxStoredLogs(SessionSettings settings) {
        if (settings.maxLogSize == sessionLogger.getMaxStoredLogs())
            return;

        sessionLogger.setMaxStoredLogs(settings.maxLogSize);
    }

    private void applySessionLoggerFilters(SessionSettings settings) {
        disposables.add(Completable.fromRunnable(() ->
                        sessionLogger.applyFilterParams(new SessionLogger.SessionFilterParams(
                                settings.logSessionFilter,
                                settings.logDhtFilter,
                                settings.logPeerFilter,
                                settings.logPortmapFilter,
                                settings.logTorrentFilter
                        )))
                .subscribeOn(Schedulers.computation())
                .subscribe());
    }

    private TorrentDownload newTask(TorrentHandle th, String id) {
        TorrentDownload task = new TorrentDownloadImpl(this, fastReconnect, repo, fs, listeners,
                id, th, settings.autoManaged);
        fastReconnect.start();
        task.setMaxConnections(settings.connectionsLimitPerTorrent);
        task.setMaxUploads(settings.uploadsLimitPerTorrent);

        return task;
    }

    private interface CallListener {
        void apply(TorrentEngineListener listener);
    }

    private void notifyListeners(@NonNull CallListener l) {
        for (TorrentEngineListener listener : listeners) {
            if (listener != null)
                l.apply(listener);
        }
    }

    private void runNextLoadTorrentTask() {
        if (operationNotAllowed()) {
            restoreTorrentsQueue.clear();

            return;
        }

        LoadTorrentTask task;
        try {
            task = restoreTorrentsQueue.poll();

        } catch (Exception e) {
            Log.e(TAG, Log.getStackTraceString(e));

            return;
        }

        if (task != null)
            loadTorrentsExec.execute(task);
    }

    private boolean isTorrentAlreadyRunning(String torrentId) {
        return torrentTasks.containsKey(torrentId) || addTorrentsList.contains(torrentId);
    }

    private final class LoadTorrentTask implements Runnable {
        private final String torrentId;
        private File saveDir = null;
        private String magnetUri = null;
        private boolean isMagnet = false;
        private boolean magnetPaused = false;
        private boolean magnetSequentialDownload = false;

        LoadTorrentTask(String torrentId) {
            this.torrentId = torrentId;
        }

        public void putMagnet(
                String magnetUri,
                File saveDir,
                boolean magnetPaused,
                boolean magnetSequentialDownload
        ) {
            this.magnetUri = magnetUri;
            this.saveDir = saveDir;
            this.magnetPaused = magnetPaused;
            this.magnetSequentialDownload = magnetSequentialDownload;
            isMagnet = true;
        }

        @Override
        public void run() {
            try {
                if (isTorrentAlreadyRunning(torrentId))
                    return;

                if (isMagnet)
                    download(magnetUri, saveDir, magnetPaused, magnetSequentialDownload);
                else
                    restoreDownload(torrentId);

            } catch (Exception e) {
                Log.e(TAG, "Unable to restore torrent from previous session: " + torrentId, e);
                Torrent torrent = repo.getTorrentById(torrentId);
                if (torrent != null) {
                    torrent.error = e.toString();
                    repo.updateTorrent(torrent);
                }

                notifyListeners((listener) ->
                        listener.onRestoreSessionError(torrentId));
            }
        }
    }

    private void download(byte[] bencode, File saveDir,
                          Priority[] priorities, boolean sequentialDownload,
                          boolean paused) {
        if (operationNotAllowed())
            return;

        if (bencode == null)
            throw new IllegalArgumentException("Torrent data is null");

        /*
         * load_torrent_parsed fully populates add_torrent_params from the torrent file,
         * including trackers, tracker_tiers, url_seeds, comment, created_by,
         * creation_date, and ti. In libtorrent 2.x these fields live in
         * add_torrent_params, not in torrent_info, so using set_ti() alone loses them.
         */
        bdecode_node n = BDecodeNode.bdecode(bencode).swig();
        error_code ec = new error_code();
        add_torrent_params p = add_torrent_params.load_torrent_parsed(n, ec);
        if (ec.value() != 0)
            throw new IllegalArgumentException("Can't load torrent: " + ec.message());

        sha1_hash infoHash = p.getInfo_hashes().get_best();
        if (infoHash != null) {
            torrent_handle existing = swig().find_torrent(infoHash);
            if (existing != null && existing.is_valid())
                return; /* Found a download with the same hash */
        }

        if (saveDir != null)
            p.setSave_path(saveDir.getAbsolutePath());

        if (priorities != null) {
            TorrentInfo ti = TorrentInfo.bdecode(bencode);
            if (ti.files().numFiles() != priorities.length)
                throw new IllegalArgumentException("Priorities count should be equals to the number of files");

            byte_vector v = new byte_vector();
            for (Priority priority : priorities) {
                if (priority == null)
                    v.add(org.libtorrent4j.Priority.IGNORE.swig());
                else
                    v.add(PriorityConverter.convert(priority).swig());
            }
            p.set_file_priorities(v);
        }

        torrent_flags_t flags = p.getFlags();
        /* Force saving resume data */
        flags = flags.or_(TorrentFlags.NEED_SAVE_RESUME);

        if (settings.autoManaged)
            flags = flags.or_(TorrentFlags.AUTO_MANAGED);
        else
            flags = flags.and_(TorrentFlags.AUTO_MANAGED.inv());

        if (sequentialDownload)
            flags = flags.or_(TorrentFlags.SEQUENTIAL_DOWNLOAD);
        else
            flags = flags.and_(TorrentFlags.SEQUENTIAL_DOWNLOAD.inv());

        if (paused)
            flags = flags.or_(TorrentFlags.PAUSED);
        else
            flags = flags.and_(TorrentFlags.PAUSED.inv());

        p.setFlags(flags);

        addDefaultTrackers(p);

        swig().async_add_torrent(p);
    }

    private void download(TorrentInfo ti, File saveDir,
                          Priority[] priorities, boolean sequentialDownload,
                          boolean paused) {
        if (operationNotAllowed())
            return;

        if (ti == null)
            throw new IllegalArgumentException("Torrent info is null");
        if (!ti.isValid())
            throw new IllegalArgumentException("Torrent info not valid");

        torrent_handle th = swig().find_torrent(ti.swig().info_hash());
        if (th != null && th.is_valid()) {
            /* Found a download with the same hash */
            return;
        }

        add_torrent_params p = new add_torrent_params();

        p.set_ti(ti.swig());
        if (saveDir != null)
            p.setSave_path(saveDir.getAbsolutePath());

        if (priorities != null) {
            if (ti.files().numFiles() != priorities.length)
                throw new IllegalArgumentException("Priorities count should be equals to the number of files");

            byte_vector v = new byte_vector();
            for (Priority priority : priorities) {
                if (priority == null)
                    v.add(org.libtorrent4j.Priority.IGNORE.swig());
                else
                    v.add(PriorityConverter.convert(priority).swig());
            }

            p.set_file_priorities(v);
        }

        torrent_flags_t flags = p.getFlags();
        /* Force saving resume data */
        flags = flags.or_(TorrentFlags.NEED_SAVE_RESUME);

        if (settings.autoManaged)
            flags = flags.or_(TorrentFlags.AUTO_MANAGED);
        else
            flags = flags.and_(TorrentFlags.AUTO_MANAGED.inv());

        if (sequentialDownload)
            flags = flags.or_(TorrentFlags.SEQUENTIAL_DOWNLOAD);
        else
            flags = flags.and_(TorrentFlags.SEQUENTIAL_DOWNLOAD.inv());

        if (paused)
            flags = flags.or_(TorrentFlags.PAUSED);
        else
            flags = flags.and_(TorrentFlags.PAUSED.inv());

        p.setFlags(flags);

        addDefaultTrackers(p);

        swig().async_add_torrent(p);
    }

    @Override
    public void download(
            @NonNull String magnetUri,
            File saveDir,
            boolean paused,
            boolean sequentialDownload
    ) {
        if (operationNotAllowed())
            return;

        error_code ec = new error_code();
        add_torrent_params p = libtorrent.parse_magnet_uri(magnetUri, ec);

        if (ec.value() != 0)
            throw new IllegalArgumentException(ec.message());

        sha1_hash info_hash = p.getInfo_hashes().get_best();
        if (info_hash == null)
            return;
        torrent_handle th = swig().find_torrent(info_hash);
        if (th != null && th.is_valid()) {
            /* Found a download with the same hash */
            return;
        }

        if (saveDir != null)
            p.setSave_path(saveDir.getAbsolutePath());

        if (TextUtils.isEmpty(p.getName()))
            p.setName(info_hash.to_hex());

        torrent_flags_t flags = p.getFlags();

        flags = flags.and_(TorrentFlags.AUTO_MANAGED.inv());
        if (paused)
            flags = flags.or_(TorrentFlags.PAUSED);
        else
            flags = flags.and_(TorrentFlags.PAUSED.inv());
        if (sequentialDownload)
            flags = flags.or_(TorrentFlags.SEQUENTIAL_DOWNLOAD);
        else
            flags = flags.and_(TorrentFlags.SEQUENTIAL_DOWNLOAD.inv());

        p.setFlags(flags);

        addDefaultTrackers(p);

        swig().async_add_torrent(p);
    }

    private void addDefaultTrackers(add_torrent_params p) {
        String[] defaultTrackers = getSettings().defaultTrackersList;
        if (defaultTrackers != null && defaultTrackers.length > 0) {
            string_vector v = p.getTrackers();
            if (v == null) {
                v = new string_vector();
            }
            v.addAll(Arrays.asList(defaultTrackers));
            p.setTrackers(v);
        }
    }

    @Override
    public void setDefaultTrackersList(@NonNull String[] trackersList) {
        settings.defaultTrackersList = trackersList;
    }

    private void restoreDownload(String id) throws IOException {
        if (operationNotAllowed())
            return;

        FastResume fastResume = repo.getFastResumeById(id);
        if (fastResume == null)
            throw new IOException("Fast resume data not found");

        error_code ec = new error_code();
        byte_vector buffer = Vectors.bytes2byte_vector(fastResume.data);

        bdecode_node n = new bdecode_node();
        int ret = bdecode_node.bdecode(buffer, n, ec);
        if (ret != 0)
            throw new IllegalArgumentException("Can't decode data: " + ec.message());
        ec.clear();

        add_torrent_params p = libtorrent.read_resume_data(n, ec);
        if (ec.value() != 0)
            throw new IllegalArgumentException("Unable to read the resume data: " + ec.message());

        torrent_flags_t flags = p.getFlags();
        /* Disable force saving resume data, because they already have */
        flags = flags.and_(TorrentFlags.NEED_SAVE_RESUME.inv());

        /*
         * What was paused by hand stays paused, and everything else goes on. The saved data of the
         * engine can be older than the last tap, so only the database counts
         */
        var torrent = repo.getTorrentById(id);
        boolean paused = torrent != null && torrent.manuallyPaused;
        flags = flags.and_(TorrentFlags.STOP_WHEN_READY.inv());
        flags = paused
                ? flags.or_(TorrentFlags.PAUSED)
                : flags.and_(TorrentFlags.PAUSED.inv());
        flags = settings.autoManaged && !paused
                ? flags.or_(TorrentFlags.AUTO_MANAGED)
                : flags.and_(TorrentFlags.AUTO_MANAGED.inv());

        p.setFlags(flags);

        /* After reading the metadata some time may have passed */
        if (operationNotAllowed())
            return;

        swig().async_add_torrent(p);
    }
}
