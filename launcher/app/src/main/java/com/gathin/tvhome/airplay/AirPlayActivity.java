package com.gathin.tvhome.airplay;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.gathin.tvhome.R;

/**
 * The phone's screen, full screen on the TV: opened by AirPlay when mirroring starts, closed when it stops. Back ends
 * the mirroring. The picture keeps its shape (a phone held upright shows with black sides).
 */
public final class AirPlayActivity extends Activity implements SurfaceHolder.Callback {
    private static volatile AirPlayActivity open;

    private FrameLayout root;
    private SurfaceView video;
    private TextView waiting;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // The TV's game mode while mirroring: its picture processing (motion smoothing and the like) adds a delay of
        // its own; Android 11+ asks the TV to skip it (ALLM over HDMI, the panel's own low-latency mode built in).
        if (android.os.Build.VERSION.SDK_INT >= 30) getWindow().setPreferMinimalPostProcessing(true);
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        video = new SurfaceView(this);
        root.addView(video, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        waiting = new TextView(this);
        waiting.setTextColor(0xCCFFFFFF);
        waiting.setTextSize(22);
        waiting.setText(R.string.airplay_connecting);
        root.addView(waiting, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        setContentView(root);
        video.getHolder().addCallback(this);
        hideBars();
    }

    @Override
    protected void onStart() {
        super.onStart();
        open = this;
        fit();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (open == this) open = null;
        // Left (Home pressed, another app opened): mirroring ends too, as on an Apple TV.
        if (!isChangingConfigurations()) {
            AirPlay.get(this).disconnectMirror();
            finish();
        }
    }

    private void hideBars() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            AirPlay.get(this).disconnectMirror();
            finish();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        AirPlay.get(this).surfaceReady(holder.getSurface());
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        AirPlay.get(this).surfaceGone();
    }

    /** The picture's size is known or changed (the phone turned): fit it to the screen, keeping its shape. */
    static void relayout() {
        AirPlayActivity a = open;
        if (a != null) a.runOnUiThread(a::fit);
    }

    private void fit() {
        int[] size = AirPlay.get(this).videoSize();
        if (size == null || root.getWidth() == 0) {
            if (size != null) root.post(this::fit);
            return;
        }
        waiting.setVisibility(View.GONE);
        float sw = root.getWidth(), sh = root.getHeight();
        float scale = Math.min(sw / size[0], sh / size[1]);
        int w = Math.round(size[0] * scale), h = Math.round(size[1] * scale);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) video.getLayoutParams();
        if (lp.width != w || lp.height != h) {
            lp.width = w;
            lp.height = h;
            lp.gravity = Gravity.CENTER;
            video.setLayoutParams(lp);
        }
    }

    static void finishIfOpen() {
        AirPlayActivity a = open;
        if (a != null) a.runOnUiThread(a::finish);
    }
}
