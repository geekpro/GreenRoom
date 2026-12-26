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
package org.proninyaroslav.libretorrent.ui;

import android.content.SharedPreferences;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MenuItem;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.PopupMenu;
import androidx.preference.PreferenceManager;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;

import org.proninyaroslav.libretorrent.core.model.filetree.FilePriority;
import org.proninyaroslav.libretorrent.MainActivity;
import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.model.data.TorrentInfo;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.ui.home.HomeViewModel;

import java.util.List;
import java.util.Locale;

/*
 * The bar at the top. It belongs to the window and not to a screen, so nothing that happens
 * below it can move it. What it does always concerns the checked torrents, never the
 * highlighted one.
 */

public class TopBar implements SharedPreferences.OnSharedPreferenceChangeListener {
    /* About the longest texts there are */
    private static final String SAMPLE_SPEEDS = "↓ 88.8 MB/s | ↑ 888 kB/s";
    private static final String SAMPLE_SPEED = "↓ 88.8 MB/s";
    private static final float MIN_SPEEDS_SCALE = 0.8f;

    private final MainActivity activity;
    private final HomeViewModel viewModel;
    private final SharedPreferences prefs;
    private final String keyShowSpeeds;
    private final MaterialCheckBox selectAll;
    private final TextView speeds;
    private final MaterialButton delete;
    private final MaterialButton pane;
    private final MaterialButton menu;
    /* A phone held upright: the details cover the list, and there is little space in the bar */
    private final boolean isNarrow;
    private final float speedsTextSize;
    /* Download above upload, because they don't fit side by side */
    private boolean isStacked;
    /* The list of torrents is on the screen, and not e.g. the settings */
    private boolean isListShown = true;
    private List<TorrentInfo> torrents = List.of();

