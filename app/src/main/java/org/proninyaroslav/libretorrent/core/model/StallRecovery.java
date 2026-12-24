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
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.proninyaroslav.libretorrent.core.BatteryGuard;
import org.proninyaroslav.libretorrent.core.model.data.TorrentInfo.PeerSearch;
import org.proninyaroslav.libretorrent.core.model.data.TrackerInfo;
import org.proninyaroslav.libretorrent.core.model.session.TorrentDownload;
import org.proninyaroslav.libretorrent.core.model.session.TorrentSession;
import org.proninyaroslav.libretorrent.core.model.session.TorrentSnapshot;
import org.proninyaroslav.libretorrent.core.settings.SettingsRepository;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/*
 * Gets downloads going again that make no progress, and reconnects when the network comes back.
 *
 * Everything runs on one own thread, away from the interface and from the engine's events.
 * Paused, queued, checked and finished torrents are never touched, and nothing is rechecked.
 */

final class StallRecovery {
    private static final String TAG = StallRecovery.class.getSimpleName();

    private static final long CHECK_INTERVAL = 5; /* s */
    private static final long SAVE_PEERS_INTERVAL = 60000; /* ms */
    /* Wi-Fi reports itself as connected slightly before it really works */
    private static final long NETWORK_SETTLE_TIME = 3; /* s */
    /* The first attempt after 3 minutes without progress, then less and less often */
    private static final long[] RETRY_AFTER_MINUTES = {3, 5, 10, 20, 30};
    private static final long SEARCH_CHECK_INTERVAL = 1; /* s */
    private static final long MIN_SEARCH_TIME = 4000; /* ms */
    private static final long MAX_SEARCH_TIME = 30000; /* ms */
    /* How long the result stays, if the torrent isn't stalled */
    private static final long RESULT_TIME = 15000; /* ms */

    private static final class Search {
        final long startTime = SystemClock.elapsedRealtime();
        volatile PeerSearch state = PeerSearch.SEARCHING;
        volatile long doneTime;
    }

    private static final class Watch {
        long arrivedBytes = -1;
        long nextRetry;
        long nextSavePeers;
        int attempts;
    }

    private final TorrentSession session;
    private final SettingsRepository pref;
    private final ConnectivityManager connectivity;
    private final Map<String, Watch> watched = new HashMap<>();
    private final Set<String> stalled = ConcurrentHashMap.newKeySet();
    private final Map<String, Search> searches = new ConcurrentHashMap<>();
    private final Context appContext;
    private ScheduledExecutorService worker;
    private ConnectivityManager.NetworkCallback networkCallback;
    @Nullable
    private volatile Network currentNetwork;
    /* False until the first network is known: the engine has just connected through it by itself */
    private volatile boolean networkKnown;

