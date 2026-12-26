/*
 * Copyright (C) 2016-2025 Yaroslav Pronin <proninyaroslav@mail.ru>
 * Copyright (C) 2026 GreenRoom contributors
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


package org.proninyaroslav.libretorrent.ui.settings;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceGroup;
import androidx.preference.TwoStatePreference;

import com.google.android.material.snackbar.Snackbar;

import org.proninyaroslav.libretorrent.MainActivity;
import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.RepositoryHelper;
import org.proninyaroslav.libretorrent.core.model.data.preferences.PrefTheme;
import org.proninyaroslav.libretorrent.core.exception.UnknownUriException;
import org.proninyaroslav.libretorrent.core.model.TorrentInfoProvider;
import org.proninyaroslav.libretorrent.core.model.data.SessionStats;
import org.proninyaroslav.libretorrent.core.settings.SessionSettings;
import org.proninyaroslav.libretorrent.core.settings.SettingsRepository;
import org.proninyaroslav.libretorrent.core.system.SystemFacadeHelper;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.ui.filemanager.FileManagerConfig;
import org.proninyaroslav.libretorrent.ui.filemanager.FileManagerFragment;

import java.util.function.Consumer;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;

/*
 * All settings of the app on one screen.
 */

public class SettingsFragment extends CustomPreferenceFragment {
    private static final String TAG = SettingsFragment.class.getSimpleName();
    private static final String KEY_DOWNLOAD_FOLDER_REQUEST = TAG + "_download_folder";
    private static final String KEY_TORRENT_FILES_FOLDER_REQUEST = TAG + "_torrent_files_folder";
    /* kB/s. More than any network can do, but still fits into the engine's limit in bytes */
    private static final int MAX_SPEED_LIMIT = 2_000_000;

