package com.libertyrecomp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One authority for Liberty's Android graphics choices. Never edits a player's
 * argument file, imported presets or save data. The engine can still own live
 * cosmetic options such as motion blur and output dithering. */
final class GraphicsLaunchPolicy {
    private GraphicsLaunchPolicy() {}
    static final String PRESET = "liberty.graphics";
    enum Preset {
        ORIGINAL("Original", "1.0", "1.0",
                "Full viewing distance and traffic, with original shadows and reflections."),
        BALANCED("Balanced", "0.90", "0.90",
                "Keep 90% of the original viewing distance and traffic with lighter reflections."),
        PERFORMANCE("Performance", "0.75", "0.75",
                "Reduce viewing distance and traffic to 75%. Use lighter texture filtering and reflections.");

        final String label, distance, density, description;
        Preset(String label, String distance, String density, String description) {
            this.label=label;
            this.distance=distance;
            this.density=density;
            this.description=description;
        }
        static Preset from(String value) {
            for (Preset p : values()) if (p.name().equals(value)) return p;
            return ORIGINAL;
        }
    }

    static Map<String,String> apply(List<String> args, Preset requested, int fps, boolean safe) {
        Preset preset = safe ? Preset.ORIGINAL : requested;
        final boolean stock = preset==Preset.ORIGINAL;
        final boolean fast = preset==Preset.PERFORMANCE;
        Map<String,String> flags = new LinkedHashMap<>();
        flags.put("resolution","720p");
        flags.put("video_mode_width","1280");
        flags.put("video_mode_height","720");
        // The speed preset caps scene pixels at the donor's 960x540 extent.
        // The 16:9 presentation surface and LSFG history remain at 1280x720.
        flags.put("gta4_output_height_cap",fast ? "540" : "720");
        flags.put("gta4_native_upscaler","native");
        flags.put("gta4_native_anti_aliasing_unified","true");
        flags.put("gta4_native_anti_aliasing","fxaa");
        flags.put("gta4_native_hdr_mode","off");
        flags.put("gta4_native_hdr_mode_unified","true");
        flags.put("gta4_native_frame_generation","off");
        flags.put("gta4_frame_limit",!safe && fps==60 ? "60" : "30");
        flags.put("gta4_present_mode","vsync");
        flags.put("vulkan_hdr","false");
        flags.put("vulkan_prefer_present_mode_fifo","true");
        flags.put("vulkan_allow_present_mode_mailbox","false");
        flags.put("vulkan_allow_present_mode_immediate","false");
        flags.put("vulkan_allow_present_mode_fifo_relaxed","false");
        flags.put("gta4_native_max_queued_frames","2");
        flags.put("gta4_native_keep_draw_state",Boolean.toString(!safe));
        flags.put("gta4_native_keep_dynamic_viewport_scissor",Boolean.toString(!safe));
        flags.put("gta4_force_highest_lod","false");
        flags.put("gta4_texture_filtering",fast ? "bilinear" : "trilinear");
        flags.put("gta4_anisotropic_filtering","1x");
        flags.put("gta4_draw_distance_scale",preset.distance);
        flags.put("gta4_dynamic_draw_distance","false");
        flags.put("gta4_dynamic_draw_distance_min","0.80");
        for (String group : new String[]{"traffic","parked_car","ped","scenario_ped"})
            flags.put("gta4_"+group+"_density_scale",preset.density);
        flags.put("gta4_shadow_distance_scale","1.0");
        flags.put("gta4_shadow_map_base_size","256");
        flags.put("gta4_shadow_cascade_count","0");
        flags.put("gta4_native_shadow_interval","1");
        flags.put("gta4_reflection_aa",stock ? "original" : "off");
        flags.put("gta4_reflection_capture_distance",fast ? "near" : "original");
        flags.put("gta4_reflection_resolution","original");
        for (String kind : new String[]{"water","environment","mirror"})
            flags.put("gta4_"+kind+"_reflection_resolution","original");
        flags.put("gta4_native_water_reflection_on_demand","true");
        flags.put("gta4_native_water_reflection_interval","1");
        flags.put("gta4_native_environment_reflection_interval",fast ? "2" : "1");
        // There is just one effective step in the native FPS guard. It may slow
        // environment updates under load. Water and shadows stay full rate.
        flags.put("gta4_fps_guard",fast || safe ? "0" : "1");
        flags.put("gta4_streaming_budget_scale","1.5");
        flags.put("gta4_streaming_modern",Boolean.toString(!safe));
        flags.put("gta4_native_batch_texture_uploads",Boolean.toString(!safe));
        flags.put("android_gpu_turbo","false");

        args.removeIf(a -> managed(a,flags));

        for (Map.Entry<String,String> item : flags.entrySet())
            args.add("--"+item.getKey()+"="+item.getValue());
        return flags;
    }
    // The standard Xenos renderer has no title-specific pipeline overrides.
    // Avoid passing obsolete switches inherited from a private 1.0 installation.
    static void forOnDevice(List<String> args) {
        args.removeIf(arg->arg.startsWith("--gpu_plugin=") || arg.equals("--gpu_plugin")
                || arg.startsWith("--gta4_profile_native_detailed_")
                || arg.startsWith("--gta4_fps_guard=") || arg.startsWith("--gta4_native_batch_texture_uploads=")
                || arg.startsWith("--gta4_native_environment_reflection_interval=")
                || arg.startsWith("--gta4_native_keep_draw_state=")
                || arg.startsWith("--gta4_native_keep_dynamic_viewport_scissor=")
                || arg.startsWith("--gta4_native_max_queued_frames=")
                || arg.startsWith("--gta4_native_shadow_interval=")
                || arg.startsWith("--gta4_native_water_reflection_interval=")
                || arg.startsWith("--gta4_native_water_reflection_on_demand="));
        args.add("--gpu_plugin=xenos");
    }
    private static boolean managed(String arg, Map<String,String> flags) {
        if (!arg.startsWith("--")) return false;
        int equals=arg.indexOf('=');
        String key=arg.substring(2,equals<0 ? arg.length() : equals);
        if (key.startsWith("no-")) key=key.substring(3);
        else if (key.startsWith("no")) key=key.substring(2);
        return flags.containsKey(key);
    }
}
