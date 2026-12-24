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

import org.libtorrent4j.SessionManager;
import org.libtorrent4j.SettingsPack;
import org.libtorrent4j.swig.settings_pack;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/*
 * When and how the engine calls peers.
 *
 * By itself it calls every peer without encryption first, also those that support it. So most of
 * the time only encrypted connections are made, and once a minute there is a short time in which
 * the peers that refused are called without encryption. If encryption is required, that never
 * happens.
 *
 * The engine also calls a peer again only 60 seconds after the last connection to it. So after pause
 * and resume, or after all connections were renewed, a torrent would wait for a minute
 * although its peers are known. This shortens the wait for a moment.
 *
 * The waiting times get longer with every failed attempt, and after 3 of them the engine gives up on a
 * peer. A refused encryption isn't counted as a failure, but a peer that can't be reached is, so
 * the shortest wait is used only right after a start.
 */

class FastReconnect {
    private static final int NORMAL_WAIT = 60; /* s */
    private static final int REFUSED_WAIT = 15; /* s */
    private static final int START_WAIT = 4; /* s */
    private static final int SHORT_WAIT = 2; /* s */
    private static final int START_DURATION = 15; /* s */
    private static final int SHORT_DURATION = 20; /* s */
    private static final int ENCRYPTED_DURATION = 50; /* s */
    private static final int ALL_DURATION = 10; /* s */

    private final SessionManager session;
    private final ScheduledExecutorService worker;
    private final BooleanSupplier encryptionRequired;
    private ScheduledFuture<?> next;
    private boolean starting;

    FastReconnect(
            @NonNull SessionManager session,
            @NonNull ScheduledExecutorService worker,
            @NonNull BooleanSupplier encryptionRequired
    ) {
        this.session = session;
        this.worker = worker;
        this.encryptionRequired = encryptionRequired;
    }

    /*
     * After something was started or resumed, or has stalled
     */

    synchronized void start() {
        if (starting || !session.isRunning()) {
            return;
        }
        if (encryptionRequired.getAsBoolean()) {
            allowAll();
            return;
        }
        starting = true;
        apply(START_WAIT, true);
        schedule(this::allowAll, START_DURATION);
    }

    /*
     * Calls all known peers now, in every way the settings allow
     */

    synchronized void allowAll() {
        starting = false;
        apply(SHORT_WAIT, false);
        /* The shorter, the fewer peers are called without encryption that would support it */
        schedule(this::encryptedOnly, encryptionRequired.getAsBoolean() ? SHORT_DURATION : ALL_DURATION);
    }

    synchronized void reset() {
        if (next != null) {
            next.cancel(false);
            next = null;
        }
        starting = false;
    }

    private synchronized void encryptedOnly() {
        apply(NORMAL_WAIT, true);
        schedule(this::allowRefused, ENCRYPTED_DURATION);
    }

    private synchronized void allowRefused() {
        apply(encryptionRequired.getAsBoolean() ? NORMAL_WAIT : REFUSED_WAIT, false);
        schedule(this::encryptedOnly, ALL_DURATION);
    }

    private void schedule(Runnable step, int seconds) {
        if (next != null) {
            next.cancel(false);
        }
        next = session.isRunning() ? worker.schedule(step, seconds, TimeUnit.SECONDS) : null;
    }

    private void apply(int wait, boolean encryptedOnly) {
        if (!session.isRunning()) {
            return;
        }
        var policy = encryptedOnly || encryptionRequired.getAsBoolean()
                ? settings_pack.enc_policy.pe_forced
                : settings_pack.enc_policy.pe_enabled;
        var settings = new SettingsPack();
        settings.setInteger(settings_pack.int_types.min_reconnect_time.swigValue(), wait);
        settings.setInteger(settings_pack.int_types.out_enc_policy.swigValue(), policy.swigValue());
        session.applySettings(settings);
    }
}
