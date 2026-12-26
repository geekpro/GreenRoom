/*
 * Copyright (C) 2019-2025 Yaroslav Pronin <proninyaroslav@mail.ru>
 * Copyright (C) 2026 GreenRoom contributors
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

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import org.proninyaroslav.libretorrent.core.model.filetree.FilePriority;
import org.proninyaroslav.libretorrent.core.model.TorrentEngine;
import org.proninyaroslav.libretorrent.core.model.TorrentInfoProvider;
import org.proninyaroslav.libretorrent.core.model.data.TorrentListState;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.subjects.PublishSubject;

/*
 * What the bar at the top and the list share. It belongs to the activity and survives a screen rotation.
 */

public class HomeViewModel extends AndroidViewModel {
    /* Buttons of the bar that the list has to handle */
    public enum Action {
        SELECT_ALL,
        DELETE,
        TOGGLE_PANE
    }

    public record Selection(int total, int checked) {
    }

    /* The highlighted files in the details, for the menu of the bar */
    public interface FileSelection {
        boolean isEmpty();

        @NonNull
        FilePriority.Type getPriority();

        void setPriority(@NonNull FilePriority.Type priority);
    }

    /* Ids of the checked torrents, used only in the UI thread */
    final Set<String> selectedIds = new LinkedHashSet<>();
    private final MutableLiveData<Selection> selection = new MutableLiveData<>(new Selection(0, 0));
    /* True while the details are on the screen */
    private final MutableLiveData<Boolean> infoPane = new MutableLiveData<>(false);
    /* The tab of the details that was open last */
    private int detailsPage = 0;
    /* Only while the list of files is on the screen */
    @Nullable
    private FileSelection fileSelection;
    private final PublishSubject<Action> actions = PublishSubject.create();

    private final TorrentInfoProvider stateProvider;
    private final TorrentEngine engine;

    public HomeViewModel(@NonNull Application application) {
        super(application);

        stateProvider = TorrentInfoProvider.getInstance(application);
        engine = TorrentEngine.getInstance(application);
    }

    public Flowable<TorrentListState> observeAllTorrentsInfo() {
        return stateProvider.observeInfoList();
    }

    public Flowable<String> observeTorrentsDeleted() {
        return stateProvider.observeTorrentsDeleted();
    }

    @NonNull
    public LiveData<Selection> getSelection() {
        return selection;
    }

    void updateSelection(int total) {
        var value = new Selection(total, selectedIds.size());
        if (!value.equals(selection.getValue())) {
            selection.setValue(value);
        }
    }

    @NonNull
    public List<String> getCheckedIds() {
        return List.copyOf(selectedIds);
    }

    public void request(@NonNull Action action) {
        actions.onNext(action);
    }

    Observable<Action> observeActions() {
        return actions;
    }

    @NonNull
    public LiveData<Boolean> getInfoPane() {
        return infoPane;
    }

    void setInfoPane(boolean shown) {
        infoPane.setValue(shown);
    }

    public int getDetailsPage() {
        return detailsPage;
    }

    public void setDetailsPage(int page) {
        detailsPage = page;
    }

    @Nullable
    public FileSelection getFileSelection() {
        return fileSelection;
    }

    public void setFileSelection(@NonNull FileSelection selection) {
        fileSelection = selection;
    }

    /* The list of another torrent may already be there */
    public void removeFileSelection(@NonNull FileSelection selection) {
        if (fileSelection == selection) {
            fileSelection = null;
        }
    }

    public void setPaused(@NonNull List<String> ids, boolean paused) {
        engine.setPaused(ids, paused);
    }

    public void setPriority(@NonNull List<String> ids, int priority) {
        engine.setPriority(ids, priority);
    }

    public void deleteTorrents(@NonNull List<String> ids, boolean withFiles) {
        engine.deleteTorrents(ids, withFiles);
    }

    public void forceRecheckTorrents(@NonNull List<String> ids) {
        engine.forceRecheckTorrents(ids);
    }

    public void forceAnnounceTorrents(@NonNull List<String> ids) {
        engine.forceAnnounceTorrents(ids);
    }

    public Flowable<Boolean> observeNeedStartEngine() {
        return engine.observeNeedStartEngine();
    }

    public void startEngine() {
        engine.start();
    }

    public void restartForegroundNotification() {
        engine.restartForegroundNotification();
    }

    public void requestStopEngine() {
        engine.requestStop();
    }

    public void stopEngine() {
        engine.forceStop();
    }
}
