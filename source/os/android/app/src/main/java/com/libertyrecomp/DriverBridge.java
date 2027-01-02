package com.libertyrecomp;

import android.content.Context;
import android.opengl.EGL14;
import android.os.Build;
import android.system.OsConstants;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardOpenOption;
import android.system.ErrnoException;
import android.system.Os;
import android.system.StructStat;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Chooses the Vulkan driver once per game process before SDL loads libmain.so.
 * The packaged proxy forwards to Android's system loader unless the user
 * selected a verified built-in or imported package. See native/PROVENANCE.md.
 */
final class DriverBridge {

    static final String TURNIP = "turnip";
    static final String SYSTEM = "system";
    /** "custom:NAME" loads an AdrenoTools package unpacked in drivers/NAME next to driver.txt. */
    static final String CUSTOM_PREFIX = DriverSelection.PREFIX;

    private static final String TAG = "LibertyDriver";
    private static final String META = "meta.json";
    private static final int MAX_METADATA = 64 * 1024;
    private static boolean sInitialized;
    /** What the first initialization returned; the proxy is set up once per process. */
    private static String sStatus;

    private DriverBridge() {}

    static native long acceptedPairs();
    static native long originalFrames();
    static native long shaderProgress();
    static native int frameStatus();
    static native int frameRepair(int on);
    static native boolean setFrames(int enabled,int fps,int pacing,int history,
                                    int lead,int flow,int quality);
    static native void setPoolBudget(int poolMiB);


    static native String nativeInit(String nativeLibraryDir, String internalDriverDir,
                                    String driverFilename, boolean custom,
                                    boolean allowSystemFallback);

    /** VK_API_VERSION_1_2: the native renderer's minimum. */
    private static final long VULKAN_1_2 = (1L << 22) | (2L << 12);

