package com.longbox.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.OverScroller;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Long-strip (webtoon) reading: every page stacked top to bottom at screen width,
 * scrolled like a web page. Tall pages are cut into slices so even very long strips stay sharp.
 * Keep pulling up past the end and the next comic in the folder opens.
 */
final class StripView extends ReadView {

    /** A horizontal slice of one page. */
    private static final class Seg {
        int page, srcTop, srcBottom, sample;
        float top, bottom;      // in strip coordinates (screen width = 1x)
    }

    private volatile List<Seg> segs = new ArrayList<>();
    private volatile int gen;
    private float[] pageTop;
    private float contentH, endH;

    private float scrollY, panX, zoom = 1f;
    private float pull;            // how far past the end the reader has pulled
    private boolean pullFired;
    private int lastReported = -1;
    private int startPage;

    private final OverScroller scroller;
    private final GestureDetector gestures;
    private final ScaleGestureDetector scaler;
    private boolean scaling;

    private LruCache<Integer, Bitmap> cache;
    private final Set<Integer> wanted = new HashSet<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private Thread worker;
    private volatile boolean released;
    private volatile float workCenter;

    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final RectF dst = new RectF();

    StripView(Context c, Book book, int[][] sizes, String nextName, Listener l, int start) {
        super(c, book, sizes, nextName, l);
        startPage = Math.max(0, Math.min(start, count - 1));
        scroller = new OverScroller(c);
        gestures = new GestureDetector(c, new Gestures());
        gestures.setIsLongpressEnabled(false);
        scaler = new ScaleGestureDetector(c, new Scales());
        int budget = (int) Math.min(Runtime.getRuntime().maxMemory() / 4, 192L * 1024 * 1024);
        cache = new LruCache<Integer, Bitmap>(budget) {
            @Override protected int sizeOf(Integer k, Bitmap v) { return v.getByteCount(); }
        };
    }

