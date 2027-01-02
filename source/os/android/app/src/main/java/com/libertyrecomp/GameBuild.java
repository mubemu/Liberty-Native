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
        LinkedIso.checkAvailable(c,game);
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
    /** One job belongs to one installer request. A background compiler can
     * finish early, but only the install thread can publish a game module. */
    static final class Job implements AutoCloseable {
        private final Context context;
        private final Path home,game,bin,cache;
        private final BuildKit.Stop stop;
        private final ActivityManager memory;
        private final PowerManager power;
        private Path space,work,input;
        private String pair;
        private Thread worker;
        private volatile boolean abort;
        private Throwable failure;
        private File result;
        private boolean completed,existing;

        Job(Context app,File dataRoot,BuildKit.Stop request) {
            context=app;
            home=app.getNoBackupFilesDir().toPath();
            game=GameBuild.game(dataRoot);
            bin=new File(app.getApplicationInfo().nativeLibraryDir).toPath();
            File temporary=app.getCacheDir();
            cache=temporary==null?null:temporary.toPath();
            stop=()->abort||request.cancelled();
            memory=app.getSystemService(ActivityManager.class);
            power=app.getSystemService(PowerManager.class);
        }

        private void workspace()throws IOException {
            BuildKit.active(stop);
            space=folder(home,SPACE);
            work=folder(space,"work");
            BuildKit.discard(work,"input");
            BuildKit.discard(work,"kit");
            BuildKit.discard(work,"tmp");
            check(home.toFile().getUsableSpace()>=(directory(work.resolve("generated"))?768L<<20:1536L<<20),
                  "Free at least 1.5 GiB of internal storage, then resume setup.");
            input=folder(work,"input");
        }

        private void copy(String name,java.nio.ByteBuffer bytes)throws IOException {
            java.nio.ByteBuffer source=bytes.asReadOnlyBuffer();
            check(source.hasRemaining() && source.remaining()<=64L<<20,"Invalid game input.");
            try(java.nio.channels.FileChannel out=java.nio.channels.FileChannel.open(input.resolve(name),
                    StandardOpenOption.WRITE,StandardOpenOption.CREATE_NEW,LinkOption.NOFOLLOW_LINKS)){
                while(source.hasRemaining()){
                    BuildKit.active(stop);
                    check(out.write(source)>0,"Could not save the build inputs.");
                }
            }
        }

        // Called synchronously by nativeInstall after verifying the disc and
        // update. Never retain the direct buffers or pass them to a thread.
        void prepare(java.nio.ByteBuffer base,java.nio.ByteBuffer patch) {
            if(stop.cancelled()||workers(memory,power)<3)return;
            try{
                workspace();
                copy("default.xex",base);
                copy("default.xexp",patch);
                validate();
                try{
                    BuildReceipt.open(home,input);
                    existing=true;
                    status=new Update("Build verified",0,0,false);
                    return;
                }catch(IOException needsBuild){/* The app can compile while the disc copies. */}
            }catch(IOException | SecurityException unavailable){
                // Low space and temporary file failures keep the sequential path.
                return;
            }
            Thread thread=new Thread(()->{
                try{
                    compile();
                    status=new Update("Build ready",0,0,false);
                }catch(Throwable e){
                    failure=e;
                    status=new Update("Build stopped",0,0,false);
                }
            },"LibertyBuild");
            thread.start();
            worker=thread;
        }

        private void validate()throws IOException {
            pair=inputId(input);
            check("".equals(Installer.nativeInstallState(input.toString())),
                  "This build requires the USA retail disc with Title Update 8.");
        }

        private void installedInput()throws IOException{
            status=new Update("Checking game files",0,0,false);
            workspace();
            String original=inputId(game);
            byte[] buffer=new byte[256*1024];
            for(String name:new String[]{"default.xex","default.xexp"}){
                BuildKit.active(stop);
                Path origin=game.resolve(name),dest=input.resolve(name);
                check(regular(origin)&&Files.size(origin)<=64L<<20,"Game files changed during setup.");
                try(InputStream in=Files.newInputStream(origin,LinkOption.NOFOLLOW_LINKS);
                    OutputStream out=Files.newOutputStream(dest,StandardOpenOption.CREATE_NEW)){
                    long size=0;
                    for(int n;(n=in.read(buffer))!=-1;){
                        BuildKit.active(stop);
                        check((size+=n)<=64L<<20,"Game files changed during setup.");
                        out.write(buffer,0,n);
                    }
                }
            }
            validate();
            check(original.equals(pair),"Game files changed during setup.");
        }

        private void compile()throws IOException{
            BuildKit.active(stop);
            AtomicRecord.write(work.resolve("pending"),(MobileProfile.RECIPE+pair).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            BuildCache.restore(cache,work);
            MobileBuilder.Report progress=new MobileBuilder.Report(){
                public boolean cancelled(){return stop.cancelled();}
                public int workers(){return GameBuild.workers(memory,power);}
                public void step(String label,int done,int total){status=new Update(label,done,total,false);}
            };
            result=new MobileBuilder(work,bin,MobileProfile.RECIPE,
                    name->context.getAssets().open(name),progress,MobileBuilder.PROCESS).build();
        }

        // This entry point is reached only after native publication succeeds
        // or when building directly from a verified local installation.
        void complete()throws IOException {
            if(worker!=null){
                try{worker.join();}
                catch(InterruptedException e){
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Setup paused.");
                }
                if(failure instanceof IOException)throw (IOException)failure;
                if(failure!=null)throw new IOException("Compilation stopped. Resume to retry.",failure);
            }else if(!existing){
                installedInput();
                compile();
            }
            BuildKit.active(stop);
            status=new Update("Finishing setup",0,0,true);
            // publish checks the live input before swapping the module. On a
            // verified reinstall, open below checks it against the saved receipt.
            if(!existing)BuildReceipt.publish(home,game,pair,result.toPath());
            BuildReceipt.open(home,game);
            completed=true;
        }

        @Override public void close(){
            abort=true;
            if(worker!=null){
                boolean interrupted=Thread.interrupted();
                while(worker.isAlive()){
                    try{worker.join();}catch(InterruptedException ex){interrupted=true;}
                }
                if(interrupted)Thread.currentThread().interrupt();
            }
            if(work==null)return;
            if(completed){
                if(!existing)BuildCache.keep(cache,work);
                remove(space,"work");
            }else{
                // Keep checked objects and the translation for resume. The APK
                // provides fresh tools and the verified disc provides both inputs.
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
              spare<(2350L<<20)?4:spare<(2800L<<20)?5:spare<(3200L<<20)?6:7;
        if(power!=null){
            int status=power.getCurrentThermalStatus();
            if(status>=PowerManager.THERMAL_STATUS_SEVERE)return 1;
            if(status>=PowerManager.THERMAL_STATUS_MODERATE||power.isPowerSaveMode())n=Math.min(n,3);
        }
        return n;
    }
}
