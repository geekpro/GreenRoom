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

import org.proninyaroslav.libretorrent.core.model.session.TorrentSession;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

/*
 * Emits an event when a download has finished and nothing else is left to download.
 *
 * Paused torrents don't count. Stalled, queued, checking and all other unfinished ones do. Pausing
 * or removing the last torrent, or opening the app with nothing to do, never emits an event.
 */

class DownloadsCompletedListener {
    /* The engine reports the last changes, e.g. of the other torrents, within this time */
    private static final int SETTLE_TIME = 3; /* s */

    private final TorrentSession session;

    DownloadsCompletedListener(@NonNull TorrentSession session) {
        this.session = session;
    }

    Observable<Boolean> listen() {
        return Observable.<Boolean>create((emitter) -> {
                    /*
                     * The engine also reports complete torrents as finished when they are loaded
                     * at the start or were checked. A download has only finished if data
                     * has arrived since the last time.
                     */
                    Map<String, Long> arrivedBefore = new ConcurrentHashMap<>();
                    var hasFinished = new AtomicBoolean();
                    var listener = new TorrentEngineListener() {
                        @Override
                        public void onTorrentFinished(@NonNull String id) {
                            var task = session.getTask(id);
                            long arrived = task == null ? 0 : task.getArrivedBytes();
                            var before = arrivedBefore.put(id, arrived);
                            if (arrived > (before == null ? 0 : before)) {
                                hasFinished.set(true);
                            }
                            /* The last one can also turn out to be complete after a recheck */
                            if (hasFinished.get()) {
                                emitter.onNext(true);
                            }
                        }
                    };
                    session.addListener(listener);
                    emitter.setDisposable(Disposable.fromAction(() -> session.removeListener(listener)));
                })
                .debounce(SETTLE_TIME, TimeUnit.SECONDS, Schedulers.io())
                .filter((__) -> isNothingLeft());
    }

    private boolean isNothingLeft() {
        for (var task : session.getTasks()) {
            var snapshot = session.getSnapshot(task.getTorrentId());
            if (snapshot == null || !snapshot.finished() && !snapshot.paused()) {
                return false;
            }
        }
        return true;
    }
}
