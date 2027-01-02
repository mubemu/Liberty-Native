package com.libertyrecomp;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static com.libertyrecomp.BuildReceipt.*;
import static com.libertyrecomp.BuildKit.active;
import static java.nio.file.StandardCopyOption.*;

/** One private build at a time. The same job list is used by the Android and host tests. */
final class MobileBuilder {
    private int count;
    interface Report extends BuildKit.Stop {
        void step(String stage,int count,int total);
        int workers();
    }
    interface Command {
        void run(List<String> command,File work,String name,long timeoutSeconds,BuildKit.Stop stop)throws IOException;
    }
    static final class CommandFailure extends IOException {
        final int status;
        CommandFailure(String job,int status){
            super("Build stopped at "+job+" (code "+status+"). Close other apps and resume.");
            this.status=status;
        }
    }
    static final Command PROCESS=(command,work,name,seconds,stop)->{
        active(stop);
        File log=new File(work,"logs/"+name+".log");
        ProcessBuilder builder=new ProcessBuilder(command).directory(work).redirectErrorStream(true).redirectOutput(log);
        Map<String,String> env=builder.environment();
        env.put("LD_LIBRARY_PATH",new File(command.get(0)).getParent());
        env.put("HOME",work.getAbsolutePath());
        env.put("TMPDIR",new File(work,"tmp").getAbsolutePath());
        env.put("LC_ALL","C");env.put("LANG","C");env.put("TZ","UTC");
        Process child;
        try{child=builder.start();}
        catch(IOException|SecurityException e){
            throw new IOException("Android couldn't start the compiler. Check internal storage and reinstall the full APK if needed.",e);
        }
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);
        try{
            child.getOutputStream().close();
            while(!child.waitFor(250,TimeUnit.MILLISECONDS)){
                active(stop);
                if(System.nanoTime()>=end)throw new IOException("Build step "+name+" timed out. Resume to retry.");
            }
            active(stop);
            if(child.exitValue()!=0)throw new CommandFailure(name,child.exitValue());
        }catch(InterruptedException ex){
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Setup paused.");
        }finally{
            if(child.isAlive()){
                child.destroyForcibly();
                boolean interrupted=Thread.interrupted();
                try{child.waitFor(5,TimeUnit.SECONDS);}
                catch(InterruptedException e){interrupted=true;}
                if(interrupted)Thread.currentThread().interrupt();
            }
        }
    };

    private final Path work,bin;
    private final Report progress;
    private final Command command;
    private final BuildKit.Assets assets;
    private final String recipe;
    private String fingerprint;
    private final AtomicBoolean abort=new AtomicBoolean();
    private final Map<String,Long> times=new LinkedHashMap<>();
    // Keep a CPU available for UI, filesystem and thermal management.
    private static final int MAX_JOBS=7;
    private int running,ceiling=MAX_JOBS;
    MobileBuilder(Path work,Path bin,String recipe,BuildKit.Assets assets,Report report,Command run){
        this.work=work;this.bin=bin;this.assets=assets;this.progress=report;
        this.recipe=recipe;this.command=run;
    }
    private boolean stopped(){return abort.get()||progress.cancelled();}
    private void tick(String stage,int count,int total)throws IOException{
        active(this::stopped);
        progress.step(stage,count,total);
    }
    private static long millis(long start){return TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);}
    private void mark(String stage,long start){times.put(stage,millis(start));}
    Map<String,Long> timings(){return new LinkedHashMap<>(times);}
    private List<String> clang(Path kit){
        List<String> args=new ArrayList<>();
        Collections.addAll(args,bin.resolve("libllvm.so").toString(),"clang");
        for(String s:MobileProfile.FLAGS)
            args.add(s.replace("${KIT}",kit.toString()).replace("${WORK}",work.toString()));
        Path compiler=kit.resolve("compiler");
        Collections.addAll(args,"--sysroot="+compiler.resolve("sysroot"),"-resource-dir",
            compiler.resolve("lib/clang/19").toString(),"-I"+work.resolve("generated"),
            "-I"+compiler.resolve("include"),"-I"+kit.resolve("generator"),
            "-ffile-prefix-map="+kit+"=/kit","-ffile-prefix-map="+work+"=/work",
            "-fdebug-compilation-dir=/liberty");
        return args;
    }
    private static boolean object(Path p)throws IOException{
        if(!regular(p)||Files.size(p)<64||Files.size(p)>(128L<<20))return false;
        byte[] h=new byte[20];
        try(DataInputStream in=new DataInputStream(Files.newInputStream(p))){in.readFully(h);}
        return h[0]==127&&h[1]==69&&h[2]==76&&h[3]==70&&h[4]==2&&h[5]==1
            &&h[16]==1&&h[17]==0&&(h[18]&255)==183&&h[19]==0;
    }
    private static Path objectPath(Path dir,File f){return dir.resolve(f.getName()+".o");}
    private static Path markPath(Path dir,File f){return dir.resolve(f.getName()+".ok");}
    private static String stamp(String fingerprint,String name,String source,Path target)throws IOException{
        return fingerprint+"\n"+name+"\n"+source+"\n"+BuildReceipt.hash(target)+"\n";
    }
    static boolean matches(Path dir,String name,String source,String fingerprint)throws IOException{
        Path receipt=dir.resolve(name+".ok"),target=dir.resolve(name+".o");
        return regular(receipt)&&Files.size(receipt)<=512&&object(target)&&
                stamp(fingerprint,name,source,target).equals(read(receipt,512));
    }
    private boolean reuse(Path dir,File f)throws IOException{
        if(!regular(markPath(dir,f)))return false;
        return matches(dir,f.getName(),BuildReceipt.hash(f.toPath()),fingerprint);
    }
    private synchronized void enter()throws IOException{
        for(;;){
            active(this::stopped);
            if(running<Math.max(1,Math.min(ceiling,progress.workers()))){running++;return;}
            try{wait(400);}catch(InterruptedException e){
                Thread.currentThread().interrupt();throw new InterruptedIOException("Setup paused.");
            }
        }
    }
    private synchronized void leave(){running--;notifyAll();}
    private synchronized boolean reduce(){
        if(ceiling<2)return false;
        ceiling=Math.max(1,Math.min(ceiling-1,running-1));return true;
    }
    private void buildOne(File source,Path objects,List<String> base)throws IOException{
        Path target=objectPath(objects,source),ok=markPath(objects,source);
        Path tmp=objects.resolve(source.getName()+".part");
        List<String> args=new ArrayList<>(base);
        Collections.addAll(args,"-c",source.getAbsolutePath(),"-o",tmp.toString());
        Files.deleteIfExists(ok);
        for(int attempt=0;;attempt++){
            enter();
            try{
                Files.deleteIfExists(tmp);
                command.run(args,work.toFile(),source.getName(),300,this::stopped);
                check(object(tmp),"The compiler returned an incomplete object. Resume to retry.");
                Files.move(tmp,target,ATOMIC_MOVE,REPLACE_EXISTING);
                AtomicRecord.write(ok,stamp(fingerprint,source.getName(),BuildReceipt.hash(source.toPath()),target).getBytes(StandardCharsets.US_ASCII));
                return;
            }catch(CommandFailure err){
                if(attempt!=0||!(err.status==137||err.status==9||err.status==139)||!reduce())throw err;
            }finally{leave();}
        }
    }
    private static IOException failure(Throwable e){
        if(e instanceof IOException)return (IOException)e;
        return new IOException("An Android compiler worker stopped. Resume to try again.",e);
    }
    private void compile(Path kit,Path dir,Path objects,List<File> inputs)throws IOException{
        List<File> todo=new ArrayList<>();
        for(File source:inputs){
            active(this::stopped);
            if(!reuse(objects,source))todo.add(source);
        }
        times.put("reused",(long)(inputs.size()-todo.size()));
        if(todo.isEmpty()){tick("Compiling",count,count);return;}
        todo.sort(Comparator.comparingLong(File::length).reversed());
        List<String> base=clang(kit);
        Path header=work.resolve("common.pch");
        Files.deleteIfExists(header);
        tick("Preparing shared headers",count-todo.size(),count);
        long start=System.nanoTime();
        List<String> pch=new ArrayList<>(base);
        Collections.addAll(pch,MobileProfile.PCH_FLAGS);
        Collections.addAll(pch,"-x","c++-header",dir.resolve("gta4_init.h").toString(),"-o",header.toString());
        command.run(pch,work.toFile(),"header",240,this::stopped);
        check(regular(header)&&Files.size(header)>1024,"The compiler could not prepare its headers.");
        mark("headerMs",start);
        Collections.addAll(base,"-include-pch",header.toString());
        start=System.nanoTime();
        int max=Math.max(1,Math.min(MAX_JOBS,Runtime.getRuntime().availableProcessors()-1));
        ExecutorService pool=Executors.newFixedThreadPool(max);
        CompletionService<File> completed=new ExecutorCompletionService<>(pool);
        boolean success=false;
        try{
            tick("Compiling",count-todo.size(),count);
            for(File f:todo)completed.submit(()->{buildOne(f,objects,base);return f;});
            for(int n=1;n<=todo.size();n++){
                try{completed.take().get();}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException("Setup paused.");}
                catch(ExecutionException e){throw failure(e.getCause());}
                tick("Compiling",count-todo.size()+n,count);
            }
            success=true;
        }finally{
            if(!success)abort.set(true);
            pool.shutdownNow();
            boolean interrupted=Thread.interrupted();
            while(!pool.isTerminated()){
                try{pool.awaitTermination(1,TimeUnit.SECONDS);}
                catch(InterruptedException e){interrupted=true;}
            }
            if(interrupted)Thread.currentThread().interrupt();
            Files.deleteIfExists(header);
        }
        mark("objectsMs",start);
    }
    File build()throws IOException{
        long begin=System.nanoTime(),start=begin;
        tick("Preparing the compiler",0,0);
        BuildKit.discard(work,"tmp");
        folder(work,"tmp");folder(work,"logs");
        Path kit=BuildKit.load(work,bin,assets,this::stopped);
        mark("kitMs",start);
        start=System.nanoTime();
        File root=work.toFile(),resources=kit.toFile();
        Path dir=work.resolve("generated"),objects=folder(work,"objects");
        String identity=recipe+"-"+BuildReceipt.inputId(work.resolve("input"));
        tick("Checking saved objects",0,0);
        List<File> files=BuildCache.verifiedObjects(objects,identity,this::stopped);
        if(files==null){
            List<File> inputs=MobileGenerator.restore(work,identity,this::stopped);
            if(inputs==null){
                tick("Translating game code",0,0);
                BuildKit.discard(work,"generated");
                Files.deleteIfExists(work.resolve("translation"));
                MobileGenerator.configure(work,kit.resolve("generator"));
                command.run(Collections.singletonList(bin.resolve("libln_translate.so").toString()),
                        root,"translate",1800,this::stopped);
                tick("Checking the translation",0,0);
                inputs=MobileGenerator.prepare(work,kit.resolve("generator"),identity,this::stopped);
            }else times.put("reusedTranslation",1L);
            mark("translationMs",start);
            // Bind every reusable object to this precise translation and common header.
            fingerprint=BuildReceipt.hash(work.resolve("translation"));
            count=inputs.size();
            compile(kit,dir,objects,inputs);
            files=new ArrayList<>();
            for(File f:inputs)files.add(objectPath(objects,f).toFile());
        }else{
            count=files.size();
            times.put("reusedTranslation",1L);
            times.put("reused",(long)count);
            mark("cacheMs",start);
        }
        tick("Linking the game",count,count);
        start=System.nanoTime();
        File output=work.resolve("libmain.so").toFile();
        Files.deleteIfExists(output.toPath());
        List<String> link=MobileLink.arguments(resources,root,bin.toFile(),files,output);
        command.run(link,root,"link",240,this::stopped);
        MobileLink.validate(output);
        mark("linkMs",start);mark("compilerMs",begin);
        return output;
    }
}
