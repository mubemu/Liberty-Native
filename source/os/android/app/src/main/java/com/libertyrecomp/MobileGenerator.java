package com.libertyrecomp;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static com.libertyrecomp.BuildReceipt.*;

/** Only reviewed host adjustments travel in the APK. Function bodies come from the local translation. */
final class MobileGenerator {
    private static final String INVALID="The translated game did not match the supported USA disc and update.";
    static void configure(Path work,Path resources)throws IOException{
        for(String name:new String[]{"gta4_manifest.toml","gta4_config.toml"})
            AtomicRecord.write(work.resolve(name),Files.readAllBytes(resources.resolve(name)));
    }
    private static final class Change {
        final int from,to;
        final List<String> replacement=new ArrayList<>();
        Change(String line)throws IOException{
            String[] fields=line.split(" ");
            check(fields.length==3&&fields[1].matches("[0-9]{1,6}")&&fields[2].matches("[0-9]{1,6}"),INVALID);
            from=Integer.parseInt(fields[1]);to=Integer.parseInt(fields[2]);
        }
    }
    private static final class Rule {
        final String name,before,after;
        final List<Change> edits=new ArrayList<>();
        String body;
        Rule(String line)throws IOException{
            String[] fields=line.split(" ");
            check(fields.length==4&&fields[1].matches("sub_[A-F0-9]{8}"),INVALID);
            name=fields[1];before=fields[2];after=fields[3];
        }
        void find(String unit)throws IOException{
            String marker="DEFINE_REX_FUNC("+name+") {";
            int a=unit.indexOf(marker);
            if(a<0)return;
            check(body==null&&unit.indexOf(marker,a+1)<0,INVALID);
            int b=unit.indexOf("\nDEFINE_REX_FUNC(",a+marker.length());
            String source=unit.substring(a,b<0?unit.length():b).trim()+"\n";
            check(before.equals(textHash(source)),INVALID+" Check the translation version for "+name+".");
            List<String> lines=Arrays.asList(source.split("\n"));
            int pos=0;
            StringBuilder result=new StringBuilder();
            for(Change edit:edits){
                check(pos<=edit.from&&edit.from<=edit.to&&edit.to<=lines.size(),INVALID);
                while(pos<edit.from)result.append(lines.get(pos++)).append('\n');
                for(String s:edit.replacement)result.append(s).append('\n');
                pos=edit.to;
            }
            while(pos<lines.size())result.append(lines.get(pos++)).append('\n');
            body=result.toString();
            check(after.equals(textHash(body)),INVALID);
        }
    }
    private static List<Rule> rules(Path file)throws IOException{
        List<Rule> result=new ArrayList<>();
        Rule r=null;Change c=null;
        for(String line:read(file,128*1024).split("\n")){
            if(line.startsWith("## ")){
                r=new Rule(line);result.add(r);c=null;
            }else if(line.startsWith("@@ ")){
                check(r!=null,INVALID);c=new Change(line);r.edits.add(c);
            }else{
                check(c!=null,INVALID);c.replacement.add(line);
            }
        }
        check(result.size()==11,INVALID);
        return result;
    }
    private static String inventory(Path dir,String identity,List<File> inputs,BuildKit.Stop stop)throws IOException{
        StringBuilder data=new StringBuilder(identity).append('\n');
        Path h=dir.resolve("gta4_init.h");
        check(regular(h)&&Files.size(h)>4096&&Files.size(h)<8L<<20,INVALID);
        data.append(hash(h)).append('\n');
        long bytes=0;
        for(File f:inputs){
            BuildKit.active(stop);
            Path file=f.toPath();
            check(regular(file)&&Files.size(file)>0&&Files.size(file)<32L<<20,INVALID);
            bytes+=Files.size(file);check(bytes<=512L<<20,INVALID);
            data.append(f.getName()).append(' ').append(hash(file)).append('\n');
        }
        return data.toString();
    }
    private static List<File> inputs(Path dir)throws IOException{
        check(directory(dir),INVALID);
        List<File> items=new ArrayList<>();
        items.add(dir.resolve("gta4_init.cpp").toFile());
        items.add(dir.resolve("gta4_register.cpp").toFile());
        int count=0;
        try(DirectoryStream<Path> files=Files.newDirectoryStream(dir,"gta4_recomp.*.cpp")){
            for(Path ignored:files){check(++count<=512,INVALID);}
        }
        check(count>0,INVALID);
        for(int i=0;i<count;i++)items.add(dir.resolve("gta4_recomp."+i+".cpp").toFile());
        items.add(dir.resolve("liberty_hooks.cpp").toFile());
        return items;
    }
    static List<File> restore(Path work,String identity,BuildKit.Stop stop)throws IOException{
        Path dir=work.resolve("generated"),index=work.resolve("translation");
        if(!regular(index)||!directory(dir))return null;
        try{
            String old=read(index,128*1024);
            if(!old.startsWith(identity+"\n"))return null;
            List<File> list=inputs(dir);
            return old.equals(inventory(dir,identity,list,stop))?list:null;
        }catch(InterruptedIOException e){throw e;}
        catch(IOException e){return null;}
    }
    static List<File> prepare(Path work,Path assets,String identity,BuildKit.Stop stop)throws IOException{
        Path dir=work.resolve("generated");
        List<File> list=inputs(dir);
        List<Rule> hooks=rules(assets.resolve("changes.txt"));
        for(int i=2;i<list.size()-1;i++){
            BuildKit.active(stop);
            String unit=read(list.get(i).toPath(),32L<<20).replace("\r\n","\n");
            for(Rule r:hooks)r.find(unit);
        }
        StringBuilder out=new StringBuilder("#include \"gta4_init.h\"\n#include \"ln_hooks.h\"\n");
        for(Rule r:hooks){check(r.body!=null,INVALID);out.append(r.body);}
        AtomicRecord.write(dir.resolve("liberty_hooks.cpp"),out.toString().getBytes(StandardCharsets.UTF_8));
        String record=inventory(dir,identity,list,stop);
        AtomicRecord.write(work.resolve("translation"),record.getBytes(StandardCharsets.US_ASCII));
        return list;
    }
    private MobileGenerator(){}
}