    /** Loads and initializes the proxy. Returns the native status JSON. */
    static synchronized String initialize(Context context, String mode) {
        if (sInitialized) {
            return sStatus;
        }
        String nativeDir = context.getApplicationInfo().nativeLibraryDir;
        final DriverSelection.Prepared prepared;
        try {
            boolean kgsl = new File("/dev/kgsl-3d0").exists();
            prepared = DriverSelection.prepare(mode, kgsl, new DriverSelection.Inputs() {
                @Override public File prepareBundled() throws IOException {
                    if (!bundledSupported())
                        throw new IOException("MubEmu Turnip 360 requires Android 12+, ARM64, 4 KiB pages and Adreno 740.");
                    return MubEmu360.prepare(context.getNoBackupFilesDir().toPath(),
                            () -> context.getAssets().open(MubEmu360.ASSET));
                }
                @Override public File prepareImported(String name) throws IOException {
                    return prepareCustom(context, name);
                }
                @Override public String importedLibrary(File dir) throws IOException {
                    return customLibrary(dir, true);
                }
            });
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "Driver preparation failed; no fallback was attempted.", e);
            sInitialized = true;
            try {
                sStatus = new JSONObject().put("ok", false).put("mode", "imported_failed")
                        .put("requested_origin", DriverSelection.requested(mode).name())
                        .put("error", "The selected driver could not be prepared. "
                                + (e instanceof IOException ? e.getMessage() + " " : "")
                                + "Choose System and reopen the game. Your selection is unchanged.").toString();
            } catch (JSONException ignored) {
                sStatus = "{\"ok\":false,\"error\":\"Driver could not be prepared. Choose another driver and relaunch.\"}";
            }
            return sStatus;
        }
        final boolean custom = prepared.useCustomLoader();
        final File driverDir = custom ? prepared.directory : new File(context.getFilesDir(), "drivers");
        String status;
        try {
            System.load(new File(nativeDir, "libvulkan.so").getAbsolutePath());
            status = nativeInit(nativeDir, driverDir.getAbsolutePath(), prepared.library, custom, false);
            if (status == null) status = "{\"ok\":false,\"error\":\"Missing Vulkan probe response.\"}";
        } catch (LinkageError | SecurityException e) {
            Log.e(TAG, "Could not initialize Vulkan proxy", e);
            status = "{\"ok\":false,\"error\":\"The Vulkan proxy is unavailable. Check the ARM64 installation.\"}";
        }
        status = withSelection(status, prepared, context);
        sInitialized = true;
        sStatus = status;
        boolean ok = false;
        try {
            ok = new JSONObject(status).optBoolean("ok", false);
        } catch (JSONException ignored) {
        }
        if (ok) {
            Log.i(TAG, "driver ready: " + status);
        } else {
            Log.e(TAG, "driver failed: " + status);
        }
        return status;
    }

    private static String withSelection(String status, DriverSelection.Prepared prepared, Context context) {
        try {
            JSONObject json = new JSONObject(status);
            String mode = json.optString("mode");
            boolean ok = json.optBoolean("ok", false);
            String loaded = !ok ? "NONE" :
                    ("system".equals(mode) ? "SYSTEM" : prepared.origin.name());
            json.put("requested_origin", prepared.origin.name());
            json.put("android_capabilities", DeviceCapabilities.snapshot(context));
            if (prepared.useCustomLoader() && "SYSTEM".equals(loaded)) {
                ok = false;
                json.put("ok", false).put("error", "The selected driver did not take effect.");
            }
            json.put("loaded_origin", loaded);
            if (ok && prepared.useCustomLoader() && !"SYSTEM".equals(loaded) &&
                    json.optBoolean("driver_mapping_confirmed", false)) {
                String sha = mappedDriverDigest(json, prepared);
                if (!sha.isEmpty()) json.put("loaded_binary_sha256", sha);
            }
            if (ok && prepared.origin == DriverSelection.Origin.BUNDLED) {
                org.json.JSONArray devices = json.optJSONArray("devices");
                JSONObject d = devices != null && devices.length()==1 ? devices.optJSONObject(0) : null;
                if (d == null || d.optInt("driver_id") != 18 || d.optInt("vendor_id")!=0x5143 ||
                        !MubEmu360.isAdreno740(d.optString("name").replace("Turnip ","")) ||
                        !DriverFingerprint.MUBEMU_360.equals(json.optString("loaded_binary_sha256"))) {
                    ok=false;
                    json.put("ok",false).put("loaded_origin","NONE")
                            .put("error","The running driver did not match MubEmu Turnip 360 for Adreno 740.");
                }
            }
            if (!ok && prepared.useCustomLoader())
                json.put("error", json.optString("error") + "\nChoose System and relaunch.");
            return json.toString();
        } catch (JSONException | NullPointerException ignored) {
            if (prepared.origin == DriverSelection.Origin.BUNDLED)
                return "{\"ok\":false,\"error\":\"Unable to verify the built-in driver. Choose System.\"}";
            return status;
        }
    }

    private static String mappedDriverDigest(JSONObject json, DriverSelection.Prepared prepared) {
        final String path = json.optString("mapped_driver_path", "");
        if (path.isEmpty()) return "";
        try {
            File library = new File(prepared.directory, prepared.library).getCanonicalFile();
            if (!library.getPath().equals(path)) return "";
            // Hash the open descriptor of the inode reported by the native mapping probe.
            // A concurrently replaced path or mutated file cannot be marked verified.
            try (FileInputStream in = new FileInputStream(library)) {
                StructStat before = Os.fstat(in.getFD());
                if (before.st_dev != json.optLong("mapped_driver_dev", -1L) ||
                        before.st_ino != json.optLong("mapped_driver_inode", -1L) ||
                        before.st_size < 1 || before.st_size > (256L << 20)) return "";
                String digest = digest(in);
                StructStat after = Os.fstat(in.getFD());
                return (before.st_dev == after.st_dev && before.st_ino == after.st_ino &&
                        before.st_size == after.st_size && before.st_mtim.equals(after.st_mtim) &&
                        before.st_ctim.equals(after.st_ctim)) ? digest : "";
            }
        } catch (IOException | ErrnoException | RuntimeException ex) {
            Log.w(TAG, "Could not hash the mapped Vulkan driver", ex);
            return "";
        }
    }

    /**
     * Null when the initialized driver can run the game, otherwise a message
     * for the player saying what is missing.
     */
    static String unusableReason(String status) {
        JSONObject json;
        try {
            if (status == null) return "Vulkan did not return a status.";
            json = new JSONObject(status);
        } catch (JSONException e) {
            return "The Vulkan driver could not be initialized (unreadable status).";
        }
        if (!json.optBoolean("ok", false)) {
            return "No usable Vulkan driver was found on this device.\n\n"
                    + json.optString("error", "unknown error");
        }
        org.json.JSONArray devices = json.optJSONArray("devices");
        long best = 0;
        String name = "unknown GPU";
        boolean modern = false;
        String missing = "VK_KHR_swapchain";
        for (int i = 0; devices != null && i < devices.length(); ++i) {
            JSONObject device = devices.optJSONObject(i);
            if (device == null) continue;
            long api = device.optLong("api_version", 0);
            if (api >= VULKAN_1_2) {
                modern = true;
                // Match the native feature gate. shaderInt64 has a working
                // paired-address path and is intentionally not required here.
                // A partial probe is not evidence that a feature is absent.
                missing = DriverSelection.firstMissing(feature ->
                        device.has(feature) && !device.optBoolean(feature));
                if (missing.isEmpty()) return null;
            }
            if (api >= best) {
                best = api;
                name = device.optString("name", name);
            }
        }
        String reason = modern ? "The Vulkan device lacks " + missing + "."
                : "The selected driver reports Vulkan " + (best >> 22) + "." + ((best >> 12) & 0x3FF)
                        + " for " + name + ". The renderer requires Vulkan 1.2.";
        return reason + (!"SYSTEM".equals(json.optString("requested_origin"))
                ? "\nSelect System or a different compatible driver and relaunch."
                : "\nCheck for system updates. On supported Adreno devices you can import a compatible driver.");
    }

    static boolean bundledSupported() {
        try {
            boolean kgsl = new File("/dev/kgsl-3d0").exists();
            boolean arm = android.os.Process.is64Bit() && java.util.Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a");
            long page = Os.sysconf(OsConstants._SC_PAGESIZE);
            if (!kgsl || !arm || Build.VERSION.SDK_INT<31 || page!=4096) return false;
            String gpu = "";
            try (java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.FileReader("/sys/class/kgsl/kgsl-3d0/gpu_model"))) {
                gpu=reader.readLine();
            } catch (IOException | SecurityException ignored) {}
            if (gpu == null || gpu.trim().isEmpty() || gpu.equalsIgnoreCase("unknown")) gpu=systemRenderer();
            return MubEmu360.supported(Build.VERSION.SDK_INT,page,arm,kgsl,gpu);
        } catch (RuntimeException ignored) { return false; }
    }

    static boolean pinnedSupported() {
        String gpu = "";
        try (java.io.BufferedReader reader = new java.io.BufferedReader(
                new java.io.FileReader("/sys/class/kgsl/kgsl-3d0/gpu_model"))) {
            gpu = reader.readLine();
        } catch (IOException | SecurityException ignored) {}
        long page = Os.sysconf(OsConstants._SC_PAGESIZE);
        boolean arm = android.os.Process.is64Bit() && java.util.Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a");
        if (Build.VERSION.SDK_INT<30 || page!=4096 || !arm) return false;
        String chip=Build.VERSION.SDK_INT >= 31 ? Build.SOC_MODEL : "";
        if (VerifiedTurnipZ.deviceSupported(Build.VERSION.SDK_INT,page,arm,Build.BOARD,chip,Build.HARDWARE,gpu)) return true;
        // Explicit negative GPU evidence always wins, even on a matching SoC.
        if (gpu!=null && gpu.toLowerCase(java.util.Locale.ROOT).matches(".*(?:adreno.*[0-9]{3}|mali|tegra|xclipse|powervr).*")) return false;
        // Some firmware restricts KGSL sysfs and reports only 'qcom' or 'unknown'.
        // Ask the system GLES driver for the GPU without touching the Vulkan proxy.
        if (!new File("/dev/kgsl-3d0").exists()) return false;
        return VerifiedTurnipZ.deviceSupported(Build.VERSION.SDK_INT,page,arm,"","","",systemRenderer());
    }

    private static volatile String cachedRenderer;
    private static String systemRenderer() {
        if (cachedRenderer != null) return cachedRenderer;
        java.util.concurrent.FutureTask<String> result = new java.util.concurrent.FutureTask<>(DriverBridge::queryRenderer);
        new Thread(result,"GraphicsIdentity").start();
        try {
            String value=result.get(750,java.util.concurrent.TimeUnit.MILLISECONDS);
            if(value!=null && !value.isEmpty()) cachedRenderer=value;
            return value;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ignored) {}
        return "";
    }

    private static String queryRenderer() {
        android.opengl.EGLDisplay display=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (display==null || display==EGL14.EGL_NO_DISPLAY ||
                !EGL14.eglInitialize(display,new int[1],0,new int[1],0)) return "";
        android.opengl.EGLContext context=EGL14.EGL_NO_CONTEXT;
        android.opengl.EGLSurface surface=EGL14.EGL_NO_SURFACE;
        try {
            int[] attrs={EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE,EGL14.EGL_PBUFFER_BIT,EGL14.EGL_NONE};
            int[] count=new int[1];
            android.opengl.EGLConfig[] cfg=new android.opengl.EGLConfig[1];
            if(!EGL14.eglChooseConfig(display,attrs,0,cfg,0,1,count,0)||count[0]<1) return "";
            context=EGL14.eglCreateContext(display,cfg[0],EGL14.EGL_NO_CONTEXT,
                    new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE},0);
            if(context==null || context==EGL14.EGL_NO_CONTEXT)return "";
            surface=EGL14.eglCreatePbufferSurface(display,cfg[0],
                    new int[]{EGL14.EGL_WIDTH,1,EGL14.EGL_HEIGHT,1,EGL14.EGL_NONE},0);
            if(surface==null || surface==EGL14.EGL_NO_SURFACE ||
                    !EGL14.eglMakeCurrent(display,surface,surface,context)) return "";
            return android.opengl.GLES20.glGetString(android.opengl.GLES20.GL_RENDERER);
        } finally {
            EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT);
            if(surface!=null && surface!=EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display,surface);
            if(context!=null && context!=EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display,context);
            EGL14.eglTerminate(display);
            EGL14.eglReleaseThread();
        }
    }

    /** Copy only regular, bounded files into a separate, executable private cache. */
    private static File prepareCustom(Context context, String name) throws IOException {
        File root = new File(ThorStorage.primary(context), "drivers");
        File source = new File(root, name);
        if (!DriverSelection.validBasename(name)
                || !Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(source.toPath(), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Missing or unsafe driver directory.");
        boolean pinned = VerifiedTurnipZ.DIRECTORY.equals(name);
        if (pinned && !VerifiedTurnipZ.alreadyInstalled(root.toPath()))
            throw new IOException("Missing or changed verified driver files.");
        File[] files = source.listFiles();
        if (files == null || files.length == 0 || files.length > DriverElf.MAX_FILES)
            throw new IOException("Invalid number of driver package files.");
        File destination = new File(context.getFilesDir(), "vulkan-import-cache");
        // This process owns a single cache. Do not traverse links or remove an import.
        if (Files.isSymbolicLink(destination.toPath())) throw new IOException("Invalid driver cache.");
        Files.createDirectories(destination.toPath());
        File[] old = destination.listFiles();
        if (old == null) throw new IOException("Driver cache unavailable.");
        for (File file : old) Files.delete(file.toPath());
        long remaining = DriverElf.MAX_BYTES;
        byte[] buffer = new byte[64 * 1024];
        for (File file : files) {
            if (!DriverSelection.validBasename(file.getName())
                    || !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Invalid file in imported package.");
            File target = new File(destination, file.getName());
            try (InputStream in = Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS);
                 OutputStream out = Files.newOutputStream(target.toPath(), StandardOpenOption.CREATE_NEW)) {
                if (!target.setReadOnly()) throw new IOException("Cannot protect the copied driver.");
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (n == 0 || n > remaining) throw new IOException("Invalid or oversized driver package.");
                    remaining -= n;
                    out.write(buffer, 0, n);
                }
            }
        }
        if (pinned && !VerifiedTurnipZ.verifyDirectory(destination.toPath()))
            throw new IOException("Verified driver bytes changed during import.");
        return destination;
    }

    /** Validate before committing an import and again on the private launch copy. */
    static String customLibrary(File dir) throws IOException {
        return customLibrary(dir, false);
    }
    private static String customLibrary(File dir,boolean launching) throws IOException {
        File meta = new File(dir, META);
        String name = "";
        if (Files.exists(meta.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(meta.toPath(), LinkOption.NOFOLLOW_LINKS) || meta.length() > MAX_METADATA)
                throw new IOException("Invalid driver metadata.");
            try (InputStream in = Files.newInputStream(meta.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = new byte[MAX_METADATA + 1];
                int total = 0, n;
                while ((n = in.read(bytes, total, bytes.length - total)) > 0) {
                    total += n;
                    if (total > MAX_METADATA) throw new IOException("Oversized driver metadata.");
                }
                JSONObject info = new JSONObject(new String(bytes, 0, total, java.nio.charset.StandardCharsets.UTF_8));
                if (info.has("minApi") && info.getInt("minApi") > Build.VERSION.SDK_INT)
                    throw new IOException("Driver requires a newer version of Android.");
                name = info.optString("libraryName", "");
            } catch (JSONException e) {
                throw new IOException("Invalid driver meta.json.", e);
            }
        }
        if (name.isEmpty()) {
            File[] libraries = dir.listFiles((d, n) -> n.endsWith(".so"));
            if (libraries == null || libraries.length != 1)
                throw new IOException("Specify exactly one libraryName in meta.json.");
            name = libraries[0].getName();
        }
        if (!DriverSelection.validBasename(name) || !name.endsWith(".so"))
            throw new IOException("Invalid libraryName in imported driver metadata.");
        File library = new File(dir, name);
        DriverElf.check(library, Os.sysconf(OsConstants._SC_PAGESIZE));
        // A manually imported or renamed copy of the pinned ELF has the same device limits.
        if (launching && library.length() == VerifiedTurnipZ.ELF_LENGTH) {
            try (InputStream in = new FileInputStream(library)) {
                if (DriverFingerprint.TURNIP_Z_050.equals(digest(in)) && !pinnedSupported())
                    throw new IOException("TurnipZ 0.5.0 needs a recognized ARM64 Adreno 650 or 740 device with Android 11+ and 4 KiB pages.");
            }
        }
        return name;
    }

    private static String digest(InputStream in) throws IOException {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        byte[] buffer = new byte[64 * 1024];
        int read;
        while ((read = in.read(buffer)) > 0) {
            sha.update(buffer, 0, read);
        }
        final char[] digits = "0123456789abcdef".toCharArray();
        StringBuilder hex = new StringBuilder(64);
        for (byte b : sha.digest()) {
            hex.append(digits[(b & 0xff) >>> 4]);
            hex.append(digits[b & 15]);
        }
        return hex.toString();
    }
}
