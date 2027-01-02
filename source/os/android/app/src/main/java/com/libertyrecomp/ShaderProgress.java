package com.libertyrecomp;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

/** Visible only while the native renderer has a backlog on its first launch. */
final class ShaderProgress implements Runnable {
    private final Activity host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView label;
    private long busySince;
    private boolean finished;

    ShaderProgress(Activity activity) {
        host = activity;
        handler.postDelayed(this, 750);
    }

    private int dp(int value) {
        return Math.round(value * host.getResources().getDisplayMetrics().density);
    }

    private void show(int ready, int queued) {
        if (label == null) {
            label = new TextView(host);
            label.setTextColor(0xffdef5e8);
            label.setTextSize(15);
            label.setPadding(dp(22), dp(11), dp(22), dp(11));
            label.setGravity(Gravity.CENTER);
            GradientDrawable background = new GradientDrawable();
            background.setColor(0xf21b2620);
            background.setCornerRadius(dp(12));
            label.setBackground(background);
            int wrap = ViewGroup.LayoutParams.WRAP_CONTENT;
            FrameLayout.LayoutParams layout = new FrameLayout.LayoutParams(
                    wrap, wrap, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            layout.bottomMargin = dp(36);
            host.addContentView(label, layout);
        }
        label.setText("Preparing shaders    " + ready + " / " + queued);
    }

    @Override public void run() {
        if (finished || host.isFinishing() || host.isDestroyed()) { stop(); return; }
        long progress = DriverBridge.shaderProgress();
        int queued = (int)(progress >>> 32);
        int ready = (int)progress;
        if (queued > ready) {
            long now = SystemClock.uptimeMillis();
            if (busySince == 0) busySince = now;
            if (now - busySince >= 900) show(ready, queued);
        } else {
            busySince = 0;
            if (label != null || DriverBridge.originalFrames() >= 30) { stop(); return; }
        }
        handler.postDelayed(this, 350);
    }

    void stop() {
        finished = true;
        handler.removeCallbacks(this);
        if (label != null && label.getParent() instanceof ViewGroup) {
            ((ViewGroup)label.getParent()).removeView(label);
        }
        label = null;
    }
}
