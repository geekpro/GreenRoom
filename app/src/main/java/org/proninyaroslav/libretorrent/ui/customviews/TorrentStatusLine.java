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

import android.content.Context;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.utils.Utils;

import java.util.List;
import java.util.Locale;

/*
 * The text under the progress bar of a torrent: the state in words, the numbers, and the speeds
 * at the end.
 *
 * With enough space all of it is one line. Otherwise the numbers move to a line of their own.
 * That depends only on the width and not on the current numbers, so a tile never changes its
 * height while they count.
 */

public class TorrentStatusLine extends ViewGroup {
    /* About the longest texts there are */
    private static final String SAMPLE_STATUS = "Downloading, 88%, 888.88 GB of 888.88 GB, 8h 88m 88s left, 88 peers";
    private static final String SAMPLE_STATE = "Downloading, 88%";
    private static final float MIN_SCALE = 0.8f;
    private static final String SAMPLE_SPEEDS = "↓ 88.8 MB/s   ↑ 888 kB/s";

    /* In one line */
    private final TextView status;
    /* In two lines */
    private final TextView state;
    private final TextView numbers;
    private final TextView speeds;
    private final int gap;
    private boolean isOneLine;
    /* Smaller text on a narrow screen, so that nothing is cut off */
    private final boolean canShrink;
    private final float textSize;
    private final float speedSize;
    private float scale = 1;

    public TorrentStatusLine(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);

        int textStyle;
        int speedStyle;
        try (var a = context.obtainStyledAttributes(attrs, R.styleable.TorrentStatusLine)) {
            textStyle = a.getResourceId(R.styleable.TorrentStatusLine_statusTextStyle,
                    R.style.App_Components_ListItem_SupportingText);
            speedStyle = a.getResourceId(R.styleable.TorrentStatusLine_speedTextStyle,
                    R.style.App_Components_ListItem_Speed);
        }
        status = makeText(textStyle, R.id.status, 1);
        state = makeText(textStyle, R.id.status_state, 1);
        numbers = makeText(textStyle, R.id.status_numbers, 2);
        speeds = makeText(speedStyle, R.id.speeds, 1);
        speeds.setGravity(Gravity.END);
        gap = Math.round(8 * getResources().getDisplayMetrics().density);
        canShrink = Utils.isNarrowWindow(context);
        textSize = status.getTextSize();
        speedSize = speeds.getTextSize();
    }

    private TextView makeText(int style, int id, int maxLines) {
        var view = new TextView(getContext(), null, 0, style);
        view.setId(id);
        view.setMaxLines(maxLines);
        view.setEllipsize(TextUtils.TruncateAt.END);
        /* Digits of the same width: numbers do not jump around on each update */
        view.setFontFeatureSettings("tnum");
        addView(view, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        return view;
    }

    /*
     * note is about the state, like "looking for peers". It can be empty, like the numbers
     */

    public void setTexts(
            @NonNull String state,
            @NonNull String note,
            @NonNull String numbers,
            @NonNull String speeds
    ) {
        setText(status, join(join(state, note), numbers));
        setText(this.state, state);
        String second = join(note, numbers);
        setText(this.numbers, second.isEmpty()
                ? second
                : second.substring(0, 1).toUpperCase(Locale.US) + second.substring(1));
        setText(this.speeds, speeds);
    }

    private static String join(String a, String b) {
        return a.isEmpty() || b.isEmpty() ? a + b : a + ", " + b;
    }

    /* Setting a text makes Android measure and draw the view again, even if it is the same */
    private static void setText(TextView view, String text) {
        if (!TextUtils.equals(view.getText(), text)) {
            view.setText(text);
        }
    }

    private void shrink(int width) {
        float full = (state.getPaint().measureText(SAMPLE_STATE)
                + speeds.getPaint().measureText(SAMPLE_SPEEDS)) / scale;
        float newScale = Math.max(MIN_SCALE, Math.min(1, (width - gap) / full));
        if (Math.abs(newScale - scale) < 0.01f) {
            return;
        }
        scale = newScale;
        for (var view : List.of(status, state, numbers)) {
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSize * scale);
        }
        speeds.setTextSize(TypedValue.COMPLEX_UNIT_PX, speedSize * scale);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (canShrink && width > 0) {
            shrink(width);
        }
        isOneLine = status.getPaint().measureText(SAMPLE_STATUS)
                + speeds.getPaint().measureText(SAMPLE_SPEEDS) + gap <= width;

        int any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        speeds.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), any);
        int rest = MeasureSpec.makeMeasureSpec(
                Math.max(0, width - speeds.getMeasuredWidth() - gap), MeasureSpec.AT_MOST);
        int none = MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY);
        int height;
        if (isOneLine) {
            status.measure(rest, any);
            state.measure(none, none);
            numbers.measure(none, none);
            height = Math.max(status.getMeasuredHeight(), speeds.getMeasuredHeight());
        } else {
            status.measure(none, none);
            state.measure(rest, any);
            numbers.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), any);
            height = Math.max(state.getMeasuredHeight(), speeds.getMeasuredHeight())
                    + numbers.getMeasuredHeight();
        }
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int width = r - l;
        speeds.layout(width - speeds.getMeasuredWidth(), 0, width, speeds.getMeasuredHeight());
        status.layout(0, 0, status.getMeasuredWidth(), status.getMeasuredHeight());
        state.layout(0, 0, state.getMeasuredWidth(), state.getMeasuredHeight());
        int top = isOneLine ? 0 : Math.max(state.getMeasuredHeight(), speeds.getMeasuredHeight());
        numbers.layout(0, top, numbers.getMeasuredWidth(), top + numbers.getMeasuredHeight());
    }
}
