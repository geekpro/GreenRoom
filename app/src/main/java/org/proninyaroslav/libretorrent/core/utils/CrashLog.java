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

import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.proninyaroslav.libretorrent.BuildConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Date;

/*
 * Saves errors to a text file in the Download folder. Nothing is ever sent anywhere:
 * the user can open the file and decide what to do with it.
 */

public final class CrashLog {
    public static final String FILE_NAME = "GreenRoom-errors.txt";
    private static final String TAG = CrashLog.class.getSimpleName();
    private static final long MAX_SIZE = 512 * 1024;

    private CrashLog() {
    }

    public static void install(@NonNull Context appContext) {
        var systemHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
            save(appContext, "Crash in " + thread.getName(), e);
            if (systemHandler != null) {
                systemHandler.uncaughtException(thread, e);
            }
        });
    }

    /*
     * Returns the file, or null if it could not be written
     */

    @Nullable
    public static File save(@NonNull Context appContext, @Nullable String comment, @Nullable Throwable error) {
        String text = "=== " + new Date() + "\n"
                + "GreenRoom " + BuildConfig.VERSION_NAME + ", Android " + Build.VERSION.RELEASE
                + ", " + Build.MANUFACTURER + " " + Build.MODEL
                + ", " + String.join("/", Build.SUPPORTED_ABIS) + "\n"
                + (comment == null ? "" : comment + "\n")
                + Log.getStackTraceString(error) + "\n";
        var downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        for (File dir : new File[]{downloads, appContext.getExternalFilesDir(null)}) {
            if (dir == null) {
                continue;
            }
            var file = new File(dir, FILE_NAME);
            try (var os = new FileOutputStream(file, file.length() < MAX_SIZE)) {
                os.write(text.getBytes(StandardCharsets.UTF_8));
                return file;
            } catch (Exception e) {
                Log.w(TAG, "Unable to write " + file, e);
            }
        }
        return null;
    }
}
