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

package org.proninyaroslav.libretorrent.ui.settings;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceGroupAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.color.MaterialColors;

/*
 * A line between all settings, but not between a heading and its first setting.
 */

@SuppressLint("RestrictedApi")
class SettingsDivider extends RecyclerView.ItemDecoration {
    private final Paint paint = new Paint();
    private final float margin;

    SettingsDivider(@NonNull Context context) {
        float density = context.getResources().getDisplayMetrics().density;
        margin = 16 * density;
        paint.setStrokeWidth(Math.max(1, density));
        paint.setColor(MaterialColors.getColor(
                context, com.google.android.material.R.attr.colorOutlineVariant, 0));
    }

    @Override
    public void onDrawOver(@NonNull Canvas c, @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
        if (!(parent.getAdapter() instanceof PreferenceGroupAdapter adapter)) {
            return;
        }
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            int position = parent.getChildAdapterPosition(child);
            if (position <= 0 || adapter.getItem(position - 1) instanceof PreferenceCategory) {
                continue;
            }
            float y = child.getTop() + child.getTranslationY();
            c.drawLine(margin, y, parent.getWidth() - margin, y, paint);
        }
    }
}
