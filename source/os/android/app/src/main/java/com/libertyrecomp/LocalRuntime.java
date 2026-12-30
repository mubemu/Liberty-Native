package com.libertyrecomp;

import android.content.Context;
import android.net.Uri;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONException;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;

/** Runtime imports stay local. The only trust list comes from this signed APK. */
final class LocalRuntime {
    private static Path ready;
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

    static synchronized void install(Context c,Uri file) throws IOException {
        if (ready!=null) throw new IOException("The runtime is already loaded.");
        if (file==null || !"content".equals(file.getScheme())) throw new IOException("Select one local runtime ZIP.");
        try (InputStream in=c.getContentResolver().openInputStream(file)) {
            if (in==null) throw new IOException("Android could not open this file.");
            store(c).install(c.getNoBackupFilesDir().toPath(),in);
        }
    }

    static synchronized File resources(Context c) throws IOException {
        if (ready==null) ready=store(c).open(c.getNoBackupFilesDir().toPath());
        return ready.resolve("Resources").toFile();
    }

    static synchronized boolean verified() { return ready!=null; }

    static synchronized String library(String file) {
        if (ready==null || !RuntimeStore.MODULES.contains(file))
            throw new UnsatisfiedLinkError("Open Files and import your runtime first.");
        return ready.resolve("native").resolve(file).toString();
    }

    static synchronized void load(String name) {
        if (!common) {
            System.loadLibrary("c++_shared");
            System.load(library("libSDL3.so"));
            System.load(library("librexruntime.so"));
            common=true;
        }
        System.load(library(name));
    }
}
