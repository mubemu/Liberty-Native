package com.libertyrecomp;

import java.io.*;
import java.nio.file.*;
import java.util.Enumeration;
import java.util.zip.*;
import static com.libertyrecomp.BuildReceipt.*;

/** A multi-region update ZIP is a container only. Never extract names from it. */
final class TitleUpdate {
    static final long LIMIT=64L<<20;
    static final String MEDIA="6AC07221";
    private static final String PACKAGE="b5d5ae820a7461db10048e44d6723fd4e4566b042932bedf60db2855bee95be4";
    private static final String PATCH="480aee5e2b42707791e7571bb8407c5bb3f6c7534f07f9beb426db4cfc648fd3";
    private static final String WRONG="Choose Title Update 8 for Media ID "+MEDIA+" or the ZIP containing it.";

    static void prepare(Path file,boolean archive,boolean patch,BuildKit.Stop stop)throws IOException{
        BuildKit.active(stop);
        check(regular(file)&&Files.size(file)>0&&Files.size(file)<=LIMIT,WRONG);
        if(!archive){
            check((patch?PATCH:PACKAGE).equals(hash(file)),WRONG);
            return;
        }
        byte[] candidate=new byte[3715072];
        boolean found=false;
        try(ZipFile zip=new ZipFile(file.toFile())){
            check(zip.size()>0&&zip.size()<=256,WRONG);
            Enumeration<? extends ZipEntry> records=zip.entries();
            int tried=0;
            while(records.hasMoreElements()){
                BuildKit.active(stop);
                ZipEntry e=records.nextElement();
                if(e.isDirectory()||e.getSize()!=candidate.length)continue;
                check(++tried<=16,WRONG);
                try(InputStream in=zip.getInputStream(e)){
                    int pos=0;
                    while(pos<candidate.length){
                        BuildKit.active(stop);
                        int n=in.read(candidate,pos,Math.min(131072,candidate.length-pos));
                        check(n>0,WRONG);
                        pos+=n;
                    }
                    check(in.read()==-1,WRONG);
                }
                if(PACKAGE.equals(hex(digest().digest(candidate)))){found=true;break;}
            }
        }catch(ZipException invalid){throw new IOException(WRONG,invalid);}
        check(found,WRONG);
        BuildKit.active(stop);
        AtomicRecord.write(file,candidate);
    }
    private TitleUpdate(){}
}