    // ------------------------------------------------------------------ layout

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        int keep = ow > 0 ? page() : startPage;
        build(w, h);
        cache.evictAll();
        goTo(keep);
        startWorker();
    }

    private void build(int w, int h) {
        List<Seg> segs = new ArrayList<>();
        pageTop = new float[count + 1];
        float y = 0;
        for (int p = 0; p < count; p++) {
            pageTop[p] = y;
            int sw = sizes[p][0], sh = sizes[p][1];
            float k = w / (float) sw;
            int sample = 1;
            while (sw / (sample * 2) >= w) sample *= 2;
            while (sw / sample > Images.MAX_SIDE) sample *= 2;
            int slice = 2048 * sample;               // decoded slices stay ≤ 2048 px tall
            for (int top = 0; top < sh; top += slice) {
                Seg s = new Seg();
                s.page = p;
                s.srcTop = top;
                s.srcBottom = Math.min(sh, top + slice);
                s.sample = sample;
                s.top = y + top * k;
                s.bottom = y + s.srcBottom * k;
                segs.add(s);
            }
            y += sh * k;
        }
        pageTop[count] = y;
        endH = h * 0.55f;
        contentH = y + endH;
        gen++;
        this.segs = segs;
    }

    private float maxScroll() {
        return Math.max(0, contentH - getHeight() / zoom);
    }

    private void clamp() {
        scrollY = Math.max(0, Math.min(maxScroll(), scrollY));
        panX = Math.max(0, Math.min(getWidth() - getWidth() / zoom, panX));
    }

    @Override int page() {
        if (pageTop == null || count == 0) return startPage;
        float probe = scrollY + getHeight() / zoom * 0.3f;
        int lo = 0, hi = count - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (pageTop[mid] <= probe) lo = mid; else hi = mid - 1;
        }
        return lo;
    }

    @Override void goTo(int p) {
        if (pageTop == null) { startPage = p; return; }
        scroller.forceFinished(true);
        scrollY = pageTop[Math.max(0, Math.min(p, count - 1))];
        clamp();
        report();
        invalidate();
    }

    @Override void forward() { scrollScreen(1); }
    @Override void back() { scrollScreen(-1); }

    void scrollScreen(int dir) {
        if (pageTop == null) return;
        if (dir > 0 && scrollY >= maxScroll() - 1) {
            if (nextName != null) listener.onNext();
            return;
        }
        scroller.forceFinished(true);
        int dy = (int) (getHeight() / zoom * 0.8f * dir);
        scroller.startScroll(0, (int) scrollY, 0, dy, 300);
        postInvalidateOnAnimation();
    }

    private void report() {
        int p = page();
        if (p != lastReported) {
            lastReported = p;
            listener.onPage(p);
        }
    }

    // ------------------------------------------------------------------ drawing

    @Override public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollY = scroller.getCurrY();
            clamp();
            report();
            postInvalidateOnAnimation();
        }
    }

    @Override protected void onDraw(Canvas c) {
        if (pageTop == null) return;
        int w = getWidth();
        float viewH = getHeight() / zoom;
        float top = scrollY, bottom = scrollY + viewH;

        c.save();
        c.scale(zoom, zoom);
        c.translate(-panX, -scrollY);

        Set<Integer> want = new HashSet<>();
        float preTop = top - viewH, preBottom = bottom + viewH * 1.5f;
        int first = firstSegAt(preTop);
        for (int i = first; i < segs.size(); i++) {
            Seg s = segs.get(i);
            if (s.top > preBottom) break;
            boolean visible = s.bottom >= top && s.top <= bottom;
            Bitmap b = cache.get(i);
            if (b == null) want.add(i);
            if (!visible) continue;
            // Round edges to whole pixels so slices meet with no seam.
            dst.set(0, (float) Math.floor(s.top), w, (float) Math.ceil(s.bottom));
            if (b != null) c.drawBitmap(b, null, dst, bmpPaint);
            else drawLoading(c, 0, s.top, w, s.bottom - s.top, s.page);
        }
        float endTop = pageTop[count];
        if (endTop <= bottom) {
            String hint = pull > 0
                    ? (pull >= pullNeeded() ? "Let go to open it" : "Keep pulling…")
                    : "Pull up past the end to start it";
            drawEndCard(c, 0, endTop, w, endH, hint);
        }
        c.restore();

        if (pull > 0 && nextName != null) {
            fill.setColor(0xFFFFB300);
            float frac = Math.min(1f, pull / pullNeeded());
            c.drawRect(0, getHeight() - Util.dp(4), getWidth() * frac, getHeight(), fill);
        }

        workCenter = (top + bottom) / 2f;
        synchronized (wanted) {
            wanted.clear();
            wanted.addAll(want);
            if (!want.isEmpty()) wanted.notifyAll();
        }
    }

    private int firstSegAt(float y) {
        int lo = 0, hi = segs.size() - 1, ans = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (segs.get(mid).bottom < y) { lo = mid + 1; } else { ans = mid; hi = mid - 1; }
        }
        return ans;
    }

    private float pullNeeded() { return Util.dp(110); }

    // ------------------------------------------------------------------ decoding

    private void startWorker() {
        if (worker != null) return;
        worker = new Thread(new Runnable() {
            @Override public void run() { work(); }
        }, "strip-decoder");
        worker.setPriority(Thread.NORM_PRIORITY - 1);
        worker.start();
    }

    private void work() {
        int curPage = -1;
        byte[] bytes = null;
        BitmapRegionDecoder region = null;
        Bitmap whole = null;      // for formats the slicer can't read (GIF): decode once, cut up
        while (!released) {
            int pick = -1;
            final List<Seg> list = segs;
            final int g = gen;
            synchronized (wanted) {
                while (!released && wanted.isEmpty()) {
                    try { wanted.wait(); } catch (InterruptedException e) { return; }
                }
                if (released) break;
                float best = Float.MAX_VALUE;
                for (int i : wanted) {
                    if (i >= list.size()) continue;
                    Seg s = list.get(i);
                    float d = Math.abs((s.top + s.bottom) / 2f - workCenter);
                    if (d < best) { best = d; pick = i; }
                }
                if (pick < 0) { wanted.clear(); continue; }
                wanted.remove(pick);
            }
            if (cache.get(pick) != null) continue;
            Seg s = list.get(pick);
            try {
                if (s.page != curPage) {
                    if (region != null) region.recycle();
                    region = null;
                    whole = null;
                    bytes = book.bytes(s.page);
                    curPage = s.page;
                    try {
                        region = BitmapRegionDecoder.newInstance(bytes, 0, bytes.length, false);
                    } catch (Exception notSliceable) {
                        region = null;
                    }
                }
                Bitmap b = null;
                Rect r = new Rect(0, s.srcTop, sizes[s.page][0], s.srcBottom);
                if (region != null) {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inSampleSize = s.sample;
                    b = region.decodeRegion(r, o);
                }
                if (b == null && bytes != null) {
                    if (whole == null) {
                        BitmapFactory.Options o = new BitmapFactory.Options();
                        o.inSampleSize = s.sample;
                        whole = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
                    }
                    if (whole != null) {
                        int y0 = Math.min(whole.getHeight() - 1, s.srcTop / s.sample);
                        int y1 = Math.min(whole.getHeight(), Math.max(y0 + 1, s.srcBottom / s.sample));
                        b = Bitmap.createBitmap(whole, 0, y0, whole.getWidth(), y1 - y0);
                    }
                }
                if (b != null) {
                    final int idx = pick;
                    final Bitmap got = b;
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (released || g != gen) return;
                            cache.put(idx, got);
                            invalidate();
                        }
                    });
                }
            } catch (OutOfMemoryError oom) {
                cache.trimToSize(cache.maxSize() / 2);
            } catch (Throwable ignored) {
            }
        }
        if (region != null) region.recycle();
    }

    @Override void release() {
        released = true;
        synchronized (wanted) { wanted.notifyAll(); }
        cache.evictAll();
    }

    // ------------------------------------------------------------------ touch

    @Override public boolean onTouchEvent(MotionEvent e) {
        scaler.onTouchEvent(e);
        gestures.onTouchEvent(e);
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            scaling = false;
            if (pull >= pullNeeded() && nextName != null && !pullFired) {
                pullFired = true;
                listener.onNext();
            }
            pull = 0;
            invalidate();
        }
        return true;
    }

    private final class Gestures extends GestureDetector.SimpleOnGestureListener {
        @Override public boolean onDown(MotionEvent e) {
            scroller.forceFinished(true);
            pull = 0;
            return true;
        }

        @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
            if (scaling) return true;
            float before = scrollY;
            scrollY += dy / zoom;
            panX += dx / zoom;
            clamp();
            // Pulling up while already at the very end counts towards opening the next comic.
            float leftover = dy / zoom - (scrollY - before);
            if (leftover > 0 && scrollY >= maxScroll() - 0.5f) pull += leftover * zoom;
            else if (dy < 0) pull = 0;
            report();
            invalidate();
            return true;
        }

        @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
            if (scaling) return true;
            scroller.fling((int) panX, (int) scrollY, 0, (int) (-vy / zoom), 0, 0, 0, (int) maxScroll());
            postInvalidateOnAnimation();
            return true;
        }

        @Override public boolean onSingleTapConfirmed(MotionEvent e) {
            float y = e.getY();
            float stripY = scrollY + y / zoom;
            if (stripY >= pageTop[count] && nextName != null) { listener.onNext(); return true; }
            if (y < getHeight() * 0.25f) back();
            else if (y > getHeight() * 0.75f) forward();
            else listener.onMenu();
            return true;
        }

        @Override public boolean onDoubleTap(MotionEvent e) {
            float nz = zoom > 1.05f ? 1f : 2f;
            zoomAround(nz, e.getX(), e.getY());
            return true;
        }
    }

    private void zoomAround(float nz, float fx, float fy) {
        float cx = panX + fx / zoom, cy = scrollY + fy / zoom;
        zoom = nz;
        panX = cx - fx / zoom;
        scrollY = cy - fy / zoom;
        clamp();
        invalidate();
    }

    private final class Scales extends ScaleGestureDetector.SimpleOnScaleGestureListener {
        @Override public boolean onScaleBegin(ScaleGestureDetector d) {
            scaling = true;
            scroller.forceFinished(true);
            return true;
        }

        @Override public boolean onScale(ScaleGestureDetector d) {
            float nz = Math.max(1f, Math.min(4f, zoom * d.getScaleFactor()));
            zoomAround(nz, d.getFocusX(), d.getFocusY());
            return true;
        }
    }
}
