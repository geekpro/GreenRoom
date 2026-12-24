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
package org.proninyaroslav.libretorrent.core;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;

import org.proninyaroslav.libretorrent.R;

/*
 * Normally Android lets an app with a permanent notification work while the screen is off.
 * Some devices cut it off anyway. That is remembered here, and only then the user is asked
 * to take the app out of the battery optimization.
 */

public class BatteryGuard {
    private BatteryGuard() {
    }

    /*
     * Android has blocked the network while something was downloading or seeding
     */

    public static void onNetworkBlocked(@NonNull Context context) {
        if (!isExempt(context)) {
            setBlocked(context, true);
        }
    }

    public static boolean shouldAsk(@NonNull Context context) {
        if (isExempt(context)) {
            return false;
        }
        var activityManager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        boolean restricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                && activityManager.isBackgroundRestricted();
        return restricted || PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(context.getString(R.string.pref_key_network_was_blocked), false);
    }

    /*
     * Asked once each time it happens
     */

    public static void onAsked(@NonNull Context context) {
        setBlocked(context, false);
    }

    @SuppressLint("BatteryLife")
    @NonNull
    public static Intent makeExemptIntent(@NonNull Context context) {
        return new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.fromParts("package", context.getPackageName(), null));
    }

    private static boolean isExempt(Context context) {
        var powerManager = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        return powerManager.isIgnoringBatteryOptimizations(context.getPackageName());
    }

    private static void setBlocked(Context context, boolean blocked) {
        PreferenceManager.getDefaultSharedPreferences(context)
                .edit()
                .putBoolean(context.getString(R.string.pref_key_network_was_blocked), blocked)
                .apply();
    }
}
