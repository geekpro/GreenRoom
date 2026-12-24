/*
 * Copyright (C) 2026 GreenRoom contributors
 * Based on LibreTorrent, Copyright (C) 2016-2026 Yaroslav Pronin <proninyaroslav@mail.ru>
 *
 * This file is part of GreenRoom, a modified version of LibreTorrent.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.proninyaroslav.libretorrent.core.model;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;

import org.proninyaroslav.libretorrent.core.RepositoryHelper;
import org.proninyaroslav.libretorrent.core.model.data.AdvancedTorrentInfo;
import org.proninyaroslav.libretorrent.core.model.data.PeerInfo;
import org.proninyaroslav.libretorrent.core.model.data.SessionStats;
import org.proninyaroslav.libretorrent.core.model.data.TorrentInfo;
import org.proninyaroslav.libretorrent.core.model.data.TorrentListState;
import org.proninyaroslav.libretorrent.core.model.data.TorrentStateCode;
import org.proninyaroslav.libretorrent.core.model.data.TrackerInfo;
import org.proninyaroslav.libretorrent.core.settings.SettingsRepository;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.reactivex.rxjava3.core.BackpressureStrategy;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

/*
 * Provides runtime information about torrent, which isn't saved to the database.
 *
 * All screens and the notification share one torrent list. It's rebuilt on a dedicated thread at
 * the user's refresh interval, from values that the engine pushes in bulk. Nothing here runs on
 * the engine's alerts thread or waits for the engine, so a busy engine can't freeze the interface
 * and a busy interface can't delay the engine.
 */

public class TorrentInfoProvider {
    private static final String TAG = TorrentInfoProvider.class.getSimpleName();

    /* Changes like pause or remove are shown almost at once, but bursts are merged into one update */
    private static final int EVENT_UPDATE_DELAY = 150; /* ms */

    private static volatile TorrentInfoProvider INSTANCE;
    private final TorrentEngine engine;
    private final SettingsRepository pref;
    private final ScheduledExecutorService updater = Executors.newSingleThreadScheduledExecutor(
            (r) -> {
                var t = new Thread(r, "TorrentListUpdater");
                t.setDaemon(true);
                return t;
            });
    private final Flowable<TorrentListState> sharedList;

    public static TorrentInfoProvider getInstance(@NonNull Context appContext) {
        if (INSTANCE == null) {
            synchronized (TorrentInfoProvider.class) {
                if (INSTANCE == null)
                    INSTANCE = new TorrentInfoProvider(
                            TorrentEngine.getInstance(appContext),
                            RepositoryHelper.getSettingsRepository(appContext)
                    );
            }
        }
        return INSTANCE;
    }

    private TorrentInfoProvider(TorrentEngine engine, SettingsRepository pref) {
        this.engine = engine;
        this.pref = pref;
        sharedList = makeInfoListFlowable().replay(1).refCount();
    }

    public Flowable<TorrentInfo> observeInfo(@NonNull String id) {
        return sharedList
                .filter((state) -> state instanceof TorrentListState.Loaded)
                .flatMapIterable((state) -> ((TorrentListState.Loaded) state).list())
                .filter((info) -> id.equals(info.torrentId))
                .distinctUntilChanged();
    }

    public Flowable<TorrentListState> observeInfoList() {
        return sharedList;
    }

    public Single<List<TorrentInfo>> getInfoListSingle() {
        return Single.fromCallable(engine::makeInfoListSync)
                .subscribeOn(Schedulers.from(updater));
    }

    public Flowable<AdvancedTorrentInfo> observeAdvancedInfo(@NonNull String id) {
        return poll("advanced info", () -> engine.makeAdvancedInfoSync(id))
                .distinctUntilChanged();
    }

    public Flowable<List<TrackerInfo>> observeTrackersInfo(@NonNull String id) {
        return poll("trackers info", () -> engine.makeTrackerInfoList(id))
                .distinctUntilChanged(TorrentInfoProvider::sameItems);
    }

    public Flowable<List<PeerInfo>> observePeersInfo(@NonNull String id) {
        return poll("peers info", () -> engine.makePeerInfoList(id))
                .distinctUntilChanged(TorrentInfoProvider::sameItems);
    }

    public Flowable<boolean[]> observePiecesInfo(@NonNull String id) {
        return poll("pieces", () -> engine.getPieces(id))
                .distinctUntilChanged(Objects::deepEquals);
    }

    public Flowable<String> observeTorrentsDeleted() {
        return makeTorrentsDeletedFlowable();
    }

    public Flowable<SessionStats> observeSessionStats() {
        return makeSessionStatsFlowable();
    }

    public Single<SessionStats> getSessionStatsSingle() {
        return makeSessionStatsFlowable().firstOrError();
    }

    private static <T> boolean sameItems(List<T> a, List<T> b) {
        return a.size() == b.size() && new HashSet<>(a).equals(new HashSet<>(b));
    }

    private static boolean hasStateChanged(List<TorrentInfo> before, List<TorrentInfo> after) {
        if (before == null || before.size() != after.size()) {
            return true;
        }
        for (int i = 0; i < after.size(); i++) {
            var a = before.get(i);
            var b = after.get(i);
            if (!a.torrentId.equals(b.torrentId)
                    || a.stateCode != b.stateCode
                    || a.stalled != b.stalled
                    || a.waitingForCheck != b.waitingForCheck
                    || a.peerSearch != b.peerSearch
                    || a.priority != b.priority
                    || !Objects.equals(a.name, b.name)
                    || !Objects.equals(a.error, b.error)
                    || !Objects.equals(a.tags, b.tags)) {
                return true;
            }
        }
        return false;
    }

