package com.snapgallery.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * Shows one photo. Pinch or double-tap to zoom, drag to move around while zoomed,
 * and drag sideways while not zoomed to go to the next or previous photo.
 */
public class ZoomImageView extends View {

    public interface Listener {
        /** +1 = next photo, -1 = previous photo. Returns false when there is no such photo. */
        boolean onSwipe(int direction);
        void onTap();
    }

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final ScaleGestureDetector pinch;
    private final GestureDetector gestures;
    private Listener listener;

    private Bitmap bmp;
    private float zoom = 1f;      // 1 = whole photo fits the screen
    private float tx, ty;         // how far the zoomed photo is moved from the centre
    private float drag;           // sideways drag while not zoomed

    public ZoomImageView(Context c) {
        super(c);
        pinch = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                float old = zoom;
                zoom = Math.max(1f, Math.min(6f, zoom * d.getScaleFactor()));
                // keep the spot between the fingers in place
                float fx = d.getFocusX() - getWidth() / 2f, fy = d.getFocusY() - getHeight() / 2f;
                tx = fx - (fx - tx) * (zoom / old);
                ty = fy - (fy - ty) * (zoom / old);
                drag = 0;
                clamp();
                invalidate();
                return true;
            }
        });
        gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }

            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                if (zoom > 1.01f) { tx -= dx; ty -= dy; clamp(); }
                else drag -= dx;
                invalidate();
                return true;
            }

            @Override public boolean onDoubleTap(MotionEvent e) {
                if (zoom > 1.01f) { zoom = 1f; tx = ty = 0; }
                else {
                    zoom = 2.5f;
                    tx = -(e.getX() - getWidth() / 2f) * (zoom - 1f);
                    ty = -(e.getY() - getHeight() / 2f) * (zoom - 1f);
                    clamp();
                }
                invalidate();
                return true;
            }

            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                if (listener != null) listener.onTap();
                return true;
            }
        });
    }

    public void setListener(Listener l) { listener = l; }

    public void setBitmap(Bitmap b) {
        bmp = b;
        zoom = 1f;
        tx = ty = drag = 0;
        invalidate();
    }

    private float fit() {
        if (bmp == null || getWidth() == 0 || getHeight() == 0) return 1f;
        return Math.min(getWidth() / (float) bmp.getWidth(), getHeight() / (float) bmp.getHeight());
    }

    /** Stops the zoomed photo being dragged off the screen. */
    private void clamp() {
        if (bmp == null) return;
        float s = fit() * zoom;
        float maxX = Math.max(0, (bmp.getWidth() * s - getWidth()) / 2f);
        float maxY = Math.max(0, (bmp.getHeight() * s - getHeight()) / 2f);
        tx = Math.max(-maxX, Math.min(maxX, tx));
        ty = Math.max(-maxY, Math.min(maxY, ty));
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        zoom = 1f;
        tx = ty = drag = 0;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        pinch.onTouchEvent(e);
        if (!pinch.isInProgress()) gestures.onTouchEvent(e);
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            if (drag != 0) {
                float far = getWidth() / 6f;
                if (a == MotionEvent.ACTION_UP && Math.abs(drag) > far && listener != null) {
                    listener.onSwipe(drag < 0 ? 1 : -1);
                }
                drag = 0;
                invalidate();
            }
        }
        return true;
    }

    @Override protected void onDraw(Canvas c) {
        if (bmp == null || bmp.isRecycled()) return;
        float s = fit() * zoom;
        float left = (getWidth() - bmp.getWidth() * s) / 2f + tx + drag;
        float top = (getHeight() - bmp.getHeight() * s) / 2f + ty;
        c.save();
        c.translate(left, top);
        c.scale(s, s);
        c.drawBitmap(bmp, 0, 0, paint);
        c.restore();
    }
}
