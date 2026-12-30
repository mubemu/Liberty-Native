package com.libertyrecomp;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.PowerManager;
import java.io.*;
import java.util.*;
import static com.libertyrecomp.OverdriveMath.*;

/** Read-only temperature and memory snapshot. Owned by the display worker. */
final class ThorSensors {
    private final Context context;
    final Map<String,File> zones=new TreeMap<>();
    final Map<String,Double> rawZones=new TreeMap<>();
    final Rolling socHistory=new Rolling(),cpuHistory=new Rolling();
    final ActivityManager.MemoryInfo memory=new ActivityManager.MemoryInfo();
    long time,nextDiscovery;
    int severity=-1,battery=-1;
    double gpu=NA,batteryC=NA,socAvg=NA,cpuAvg=NA;
    private String priorSources="";
    ThorSensors(Context c) { context=c.getApplicationContext(); }
    private static String line(File f) {
        try(BufferedReader r=new BufferedReader(new FileReader(f),128)){
            String s=r.readLine();return s==null?"":s.trim();
        }catch(IOException|SecurityException ex){return "";}
    }
    private void discover() {
        zones.clear();
        File[] dirs=null;
        try {dirs=new File("/sys/class/thermal").listFiles(f->f.getName().startsWith("thermal_zone"));}
        catch(SecurityException ignored){}
        if(dirs==null)return;
        Arrays.sort(dirs);
        Set<String> real=new HashSet<>();
        for(File dir:dirs) {
            String name=line(new File(dir,"type")),key=zone(name);
            if(key.isEmpty())continue;
            File f=new File(dir,"temp");
            try {
                if(!Double.isFinite(millidegrees(line(f))) || !real.add(f.getCanonicalPath()))continue;
            }catch(IOException|SecurityException ignored){continue;}
            zones.putIfAbsent(key,f);
        }
    }
    private static double average(Collection<Double> v){
        double total=0;int n=0;
        for(double d:v)if(Double.isFinite(d)){total+=d;n++;}
        return ratio(total,n);
    }
    private void temperatures(long now) {
        if(now>=nextDiscovery){discover();nextDiscovery=now+60000;}
        rawZones.clear();
        Map<String,List<Double>> cores=new TreeMap<>();
        List<Double> subsystems=new ArrayList<>(),graphics=new ArrayList<>();
        for(Map.Entry<String,File> entry:zones.entrySet()){
            String k=entry.getKey();double t=millidegrees(line(entry.getValue()));
            if(!Double.isFinite(t))continue;
            rawZones.put(k,t);
            if(k.equals("skin"))continue;
            else if(k.startsWith("gpu")){if(!k.equals("gpu"))graphics.add(t);}
            else if(k.startsWith("cpuss"))subsystems.add(t);
            else cores.computeIfAbsent(k.substring(0,4),s->new ArrayList<>()).add(t);
        }
        if(graphics.isEmpty() && rawZones.containsKey("gpu"))graphics.add(rawZones.get("gpu"));
        List<Double> perCore=new ArrayList<>();
        for(String k:cores.keySet()){
            double value=rawZones.containsKey(k)?rawZones.get(k):average(cores.get(k));
            perCore.add(value);
        }
        double cpu=average(perCore.isEmpty()?subsystems:perCore);
        gpu=average(graphics);
        // Equal domain weights. Do not mix aggregate and component zones.
        double soc=(cpu+gpu)/2;
        String sources=rawZones.keySet().toString();
        if(!sources.equals(priorSources)){socHistory.resetWindow();cpuHistory.resetWindow();priorSources=sources;}
        cpuAvg=cpuHistory.add(now,cpu);
        socAvg=socHistory.add(now,soc);
    }
    void sample(long now) {
        if(time>0 && now-time<1000)return;
        time=now;
        try { context.getSystemService(ActivityManager.class).getMemoryInfo(memory); }
        catch(RuntimeException ignored) { memory.totalMem=0; }
        try { severity=context.getSystemService(PowerManager.class).getCurrentThermalStatus(); }
        catch(RuntimeException e) { severity=-1; }
        temperatures(now);
        battery=-1;
        batteryC=NA;
        try {
            Intent b=context.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if(b==null)return;
            int t=b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Integer.MIN_VALUE);
            if(t!=Integer.MIN_VALUE)batteryC=t/10.0;
            int level=b.getIntExtra(BatteryManager.EXTRA_LEVEL,-1);
            int scale=b.getIntExtra(BatteryManager.EXTRA_SCALE,0);
            if(level>=0 && scale>0 && level<=scale)battery=Math.round(100f*level/scale);
        } catch(RuntimeException ignored) {}
    }
    String primary(){return Double.isFinite(socAvg)?"SOC AVG":Double.isFinite(cpuAvg)?"CPU AVG":"SOC AVG";}
    double degrees(){return Double.isFinite(socAvg)?socAvg:cpuAvg;}
    String state(){
        String[] names={"Normal","Light","Moderate","Severe","Critical","Emergency","Shutdown"};
        return severity>=0&&severity<names.length?names[severity]:"—";
    }
}
