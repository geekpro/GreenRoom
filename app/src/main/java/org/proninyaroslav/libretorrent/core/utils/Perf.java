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

package org.proninyaroslav.libretorrent.core.utils;

import android.util.Log;

/*
 * Timing of the list update path. Off by default, enable with
 *     adb shell setprop log.tag.GRDIAG DEBUG
 */

public final class Perf {
    private static final String TAG = "GRDIAG";
    private static volatile long lastStats;
    private static volatile long lastScreenUpdate;

    private Perf() {
    }

    public static boolean isEnabled() {
        return Log.isLoggable(TAG, Log.DEBUG);
    }

    public static void onStatsHandled(long startNs) {
        if (isEnabled()) {
            Log.d(TAG, "STATS gap=" + ms(startNs - lastStats) + "ms handling=" + us(System.nanoTime() - startNs) + "us");
        }
        lastStats = startNs;
    }

    public static void onListBuilt(long startNs, int count) {
        if (isEnabled()) {
            Log.d(TAG, "LIST total=" + us(System.nanoTime() - startNs) + "us torrents=" + count
                    + " thread=" + Thread.currentThread().getName());
        }
    }

    public static void onScreenUpdate() {
        long now = System.nanoTime();
        if (isEnabled()) {
            Log.d(TAG, "UI gap=" + ms(now - lastScreenUpdate) + "ms");
        }
        lastScreenUpdate = now;
    }

    private static long ms(long ns) {
        return ns / 1_000_000;
    }

    private static long us(long ns) {
        return ns / 1000;
    }
}
