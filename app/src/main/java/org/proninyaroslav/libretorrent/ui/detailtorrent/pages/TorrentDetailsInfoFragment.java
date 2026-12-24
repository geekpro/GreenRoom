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

package org.proninyaroslav.libretorrent.ui.detailtorrent.pages;

import android.content.Context;
import android.os.Bundle;
import android.text.format.Formatter;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.databinding.DataBindingUtil;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;

import com.google.android.material.snackbar.Snackbar;

import org.proninyaroslav.libretorrent.core.RepositoryHelper;
import org.proninyaroslav.libretorrent.MainActivity;
import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.model.TorrentInfoProvider;
import org.proninyaroslav.libretorrent.core.model.data.SessionStats;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.core.utils.WindowInsetsSide;
import org.proninyaroslav.libretorrent.databinding.FragmentTorrentDetailsInfoBinding;
import org.proninyaroslav.libretorrent.ui.NavBarFragment;
import org.proninyaroslav.libretorrent.ui.NavBarFragmentDirections;
import org.proninyaroslav.libretorrent.ui.detailtorrent.EditTorrentNameDialog;
import org.proninyaroslav.libretorrent.ui.detailtorrent.TorrentDetailsFragmentDirections;
import org.proninyaroslav.libretorrent.ui.detailtorrent.TorrentDetailsViewModel;
import org.proninyaroslav.libretorrent.ui.filemanager.FileManagerConfig;
import org.proninyaroslav.libretorrent.ui.filemanager.FileManagerFragment;


import java.util.concurrent.TimeUnit;

import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

/*
 * The fragment for displaying torrent metainformation,
 * taken from bencode. Part of TorrentDetailsInfo.
 */

public class TorrentDetailsInfoFragment extends Fragment {
    public static final String TAG = TorrentDetailsInfoFragment.class.getSimpleName();
    private static final String KEY_FILE_MANAGER_DIALOG_REQUEST = TAG + "_file_manager_dialog";
    private static final String KEY_EDIT_TORRENT_NAME_DIALOG_REQUEST = TAG + "_edit_torrent_name_dialog";

    private MainActivity activity;
    private TorrentDetailsViewModel viewModel;
    private FragmentTorrentDetailsInfoBinding binding;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private Disposable sessionStats;

    public static TorrentDetailsInfoFragment newInstance() {
        var fragment = new TorrentDetailsInfoFragment();
        fragment.setArguments(new Bundle());

        return fragment;
    }

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);

        if (context instanceof MainActivity a) {
            activity = a;
        }
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        var navBarFragment = activity.findNavBarFragment(this);

        setEditTorrentNameDialogListener();
        if (navBarFragment != null) {
            setFileManagerDialogListener(navBarFragment);
        }
    }

    private void setEditTorrentNameDialogListener() {
        requireParentFragment().getParentFragmentManager().setFragmentResultListener(
                KEY_EDIT_TORRENT_NAME_DIALOG_REQUEST,
                this,
                (requestKey, result) -> {
                    var name = result.getString(EditTorrentNameDialog.KEY_RESULT_NAME);
                    if (name == null) {
                        return;
                    }
                    viewModel.mutableParams.setName(name);
                }
        );
    }

    private void setFileManagerDialogListener(@NonNull NavBarFragment navBarFragment) {
        navBarFragment.getParentFragmentManager().setFragmentResultListener(
                KEY_FILE_MANAGER_DIALOG_REQUEST,
                this,
                (requestKey, result) -> {
                    FileManagerFragment.Result resultValue = result.getParcelable(FileManagerFragment.KEY_RESULT);
                    if (resultValue == null || resultValue.config().showMode != FileManagerConfig.Mode.DIR_CHOOSER) {
                        return;
                    }
                    var uri = resultValue.uri();
                    if (uri == null) {
                        Snackbar.make(
                                activity,
                                binding.coordinatorLayout,
                                getString(R.string.unable_to_open_folder),
                                Utils.MESSAGE_TIME
                        ).show();
                    } else {
                        viewModel.mutableParams.setDirPath(uri);
                    }
                }
        );
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        binding = DataBindingUtil.inflate(inflater, R.layout.fragment_torrent_details_info, container, false);

        var provider = new ViewModelProvider(requireParentFragment());
        viewModel = provider.get(TorrentDetailsViewModel.class);
        binding.setViewModel(viewModel);

        Utils.applyWindowInsets(binding.nestedScrollView,
                WindowInsetsSide.BOTTOM | WindowInsetsSide.LEFT | WindowInsetsSide.RIGHT);

        binding.folderChooserButton.setOnClickListener((v) -> showChooseDirDialog());
        binding.editNameButton.setOnClickListener((v) -> showEditNameDialog());

        return binding.getRoot();
    }

    private void showChooseDirDialog() {
        var config = new FileManagerConfig(
                null,
                getString(R.string.select_folder_to_save),
                FileManagerConfig.Mode.DIR_CHOOSER
        );
        var action = NavBarFragmentDirections
                .actionOpenDirectoryDialog(config, KEY_FILE_MANAGER_DIALOG_REQUEST);
        activity.getRootNavController().navigate(action);
    }

    @Override
    public void onStart() {
        super.onStart();

    }

    /*
     * The totals of all torrents change every second. Only while this tab is open
     */

    @Override
    public void onResume() {
        super.onResume();

        var context = activity.getApplicationContext();
        int interval = RepositoryHelper.getSettingsRepository(context).uiRefreshInterval();
        sessionStats = TorrentInfoProvider.getInstance(context)
                .observeSessionStats()
                .throttleLatest(interval, TimeUnit.MILLISECONDS)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::showSessionStats,
                        (e) -> Log.e(TAG, "Unable to get the session stats", e));
    }

    @Override
    public void onPause() {
        super.onPause();

        sessionStats.dispose();
    }

    private void showSessionStats(@NonNull SessionStats stats) {
        binding.sessionDownload.setText(getString(R.string.info_session_download,
                Formatter.formatFileSize(activity, stats.totalDownload)));
        binding.sessionUpload.setText(getString(R.string.info_session_upload,
                Formatter.formatFileSize(activity, stats.totalUpload)));
        binding.sessionDht.setText(getString(R.string.info_session_dht, stats.dhtNodes));
        binding.sessionPort.setText(getString(R.string.info_session_port, stats.listenPort <= 0
                ? getString(R.string.not_available)
                : Integer.toString(stats.listenPort)));
    }

    @Override
    public void onStop() {
        super.onStop();

        disposables.clear();
    }

    private void showEditNameDialog() {
        if (!isAdded()) {
            return;
        }

        var action = TorrentDetailsFragmentDirections.actionOpenEditTorrentNameDialog(
                viewModel.mutableParams.getName(),
                KEY_EDIT_TORRENT_NAME_DIALOG_REQUEST
        );
        NavHostFragment.findNavController(this).navigate(action);
    }
}