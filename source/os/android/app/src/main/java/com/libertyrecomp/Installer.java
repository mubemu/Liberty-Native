package com.libertyrecomp;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.IOException;
import java.io.InterruptedIOException;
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
    private static volatile boolean sRunning, sCancel, sInstalled, sCopying;
    private static volatile String sResult;

    private Installer() {}

    static native boolean nativeCanMap(int fd);
    static native String nativeInspect(String path, int selectedFd);
    static native String nativeInstallState(String gameRoot);
    static native String nativeInstall(String game, String update, String tlad, String tbogt,
                                       String installRoot, int selectedFd, String linkedId, GameBuild.Job build);
    static native long[] nativeProgress();
    static native void nativeCancel();

    /** Installation runs in the launcher. It uses only libraries shipped in this APK. */
    static synchronized boolean load(Context context) {
        if (sLoaded) return true;
        try {
            System.loadLibrary("c++_shared");
            System.loadLibrary("SDL3");
            System.loadLibrary("rexruntime");
            System.loadLibrary("liberty_install");
            sLoadError = null;
            sLoaded = true;
        } catch (Throwable e) {
            sLoadError = e.getMessage()==null ? e.getClass().getSimpleName() : e.getMessage();
            Log.e(TAG, "Installer failed to start", e);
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
                                      File dataRoot, boolean useIso) {
        if (sRunning) return false;
        if(!load(app)) return false;
        GameBuild.status=null;
        sInstalled=false;
        sCancel=false;
        sCopying=game!=null||update!=null||tlad!=null||tbogt!=null;
        sRunning = true;
        sResult = null;
        File root = installRoot(dataRoot);
        //noinspection ResultOfMethodCallIgnored
        root.mkdirs();
        Thread job = new Thread(() -> {
            String error;
            try (GameBuild.Job build=new GameBuild.Job(app,dataRoot,()->sCancel);
                 LinkedIso link=new LinkedIso(app,dataRoot)) {
                boolean direct = game != null && game.startsWith("content://");
                String staged = direct ? null : game;
                // The staged path guard is still required for every local copy.
                // Direct ISOs are re-opened with the original grant and checked again by Install.
                error = StagedInstallProbe.check(dataRoot, staged, update, tlad, tbogt);
                if(sCancel)throw new InterruptedIOException();
                boolean resume=game==null&&update==null&&tlad==null&&tbogt==null;
                if (error == null && !resume) {
                    String linkedId=useIso?link.retain(game):"";
                    try (ParcelFileDescriptor fd = direct
                            ? app.getContentResolver().openFileDescriptor(Uri.parse(game), "r") : null) {
                        if (direct && (fd == null || !nativeCanMap(fd.getFd()))) {
                            error = "The disc image is no longer readable. Select the ISO again.";
                        } else {
                            error = nativeInstall(nz(staged), nz(update), nz(tlad), nz(tbogt),
                                    root.getAbsolutePath(), direct ? fd.getFd() : -1, linkedId, game!=null?build:null);
                        }
                    } catch (SecurityException | IOException unavailable) {
                        error = "Access to the ISO changed. Select the file again.";
                    }
                }
                if(error==null&&!resume)error="Installation did not finish. Check your files.";
                if(error==null||error.isEmpty()){
                    if(!resume){
                        sInstalled=true;
                        if(game!=null)link.published();
                        sCopying=false;
                        SafSourceCopy.discardCopies(dataRoot,new String[]{staged,update,tlad,tbogt});
                    }
                    if(resume||game!=null)build.complete();
                }
            } catch (InterruptedIOException paused) {
                error="Build paused. Resume when you're ready.";
            } catch (Throwable e) {
                error=e.getMessage()==null?"Setup stopped. Try again.":e.getMessage();
            }
            if(sCancel && !sInstalled && sCopying)error="Installation cancelled.";
            sCopying=false;
            sResult = error == null ? "" : error;
            sRunning = false;
        }, "GameInstall");
        job.start();
        return true;
    }

    static boolean running() {
        return sRunning;
    }

    /** Null while nothing finished; "" after a success; the error otherwise. */
    static boolean hasResult(){return !sRunning && sResult!=null;}
    static String takeResult() {
        String result = sResult;
        sResult = null;
        return result;
    }

    static long[] progress() {
        return sLoaded ? nativeProgress() : new long[] {0, 0};
    }

    static boolean copying(){return sCopying;}
    static boolean installed(){return sInstalled;}
    static boolean stopping(){return sCancel;}
    static void cancel() {
        GameBuild.Update current=GameBuild.status;
        if(current!=null&&current.finishing)return;
        sCancel=true;
        if (sLoaded && sCopying) nativeCancel();
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }
}
