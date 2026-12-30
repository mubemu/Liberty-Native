package com.libertyrecomp;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONException;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;

/** Runtime imports stay local. The only trust list comes from this signed APK. */
final class LocalRuntime {
    private static Path ready,module;
    private static boolean common;

    private static RuntimeStore store(Context c) throws IOException {
        byte[] buffer = new byte[8192];
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        try (InputStream in=c.getAssets().open("runtime.json")) {
            for (int len; (len=in.read(buffer))!=-1;) data.write(buffer,0,len);
        }
        try {
            JSONObject p=new JSONObject(new String(data.toByteArray(),StandardCharsets.UTF_8));
            if (p.getInt("version")!=1) throw new IOException("Unsupported runtime manifest.");
            List<Map<String,String>> sets=new ArrayList<>();
            JSONArray pins=p.getJSONArray("modules");
            for (int i=0;i<pins.length();i++) {
                JSONObject row=pins.getJSONObject(i);
                Map<String,String> set=new HashMap<>();
                for (String name:RuntimeStore.MODULES) set.put(name,row.getString(name));
                sets.add(set);
            }
            return new RuntimeStore(sets,p.getInt("count"),p.getLong("bytes"),p.getString("tree"));
        } catch (JSONException ex) { throw new IOException("Runtime manifest unavailable.",ex); }
    }

    static synchronized File prepare(Context c,File root)throws IOException {
        Path home=c.getNoBackupFilesDir().toPath(),game=GameBuild.game(root);
        module=null;
        try{
            Path result=BuildReceipt.open(home,game);
            File resources=BuildReceipt.folder(home,"resources-11").toFile();
            module=result;
            return resources;
        }catch(IOException unavailable){
            if(!BuildReceipt.directory(home.resolve(RuntimeStore.FOLDER)) ||
               !BuildReceipt.read(game.resolve(".install-manifest"),16384).contains("rpf_layout=preserved-and-extracted"))
                throw unavailable;
            return resources(c);
        }
    }
    static synchronized boolean onDevice(){return module!=null;}

    static synchronized File resources(Context c) throws IOException {
        if (ready==null) ready=store(c).open(c.getNoBackupFilesDir().toPath());
        return ready.resolve("Resources").toFile();
    }

    static synchronized boolean verified() { return ready!=null||module!=null; }

    static synchronized String library(String file) {
        if(module!=null && file.equals("libmain.so"))return module.toString();
        if (ready==null || !RuntimeStore.MODULES.contains(file))
            throw new UnsatisfiedLinkError("Open Game files and build the game first.");
        return ready.resolve("native").resolve(file).toString();
    }

    static synchronized void load(String name) {
        if (!common) {
            System.loadLibrary("c++_shared");
            if(module!=null){
                System.loadLibrary("SDL3");
                System.loadLibrary("rexruntime");
            }else{
                System.load(library("libSDL3.so"));
                System.load(library("librexruntime.so"));
            }
            common=true;
        }
        System.load(library(name));
    }
}
