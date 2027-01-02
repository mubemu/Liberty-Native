package com.libertyrecomp;

import android.content.Context;
import android.content.Intent;
import android.content.res.AssetManager;
import android.os.Build;
import android.os.Bundle;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;

import org.libsdl.app.SDLActivity;
import org.libsdl.app.SDLSurface;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Hosts the Graine RexGlue runtime.
 *
 * <p>SDL owns the window, the event loop and the native thread. Before SDL
 * loads libmain.so this class only prepares what the runtime reads from the
 * environment:</p>
 * <ul>
 *   <li>{@code XDG_DATA_HOME} - the app's selected game volume.</li>
 *   <li>{@code REX_RESOURCES_DIR} - the verified local support files.</li>
 *   <li>{@code args.txt} next to {@code LibertyRecomp/} - one cvar per line,
 *       passed to SDL_main, so settings change without a rebuild.</li>
 *   <li>{@code driver.txt} beside it - "system" for the platform driver or a selected custom driver.</li>
 * </ul>
 */
public class LibertyActivity extends SDLActivity {

    private static final String TAG = "LibertyRecomp";
    private static final String DEFAULT_ARGS = "default_args.txt";

    private String[] mArguments = new String[0];
    private FrameControls frames;
    private Runnable refreshCadence=()->{};
    String generationSummary(){return frames.summary();}
    void openFramePanel(){frames.open();}
    boolean closeFramePanel(){return frames!=null && frames.close();}
    /** "--android_surface=WxH" in args.txt: fixed swapchain size, scaled to the panel by the display hardware. */
    private static final String SURFACE_ARGUMENT = "--android_surface=";
    private int mSurfaceWidth;
    private int mSurfaceHeight;
    private String mDriverMode = DriverBridge.SYSTEM;
    private DriverStartup driverStartup;
    private ShaderProgress shaderProgress;
    private ThorDisplay thorDisplay;
    private ThorQuickMenu quickMenu;
    private Overdrive od;
    private android.os.ParcelFileDescriptor linkedDisc;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        frames=new FrameControls(this,()->refreshCadence.run());
        od=new Overdrive(getIntent());
        prepareEnvironment();
        super.onCreate(savedInstanceState);
        if (!SDLActivity.mBrokenLibraries) {
            if (LocalRuntime.onDevice()) shaderProgress = new ShaderProgress(this);
            quickMenu=new ThorQuickMenu(this,od);
            if (!od.safe) frames.attach();
        }
        if (od.monitor || od.adaptive)thorDisplay=new ThorDisplay(this,od);
        // A controller-driven game sends no touch events for minutes at a time.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

    }

    /**
     * Picks the Vulkan driver before SDL loads libmain.so; see DriverBridge.
     * When no driver can run the game, the error thrown here is shown by
     * SDLActivity in a dialog instead of the game closing without a word.
     */
    @Override
    public void loadLibraries() {
        if (!LocalRuntime.verified()) throw new UnsatisfiedLinkError("Open Game files and finish setup before playing.");
        if (DriverSelection.requested(mDriverMode)!=DriverSelection.Origin.SYSTEM)
            driverStartup=new DriverStartup(this,mDriverMode);
        String status = DriverBridge.initialize(this, mDriverMode);
        String reason = DriverBridge.unusableReason(status);
        if (reason != null) throw new UnsatisfiedLinkError(reason);
        od.identify(status);
        setenv("LN_DRIVER_SHA256",od.driverKey);
        File cacheDir=getCacheDir();
        setenv("LN_PIPELINE_DIR",cacheDir==null ? "" : new File(cacheDir,"vulkan").getAbsolutePath());
        LocalRuntime.load("libmain.so");
        if (driverStartup!=null) driverStartup.watch();
    }

    // SDL adds its view to a RelativeLayout with wrap_content. With a fixed
    // buffer that leaves the bottom and right edges of a larger display black.
    // Match the view to the window and let SurfaceFlinger scale only the buffer.
    private final class FixedGameSurface extends SDLSurface {
        private boolean fixed;
        FixedGameSurface(Context context) {
            super(context);
            int fill=android.view.ViewGroup.LayoutParams.MATCH_PARENT;
            setLayoutParams(new android.widget.RelativeLayout.LayoutParams(fill,fill));
        }
        @Override protected void onSizeChanged(int w,int h,int oldW,int oldH) {
            super.onSizeChanged(w,h,oldW,oldH);
            boolean use=GameSurfaceCadence.fixedSizeFits(mSurfaceWidth,mSurfaceHeight,w,h);
            if (use==fixed) return;
            fixed=use;
            if(use) getHolder().setFixedSize(mSurfaceWidth,mSurfaceHeight);
            else getHolder().setSizeFromLayout();
        }
        @Override public boolean onTouch(android.view.View view,android.view.MotionEvent event) {
            // SDL normalizes against the actual buffer. Keep the launcher and
            // Android overlays in native window coordinates.
            if (getWidth()<=1 || getHeight()<=1 || mWidth<=1 || mHeight<=1 ||
                    (getWidth()==mWidth && getHeight()==mHeight)) return super.onTouch(view,event);
            android.view.MotionEvent local=android.view.MotionEvent.obtain(event);
            try {
                android.graphics.Matrix matrix=new android.graphics.Matrix();
                matrix.setScale((mWidth-1)/(getWidth()-1),(mHeight-1)/(getHeight()-1));
                local.transform(matrix);
                return super.onTouch(view,local);
            } finally { local.recycle(); }
        }
    }

    @Override
    protected SDLSurface createSDLSurface(Context context) {
        SDLSurface surface = mSurfaceWidth>0 && mSurfaceHeight>0 && !od.safe
                ? new FixedGameSurface(context) : super.createSDLSurface(context);
        if(Build.VERSION.SDK_INT>=30 && od.on("pace") && od.target>0){
            class RateHint implements android.view.SurfaceHolder.Callback {
                private float applied;
                private void apply(android.view.SurfaceHolder h) {
                    if(!h.getSurface().isValid()) return;
                    try{
                        android.view.Display display=surface.getDisplay();
                        if (display==null) return;
                        android.view.Display.Mode current=display.getMode();
                        android.view.Display.Mode[] modes=display.getSupportedModes();
                        int[] width=new int[modes.length],height=new int[modes.length];
                        float[] rates=new float[modes.length];
                        for(int i=0;i<modes.length;++i){
                            width[i]=modes[i].getPhysicalWidth();
                            height[i]=modes[i].getPhysicalHeight();
                            rates[i]=modes[i].getRefreshRate();
                        }
                        float hz=GameSurfaceCadence.request(frames.displayHint(),Build.VERSION.SDK_INT>=31,
                                current.getPhysicalWidth(),current.getPhysicalHeight(),width,height,rates);
                        if (applied==hz) return;
                        if (Build.VERSION.SDK_INT>=31)
                            h.getSurface().setFrameRate(hz,android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                                    android.view.Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
                        else h.getSurface().setFrameRate(hz,android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
                        applied=hz;
                    }catch(IllegalArgumentException|IllegalStateException ex){Log.w(TAG,"Display rate hint unavailable",ex);}
                }
                public void surfaceCreated(android.view.SurfaceHolder h){apply(h);}
                public void surfaceChanged(android.view.SurfaceHolder h,int f,int w,int height){apply(h);}
                public void surfaceDestroyed(android.view.SurfaceHolder h){applied=0;}
            }
            RateHint callback=new RateHint();
            surface.getHolder().addCallback(callback);
            refreshCadence=()->callback.apply(surface.getHolder());
        }
        return surface;
    }

    @Override
    protected String[] getArguments() {
        return mArguments;
    }

    /**
     * SDL re-requests the orientation when it creates its window. It reads the
     * SDL_ORIENTATIONS hint from application-level SDL_ENV.* metadata only, so
     * the manifest's activity-level entry never reached it: with no hint and a
     * resizable window it asked for FULL_USER, and phones held upright turned
     * the game to portrait (seen on a moto edge 30 fusion and a Samsung).
     * The game is landscape only, in either direction.
     */
    @Override
    public void setOrientationBis(int w, int h, boolean resizable, String hint) {
        super.setOrientationBis(w, h, resizable, "LandscapeLeft LandscapeRight");
    }

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if(frames!=null && frames.handle(event)) return true;
        if(quickMenu!=null && quickMenu.handle(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(android.view.MotionEvent e) {
        if (frames!=null && frames.motion(e)) return true;
        return super.dispatchGenericMotionEvent(e);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if(quickMenu!=null) quickMenu.open();
        else super.onBackPressed();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        if(!hasFocus && quickMenu!=null) quickMenu.lostFocus();
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemBars();
        }
    }

    void setGameplayOverlay(boolean visible) {
        if (thorDisplay != null) thorDisplay.setOverlayVisible(visible);
    }

    @Override protected void onStart() {
        super.onStart();
        if (thorDisplay != null) thorDisplay.start();
    }

    @Override protected void onPause() {
        closeFramePanel();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if(shaderProgress!=null) shaderProgress.stop();
        if(driverStartup!=null) driverStartup.stop();
        if(quickMenu!=null) { quickMenu.close(); quickMenu=null; }
        if(thorDisplay!=null)thorDisplay.shutdown();
        super.onDestroy();
        if(linkedDisc!=null)try{linkedDisc.close();}catch(IOException ignored){}
    }

    @Override protected void onStop() {
        if (thorDisplay != null) thorDisplay.stop();
        super.onStop();
    }

    private void prepareEnvironment() {
        File internal = ThorStorage.primary(this);
        String selected = getIntent().getStringExtra("thorRoot");
        File dataRoot = selected == null ? internal : new File(selected);
        File resources;
        try {
            linkedDisc = LinkedIso.open(this,GameBuild.game(dataRoot));
            resources = LocalRuntime.prepare(this,dataRoot);
        } catch (IOException e) {
            // SDLActivity catches the missing-module error in loadLibraries.
            Log.e(TAG, "The game build is unavailable.", e);
            return;
        }
        setenv("XDG_DATA_HOME", dataRoot.getAbsolutePath());
        setenv("HOME", dataRoot.getAbsolutePath());
        setenv("REX_RESOURCES_DIR", resources.getAbsolutePath());
        // Let the selected driver choose its default unless explicitly configured.
        // HOME can be on removable media. Put Mesa's reusable shader binaries
        // on internal storage so its cache does not compete with world streaming.
        setenv("MESA_SHADER_CACHE_DIR", getCacheDir().getAbsolutePath());
        applyEnvironmentFile(new File(dataRoot, "env.txt"));
        setenv("LN_SELECTED_ISO_FD",linkedDisc==null?"":Integer.toString(linkedDisc.getFd()));
        File argsFile = new File(dataRoot, "args.txt");
        if (!argsFile.isFile()) {
            // First launch: start from the game defaults bundled in
            // the APK; the copy stays editable next to LibertyRecomp/.
            try {
                copyAssetTree(getAssets(), DEFAULT_ARGS, argsFile);
            } catch (IOException e) {
                Log.e(TAG, "writing default args failed", e);
            }
        }
        // Treat existing player files as input. Compatibility defaults are
        // applied to the session list only, never written back to the source.
        List<String> arguments = new ArrayList<>(Arrays.asList(readArguments(argsFile)));
        // An upgrade may inherit recording flags in args.txt. Keep the file intact.
        arguments.removeIf(a -> a.startsWith("--diagnostics") || a.startsWith("--log_level="));
        arguments.add("--log_level=warn");
        addInstallSources(new File(dataRoot, "install"), arguments);
        for (int i = arguments.size() - 1; i >= 0; --i) {
            String argument = arguments.get(i);
            if (!argument.startsWith(SURFACE_ARGUMENT)) continue;
            arguments.remove(i);  // Java-side setting; the runtime does not know it.
            String[] size = argument.substring(SURFACE_ARGUMENT.length()).split("x");
            try {
                if (size.length == 2) {
                    int w = Integer.parseInt(size[0].trim());
                    int h = Integer.parseInt(size[1].trim());
                    if (mSurfaceWidth==0 && w>0 && h>0) {
                        mSurfaceWidth=w;
                        mSurfaceHeight=h;
                    }
                }
            } catch (NumberFormatException e) {
                Log.w(TAG, "bad " + argument);
            }
        }
        if (!dataRoot.equals(internal)) {
            if (arguments.stream().noneMatch(a -> a.startsWith("--cache_root=")))
                arguments.add("--cache_root=" + new File(internal, "LibertyRecomp/shader_cache"));
            File saves = new File(internal, "LibertyRecomp/saves");
            arguments.removeIf(a -> a.startsWith("--user_data_root=") || a.startsWith("--saved_game_root="));
            arguments.add("--user_data_root=" + saves);
            arguments.add("--saved_game_root=" + saves);
        }
        od.configure(this,arguments);
        frames.configure(od,arguments);
        if(LocalRuntime.onDevice())GraphicsLaunchPolicy.forOnDevice(arguments);
        // Live LSFG and 60 native share the 720p buffer. A correctly sized
        // surface is needed before the first swapchain is allocated.
        if (mSurfaceWidth==0 && (od.target==60 || frames.available() || od.preset==GraphicsLaunchPolicy.Preset.PERFORMANCE) && !od.safe) {
            mSurfaceWidth=1280;
            mSurfaceHeight=720;
        }
        mArguments = arguments.toArray(new String[0]);
        String driver = readFirstLine(new File(dataRoot, "driver.txt"));
        String lower = driver == null ? "" : driver.toLowerCase(Locale.ROOT);
        if (getIntent().getBooleanExtra(DriverStartup.SYSTEM_ONCE,false)) {
            mDriverMode=DriverBridge.SYSTEM;
        } else if (lower.equals(DriverSelection.BUILTIN)) {
            mDriverMode=DriverSelection.BUILTIN;
        } else if (lower.startsWith(DriverBridge.CUSTOM_PREFIX)) {
            mDriverMode = DriverBridge.CUSTOM_PREFIX
                    + driver.substring(DriverBridge.CUSTOM_PREFIX.length()).trim();
        } else if (lower.equals(DriverBridge.SYSTEM)) {
            mDriverMode = DriverBridge.SYSTEM;
        } else if (!lower.isEmpty() && !lower.equals(DriverBridge.TURNIP)) {
            Log.w(TAG, "unknown driver.txt value \"" + driver + "\", using the system driver");
        }
    }

    /**
     * Optional NAME=value lines (e.g. Turnip's TU_DEBUG) exported before the
     * Vulkan driver loads; '#' starts a comment.
     */
    private static void applyEnvironmentFile(File file) {
        if (!file.isFile()) return;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = cleanLine(line);
                int equals = line.indexOf('=');
                if (line.isEmpty() || line.startsWith("#") || equals <= 0) {
                    continue;
                }
                String name = line.substring(0, equals).trim();
                String value = line.substring(equals + 1).trim();
                if (name.startsWith("LN_") || name.startsWith("OD_") || name.startsWith("THOR_LSFG_") ||
                        name.startsWith("THOR_PAIR_") || name.equals("THOR_FRAME_LIMIT") || name.equals("THOR_PANEL_CLOCK")) continue;
                setenv(name, value);
            }
        } catch (IOException e) {
            Log.e(TAG, "reading " + file + " failed", e);
        }
    }

    /**
     * The SDL file picker returns content:// URIs the installer cannot read, so
     * sources are taken from files/install/ (writable over USB without any
     * storage permission): the first *.iso is the disc, any other file the
     * title update. Explicit --install_* lines in args.txt win.
     */
    private static void addInstallSources(File dir, List<String> arguments) {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            return;
        }
        for (String argument : arguments) {
            if (argument.startsWith("--install_")) {
                return;
            }
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        File disc = null;
        File update = null;
        for (File file : files) {
            if (!file.isFile() || file.getName().startsWith(".")) {
                continue;
            }
            if (file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".iso")) {
                if (disc == null) disc = file;
            } else if (update == null || file.length() > update.length()) {
                update = file;
            }
        }
        if (disc != null) {
            arguments.add("--install_game_source=" + disc.getAbsolutePath());
        }
        if (update != null) {
            arguments.add("--install_update_source=" + update.getAbsolutePath());
        }
    }

    static void setenv(String name, String value) {
        try {
            Os.setenv(name, value, true);
        } catch (ErrnoException e) {
            Log.e(TAG, "setenv " + name + " failed", e);
        }
    }

    @Override protected String getMainSharedObject() {
        return LocalRuntime.library("libmain.so");
    }

    private static int copyAssetTree(AssetManager assets, String path, File target)
            throws IOException {
        String[] children = assets.list(path);
        if (children == null || children.length == 0) {
            File parent = target.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException("cannot create " + parent);
            }
            try (InputStream in = assets.open(path);
                 OutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    out.write(buffer, 0, read);
                }
            }
            return 1;
        }
        if (!target.isDirectory() && !target.mkdirs()) {
            throw new IOException("cannot create " + target);
        }
        int count = 0;
        for (String child : children) {
            count += copyAssetTree(assets, path + "/" + child, new File(target, child));
        }
        return count;
    }

    private static String readFirstLine(File file) {
        if (!file.isFile()) {
            return null;
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line = reader.readLine();
            return line == null ? null : cleanLine(line);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Trims a line of a settings file, including the byte-order mark some
     * editors (Windows Notepad among them) put at the start of a file.
     */
    private static String cleanLine(String line) {
        return line.replace("\uFEFF", "").trim();
    }

    /** One argument per line; blank lines and lines starting with '#' are skipped. */
    private static String[] readArguments(File file) {
        List<String> arguments = new ArrayList<>();
        if (file.isFile()) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    new FileInputStream(file), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    line = cleanLine(line);
                    if (!line.isEmpty() && !line.startsWith("#")) {
                        arguments.add(line);
                    }
                }
            } catch (IOException e) {
                Log.w(TAG, "cannot read " + file, e);
            }
        }
        return arguments.toArray(new String[0]);
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }
}