    private MainActivity activity;
    private SettingsRepository pref;
    private final CompositeDisposable disposables = new CompositeDisposable();

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);

        activity = (MainActivity) requireActivity();
        pref = RepositoryHelper.getSettingsRepository(activity.getApplicationContext());
    }

    @Override
    public void onCreatePreferences(@Nullable Bundle savedInstanceState, @Nullable String rootKey) {
        setPreferencesFromResource(R.xml.settings, rootKey);

        showWholeTitles(getPreferenceScreen());
        bindSpeedLimit(R.string.pref_key_max_download_speed,
                pref.maxDownloadSpeedLimit(), pref::maxDownloadSpeedLimit);
        bindSpeedLimit(R.string.pref_key_max_upload_speed,
                pref.maxUploadSpeedLimit(), pref::maxUploadSpeedLimit);

        bindSwitch(R.string.pref_key_use_random_port, pref.useRandomPort(), pref::useRandomPort);
        bindSwitch(R.string.pref_key_require_encryption, pref.requireEncryption(), pref::requireEncryption);
        bindSwitch(R.string.pref_key_stall_recovery, pref.stallRecovery(), pref::stallRecovery);
        bindSwitch(R.string.pref_key_cpu_do_not_sleep, pref.cpuDoNotSleep(), pref::cpuDoNotSleep);
        bindSwitch(R.string.pref_key_play_sound_notify, pref.playSoundNotify(), pref::playSoundNotify);
        bindSwitch(R.string.pref_key_remove_when_seeding, pref.removeWhenSeeding(), pref::removeWhenSeeding);
        bindSwitch(R.string.pref_key_shutdown_downloads_complete,
                pref.shutdownDownloadsComplete(), pref::shutdownDownloadsComplete);
        bindSwitch(R.string.pref_key_show_total_speeds, pref.showTotalSpeeds(), pref::showTotalSpeeds);

        bindUiMode();
        bindList(R.string.pref_key_tile_size, pref.tileSize(), pref::tileSize);
        bindList(R.string.pref_key_ui_refresh_interval,
                Integer.toString(pref.uiRefreshInterval()),
                (value) -> pref.uiRefreshInterval(Integer.parseInt(value)));

        bindFolder(R.string.pref_key_save_torrents_in,
                KEY_DOWNLOAD_FOLDER_REQUEST, pref::saveTorrentsIn, pref::saveTorrentsIn);
        bindFolder(R.string.pref_key_save_torrent_files_in,
                KEY_TORRENT_FILES_FOLDER_REQUEST, pref::saveTorrentFilesIn, pref::saveTorrentFilesIn);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        getListView().addItemDecoration(new SettingsDivider(activity));
        /* A changed setting is just drawn again. Fading it over looks like a slow toggle */
        getListView().setItemAnimator(null);

        binding.appBar.setTitle(R.string.settings);
        binding.appBar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        binding.appBar.setNavigationContentDescription(androidx.appcompat.R.string.abc_action_bar_up_description);
    }

    @Override
    public void onStart() {
        super.onStart();

        disposables.add(TorrentInfoProvider.getInstance(activity.getApplicationContext())
                .observeSessionStats()
                .map((stats) -> stats.listenPort)
                .distinctUntilChanged()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::showPort, (e) -> Log.e(TAG, "Unable to get the port", e)));
    }

    @Override
    public void onStop() {
        super.onStop();

        disposables.clear();
    }

    @NonNull
    private <T extends Preference> T find(@StringRes int key) {
        T preference = findPreference(getString(key));
        if (preference == null) {
            throw new IllegalStateException("No preference " + getString(key));
        }
        return preference;
    }

    /*
     * In two lines on a small screen instead of cutting them off
     */

    private static void showWholeTitles(PreferenceGroup group) {
        for (int i = 0; i < group.getPreferenceCount(); i++) {
            var preference = group.getPreference(i);
            preference.setSingleLineTitle(false);
            if (preference instanceof PreferenceGroup g) {
                showWholeTitles(g);
            }
        }
    }

    private void showPort(int port) {
        find(R.string.pref_key_use_random_port).setSummary(port <= 0
                ? getString(R.string.settings_port_unknown)
                : getString(R.string.settings_port_current, port));
    }

    private void bindSwitch(@StringRes int key, boolean value, Consumer<Boolean> save) {
        TwoStatePreference preference = find(key);
        preference.setChecked(value);
        preference.setOnPreferenceChangeListener((p, newValue) -> {
            save.accept((Boolean) newValue);
            return true;
        });
    }

    private void bindList(@StringRes int key, String value, Consumer<String> save) {
        ListPreference preference = find(key);
        preference.setValue(value);
        preference.setSummaryProvider(ListPreference.SimpleSummaryProvider.getInstance());
        preference.setOnPreferenceChangeListener((p, newValue) -> {
            save.accept((String) newValue);
            return true;
        });
    }

    /*
     * Applied right away: Android builds the window again in the other colors. The downloads
     * run in the service and don't notice it.
     */

    private void bindUiMode() {
        var theme = pref.theme();
        String value = theme instanceof PrefTheme.System ? "auto"
                : theme instanceof PrefTheme.Light ? "light" : "dark";
        bindList(R.string.pref_key_theme, value, (newValue) -> {
            pref.theme(switch (newValue) {
                case "auto" -> new PrefTheme.System();
                case "light" -> new PrefTheme.Light();
                default -> new PrefTheme.Dark();
            });
            Utils.applyNightMode(activity.getApplication());
        });
    }

    /*
     * Shown in kB/s, stored in bytes per second. Zero or empty means no limit.
     */

    private void bindSpeedLimit(@StringRes int key, int bytesPerSecond, Consumer<Integer> save) {
        EditTextPreference preference = find(key);
        int current = bytesPerSecond / SessionSettings.KB;
        preference.setText(current == 0 ? "" : Integer.toString(current));
        preference.setSummaryProvider((p) -> {
            String text = ((EditTextPreference) p).getText();
            return TextUtils.isEmpty(text)
                    ? getString(R.string.settings_unlimited)
                    : getString(R.string.settings_speed_value, Integer.parseInt(text));
        });
        preference.setOnBindEditTextListener((editText) -> {
            editText.setInputType(InputType.TYPE_CLASS_NUMBER);
            editText.setFilters(new InputFilter[]{new InputFilter.LengthFilter(7)});
            editText.setSelection(editText.getText().length());
        });
        preference.setOnPreferenceChangeListener((p, newValue) -> {
            int value;
            try {
                value = Math.min(MAX_SPEED_LIMIT, Integer.parseInt(((String) newValue).trim()));
            } catch (NumberFormatException e) {
                value = 0;
            }
            save.accept(value * SessionSettings.KB);
            preference.setText(value == 0 ? "" : Integer.toString(value));
            return false;
        });
    }

    private interface FolderGetter {
        String get();
    }

    private void bindFolder(@StringRes int key, String requestKey, FolderGetter get, Consumer<String> save) {
        Preference preference = find(key);
        showFolder(preference, get.get());
        preference.setOnPreferenceClickListener((p) -> {
            var uri = Uri.parse(get.get());
            var config = new FileManagerConfig(
                    Utils.isFileSystemPath(uri) ? uri.getPath() : null,
                    getString(R.string.settings_choose_folder),
                    FileManagerConfig.Mode.DIR_CHOOSER
            );
            activity.getRootNavController().navigate(
                    SettingsFragmentDirections.actionChooseFolder(config, requestKey));
            return true;
        });
        getParentFragmentManager().setFragmentResultListener(requestKey, this, (k, bundle) -> {
            FileManagerFragment.Result result = bundle.getParcelable(FileManagerFragment.KEY_RESULT);
            if (result == null) {
                return;
            }
            var uri = result.uri();
            if (uri == null) {
                Snackbar.make(requireView(), R.string.error_select_folder, Utils.MESSAGE_TIME).show();
            } else {
                save.accept(uri.toString());
                showFolder(preference, uri.toString());
            }
        });
    }

    private void showFolder(Preference preference, String folder) {
        try {
            preference.setSummary(SystemFacadeHelper
                    .getFileSystemFacade(activity.getApplicationContext())
                    .getDirPath(Uri.parse(folder)));
        } catch (UnknownUriException e) {
            preference.setSummary(folder);
        }
    }
}
