package com.longbox.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

/** What the two reading views (pages and long strip) have in common. */
abstract class ReadView extends View {

    interface Listener {
        void onMenu();
        void onPage(int page);
        /** The reader went past the last page: open the next comic. */
        void onNext();
    }

    final Book book;
    final int count;
    final int[][] sizes;
    final Listener listener;
    /** Name of the comic that comes next in the folder, or null if this is the last. */
    final String nextName;

    final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Paint fill = new Paint();

    ReadView(Context c, Book book, int[][] sizes, String nextName, Listener l) {
        super(c);
        this.book = book;
        this.count = book.count();
        this.sizes = sizes;
        this.nextName = nextName;
        this.listener = l;
        text.setColor(Color.WHITE);
        text.setTextSize(Util.dp(20));
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
        small.setColor(0xFFBBBBBB);
        small.setTextSize(Util.dp(15));
        small.setTextAlign(Paint.Align.CENTER);
        setFocusable(true);
        setBackgroundColor(Color.BLACK);
    }

    abstract int page();
    abstract void goTo(int page);
    abstract void forward();
    abstract void back();
    /** Free decoded pictures and stop background work. */
    abstract void release();

    /** The card shown after the last page. */
    void drawEndCard(Canvas c, float left, float top, float w, float h, String hint) {
        fill.setColor(0xFF1C1A22);
        c.drawRect(left, top, left + w, top + h, fill);
        float cx = left + w / 2f, cy = top + h / 2f;
        String title = Util.baseName(book.file.getName());
        c.drawText("The end", cx, cy - Util.dp(56), text);
        c.drawText(ellipsize(title, small, w * 0.9f), cx, cy - Util.dp(30), small);
        if (nextName != null) {
            Paint accent = new Paint(text);
            accent.setColor(0xFFFFB300);
            c.drawText("Next up", cx, cy + Util.dp(14), small);
            c.drawText(ellipsize(Util.baseName(nextName), accent, w * 0.9f), cx, cy + Util.dp(42), accent);
            c.drawText(hint, cx, cy + Util.dp(76), small);
        } else {
            c.drawText("That was the last comic in this folder.", cx, cy + Util.dp(20), small);
        }
    }

    static String ellipsize(String s, Paint p, float max) {
        if (p.measureText(s) <= max) return s;
        while (s.length() > 1 && p.measureText(s + "…") > max) s = s.substring(0, s.length() - 1);
        return s + "…";
    }

    void drawLoading(Canvas c, float left, float top, float w, float h, int page) {
        fill.setColor(0xFF101014);
        c.drawRect(left, top, left + w, top + h, fill);
        c.drawText("Page " + (page + 1), left + w / 2f, top + Math.min(h / 2f, Util.dp(80)), small);
    }
}
