/*
 * Copyright (C) 2026 GreenRoom contributors
 * Based on LibreTorrent, Copyright (C) 2016-2026 Yaroslav Pronin <proninyaroslav@mail.ru>
 *
 * This file is part of GreenRoom, a modified version of LibreTorrent.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package org.proninyaroslav.libretorrent.ui.detailtorrent.pages;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.Html;
import android.text.method.LinkMovementMethod;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.fragment.app.Fragment;

import com.google.android.material.snackbar.Snackbar;

import org.proninyaroslav.libretorrent.BuildConfig;
import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.core.utils.WindowInsetsSide;
import org.proninyaroslav.libretorrent.databinding.FragmentAboutBinding;

/*
 * About the app.
 */

public class AboutFragment extends Fragment {
    public AboutFragment() {
        super(R.layout.fragment_about);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        var binding = FragmentAboutBinding.bind(view);
        Utils.applyWindowInsets(binding.getRoot(),
                WindowInsetsSide.BOTTOM | WindowInsetsSide.LEFT | WindowInsetsSide.RIGHT);
        setLinks(binding.aboutApp, getString(R.string.about_app, BuildConfig.VERSION_NAME));
        setLinks(binding.aboutLicense, getString(R.string.about_license));
        binding.donatePaypal.setOnClickListener((v) -> {
            var clipboard = (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
            clipboard.setPrimaryClip(ClipData.newPlainText("PayPal", getString(R.string.about_paypal_address)));
            Snackbar.make(view, R.string.about_paypal_copied, Utils.MESSAGE_TIME).show();
        });
        binding.donateCashApp.setOnClickListener((v) -> openLink(view, R.string.about_cash_app_link));
        binding.aboutSource.setOnClickListener((v) -> openLink(view, R.string.about_source_link));
    }

    private void openLink(View view, @StringRes int link) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(getString(link))));
        } catch (ActivityNotFoundException e) {
            Snackbar.make(view, R.string.no_app_for_link, Utils.MESSAGE_TIME).show();
        }
    }

    private static void setLinks(TextView view, String html) {
        view.setText(Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY));
        view.setMovementMethod(LinkMovementMethod.getInstance());
    }
}
