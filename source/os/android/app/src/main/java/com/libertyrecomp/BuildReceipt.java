package com.libertyrecomp;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.*;

/** Bind an app-built module to the device recipe and the verified executable and update. */
final class BuildReceipt {
    static final String SPACE="liberty-build-1", ACTIVE="active";
    static void check(boolean ok,String detail)throws IOException{
        if(!ok)throw new IOException(detail);
    }
    static boolean regular(Path p){return Files.isRegularFile(p,NOFOLLOW_LINKS);}
    static boolean directory(Path p){return Files.isDirectory(p,NOFOLLOW_LINKS);}
    static Path folder(Path root,String leaf)throws IOException{
        check(directory(root)&&leaf.matches("[.a-zA-Z0-9_-]+")&&!leaf.equals(".")&&!leaf.equals(".."),
              "Invalid setup directory.");
        Path d=root.resolve(leaf);
        if(Files.notExists(d,NOFOLLOW_LINKS))Files.createDirectory(d);
        check(directory(d),"Setup directory unavailable.");
        return d;
    }
    static MessageDigest digest(){
        try{return MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
    static String hex(byte[] b){
        StringBuilder s=new StringBuilder(b.length*2);
        for(byte v:b)s.append(Character.forDigit((v&255)>>>4,16)).append(Character.forDigit(v&15,16));
        return s.toString();
    }
    static String hash(Path p)throws IOException{
        check(regular(p),"Missing "+p.getFileName()+".");
        MessageDigest md=digest();
        byte[] buf=new byte[128*1024];
        try(InputStream in=Files.newInputStream(p,NOFOLLOW_LINKS)){
            for(int n;(n=in.read(buf))!=-1;)md.update(buf,0,n);
        }
        return hex(md.digest());
    }
    static String textHash(String value){return hex(digest().digest(value.getBytes(StandardCharsets.UTF_8)));}
    static String inputId(Path root)throws IOException{
        check(directory(root),"Game folder unavailable.");
        StringBuilder id=new StringBuilder();
        for(String name:new String[]{"default.xex","default.xexp"}){
            Path p=root.resolve(name);
            check(regular(p)&&Files.size(p)>0&&Files.size(p)<=64L<<20,
                  "Install the USA disc and matching Title Update 8 first.");
            id.append(hash(p)).append('\n');
        }
        return textHash(id.toString());
    }
    static String read(Path p,long limit)throws IOException{
        check(regular(p)&&Files.size(p)<=limit,"Incomplete setup record.");
        return new String(Files.readAllBytes(p),StandardCharsets.UTF_8);
    }
    static Path open(Path home,Path game)throws IOException{
        Path folder=home.resolve(SPACE),record=folder.resolve(ACTIVE);
        check(directory(folder),"Build the game first.");
        String[] lines=read(record,512).split("\n",-1);
        check(lines.length==5&&lines[0].equals(MobileProfile.RECIPE)&&lines[1].matches("[a-f0-9]{64}")&&
              lines[2].matches("[a-f0-9]{64}")&&lines[3].matches("[0-9]{1,9}")&&lines[4].isEmpty(),
              "This version needs a fresh build.");
        Path module=folder.resolve(lines[2]+".so");
        check(regular(module)&&Files.size(module)==Long.parseLong(lines[3])&&!module.toFile().canWrite()&&
              lines[2].equals(hash(module))&&lines[1].equals(inputId(game)),
              "The game or its compiled module changed. Rebuild from Game files.");
        MobileLink.validate(module.toFile());
        return module;
    }
    static void publish(Path home,Path game,String pair,Path source)throws IOException{
        Path folder=folder(home,SPACE);
        check(source.equals(folder.resolve("work/libmain.so"))&&regular(source),"Unexpected module path.");
        MobileLink.validate(source.toFile());
        String hash=hash(source);
        check(pair.equals(inputId(game)),"The game files changed during setup. Select your game again.");
        Path file=folder.resolve(hash+".so");
        check(source.toFile().setReadOnly(),"Android could not protect the game module.");
        Files.move(source,file,ATOMIC_MOVE,REPLACE_EXISTING);
        String record=MobileProfile.RECIPE+"\n"+pair+"\n"+hash+"\n"+Files.size(file)+"\n";
        AtomicRecord.write(folder.resolve(ACTIVE),record.getBytes(StandardCharsets.US_ASCII));
        // Keep the last working result until the replacement has been checked and published.
        try(DirectoryStream<Path> old=Files.newDirectoryStream(folder,"*.so")){
            for(Path p:old)if(!file.equals(p)&&p.getFileName().toString().matches("[a-f0-9]{64}\\.so")&&regular(p))
                Files.deleteIfExists(p);
        }catch(IOException ignored){}
    }
    private BuildReceipt(){}
}
