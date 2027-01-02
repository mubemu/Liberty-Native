package com.libertyrecomp;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static com.libertyrecomp.BuildReceipt.*;

/**
 * A single expendable, app-private object cache. Only MobileBuilder can
 * accept a cached object, after checking the translation, source and output.
 * Moving the directory isolates a build from Android's cache eviction.
 */
final class BuildCache {
    private static final String NAME="ln-build-objects";
    private static final long LIMIT=192L<<20;
    private static final String INDEX="translation";

    // This snapshot only contains hashes and canonical unit names. The source
    // and common header stay out of the expendable cache. A complete match can
    // skip translation as well as compilation. Any miss takes the normal path.
    static List<File> verifiedObjects(Path objects,String identity,BuildKit.Stop stop)throws IOException {
        try {
            Path index=objects.resolve(INDEX);
            if(!directory(objects)||!regular(index))return null;
            String text=read(index,128*1024);
            String[] lines=text.split("\\n",-1);
            int count=lines.length-3;
            if(count<4||count>515||!lines[0].equals(identity)||!lines[1].matches("[a-f0-9]{64}")||
                    !lines[lines.length-1].isEmpty())return null;
            String fingerprint=textHash(text);
            List<File> list=new ArrayList<>(count);
            for(int i=0;i<count;i++){
                BuildKit.active(stop);
                String name=i==0?"gta4_init.cpp":i==1?"gta4_register.cpp":
                        i==count-1?"liberty_hooks.cpp":"gta4_recomp."+(i-2)+".cpp";
                String row=lines[i+2];
                if(!row.startsWith(name+" "))return null;
                String source=row.substring(name.length()+1);
                if(!source.matches("[a-f0-9]{64}")||!MobileBuilder.matches(objects,name,source,fingerprint))return null;
                list.add(objects.resolve(name+".o").toFile());
            }
            return list;
        }catch(InterruptedIOException cancelled){throw cancelled;}
        catch(IOException | SecurityException miss){return null;}
    }

    static void restore(Path cache,Path work) {
        if(cache==null || !directory(cache) || !directory(work))return;
        Path saved=cache.resolve(NAME),current=work.resolve("objects");
        try {
            if(directory(saved) && Files.notExists(current,LinkOption.NOFOLLOW_LINKS))
                Files.move(saved,current,StandardCopyOption.ATOMIC_MOVE);
        } catch(IOException | SecurityException ignored) {
            // A new build or an interrupted build can proceed without a cache.
        }
    }

    static void keep(Path cache,Path work) {
        if(cache==null || !directory(cache) || !directory(work))return;
        Path objects=work.resolve("objects");
        if(!directory(objects))return;
        try {
            Path record=work.resolve(INDEX);
            if(regular(record)) {
                String text=read(record,128*1024);
                AtomicRecord.write(objects.resolve(INDEX),text.getBytes(StandardCharsets.UTF_8));
            }
            long bytes=0;
            int count=0;
            try(DirectoryStream<Path> stream=Files.newDirectoryStream(objects)){
                for(Path file:stream) {
                    String name=file.getFileName().toString();
                    if(!regular(file) || (!INDEX.equals(name) && !name.matches("[A-Za-z0-9_.-]+\\.cpp\\.(o|ok)")) ||
                       ++count>1100 || (bytes+=Files.size(file))>LIMIT)return;
                }
            }
            if(count==0 || cache.toFile().getUsableSpace()<(1L<<30))return;
            BuildKit.discard(cache,NAME);
            Files.move(objects,cache.resolve(NAME),StandardCopyOption.ATOMIC_MOVE);
        } catch(IOException | SecurityException ignored) {
            // An optional cache must never invalidate the published build.
        }
    }
    private BuildCache() {}
}
