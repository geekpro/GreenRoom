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

package org.proninyaroslav.libretorrent;

import com.google.android.material.snackbar.Snackbar;
import org.proninyaroslav.libretorrent.core.BatteryGuard;
import androidx.appcompat.app.AlertDialog;
import android.content.ActivityNotFoundException;
import org.proninyaroslav.libretorrent.core.exception.DecodeException;
import org.proninyaroslav.libretorrent.core.exception.FetchLinkException;
import org.proninyaroslav.libretorrent.core.exception.TorrentAlreadyExistsException;
import org.proninyaroslav.libretorrent.core.model.TorrentEngine;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.FileNotFoundException;
import java.util.Locale;
import java.util.function.ToIntFunction;
import java.util.regex.Pattern;
import android.widget.Toast;
import android.util.Log;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavController;
import androidx.navigation.NavOptions;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.navigation.fragment.NavHostFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.proninyaroslav.libretorrent.core.RepositoryHelper;
import org.proninyaroslav.libretorrent.core.settings.SettingsRepository;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.databinding.DialogLinkifyTextBinding;
import org.proninyaroslav.libretorrent.receiver.NotificationReceiver;
import org.proninyaroslav.libretorrent.ui.NavBarFragment;
import org.proninyaroslav.libretorrent.ui.NavBarFragmentDirections;
import org.proninyaroslav.libretorrent.ui.PermissionDeniedDialog;
import org.proninyaroslav.libretorrent.ui.PermissionManager;
import org.proninyaroslav.libretorrent.ui.TopBar;
import org.proninyaroslav.libretorrent.core.model.data.TorrentListState;
import org.proninyaroslav.libretorrent.ui.base.ThemeActivity;
import org.proninyaroslav.libretorrent.ui.home.HomeViewModel;

public class MainActivity extends ThemeActivity {
    private static final String TAG = MainActivity.class.getSimpleName();

    private static final String KEY_PERMISSION_DENIED_DIALOG_REQUEST = TAG + "_permission_denied";

    public static final String ACTION_ADD_TORRENT_SHORTCUT = "org.proninyaroslav.libretorrent.ADD_TORRENT_SHORTCUT";
    public static final String ACTION_OPEN_TORRENT_DETAILS = "org.proninyaroslav.libretorrent.ACTION_OPEN_TORRENT_DETAILS";
    public static final String KEY_TORRENT_ID = "torrent_id";

    private static final Pattern MAGNET_PATTERN =
            Pattern.compile("magnet:\\?\\S+", Pattern.CASE_INSENSITIVE);
    private static final Pattern WEB_PATTERN =
            Pattern.compile("https?://\\S+", Pattern.CASE_INSENSITIVE);

    private NavController navController;
    private HomeViewModel viewModel;
    private PermissionManager permissionManager;
    private SettingsRepository pref;
    private TopBar topBar;
    @Nullable
    private AlertDialog batteryDialog;
    private final CompositeDisposable disposables = new CompositeDisposable();

    @NonNull
    public NavController getRootNavController() {
        return navController;
    }

