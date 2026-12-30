package com.libertyrecomp;

import android.app.ActivityManager;
import android.content.Context;
import android.os.PowerManager;
import java.io.*;
import java.nio.file.*;
import static com.libertyrecomp.BuildReceipt.*;

/** All tools, intermediate files and executable code live in app-private storage. */
final class GameBuild {
    enum State { MISSING, BUILD, RESUME, READY, LEGACY;
        boolean playable(){return this==READY||this==LEGACY;}
    }
    static Path game(File root){return new File(Installer.installRoot(root),"game").toPath();}
    private static boolean legacy(Context c,Path home,Path game){
        if(!directory(home.resolve(RuntimeStore.FOLDER)))return false;
        try{
            if(!read(game.resolve(".install-manifest"),16384).contains("rpf_layout=preserved-and-extracted"))return false;
            return LocalRuntime.resources(c).isDirectory();
        }catch(IOException invalid){return false;}
    }
    // Runs on the launcher's worker, including on return from the game.
    static State inspect(Context c,File root)throws IOException{
        if(!Installer.load(c))throw new IOException("Unable to load the installer. Check that this is an ARM64 device.");
        if(Installer.installState(root)!=null)return State.MISSING;
        Path home=c.getNoBackupFilesDir().toPath(),game=game(root);
        try{BuildReceipt.open(home,game);return State.READY;}
        catch(IOException missing){
            if(legacy(c,home,game))return State.LEGACY;
            String pair;
            try{pair=inputId(game);}catch(IOException unsupported){return State.MISSING;}
            Path work=home.resolve(SPACE).resolve("work");
            if(directory(work)&&regular(work.resolve("pending"))){
                try{if(read(work.resolve("pending"),512).equals(MobileProfile.RECIPE+pair))return State.RESUME;}
                catch(IOException ignored){}
            }
            return State.BUILD;
        }
    }
    static final class Update {
        final String label;
        final int done,total;
        final boolean finishing;
        Update(String label,int done,int total,boolean finishing){
            this.label=label;this.done=done;this.total=total;this.finishing=finishing;
        }
    }
    static volatile Update status;
    private static void remove(Path parent,String name){
        try{BuildKit.discard(parent,name);}catch(IOException ignored){}
    }
    static void run(Context context,File root,BuildKit.Stop stop)throws IOException{
        status=new Update("Checking game files",0,0,false);
        Path home=context.getNoBackupFilesDir().toPath(),game=game(root);
        Path space=folder(home,SPACE),work=folder(space,"work");
        Path bin=new File(context.getApplicationInfo().nativeLibraryDir).toPath();
        ActivityManager memory=context.getSystemService(ActivityManager.class);
        PowerManager power=context.getSystemService(PowerManager.class);
        boolean complete=false;
        try{
            BuildKit.active(stop);
            String pair=inputId(game);
            BuildKit.discard(work,"input");
            BuildKit.discard(work,"kit");
            BuildKit.discard(work,"tmp");
            check(home.toFile().getUsableSpace()>=(directory(work.resolve("generated"))?768L<<20:1536L<<20),
                  "Free at least 1.5 GiB of internal storage, then resume setup.");
            Path input=folder(work,"input");
            for(String name:new String[]{"default.xex","default.xexp"}){
                BuildKit.active(stop);
                Path origin=game.resolve(name),dest=input.resolve(name);
                check(regular(origin)&&Files.size(origin)<=64L<<20,"Game files changed during setup.");
                try(InputStream in=Files.newInputStream(origin,LinkOption.NOFOLLOW_LINKS);
                    OutputStream out=Files.newOutputStream(dest,StandardOpenOption.CREATE_NEW)){
                    byte[] buf=new byte[128*1024];long size=0;
                    for(int n;(n=in.read(buf))!=-1;){
                        BuildKit.active(stop);
                        check((size+=n)<=64L<<20,"Game files changed during setup.");
                        out.write(buf,0,n);
                    }
                }
            }
            check(pair.equals(inputId(input))&&"".equals(Installer.nativeInstallState(input.toString())),
                  "This build requires the USA retail disc with Title Update 8.");
            AtomicRecord.write(work.resolve("pending"),(MobileProfile.RECIPE+pair).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            MobileBuilder.Report progress=new MobileBuilder.Report(){
                public boolean cancelled(){return stop.cancelled();}
                public int workers(){return GameBuild.workers(memory,power);}
                public void step(String label,int done,int total){status=new Update(label,done,total,false);}
            };
            File result=new MobileBuilder(work,bin,MobileProfile.RECIPE,
                    name->context.getAssets().open(name),progress,MobileBuilder.PROCESS).build();
            status=new Update("Finishing setup",0,0,true);
            BuildKit.active(stop);
            BuildReceipt.publish(home,game,pair,result.toPath());
            BuildReceipt.open(home,game);
            complete=true;
        }finally{
            if(complete)remove(space,"work");
            else{
                // Retain only data needed to resume. The tools come from the signed APK each time.
                for(String folder:new String[]{"input","kit","tmp","logs"})remove(work,folder);
            }
        }
    }
    private GameBuild(){}
    private static int workers(ActivityManager manager,PowerManager power){
        if(manager==null)return 2;
        ActivityManager.MemoryInfo info=new ActivityManager.MemoryInfo();
        manager.getMemoryInfo(info);
        long reserve=Math.max(768L<<20,info.threshold);
        long spare=info.availMem-reserve;
        int n=info.lowMemory||spare<(750L<<20)?1:spare<(1300L<<20)?2:spare<(1900L<<20)?3:
              spare<(2800L<<20)?4:5;
        if(power!=null){
            int status=power.getCurrentThermalStatus();
            if(status>=PowerManager.THERMAL_STATUS_SEVERE)return 1;
            if(status>=PowerManager.THERMAL_STATUS_MODERATE||power.isPowerSaveMode())n=Math.min(n,3);
        }
        return n;
    }
}
