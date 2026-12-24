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

package org.proninyaroslav.libretorrent.ui.detailtorrent.pages.trackers;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Parcelable;
import android.text.TextUtils;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.selection.MutableSelection;
import androidx.recyclerview.selection.SelectionPredicates;
import androidx.recyclerview.selection.SelectionTracker;
import androidx.recyclerview.selection.StorageStrategy;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.core.utils.WindowInsetsSide;
import org.proninyaroslav.libretorrent.databinding.FragmentTorrentDetailsTrackerListBinding;
import org.proninyaroslav.libretorrent.ui.detailtorrent.TorrentDetailsFragmentDirections;
import org.proninyaroslav.libretorrent.ui.detailtorrent.TorrentDetailsViewModel;

import io.reactivex.rxjava3.core.Observable;
import java.util.stream.Collectors;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

/*
 * The fragment for displaying bittorrent trackers list. Part of DetailTorrentFragment.
 */

public class TorrentDetailsTrackersFragment extends Fragment {
    private static final String TAG = TorrentDetailsTrackersFragment.class.getSimpleName();

    private static final String SELECTION_TRACKER_ID = "selection_tracker_0";
    private static final String TAG_LIST_TRACKER_STATE = "list_tracker_state";
    private static final String KEY_DELETE_TRACKERS_DIALOG_REQUEST = TAG + "_delete_trackers_dialog";

    private AppCompatActivity activity;
    private FragmentTorrentDetailsTrackerListBinding binding;
    private TorrentDetailsViewModel viewModel;
    private LinearLayoutManager layoutManager;
    private SelectionTracker<TrackerItem> selectionTracker;
    private TrackerListAdapter adapter;
    /* Save state scrolling */
    private Parcelable listTrackerState;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private Disposable updates;

    public static TorrentDetailsTrackersFragment newInstance() {
        var fragment = new TorrentDetailsTrackersFragment();
        fragment.setArguments(new Bundle());

        return fragment;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        setDeleteTrackersDialogListener();
    }

