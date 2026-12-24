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

import androidx.annotation.NonNull;
import androidx.room.InvalidationTracker;

import org.proninyaroslav.libretorrent.core.model.data.entity.TagInfo;
import org.proninyaroslav.libretorrent.core.model.data.entity.Torrent;
import org.proninyaroslav.libretorrent.core.storage.AppDatabase;
import org.proninyaroslav.libretorrent.core.storage.TagRepository;
import org.proninyaroslav.libretorrent.core.storage.TorrentRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/*
 * Saved torrents with their tags. They rarely change, so read them from the database
 * only after a change instead of on every screen update.
 */

class TorrentRowsCache {
    record Row(@NonNull Torrent torrent, @NonNull List<TagInfo> tags) {
    }

    private final AppDatabase db;
    private final TorrentRepository repo;
    private final TagRepository tagRepo;
    private final AtomicBoolean stale = new AtomicBoolean(true);
    private List<Row> rows = List.of();
    private boolean observing = false;
    private volatile Runnable listener;

    TorrentRowsCache(AppDatabase db, TorrentRepository repo, TagRepository tagRepo) {
        this.db = db;
        this.repo = repo;
        this.tagRepo = tagRepo;
    }

    void setListener(@NonNull Runnable listener) {
        this.listener = listener;
    }

    /*
     * Do not run in the UI thread
     */

    synchronized List<Row> get() {
        if (!observing) {
            observing = true;
            db.getInvalidationTracker().addObserver(
                    new InvalidationTracker.Observer(new String[]{"Torrent", "TagInfo", "TorrentTagInfo"}) {
                        @Override
                        public void onInvalidated(@NonNull Set<String> tables) {
                            stale.set(true);
                            var l = listener;
                            if (l != null) {
                                l.run();
                            }
                        }
                    });
        }
        if (stale.getAndSet(false)) {
            var newRows = new ArrayList<Row>();
            for (var torrent : repo.getAllTorrents()) {
                if (torrent != null) {
                    newRows.add(new Row(torrent, tagRepo.getByTorrentId(torrent.id)));
                }
            }
            rows = newRows;
        }

        return rows;
    }
}
