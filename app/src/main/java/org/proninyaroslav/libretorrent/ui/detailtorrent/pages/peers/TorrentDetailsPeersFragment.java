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

package org.proninyaroslav.libretorrent.ui.detailtorrent.pages.peers;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Parcelable;
import android.util.Log;
import android.util.Pair;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.model.data.TorrentStateCode;
import org.proninyaroslav.libretorrent.core.model.data.PeerInfo;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.core.utils.WindowInsetsSide;
import org.proninyaroslav.libretorrent.databinding.FragmentTorrentDetailsPeersBinding;
import org.proninyaroslav.libretorrent.ui.detailtorrent.TorrentDetailsViewModel;

import java.util.List;
import java.util.stream.Collectors;

import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

/*
 * The fragment for displaying bittorrent peer list. Part of DetailTorrentFragment.
 */

public class TorrentDetailsPeersFragment extends Fragment
        implements PeerListAdapter.ClickListener {
    private static final String TAG = TorrentDetailsPeersFragment.class.getSimpleName();

    private static final String TAG_LIST_TRACKER_STATE = "list_tracker_state";

    private AppCompatActivity activity;
    private FragmentTorrentDetailsPeersBinding binding;
    private TorrentDetailsViewModel viewModel;
    private LinearLayoutManager layoutManager;
    private PeerListAdapter adapter;
    /* Save state scrolling */
    private Parcelable listPeerState;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private Disposable updates;

    public static TorrentDetailsPeersFragment newInstance() {
        var fragment = new TorrentDetailsPeersFragment();
        fragment.setArguments(new Bundle());

        return fragment;
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        binding = FragmentTorrentDetailsPeersBinding.inflate(inflater, container, false);

        Utils.applyWindowInsets(binding.peerList,
                WindowInsetsSide.BOTTOM | WindowInsetsSide.LEFT | WindowInsetsSide.RIGHT);

        return binding.getRoot();
    }

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);

        if (context instanceof AppCompatActivity a) {
            activity = a;
        }
    }

    @Override
    public void onStop() {
        super.onStop();

        disposables.clear();
    }

    @Override
    public void onStart() {
        super.onStart();

        disposables.add(subscribe(true));
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        if (activity == null) {
            activity = (AppCompatActivity) getActivity();
        }

        viewModel = new ViewModelProvider(requireParentFragment())
                .get(TorrentDetailsViewModel.class);

        layoutManager = new LinearLayoutManager(activity);
        binding.peerList.setLayoutManager(layoutManager);
        binding.peerList.setEmptyView(binding.emptyViewPeerList);
        binding.emptyViewPeerList.setText(R.string.loading);
        adapter = new PeerListAdapter(this);
        /* Peers come and go all the time. Fading rows in and out left gaps in the list */
        binding.peerList.setItemAnimator(null);
        binding.peerList.addItemDecoration(Utils.buildListDivider(activity));
        binding.peerList.setAdapter(adapter);
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        if (layoutManager != null) {
            listPeerState = layoutManager.onSaveInstanceState();
            outState.putParcelable(TAG_LIST_TRACKER_STATE, listPeerState);
        }

        super.onSaveInstanceState(outState);
    }

    @Override
    public void onViewStateRestored(Bundle savedInstanceState) {
        super.onViewStateRestored(savedInstanceState);

        if (savedInstanceState != null) {
            listPeerState = savedInstanceState.getParcelable(TAG_LIST_TRACKER_STATE);
        }
    }

    @Override
    public void onPause() {
        super.onPause();

        if (updates != null) {
            updates.dispose();
        }
    }

    @Override
    public void onResume() {
        super.onResume();

        updates = subscribe(false);

        if (listPeerState != null && layoutManager != null) {
            layoutManager.onRestoreInstanceState(listPeerState);
        }
    }

    /*
     * The first answer is fetched as soon as the tab exists, even if it isn't open yet. After
     * that the list is updated while the tab is open, and keeps what it has when it isn't.
     */

    private Disposable subscribe(boolean onlyOnce) {
        /* The state too: without any peers only the text can change */
        var items = Flowable.combineLatest(
                viewModel.observePeers(),
                viewModel.observeTorrentInfo().map((info) -> info.stateCode).distinctUntilChanged(),
                (peers, state) -> new Pair<>(
                        peers.stream().map(PeerItem::new).collect(Collectors.toList()), state));
        return (onlyOnce ? items.take(1) : items)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((pair) -> {
                    var list = pair.first;
                    binding.emptyViewPeerList.setText(getNobodyText(pair.second));
                    adapter.submitList(list);
                    showSummary(list);
                }, (e) -> Log.e(TAG, "Unable to get the list", e));
    }

    /*
     * Nobody is called while the torrent is paused
     */

    @StringRes
    private static int getNobodyText(TorrentStateCode state) {
        return switch (state) {
            case PAUSED -> R.string.peer_list_paused;
            case DOWNLOADING, DOWNLOADING_METADATA, SEEDING -> R.string.peer_list_reconnecting;
            default -> R.string.peer_list_nobody;
        };
    }

    /*
     * Peers that are still being called aren't counted
     */

    private void showSummary(List<PeerItem> peers) {
        int connected = 0;
        int encrypted = 0;
        for (var peer : peers) {
            connected += peer.security == PeerInfo.Security.UNKNOWN ? 0 : 1;
            encrypted += peer.security == PeerInfo.Security.ENCRYPTED ? 1 : 0;
        }
        binding.summary.setVisibility(peers.isEmpty() ? View.GONE : View.VISIBLE);
        binding.summary.setText(getResources()
                .getQuantityString(R.plurals.peers_summary, connected, connected, encrypted));
    }

    @Override
    public boolean onItemLongClick(@NonNull PeerItem item) {
        sharePeerIp(item.ip);

        return true;
    }

    private void sharePeerIp(String ip) {
        Intent sharingIntent = new Intent(android.content.Intent.ACTION_SEND);
        sharingIntent.setType("text/plain");
        sharingIntent.putExtra(android.content.Intent.EXTRA_SUBJECT, "ip");
        sharingIntent.putExtra(android.content.Intent.EXTRA_TEXT, ip);

        startActivity(Intent.createChooser(sharingIntent, getString(R.string.share_via)));
    }
}
