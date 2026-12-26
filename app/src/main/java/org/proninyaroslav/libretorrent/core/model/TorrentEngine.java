/*
 * Copyright (C) 2019-2025 Yaroslav Pronin <proninyaroslav@mail.ru>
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

package org.proninyaroslav.libretorrent.core.model;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.util.Pair;

import org.apache.commons.io.IOUtils;
import org.apache.commons.io.filefilter.FileFilterUtils;
import org.apache.commons.io.input.BoundedInputStream;
import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.RepositoryHelper;
import org.proninyaroslav.libretorrent.core.TorrentFileObserver;
import org.proninyaroslav.libretorrent.core.exception.DecodeException;
import org.proninyaroslav.libretorrent.core.exception.FreeSpaceException;
import org.proninyaroslav.libretorrent.core.exception.TorrentAlreadyExistsException;
import org.proninyaroslav.libretorrent.core.exception.UnknownUriException;
import org.proninyaroslav.libretorrent.core.logger.LogEntry;
import org.proninyaroslav.libretorrent.core.logger.Logger;
import org.proninyaroslav.libretorrent.core.model.data.AdvancedTorrentInfo;
import org.proninyaroslav.libretorrent.core.model.data.MagnetInfo;
import org.proninyaroslav.libretorrent.core.model.data.PeerInfo;
import org.proninyaroslav.libretorrent.core.model.data.Priority;
import org.proninyaroslav.libretorrent.core.model.data.TorrentInfo;
import org.proninyaroslav.libretorrent.core.model.data.TrackerInfo;
import org.proninyaroslav.libretorrent.core.model.data.entity.TagInfo;
import org.proninyaroslav.libretorrent.core.model.data.entity.Torrent;
import org.proninyaroslav.libretorrent.core.model.data.metainfo.TorrentMetaInfo;
import org.proninyaroslav.libretorrent.core.model.session.TorrentDownload;
import org.proninyaroslav.libretorrent.core.model.session.TorrentSession;
import org.proninyaroslav.libretorrent.core.model.session.TorrentSessionImpl;
import org.proninyaroslav.libretorrent.core.model.session.TorrentSnapshot;
import org.proninyaroslav.libretorrent.core.storage.AppDatabase;
import org.proninyaroslav.libretorrent.core.model.stream.TorrentInputStream;
import org.proninyaroslav.libretorrent.core.model.stream.TorrentStream;
import org.proninyaroslav.libretorrent.core.model.stream.TorrentStreamServer;
import org.proninyaroslav.libretorrent.core.settings.SessionSettings;
import org.proninyaroslav.libretorrent.core.settings.SettingsRepository;
import org.proninyaroslav.libretorrent.core.storage.TagRepository;
import org.proninyaroslav.libretorrent.core.storage.TorrentRepository;
import org.proninyaroslav.libretorrent.core.system.FileDescriptorWrapper;
import org.proninyaroslav.libretorrent.core.system.FileSystemFacade;
import org.proninyaroslav.libretorrent.core.system.SystemFacadeHelper;
import org.proninyaroslav.libretorrent.core.utils.Perf;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.receiver.PowerReceiver;
import org.proninyaroslav.libretorrent.service.TorrentService;
import org.proninyaroslav.libretorrent.ui.TorrentNotifier;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

import io.reactivex.rxjava3.core.BackpressureStrategy;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.core.Scheduler;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.core.SingleEmitter;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.PublishSubject;

public class TorrentEngine {
    private static final String TAG = TorrentEngine.class.getSimpleName();
    private static final int ENGINE_START_TIMEOUT = 60; /* s */

    private final Context appContext;
    private final TorrentSession session;
    private TorrentStreamServer torrentStreamServer;
    private final TorrentRepository repo;
    private final TagRepository tagRepo;
    private final SettingsRepository pref;
    private final TorrentNotifier notifier;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private TorrentFileObserver fileObserver;
    private final PowerReceiver powerReceiver = new PowerReceiver();
    private final StallRecovery stallRecovery;
    private final FileSystemFacade fs;
    private final DownloadsCompletedListener downloadsCompleted;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final SessionErrorFilter errorFilter = new SessionErrorFilter();

    private final TorrentRowsCache torrentRows;
    private final TorrentPriorities priorities;
    /*
     * Settings are applied one after another away from the UI thread: the engine can take
     * seconds to answer while it is busy
     */
    private final Scheduler settingsThread = Schedulers.from(Executors.newSingleThreadExecutor(
            (r) -> new Thread(r, "ApplySettings")));
    private final PublishSubject<Boolean> priorityChanges = PublishSubject.create();

    private static volatile TorrentEngine INSTANCE;

    public static TorrentEngine getInstance(@NonNull Context appContext) {
        if (INSTANCE == null) {
            synchronized (TorrentEngine.class) {
                if (INSTANCE == null)
                    INSTANCE = new TorrentEngine(appContext);
            }
        }

        return INSTANCE;
    }

    private TorrentEngine(@NonNull Context appContext) {
        this.appContext = appContext;
        repo = RepositoryHelper.getTorrentRepository(appContext);
        tagRepo = RepositoryHelper.getTagRepository(appContext);
        fs = SystemFacadeHelper.getFileSystemFacade(appContext);
        pref = RepositoryHelper.getSettingsRepository(appContext);
        notifier = TorrentNotifier.getInstance(appContext);
        torrentRows = new TorrentRowsCache(AppDatabase.getInstance(appContext), repo, tagRepo);
        priorities = new TorrentPriorities(appContext);
        session = new TorrentSessionImpl(repo,
                fs,
                SystemFacadeHelper.getSystemFacade(appContext));
        downloadsCompleted = new DownloadsCompletedListener(session);
        stallRecovery = new StallRecovery(appContext, session, pref);
        session.setSettings(pref.readSessionSettings(), false);
        session.addListener(engineListener);
    }

    private void handleAutoStop() {
        if (pref.shutdownDownloadsComplete()) {
            Log.i(TAG, "All downloads are complete, shutting down");
            forceStop();
        }
    }

    public void start() {
        if (isRunning())
            return;

        Utils.startServiceBackground(appContext, new Intent(appContext, TorrentService.class));
    }

    public void restartForegroundNotification() {
        Intent i = new Intent(appContext, TorrentService.class);
        i.setAction(TorrentService.ACTION_RESTART_FOREGROUND_NOTIFICATION);
        Utils.startServiceBackground(appContext, i);
    }

    public Flowable<Boolean> observeNeedStartEngine() {
        return Flowable.create((emitter) -> {
            if (emitter.isCancelled())
                return;

            Runnable emitLoop = () -> {
                while (!Thread.interrupted()) {
                    try {
                        Thread.sleep(1000);

                    } catch (InterruptedException e) {
                        return;
                    }

                    if (emitter.isCancelled() || isRunning())
                        return;

                    emitter.onNext(true);
                }
            };

            Disposable d = observeEngineRunning()
                    .subscribeOn(Schedulers.io())
                    .subscribe((isRunning) -> {
                        if (emitter.isCancelled())
                            return;

                        if (!isRunning) {
                            emitter.onNext(true);
                            exec.submit(emitLoop);
                        }
                    });

            if (!emitter.isCancelled()) {
                emitter.onNext(!isRunning());
                emitter.setDisposable(d);
            }

        }, BackpressureStrategy.LATEST);
    }

    public Flowable<Boolean> observeEngineRunning() {
        return Flowable.create((emitter) -> {
            if (emitter.isCancelled())
                return;

            TorrentEngineListener listener = new TorrentEngineListener() {
                @Override
                public void onSessionStarted() {
                    if (!emitter.isCancelled())
                        emitter.onNext(true);
                }

                @Override
                public void onSessionStopped() {
                    if (!emitter.isCancelled())
                        emitter.onNext(false);
                }
            };

            if (!emitter.isCancelled()) {
                emitter.onNext(isRunning());
                addListener(listener);
                emitter.setDisposable(Disposable.fromAction(() -> removeListener(listener)));
            }

        }, BackpressureStrategy.LATEST);
    }

    /*
     * Only calls from TorrentService
     */

    public void doStart() {
        if (isRunning())
            return;

        stallRecovery.start();
        switchPowerReceiver();
        disposables.add(pref.observeSettingsChanged()
                .observeOn(settingsThread)
                .subscribe((key) -> {
                    try {
                        handleSettingsChanged(key);
                    } catch (Exception e) {
                        /* Otherwise all later changes would be ignored */
                        Log.e(TAG, "Unable to apply " + key, e);
                    }
                }));

        disposables.add(downloadsCompleted.listen()
                .subscribe((__) -> handleAutoStop(),
                        (err) -> Log.e(TAG, "Auto stop error", err)));

        disposables.add(priorityChanges
                .debounce(500, TimeUnit.MILLISECONDS, Schedulers.io())
                .subscribe((__) -> session.applyPriorities(priorities::get),
                        (err) -> Log.e(TAG, "Unable to apply priorities", err)));

        disposables.add(session.getLogger().observeDataSetChanged()
                .subscribe((change) -> {
                    if (change.reason() == Logger.DataSetChange.Reason.NEW_ENTRIES && change.entries() != null)
                        printSessionLog(change.entries());
                }));

        session.start();
    }

    private void printSessionLog(List<LogEntry> entries) {
        for (LogEntry entry : entries) {
            if (entry == null)
                continue;

            Log.i(TAG, entry.toString());
        }
    }

    /*
     * Leaves the right to the engine to decide whether to shutdown or not
     */

    public void requestStop() {
        if (pref.keepAlive())
            return;

        forceStop();
    }

    public void forceStop() {
        Intent i = new Intent(appContext, TorrentService.class);
        i.setAction(TorrentService.ACTION_SHUTDOWN);
        /* Not as a foreground service: it only has to stop, without showing a notification first */
        appContext.startService(i);
    }

    /*
     * Only calls from TorrentService
     */

    public void doStop() {
        if (!isRunning())
            return;

        stallRecovery.stop();
        disposables.clear();
        stopWatchDir();
        stopStreamingServer();
        session.requestStop();
        cleanTemp();
    }

    /*
     * Waits until the state of all stopped torrents is written to the database
     */

    public void waitUntilSaved() {
        session.waitUntilSaved();
    }

    public boolean isRunning() {
        return session.isRunning();
    }

    public void addListener(TorrentEngineListener listener) {
        session.addListener(listener);
    }

    public void removeListener(TorrentEngineListener listener) {
        session.removeListener(listener);
    }

    public void rescheduleTorrents() {
        disposables.add(Completable.fromRunnable(() -> {
                    if (!isRunning())
                        return;

                    if (checkPauseTorrents())
                        session.pauseAll();
                    else
                        session.resumeAll();

                }).subscribeOn(Schedulers.io())
                .subscribe());
    }

    public void addTorrents(@NonNull List<AddTorrentParams> paramsList,
                            boolean removeFile) {
        if (!isRunning())
            return;

        disposables.add(Observable.fromIterable(paramsList)
                .subscribeOn(Schedulers.io())
                .subscribe((params) -> {
                    try {
                        session.addTorrent(params, removeFile);

                    } catch (Exception e) {
                        handleAddTorrentError(params.name, e);
                    }
                }));
    }

    public void addTorrent(@NonNull Uri file) {
        addTorrent(file, null);
    }

    public void addTorrent(@NonNull Uri file, @Nullable Uri savePath) {
        disposables.add(addTorrentCompletable(file, savePath)
                .subscribeOn(Schedulers.io())
                .subscribe()
        );
    }

    public Completable addTorrentCompletable(@NonNull Uri file) {
        return addTorrentCompletable(file, null);
    }

    public Completable addTorrentCompletable(@NonNull Uri file, @Nullable Uri savePath) {
        return Completable.fromRunnable(() -> {
            if (!isRunning())
                return;

            TorrentMetaInfo info = null;
            try (FileDescriptorWrapper w = fs.getFD(file)) {
                FileDescriptor outFd = w.open("r");

                try (FileInputStream is = new FileInputStream(outFd)) {
                    info = new TorrentMetaInfo(is);

                } catch (Exception e) {
                    throw new DecodeException(e);
                }
                addTorrentSync(file, info, savePath);

            } catch (Exception e) {
                handleAddTorrentError((info == null ? file.getPath() : info.torrentName), e);
            }
        });
    }

    /*
     * Do not run in the UI thread
     */

    public Torrent addTorrentSync(
            @NonNull AddTorrentParams params,
            boolean removeFile
    ) throws
            IOException,
            TorrentAlreadyExistsException,
            DecodeException,
            UnknownUriException {
        if (!isRunning())
            return null;

        return session.addTorrent(params, removeFile);
    }

    /*
     * Starts downloading to the default folder at once, without any questions.
     * Starts the engine first if necessary.
     */

    public Single<String> addMagnet(@NonNull String uri) {
        return Single.fromCallable(this::startAndWait)
                .map((isRunning) -> {
                    var info = session.parseMagnet(uri);
                    var name = TextUtils.isEmpty(info.getName()) ? info.getSha1hash() : info.getName();
                    session.addTorrent(new AddTorrentParams(
                            uri,
                            true,
                            info.getSha1hash(),
                            name,
                            new Priority[0],
                            Uri.parse(pref.saveTorrentsIn()),
                            false,
                            false,
                            new ArrayList<>(),
                            false
                    ), false);
                    return name;
                })
                .subscribeOn(Schedulers.io());
    }

    private boolean startAndWait() {
        start();
        return observeEngineRunning()
                .filter((isRunning) -> isRunning)
                .firstOrError()
                .timeout(ENGINE_START_TIMEOUT, TimeUnit.SECONDS)
                .blockingGet();
    }

    /*
     * The same for a .torrent file, on the device or on the web. If the torrent is already in
     * the list, it keeps its settings and only gets the trackers of the file.
     */

    public Single<String> addTorrentFile(@NonNull Uri uri) {
        return Single.fromCallable(() -> {
                    /* First of all: the permission to read the file can end with the window */
                    var data = readTorrentFile(uri);
                    startAndWait();

                    var file = fs.makeTempFile(".torrent");
                    try {
                        org.apache.commons.io.FileUtils.writeByteArrayToFile(file, data);
                        TorrentMetaInfo info;
                        try (var is = new FileInputStream(file)) {
                            info = new TorrentMetaInfo(is);
                        }
                        var known = repo.getTorrentById(info.sha1Hash);
                        Priority[] priorities = null;
                        if (known == null) {
                            priorities = new Priority[info.fileCount];
                            Arrays.fill(priorities, Priority.DEFAULT);
                        }
                        session.addTorrent(new AddTorrentParams(
                                Uri.fromFile(file).toString(),
                                false,
                                info.sha1Hash,
                                info.torrentName,
                                priorities,
                                Uri.parse(pref.saveTorrentsIn()),
                                known != null && known.sequentialDownload,
                                false,
                                new ArrayList<>(),
                                known != null && known.firstLastPiecePriority
                        ), false);
                        return info.torrentName;
                    } finally {
                        org.apache.commons.io.FileUtils.deleteQuietly(file);
                    }
                })
                .subscribeOn(Schedulers.io());
    }

    private byte[] readTorrentFile(Uri uri) throws Exception {
        var scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (scheme.equals(Utils.HTTP_PREFIX) || scheme.equals(Utils.HTTPS_PREFIX)) {
            return checkSize(Utils.fetchHttpUrl(appContext, uri.toString()));
        }
        try (var is = appContext.getContentResolver().openInputStream(uri)) {
            if (is == null) {
                throw new FileNotFoundException(uri.toString());
            }
            /* Not a whole movie, if the wrong file was chosen */
            return checkSize(IOUtils.toByteArray(new BoundedInputStream(is, Utils.MAX_TORRENT_FILE_SIZE + 1)));
        }
    }

    private static byte[] checkSize(byte[] data) throws DecodeException {
        if (data.length > Utils.MAX_TORRENT_FILE_SIZE) {
            throw new DecodeException("Too large for a .torrent file");
        }
        return data;
    }

    public Pair<MagnetInfo, Single<TorrentMetaInfo>> fetchMagnet(@NonNull String uri) throws Exception {
        if (!isRunning())
            return null;

        MagnetInfo info = session.fetchMagnet(uri);
        if (info == null)
            return null;
        Single<TorrentMetaInfo> res = createFetchMagnetSingle(info.getSha1hash());

        return Pair.create(info, res);
    }

    public MagnetInfo parseMagnet(@NonNull String uri) {
        return session.parseMagnet(uri);
    }

    private Single<TorrentMetaInfo> createFetchMagnetSingle(String targetHash) {
        return Single.create((emitter) -> {
            TorrentEngineListener listener = new TorrentEngineListener() {
                @Override
                public void onMagnetLoaded(@NonNull String hash, byte[] bencode) {
                    if (!targetHash.equals(hash))
                        return;

                    if (!emitter.isDisposed()) {
                        if (bencode == null)
                            emitter.onError(new IOException(new NullPointerException("bencode is null")));
                        else
                            sendInfoToEmitter(emitter, bencode);
                    }
                }
            };
            if (!emitter.isDisposed()) {
                /* Check if metadata is already loaded */
                byte[] bencode = session.getLoadedMagnet(targetHash);
                if (bencode == null) {
                    session.addListener(listener);
                    emitter.setDisposable(Disposable.fromAction(() ->
                            session.removeListener(listener)));
                } else {
                    sendInfoToEmitter(emitter, bencode);
                }
            }
        });
    }

    private void sendInfoToEmitter(SingleEmitter<TorrentMetaInfo> emitter, byte[] bencode) {
        TorrentMetaInfo info;
        try {
            info = new TorrentMetaInfo(bencode);

        } catch (DecodeException e) {
            Log.e(TAG, Log.getStackTraceString(e));
            if (!emitter.isDisposed())
                emitter.onError(e);
            return;
        }

        if (!emitter.isDisposed())
            emitter.onSuccess(info);
    }

    /*
     * Used only for magnets from the magnetList (non added magnets)
     */

    public void cancelFetchMagnet(@NonNull String infoHash) {
        if (!isRunning())
            return;

        session.cancelFetchMagnet(infoHash);
    }

    public void setPaused(@NonNull List<String> ids, boolean paused) {
        disposables.add(Completable.fromRunnable(() -> {
                    if (isRunning()) {
                        session.setPausedManually(ids, paused);
                    }
                }).subscribeOn(Schedulers.io())
                .subscribe());
    }

    /*
     * 1 is high, 0 is normal, -1 is low
     */

    public void setPriority(@NonNull List<String> ids, int priority) {
        priorities.set(ids, priority);
        session.notifyTorrentsUpdated();
        priorityChanges.onNext(true);
    }

    public void forceRecheckTorrents(@NonNull List<String> ids) {
        disposables.add(Observable.fromIterable(ids)
                .filter(Objects::nonNull)
                .observeOn(Schedulers.io())
                .subscribe((id) -> {
                    if (!isRunning())
                        return;

                    TorrentDownload task = session.getTask(id);
                    if (task != null)
                        task.forceRecheck();
                }));
    }

    public void forceAnnounceTorrents(@NonNull List<String> ids) {
        if (isRunning()) {
            stallRecovery.searchPeers(ids);
        }
    }

    public void deleteTorrents(@NonNull List<String> ids, boolean withFiles) {
        disposables.add(Observable.fromIterable(ids)
                .observeOn(Schedulers.io())
                .subscribe((id) -> {
                    if (!isRunning())
                        return;
                    session.deleteTorrent(id, withFiles);
                }));
    }

    public void deleteTrackers(@NonNull String id, @NonNull List<String> urls) {
        if (!isRunning())
            return;

        TorrentDownload task = session.getTask(id);
        if (task == null)
            return;

        Set<String> trackers = task.getTrackersUrl();
        urls.forEach(trackers::remove);

        task.replaceTrackers(trackers);
    }

    public void replaceTrackers(@NonNull String id, @NonNull List<String> urls) {
        if (!isRunning())
            return;

        TorrentDownload task = session.getTask(id);
        if (task == null)
            return;

        task.replaceTrackers(new HashSet<>(urls));
    }

    public void addTrackers(@NonNull String id, @NonNull List<String> urls) {
        if (!isRunning())
            return;

        TorrentDownload task = session.getTask(id);
        if (task != null)
            task.addTrackers(new HashSet<>(urls));
    }

    public String makeMagnet(@NonNull String id, boolean includePriorities) {
        if (!isRunning())
            return null;

        TorrentDownload task = session.getTask(id);
        if (task == null)
            return null;

        return task.makeMagnet(includePriorities);
    }

    public Flowable<TorrentMetaInfo> observeTorrentMetaInfo(@NonNull String id) {
        return Flowable.create((emitter) -> {
            TorrentEngineListener listener = new TorrentEngineListener() {
                @Override
                public void onTorrentMetadataLoaded(@NonNull String torrentId, Exception err) {
                    if (!id.equals(torrentId) || emitter.isCancelled())
                        return;

                    if (err == null) {
                        TorrentMetaInfo info = getTorrentMetaInfo(id);
                        if (info == null)
                            emitter.onError(new NullPointerException());
                        else
                            emitter.onNext(info);
                    } else {
                        emitter.onError(err);
                    }
                }
            };
            if (!emitter.isCancelled()) {
                TorrentMetaInfo info = getTorrentMetaInfo(id);
                if (info == null)
                    emitter.onError(new NullPointerException());
                else
                    emitter.onNext(info);

                session.addListener(listener);
                emitter.setDisposable(Disposable.fromAction(() ->
                        session.removeListener(listener)));
            }
        }, BackpressureStrategy.LATEST);
    }

    public TorrentMetaInfo getTorrentMetaInfo(@NonNull String id) {
        if (!isRunning())
            return null;

        TorrentDownload task = session.getTask(id);
        if (task == null)
            return null;

        TorrentMetaInfo info = null;
        try {
            info = task.getTorrentMetaInfo();

        } catch (DecodeException e) {
            Log.e(TAG, "Can't decode torrent info: ");
            Log.e(TAG, Log.getStackTraceString(e));
        }

        return info;
    }

    public boolean[] getPieces(@NonNull String id) {
        if (!isRunning())
            return new boolean[0];

        TorrentDownload task = session.getTask(id);
        if (task == null)
            return new boolean[0];

        return task.pieces();
    }

    private List<String> getAllIds() {
        return session.getTasks().stream()
                .map(TorrentDownload::getTorrentId)
                .collect(Collectors.toList());
    }

    public void pauseAll() {
        disposables.add(Completable.fromRunnable(() -> {
                    if (isRunning())
                        session.setPausedManually(getAllIds(), true);

                }).subscribeOn(Schedulers.io())
                .subscribe());
    }

    public void resumeAll() {
        disposables.add(Completable.fromRunnable(() -> {
                    if (isRunning())
                        session.setPausedManually(getAllIds(), false);

                }).subscribeOn(Schedulers.io())
                .subscribe());
    }

    public void setTorrentName(@NonNull String id, @NonNull String name) {
        disposables.add(Completable.fromRunnable(() -> {
                    if (!isRunning())
                        return;

                    TorrentDownload task = session.getTask(id);
                    if (task != null)
                        task.setTorrentName(name);

                }).subscribeOn(Schedulers.io())
                .subscribe());
    }

    public void setDownloadPath(@NonNull String id, @NonNull Uri path) {
        disposables.add(Completable.fromRunnable(() -> {
                    if (!isRunning())
                        return;

                    TorrentDownload task = session.getTask(id);
                    if (task != null)
                        task.setDownloadPath(path);

                }).subscribeOn(Schedulers.io())
                .subscribe());
    }

    public void setSequentialDownload(@NonNull String id, boolean sequential) {
        disposables.add(Completable.fromRunnable(() -> {
                    if (!isRunning())
                        return;

                    TorrentDownload task = session.getTask(id);
                    if (task != null)
                        task.setSequentialDownload(sequential);

                }).subscribeOn(Schedulers.io())
                .subscribe());
    }

    public void setFirstLastPiecePriority(@NonNull String id, boolean enabled) {
        disposables.add(Completable.fromRunnable(() -> {
            if (!isRunning()) {
                return;
            }
            var task = session.getTask(id);
            if (task != null) {
                task.setFirstLastPiecePriority(enabled);
            }
        }).subscribeOn(Schedulers.io()).subscribe());
    }

    public boolean isFirstLastPiecePriority(@NonNull String id) {
        if (!isRunning()) {
            return false;
        }

        var task = session.getTask(id);
        if (task == null) {
            return false;
        }

        return task.isFirstLastPiecePriority();
    }

    public void prioritizeFiles(@NonNull String id, @NonNull Priority[] priorities) {
        disposables.add(Completable.fromRunnable(() -> {
                    if (!isRunning())
                        return;

                    TorrentDownload task = session.getTask(id);
                    if (task != null)
                        task.prioritizeFiles(priorities);

                }).subscribeOn(Schedulers.io())
                .subscribe());
    }

    public TorrentStream getStream(@NonNull String id, int fileIndex) {
        if (!isRunning())
            return null;

        TorrentDownload task = session.getTask(id);
        if (task == null)
            return null;

        return task.getStream(fileIndex);
    }

    public TorrentInputStream getTorrentInputStream(@NonNull TorrentStream stream) {
        return new TorrentInputStream(session, stream);
    }

    /*
     * Do not run in the UI thread
     */


    private TorrentInfo makeInfo(Torrent torrent, List<TagInfo> tags) {
        TorrentDownload task = session.getTask(torrent.id);
        TorrentSnapshot live = session.getSnapshot(torrent.id);
        if (task == null || live == null || task.isStopped()) {
            return new TorrentInfo(
                    torrent.id,
                    torrent.name,
                    torrent.dateAdded,
                    torrent.error,
                    tags
            );
        } else {
            var info = new TorrentInfo(
                    torrent.id,
                    torrent.name,
                    live.stateCode(),
                    live.progress(),
                    live.receivedBytes(),
                    live.sentBytes(),
                    live.totalWanted(),
                    live.downloadSpeed(),
                    live.uploadSpeed(),
                    live.eta(),
                    torrent.dateAdded,
                    live.totalPeers(),
                    live.connectedPeers(),
                    torrent.error,
                    live.sequentialDownload(),
                    task.getFilePriorities(),
                    tags,
                    task.isFirstLastPiecePriority()
            );
            /* The check runs only every few seconds */
            info.stalled = live.downloadSpeed() == 0 && stallRecovery.isStalled(torrent.id);
            info.peerSearch = stallRecovery.getSearch(torrent.id);
            info.waitingForCheck = live.waitingForCheck();
            info.priority = priorities.get(torrent.id);
            return info;
        }
    }

    /*
     * Do not run in the UI thread
     */

    public List<TorrentInfo> makeInfoListSync() {
        long start = System.nanoTime();
        var rows = torrentRows.get();
        ArrayList<TorrentInfo> stateList = new ArrayList<>(rows.size());
        for (var row : rows) {
            stateList.add(makeInfo(row.torrent(), row.tags()));
        }
        Perf.onListBuilt(start, stateList.size());

        return stateList;
    }

    public void requestTorrentUpdates() {
        if (isRunning()) {
            session.requestTorrentUpdates();
        }
    }

    /*
     * Calls the listener when torrents or their tags are changed in the database
     */

    public void setTorrentRowsChangedListener(@NonNull Runnable listener) {
        torrentRows.setListener(listener);
    }

    /*
     * Do not run in the UI thread
     */

    public AdvancedTorrentInfo makeAdvancedInfoSync(@NonNull String id) {
        if (!isRunning())
            return null;

        TorrentDownload task = session.getTask(id);
        if (task == null)
            return null;

        Torrent torrent = repo.getTorrentById(id);
        if (torrent == null)
            return null;

        int[] piecesAvail = task.getPiecesAvailability();

        return new AdvancedTorrentInfo(
                torrent.id,
                task.getFilesReceivedBytes(),
                task.getTotalSeeds(),
                task.getConnectedSeeds(),
                task.getNumDownloadedPieces(),
                task.getShareRatio(),
                task.getActiveTime(),
                task.getSeedingTime(),
                task.getAvailability(piecesAvail),
                task.getFilesAvailability(piecesAvail),
                task.getConnectedLeechers(),
                task.getTotalLeechers());
    }

    @Nullable
    public List<TrackerInfo> makeTrackerInfoList(@NonNull String id) {
        TorrentDownload task = isRunning() ? session.getTask(id) : null;
        if (task == null)
            return null;

        return task.getTrackerInfoList();
    }

    @Nullable
    public List<PeerInfo> makePeerInfoList(@NonNull String id) {
        TorrentDownload task = isRunning() ? session.getTask(id) : null;
        if (task == null)
            return null;

        return task.getPeerInfoList();
    }

    public int getUploadSpeedLimit(@NonNull String id) {
        if (!isRunning())
            return -1;

        TorrentDownload task = session.getTask(id);
        if (task == null)
            return -1;

        return task.getUploadSpeedLimit();
    }

    public int getDownloadSpeedLimit(@NonNull String id) {
        if (!isRunning())
            return -1;

        TorrentDownload task = session.getTask(id);
        if (task == null)
            return -1;

        return task.getDownloadSpeedLimit();
    }

    public void setDownloadSpeedLimit(@NonNull String id, int limit) {
        if (!isRunning())
            return;

        TorrentDownload task = session.getTask(id);
        if (task == null)
            return;

        task.setDownloadSpeedLimit(limit);
    }

    public void setUploadSpeedLimit(@NonNull String id, int limit) {
        if (!isRunning())
            return;

        TorrentDownload task = session.getTask(id);
        if (task == null)
            return;

        task.setUploadSpeedLimit(limit);
    }

    public byte[] getBencode(@NonNull String id) {
        if (!isRunning())
            return null;

        TorrentDownload task = session.getTask(id);
        if (task == null)
            return null;

        return task.getBencode();
    }

    public boolean isSequentialDownload(@NonNull String id) {
        if (!isRunning())
            return false;

        TorrentDownload task = session.getTask(id);
        if (task == null)
            return false;

        return task.isSequentialDownload();
    }

    public int[] getPieceSizeList() {
        return session.getPieceSizeList();
    }

    public int[] getTorrentVersionList() {
        return session.getTorrentVersionList();
    }

    public Logger getSessionLogger() {
        return session.getLogger();
    }

    private void saveTorrentFileIn(@NonNull Torrent torrent,
                                   @NonNull Uri saveDir) {
        String torrentFileName = torrent.name + ".torrent";
        try {
            if (!saveTorrentFile(torrent.id, saveDir, torrentFileName))
                Log.w(TAG, "Could not save torrent file + " + torrentFileName);

        } catch (Exception e) {
            Log.w(TAG, "Could not save torrent file + " + torrentFileName + ": ", e);
        }
    }

    private synchronized boolean saveTorrentFile(String id, Uri destDir, String fileName) throws IOException, UnknownUriException {
        TorrentDownload task = session.getTask(id);
        /* A magnet has nothing to save until its metadata arrives */
        if (task == null || !task.hasMetadata())
            return true;

        byte[] bencode = getBencode(id);
        if (bencode == null)
            return false;

        String name = (fileName != null ? fileName : id);

        /* Never replace a saved file of another torrent that has the same name */
        Uri existing = fs.getFileUri(destDir, name);
        if (existing != null && fs.fileExists(existing) && !isSameTorrentFile(existing, id)) {
            name = name.replaceFirst("\\.torrent$", " (" + id.substring(0, 8) + ").torrent");
        }

        Uri path = fs.createFile(destDir, name, true);
        if (path == null)
            return false;

        fs.write(bencode, path);

        return true;
    }

    private boolean isSameTorrentFile(Uri file, String id) {
        try (FileDescriptorWrapper w = fs.getFD(file);
             FileInputStream is = new FileInputStream(w.open("r"))) {
            return id.equals(new TorrentMetaInfo(is).sha1Hash);
        } catch (Exception e) {
            return false;
        }
    }

    private void switchPowerReceiver() {
        boolean batteryControl = pref.batteryControl();
        boolean customBatteryControl = pref.customBatteryControl();
        boolean onlyCharging = pref.onlyCharging();

        try {
            appContext.unregisterReceiver(powerReceiver);

        } catch (IllegalArgumentException e) {
            /* Ignore non-registered receiver */
        }
        if (customBatteryControl) {
            ContextCompat.registerReceiver(appContext, powerReceiver, PowerReceiver.getCustomFilter(), ContextCompat.RECEIVER_NOT_EXPORTED);
            /* Custom receiver doesn't send sticky intent, reschedule manually */
            rescheduleTorrents();
        } else if (batteryControl || onlyCharging) {
            ContextCompat.registerReceiver(appContext, powerReceiver, PowerReceiver.getFilter(), ContextCompat.RECEIVER_NOT_EXPORTED);
        }
    }

    private boolean checkPauseTorrents() {
        boolean batteryControl = pref.batteryControl();
        boolean customBatteryControl = pref.customBatteryControl();
        int customBatteryControlValue = pref.customBatteryControlValue();
        boolean onlyCharging = pref.onlyCharging();

        boolean stop = false;
        if (onlyCharging)
            stop |= !Utils.isBatteryCharging(appContext);
        if (customBatteryControl)
            stop |= Utils.isBatteryBelowThreshold(appContext, customBatteryControlValue);
        else if (batteryControl)
            stop |= Utils.isBatteryLow(appContext);

        return stop;
    }

    private void handleOnSessionStarted() {
        if (pref.enableIpFiltering()) {
            String path = pref.ipFilteringFile();
            if (path != null)
                session.enableIpFilter(Uri.parse(path));
        }

        if (pref.watchDir())
            startWatchDir();

        boolean enableStreaming = pref.enableStreaming();
        if (enableStreaming)
            startStreamingServer();

        loadTorrents();
    }

    private void startStreamingServer() {
        stopStreamingServer();

        String hostname = pref.streamingHostname();
        int port = pref.streamingPort();

        torrentStreamServer = new TorrentStreamServer(hostname, port);
        try {
            torrentStreamServer.start(appContext);

        } catch (IOException e) {
            Log.e(TAG, Log.getStackTraceString(e));
            notifier.makeErrorNotify(appContext.getString(R.string.pref_streaming_error));
        }
    }

    private void stopStreamingServer() {
        if (torrentStreamServer != null)
            torrentStreamServer.stop();
        torrentStreamServer = null;
    }

    private void loadTorrents() {
        disposables.add(Completable.fromRunnable(() -> {
                    if (isRunning())
                        session.restoreTorrents();

                }).subscribeOn(Schedulers.io())
                .subscribe());
    }

    private void setProxy() {
        SessionSettings s = session.getSettings();

        s.proxyType = SessionSettings.ProxyType.fromValue(pref.proxyType());
        s.proxyAddress = pref.proxyAddress();
        s.proxyPort = pref.proxyPort();
        s.proxyPeersToo = pref.proxyPeersToo();
        s.proxyRequireAllConnections = pref.proxyRequireAllConnections();
        s.proxyRequiresAuth = pref.proxyRequiresAuth();
        s.proxyLogin = pref.proxyLogin();
        s.proxyPassword = pref.proxyPassword();

        session.setSettings(s);
    }

    private void startWatchDir() {
        String dir = pref.dirToWatch();
        Uri uri = Uri.parse(dir);
        if (!Utils.isFileSystemPath(uri))
            throw new IllegalArgumentException("SAF is not supported:" + uri);
        dir = uri.getPath();

        scanTorrentsInDir(dir);
        fileObserver = makeTorrentFileObserver(dir);
        fileObserver.startWatching();
    }

    private void stopWatchDir() {
        if (fileObserver == null)
            return;

        fileObserver.stopWatching();
        fileObserver = null;
    }

    private TorrentFileObserver makeTorrentFileObserver(String pathToDir) {
        return new TorrentFileObserver(pathToDir) {
            @Override
            public void onEvent(int event, @Nullable String name) {
                if (name == null)
                    return;

                File f = new File(pathToDir, name);
                if (!f.exists())
                    return;
                if (f.isDirectory() || !f.getName().endsWith(".torrent"))
                    return;
                Uri uri = Uri.fromFile(f);
                disposables.add(addTorrentCompletable(uri)
                        .subscribeOn(Schedulers.io())
                        .subscribe(() -> {
                            if (pref.watchDirDeleteFile()) {
                                try {
                                    fs.deleteFile(uri);
                                } catch (IOException | UnknownUriException e) {
                                    Log.w(TAG, "[Watch] Unable to delete file: "
                                            + Log.getStackTraceString(e));
                                }
                            }
                        })
                );
            }
        };
    }

    private void scanTorrentsInDir(String pathToDir) {
        File dir = new File(pathToDir);
        if (!dir.exists())
            return;
        for (File file : org.apache.commons.io.FileUtils.listFiles(dir, FileFilterUtils.suffixFileFilter(".torrent"), null)) {
            if (!file.exists())
                continue;
            addTorrent(Uri.fromFile(file));
        }
    }

    private Torrent addTorrentSync(Uri file, TorrentMetaInfo info, Uri savePath)
            throws IOException,
            FreeSpaceException,
            TorrentAlreadyExistsException,
            DecodeException,
            UnknownUriException {
        Priority[] priorities = new Priority[info.fileCount];
        Arrays.fill(priorities, Priority.DEFAULT);
        Uri downloadPath = (savePath == null ? Uri.parse(pref.saveTorrentsIn()) : savePath);

        AddTorrentParams params = new AddTorrentParams(
                file.toString(),
                false,
                info.sha1Hash,
                info.torrentName,
                priorities,
                downloadPath,
                false,
                false,
                new ArrayList<>(),
                false
        );

        if (fs.getDirAvailableBytes(downloadPath) < info.torrentSize) {
            throw new FreeSpaceException();
        }

        return addTorrentSync(params, false);
    }

    private void handleAddTorrentError(String name, Throwable e) {
        if (e instanceof TorrentAlreadyExistsException) {
            notifier.makeTorrentInfoNotify(name, appContext.getString(R.string.torrent_exist));
            return;
        }
        Log.e(TAG, Log.getStackTraceString(e));
        String message;
        if (e instanceof FileNotFoundException)
            message = appContext.getString(R.string.error_file_not_found_add_torrent);
        else if (e instanceof IOException)
            message = appContext.getString(R.string.error_io_add_torrent);
        else
            message = appContext.getString(R.string.error_add_torrent);
        notifier.makeTorrentErrorNotify(name, message);
    }

    private void cleanTemp() {
        try {
            fs.cleanTempDir();

        } catch (Exception e) {
            Log.e(TAG, "Error during setup of temp directory: ", e);
        }
    }

    private void setRandomPortRange(boolean useRandomPort) {
        SessionSettings settings = session.getSettings();
        settings.useRandomPort = useRandomPort;
        if (!useRandomPort) {
            /* Keep the current port from now on */
            pref.fixedPort(settings.portRangeFirst);
        }
        session.setSettings(settings, true);
    }

    private void setPortRange(int first, int second) {
        if (first == -1 || second == -1)
            return;

        SessionSettings settings = session.getSettings();
        settings.portRangeFirst = first;
        settings.portRangeSecond = second;
        session.setSettings(settings, false);
    }

    /*
     * Disable notifications for torrent
     */

    private void markAsHiddenSync(Torrent torrent) {
        torrent.visibility = Torrent.VISIBILITY_HIDDEN;
        repo.updateTorrent(torrent);
    }

    private final TorrentEngineListener engineListener = new TorrentEngineListener() {
        @Override
        public void onSessionStarted() {
            handleOnSessionStarted();
        }

        @Override
        public void onTorrentAdded(@NonNull String id) {
            priorityChanges.onNext(true);
            if (pref.saveTorrentFiles()) {
                /*
                 * This is the thread that delivers engine events, and building the file waits
                 * for such an event, so it has to run somewhere else
                 */
                disposables.add(repo.getTorrentByIdSingle(id)
                        .subscribeOn(Schedulers.io())
                        .subscribe((torrent) -> saveTorrentFileIn(torrent, Uri.parse(pref.saveTorrentFilesIn())),
                                (Throwable t) -> Log.e(TAG, "Unable to save torrent file of " + id, t)));
            }

            if (checkPauseTorrents()) {
                disposables.add(Completable.fromRunnable(() -> {
                            if (!isRunning())
                                return;
                            TorrentDownload task = session.getTask(id);
                            if (task != null)
                                task.pause();

                        }).subscribeOn(Schedulers.io())
                        .subscribe());
            }
        }

        @Override
        public void onTorrentLoaded(@NonNull String id) {
            priorityChanges.onNext(true);
            if (checkPauseTorrents()) {
                disposables.add(Completable.fromRunnable(() -> {
                            if (!isRunning())
                                return;
                            TorrentDownload task = session.getTask(id);
                            if (task != null)
                                task.pause();

                        }).subscribeOn(Schedulers.io())
                        .subscribe());
            }
        }

        @Override
        public void onTorrentRemoved(@NonNull String id) {
            priorities.set(List.of(id), 0);
        }

        @Override
        public void onTorrentFinished(@NonNull String id) {
            disposables.add(repo.getTorrentByIdSingle(id)
                    .subscribeOn(Schedulers.io())
                    .filter(Objects::nonNull)
                    .subscribe((torrent) -> {
                                notifier.makeTorrentFinishedNotify(torrent);
                                boolean isFirstTime = torrent.visibility != Torrent.VISIBILITY_HIDDEN;
                                if (isFirstTime)
                                    markAsHiddenSync(torrent);

                                if (isFirstTime && pref.removeWhenSeeding()) {
                                    /* The files are kept */
                                    deleteTorrents(List.of(id), false);
                                    return;
                                }

                                if (pref.moveAfterDownload()) {
                                    String curPath = torrent.downloadPath.toString();
                                    String newPath = pref.moveAfterDownloadIn();

                                    if (!curPath.equals(newPath))
                                        setDownloadPath(id, Uri.parse(newPath));
                                }
                            },
                            (Throwable t) -> Log.e(TAG, "Getting torrent " + id + " error: " +
                                    Log.getStackTraceString(t)))
            );
        }

        @Override
        public void onTorrentMoving(@NonNull String id) {
            disposables.add(repo.getTorrentByIdSingle(id)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe((torrent) -> {
                                String name;
                                if (torrent == null)
                                    name = id;
                                else
                                    name = torrent.name;

                                notifier.makeMovingTorrentNotify(name);
                            },
                            (Throwable t) -> Log.e(TAG, "Getting torrent " + id + " error: " +
                                    Log.getStackTraceString(t)))
            );
        }

        @Override
        public void onTorrentMoved(@NonNull String id, boolean success) {
            disposables.add(repo.getTorrentByIdSingle(id)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe((torrent) -> {
                                String name;
                                if (torrent == null)
                                    name = id;
                                else
                                    name = torrent.name;

                                if (success)
                                    notifier.makeTorrentInfoNotify(name,
                                            appContext.getString(R.string.torrent_move_success));
                                else
                                    notifier.makeTorrentErrorNotify(name,
                                            appContext.getString(R.string.torrent_move_fail));
                            },
                            (Throwable t) -> Log.e(TAG, "Getting torrent " + id + " error: " +
                                    Log.getStackTraceString(t)))
            );
        }

        @Override
        public void onIpFilterParsed(int ruleCount) {
            disposables.add(Completable.fromRunnable(() -> Toast.makeText(appContext,
                                    (ruleCount > 0 ?
                                            appContext.getString(R.string.ip_filter_add_success) :
                                            appContext.getString(R.string.ip_filter_add_error, ruleCount)),
                                    Toast.LENGTH_LONG)
                            .show())
                    .subscribeOn(AndroidSchedulers.mainThread())
                    .subscribe()
            );
        }

        @Override
        public void onSessionError(@NonNull String errorMsg) {
            if (errorFilter.skip(errorMsg)) {
                return;
            }
            notifier.makeSessionErrorNotify(errorMsg);
        }

        @Override
        public void onNatError(@NonNull String errorMsg) {
            Log.e(TAG, "NAT error: " + errorMsg);
            if (pref.showNatErrors())
                notifier.makeNatErrorNotify(errorMsg);
        }

        @Override
        public void onRestoreSessionError(@NonNull String id) {
            disposables.add(repo.getTorrentByIdSingle(id)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe((torrent) -> {
                                String name;
                                if (torrent == null)
                                    name = id;
                                else
                                    name = torrent.name;

                                notifier.makeTorrentErrorNotify(name,
                                        appContext.getString(R.string.restore_torrent_error));
                            },
                            (Throwable t) -> Log.e(TAG, "Getting torrent " + id + " error: " +
                                    Log.getStackTraceString(t)))
            );
        }

        @Override
        public void onTorrentMetadataLoaded(@NonNull String id, Exception err) {
            if (err != null) {
                Log.e(TAG, "Load metadata error: ");
                Log.e(TAG, Log.getStackTraceString(err));
            }

            disposables.add(repo.getTorrentByIdSingle(id)
                    .subscribeOn(Schedulers.io())
                    .filter(Objects::nonNull)
                    .subscribe((torrent) -> {
                                if (err == null) {
                                    if (pref.saveTorrentFiles())
                                        saveTorrentFileIn(torrent, Uri.parse(pref.saveTorrentFilesIn()));

                                } else if (err instanceof FreeSpaceException) {
                                    notifier.makeTorrentErrorNotify(torrent.name, appContext.getString(R.string.error_free_space));
                                }
                            },
                            (Throwable t) -> Log.e(TAG, "Getting torrent " + id + " error: " +
                                    Log.getStackTraceString(t)))
            );

            if (checkPauseTorrents()) {
                disposables.add(Completable.fromRunnable(() -> {
                            if (!isRunning())
                                return;
                            TorrentDownload task = session.getTask(id);
                            if (task != null)
                                task.pause();

                        }).subscribeOn(Schedulers.io())
                        .subscribe());
            }
        }
    };

    private void handleSettingsChanged(String key) {
        boolean reschedule = false;

        if (key.equals(appContext.getString(R.string.pref_key_download_and_upload_only_when_charging)) ||
                key.equals(appContext.getString(R.string.pref_key_battery_control))) {
            reschedule = true;
            switchPowerReceiver();

        } else if (key.equals(appContext.getString(R.string.pref_key_custom_battery_control)) ||
                key.equals(appContext.getString(R.string.pref_key_custom_battery_control_value))) {
            switchPowerReceiver();

        } else if (key.equals(appContext.getString(R.string.pref_key_max_download_speed))) {
            SessionSettings s = session.getSettings();
            s.downloadRateLimit = pref.maxDownloadSpeedLimit();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_max_upload_speed))) {
            SessionSettings s = session.getSettings();
            s.uploadRateLimit = pref.maxUploadSpeedLimit();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_max_connections))) {
            SessionSettings s = session.getSettings();
            s.connectionsLimit = pref.maxConnections();
            s.maxPeerListSize = s.connectionsLimit;
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_max_connections_per_torrent))) {
            session.setMaxConnectionsPerTorrent(pref.maxConnectionsPerTorrent());
            priorityChanges.onNext(true);

        } else if (key.equals(appContext.getString(R.string.pref_key_max_uploads_per_torrent))) {
            session.setMaxUploadsPerTorrent(pref.maxUploadsPerTorrent());
            priorityChanges.onNext(true);

        } else if (key.equals(appContext.getString(R.string.pref_key_max_active_downloads))) {
            SessionSettings s = session.getSettings();
            s.activeDownloads = pref.maxActiveDownloads();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_max_active_uploads))) {
            SessionSettings s = session.getSettings();
            s.activeSeeds = pref.maxActiveUploads();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_max_active_torrents))) {
            SessionSettings s = session.getSettings();
            s.activeLimit = pref.maxActiveTorrents();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_enable_dht))) {
            SessionSettings s = session.getSettings();
            s.dhtEnabled = pref.enableDht();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_enable_lsd))) {
            SessionSettings s = session.getSettings();
            s.lsdEnabled = pref.enableLsd();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_enable_utp))) {
            SessionSettings s = session.getSettings();
            s.utpEnabled = pref.enableUtp();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_enable_upnp))) {
            SessionSettings s = session.getSettings();
            s.upnpEnabled = pref.enableUpnp();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_enable_natpmp))) {
            SessionSettings s = session.getSettings();
            s.natPmpEnabled = pref.enableNatPmp();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_require_encryption))) {
            SessionSettings s = session.getSettings();
            var mode = pref.requireEncryption()
                    ? SessionSettings.EncryptMode.FORCED
                    : SessionSettings.EncryptMode.ENABLED;
            s.encryptModeIncoming = mode;
            s.encryptModeOutcoming = mode;
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_use_random_port))) {
            setRandomPortRange(pref.useRandomPort());

        } else if (key.equals(appContext.getString(R.string.pref_key_port_range_first)) ||
                key.equals(appContext.getString(R.string.pref_key_port_range_second))) {
            int portFirst = pref.portRangeFirst();
            int portSecond = pref.portRangeSecond();
            setPortRange(portFirst, portSecond);

        } else if (key.equals(appContext.getString(R.string.pref_key_enable_ip_filtering))) {
            if (pref.enableIpFiltering()) {
                String path = pref.ipFilteringFile();
                if (path != null)
                    session.enableIpFilter(Uri.parse(path));
            } else {
                session.disableIpFilter();
            }

        } else if (key.equals(appContext.getString(R.string.pref_key_ip_filtering_file))) {
            String path = pref.ipFilteringFile();
            if (path != null)
                session.enableIpFilter(Uri.parse(path));

        } else if (key.equals(appContext.getString(R.string.pref_key_apply_proxy))) {
            if (pref.applyProxy()) {
                pref.applyProxy(false);
                setProxy();
            }

        } else if (key.equals(appContext.getString(R.string.pref_key_auto_manage))) {
            session.setAutoManaged(pref.autoManage());

        } else if (key.equals(appContext.getString(R.string.pref_key_watch_dir))) {
            if (pref.watchDir())
                startWatchDir();
            else
                stopWatchDir();

        } else if (key.equals(appContext.getString(R.string.pref_key_dir_to_watch))) {
            if (pref.watchDir()) {
                stopWatchDir();
                startWatchDir();
            }
        } else if (key.equals(appContext.getString(R.string.pref_key_streaming_enable))) {
            if (pref.enableStreaming())
                startStreamingServer();
            else
                stopStreamingServer();

        } else if (key.equals(appContext.getString(R.string.pref_key_streaming_port)) ||
                key.equals(appContext.getString(R.string.pref_key_streaming_hostname))) {
            startStreamingServer();

        } else if (key.equals(appContext.getString(R.string.pref_key_anonymous_mode))) {
            SessionSettings s = session.getSettings();
            s.anonymousMode = pref.anonymousMode();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_seeding_outgoing_connections))) {
            SessionSettings s = session.getSettings();
            s.seedingOutgoingConnections = pref.seedingOutgoingConnections();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_enable_logging))) {
            SessionSettings s = session.getSettings();
            s.logging = pref.logging();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_log_session_filter))) {
            SessionSettings s = session.getSettings();
            s.logSessionFilter = pref.logSessionFilter();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_log_dht_filter))) {
            SessionSettings s = session.getSettings();
            s.logDhtFilter = pref.logDhtFilter();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_log_peer_filter))) {
            SessionSettings s = session.getSettings();
            s.logPeerFilter = pref.logPeerFilter();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_log_portmap_filter))) {
            SessionSettings s = session.getSettings();
            s.logPortmapFilter = pref.logPortmapFilter();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_log_torrent_filter))) {
            SessionSettings s = session.getSettings();
            s.logTorrentFilter = pref.logTorrentFilter();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_max_log_size))) {
            SessionSettings s = session.getSettings();
            s.maxLogSize = pref.maxLogSize();
            session.setSettings(s);

        } else if (key.equals(appContext.getString(R.string.pref_key_default_trackers_list))) {
            session.setDefaultTrackersList(pref.defaultTrackersList().split("\n"));

        } else if (key.equals(appContext.getString(R.string.pref_key_validate_https_trackers))) {
            SessionSettings s = session.getSettings();
            s.validateHttpsTrackers = pref.validateHttpsTrackers();
            session.setSettings(s);
        }

        if (reschedule)
            rescheduleTorrents();
    }
}