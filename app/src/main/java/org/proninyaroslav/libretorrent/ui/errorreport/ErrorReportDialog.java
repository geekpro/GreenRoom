/*
 * Copyright (C) 2016-2025 Yaroslav Pronin <proninyaroslav@mail.ru>
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.proninyaroslav.libretorrent.ui.errorreport;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Bundle;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.databinding.DataBindingUtil;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.utils.CrashLog;
import org.proninyaroslav.libretorrent.databinding.DialogErrorBinding;

import java.io.IOException;

public class ErrorReportDialog extends DialogFragment {
    public static ErrorReportDialog newInstance(
            @NonNull String message,
            @Nullable Throwable exception
    ) {
        var dialog = new ErrorReportDialog();
        dialog.setArguments(
                new ErrorReportDialogArgs.Builder(message)
                        .setException(exception)
                        .build()
                        .toBundle()
        );

        return dialog;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        super.onCreateDialog(savedInstanceState);

        var args = ErrorReportDialogArgs.fromBundle(getArguments());
        var exception = args.getException();

        var inflater = getLayoutInflater();
        DialogErrorBinding binding = DataBindingUtil.inflate(inflater, R.layout.dialog_error, null, false);
        binding.setStackTrace(Log.getStackTraceString(exception));

        initLayoutView(binding);

        return new MaterialAlertDialogBuilder(requireActivity())
                .setIcon(R.drawable.ic_error_24px)
                .setTitle(R.string.error)
                .setMessage(args.getMessage())
                .setView(binding.getRoot())
                .setPositiveButton(R.string.save_error_report, (dialog, which) -> {
                    var e = binding.comment.getText();
                    var context = requireContext().getApplicationContext();
                    var file = CrashLog.save(context, e == null ? null : e.toString(), exception);
                    Toast.makeText(context, file == null
                                            ? context.getString(R.string.error_report_not_saved)
                                            : context.getString(R.string.error_report_saved, file.getPath()),
                                    Toast.LENGTH_LONG)
                            .show();
                })
                .setNegativeButton(R.string.cancel, (dialog, which) -> dismiss())
                .create();
    }

    private void initLayoutView(DialogErrorBinding binding) {
        binding.expansionHeader.setOnClickListener((v) -> {
            binding.expandableLayout.toggle();
            binding.expansionHeader.toggleExpand();
        });
    }
}
