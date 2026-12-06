package com.longbox.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.animation.DecelerateInterpolator;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One page at a time. Left-to-right comics turn forward by swiping left;
 * right-to-left manga turn forward by swiping right. Pinch or double-tap to zoom.
 */
final class PageView extends ReadView {

    private final boolean rtl;
    private boolean fitWidth;
    private int page;                     // 0..count-1, or count for the end card

    private final LruCache<Integer, Bitmap> cache = new LruCache<>(5);
    private final Set<Integer> pending = new HashSet<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean released;

    // zoom / pan of the current page: picture drawn at (tx, ty) with this scale
    private float scale = 1f, tx, ty;
    // sideways slide while turning a page
    private float slide;
    private ValueAnimator anim;

    private static final int DRAG_NONE = 0, DRAG_PAN = 1, DRAG_TURN = 2;
    private int drag = DRAG_NONE;
    private float flingX;
    private boolean scaling;

    private final GestureDetector gestures;
    private final ScaleGestureDetector scaler;
    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final RectF dst = new RectF();

    PageView(Context c, Book book, int[][] sizes, String nextName, Listener l, boolean rtl, boolean fitWidth, int start) {
        super(c, book, sizes, nextName, l);
        this.rtl = rtl;
        this.fitWidth = fitWidth;
        this.page = Math.max(0, Math.min(start, count));
        gestures = new GestureDetector(c, new Gestures());
        gestures.setIsLongpressEnabled(false);
        scaler = new ScaleGestureDetector(c, new Scales());
    }

    @Override int page() { return Math.min(page, count - 1); }

    void setFitWidth(boolean b) {
        fitWidth = b;
        resetZoom();
        invalidate();
    }

    @Override void goTo(int p) {
        cancelAnim();
        page = Math.max(0, Math.min(p, count));
        slide = 0;
        resetZoom();
        preload();
        invalidate();
        if (page < count) listener.onPage(page);
    }

    @Override void forward() { turn(true); }
    @Override void back() { turn(false); }

    @Override void release() {
        released = true;
        worker.shutdownNow();
        cache.evictAll();
    }

    // ------------------------------------------------------------------ loading

    private void preload() {
        if (getWidth() == 0) return;
        load(page);
        load(page + 1);
        load(page - 1);
        load(page + 2);
    }

    private void load(final int p) {
        if (p < 0 || p >= count || cache.get(p) != null || pending.contains(p) || released) return;
        pending.add(p);
        final int w = getWidth(), h = getHeight();
        worker.execute(new Runnable() {
            @Override public void run() {
                Bitmap b = null;
                try {
                    b = Images.decodeFit(book.bytes(p), w, h);
                } catch (Throwable ignored) {}
                final Bitmap got = b;
                main.post(new Runnable() {
                    @Override public void run() {
                        pending.remove(p);
                        if (released || got == null) return;
                        cache.put(p, got);
                        if (p == page) resetZoom();
                        invalidate();
                    }
                });
            }
        });
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        cache.evictAll();
        pending.clear();
        preload();
    }

    // ------------------------------------------------------------------ layout

    private float baseScale(Bitmap b) {
        float fs = Math.min(getWidth() / (float) b.getWidth(), getHeight() / (float) b.getHeight());
        return fitWidth ? getWidth() / (float) b.getWidth() : fs;
    }

    private void resetZoom() {
        Bitmap b = cache.get(page);
        if (b == null || getWidth() == 0) return;
        scale = baseScale(b);
        float cw = b.getWidth() * scale, ch = b.getHeight() * scale;
        tx = (getWidth() - cw) / 2f;
        ty = ch <= getHeight() ? (getHeight() - ch) / 2f : 0;
    }

    private void clampPan() {
        Bitmap b = cache.get(page);
        if (b == null) return;
        float cw = b.getWidth() * scale, ch = b.getHeight() * scale;
        if (cw <= getWidth()) tx = (getWidth() - cw) / 2f;
        else tx = Math.max(getWidth() - cw, Math.min(0, tx));
        if (ch <= getHeight()) ty = (getHeight() - ch) / 2f;
        else ty = Math.max(getHeight() - ch, Math.min(0, ty));
    }