    StallRecovery(@NonNull Context appContext, @NonNull TorrentSession session, @NonNull SettingsRepository pref) {
        this.appContext = appContext;
        this.session = session;
        this.pref = pref;
        connectivity = (ConnectivityManager) appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    boolean isStalled(@NonNull String id) {
        return stalled.contains(id);
    }

    @NonNull
    PeerSearch getSearch(@NonNull String id) {
        var search = searches.get(id);
        return search == null ? PeerSearch.NONE : search.state;
    }

    /*
     * Asks the trackers and DHT for peers now. Trackers that were asked a moment ago are asked as soon
     * as they allow it
     */

    synchronized void searchPeers(@NonNull List<String> ids) {
        if (worker == null) {
            return;
        }
        for (var id : ids) {
            showSearch(id);
        }
        session.notifyTorrentsUpdated();
        worker.execute(() -> guard(() -> {
            for (var id : ids) {
                var task = session.getTask(id);
                if (task != null) {
                    task.requestTrackerAnnounce();
                }
            }
        }));
    }

    private void showSearch(String id) {
        searches.put(id, new Search());
    }

    private void updateSearches() {
        long now = SystemClock.elapsedRealtime();
        boolean changed = false;
        for (var entry : searches.entrySet()) {
            String id = entry.getKey();
            var search = entry.getValue();
            var task = session.getTask(id);
            var snapshot = session.getSnapshot(id);
            if (task == null || snapshot == null || snapshot.paused()) {
                changed |= searches.remove(id, search);
            } else if (search.state != PeerSearch.SEARCHING) {
                if (now - search.doneTime > RESULT_TIME && !stalled.contains(id)) {
                    changed |= searches.remove(id, search);
                }
            } else if (now - search.startTime >= MIN_SEARCH_TIME) {
                boolean updating = false;
                boolean answered = false;
                for (var tracker : task.getTrackerInfoList()) {
                    updating |= tracker.status == TrackerInfo.Status.UPDATING;
                    answered |= tracker.status == TrackerInfo.Status.WORKING;
                }
                if (updating && now - search.startTime < MAX_SEARCH_TIME) {
                    continue;
                }
                search.doneTime = now;
                if (snapshot.totalPeers() > 0) {
                    search.state = PeerSearch.PEERS_FOUND;
                } else {
                    search.state = answered ? PeerSearch.NO_PEERS : PeerSearch.NO_ANSWER;
                }
                changed = true;
            }
        }
        if (changed) {
            session.notifyTorrentsUpdated();
        }
    }

    synchronized void start() {
        stop();

        worker = Executors.newSingleThreadScheduledExecutor((r) -> {
            var t = new Thread(r, "StallRecovery");
            t.setDaemon(true);
            return t;
        });
        worker.scheduleWithFixedDelay(() -> guard(this::check),
                CHECK_INTERVAL, CHECK_INTERVAL, TimeUnit.SECONDS);
        worker.scheduleWithFixedDelay(() -> guard(this::updateSearches),
                SEARCH_CHECK_INTERVAL, SEARCH_CHECK_INTERVAL, TimeUnit.SECONDS);

        currentNetwork = null;
        networkKnown = false;
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                boolean isFirst = !networkKnown;
                boolean isSame = network.equals(currentNetwork);
                networkKnown = true;
                currentNetwork = network;
                if (!isFirst && !isSame) {
                    onNetworkBack(network);
                }
            }

            @Override
            public void onBlockedStatusChanged(@NonNull Network network, boolean blocked) {
                Log.i(TAG, blocked ? "Network blocked by Android" : "Network not blocked");
                if (blocked) {
                    BatteryGuard.onNetworkBlocked(appContext);
                }
            }

            @Override
            public void onLost(@NonNull Network network) {
                Log.i(TAG, "Network lost");
                networkKnown = true;
                if (network.equals(currentNetwork)) {
                    currentNetwork = null;
                }
            }
        };
        try {
            connectivity.registerDefaultNetworkCallback(networkCallback);
        } catch (RuntimeException e) {
            Log.e(TAG, "Unable to watch the network", e);
            networkCallback = null;
        }
    }

    synchronized void stop() {
        if (networkCallback != null) {
            connectivity.unregisterNetworkCallback(networkCallback);
            networkCallback = null;
        }
        if (worker != null) {
            worker.shutdownNow();
            worker = null;
        }
        stalled.clear();
        searches.clear();
    }

    private synchronized void onNetworkBack(Network network) {
        if (worker == null) {
            return;
        }
        worker.schedule(() -> guard(() -> {
            /* Changed again in the meantime: the newer event takes care of it */
            if (network.equals(currentNetwork)) {
                reconnectAll();
            }
        }), NETWORK_SETTLE_TIME, TimeUnit.SECONDS);
    }

    private static void guard(Runnable r) {
        try {
            r.run();
        } catch (Exception e) {
            /* An exception would silently end all further checks */
            Log.e(TAG, "Stall recovery error", e);
        }
    }

    private void reconnectAll() {
        if (!pref.stallRecovery() || !session.isRunning()) {
            return;
        }
        Log.i(TAG, "New network, reconnecting");
        session.reopenNetworkSockets();
        long now = SystemClock.elapsedRealtime();
        for (var task : session.getTasks()) {
            var snapshot = session.getSnapshot(task.getTorrentId());
            if (snapshot == null) {
                continue;
            }
            switch (snapshot.stateCode()) {
                case DOWNLOADING, DOWNLOADING_METADATA, SEEDING -> {
                    task.reconnect();
                    var watch = watched.get(task.getTorrentId());
                    if (watch != null) {
                        /* Start over: earlier attempts failed because there was no network */
                        watch.attempts = 0;
                        watch.nextRetry = now + retryDelay(0);
                    }
                }
                default -> {
                }
            }
        }
    }

    private void check() {
        if (!pref.stallRecovery() || !session.isRunning()) {
            watched.clear();
            stalled.clear();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        var existing = new HashSet<String>();
        for (var task : session.getTasks()) {
            String id = task.getTorrentId();
            var snapshot = session.getSnapshot(id);
            if (snapshot != null && isDownloading(snapshot)) {
                existing.add(id);
                check(id, task, snapshot, now);
            }
        }
        /* Paused, finished or removed. When resumed, the time starts from the beginning */
        watched.keySet().retainAll(existing);
        stalled.retainAll(existing);
    }

    private void check(String id, TorrentDownload task, TorrentSnapshot snapshot, long now) {
        var watch = watched.get(id);
        if (watch == null) {
            watch = new Watch();
            watched.put(id, watch);
        }
        long arrived = snapshot.arrivedBytes();
        if (arrived < watch.arrivedBytes) {
            /* The torrent was loaded again and counts from zero */
            watch.arrivedBytes = -1;
        }
        if (arrived > watch.arrivedBytes) {
            watch.arrivedBytes = arrived;
            watch.attempts = 0;
            watch.nextRetry = now + retryDelay(0);
            if (stalled.remove(id)) {
                searches.remove(id);
                Log.i(TAG, id + " continues");
            }
            if (now >= watch.nextSavePeers && snapshot.connectedPeers() > 0) {
                watch.nextSavePeers = now + SAVE_PEERS_INTERVAL;
                task.rememberPeers();
            }
        } else if (now >= watch.nextRetry) {
            stalled.add(id);
            watch.attempts++;
            watch.nextRetry = now + retryDelay(watch.attempts);
            if (networkKnown && currentNetwork == null) {
                Log.i(TAG, id + " is stalled, but there is no network");
                return;
            }
            Log.i(TAG, id + " is stalled, attempt " + watch.attempts);
            showSearch(id);
            task.reconnect();
        }
    }

    private static boolean isDownloading(TorrentSnapshot snapshot) {
        return switch (snapshot.stateCode()) {
            case DOWNLOADING, DOWNLOADING_METADATA -> true;
            default -> false;
        };
    }

    private static long retryDelay(int attempts) {
        long minutes = RETRY_AFTER_MINUTES[Math.min(attempts, RETRY_AFTER_MINUTES.length - 1)];
        /* For testing: minutes become 6 seconds. Turned on only through adb */
        return minutes * (Log.isLoggable("GRSTALL", Log.DEBUG) ? 6000 : 60000);
    }
}
