/*
 * Copyright (C) 2021-2025 Yaroslav Pronin <proninyaroslav@mail.ru>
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

package org.proninyaroslav.libretorrent.ui;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.RepositoryHelper;
import org.proninyaroslav.libretorrent.core.settings.SettingsRepository;
import org.proninyaroslav.libretorrent.core.utils.Utils;

import java.util.ArrayList;

public class PermissionManager {
    private static final int ACCESS_CHECK_INTERVAL = 500; /* ms */
    /* 5 minutes */
    private static final int MAX_ACCESS_CHECKS = 600;

    private final ComponentActivity activity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private ActivityResultLauncher<Intent> manageExternalStoragePermission;
    private final ActivityResultLauncher<String[]> permissions;
    private final Context appContext;
    private final SettingsRepository pref;
    private final boolean hasManageExternalStoragePermission;

    public PermissionManager(
            @NonNull ComponentActivity activity,
            @NonNull Callback callback
    ) {
        this.activity = activity;
        appContext = activity.getApplicationContext();
        pref = RepositoryHelper.getSettingsRepository(appContext);
        // MANAGE_EXTERNAL_STORAGE is disabled for the Google Play version
        // so we need to check before requesting permission
        hasManageExternalStoragePermission = Utils.hasManageExternalStoragePermission(appContext);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasManageExternalStoragePermission) {
            manageExternalStoragePermission = activity.registerForActivityResult(
                    new ActivityResultContracts.StartActivityForResult(),
                    result -> {
                        handler.removeCallbacksAndMessages(null);
                        callback.onStorageResult(
                                checkStoragePermissions(),
                                pref.askManageAllFilesPermission()
                        );
                    }
            );
        }

        permissions = activity.registerForActivityResult(
                new ActivityResultContracts.RequestMultiplePermissions(),
                result -> {
                    Boolean storageResult = result.get(Manifest.permission.WRITE_EXTERNAL_STORAGE);
                    Boolean notificationsResult;
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationsResult = result.get(Manifest.permission.POST_NOTIFICATIONS);
                    } else {
                        notificationsResult = true;
                    }
                    if (storageResult != null) {
                        callback.onStorageResult(
                                storageResult,
                                Utils.shouldRequestStoragePermission(activity)
                        );
                    }
                    if (notificationsResult != null) {
                        callback.onNotificationResult(
                                notificationsResult,
                                pref.askNotificationPermission()
                        );
                    }
                }
        );
    }

    public void requestPermissions() {
        ArrayList<String> permissionsList = new ArrayList<>();
        if (!checkStoragePermissions()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasManageExternalStoragePermission) {
                if (pref.askManageAllFilesPermission()) {
                    var uri = Uri.fromParts("package", appContext.getPackageName(), null);
                    var i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                            .setData(uri);
                    explainFilesAccess(() -> {
                        manageExternalStoragePermission.launch(i);
                        returnWhenGranted();
                    });
                }
            } else {
                permissionsList.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && pref.askNotificationPermission()
                && !checkNotificationsPermissions()) {
            permissionsList.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!permissionsList.isEmpty()) {
            permissions.launch(permissionsList.toArray(new String[0]));
        }
    }

    /*
     * The page of Android has only a switch and says nothing
     */

    private void explainFilesAccess(@NonNull Runnable onContinue) {
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.files_access_title)
                .setMessage(R.string.files_access_text)
                .setCancelable(false)
                .setPositiveButton(R.string.continue_button, (dialog, which) -> onContinue.run())
                .show();
    }

    /*
     * The page of Android stays open after the switch was turned on. This closes it
     */

    private void returnWhenGranted() {
        handler.postDelayed(new Runnable() {
            private int checksLeft = MAX_ACCESS_CHECKS;

            @Override
            public void run() {
                if (checkStoragePermissions()) {
                    activity.startActivity(new Intent(activity, activity.getClass())
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                } else if (--checksLeft > 0) {
                    handler.postDelayed(this, ACCESS_CHECK_INTERVAL);
                }
            }
        }, ACCESS_CHECK_INTERVAL);
    }

    public void destroy() {
        handler.removeCallbacksAndMessages(null);
    }

    public void setDoNotAskStorage(boolean doNotAsk) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pref.askManageAllFilesPermission(!doNotAsk);
        }
    }

    public void setDoNotAskNotifications(boolean doNotAsk) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pref.askNotificationPermission(!doNotAsk);
        }
    }

    public boolean checkStoragePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasManageExternalStoragePermission) {
            return Environment.isExternalStorageManager();
        } else {
            return ContextCompat.checkSelfPermission(appContext,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        }
    }

    public boolean checkNotificationsPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(appContext,
                    Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        } else {
            return false;
        }
    }

    public boolean checkPermissions() {
        return checkStoragePermissions() && checkNotificationsPermissions();
    }

    public interface Callback {
        void onStorageResult(boolean isGranted, boolean shouldRequestStoragePermission);

        void onNotificationResult(boolean isGranted, boolean shouldRequestNotificationPermission);
    }
}
