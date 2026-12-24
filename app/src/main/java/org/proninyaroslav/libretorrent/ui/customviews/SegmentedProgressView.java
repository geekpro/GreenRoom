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
 * Progress as a row of dark green segments. While data arrives, four neon segments run along
 * them to the leading end and start again, and the one segment at the leading end flashes.
 * Without any progress nothing moves.
 *
 * The lit part is the real percentage. The flashing segment is the one that is being filled, and
 * the last one lights up only when the download is complete.
 *
 * It is drawn only a few times per second, only while something flashes and only while
 * it is on the screen, so that many tiles can't slow down the interface.
 */

public class SegmentedProgressView extends View {
    public enum Mode {
        /* Paused, queued or stalled: darker, and nothing moves */
        IDLE,
        /* On, but nothing arrives at the moment: nothing moves */
        WAITING,
        /* Data arrives */
        ACTIVE,
        /* Working, but it isn't known how far */
        SEARCHING,
        COMPLETE
    }

    private static final int FRAME = 125; /* ms */
    private static final int PULSE = 4;

    private final Paint paint = new Paint();
    private final float pitch;
    private final float gap;
    private final int colorLit;
    private final int colorIdle;
    private final int colorOff;
    private final int colorNeon;
    private Mode mode = Mode.IDLE;
    private double progress;
    private boolean ticking;
    private final Runnable tick = () -> {
        ticking = false;
        invalidate();
    };

    public SegmentedProgressView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);

        float dp = getResources().getDisplayMetrics().density;
        pitch = Math.round(10 * dp);
        gap = Math.round(2.5f * dp);
        colorLit = context.getColor(R.color.segment_lit);
        colorNeon = MaterialColors.getColor(this, R.attr.colorPrimary);
        colorIdle = context.getColor(R.color.segment_idle);
        colorOff = MaterialColors.getColor(this, R.attr.colorSurfaceContainerHighest);
    }

    /*
     * progress is from 0 to 1
     */

    public void setProgress(@NonNull Mode mode, double progress) {
        double value = Math.max(0, Math.min(1, progress));
        if (this.mode == mode && this.progress == value) {
            return;
        }
        this.mode = mode;
        this.progress = value;
        invalidate();
    }

    static int litSegments(int count, double progress, boolean complete) {
        if (complete) {
            return count;
        }
        return Math.max(0, Math.min(count - 1, (int) (progress * count)));
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        int count = Math.max(2, (int) ((getWidth() + gap) / pitch));
        /* Spread the rest of the width, so that the bar always ends at the edge */
        float step = (getWidth() + gap) / count;
        int height = getHeight();
        int lit = litSegments(count, progress, mode == Mode.COMPLETE);

        boolean animate = (mode == Mode.ACTIVE || mode == Mode.SEARCHING) && isAnimationAllowed();
        long frame = SystemClock.uptimeMillis() / FRAME;
        /* Same rhythm in all tiles */
        int range = mode == Mode.SEARCHING ? count : lit;
        int pulseHead = (int) (frame % (range + PULSE * 3));
        boolean isFlash = frame % 4 < 2;

        for (int i = 0; i < count; i++) {
            boolean isPulse = animate && i <= pulseHead && i > pulseHead - PULSE;
            int color;
            if (mode == Mode.SEARCHING) {
                color = isPulse ? colorNeon : colorOff;
            } else if (i > lit || i == lit && !(mode == Mode.ACTIVE && animate && isFlash)) {
                color = colorOff;
            } else if (i == lit) {
                /* The leading end */
                color = colorNeon;
            } else if (mode == Mode.IDLE) {
                color = colorIdle;
            } else {
                color = isPulse ? colorNeon : colorLit;
            }
            paint.setColor(color);
            canvas.drawRect(Math.round(i * step), 0, Math.round((i + 1) * step - gap), height, paint);
        }

        if (animate && !ticking) {
            ticking = true;
            /* Not drawn again while hidden or scrolled away: then onDraw() isn't called */
            postDelayed(tick, FRAME);
        }
    }

    private static boolean isAnimationAllowed() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(tick);
        ticking = false;
    }
}
