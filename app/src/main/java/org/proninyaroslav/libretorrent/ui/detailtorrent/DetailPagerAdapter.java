/*
 * Copyright (C) 2018-2025 Yaroslav Pronin <proninyaroslav@mail.ru>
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

package org.proninyaroslav.libretorrent.ui.detailtorrent;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.fragment.app.Fragment;
import androidx.viewpager2.adapter.FragmentStateAdapter;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.ui.detailtorrent.pages.AboutFragment;
import org.proninyaroslav.libretorrent.ui.detailtorrent.pages.TorrentDetailsInfoFragment;
import org.proninyaroslav.libretorrent.ui.detailtorrent.pages.TorrentDetailsStateFragment;
import org.proninyaroslav.libretorrent.ui.detailtorrent.pages.files.TorrentsDetailsFilesFragment;
import org.proninyaroslav.libretorrent.ui.detailtorrent.pages.peers.TorrentDetailsPeersFragment;
import org.proninyaroslav.libretorrent.ui.detailtorrent.pages.trackers.TorrentDetailsTrackersFragment;

public class DetailPagerAdapter extends FragmentStateAdapter {
    public enum Page {
        STATE(R.string.torrent_state),
        INFO(R.string.torrent_info),
        FILES(R.string.torrent_files),
        TRACKERS(R.string.torrent_trackers),
        PEERS(R.string.torrent_peers),
        /* About the app. Also there without a torrent */
        ABOUT(R.string.about);

        @StringRes
        public final int title;

        Page(@StringRes int title) {
            this.title = title;
        }
    }

    private final boolean hasTorrent;

    public DetailPagerAdapter(@NonNull Fragment fragment, boolean hasTorrent) {
        super(fragment);

        this.hasTorrent = hasTorrent;
    }

    @NonNull
    @Override
    public Fragment createFragment(int position) {
        var page = Page.values()[position];
        if (page == Page.ABOUT) {
            return new AboutFragment();
        }
        if (!hasTorrent) {
            return new BlankFragment();
        }
        return switch (page) {
            case INFO -> TorrentDetailsInfoFragment.newInstance();
            case FILES -> TorrentsDetailsFilesFragment.newInstance();
            case TRACKERS -> TorrentDetailsTrackersFragment.newInstance();
            case PEERS -> TorrentDetailsPeersFragment.newInstance();
            default -> TorrentDetailsStateFragment.newInstance();
        };
    }

    @Override
    public int getItemCount() {
        return Page.values().length;
    }
}
