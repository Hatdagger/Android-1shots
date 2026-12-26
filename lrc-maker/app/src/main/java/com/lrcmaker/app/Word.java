package com.lrcmaker.app;

/** One heard word. Times are milliseconds from the start of the song. */
public class Word {
    public final int segment;
    public final long start, end;
    public final float confidence;
    public final String text;

    public Word(int segment, long start, long end, float confidence, String text) {
        this.segment = segment;
        this.start = start;
        this.end = end;
        this.confidence = confidence;
        this.text = text;
    }
}
