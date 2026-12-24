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

import androidx.annotation.NonNull;

import org.libtorrent4j.TorrentFlags;
import org.libtorrent4j.swig.torrent_flags_t;
import org.libtorrent4j.swig.torrent_status;
import org.proninyaroslav.libretorrent.core.model.data.TorrentInfo;
import org.proninyaroslav.libretorrent.core.model.data.TorrentStateCode;

/*
 * Immutable copy of the live values shown for one torrent.
 *
 * libtorrent pushes these for all changed torrents in a single state_update alert, so the
 * interface never has to ask the engine (and wait for its network thread) torrent by torrent.
 */

public record TorrentSnapshot(
        @NonNull TorrentStateCode stateCode,
        int progress,
        long receivedBytes,
        /* Everything that came in since the start of the app, never gets smaller */
        long arrivedBytes,
        long sentBytes,
        long totalWanted,
        long downloadSpeed,
        long uploadSpeed,
        long eta,
        int totalPeers,
        int connectedPeers,
        boolean sequentialDownload,
        boolean finished,
        /* By the user, not by the queue */
        boolean paused,
        boolean hasMetadata,
        /* Its turn to be checked hasn't come yet */
        boolean waitingForCheck
) {
    static TorrentSnapshot from(@NonNull torrent_status s) {
        torrent_flags_t flags = s.getFlags();
        boolean paused = flags.and_(TorrentFlags.PAUSED).non_zero();
        boolean autoManaged = flags.and_(TorrentFlags.AUTO_MANAGED).non_zero();
        boolean finished = s.getIs_finished();
        TorrentStateCode code = stateCode(s, paused, autoManaged, finished);

        long wanted = s.getTotal_wanted();
        long left = wanted - s.getTotal_wanted_done();
        /* While checking, the engine still reports the speed from before */
        long down = code != TorrentStateCode.DOWNLOADING ? 0 : s.getDownload_payload_rate();
        long up = paused || code == TorrentStateCode.CHECKING ? 0 : s.getUpload_payload_rate();
        long received = s.getTotal_done();
        int progress = Math.max(0, Math.min(100, s.getProgress_ppm() / 10000));
        boolean waiting = false;
        if (code == TorrentStateCode.CHECKING) {
            /* How much is checked, not how much is downloaded */
            waiting = paused;
            received = waiting ? 0 : (long) (wanted * (s.getProgress_ppm() / 1e6));
            progress = waiting ? 0 : progress;
        }
        long eta;
        if (code != TorrentStateCode.DOWNLOADING || (left > 0 && down <= 0)) {
            eta = TorrentInfo.MAX_ETA;
        } else {
            eta = left <= 0 ? 0 : Math.min(left / down, TorrentInfo.MAX_ETA);
        }
        int swarm = s.getNum_complete() + s.getNum_incomplete();

        return new TorrentSnapshot(
                code,
                progress,
                received,
                s.getTotal_payload_download(),
                s.getAll_time_upload(),
                wanted,
                down,
                up,
                eta,
                swarm > 0 ? swarm : s.getList_peers(),
                s.getNum_peers(),
                flags.and_(TorrentFlags.SEQUENTIAL_DOWNLOAD).non_zero(),
                finished,
                paused && !autoManaged,
                s.getHas_metadata(),
                waiting
        );
    }

    /*
     * How it looks as soon as the engine has done what the button was pressed for
     */

    TorrentSnapshot withPaused(boolean paused) {
        if (paused == this.paused) {
            return this;
        }
        TorrentStateCode code;
        if (paused) {
            code = finished ? TorrentStateCode.FINISHED : TorrentStateCode.PAUSED;
        } else if (!hasMetadata) {
            code = TorrentStateCode.DOWNLOADING_METADATA;
        } else {
            code = finished ? TorrentStateCode.SEEDING : TorrentStateCode.DOWNLOADING;
        }
        return new TorrentSnapshot(code, progress, receivedBytes, arrivedBytes, sentBytes, totalWanted,
                0, 0, TorrentInfo.MAX_ETA, totalPeers, connectedPeers, sequentialDownload, finished,
                paused, hasMetadata, false);
    }

    private static TorrentStateCode stateCode(
            torrent_status s,
            boolean paused,
            boolean autoManaged,
            boolean finished
    ) {
        var state = s.getState();
        boolean checking = state == torrent_status.state_t.checking_files
                || state == torrent_status.state_t.checking_resume_data;
        if (paused) {
            if (checking && autoManaged) {
                /* The engine checks one torrent after another */
                return TorrentStateCode.CHECKING;
            }
            if (finished) {
                return TorrentStateCode.FINISHED;
            }
            /* Paused by the queue, not by the user: it starts by itself when a slot is free */
            return autoManaged ? TorrentStateCode.QUEUED : TorrentStateCode.PAUSED;
        }
        if (checking) {
            return TorrentStateCode.CHECKING;
        } else if (state == torrent_status.state_t.downloading_metadata) {
            return TorrentStateCode.DOWNLOADING_METADATA;
        } else if (finished) {
            return TorrentStateCode.SEEDING;
        } else if (state == torrent_status.state_t.downloading) {
            return TorrentStateCode.DOWNLOADING;
        }
        return TorrentStateCode.UNKNOWN;
    }
}
