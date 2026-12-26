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

package org.proninyaroslav.libretorrent.service;

import androidx.annotation.NonNull;
import android.os.SystemClock;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.net.wifi.WifiManager;
import android.app.ActivityManager;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import org.proninyaroslav.libretorrent.MainActivity;
import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.RepositoryHelper;
import org.proninyaroslav.libretorrent.core.filter.TorrentFilter;
import org.proninyaroslav.libretorrent.core.model.TorrentEngine;
import org.proninyaroslav.libretorrent.core.model.TorrentEngineListener;
import org.proninyaroslav.libretorrent.core.model.TorrentInfoProvider;
import org.proninyaroslav.libretorrent.core.model.data.SessionStats;
import org.proninyaroslav.libretorrent.core.model.data.TorrentInfo;
import org.proninyaroslav.libretorrent.core.model.data.TorrentListState;
import org.proninyaroslav.libretorrent.core.model.data.TorrentStateCode;
import org.proninyaroslav.libretorrent.core.settings.SettingsRepository;
import org.proninyaroslav.libretorrent.core.sorting.TorrentSortingComparator;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.receiver.NotificationReceiver;
import org.proninyaroslav.libretorrent.ui.TopBar;
import org.proninyaroslav.libretorrent.ui.TorrentNotifier;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.BehaviorSubject;
import io.reactivex.rxjava3.subjects.PublishSubject;

public class TorrentService extends Service {
    private static final String TAG = TorrentService.class.getSimpleName();

    private static final int SERVICE_STARTED_NOTIFICATION_ID = -1;
    /* Keep awake a bit longer: a short pause between two transfers is normal */
    private static final long AWAKE_TIME_AFTER_TRANSFER = 60000; /* ms */
    public static final String ACTION_SHUTDOWN = "org.proninyaroslav.libretorrent.services.TorrentService.ACTION_SHUTDOWN";
    public static final String ACTION_RESTART_FOREGROUND_NOTIFICATION = "org.proninyaroslav.libretorrent.services.TorrentService.ACTION_RESTART_FOREGROUND_NOTIFICATION";

    private static final SessionStats EMPTY_STATS = new SessionStats(0, 0, 0, 0, 0, -1);