    @Nullable
    public NavBarFragment findNavBarFragment(@NonNull Fragment fragment) {
        var currentFragment = fragment;
        while (currentFragment != null) {
            if (currentFragment instanceof NavBarFragment navBar) {
                return navBar;
            } else {
                currentFragment = currentFragment.getParentFragment();
            }
        }
        return null;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Utils.enableEdgeToEdge(this);

        var intentAction = getIntent().getAction();
        if (intentAction != null && intentAction.equals(NotificationReceiver.NOTIFY_ACTION_SHUTDOWN_APP)) {
            finish();
            return;
        }

        /*
         * Android keeps the link that has opened the window, and brings it again whenever it builds
         * the window anew: after the app was closed or cleared from memory, or from the recent apps
         */
        if (savedInstanceState != null || isFromHistory(getIntent())) {
            setIntent(new Intent());
        }

        getSupportFragmentManager().setFragmentResultListener(
                KEY_PERMISSION_DENIED_DIALOG_REQUEST,
                this,
                (requestKey, result) -> {
                    var resultValue = (PermissionDeniedDialog.Result)
                            result.getSerializable(PermissionDeniedDialog.KEY_RESULT_VALUE);
                    if (resultValue != null) {
                        switch (resultValue) {
                            case RETRY -> permissionManager.requestPermissions();
                            case DENIED -> permissionManager.setDoNotAskStorage(true);
                        }
                    }
                }
        );

        ViewModelProvider provider = new ViewModelProvider(this);
        viewModel = provider.get(HomeViewModel.class);
        permissionManager = new PermissionManager(this, new PermissionManager.Callback() {
            @Override
            public void onStorageResult(boolean isGranted, boolean shouldRequestStoragePermission) {
                if (!isGranted && shouldRequestStoragePermission) {
                    var action = NavBarFragmentDirections
                            .actionPermissionDeniedDialog(KEY_PERMISSION_DENIED_DIALOG_REQUEST);
                    navController.navigate(action);
                }
            }

            @Override
            public void onNotificationResult(boolean isGranted, boolean shouldRequestNotificationPermission) {
                permissionManager.setDoNotAskNotifications(!isGranted);
                if (isGranted) {
                    viewModel.restartForegroundNotification();
                }
            }
        });
        pref = RepositoryHelper.getSettingsRepository(getApplicationContext());

        setContentView(R.layout.activity_main);
        applyInsets();

        showManageAllFilesWarningDialog();

        var fm = getSupportFragmentManager();
        var navHostFragment = (NavHostFragment) fm.findFragmentById(R.id.nav_host_fragment);
        if (navHostFragment != null) {
            navController = navHostFragment.getNavController();
        }
        topBar = new TopBar(this, viewModel);
        navController.addOnDestinationChangedListener((controller, destination, arguments) ->
                topBar.setListShown(destination.getId() == R.id.navBarFragment));

        if (handleLink(getIntent())) {
            setIntent(new Intent());
        }

        var dest = navController.getCurrentDestination();
        var dialogExists = dest != null && dest.getId() == R.id.permissionDeniedDialog;
        if (!permissionManager.checkPermissions() && !dialogExists) {
            permissionManager.requestPermissions();
        }

        getOnBackPressedDispatcher().addCallback(new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (navController == null) {
                    return;
                }
                if (!navController.navigateUp()) {
                    finish();
                }
            }
        });
    }

    /*
     * The bar has the free space for the status bar of Android above it. The screens
     * below the bar don't need any at the top.
     */

    private void applyInsets() {
        var bar = findViewById(R.id.top_bar);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main_root), (v, insets) -> {
            var bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            bar.setPadding(bars.left, bars.top, bars.right, 0);
            var cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout());
            return new WindowInsetsCompat.Builder(insets)
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.NONE)
                    .setInsets(WindowInsetsCompat.Type.displayCutout(),
                            Insets.of(cutout.left, 0, cutout.right, cutout.bottom))
                    .build();
        });
    }

    @Override
    protected void onStart() {
        super.onStart();

        if (topBar == null) {
            return;
        }
        disposables.add(viewModel.observeAllTorrentsInfo()
                .subscribeOn(Schedulers.io())
                .ofType(TorrentListState.Loaded.class)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((state) -> topBar.setTorrents(state.list()),
                        (e) -> Log.e(TAG, "Unable to get the torrents", e)));
        askBatteryExemption();
    }

    private void askBatteryExemption() {
        if (!BatteryGuard.shouldAsk(this) || batteryDialog != null && batteryDialog.isShowing()) {
            return;
        }
        batteryDialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.battery_title)
                .setMessage(R.string.battery_text)
                .setPositiveButton(R.string.continue_button, (dialog, which) -> {
                    BatteryGuard.onAsked(this);
                    try {
                        startActivity(BatteryGuard.makeExemptIntent(this));
                    } catch (ActivityNotFoundException e) {
                        Log.e(TAG, "No battery settings", e);
                    }
                })
                .setNegativeButton(R.string.not_now, (dialog, which) -> BatteryGuard.onAsked(this))
                .show();
    }

    @Override
    protected void onStop() {
        super.onStop();

        disposables.clear();
    }

    /*
     * The gear: opens the settings, and closes them again
     */

    public void toggleSettings() {
        var dest = navController.getCurrentDestination();
        if (dest != null && dest.getId() == R.id.settingsFragment) {
            navController.popBackStack();
        } else if (!navController.popBackStack(R.id.settingsFragment, false)) {
            navController.navigate(R.id.settingsFragment, null, new NavOptions.Builder()
                    .setLaunchSingleTop(true)
                    .build());
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);

        if (intent.getAction() != null
                && intent.getAction().equals(NotificationReceiver.NOTIFY_ACTION_SHUTDOWN_APP)) {
            finish();
            return;
        }

        setIntent(isFromHistory(intent) || handleLink(intent) ? new Intent() : intent);
    }

    private static boolean isFromHistory(@NonNull Intent intent) {
        return (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0;
    }

    /*
     * Stops everything: downloads, the background service and the app itself
     */

    public void exitApp() {
        viewModel.stopEngine();
        finishAndRemoveTask();
    }

    /*
     * A tapped or shared magnet link, .torrent file or link to one starts downloading right away.
     * Returns true if it was one.
     */

    private boolean handleLink(@NonNull Intent intent) {
        String text = intent.getDataString() != null
                ? intent.getDataString()
                : intent.getStringExtra(Intent.EXTRA_TEXT);
        var magnet = text == null ? null : MAGNET_PATTERN.matcher(text);
        if (magnet != null && magnet.find()) {
            addMagnet(magnet.group());
            return true;
        }

        var uri = intent.getData();
        if (uri == null) {
            uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        }
        if (uri == null && text != null) {
            var link = WEB_PATTERN.matcher(text);
            uri = link.find() ? Uri.parse(link.group()) : null;
        }
        if (uri == null) {
            return false;
        }
        addTorrentFile(uri);
        return true;
    }

    public void addMagnet(@NonNull String uri) {
        startDownload(TorrentEngine.getInstance(getApplicationContext()).addMagnet(uri), (e) -> R.string.magnet_error);
    }

    public void addTorrentFile(@NonNull Uri uri) {
        var scheme = uri.getScheme();
        boolean isWebLink = scheme != null && scheme.toLowerCase(Locale.ROOT).startsWith(Utils.HTTP_PREFIX);
        startDownload(TorrentEngine.getInstance(getApplicationContext()).addTorrentFile(uri), (e) -> {
            /* What is wrong, and what to do about it */
            if (e instanceof FetchLinkException) {
                return R.string.torrent_link_error;
            } else if (e instanceof DecodeException) {
                return isWebLink ? R.string.torrent_link_wrong : R.string.torrent_file_wrong;
            } else if (e instanceof FileNotFoundException) {
                return R.string.torrent_file_missing;
            }
            return R.string.error_add_torrent;
        });
    }

    /*
     * Long enough to be read. Android's own messages disappear after 3.5 seconds, so they are only
     * for when the app isn't on the screen anymore.
     */

    private void showMessage(@NonNull String text) {
        if (getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED)) {
            Snackbar.make(findViewById(android.R.id.content), text, Utils.MESSAGE_TIME)
                    .setTextMaxLines(6)
                    .show();
        } else {
            Toast.makeText(getApplicationContext(), text, Toast.LENGTH_LONG).show();
        }
    }

    private void startDownload(@NonNull Single<String> download, @NonNull ToIntFunction<Throwable> errorText) {
        var appContext = getApplicationContext();
        /* Not bound to the screen: it must work even if the app is closed right after the tap */
        var unused = download
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        (name) -> showMessage(appContext.getString(R.string.magnet_started, name)),
                        (e) -> {
                            Log.e(TAG, "Unable to add the torrent", e);
                            showMessage(appContext.getString(e instanceof TorrentAlreadyExistsException
                                    ? R.string.torrent_exist
                                    : errorText.applyAsInt(e)));
                        });
        /* Show the list, where the new torrent appears */
        if (navController != null) {
            navController.popBackStack(R.id.navBarFragment, false);
        }
    }

    @Override
    protected void onDestroy() {
        if (topBar != null) {
            topBar.destroy();
        }
        if (permissionManager != null) {
            permissionManager.destroy();
        }
        if (batteryDialog != null) {
            batteryDialog.dismiss();
        }
        /* Not when the window is only built again, e.g. in another UI mode: downloads go on */
        if (viewModel != null && !isChangingConfigurations()) {
            viewModel.requestStopEngine();
        }

        super.onDestroy();
    }

    public void showManageAllFilesWarningDialog() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                || Utils.hasManageExternalStoragePermission(getApplicationContext())
                || !pref.showManageAllFilesWarningDialog()) {
            return;
        }

        pref.showManageAllFilesWarningDialog(false);

        var binding = DialogLinkifyTextBinding.inflate(
                LayoutInflater.from(this),
                null,
                false
        );
        binding.message.append(getString(R.string.manage_all_files_warning_dialog_description));
        binding.message.append(Utils.getLineSeparator());
        binding.message.append(getString(R.string.project_page));
        new MaterialAlertDialogBuilder(this)
                .setIcon(R.drawable.ic_warning_24px)
                .setTitle(R.string.manage_all_files_warning_dialog_title)
                .setView(binding.getRoot())
                .setPositiveButton(R.string.ok, (dialog, which) -> dialog.dismiss())
                .show();
    }
}
