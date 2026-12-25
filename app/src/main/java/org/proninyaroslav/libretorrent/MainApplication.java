/*
 * Copyright (C) 2016-2025 Yaroslav Pronin <proninyaroslav@mail.ru>
 *
 * This file is part of LibreTorrent.
 *
 * LibreTorrent is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LibreTorrent is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LibreTorrent.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.proninyaroslav.libretorrent;

import android.annotation.SuppressLint;
import android.content.Context;
import android.database.CursorWindow;
import android.util.Log;

import android.app.Application;

import androidx.appcompat.app.AppCompatDelegate;

import org.proninyaroslav.libretorrent.core.RepositoryHelper;
import org.proninyaroslav.libretorrent.core.settings.SettingsRepository;
import org.proninyaroslav.libretorrent.core.utils.LocaleHelper;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.core.utils.CrashLog;
import org.proninyaroslav.libretorrent.ui.TorrentNotifier;

public class MainApplication extends Application {
    public static final String TAG = MainApplication.class.getSimpleName();

    @Override
    protected void attachBaseContext(Context base) {
        SettingsRepository pref = RepositoryHelper.getSettingsRepository(base);
        String locale = pref.locale();
        Context context = LocaleHelper.wrapContext(base, locale);
        super.attachBaseContext(context);
    }

    @Override
    public void onCreate() {
        super.onCreate();

        CrashLog.install(this);

        increaseCursorWindowSize();

        TorrentNotifier.getInstance(this).makeNotifyChans();

        SettingsRepository pref = RepositoryHelper.getSettingsRepository(this);
        LocaleHelper.setLocale(pref.locale());

        Utils.applyNightMode(this);
    }

    /** @noinspection JavaReflectionMemberAccess*/
    @SuppressLint("DiscouragedPrivateApi")
    private void increaseCursorWindowSize() {
        try {
            var field = CursorWindow.class.getDeclaredField("sCursorWindowSize");
            field.setAccessible(true);
            field.set(null, 100 * 1024 * 1024); // 100MB
        } catch (Exception e) {
            Log.e(TAG, "Unable to increase CursorWindow size", e);
        }
    }
}