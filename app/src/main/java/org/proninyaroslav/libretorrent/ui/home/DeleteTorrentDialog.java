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

import android.app.Dialog;
import android.content.DialogInterface;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.databinding.DialogDeleteTorrentBinding;

/*
 * Asks what to do with torrents that are not completely downloaded yet.
 * Completed torrents are removed without this dialog and always keep their files.
 */

public class DeleteTorrentDialog extends DialogFragment {
    /* Not set if the dialog was cancelled */
    public static final String KEY_RESULT_IDS = "ids";
    public static final String KEY_RESULT_DELETE_DATA = "delete_data";

    private DialogDeleteTorrentBinding binding;
    private DeleteTorrentDialogArgs args;

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        args = DeleteTorrentDialogArgs.fromBundle(getArguments());
        /* The option is always off at first and is never remembered */
        binding = DialogDeleteTorrentBinding.inflate(getLayoutInflater(), null, false);

        int count = args.getIds().length;
        int completedCount = args.getCompletedCount();
        String message = count == 1 && args.getName() != null
                ? getString(R.string.remove_unfinished_one, args.getName())
                : getResources().getQuantityString(R.plurals.remove_unfinished_many, count, count);
        if (completedCount > 0) {
            message += "\n\n" + getResources().getQuantityString(
                    R.plurals.remove_mixed_note, completedCount, completedCount);
        }

        return new MaterialAlertDialogBuilder(requireActivity())
                .setIcon(R.drawable.ic_delete_24px)
                .setTitle(R.string.remove_unfinished_title)
                .setMessage(message)
                .setView(binding.getRoot())
                .setPositiveButton(R.string.remove, this::onRemove)
                .setNegativeButton(R.string.cancel, null)
                .create();
    }

    private void onRemove(DialogInterface dialog, int which) {
        var bundle = new Bundle();
        bundle.putStringArray(KEY_RESULT_IDS, args.getIds());
        bundle.putBoolean(KEY_RESULT_DELETE_DATA, binding.deleteDownloadedData.isChecked());
        getParentFragmentManager().setFragmentResult(args.getFragmentRequestKey(), bundle);
    }
}