    private boolean zoomed() {
        Bitmap b = cache.get(page);
        return b != null && scale > baseScale(b) * 1.02f;
    }

    // ------------------------------------------------------------------ drawing

    @Override protected void onDraw(Canvas c) {
        int w = getWidth();
        // Where the next page sits: to the right for comics, to the left for manga.
        float nextSide = rtl ? -w : w;
        drawPage(c, page, slide, true);
        if (slide != 0) {
            boolean showingNext = rtl ? slide > 0 : slide < 0;
            int other = showingNext ? page + 1 : page - 1;
            float off = showingNext ? slide + nextSide : slide - nextSide;
            if (other >= 0 && other <= count) drawPage(c, other, off, false);
        }
    }

    private void drawPage(Canvas c, int p, float offX, boolean current) {
        int w = getWidth(), h = getHeight();
        if (p == count) {
            drawEndCard(c, offX, 0, w, h, rtl ? "Swipe right again to start it" : "Swipe left again to start it");
            return;
        }
        Bitmap b = cache.get(p);
        if (b == null) {
            drawLoading(c, offX, 0, w, h, p);
            load(p);
            return;
        }
        float s, x, y;
        if (current) {
            s = scale; x = tx; y = ty;
        } else {
            s = baseScale(b);
            x = (w - b.getWidth() * s) / 2f;
            float ch = b.getHeight() * s;
            y = ch <= h ? (h - ch) / 2f : 0;
        }
        dst.set(offX + x, y, offX + x + b.getWidth() * s, y + b.getHeight() * s);
        c.drawBitmap(b, null, dst, bmpPaint);
    }

    // ------------------------------------------------------------------ turning

    private void turn(final boolean fwd) {
        if (anim != null && anim.isRunning()) return;
        if (!fwd && page == 0) { snapBack(); return; }
        if (fwd && page == count) {
            if (nextName != null) listener.onNext();
            else snapBack();
            return;
        }
        // Forward slides the page out to the left (comics) or right (manga).
        float target = (fwd != rtl) ? -getWidth() : getWidth();
        animateSlide(target, new Runnable() {
            @Override public void run() {
                page += fwd ? 1 : -1;
                slide = 0;
                resetZoom();
                preload();
                if (page < count) listener.onPage(page);
                invalidate();
            }
        });
    }

    private void snapBack() {
        animateSlide(0, null);
    }