    private final AtomicBoolean isAlreadyRunning = new AtomicBoolean();
    /* For the pause action button of foreground notify */
    private NotificationCompat.Builder foregroundNotify;
    private Disposable foregroundDisposable;
    /* What a button of the notification has started. Android draws the buttons, so words show it */
    private enum NotifyAction {NONE, PAUSING, RESUMING, RESUMED}
    private static final long NOTIFY_ACTION_TIMEOUT = 10000; /* ms */
    private static final long NOTIFY_RESUMED_TIME = 4000; /* ms */
    private NotifyAction notifyAction = NotifyAction.NONE;
    private boolean isAllPaused = false;
    /* The notification lists only some of the torrents, but its buttons act on all of them */
    private record NotifyState(List<TorrentInfo> all, List<TorrentInfo> shown, @Nullable SessionStats stats) {
        static final NotifyState EMPTY = new NotifyState(List.of(), List.of(), null);
    }
    private NotifyState notifyState = NotifyState.EMPTY;
    private final Handler notifyHandler = new Handler(Looper.getMainLooper());
    private final Runnable endNotifyAction = () -> setNotifyAction(NotifyAction.NONE, 0);
    private boolean isNetworkOnline = false;
    private TorrentInfoProvider stateProvider;
    private TorrentEngine engine;
    private SettingsRepository pref;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private long lastTransferTime = 0;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);
    private final AtomicBoolean shutDownNotifyShow = new AtomicBoolean(false);
    private final PublishSubject<Boolean> forceSortAndFilter = PublishSubject.create();
    private TorrentFilter itemsFilter;
    private TorrentSortingComparator itemsSorting;
    private final BehaviorSubject<Boolean> combinedPauseButtonState =
            BehaviorSubject.createDefault(false);

    PendingIntent shutdownPendingIntent;
    PendingIntent pauseButtonPendingIntent;
    PendingIntent resumeButtonPendingIntent;
    PendingIntent pauseResumePendingIntent;

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        pref = RepositoryHelper.getSettingsRepository(getApplicationContext());
        engine = TorrentEngine.getInstance(getApplicationContext());
        stateProvider = TorrentInfoProvider.getInstance(getApplicationContext());

        initPendingIntents();
        makeForegroundNotify();
    }

    private void init() {
        Log.i(TAG, "Start " + TAG);

        makeForegroundNotify();
        subscribeCombinedPauseButtonState();
        setFilterAndSorting();
        subscribeForceSortAndFilter();

        disposables.add(pref.observeSettingsChanged()
                .subscribe(this::handleSettingsChanged));


        engine.doStart();
        engine.addListener(engineListener);

        startUpdateForegroundNotify();
    }

    private void setFilterAndSorting() {
        itemsFilter = Utils.getForegroundNotifyFilter(this, pref);
        itemsSorting = Utils.getForegroundNotifySorting(this, pref);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();

        Log.i(TAG, "Stop " + TAG);
        notifyHandler.removeCallbacks(endNotifyAction);
    }

    private void shutdown() {
        /* Guard against duplicate/concurrent shutdown requests racing engine.doStop() */
        if (shuttingDown.getAndSet(true)) {
            return;
        }

        disposables.add(Completable.fromRunnable(this::stopEngine)
                .subscribeOn(Schedulers.computation())
                .subscribe());
        new Thread(this::ensureStopped, "EnsureStopped").start();
    }

    /*
     * Exit was pressed while the engine was still starting, or it didn't answer in time
     */

    private void ensureStopped() {
        boolean wasRunning = engine.isRunning();
        for (int i = 0; i < 40; i++) {
            SystemClock.sleep(500);
            if (!isAlreadyRunning.get()) {
                return;
            }
            if (!wasRunning && engine.isRunning()) {
                wasRunning = true;
                engine.doStop();
            }
        }
        Log.w(TAG, "The engine did not stop in time");
        new Handler(Looper.getMainLooper()).post(this::stopService);
    }

    private void stopEngine() {
        forceClearForeground();
        engine.doStop();
    }

    private void stopService() {
        disposables.clear();
        engine.removeListener(engineListener);
        setKeepAwake(false);

        isAlreadyRunning.set(false);
        stopForeground(true);
        stopSelf();

        if (shuttingDown.get()) {
            endProcess();
        }
    }

    /*
     * After Exit nothing may stay in memory. Everything is already saved and stopped here.
     */

    private void endProcess() {
        var appContext = getApplicationContext();
        new Thread(() -> {
            engine.waitUntilSaved();
            SystemClock.sleep(500);
            /* The app could be opened again in the meantime */
            if (getTasks(appContext).isEmpty()) {
                Process.killProcess(Process.myPid());
            }
        }, "EndProcess").start();
    }

    private static List<ActivityManager.AppTask> getTasks(Context context) {
        return ((ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE)).getAppTasks();
    }

    /*
     * The app was swiped away from the list of recent apps
     */

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        Log.i(TAG, "The app was swiped away");
        exit();
    }

    private void exit() {
        for (var task : getTasks(getApplicationContext())) {
            task.finishAndRemoveTask();
        }
        if (isAlreadyRunning.get()) {
            shutdown();
        } else {
            /*
             * The engine was never started in this service instance (init() hasn't run,
             * so engineListener isn't registered), so onSessionStopped will never fire.
             * There's nothing to stop, so terminate immediately instead of waiting forever.
             */
            stopForeground(true);
            stopSelf();
            endProcess();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = null;
        if (intent != null)
            action = intent.getAction();

        /* Handle shutdown actions before init service */
        if (action != null) {
            int ret = handleShutdownActions(action);
            if (ret >= 0)
                return ret;
        }

        /* The first start */
        if (isAlreadyRunning.compareAndSet(false, true))
            init();

        if (action != null)
            handleActions(action);

        /* Never restarted by the system on its own */
        return START_NOT_STICKY;
    }

    private int handleShutdownActions(String action) {
        return switch (action) {
            case NotificationReceiver.NOTIFY_ACTION_SHUTDOWN_APP, ACTION_SHUTDOWN -> {
                exit();
                yield START_NOT_STICKY;
            }
            case ACTION_RESTART_FOREGROUND_NOTIFICATION -> {
                makeForegroundNotify();
                yield START_NOT_STICKY;
            }
            default -> -1;
        };

    }

    private void handleActions(String action) {
        switch (action) {
            case NotificationReceiver.NOTIFY_ACTION_PAUSE_ALL:
                engine.pauseAll();
                showNotifyAction(NotifyAction.PAUSING);
                break;
            case NotificationReceiver.NOTIFY_ACTION_RESUME_ALL:
                engine.resumeAll();
                showNotifyAction(NotifyAction.RESUMING);
                break;
            case NotificationReceiver.NOTIFY_ACTION_PAUSE_RESUME_ALL:
                boolean paused = combinedPauseButtonState.getValue();
                if (paused) {
                    engine.resumeAll();
                } else {
                    engine.pauseAll();
                }
                combinedPauseButtonState.onNext(!paused);
                break;
        }
    }

    /*
     * CPU and Wi-Fi stay awake only while something is transferred
     */

    private void updateKeepAwake(@NonNull List<TorrentInfo> torrents) {
        long now = SystemClock.elapsedRealtime();
        for (var torrent : torrents) {
            boolean isTransferring = switch (torrent.stateCode) {
                case DOWNLOADING, DOWNLOADING_METADATA, CHECKING -> true;
                case SEEDING -> torrent.peers > 0 || torrent.uploadSpeed > 0;
                default -> false;
            };
            if (isTransferring) {
                lastTransferTime = now;
                break;
            }
        }
        setKeepAwake(pref.cpuDoNotSleep()
                && !shuttingDown.get()
                && lastTransferTime > 0
                && now - lastTransferTime < AWAKE_TIME_AFTER_TRANSFER);
    }

    @SuppressLint("WakelockTimeout")
    private synchronized void setKeepAwake(boolean enable) {
        if (wakeLock == null) {
            var pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GreenRoom:transfer");
            wakeLock.setReferenceCounted(false);
            var wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "GreenRoom:transfer");
            wifiLock.setReferenceCounted(false);
        }
        if (enable && !wakeLock.isHeld()) {
            wakeLock.acquire();
            wifiLock.acquire();
        } else if (!enable && wakeLock.isHeld()) {
            wakeLock.release();
            wifiLock.release();
        }
    }

    private final TorrentEngineListener engineListener = new TorrentEngineListener() {
        @Override
        public void onSessionStopped() {
            Log.i(TAG, "Session stopped");
            stopService();
        }
    };

    private void handleSettingsChanged(String key) {
        if (key.equals(getString(R.string.pref_key_cpu_do_not_sleep))) {
            disposables.add(stateProvider.getInfoListSingle()
                    .subscribe(this::updateKeepAwake, (e) -> Log.e(TAG, "Unable to get torrents", e)));
        } else if (key.equals(getString(R.string.pref_key_foreground_notify_status_filter)) ||
                key.equals(getString(R.string.pref_key_foreground_notify_sorting))) {
            setFilterAndSorting();
            forceSortAndFilter.onNext(true);
        } else if (key.equals(getString(R.string.pref_key_foreground_notify_combined_pause_button))) {
            updateForegroundNotifyActions(pref.foregroundNotifyCombinedPauseButton());
        }
    }

    private void startUpdateForegroundNotify() {
        if (shuttingDown.get() || foregroundNotify == null) {
            return;
        }

        /*
         * One notification update per list update. Speeds come from the same list,
         * so there is nothing to ask the engine for.
         */
        foregroundDisposable = Flowable.combineLatest(
                        stateProvider.observeInfoList(),
                        /* Also when nothing changes, to release the locks */
                        Flowable.interval(0, AWAKE_TIME_AFTER_TRANSFER, TimeUnit.MILLISECONDS)
                                .onBackpressureLatest(),
                        (state, tick) -> state
                )
                .observeOn(Schedulers.single(), false, 1)
                .map((state) -> {
                    var all = state instanceof TorrentListState.Loaded loaded
                            ? loaded.list()
                            : new ArrayList<TorrentInfo>(0);
                    if (state instanceof TorrentListState.Loaded) {
                        updateKeepAwake(all);
                    }
                    return all;
                })
                .withLatestFrom(
                        stateProvider.observeSessionStats().startWithItem(EMPTY_STATS),
                        (list, stats) -> new NotifyState(list, filterForNotify(list), stats)
                )
                .observeOn(AndroidSchedulers.mainThread(), false, 1)
                .subscribe(this::updateForegroundNotify,
                        (Throwable t) -> Log.e(TAG, "Getting torrents info error: "
                                + Log.getStackTraceString(t))
                );
    }

    private List<TorrentInfo> filterForNotify(List<TorrentInfo> list) throws Throwable {
        var res = new ArrayList<TorrentInfo>();
        for (var info : list) {
            if (itemsFilter.test(info)) {
                res.add(info);
            }
        }
        res.sort(itemsSorting);
        return res;
    }

    private Disposable getInfoListSingle() {
        return Single.zip(
                        stateProvider.getInfoListSingle(),
                        stateProvider.getSessionStatsSingle(),
                        (list, stats) -> new NotifyState(list, filterForNotify(list), stats)
                )
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::updateForegroundNotify,
                        (Throwable t) -> Log.e(TAG, "Getting torrents info error: "
                                + Log.getStackTraceString(t))
                );
    }

    private void subscribeForceSortAndFilter() {
        disposables.add(forceSortAndFilter
                .filter((force) -> force)
                .observeOn(Schedulers.io())
                .subscribe((force) -> disposables.add(getInfoListSingle())));
    }

    private void subscribeCombinedPauseButtonState() {
        disposables.add(combinedPauseButtonState
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((paused) -> updateForegroundNotifyActions(
                        pref.foregroundNotifyCombinedPauseButton()
                )));
    }

    private void forceClearForeground() {
        disposables.add(Completable.fromRunnable(() ->
                        updateForegroundNotify(NotifyState.EMPTY))
                .subscribeOn(AndroidSchedulers.mainThread())
                .subscribe());
    }

    private void stopUpdateForegroundNotify() {
        if (foregroundDisposable != null)
            foregroundDisposable.dispose();
    }

    /*
     * Right after a button was tapped, without waiting for the torrents
     */

    private void showNotifyAction(NotifyAction action) {
        if (notifyState.all.isEmpty() || shuttingDown.get()) {
            return;
        }
        setNotifyAction(action, NOTIFY_ACTION_TIMEOUT);
    }

    private void setNotifyAction(NotifyAction action, long time) {
        notifyAction = action;
        notifyHandler.removeCallbacks(endNotifyAction);
        if (time > 0) {
            notifyHandler.postDelayed(endNotifyAction, time);
        }
        updateForegroundNotify(notifyState);
    }

    /*
     * Compares what was asked for with what the torrents really do
     */

    private void checkNotifyAction(List<TorrentInfo> torrents) {
        boolean hasPaused = false;
        boolean hasRunning = false;
        for (var torrent : torrents) {
            switch (torrent.stateCode) {
                case PAUSED -> hasPaused = true;
                case FINISHED, STOPPED -> {
                }
                default -> hasRunning = true;
            }
        }
        isAllPaused = hasPaused && !hasRunning;
        if (notifyAction == NotifyAction.PAUSING && isAllPaused) {
            notifyAction = NotifyAction.NONE;
            notifyHandler.removeCallbacks(endNotifyAction);
        } else if (notifyAction == NotifyAction.RESUMING && !hasPaused) {
            notifyAction = NotifyAction.RESUMED;
            notifyHandler.removeCallbacks(endNotifyAction);
            notifyHandler.postDelayed(endNotifyAction, NOTIFY_RESUMED_TIME);
        }
    }

    /*
     * null if there is nothing special to say
     */

    @Nullable
    private String getNotifyActionText() {
        return switch (notifyAction) {
            case PAUSING -> getString(R.string.notify_pausing);
            case RESUMING -> getString(R.string.notify_resuming);
            case RESUMED -> getString(R.string.notify_all_resumed);
            case NONE -> isAllPaused ? getString(R.string.notify_all_paused) : null;
        };
    }

    private void makeForegroundNotify() {
        /* For starting main activity after click */
        Intent startupIntent = new Intent(getApplicationContext(), MainActivity.class);
        startupIntent.setAction(Intent.ACTION_MAIN);
        startupIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        startupIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);

        PendingIntent startupPendingIntent = PendingIntent.getActivity(getApplicationContext(), 0, startupIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        foregroundNotify = new NotificationCompat.Builder(getApplicationContext(),
                TorrentNotifier.FOREGROUND_NOTIFY_CHAN_ID)
                .setSmallIcon(R.drawable.ic_app_notification)
                /* Also the color of the buttons. Android makes it darker or brighter if necessary */
                .setColor(getColor(R.color.notification))
                .setContentIntent(startupPendingIntent)
                .setContentTitle(getString(R.string.app_running_in_the_background))
                .setTicker(getString(R.string.app_running_in_the_background))
                .setWhen(System.currentTimeMillis());

        setForegroundNotifyActions(pref.foregroundNotifyCombinedPauseButton());
        foregroundNotify.setCategory(Notification.CATEGORY_SERVICE);

        /* Disallow killing the service process by system */
        startForegroundNotification(foregroundNotify.build());
    }

    private void updateForegroundNotify(NotifyState state) {
        if ((shuttingDown.get() && shutDownNotifyShow.get()) || foregroundNotify == null) {
            return;
        }

        isNetworkOnline = Utils.checkConnectivity(getApplicationContext());

        if (shuttingDown.get()) {
            shutdownPendingIntent.cancel();
            stopUpdateForegroundNotify();

            shutDownNotifyShow.set(true);

            String shuttingDownStr = getString(R.string.notify_shutting_down);
            foregroundNotify.setStyle(null);
            foregroundNotify.setContentText(null);
            foregroundNotify.setTicker(shuttingDownStr);
            foregroundNotify.setContentTitle(shuttingDownStr);
        } else {
            notifyState = state;
            checkNotifyAction(state.all);
            setForegroundNotifyActions(pref.foregroundNotifyCombinedPauseButton());
            makeDetailNotifyInboxStyle(state.shown, state.stats);
        }
        /* Disallow killing the service process by system */
        startForegroundNotification(foregroundNotify.build());
    }

    private void startForegroundNotification(Notification notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(SERVICE_STARTED_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(SERVICE_STARTED_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(SERVICE_STARTED_NOTIFICATION_ID, notification);
        }
    }

    private void makeDetailNotifyInboxStyle(List<TorrentInfo> stateList, @Nullable SessionStats sessionStats) {
        var isNetworkOnlineText = isNetworkOnline
                ? getString(R.string.network_online)
                : getString(R.string.network_offline);
        String defaultContentText;
        if (sessionStats == null) {
            defaultContentText = isNetworkOnline
                    ? getString(R.string.network_online)
                    : getString(R.string.network_offline);
        } else {
            defaultContentText = getString(R.string.notify_total,
                    /* The last numbers before a pause are not updated anymore */
                    isAllPaused ? TopBar.formatSpeeds(0, 0)
                            : TopBar.formatSpeeds(sessionStats.downloadSpeed, sessionStats.uploadSpeed),
                    isNetworkOnlineText);
        }

        if (stateList.isEmpty()) {
            var actionText = getNotifyActionText();
            var title = actionText == null ? getString(R.string.app_running_in_the_background) : actionText;
            if (actionText != null) {
                defaultContentText = getString(R.string.torrent_count_notify_template, 0, notifyState.all.size())
                        + " \u2022 " + defaultContentText;
            }
            foregroundNotify.setStyle(null);
            foregroundNotify.setContentTitle(title);
            foregroundNotify.setContentText(defaultContentText);
            foregroundNotify.setTicker(title);
            return;
        }
        var inboxStyle = new NotificationCompat.InboxStyle();
        var downloadingTorrents = new ArrayList<TorrentInfo>();

        for (var state : stateList) {
            if (state == null) {
                continue;
            }

            var code = state.stateCode;
            if (code == TorrentStateCode.DOWNLOADING) {
                downloadingTorrents.add(state);
                inboxStyle.addLine(getString(R.string.notify_downloading,
                        state.progress,
                        TopBar.formatSpeeds(state.downloadSpeed, state.uploadSpeed),
                        state.name)
                );
            } else if (code == TorrentStateCode.SEEDING) {
                inboxStyle.addLine(getString(R.string.notify_seeding,
                        getString(R.string.torrent_status_seeding),
                        TopBar.formatSpeeds(state.downloadSpeed, state.uploadSpeed),
                        state.name));
            } else {
                var stateString = switch (code) {
                    case PAUSED -> getString(R.string.torrent_status_paused);
                    case QUEUED -> getString(R.string.torrent_status_queued);
                    case FINISHED -> getString(R.string.torrent_status_finished);
                    case STOPPED -> getString(R.string.torrent_status_stopped);
                    case CHECKING -> getString(R.string.torrent_status_checking);
                    case DOWNLOADING_METADATA ->
                            getString(R.string.torrent_status_downloading_metadata);
                    default -> "";
                };
                inboxStyle.addLine(getString(R.string.other_torrent_notify_template, stateString, state.name));
            }
        }

        var defaultContentTitle = getString(R.string.torrent_count_notify_template,
                downloadingTorrents.size(), stateList.size());
        String contentTitle, contentText;
        if (downloadingTorrents.size() == 1) {
            var state = downloadingTorrents.get(0);
            contentTitle = state.name;
            contentText = getString(R.string.notify_downloading_single,
                    state.progress,
                    TopBar.formatSpeeds(state.downloadSpeed, state.uploadSpeed));
        } else {
            contentTitle = defaultContentTitle;
            contentText = defaultContentText;
        }
        String actionText = getNotifyActionText();
        if (actionText != null) {
            contentText = contentTitle + " \u2022 " + contentText;
            contentTitle = actionText;
            defaultContentTitle = actionText + " \u2022 " + defaultContentTitle;
        }
        foregroundNotify.setContentTitle(contentTitle);
        foregroundNotify.setContentText(contentText);
        foregroundNotify.setTicker(contentTitle);

        inboxStyle.setBigContentTitle(defaultContentTitle);

        foregroundNotify.setStyle(inboxStyle);
    }

    private void setForegroundNotifyActions(boolean combinedPauseButton) {
        foregroundNotify.clearActions();

        if (combinedPauseButton) {
            boolean paused = combinedPauseButtonState.getValue();
            foregroundNotify.addAction(
                    new NotificationCompat.Action.Builder(
                            paused ? R.drawable.ic_play_arrow_24px : R.drawable.ic_pause_24px,
                            paused ? getString(R.string.resume_all) : getString(R.string.pause_all),
                            pauseResumePendingIntent
                    ).build()
            );
        } else {
            foregroundNotify.addAction(
                    new NotificationCompat.Action.Builder(
                            R.drawable.ic_pause_24px,
                            getString(notifyAction == NotifyAction.PAUSING ? R.string.notify_pausing
                                    : notifyAction == NotifyAction.NONE && isAllPaused ? R.string.notify_all_paused
                                    : R.string.pause_all),
                            pauseButtonPendingIntent
                    ).build()
            );
            foregroundNotify.addAction(
                    new NotificationCompat.Action.Builder(
                            R.drawable.ic_play_arrow_24px,
                            getString(notifyAction == NotifyAction.RESUMING ? R.string.notify_resuming
                                    : notifyAction == NotifyAction.RESUMED ? R.string.notify_all_resumed
                                    : R.string.resume_all),
                            resumeButtonPendingIntent
                    ).build()
            );
        }
        foregroundNotify.addAction(
                new NotificationCompat.Action.Builder(
                        R.drawable.ic_power_settings_new_24px,
                        getString(R.string.exit),
                        shutdownPendingIntent
                ).build()
        );
    }

    void updateForegroundNotifyActions(boolean combinedPauseButton) {
        setForegroundNotifyActions(combinedPauseButton);
        startForegroundNotification(foregroundNotify.build());
    }

    private void initPendingIntents() {
        Intent shutdownIntent = new Intent(getApplicationContext(), TorrentService.class);
        shutdownIntent.setAction(NotificationReceiver.NOTIFY_ACTION_SHUTDOWN_APP);
        shutdownPendingIntent = PendingIntent.getService(getApplicationContext(), 0,
                shutdownIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent pauseButtonIntent = new Intent(getApplicationContext(), NotificationReceiver.class);
        pauseButtonIntent.setAction(NotificationReceiver.NOTIFY_ACTION_PAUSE_ALL);
        pauseButtonPendingIntent = PendingIntent.getBroadcast(
                getApplicationContext(), 0, pauseButtonIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent resumeButtonIntent = new Intent(getApplicationContext(), NotificationReceiver.class);
        resumeButtonIntent.setAction(NotificationReceiver.NOTIFY_ACTION_RESUME_ALL);
        resumeButtonPendingIntent = PendingIntent.getBroadcast(getApplicationContext(), 0,
                resumeButtonIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent pauseResumeButtonIntent = new Intent(getApplicationContext(), NotificationReceiver.class);
        pauseResumeButtonIntent.setAction(NotificationReceiver.NOTIFY_ACTION_PAUSE_RESUME_ALL);
        pauseResumePendingIntent = PendingIntent.getBroadcast(
                getApplicationContext(), 0, pauseResumeButtonIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

    }
}
