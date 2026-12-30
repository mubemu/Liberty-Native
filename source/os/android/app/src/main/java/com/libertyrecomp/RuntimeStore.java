package com.libertyrecomp;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Only the versioned local runtime, its six libraries and a verified support tree. */
final class RuntimeStore {
    static final List<String> MODULES = Collections.unmodifiableList(Arrays.asList(
            "libSDL3.so", "libliberty_install.so", "libmain.so", "librexgpu-gta4-native.so",
            "librexgpu-xenos.so", "librexruntime.so"));
    private static final String LIB = "native/", DATA = "Resources/";
    static final String FOLDER = "runtime-1";
    private final List<Map<String,String>> approved;
    private final int count;
    private final long bytes;
    private final String tree;

    RuntimeStore(List<Map<String,String>> approved, int count, long bytes, String tree) throws IOException {
        this.approved = new ArrayList<>();
        for (Map<String,String> set : approved) {
            if (set.size()!=MODULES.size() || !set.keySet().containsAll(MODULES)) throw invalid();
            this.approved.add(new HashMap<>(set));
        }
        if (approved.isEmpty() || count<=0 || bytes<=0 || tree.length()!=64) throw invalid();
        this.count=count;
        this.bytes=bytes;
        this.tree=tree;
    }
    private static IOException invalid() {
        return new IOException("Existing runtime is incomplete. Build from your game files.");
    }
    private static MessageDigest sha() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }
    private static String hex(byte[] data) {
        final char[] digits="0123456789abcdef".toCharArray();
        StringBuilder s=new StringBuilder(data.length*2);
        for (byte b:data) s.append(digits[(b&255)>>>4]).append(digits[b&15]);
        return s.toString();
    }
    private static String digest(Path path) throws IOException {
        MessageDigest h=sha();
        byte[] block=new byte[65536];
        try (InputStream in=Files.newInputStream(path)) {
            for (int n; (n=in.read(block))!=-1;) h.update(block,0,n);
        }
        return hex(h.digest());
    }
    private static boolean safe(String name) {
        if (name.length()>160 || name.contains("\\") || name.indexOf('\0')>=0) return false;
        if (name.startsWith(LIB)) return MODULES.contains(name.substring(LIB.length()));
        if (!name.startsWith(DATA) || !name.matches("[A-Za-z0-9/._ +()@-]+")) return false;
        String[] parts=name.split("/",-1);
        if (parts.length>8) return false;
        for (String part:parts)
            if (part.isEmpty() || part.equals(".") || part.equals("..")) return false;
        return parts.length>1;
    }
    private static void remove(Path root) throws IOException {
        if (Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS)) {
            try (DirectoryStream<Path> stream=Files.newDirectoryStream(root)) {
                for (Path f:stream) remove(f);
            }
        }
        Files.deleteIfExists(root);
    }
    private void collect(Path root, Path folder, Map<String,String> files, long[] seen) throws IOException {
        if (!Files.isDirectory(folder,LinkOption.NOFOLLOW_LINKS)) throw invalid();
        try (DirectoryStream<Path> entries=Files.newDirectoryStream(folder)) {
            for (Path f:entries) {
                String name=root.relativize(f).toString().replace(File.separatorChar,'/');
                if (name.length()>160 || root.relativize(f).getNameCount()>8) throw invalid();
                if (Files.isDirectory(f,LinkOption.NOFOLLOW_LINKS)) {
                    if (!(name.equals("native") || name.equals("Resources") || name.startsWith(DATA))) throw invalid();
                    collect(root,f,files,seen);
                } else {
                    if (!safe(name) || !Files.isRegularFile(f,LinkOption.NOFOLLOW_LINKS) ||
                            Files.size(f)>(name.startsWith(LIB)?96L<<20:2L<<20) ||
                            files.size()>=count+MODULES.size()) throw invalid();
                    if (name.startsWith(DATA) && (seen[0]+=Files.size(f))>bytes) throw invalid();
                    files.put(name,digest(f));
                }
            }
        }
    }
    void verify(Path root) throws IOException {
        TreeMap<String,String> files=new TreeMap<>();
        long[] seen={0};
        collect(root,root,files,seen);
        if (files.size()!=count+MODULES.size() || seen[0]!=bytes) throw invalid();
        Map<String,String> code=new HashMap<>();
        for (String name:MODULES) code.put(name,files.remove(LIB+name));
        // All six must come from one reviewed build, even if individual files are valid.
        if (!approved.contains(code)) throw new IOException("These runtime files do not match this version of Liberty Native.");
        MessageDigest hash=sha();
        for (Map.Entry<String,String> e:files.entrySet()) {
            if (!e.getKey().startsWith(DATA)) throw invalid();
            hash.update(("assets/"+e.getKey()+" "+e.getValue()+"\n").getBytes(StandardCharsets.US_ASCII));
        }
        if (!tree.equals(hex(hash.digest()))) throw invalid();
    }

    // The caller serializes access. No file from the picker is ever loaded in place.
    Path open(Path parent) throws IOException {
        Path target=parent.resolve(FOLDER);
        Path prior=parent.resolve(FOLDER+".previous");
        if (!Files.exists(target) && Files.isDirectory(prior,LinkOption.NOFOLLOW_LINKS))
            Files.move(prior,target,StandardCopyOption.ATOMIC_MOVE);
        remove(parent.resolve(FOLDER+".incoming"));
        remove(parent.resolve(FOLDER+".zip.part"));
        if (!Files.isDirectory(target,LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Build the game from Game files first.");
        verify(target);
        remove(prior);
        return target;
    }
}
