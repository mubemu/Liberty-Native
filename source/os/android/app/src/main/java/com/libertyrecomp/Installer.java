package com.libertyrecomp;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.IOException;
import android.system.Os;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;

/**
 * The game installer for the launcher: the same native code as the in-game
 * installer (libliberty_install.so, gta4-recomp/src/android/android_install_jni.cpp),
 * one installation per process at a time. Input comes from documents the
 * user explicitly selected. An ISO can use a read-only SAF descriptor. Other sources are staged.
 */
final class Installer {

    private static final String TAG = "LibertyInstall";

    /** A base-game source check: whether it is supported and what was found. */
    static final class Inspection {
        final boolean supported;
        final String summary;
        final String diagnostics;

        Inspection(boolean supported, String summary, String diagnostics) {
            this.supported = supported;
            this.summary = summary;
            this.diagnostics = diagnostics;
        }
    }

    private static boolean sLoaded;
    private static String sLoadError;

    /** The running or last installation of this process. */
    private static Thread sThread;
    private static volatile boolean sRunning;
    private static volatile String sResult;

    private Installer() {}

    static native boolean nativeCanMap(int fd);
    static native String nativeInspect(String path, int selectedFd);
    static native String nativeInstallState(String gameRoot);
    static native String nativeInstall(String game, String update, String tlad, String tbogt,
                                       String installRoot, int selectedFd);
    static native long[] nativeProgress();
    static native void nativeCancel();

    /** Verify the app-private bundle before any native module is loaded. */
    static synchronized boolean load(Context context) {
        if (sLoaded) return true;
        try {
            File resources = LibertyActivity.syncResources(context);
            Os.setenv("REX_RESOURCES_DIR", resources.getAbsolutePath(), true);
            LocalRuntime.load("libliberty_install.so");
            sLoadError = null;
            sLoaded = true;
        } catch (Throwable e) {
            sLoadError = e.getMessage()==null ? e.getClass().getSimpleName() : e.getMessage();
            if (LocalRuntime.verified()) Log.e(TAG, "Installer failed to start", e);
        }
        return sLoaded;
    }

    static String loadError() {
        return sLoadError;
    }

    /** The folder the game is installed into (files/LibertyRecomp). */
    static File installRoot(File dataRoot) {
        return new File(dataRoot, "LibertyRecomp");
    }

    /** Null when the installed game can start, otherwise why not. */
    static String installState(File dataRoot) {
        String reason = nativeInstallState(new File(installRoot(dataRoot), "game").getAbsolutePath());
        return reason == null || reason.isEmpty() ? null : reason;
    }

    static Inspection inspect(String path, int fd) {
        try {
            JSONObject json = new JSONObject(nativeInspect(path, fd));
            return new Inspection(json.optBoolean("supported"), json.optString("summary"),
                    json.optString("diagnostics"));
        } catch (Exception e) {
            return new Inspection(false, "The source could not be checked: " + e.getMessage(), "");
        }
    }

    // -------------------------------------------------------------- the job

    static synchronized boolean start(Context app, String game, String update, String tlad, String tbogt,
                                      File dataRoot) {
        if (sRunning) return false;
        sRunning = true;
        sResult = null;
        File root = installRoot(dataRoot);
        //noinspection ResultOfMethodCallIgnored
        root.mkdirs();
        sThread = new Thread(() -> {
            String error;
            try {
                boolean direct = game != null && game.startsWith("content://");
                String staged = direct ? null : game;
                // The staged path guard is still required for every local copy.
                // Direct ISOs are re-opened with the original grant and checked again by Install.
                error = StagedInstallProbe.check(dataRoot, staged, update, tlad, tbogt);
                if (error == null) {
                    try (ParcelFileDescriptor fd = direct
                            ? app.getContentResolver().openFileDescriptor(Uri.parse(game), "r") : null) {
                        if (direct && (fd == null || !nativeCanMap(fd.getFd()))) {
                            error = "The disc image is no longer readable. Select the ISO again.";
                        } else {
                            error = nativeInstall(nz(staged), nz(update), nz(tlad), nz(tbogt),
                                    root.getAbsolutePath(), direct ? fd.getFd() : -1);
                        }
                    } catch (SecurityException | IOException unavailable) {
                        error = "Access to the ISO changed. Select the file again.";
                    }
                }
            } catch (Throwable e) {
                error = "The installer stopped: " + e.getMessage();
            }
            sResult = error == null ? "" : error;
            sRunning = false;
        }, "GameInstall");
        sThread.start();
        return true;
    }

    static boolean running() {
        return sRunning;
    }

    /** Null while nothing finished; "" after a success; the error otherwise. */
    static String takeResult() {
        String result = sResult;
        sResult = null;
        return result;
    }

    static long[] progress() {
        return sLoaded ? nativeProgress() : new long[] {0, 0};
    }

    static void cancel() {
        if (sLoaded) nativeCancel();
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }
}
