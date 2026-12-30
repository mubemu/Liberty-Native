package com.libertyrecomp;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** The launcher and game are separate processes. Do not use shared preferences
 * as a live communication channel. A marker records an incomplete launch, not
 * its cause. A deliberate early exit can also leave one. */
final class DriverStartup {
    private static final String TAG="LibertyDriver";
    static final String SYSTEM_ONCE="lnSystemOnce";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Context app;
    private final String mode;
    private static AtomicFile marker(Context context) {
        return new AtomicFile(new File(context.getNoBackupFilesDir(), "ln-driver-start-v1"));
    }
    static boolean incomplete(Context context, String mode) {
        if (DriverSelection.requested(mode)==DriverSelection.Origin.SYSTEM) return false;
        try {
            AtomicFile f=marker(context);
            return f.getBaseFile().length()<=1024 && mode.equals(new String(f.readFully(),StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException ignored) { return false; }
    }
    static void clear(Context context) {
        try { marker(context).delete(); }
        catch (RuntimeException ignored) {}
    }
    DriverStartup(Context activity, String mode) {
        app=activity.getApplicationContext();
        this.mode=mode;
        try {
            AtomicFile file=marker(app);
            FileOutputStream out=null;
            try {
                out=file.startWrite();
                out.write(mode.getBytes(StandardCharsets.UTF_8));
                file.finishWrite(out);
            } catch (IOException ex) {
                if (out!=null) file.failWrite(out);
                Log.w(TAG,"Startup marker unavailable",ex);
            }
        } catch (RuntimeException ex) { Log.w(TAG,"Unable to track driver startup",ex); }
    }
    void watch() {
        handler.postDelayed(check,1000);
    }
    void stop() { handler.removeCallbacks(check); }
    private final Runnable check = new Runnable() {
        @Override public void run() {
            if (DriverBridge.originalFrames() < 90) {
                handler.postDelayed(this,1000);
                return;
            }
            if (incomplete(app,mode)) clear(app);
        }
    };
}
