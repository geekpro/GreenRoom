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


package org.proninyaroslav.libretorrent.ui.customviews;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Build;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.color.MaterialColors;

import org.proninyaroslav.libretorrent.R;

/*
 * The classic spinner: twelve petals that light up one after another.
 * Drawn ten times per second, and only while it is on the screen.
 */

public class DaisyWheelView extends View {
    private static final int PETALS = 12;
    private static final int FRAME = 100; /* ms */

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable tick = this::invalidate;

    public DaisyWheelView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);

        paint.setColor(MaterialColors.getColor(this, R.attr.colorPrimary));
        paint.setStrokeCap(Paint.Cap.ROUND);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        float radius = Math.min(getWidth(), getHeight()) / 2f;
        float x = getWidth() / 2f;
        float y = getHeight() / 2f;
        paint.setStrokeWidth(radius * 0.17f);
        int head = (int) (SystemClock.uptimeMillis() / FRAME % PETALS);
        for (int i = 0; i < PETALS; i++) {
            int age = (head - i + PETALS) % PETALS;
            paint.setAlpha(Math.max(40, 255 - age * 24));
            canvas.save();
            canvas.rotate(i * 360f / PETALS, x, y);
            canvas.drawLine(x, y - radius * 0.5f, x, y - radius * 0.9f, paint);
            canvas.restore();
        }
        removeCallbacks(tick);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled()) {
            postDelayed(tick, FRAME);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(tick);
    }
}
