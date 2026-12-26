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

package org.proninyaroslav.libretorrent.ui.home;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.drawable.AnimatedVectorDrawable;
import android.graphics.drawable.InsetDrawable;
import android.os.Bundle;
import android.os.Parcelable;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.view.ContextThemeWrapper;
import androidx.appcompat.view.menu.MenuBuilder;
import androidx.appcompat.widget.PopupMenu;
import androidx.interpolator.view.animation.FastOutSlowInInterpolator;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavOptions;
import androidx.navigation.fragment.AbstractListDetailFragment;
import androidx.navigation.fragment.NavHostFragment;
import androidx.preference.PreferenceManager;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.slidingpanelayout.widget.SlidingPaneLayout;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.snackbar.Snackbar;

import org.proninyaroslav.libretorrent.MainActivity;
import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.RepositoryHelper;
import org.proninyaroslav.libretorrent.core.model.data.TorrentListState;
import org.proninyaroslav.libretorrent.core.settings.SettingsRepository;
import org.proninyaroslav.libretorrent.core.sorting.TorrentSorting;
import org.proninyaroslav.libretorrent.core.sorting.TorrentSortingComparator;
import org.proninyaroslav.libretorrent.core.utils.Perf;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.core.utils.WindowInsetsSide;
import org.proninyaroslav.libretorrent.databinding.FragmentHomeBinding;
import org.proninyaroslav.libretorrent.ui.NavBarFragment;
import org.proninyaroslav.libretorrent.ui.NavBarFragmentDirections;
import org.proninyaroslav.libretorrent.ui.detailtorrent.TorrentDetailsFragmentArgs;
import org.proninyaroslav.libretorrent.ui.detailtorrent.TorrentDetailsFragmentDirections;
import org.proninyaroslav.libretorrent.ui.filemanager.FileManagerConfig;
import org.proninyaroslav.libretorrent.ui.filemanager.FileManagerFragment;
import org.proninyaroslav.libretorrent.ui.home.model.TorrentListItemState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

/*
 * The list of torrents and the panel with the details.
 */

public class HomeFragment extends AbstractListDetailFragment {
    private static final String TAG = HomeFragment.class.getSimpleName();

    private static final String TAG_TORRENT_LIST_STATE = "torrent_list_state";
    private static final int MIN_LIST_WIDTH = 380;
    private static final int PANE_ANIMATION_TIME = 200; /* ms */
    private static final String KEY_FILE_MANAGER_DIALOG_REQUEST = TAG + "_file_manager_dialog";
    private static final String KEY_DELETE_TORRENT_DIALOG_REQUEST = TAG + "_delete_torrent_dialog";
    /* The newest torrent is at the top */
    private static final TorrentSortingComparator NEWEST_FIRST = new TorrentSortingComparator(
            new TorrentSorting(TorrentSorting.SortingColumns.dateAdded, TorrentSorting.Direction.DESC));

    private MainActivity activity;
    private TorrentListAdapter adapter;
    private LinearLayoutManager layoutManager;
    /* Save state scrolling */
    private Parcelable torrentListState;
    private SettingsRepository pref;
    private FragmentHomeBinding binding;
    private View detailsPane;

