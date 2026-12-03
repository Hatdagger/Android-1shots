package com.snapgallery.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.widget.ImageView;

/**
 * One square tile in a grid: the thumbnail, plus a video length in the corner and a
 * tick when it's selected. Everything is drawn straight onto the tile, no extra views.
 */
final class Cell extends ImageView {

    private final Paint shade = new Paint(), ring = new Paint(Paint.ANTI_ALIAS_FLAG),
            fill = new Paint(Paint.ANTI_ALIAS_FLAG), label = new Paint(Paint.ANTI_ALIAS_FLAG),
            pill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float d;
    private String corner;        // e.g. "1:23" for a video, or "3 days" in Trash
    private boolean selecting, selected;

    Cell(Context c) {
        super(c);
        d = c.getResources().getDisplayMetrics().density;
        setScaleType(ScaleType.CENTER_CROP);
        setBackgroundColor(Ui.CELL);
        shade.setColor(0x66000000);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(2 * d);
        ring.setColor(0xFFFFFFFF);
        fill.setColor(Ui.ACCENT);
        label.setColor(0xFFFFFFFF);
        label.setTextSize(12 * d);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        pill.setColor(0x99000000);
    }

    void set(String corner, boolean selecting, boolean selected) {
        this.corner = corner;
        this.selecting = selecting;
        this.selected = selected;
        invalidate();
    }

    @Override protected void onMeasure(int w, int h) { super.onMeasure(w, w); }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        float w = getWidth(), h = getHeight();
        if (corner != null) {
            float tw = label.measureText(corner), pad = 5 * d;
            RectF r = new RectF(w - tw - pad * 3, h - 22 * d, w - pad, h - pad);
            c.drawRoundRect(r, 8 * d, 8 * d, pill);
            c.drawText(corner, r.left + pad, r.bottom - 5 * d, label);
        }
        if (selecting) {
            float cx = 18 * d, cy = 18 * d, rad = 11 * d;
            if (selected) {
                c.drawRect(0, 0, w, h, shade);
                c.drawCircle(cx, cy, rad, fill);
                // tick
                Paint t = ring;
                c.drawLine(cx - 5 * d, cy, cx - 1 * d, cy + 4 * d, t);
                c.drawLine(cx - 1 * d, cy + 4 * d, cx + 6 * d, cy - 4 * d, t);
            }
            c.drawCircle(cx, cy, rad, ring);
        }
    }
}