    public TopBar(@NonNull MainActivity activity, @NonNull HomeViewModel viewModel) {
        this.activity = activity;
        this.viewModel = viewModel;
        prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        keyShowSpeeds = activity.getString(R.string.pref_key_show_total_speeds);

        selectAll = activity.findViewById(R.id.bar_select_all);
        speeds = activity.findViewById(R.id.bar_speeds);
        delete = activity.findViewById(R.id.bar_delete);
        pane = activity.findViewById(R.id.bar_pane);
        menu = activity.findViewById(R.id.bar_menu);
        MaterialButton settings = activity.findViewById(R.id.bar_settings);
        isNarrow = Utils.isNarrowWindow(activity);
        speedsTextSize = speeds.getTextSize();
        if (isNarrow) {
            selectAll.setText(null);
            selectAll.setContentDescription(activity.getString(R.string.select_all));
            speeds.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
                if (r - l != oldR - oldL) {
                    /* Not in the middle of the layout */
                    v.post(() -> fitSpeeds(r - l));
                }
            });
        }

        selectAll.setOnClickListener((v) -> {
            viewModel.request(HomeViewModel.Action.SELECT_ALL);
            /* The box shows what is checked and not what was tapped */
            updateButtons();
        });
        delete.setOnClickListener((v) -> viewModel.request(HomeViewModel.Action.DELETE));
        pane.setOnClickListener((v) -> viewModel.request(HomeViewModel.Action.TOGGLE_PANE));
        settings.setOnClickListener((v) -> activity.toggleSettings());
        menu.setOnClickListener((v) -> showMenu());

        viewModel.getSelection().observe(activity, (selection) -> updateButtons());
        viewModel.getInfoPane().observe(activity, (shown) -> {
            pane.setIconResource(shown ? R.drawable.ic_info_pane_on_24px : R.drawable.ic_info_pane_24px);
            pane.setContentDescription(activity.getString(shown ? R.string.info_pane_hide : R.string.info_pane_show));
            updateButtons();
        });
        prefs.registerOnSharedPreferenceChangeListener(this);
        updateSpeeds();
    }

    public void destroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(this);
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences p, String key) {
        if (keyShowSpeeds.equals(key)) {
            activity.runOnUiThread(this::updateSpeeds);
        }
    }

    public void setListShown(boolean shown) {
        isListShown = shown;
        updateButtons();
    }

    public void setTorrents(@NonNull List<TorrentInfo> torrents) {
        this.torrents = torrents;
        updateSpeeds();
    }

    /*
     * The torrents and their checkboxes can be seen. What can't be seen can't be changed by
     * accident either.
     */

    private boolean isListVisible() {
        return isListShown && !(isNarrow && Boolean.TRUE.equals(viewModel.getInfoPane().getValue()));
    }

    /*
     * Smaller text if necessary, and two lines if that isn't enough. It depends only on the space
     * and not on the current numbers, so nothing changes its size while they count.
     */

    private void fitSpeeds(int width) {
        var paint = new TextPaint(speeds.getPaint());
        paint.setTextSize(speedsTextSize);
        float size = Math.min(1, width / paint.measureText(SAMPLE_SPEEDS)) * speedsTextSize;
        float minSize = speedsTextSize * MIN_SPEEDS_SCALE;
        isStacked = size < minSize;
        if (isStacked) {
            size = Math.min(1, width / paint.measureText(SAMPLE_SPEED)) * speedsTextSize;
            size = Math.min(size, minSize);
        }
        speeds.setMaxLines(isStacked ? 2 : 1);
        speeds.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
        updateSpeeds();
    }

    private void updateButtons() {
        boolean isListVisible = isListVisible();
        var selection = viewModel.getSelection().getValue();
        int total = selection == null ? 0 : selection.total();
        int checked = selection == null ? 0 : selection.checked();
        int state;
        if (checked == 0) {
            state = MaterialCheckBox.STATE_UNCHECKED;
        } else {
            state = checked >= total ? MaterialCheckBox.STATE_CHECKED : MaterialCheckBox.STATE_INDETERMINATE;
        }
        if (selectAll.getCheckedState() != state) {
            selectAll.setCheckedState(state);
        }
        selectAll.setEnabled(isListVisible && total > 0);
        if (isNarrow) {
            selectAll.setVisibility(isListVisible ? View.VISIBLE : View.GONE);
        }
        /* Only there when it can do something. It keeps its place, so that no other button moves */
        delete.setVisibility(isListVisible && checked > 0 ? View.VISIBLE : View.INVISIBLE);
        pane.setEnabled(isListShown);
    }

    /*
     * The sum of what the tiles show
     */

    private void updateSpeeds() {
        speeds.setVisibility(prefs.getBoolean(keyShowSpeeds, true) ? View.VISIBLE : View.INVISIBLE);
        long download = 0;
        long upload = 0;
        for (var torrent : torrents) {
            download += torrent.downloadSpeed;
            upload += torrent.uploadSpeed;
        }
        String down = formatDownload(download);
        String up = formatKilobytes(upload);
        String text = isStacked
                ? "↓ " + down + "\n↑ " + up
                : formatSpeeds(download, upload);
        if (!TextUtils.equals(text, speeds.getText())) {
            speeds.setText(text);
            speeds.setContentDescription(activity.getString(R.string.total_speeds, down, up));
        }
    }

    /*
     * Download first. Also for the notification
     */

    public static String formatSpeeds(long download, long upload) {
        return "↓ " + formatDownload(download) + " | ↑ " + formatKilobytes(upload);
    }

    /*
     * In MB/s like on the tiles and in the details, below 1 MB/s in kB/s
     */

    static String formatDownload(long bytesPerSecond) {
        double megabytes = bytesPerSecond / 1e6;
        if (megabytes < 1) {
            return formatKilobytes(bytesPerSecond);
        }
        return String.format(Locale.US, megabytes < 10 ? "%.2f MB/s" : "%.1f MB/s", megabytes);
    }

    private static String formatKilobytes(long bytesPerSecond) {
        return String.format(Locale.US, "%d kB/s", Math.round(bytesPerSecond / 1000.0));
    }

    private void showMenu() {
        var popup = new PopupMenu(activity, menu, Gravity.END);
        popup.inflate(R.menu.top_bar);
        var ids = viewModel.getCheckedIds();
        boolean enabled = isListVisible() && !ids.isEmpty();
        popup.getMenu().setGroupEnabled(R.id.torrent_actions, enabled);
        var files = getVisibleFileSelection();
        if (files != null) {
            showFilePriority(popup, files);
        } else if (enabled) {
            markPriority(popup, ids);
        }
        popup.setOnMenuItemClickListener((item) -> files != null && setFilePriority(files, item.getItemId())
                || onMenuItemClick(item));
        popup.show();
    }

    /*
     * Highlighted files, if they can be seen
     */

    @Nullable
    private HomeViewModel.FileSelection getVisibleFileSelection() {
        var files = viewModel.getFileSelection();
        boolean isVisible = isListShown && Boolean.TRUE.equals(viewModel.getInfoPane().getValue());
        return isVisible && files != null && !files.isEmpty() ? files : null;
    }

    /*
     * "Set priority" then is for the files. Its title says so, because torrents may be checked too.
     */

    private void showFilePriority(PopupMenu popup, HomeViewModel.FileSelection files) {
        var items = popup.getMenu();
        items.findItem(R.id.priority_menu).setTitle(R.string.set_file_priority).setEnabled(true);
        items.findItem(R.id.priority_ignore_menu).setVisible(true);
        int current = switch (files.getPriority()) {
            case HIGH -> R.id.priority_high_menu;
            case NORMAL -> R.id.priority_normal_menu;
            case LOW -> R.id.priority_low_menu;
            case IGNORE -> R.id.priority_ignore_menu;
            case MIXED -> 0;
        };
        if (current != 0) {
            items.findItem(current).setChecked(true);
        }
    }

    private boolean setFilePriority(HomeViewModel.FileSelection files, int id) {
        if (id == R.id.priority_high_menu) {
            files.setPriority(FilePriority.Type.HIGH);
        } else if (id == R.id.priority_normal_menu) {
            files.setPriority(FilePriority.Type.NORMAL);
        } else if (id == R.id.priority_low_menu) {
            files.setPriority(FilePriority.Type.LOW);
        } else if (id == R.id.priority_ignore_menu) {
            files.setPriority(FilePriority.Type.IGNORE);
        } else {
            return false;
        }
        return true;
    }

    /*
     * Only if all checked torrents have the same one
     */

    private void markPriority(PopupMenu popup, List<String> ids) {
        var priorities = torrents.stream()
                .filter((torrent) -> ids.contains(torrent.torrentId))
                .map((torrent) -> torrent.priority)
                .distinct()
                .toArray(Integer[]::new);
        if (priorities.length == 1) {
            popup.getMenu().findItem(switch (priorities[0]) {
                case 1 -> R.id.priority_high_menu;
                case -1 -> R.id.priority_low_menu;
                default -> R.id.priority_normal_menu;
            }).setChecked(true);
        }
    }

    private boolean onMenuItemClick(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.exit_menu) {
            activity.exitApp();
            return true;
        }
        var ids = viewModel.getCheckedIds();
        if (ids.isEmpty()) {
            return true;
        }
        if (id == R.id.pause_menu) {
            viewModel.setPaused(ids, true);
        } else if (id == R.id.resume_menu) {
            viewModel.setPaused(ids, false);
        } else if (id == R.id.priority_high_menu) {
            viewModel.setPriority(ids, 1);
        } else if (id == R.id.priority_normal_menu) {
            viewModel.setPriority(ids, 0);
        } else if (id == R.id.priority_low_menu) {
            viewModel.setPriority(ids, -1);
        } else if (id == R.id.force_recheck_menu) {
            viewModel.forceRecheckTorrents(ids);
        } else if (id == R.id.force_announce_menu) {
            viewModel.forceAnnounceTorrents(ids);
        } else if (id == R.id.remove_menu) {
            /* The same as the trash can */
            viewModel.request(HomeViewModel.Action.DELETE);
        }
        return true;
    }
}
