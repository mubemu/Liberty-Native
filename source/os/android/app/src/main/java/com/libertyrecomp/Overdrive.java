package com.libertyrecomp;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.system.Os;
import android.util.Log;
import java.io.File;
import java.util.List;
import org.json.JSONObject;

/** Session arguments are assembled once in the game process, before engines are loaded. */
final class Overdrive {
    static boolean defaultFor(String key) { return "pace".equals(key); }
    static void pack(Intent i,SharedPreferences p) {
        for (String key:new String[]{"radar","overlay","dim"}) i.putExtra(key,p.getBoolean(key,false));
        for (String key:new String[]{"view","hz"}) i.putExtra(key,p.getInt(key,0));
        i.putExtra(GraphicsLaunchPolicy.PRESET,p.getString(GraphicsLaunchPolicy.PRESET,"ORIGINAL"));
    }
    final GraphicsLaunchPolicy.Preset preset;
    final Intent intent;
    final int view,period;
    final boolean radar,overlay;
    boolean safe,adaptive,monitor;
    volatile int target;
    int ceiling,pool=32;
    String driver="Vulkan",driverKey="unverified";
    boolean on(String k){return intent.getBooleanExtra(k,defaultFor(k));}
    private int index(String key,int n) {
        int i=intent.getIntExtra(key,0);
        return i>=0&&i<n?i:0;
    }
    Overdrive(Intent i) {
        intent=i;
        preset=GraphicsLaunchPolicy.Preset.from(i.getStringExtra(GraphicsLaunchPolicy.PRESET));
        view=index("view",3);
        radar=on("radar"); overlay=on("overlay");
        period=new int[]{500,250,1000}[index("hz",3)];
    }
    String name(){return safe?"Safe mode":preset.label;}
    void identify(String status) {
        try {
            JSONObject root=new JSONObject(status);
            org.json.JSONArray devices=root.getJSONArray("devices");
            JSONObject d=devices.getJSONObject(0);
            String origin=DriverFingerprint.safeOrigin(root.optString("loaded_origin"));
            String requested=DriverFingerprint.safeOrigin(root.optString("requested_origin"));
            boolean mapped=root.optBoolean("driver_mapping_confirmed",false);
            String hash=mapped?DriverFingerprint.hex(root.optString("loaded_binary_sha256"),64):"";
            String known=devices.length()==1?DriverFingerprint.known(origin,mapped,hash,d.optInt("driver_id"),
                    d.optString("driver_info")):"";
            // A driver-supplied marketing string is not proof of a mapped ELF.
            String observedName=d.optString("driver_name");
            if(known.isEmpty()&&(MubEmu360.LABEL.equals(observedName)||"TurnipZ 0.5.0".equals(observedName)||"Turnip R6".equals(observedName)))
                observedName="Unverified Vulkan";
            if(observedName.isEmpty())observedName="Vulkan";
            boolean systemFallback="SYSTEM".equals(origin)&&!"SYSTEM".equals(requested)&&!"UNKNOWN".equals(requested);
            driver=!known.isEmpty()?known:systemFallback?"System (fallback)":
                    "SYSTEM".equals(origin)?"System":observedName;
            driverKey="SYSTEM".equals(origin) ? "system" : hash.isEmpty() ? "unverified" : hash;
        }catch(Exception ignored){}
    }
    static void set(List<String> a,String k,Object value) {
        String prefix="--gta4_"+k+"=";
        a.removeIf(s->s.startsWith(prefix));
        a.add(prefix+value);
    }
    private static void env(String k,boolean b){
        try{Os.setenv("OD_"+k,b?"1":"0",true);}catch(Exception e){Log.w("Overdrive",k,e);}
    }
    static int memory(Activity a) {
        try{
            android.app.ActivityManager.MemoryInfo m=new android.app.ActivityManager.MemoryInfo();
            a.getSystemService(android.app.ActivityManager.class).getMemoryInfo(m);
            if(m.lowMemory)return 0;
            return (int)Math.max(0,(m.availMem-m.threshold)>>20);
        }catch(RuntimeException e){return 0;}
    }
    void configure(Activity a,List<String> list) {
        safe=list.contains("--gta4_safe_mode=true")||list.contains("--gta4_safe_mode=1")||list.contains("--gta4_safe_mode");
        int free=memory(a);
        int cap=NativeFrameCap.sane(intent.getIntExtra("cap",NativeFrameCap.FPS30_ID));
        target=NativeFrameCap.launchValue(cap,safe);
        // Avoid retaining a large pool while the game streams dense districts.
        // The existing sampler contracts this budget under Android memory pressure.
        ceiling=64;
        adaptive=!safe && free>=1152;
        pool=adaptive ? OverdriveMath.budget(free,0,false,32,ceiling) : 32;
        monitor=radar||overlay;
        boolean parallel=!safe && free>=1152 && Runtime.getRuntime().availableProcessors()>=6;
        GraphicsLaunchPolicy.apply(list,preset,target,safe);
        // Keep the guard in the engine as a defence for old saves/configs. The
        // launcher itself no longer offers the unsafe half-distance mode.
        set(list,"streaming_half_guard",!safe);
        if (!safe) {
            File base=new File(ThorStorage.primary(a),"LibertyRecomp/shader_cache");
            for(String arg:list)if(arg.startsWith("--cache_root="))base=new File(arg.substring(13));
            try{
                if(base.isAbsolute()&&(base.isDirectory()||base.mkdirs()))
                    Os.setenv("OD_PSO_ROOT",base.getAbsolutePath(),true);
            }catch(Exception e){Log.w("Overdrive","Pipeline recipe path unavailable",e);}
        }
        env("PARALLEL",parallel);
        // Retain recently visited textures a little longer on high-memory
        // devices. The native budget and allocation recovery always take priority.
        env("RETAIN",adaptive && free>=2560);
        env("AHEAD",!safe);
        env("BYPASS",safe);
        env("NO_WARM",safe);
        env("VOLATILE",safe);
        env("ADAPT",adaptive);
    }
}
