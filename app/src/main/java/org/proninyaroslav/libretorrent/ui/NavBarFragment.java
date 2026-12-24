/*
 * Copyright (C) 2025 Yaroslav Pronin <proninyaroslav@mail.ru>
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

package org.proninyaroslav.libretorrent.ui;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.navigation.fragment.NavHostFragment;

import org.proninyaroslav.libretorrent.MainActivity;
import org.proninyaroslav.libretorrent.R;

/*
 * Holds the list of torrents and its dialogs.
 */

public class NavBarFragment extends Fragment {
    private MainActivity activity;

    public NavBarFragment() {
        super(R.layout.fragment_nav_bar);
    }

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);

        if (context instanceof MainActivity a) {
            activity = a;
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        var navHostFragment = (NavHostFragment) getChildFragmentManager()
                .findFragmentById(R.id.nav_bar_host_fragment);
        var navController = navHostFragment == null ? null : navHostFragment.getNavController();
        activity.getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(), new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (navController != null
                        && !navController.navigateUp()
                        && !activity.getRootNavController().navigateUp()) {
                    activity.finish();
                }
            }
        });

        handleImplicitIntent();
    }

    public void handleImplicitIntent() {
        var i = activity.getIntent();
        Uri uri = null;
        // Implicit intent with path to torrent file or http link
        if (i.getData() != null) {
            uri = i.getData();
        } else if (i.hasExtra(Intent.EXTRA_TEXT)) {
            var text = i.getStringExtra(Intent.EXTRA_TEXT);
            uri = TextUtils.isEmpty(text) ? null : Uri.parse(text);
        } else if (i.hasExtra(Intent.EXTRA_STREAM) && i.getExtras() != null) {
            uri = (Uri) i.getExtras().get(Intent.EXTRA_STREAM);
        }
        if (uri != null) {
            activity.getRootNavController().navigate(NavBarFragmentDirections.actionAddTorrent(uri));
            // Avoid looping
            activity.setIntent(new Intent());
        }
    }
}
