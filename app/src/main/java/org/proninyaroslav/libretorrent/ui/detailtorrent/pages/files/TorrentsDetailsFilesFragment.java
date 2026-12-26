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

package org.proninyaroslav.libretorrent.ui.detailtorrent.pages.files;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcelable;
import android.text.format.Formatter;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.MimeTypeMap;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.databinding.DataBindingUtil;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.selection.SelectionTracker;
import androidx.recyclerview.selection.StorageStrategy;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.snackbar.Snackbar;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.model.filetree.BencodeFileTree;
import org.proninyaroslav.libretorrent.core.model.filetree.FilePriority;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.core.utils.WindowInsetsSide;
import org.proninyaroslav.libretorrent.databinding.FragmentTorrentDetailsFilesBinding;
import org.proninyaroslav.libretorrent.ui.detailtorrent.TorrentDetailsViewModel;
import org.proninyaroslav.libretorrent.ui.home.HomeViewModel;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

/*
 * The fragment for list files of torrent. Part of TorrentDetailsFragment.
 */

public class TorrentsDetailsFilesFragment extends Fragment
        implements TorrentContentFilesAdapter.ClickListener {
    private static final String TAG = TorrentsDetailsFilesFragment.class.getSimpleName();

    private static final String TAG_LIST_FILES_STATE = "list_files_state";
    private static final String SELECTION_TRACKER_ID = "selection_tracker_0";

    private AppCompatActivity activity;
    private FragmentTorrentDetailsFilesBinding binding;
    private TorrentDetailsViewModel viewModel;
    private HomeViewModel homeViewModel;
    private LinearLayoutManager layoutManager;
    private SelectionTracker<TorrentContentFileItem> selectionTracker;
    private TorrentContentFilesAdapter adapter;
    /* Save state scrolling */
    private Parcelable listFilesState;
    private final CompositeDisposable disposables = new CompositeDisposable();

    public static TorrentsDetailsFilesFragment newInstance() {
        var fragment = new TorrentsDetailsFilesFragment();
        fragment.setArguments(new Bundle());

        return fragment;
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        binding = DataBindingUtil.inflate(inflater, R.layout.fragment_torrent_details_files, container, false);

        Utils.applyWindowInsets(binding.fileList,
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

        subscribeAdapter();
    }

    private void subscribeAdapter() {
        disposables.add(viewModel.getDirChildren()
                .subscribeOn(Schedulers.computation())
                .flatMapSingle((state) ->
                        Flowable.fromIterable(state.items())
                                .map((tree) -> new TorrentContentFileItem(tree, state.searchActive()))
                                .toList()
                )
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((children) -> {
                    adapter.submitList(children);
                    updateFileSize();
                }));
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        if (activity == null) {
            activity = (AppCompatActivity) getActivity();
        }

        var provider = new ViewModelProvider(requireParentFragment());
        viewModel = provider.get(TorrentDetailsViewModel.class);
        homeViewModel = new ViewModelProvider(requireActivity()).get(HomeViewModel.class);
        binding.setViewModel(viewModel);

        layoutManager = new LinearLayoutManager(activity);
        binding.fileList.setLayoutManager(layoutManager);
        adapter = new TorrentContentFilesAdapter(this);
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
        binding.fileList.setItemAnimator(animator);
        binding.fileList.setAdapter(adapter);

        selectionTracker = new SelectionTracker.Builder<>(
                SELECTION_TRACKER_ID,
                binding.fileList,
                new TorrentContentFilesAdapter.KeyProvider(adapter),
                new TorrentContentFilesAdapter.ItemLookup(binding.fileList),
                StorageStrategy.createParcelableStorage(TorrentContentFileItem.class))
                /*
                 * It would select with a long press. Here a tap does that, and a long press opens
                 * the file, see onItemClicked. So it only keeps what is selected.
                 */
                .withGestureTooltypes()
                .withPointerTooltypes()
                .withSelectionPredicate(new SelectionTracker.SelectionPredicate<>() {
                    @Override
                    public boolean canSetStateForKey(@NonNull TorrentContentFileItem key, boolean nextState) {
                        return !key.name.equals(BencodeFileTree.PARENT_DIR);
                    }

                    @Override
                    public boolean canSetStateAtPosition(int position, boolean nextState) {
                        return true;
                    }

                    @Override
                    public boolean canSelectMultiple() {
                        return true;
                    }
                })
                .build();

        if (savedInstanceState != null) {
            selectionTracker.onRestoreInstanceState(savedInstanceState);
        }
        adapter.setSelectionTracker(selectionTracker);
    }

    private void updateFileSize() {
        if (viewModel.fileTree == null) {
            return;
        }

        binding.filesSize.setText(getString(R.string.files_size,
                Formatter.formatFileSize(activity.getApplicationContext(),
                        viewModel.fileTree.nonIgnoreFileSize()),
                Formatter.formatFileSize(activity.getApplicationContext(),
                        viewModel.fileTree.size())));
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        if (layoutManager != null) {
            listFilesState = layoutManager.onSaveInstanceState();
            outState.putParcelable(TAG_LIST_FILES_STATE, listFilesState);
        }
        if (selectionTracker != null) {
            selectionTracker.onSaveInstanceState(outState);
        }

        super.onSaveInstanceState(outState);
    }

    @Override
    public void onViewStateRestored(@Nullable Bundle savedInstanceState) {
        super.onViewStateRestored(savedInstanceState);

        if (savedInstanceState != null) {
            listFilesState = savedInstanceState.getParcelable(TAG_LIST_FILES_STATE);
        }
    }

    @Override
    public void onResume() {
        super.onResume();

        if (listFilesState != null && layoutManager != null) {
            layoutManager.onRestoreInstanceState(listFilesState);
        }
        homeViewModel.setFileSelection(fileSelection);
    }

    @Override
    public void onPause() {
        homeViewModel.removeFileSelection(fileSelection);

        super.onPause();
    }

    @Override
    public void onItemClicked(@NonNull TorrentContentFileItem item) {
        if (isFile(item)) {
            toggleSelection(item);
        } else if (item.name.equals(BencodeFileTree.PARENT_DIR)) {
            /* What can't be seen can't be changed */
            selectionTracker.clearSelection();
            viewModel.upToParentDirectory();
        } else if (selectionTracker.hasSelection()) {
            toggleSelection(item);
        } else {
            viewModel.chooseDirectory(item.name);
        }
    }

    @Override
    public boolean onItemLongClicked(@NonNull TorrentContentFileItem item) {
        if (isFile(item)) {
            openFile(item);
        } else if (item.name.equals(BencodeFileTree.PARENT_DIR)) {
            return false;
        } else {
            selectionTracker.select(item);
        }
        return true;
    }

    private static boolean isFile(TorrentContentFileItem item) {
        /* A path: found by the search, always a file */
        return item.path != null || item.isFile;
    }

    private void toggleSelection(TorrentContentFileItem item) {
        if (!selectionTracker.deselect(item)) {
            selectionTracker.select(item);
        }
    }

    @Override
    public void onItemCheckedChanged(@NonNull TorrentContentFileItem item, boolean selected) {
        var priority = new FilePriority(selected ? FilePriority.Type.NORMAL : FilePriority.Type.IGNORE);
        if (item.path != null) {
            viewModel.applyPriorityByIndex(Collections.singletonList(item.index), priority);
        } else {
            viewModel.applyPriority(Collections.singletonList(item.name), priority);
        }
        updateFileSize();
    }

    /*
     * The menu of the bar sets the priority of the highlighted files
     */

    private final HomeViewModel.FileSelection fileSelection = new HomeViewModel.FileSelection() {
        @Override
        public boolean isEmpty() {
            return !selectionTracker.hasSelection();
        }

        @NonNull
        @Override
        public FilePriority.Type getPriority() {
            var items = getSelectedItems();
            return (viewModel.isSearchActive()
                    ? viewModel.getFilesPriorityByIndex(indexesOf(items))
                    : viewModel.getFilesPriority(namesOf(items))).getType();
        }

        @Override
        public void setPriority(@NonNull FilePriority.Type priority) {
            changePriority(priority);
        }
    };

    private List<TorrentContentFileItem> getSelectedItems() {
        var items = new ArrayList<TorrentContentFileItem>();
        selectionTracker.getSelection().forEach(items::add);
        return items;
    }

    private void changePriority(FilePriority.Type priorityType) {
        var priority = new FilePriority(priorityType);
        var items = getSelectedItems();
        if (viewModel.isSearchActive()) {
            viewModel.applyPriorityByIndex(indexesOf(items), priority);
        } else {
            viewModel.applyPriority(namesOf(items), priority);
        }
        updateFileSize();
        selectionTracker.clearSelection();
    }

    private List<String> namesOf(List<TorrentContentFileItem> items) {
        return items.stream().map((item) -> item.name).toList();
    }

    private List<Integer> indexesOf(List<TorrentContentFileItem> items) {
        return items.stream().map((item) -> item.index).toList();
    }

    private void openFile(TorrentContentFileItem item) {
        boolean isUnfinished = item.receivedBytes < item.size && isMedia(item.name);
        if (isUnfinished && item.receivedBytes == 0) {
            showMessage(R.string.file_not_downloaded);
            return;
        }
        if (isUnfinished && !(viewModel.mutableParams.isSequentialDownload()
                && viewModel.mutableParams.isFirstLastPiecePriority())) {
            /* A player needs the start of the file, often its end too, and then one piece after the other */
            showMessage(R.string.file_needs_sequential);
            return;
        }

        var pathSingle = item.path != null
                ? viewModel.getFilePathByIndex(item.index)
                : viewModel.getFilePath(item.name);

        disposables.add(pathSingle
                .map((path) -> {
                    if (isUnfinished && !hasStart(path)) {
                        throw new FileNotFoundException("No data yet at the start of " + path);
                    }
                    return path;
                })
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        (path) -> openFile(item.name, path),
                        (err) -> handleOpenFileError(item, err)
                ));
    }

    private void openFile(String fileName, Uri path) {
        if (fileName == null || path == null) {
            return;
        }

        startActivity(viewModel.makeOpenFileIntent(fileName, path));
    }

    private static boolean isMedia(String name) {
        var type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT));
        return type != null && (type.startsWith("video/") || type.startsWith("audio/"));
    }

    /*
     * What isn't downloaded yet reads as zeros. No video or audio file begins with that many
     */

    private boolean hasStart(Uri path) throws IOException {
        try (var stream = activity.getContentResolver().openInputStream(path)) {
            for (int i = 0; stream != null && i < 64; i++) {
                if (stream.read() > 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private void handleOpenFileError(TorrentContentFileItem item, Throwable err) {
        Log.e(TAG, "Unable to open file: " + Log.getStackTraceString(err));
        showMessage(!(err instanceof FileNotFoundException) ? R.string.unable_to_open_file
                : item.receivedBytes < item.size ? R.string.file_not_downloaded
                : R.string.file_gone);
    }

    private void showMessage(@StringRes int text) {
        Snackbar.make(activity, binding.coordinatorLayout, getString(text),
                        text == R.string.file_needs_sequential ? Utils.MESSAGE_TIME + 2000 : Utils.MESSAGE_TIME)
                /* Never cut off, on a phone neither */
                .setTextMaxLines(6)
                .show();
    }
}