    private void setDeleteTrackersDialogListener() {
        requireParentFragment().getParentFragmentManager().setFragmentResultListener(
                KEY_DELETE_TRACKERS_DIALOG_REQUEST,
                this,
                (requestKey, result) -> {
                    var resultValue = (DeleteTrackersDialog.Result) result
                            .getSerializable(DeleteTrackersDialog.KEY_RESULT_VALUE);
                    if (resultValue == null) {
                        return;
                    }
                    switch (resultValue) {
                        case DELETE -> deleteTrackers();
                        case CANCEL -> {
                        }
                    }
                });
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        binding = FragmentTorrentDetailsTrackerListBinding.inflate(inflater, container, false);

        Utils.applyWindowInsets(binding.trackerList,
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

        ViewModelProvider provider = new ViewModelProvider(requireParentFragment());
        viewModel = provider.get(TorrentDetailsViewModel.class);

        layoutManager = new LinearLayoutManager(activity);
        binding.trackerList.setLayoutManager(layoutManager);
        binding.trackerList.setEmptyView(binding.emptyViewTrackerList);
        binding.emptyViewTrackerList.setText(R.string.loading);
        adapter = new TrackerListAdapter();
        /*
         * A RecyclerView by default creates another copy of the ViewHolder in order to
         * fade the views into each other. This causes the problem because the old ViewHolder gets
         * the payload but then the new one doesn't. So needs to explicitly tell it to reuse the old one.
         */
        DefaultItemAnimator animator = new DefaultItemAnimator() {
            @Override
            public boolean canReuseUpdatedViewHolder(@NonNull RecyclerView.ViewHolder viewHolder) {
                return true;
            }
        };
        binding.trackerList.setItemAnimator(animator);
        binding.trackerList.addItemDecoration(Utils.buildListDivider(activity));
        binding.trackerList.setAdapter(adapter);

        selectionTracker = new SelectionTracker.Builder<>(
                SELECTION_TRACKER_ID,
                binding.trackerList,
                new TrackerListAdapter.KeyProvider(adapter),
                new TrackerListAdapter.ItemLookup(binding.trackerList),
                StorageStrategy.createParcelableStorage(TrackerItem.class))
                .withSelectionPredicate(SelectionPredicates.createSelectAnything())
                .build();

        selectionTracker.addObserver(new SelectionTracker.SelectionObserver<>() {
            @Override
            public void onSelectionChanged() {
                super.onSelectionChanged();
                updateSelectionRow();
            }

            @Override
            public void onSelectionRestored() {
                super.onSelectionRestored();
                updateSelectionRow();
            }
        });

        if (savedInstanceState != null) {
            selectionTracker.onRestoreInstanceState(savedInstanceState);
        }
        adapter.setSelectionTracker(selectionTracker);

        binding.selection.selectionShare.setVisibility(View.VISIBLE);
        binding.selection.selectionShare.setOnClickListener((v) -> {
            shareUrl();
            selectionTracker.clearSelection();
        });
        binding.selection.selectionDelete.setVisibility(View.VISIBLE);
        binding.selection.selectionDelete.setOnClickListener((v) -> deleteTrackersDialog());
        binding.selection.selectionClose.setOnClickListener((v) -> selectionTracker.clearSelection());
        updateSelectionRow();
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        if (layoutManager != null) {
            listTrackerState = layoutManager.onSaveInstanceState();
            outState.putParcelable(TAG_LIST_TRACKER_STATE, listTrackerState);
        }
        if (selectionTracker != null) {
            selectionTracker.onSaveInstanceState(outState);
        }

        super.onSaveInstanceState(outState);
    }

    @Override
    public void onViewStateRestored(Bundle savedInstanceState) {
        super.onViewStateRestored(savedInstanceState);

        if (savedInstanceState != null) {
            listTrackerState = savedInstanceState.getParcelable(TAG_LIST_TRACKER_STATE);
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

        if (listTrackerState != null && layoutManager != null) {
            layoutManager.onRestoreInstanceState(listTrackerState);
        }
    }

    /*
     * The first answer is fetched as soon as the tab exists, even if it isn't open yet. After
     * that the list is updated while the tab is open, and keeps what it has when it isn't.
     */

    private Disposable subscribe(boolean onlyOnce) {
        var items = viewModel.observeTrackers();
        return (onlyOnce ? items.take(1) : items)
                .subscribeOn(Schedulers.io())
                .map((list) -> list.stream().map(TrackerItem::new).collect(Collectors.toList()))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((list) -> {
                    binding.emptyViewTrackerList.setText(R.string.tracker_list_empty);
                    adapter.submitList(list);
                }, (e) -> Log.e(TAG, "Unable to get the list", e));
    }

    private void updateSelectionRow() {
        int count = selectionTracker.getSelection().size();
        binding.selection.getRoot().setVisibility(count == 0 ? View.GONE : View.VISIBLE);
        binding.selection.selectionCount.setText(getString(R.string.items_selected, count));
    }

    private void deleteTrackersDialog() {
        if (!isAdded()) {
            return;
        }

        var action = TorrentDetailsFragmentDirections.actionDeleteTrackersDialog(
                selectionTracker.getSelection().size(),
                KEY_DELETE_TRACKERS_DIALOG_REQUEST
        );
        NavHostFragment.findNavController(this).navigate(action);
    }

    private void deleteTrackers() {
        MutableSelection<TrackerItem> selections = new MutableSelection<>();
        selectionTracker.copySelection(selections);

        disposables.add(Observable.fromIterable(selections)
                .map((selection -> selection.url))
                .toList()
                .subscribe((urls) -> viewModel.deleteTrackers(urls)));

        selectionTracker.clearSelection();
    }

    private void shareUrl() {
        MutableSelection<TrackerItem> selections = new MutableSelection<>();
        selectionTracker.copySelection(selections);

        disposables.add(Observable.fromIterable(selections)
                .map((selection -> selection.url))
                .toList()
                .subscribe((urls) -> {
                    Intent sharingIntent = new Intent(android.content.Intent.ACTION_SEND);
                    sharingIntent.setType("text/plain");
                    sharingIntent.putExtra(android.content.Intent.EXTRA_SUBJECT, "url");

                    if (urls.size() == 1)
                        sharingIntent.putExtra(android.content.Intent.EXTRA_TEXT, urls.get(0));
                    else
                        sharingIntent.putExtra(android.content.Intent.EXTRA_TEXT,
                                TextUtils.join(Utils.getLineSeparator(), urls));

                    startActivity(Intent.createChooser(sharingIntent, getString(R.string.share_via)));
                }));
    }
}