    private void animateSlide(float to, final Runnable done) {
        cancelAnim();
        anim = ValueAnimator.ofFloat(slide, to);
        anim.setDuration(Math.max(90, (long) (200 * Math.abs(to - slide) / Math.max(1f, getWidth()))));
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                slide = (float) a.getAnimatedValue();
                invalidate();
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            boolean cancelled;
            @Override public void onAnimationCancel(Animator a) { cancelled = true; }
            @Override public void onAnimationEnd(Animator a) {
                if (!cancelled && done != null) done.run();
            }
        });
        anim.start();
    }

    private void cancelAnim() {
        if (anim != null) anim.cancel();
        anim = null;
    }

    private void endDrag() {
        if (drag == DRAG_TURN) {
            float w = getWidth();
            boolean fwdDir = rtl ? slide > 0 : slide < 0;
            boolean flungFwd = rtl ? flingX > 0 : flingX < 0;
            boolean flungBack = rtl ? flingX < 0 : flingX > 0;
            boolean far = Math.abs(slide) > w * 0.2f;
            if ((fwdDir && (far || flungFwd)) && !flungBack) turnFromSlide(true);
            else if ((!fwdDir && slide != 0 && (far || flungBack)) && !flungFwd) turnFromSlide(false);
            else snapBack();
        }
        drag = DRAG_NONE;
        flingX = 0;
    }

    private void turnFromSlide(boolean fwd) {
        if (!fwd && page == 0) { snapBack(); return; }
        if (fwd && page == count) {
            snapBack();
            if (nextName != null) listener.onNext();
            return;
        }
        turn(fwd);
    }

    // ------------------------------------------------------------------ touch

    @Override public boolean onTouchEvent(MotionEvent e) {
        scaler.onTouchEvent(e);
        gestures.onTouchEvent(e);
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            scaling = false;
            endDrag();
        }
        return true;
    }

    private final class Gestures extends GestureDetector.SimpleOnGestureListener {
        @Override public boolean onDown(MotionEvent e) {
            if (anim != null && anim.isRunning()) return true;
            drag = DRAG_NONE;
            flingX = 0;
            return true;
        }

        @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
            if (scaling || (anim != null && anim.isRunning())) return true;
            if (drag == DRAG_NONE) {
                if (zoomed()) drag = DRAG_PAN;
                else if (Math.abs(dx) >= Math.abs(dy)) drag = DRAG_TURN;
                else drag = DRAG_PAN;
            }
            if (drag == DRAG_PAN) {
                tx -= zoomed() ? dx : 0;
                ty -= dy;
                clampPan();
            } else {
                slide -= dx;
                // No page before the first one: resist the pull.
                boolean towardPrev = rtl ? slide < 0 : slide > 0;
                if (towardPrev && page == 0) slide = Math.signum(slide) * Math.min(Math.abs(slide), getWidth() * 0.08f);
            }
            invalidate();
            return true;
        }

        @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
            if (drag == DRAG_TURN && Math.abs(vx) > Util.dp(400)) flingX = vx;
            return true;
        }

        @Override public boolean onSingleTapConfirmed(MotionEvent e) {
            float w = getWidth();
            if (e.getX() < w * 0.3f) { if (rtl) forward(); else back(); }
            else if (e.getX() > w * 0.7f) { if (rtl) back(); else forward(); }
            else listener.onMenu();
            return true;
        }

        @Override public boolean onDoubleTap(MotionEvent e) {
            Bitmap b = cache.get(page);
            if (b == null) return true;
            if (zoomed()) {
                resetZoom();
            } else {
                float ns = baseScale(b) * 2.5f;
                tx = e.getX() - (e.getX() - tx) * (ns / scale);
                ty = e.getY() - (e.getY() - ty) * (ns / scale);
                scale = ns;
                clampPan();
            }
            invalidate();
            return true;
        }
    }

    private final class Scales extends ScaleGestureDetector.SimpleOnScaleGestureListener {
        @Override public boolean onScaleBegin(ScaleGestureDetector d) {
            scaling = true;
            if (drag == DRAG_TURN) { slide = 0; }
            drag = DRAG_PAN;
            return cache.get(page) != null;
        }

        @Override public boolean onScale(ScaleGestureDetector d) {
            Bitmap b = cache.get(page);
            if (b == null) return true;
            float base = baseScale(b);
            float ns = Math.max(base, Math.min(base * 6f, scale * d.getScaleFactor()));
            float fx = d.getFocusX(), fy = d.getFocusY();
            tx = fx - (fx - tx) * (ns / scale);
            ty = fy - (fy - ty) * (ns / scale);
            scale = ns;
            clampPan();
            invalidate();
            return true;
        }
    }

    /** For keys/buttons: scrolls a tall page before turning it. */
    void keyDown(boolean fwd) {
        Bitmap b = cache.get(page);
        if (b != null && page < count) {
            float ch = b.getHeight() * scale;
            if (ch > getHeight() + 1) {
                float step = getHeight() * 0.8f;
                if (fwd && ty > getHeight() - ch + 1) { ty -= step; clampPan(); invalidate(); return; }
                if (!fwd && ty < -1) { ty += step; clampPan(); invalidate(); return; }
            }
        }
        if (fwd) forward(); else back();
    }
}
