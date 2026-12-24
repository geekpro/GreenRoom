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


package org.proninyaroslav.libretorrent.core.model.session;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.libtorrent4j.FileStorage;

import java.io.File;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/*
 * The places of a torrent's files on the storage.
 *
 * Shared storage and SD cards ignore the case of letters, so the same file can be written
 * in different ways. The key of the map is the path in lower case, the value is the real file.
 */

final class DownloadedFiles {
    private static final String TAG = DownloadedFiles.class.getSimpleName();

    private DownloadedFiles() {
    }

    @NonNull
    static Map<String, File> list(@NonNull FileStorage files, @NonNull String saveDir) {
        var res = new HashMap<String, File>();
        for (int i = 0; i < files.numFiles(); i++) {
            var file = new File(files.filePath(i, saveDir));
            res.put(file.getAbsolutePath().toLowerCase(Locale.ROOT), file);
        }
        return res;
    }

    /*
     * Also deletes folders of the torrent that became empty, but never the download folder itself
     */

    static void delete(@NonNull Map<String, File> files, @Nullable File saveDir) {
        for (var file : files.values()) {
            if (file.exists() && !file.delete()) {
                Log.w(TAG, "Unable to delete " + file);
            }
        }
        if (saveDir == null) {
            return;
        }
        for (var file : files.values()) {
            var dir = file.getParentFile();
            /* A folder that isn't empty is not deleted by File.delete() */
            while (dir != null && dir.getPath().length() > saveDir.getPath().length()
                    && dir.getPath().startsWith(saveDir.getPath() + File.separator)
                    && dir.delete()) {
                dir = dir.getParentFile();
            }
        }
    }
}
