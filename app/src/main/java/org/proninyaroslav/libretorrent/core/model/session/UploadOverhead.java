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

import org.libtorrent4j.alerts.SessionStatsAlert;
import org.libtorrent4j.swig.libtorrent;

/*
 * The engine counts everything it sends as upload, also the requests for the data it downloads.
 * A fast download needs more than 25 kB/s for them. With a low upload limit the requests then
 * wait in line and the downloads get slower one after another, although the line isn't full.
 *
 * This measures these messages, so that the limit applies to uploaded files only.
 */

final class UploadOverhead {
    private static final int RESERVE = 6000; /* B/s */
    private static final int MIN_CHANGE = 1500; /* B/s */

    private int sentIdx = -1;
    private int payloadIdx = -1;
    private long lastOverhead = -1;
    private long lastTime;
    private double rate;
    private volatile int allowance = RESERVE * 2;

    int get() {
        return allowance;
    }

    void reset() {
        lastOverhead = -1;
        rate = 0;
        allowance = RESERVE * 2;
    }

    /*
     * Returns true if the limit has to be changed
     */

    boolean update(SessionStatsAlert alert, long now) {
        if (sentIdx < 0) {
            sentIdx = libtorrent.find_metric_idx_ex("net.sent_bytes");
            payloadIdx = libtorrent.find_metric_idx_ex("net.sent_payload_bytes");
        }
        long overhead = alert.value(sentIdx) - alert.value(payloadIdx);
        long previous = lastOverhead;
        long elapsed = now - lastTime;
        if (previous >= 0 && elapsed < 500) {
            return false;
        }
        lastOverhead = overhead;
        lastTime = now;
        if (previous < 0 || overhead < previous) {
            return false;
        }
        double current = (overhead - previous) * 1000.0 / elapsed;
        /* Up at once, down slowly */
        rate = Math.max(current, rate * 0.9);
        int wanted = (int) (rate * 1.2) + RESERVE;
        if (Math.abs(wanted - allowance) < Math.max(MIN_CHANGE, allowance / 10)) {
            return false;
        }
        allowance = wanted;
        return true;
    }
}
