package com.libertyrecomp;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.PowerManager;
import android.view.Display;
import android.view.InputDevice;
import android.view.WindowManager;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;

/** Best-effort launch snapshot. A missing reading must never block native gameplay. */
final class DeviceCapabilities {
    private DeviceCapabilities() {}

    @SuppressWarnings("deprecation")
    static JSONObject snapshot(Context context) {
        JSONObject out = new JSONObject();
        try {
            out.put("api", Build.VERSION.SDK_INT);
            out.put("abis", String.join(",", Build.SUPPORTED_ABIS));
            out.put("process_64bit", android.os.Process.is64Bit());
            out.put("logical_processors", Runtime.getRuntime().availableProcessors());
            ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
            context.getSystemService(ActivityManager.class).getMemoryInfo(m);
            out.put("ram_bytes", m.totalMem).put("available_bytes", m.availMem)
                    .put("low_memory", m.lowMemory).put("threshold_bytes", m.threshold);
        } catch (RuntimeException | JSONException ignored) {}
        try {
            Display display = context.getSystemService(WindowManager.class).getDefaultDisplay();
            float refresh = display.getRefreshRate();
            if (Float.isFinite(refresh) && refresh > 0) out.put("display_refresh_hz", refresh);
            org.json.JSONArray modes = new org.json.JSONArray();
            for (Display.Mode mode : display.getSupportedModes())
                modes.put(new JSONObject().put("id",mode.getModeId())
                        .put("width",mode.getPhysicalWidth()).put("height",mode.getPhysicalHeight())
                        .put("refresh_hz",mode.getRefreshRate()));
            out.put("supported_display_modes", modes);
            out.put("presentation_displays", context.getSystemService(android.hardware.display.DisplayManager.class)
                    .getDisplays(android.hardware.display.DisplayManager.DISPLAY_CATEGORY_PRESENTATION).length);
        } catch (RuntimeException | JSONException ignored) {}
        try {
            int pads = 0, sticks = 0;
            for (int id : InputDevice.getDeviceIds()) {
                InputDevice input = InputDevice.getDevice(id);
                if (input == null || input.isVirtual()) continue;
                if (input.supportsSource(InputDevice.SOURCE_GAMEPAD)) pads++;
                if (input.supportsSource(InputDevice.SOURCE_JOYSTICK)) sticks++;
            }
            out.put("gamepads", pads).put("joysticks", sticks);
        } catch (RuntimeException | JSONException ignored) {}
        try {
            File root = ThorStorage.selected(context);
            boolean mounted = ThorStorage.mounted(context).contains(root);
            out.put("storage_mounted", mounted);
            if (mounted) out.put("storage_writable", root.canWrite()).put("storage_free_bytes", root.getUsableSpace());
        } catch (RuntimeException | JSONException ignored) {}
        try {
            PowerManager power = context.getSystemService(PowerManager.class);
            if (Build.VERSION.SDK_INT >= 29 && power != null)
                out.put("thermal_status", power.getCurrentThermalStatus());
        } catch (RuntimeException | JSONException ignored) {}
        return out;
    }
}
