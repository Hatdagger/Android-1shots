package com.snapgallery.app;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.MediaController;
import android.widget.Toast;
import android.widget.VideoView;

/** Plays one video with Android's own built-in player controls (no other app needed). */
public class VideoActivity extends Activity {

    private VideoView video;
    private int at;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        video = new VideoView(this);
        root.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        setContentView(root);

        MediaController controls = new MediaController(this);
        controls.setAnchorView(video);
        video.setMediaController(controls);
        video.setVideoURI(getIntent().getData());
        video.setOnPreparedListener(mp -> {
            controls.show(2500);
            video.seekTo(at);
            video.start();
        });
        video.setOnErrorListener((mp, what, extra) -> {
            Toast.makeText(this, "Can't play this video.", Toast.LENGTH_LONG).show();
            finish();
            return true;
        });
        if (b != null) at = b.getInt("at");
    }

    @Override protected void onPause() {
        super.onPause();
        at = video.getCurrentPosition();
        video.pause();
    }

    @Override protected void onResume() {
        super.onResume();
        if (at > 0) { video.seekTo(at); video.start(); }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("at", at);
    }
}
