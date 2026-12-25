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

package org.proninyaroslav.libretorrent.ui.detailtorrent;

import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.lifecycle.viewmodel.MutableCreationExtras;
import androidx.viewpager2.widget.ViewPager2;

import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.tabs.TabLayoutMediator;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.databinding.FragmentTorrentDetailsBinding;
import org.proninyaroslav.libretorrent.ui.home.HomeViewModel;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

/*
 * The panel with the details of one torrent. Without a torrent only the tab About has content.
 */

public class TorrentDetailsFragment extends Fragment {
    private static final String TAG = TorrentDetailsFragment.class.getSimpleName();
    /* The other tabs are made one after another once the first one is on the screen */
    private static final int LOAD_TABS_DELAY = 300; /* ms */
    private static final int LOAD_TAB_INTERVAL = 100; /* ms */

    private FragmentTorrentDetailsBinding binding;
    private HomeViewModel homeViewModel;
    /* Null without a torrent */
    @Nullable
    private TorrentDetailsViewModel viewModel;
    private final CompositeDisposable disposables = new CompositeDisposable();

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        binding = FragmentTorrentDetailsBinding.inflate(inflater, container, false);

        return binding.getRoot();
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        homeViewModel = new ViewModelProvider(requireActivity()).get(HomeViewModel.class);
        var torrentId = getArguments() == null
                ? null
                : TorrentDetailsFragmentArgs.fromBundle(getArguments()).getTorrentId();
        if (torrentId != null) {
            var extras = new MutableCreationExtras();
            extras.set(
                    ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY,
                    requireActivity().getApplication()
            );
            extras.set(TorrentDetailsViewModel.KEY_TORRENT_ID, torrentId);
            viewModel = new ViewModelProvider(
                    getViewModelStore(),
                    ViewModelProvider.Factory.from(TorrentDetailsViewModel.initializer),
                    extras
            ).get(TorrentDetailsViewModel.class);
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        binding.viewPager.setAdapter(new DetailPagerAdapter(this, viewModel != null));
        new TabLayoutMediator(binding.tabLayout, binding.viewPager,
                (tab, position) -> tab.setText(DetailPagerAdapter.Page.values()[position].title)
        ).attach();

        /* The same tab for the next torrent. After reading About a torrent starts with the first tab */
        int page = homeViewModel.getDetailsPage();
        if (viewModel != null && savedInstanceState == null
                && page == DetailPagerAdapter.Page.ABOUT.ordinal()) {
            page = DetailPagerAdapter.Page.STATE.ordinal();
            homeViewModel.setDetailsPage(page);
        }
        binding.viewPager.setCurrentItem(page, false);
        /* Tabs are only switched by a tap. On a phone held upright a swipe closes the details */
        binding.viewPager.setUserInputEnabled(false);
        binding.viewPager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                homeViewModel.setDetailsPage(position);
            }
        });

        view.postDelayed(loadNextTab, LOAD_TABS_DELAY);
    }

    /*
     * Tabs that were made once stay, so that switching between them never loads anything again
     */

    private final Runnable loadNextTab = new Runnable() {
        @Override
        public void run() {
            if (binding == null) {
                return;
            }
            int limit = Math.max(0, binding.viewPager.getOffscreenPageLimit()) + 1;
            if (limit < DetailPagerAdapter.Page.values().length) {
                binding.viewPager.setOffscreenPageLimit(limit);
                binding.getRoot().postDelayed(this, LOAD_TAB_INTERVAL);
            }
        }
    };

    @Override
    public void onDestroyView() {
        binding.getRoot().removeCallbacks(loadNextTab);
        super.onDestroyView();
        binding = null;
    }

    @Override
    public void onStart() {
        super.onStart();

        if (viewModel != null) {
            subscribeTorrentInfo(viewModel);
        }
    }

    @Override
    public void onStop() {
        super.onStop();

        disposables.clear();
    }

    private void subscribeTorrentInfo(@NonNull TorrentDetailsViewModel viewModel) {
        disposables.add(viewModel.observeTorrentMetaInfo()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(viewModel::updateInfo,
                        (Throwable e) -> {
                            Log.e(TAG, "Unable to get the meta info", e);
                            showMessage(R.string.error_fetch_link);
                        }));

        disposables.add(viewModel.observeTorrentInfoPair()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((info) -> viewModel.updateInfo(info.first, info.second),
                        (Throwable e) -> Log.e(TAG, "Unable to get the state", e)));

        disposables.add(viewModel.observeAdvancedTorrentInfo()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(viewModel::updateInfo,
                        (Throwable e) -> Log.e(TAG, "Unable to get the advanced state", e)));

        disposables.add(viewModel.observeFreeSpaceError()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((error) -> showMessage(R.string.error_free_space)));
    }

    private void showMessage(int text) {
        Snackbar.make(binding.getRoot(), text, Utils.MESSAGE_TIME).show();
    }
}
