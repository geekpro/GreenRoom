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
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import java.util.List;

/*
 * Priority of whole torrents: 1 is high, 0 is normal, -1 is low
 */

final class TorrentPriorities {
    private final SharedPreferences saved;

    TorrentPriorities(@NonNull Context context) {
        saved = context.getSharedPreferences("torrent_priorities", Context.MODE_PRIVATE);
    }

    int get(@NonNull String id) {
        return saved.getInt(id, 0);
    }

    void set(@NonNull List<String> ids, int priority) {
        var editor = saved.edit();
        for (var id : ids) {
            if (priority == 0) {
                editor.remove(id);
            } else {
                editor.putInt(id, priority);
            }
        }
        editor.apply();
    }
}