    private HomeViewModel viewModel;
    private final CompositeDisposable disposables = new CompositeDisposable();

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);

        if (context instanceof MainActivity a) {
            activity = a;
        }
    }

    @NonNull
    @Override
    public View onCreateListPaneView(@NonNull LayoutInflater layoutInflater, @Nullable ViewGroup viewGroup, @Nullable Bundle bundle) {
        binding = FragmentHomeBinding.inflate(layoutInflater, viewGroup, false);

        Utils.applyWindowInsets(binding.torrentList, WindowInsetsSide.BOTTOM | WindowInsetsSide.LEFT | WindowInsetsSide.RIGHT);
        Utils.applyWindowInsets(binding.addTorrentFab, WindowInsetsSide.BOTTOM | WindowInsetsSide.RIGHT);

        var navBarFragment = activity.findNavBarFragment(this);
        if (navBarFragment != null) {
            setOpenTorrentFileDialogListener(navBarFragment);
        }
        setDeleteDialogListener();

        return binding.getRoot();
    }

    @NonNull
    @Override
    public NavHostFragment onCreateDetailPaneNavHostFragment() {
        return NavHostFragment.create(R.navigation.home_two_pane_graph);
    }

    private void setOpenTorrentFileDialogListener(@NonNull NavBarFragment navBarFragment) {
        navBarFragment.getParentFragmentManager().setFragmentResultListener(
                KEY_FILE_MANAGER_DIALOG_REQUEST,
                this,
                (requestKey, result) -> {
                    FileManagerFragment.Result resultValue = result.getParcelable(FileManagerFragment.KEY_RESULT);
                    if (resultValue == null || resultValue.config().showMode != FileManagerConfig.Mode.FILE_CHOOSER) {
                        return;
                    }
                    var uri = resultValue.uri();
                    if (uri == null) {
                        Snackbar.make(
                                activity,
                                binding.coordinatorLayout,
                                getString(R.string.error_open_torrent_file),
                                Utils.MESSAGE_TIME
                        ).show();
                    } else {
                        activity.addTorrentFile(uri);
                    }
                }
        );
    }

    private void setDeleteDialogListener() {
        getParentFragmentManager().setFragmentResultListener(
                KEY_DELETE_TORRENT_DIALOG_REQUEST,
                this,
                (requestKey, result) -> {
                    var ids = result.getStringArray(DeleteTorrentDialog.KEY_RESULT_IDS);
                    if (ids != null) {
                        viewModel.deleteTorrents(
                                List.of(ids),
                                result.getBoolean(DeleteTorrentDialog.KEY_RESULT_DELETE_DATA)
                        );
                    }
                }
        );
    }

    @Override
    public void onListPaneViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onListPaneViewCreated(view, savedInstanceState);

        pref = RepositoryHelper.getSettingsRepository(activity.getApplicationContext());
        viewModel = new ViewModelProvider(activity).get(HomeViewModel.class);

        adapter = new TorrentListAdapter(torrentClickListener);
        /* Numbers change all the time, so changed tiles are redrawn in place without fading */
        var animator = new DefaultItemAnimator();
        animator.setSupportsChangeAnimations(false);
        layoutManager = new LinearLayoutManager(activity);
        binding.torrentList.setLayoutManager(layoutManager);
        binding.torrentList.setItemAnimator(animator);
        binding.torrentList.setEmptyView(binding.emptyViewTorrentList);
        binding.torrentList.setLoadingView(binding.loadingViewTorrentList);
        binding.torrentList.addItemDecoration(Utils.buildListDivider(activity));
        binding.torrentList.setAdapter(adapter);
        adapter.setTileSize(pref.tileSize());

        binding.addTorrentFab.setOnClickListener(this::showFabMenu);

        initInfoPane();
        handleIntent();
    }

    private void handleIntent() {
        var i = activity.getIntent();
        if (i == null) {
            return;
        }
        if (MainActivity.ACTION_ADD_TORRENT_SHORTCUT.equals(i.getAction())) {
            // Prevents re-reading action after device configuration changes
            i.setAction(null);
            binding.addTorrentFab.post(() -> showFabMenu(binding.addTorrentFab));
        } else if (MainActivity.ACTION_OPEN_TORRENT_DETAILS.equals(i.getAction())) {
            // Prevents re-reading action after device configuration changes
            i.setAction(null);
            var torrentId = i.getStringExtra(MainActivity.KEY_TORRENT_ID);
            if (torrentId != null) {
                var lifecycle = getDetailPaneNavHostFragment().getLifecycle();
                lifecycle.addObserver(new DefaultLifecycleObserver() {
                    @Override
                    public void onStart(@NonNull LifecycleOwner owner) {
                        lifecycle.removeObserver(this);
                        openTorrentDetails(torrentId);
                    }
                });
            }
        }
    }

    /*
     * The panel with the details.
     *
     * On a wide screen it is beside the list. The list and the panel always share the width
     * of the screen exactly, so SlidingPaneLayout has nothing to slide itself (it crashes when
     * that changes in the middle of a slide). Closed means that the list has the whole width.
     * Only on a narrow screen the panel covers the list, and SlidingPaneLayout moves it.
     */

    private void initInfoPane() {
        var slidingPane = getSlidingPaneLayout();
        slidingPane.setLockMode(isWideScreen()
                ? SlidingPaneLayout.LOCK_MODE_LOCKED
                /* A swipe to the right closes the details, but no swipe opens them */
                : SlidingPaneLayout.LOCK_MODE_LOCKED_CLOSED);
        detailsPane = slidingPane.getChildAt(1);

        if (isWideScreen()) {
            var params = (SlidingPaneLayout.LayoutParams) detailsPane.getLayoutParams();
            params.width = 0;
            params.weight = 1;
            detailsPane.setLayoutParams(params);
            /* The view model remembers a panel that a tap on a torrent has opened, e.g. when the screen turns */
            showInfoPane(isInfoPaneShown() || PreferenceManager.getDefaultSharedPreferences(activity)
                    .getBoolean(getString(R.string.pref_key_info_pane), false), false);
        } else {
            /*
             * Closed at the start. Don't ask the layout: before it is on the screen it always says open.
             * What the view model remembers is applied in onViewStateRestored()
             */
            viewModel.setInfoPane(isInfoPaneShown());
            /*
             * With a background of its own the layout also takes the list away at the start, when
             * the details are open after the screen was turned
             */
            detailsPane.setBackgroundColor(MaterialColors.getColor(detailsPane, android.R.attr.colorBackground));
            slidingPane.addPanelSlideListener(new SlidingPaneLayout.SimplePanelSlideListener() {
                @Override
                public void onPanelOpened(@NonNull View panel) {
                    viewModel.setInfoPane(true);
                    /* Taps and screen readers can't reach the covered list. The layout shows it again itself */
                    slidingPane.getChildAt(0).setVisibility(View.INVISIBLE);
                }

                @Override
                public void onPanelClosed(@NonNull View panel) {
                    /* Also after a swipe */
                    slidingPane.getChildAt(0).setVisibility(View.VISIBLE);
                    viewModel.setInfoPane(false);
                    markOpenTorrent();
                }
            });
        }

        activity.getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(), new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (isInfoPaneShown()) {
                    setInfoPane(false);
                } else {
                    setEnabled(false);
                    activity.getOnBackPressedDispatcher().onBackPressed();
                    setEnabled(true);
                }
            }
        });
    }

    private boolean isWideScreen() {
        return !Utils.isNarrowWindow(activity);
    }

    private boolean isInfoPaneShown() {
        return Boolean.TRUE.equals(viewModel.getInfoPane().getValue());
    }

    /*
     * Opened or closed by hand: remembered for the next start
     */

    private void setInfoPane(boolean shown) {
        if (isWideScreen()) {
            PreferenceManager.getDefaultSharedPreferences(activity)
                    .edit()
                    .putBoolean(getString(R.string.pref_key_info_pane), shown)
                    .apply();
        }
        showInfoPane(shown, true);
        if (shown && getOpenTorrentId() == null && !adapter.getCurrentList().isEmpty()) {
            openTorrentDetails(adapter.getCurrentList().get(0).torrentId);
        }
        markOpenTorrent();
    }

    private void showInfoPane(boolean shown, boolean animate) {
        if (!isWideScreen()) {
            viewModel.setInfoPane(shown);
            if (shown) {
                getSlidingPaneLayout().open();
            } else {
                getSlidingPaneLayout().close();
            }
            return;
        }

        viewModel.setInfoPane(shown);
        detailsPane.animate().cancel();
        var metrics = getResources().getDisplayMetrics();
        int listWidth = (int) (Math.max(MIN_LIST_WIDTH, getResources().getConfiguration().screenWidthDp / 2)
                * metrics.density);
        int paneWidth = metrics.widthPixels - listWidth;

        if (shown) {
            boolean wasHidden = detailsPane.getVisibility() != View.VISIBLE;
            setListWidth(listWidth);
            detailsPane.setVisibility(View.VISIBLE);
            if (!animate) {
                detailsPane.setTranslationX(0);
                return;
            }
            if (wasHidden) {
                detailsPane.setTranslationX(paneWidth);
            }
            detailsPane.animate()
                    .translationX(0)
                    .setDuration(PANE_ANIMATION_TIME)
                    .setInterpolator(new FastOutSlowInInterpolator())
                    .setListener(null);
        } else if (animate) {
            detailsPane.animate()
                    .translationX(paneWidth)
                    .setDuration(PANE_ANIMATION_TIME)
                    .setInterpolator(new FastOutSlowInInterpolator())
                    .setListener(new AnimatorListenerAdapter() {
                        private boolean isCanceled;

                        @Override
                        public void onAnimationCancel(Animator animation) {
                            isCanceled = true;
                        }

                        @Override
                        public void onAnimationEnd(Animator animation) {
                            if (!isCanceled && binding != null) {
                                hideDetailsPane();
                            }
                        }
                    });
        } else {
            hideDetailsPane();
        }
    }

    private void hideDetailsPane() {
        detailsPane.setVisibility(View.GONE);
        detailsPane.setTranslationX(0);
        setListWidth(ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private void setListWidth(int width) {
        var params = binding.getRoot().getLayoutParams();
        if (params.width != width) {
            params.width = width;
            binding.getRoot().setLayoutParams(params);
        }
    }

    @Nullable
    private String getOpenTorrentId() {
        try {
            var args = getDetailPaneNavHostFragment().getNavController()
                    .getBackStackEntry(R.id.torrentDetailsFragment)
                    .getArguments();
            return args == null ? null : TorrentDetailsFragmentArgs.fromBundle(args).getTorrentId();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /*
     * Highlights the torrent whose details are shown beside the list. This has nothing to do
     * with the checkboxes.
     */

    private void markOpenTorrent() {
        /*
         * Only beside the list. On a narrow screen the details slide over the highlighted tile,
         * and it would flash in pieces
         */
        adapter.markAsOpen(isWideScreen() && isInfoPaneShown() ? getOpenTorrentId() : null);
    }

    private void openTorrentDetails(@NonNull String torrentId) {
        if (!torrentId.equals(getOpenTorrentId())) {
            showDetailsOf(torrentId);
        }
        if (!isInfoPaneShown()) {
            showInfoPane(true, true);
        }
        markOpenTorrent();
    }

    /*
     * Without a torrent only the tab About has something to show
     */

    private void showDetailsOf(@Nullable String torrentId) {
        getDetailPaneNavHostFragment().getNavController().navigate(
                TorrentDetailsFragmentDirections.actionTorrentDetails().setTorrentId(torrentId),
                new NavOptions.Builder()
                        .setPopUpTo(R.id.torrentDetailsFragment, true)
                        .build()
        );
    }

    /*
     * The checked torrents
     */

    private void onSelectionUpdated() {
        adapter.onSelectionChanged();
        viewModel.updateSelection(adapter.getItemCount());
    }

    /*
     * Everything checked: uncheck. Nothing or only some checked: check all
     */

    private void onSelectAllClicked() {
        var ids = adapter.getCurrentList().stream().map((item) -> item.torrentId).collect(Collectors.toList());
        if (viewModel.selectedIds.containsAll(ids)) {
            viewModel.selectedIds.clear();
        } else {
            viewModel.selectedIds.addAll(ids);
        }
        onSelectionUpdated();
    }

    /*
     * Shows a new list and forgets removed torrents
     */

    private void submitList(@NonNull List<TorrentListItem> list) {
        adapter.submitList(list, () -> {
            if (binding == null) {
                return;
            }
            var ids = list.stream().map((item) -> item.torrentId).collect(Collectors.toSet());
            viewModel.selectedIds.retainAll(ids);
            viewModel.updateSelection(list.size());
        });
    }

    @Override
    public void onStart() {
        super.onStart();

        disposables.add(viewModel.observeActions().subscribe((action) -> {
            switch (action) {
                case SELECT_ALL -> onSelectAllClicked();
                case DELETE -> removeSelectedTorrents();
                case TOGGLE_PANE -> setInfoPane(!isInfoPaneShown());
            }
        }));
        subscribeTorrents();
        subscribeTorrentsDeleted();
        disposables.add(viewModel.observeNeedStartEngine()
                .subscribeOn(Schedulers.io())
                .filter((needStart) -> needStart)
                .subscribe((needStart) -> viewModel.startEngine()));
        markOpenTorrent();
    }

    @Override
    public void onStop() {
        super.onStop();

        disposables.clear();
    }

    @Override
    public void onDestroyView() {
        detailsPane.animate().cancel();
        super.onDestroyView();
        binding = null;
    }

    @Override
    public void onResume() {
        super.onResume();

        if (torrentListState != null && layoutManager != null) {
            layoutManager.onRestoreInstanceState(torrentListState);
            torrentListState = null;
        }
    }

    @Override
    public void onViewStateRestored(@Nullable Bundle savedInstanceState) {
        super.onViewStateRestored(savedInstanceState);

        if (savedInstanceState != null) {
            torrentListState = savedInstanceState.getParcelable(TAG_TORRENT_LIST_STATE);
        }
        if (!isWideScreen()) {
            /* The layout has restored its own idea of it, which is wrong after the screen was turned */
            showInfoPane(isInfoPaneShown(), false);
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        if (binding != null && layoutManager != null) {
            outState.putParcelable(TAG_TORRENT_LIST_STATE, layoutManager.onSaveInstanceState());
        }

        super.onSaveInstanceState(outState);
    }

    private void subscribeTorrents() {
        disposables.add(viewModel.observeAllTorrentsInfo()
                .subscribeOn(Schedulers.io())
                .flatMapSingle((state) -> {
                    if (state instanceof TorrentListState.Loaded loaded) {
                        return Flowable.fromIterable(loaded.list())
                                .map(TorrentListItem::new)
                                .sorted(NEWEST_FIRST)
                                .toList()
                                .map(TorrentListItemState.Loaded::new);
                    }
                    return Single.just((TorrentListItemState) new TorrentListItemState.Initial());
                })
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((state) -> {
                            if (state instanceof TorrentListItemState.Initial) {
                                binding.torrentList.setLoading(true);
                            } else if (state instanceof TorrentListItemState.Loaded loaded) {
                                binding.torrentList.setLoading(false);
                                Perf.onScreenUpdate();
                                submitList(loaded.list());
                            }
                        },
                        (Throwable t) -> Log.e(TAG, "Unable to get the torrents", t)));
    }

    private void subscribeTorrentsDeleted() {
        disposables.add(viewModel.observeTorrentsDeleted()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .filter((id) -> isAdded() && id.equals(getOpenTorrentId()))
                .subscribe((id) -> {
                    showDetailsOf(null);
                    if (!isWideScreen()) {
                        getSlidingPaneLayout().close();
                    }
                    markOpenTorrent();
                }));
    }

    private final TorrentListAdapter.ClickListener torrentClickListener = new TorrentListAdapter.ClickListener() {
        @Override
        public void onItemClicked(@NonNull TorrentListItem item) {
            if (isInfoPaneShown() && item.torrentId.equals(getOpenTorrentId())) {
                /* The second tap closes it, like the button in the bar */
                setInfoPane(false);
            } else {
                openTorrentDetails(item.torrentId);
            }
        }

        @Override
        public void onItemPauseClicked(@NonNull TorrentListItem item) {
            viewModel.setPaused(List.of(item.torrentId), !item.isPaused());
        }

        @Override
        public boolean isItemSelected(@NonNull TorrentListItem item) {
            return viewModel.selectedIds.contains(item.torrentId);
        }

        @Override
        public void onItemSelected(@NonNull TorrentListItem item, boolean selected) {
            boolean changed = selected
                    ? viewModel.selectedIds.add(item.torrentId)
                    : viewModel.selectedIds.remove(item.torrentId);
            if (changed) {
                viewModel.updateSelection(adapter.getItemCount());
            }
        }
    };

    @SuppressLint("RestrictedApi")
    private void showFabMenu(View v) {
        binding.addTorrentFab.setImageResource(R.drawable.add_to_close_anim);
        startFabIconAnim();

        var popupWrapper = new ContextThemeWrapper(activity, R.style.App_Components_FloatingActionButton_Menu);
        var popup = new PopupMenu(popupWrapper, v, Gravity.TOP);
        popup.getMenuInflater().inflate(R.menu.home_fab, popup.getMenu());

        if (popup.getMenu() instanceof MenuBuilder menuBuilder) {
            menuBuilder.setOptionalIconsVisible(true);
            var items = menuBuilder.getVisibleItems();
            for (int i = 0; i < items.size(); i++) {
                int iconMarginPx = (int) TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_DIP,
                        12.0f,
                        getResources().getDisplayMetrics()
                );
                var item = items.get(i);
                if (item.getIcon() != null) {
                    item.setIcon(new InsetDrawable(item.getIcon(), iconMarginPx, 0, iconMarginPx, 0) {
                        @Override
                        public int getIntrinsicWidth() {
                            return getIntrinsicHeight() + iconMarginPx + iconMarginPx;
                        }
                    });
                }
            }
        }

        popup.setOnDismissListener((menu) -> {
            binding.addTorrentFab.setImageResource(R.drawable.close_to_add_anim);
            startFabIconAnim();
        });

        popup.setOnMenuItemClickListener((item) -> {
            int itemId = item.getItemId();
            if (itemId == R.id.create_torrent) {
                createTorrentDialog();
            } else if (itemId == R.id.add_link) {
                addLinkDialog();
            } else if (itemId == R.id.open_file) {
                openTorrentFileDialog();
            }

            return true;
        });

        popup.show();
    }

    private void startFabIconAnim() {
        ((AnimatedVectorDrawable) binding.addTorrentFab.getDrawable()).start();
    }

    /*
     * Completed torrents leave the list at once and keep their files.
     * Unfinished torrents are removed only after a confirmation.
     */

    private void removeSelectedTorrents() {
        if (!isAdded()) {
            return;
        }

        var completed = new ArrayList<String>();
        var unfinished = new ArrayList<TorrentListItem>();
        for (var item : adapter.getCurrentList()) {
            if (viewModel.selectedIds.contains(item.torrentId)) {
                if (item.isCompleted()) {
                    completed.add(item.torrentId);
                } else {
                    unfinished.add(item);
                }
            }
        }
        if (!completed.isEmpty()) {
            viewModel.deleteTorrents(completed, false);
            completed.forEach(viewModel.selectedIds::remove);
            onSelectionUpdated();
        }
        var navController = NavHostFragment.findNavController(this);
        var dest = navController.getCurrentDestination();
        /* A second tap while the question is already on its way */
        if (!unfinished.isEmpty() && dest != null && dest.getId() == R.id.homeFragment) {
            var ids = unfinished.stream().map((item) -> item.torrentId).toArray(String[]::new);
            navController.navigate(HomeFragmentDirections.actionDeleteTorrentDialog(
                    ids,
                    unfinished.get(0).name,
                    completed.size(),
                    KEY_DELETE_TORRENT_DIALOG_REQUEST
            ));
        }
    }

    private void addLinkDialog() {
        NavHostFragment.findNavController(this)
                .navigate(HomeFragmentDirections.actionAddLinkDialog());
    }

    private void openTorrentFileDialog() {
        var config = new FileManagerConfig(null,
                getString(R.string.torrent_file_chooser_title),
                FileManagerConfig.Mode.FILE_CHOOSER);
        config.highlightFileTypes = Collections.singletonList("torrent");

        var action = NavBarFragmentDirections
                .actionOpenFileDialog(config, KEY_FILE_MANAGER_DIALOG_REQUEST);
        activity.getRootNavController().navigate(action);
    }

    private void createTorrentDialog() {
        var action = NavBarFragmentDirections.actionCreateTorrent();
        activity.getRootNavController().navigate(action);
    }
}