    /*
     * For details of a single opened torrent. If the engine answers slower than the refresh
     * interval, missed ticks are dropped instead of piling up.
     */

    private <T> Flowable<T> poll(String what, Callable<T> source) {
        return Flowable.defer(() -> Flowable.interval(0, pref.uiRefreshInterval(), TimeUnit.MILLISECONDS))
                .onBackpressureDrop()
                .observeOn(Schedulers.io(), false, 1)
                .concatMapMaybe((tick) -> io.reactivex.rxjava3.core.Maybe.fromCallable(source)
                        .doOnError((e) -> Log.e(TAG, "Getting " + what + " error", e))
                        .onErrorComplete(), 1);
    }

    private Flowable<TorrentListState> makeInfoListFlowable() {
        return Flowable.create((emitter) -> {
            var publisher = new Object() {
                final AtomicBoolean scheduled = new AtomicBoolean();
                List<TorrentInfo> last;
                long lastTime;

                /* Runs only on the updater thread */
                void publish() {
                    scheduled.set(false);
                    if (emitter.isCancelled()) {
                        return;
                    }
                    try {
                        var list = engine.makeInfoListSync();
                        long now = SystemClock.elapsedRealtime();
                        /* Between two updates only show real changes: added, removed, paused... */
                        boolean isDue = now - lastTime >= pref.uiRefreshInterval() * 3L / 4;
                        if (isDue ? !list.equals(last) : hasStateChanged(last, list)) {
                            last = list;
                            lastTime = now;
                            emitter.onNext(new TorrentListState.Loaded(list));
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Unable to update the torrent list", e);
                    }
                }

                void schedule(long delay) {
                    if (!emitter.isCancelled() && scheduled.compareAndSet(false, true)) {
                        updater.schedule(this::publish, delay, TimeUnit.MILLISECONDS);
                    }
                }

                void onEvent() {
                    engine.requestTorrentUpdates();
                    schedule(EVENT_UPDATE_DELAY);
                }

                void tick() {
                    if (emitter.isCancelled()) {
                        return;
                    }
                    engine.requestTorrentUpdates();
                    /* Read again each time to apply a changed setting at once */
                    updater.schedule(this::tick, pref.uiRefreshInterval(), TimeUnit.MILLISECONDS);
                }
            };

            TorrentEngineListener listener = new TorrentEngineListener() {
                @Override
                public void onTorrentsUpdated() {
                    publisher.schedule(0);
                }

                @Override
                public void onTorrentAdded(@NonNull String torrentId) {
                    publisher.onEvent();
                }

                @Override
                public void onTorrentLoaded(@NonNull String torrentId) {
                    publisher.onEvent();
                }

                @Override
                public void onTorrentStateChanged(@NonNull String torrentId,
                                                  @NonNull TorrentStateCode prevState,
                                                  @NonNull TorrentStateCode curState) {
                    publisher.onEvent();
                }

                @Override
                public void onTorrentPaused(@NonNull String torrentId) {
                    publisher.onEvent();
                }

                @Override
                public void onTorrentResumed(@NonNull String torrentId) {
                    publisher.onEvent();
                }

                @Override
                public void onTorrentRemoved(@NonNull String torrentId) {
                    publisher.onEvent();
                }

                @Override
                public void onRestoreSessionError(@NonNull String torrentId) {
                    publisher.onEvent();
                }

                @Override
                public void onTorrentError(@NonNull String torrentId, Exception e) {
                    publisher.onEvent();
                }
            };

            emitter.onNext(new TorrentListState.Initial());
            engine.addListener(listener);
            engine.setTorrentRowsChangedListener(() -> publisher.schedule(EVENT_UPDATE_DELAY));
            emitter.setDisposable(Disposable.fromAction(() -> {
                engine.removeListener(listener);
                engine.setTorrentRowsChangedListener(() -> {
                });
            }));
            publisher.schedule(0);
            updater.execute(publisher::tick);
        }, BackpressureStrategy.LATEST);
    }

    private Flowable<String> makeTorrentsDeletedFlowable() {
        return Flowable.create((emitter) -> {
            TorrentEngineListener listener = new TorrentEngineListener() {
                @Override
                public void onTorrentRemoved(@NonNull String id) {
                    if (!emitter.isCancelled())
                        emitter.onNext(id);
                }
            };

            if (!emitter.isCancelled()) {
                engine.addListener(listener);
                emitter.setDisposable(Disposable.fromAction(() ->
                        engine.removeListener(listener)));
            }

        }, BackpressureStrategy.BUFFER);
    }

    private Flowable<SessionStats> makeSessionStatsFlowable() {
        return Flowable.<SessionStats>create((emitter) -> {
            TorrentEngineListener listener = new TorrentEngineListener() {
                @Override
                public void onSessionStats(@NonNull SessionStats newStats) {
                    if (!emitter.isCancelled())
                        emitter.onNext(newStats);
                }
            };

            if (!emitter.isCancelled()) {
                engine.addListener(listener);
                emitter.setDisposable(Disposable.fromAction(() ->
                        engine.removeListener(listener)));
            }

        }, BackpressureStrategy.LATEST).distinctUntilChanged();
    }
}
