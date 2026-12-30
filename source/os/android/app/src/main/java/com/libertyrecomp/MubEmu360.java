package com.libertyrecomp;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Liberty's private copy of the unmodified Lollipop Native 1.0.0 driver. */
final class MubEmu360 {
    private MubEmu360() {}
    static final String ASSET = "drivers/MubEmu-Turnip-360.zip";
    static final String LABEL = "MubEmu Turnip 360";
    static final String LIBRARY = "libvulkan_freedreno.so";
    static final String ARCHIVE_SHA = "7e9bc50b75dfe6f68b1cd6b9b8e5f93dc4e57a50668c06308fbfe4ef647abdb4";
    private static final int ZIP_LENGTH = 2_800_763;
    private static final int ELF_LENGTH = 13_940_856;
    private static final String SLOT = "ln-mesa-" + DriverFingerprint.MUBEMU_360.substring(0, 16);

    interface Source { InputStream open() throws IOException; }

    // Require positive GPU evidence. A board name alone cannot identify the GPU.
    static boolean supported(int api, long page, boolean arm64, boolean kgsl, String renderer) {
        return api>=31 && page==4096 && arm64 && kgsl && isAdreno740(renderer);
    }
    static boolean isAdreno740(String renderer) {
        return renderer != null && renderer.trim().toLowerCase(Locale.ROOT)
                    .matches("^adreno\\s*(?:\\(tm\\)\\s*)?740(?:v\\d+)?(?:\\b.*)?$");
    }

    static synchronized File prepare(Path root, Source asset) throws IOException {
        Path dir = root.resolve(SLOT);
        Files.createDirectories(dir);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("The built-in driver folder is unavailable.");
        Path lib = dir.resolve(LIBRARY);
        if (Files.isSymbolicLink(lib)) throw new IOException("Unexpected driver file link.");
        if (verified(lib)) return dir.toFile();

        byte[] data = new byte[ZIP_LENGTH];
        try (DataInputStream in = new DataInputStream(asset.open())) {
            in.readFully(data);
            if (in.read() != -1 || !ARCHIVE_SHA.equals(hex(sha256().digest(data))))
                throw new IOException("The built-in driver archive is damaged.");
        }
        Path temp = Files.createTempFile(dir, ".publish-", ".tmp");
        try {
            Set<String> remaining = new HashSet<>();
            java.util.Collections.addAll(remaining, LIBRARY, "meta.json", "README.txt", "LICENSES.txt");
            try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data))) {
                byte[] buffer = new byte[64 * 1024];
                for (ZipEntry e; (e=zip.getNextEntry())!=null; zip.closeEntry()) {
                    if (e.isDirectory() || !remaining.remove(e.getName()))
                        throw new IOException("Unexpected built-in driver entry.");
                    if (!LIBRARY.equals(e.getName())) continue;
                    int count = 0;
                    try (OutputStream out = Files.newOutputStream(temp)) {
                        for (int n; (n=zip.read(buffer))!=-1;) {
                            if (n==0 || (count+=n)>ELF_LENGTH) throw new IOException("Invalid driver length.");
                            out.write(buffer,0,n);
                        }
                    }
                }
            }
            if (!remaining.isEmpty() || !temp.toFile().setReadOnly() || !verified(temp))
                throw new IOException("Built-in driver verification failed.");
            Files.move(temp, lib, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return dir.toFile();
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static boolean verified(Path path) throws IOException {
        if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) || Files.size(path)!=ELF_LENGTH
                || path.toFile().canWrite()) return false;
        MessageDigest md=sha256();
        try (InputStream in = Files.newInputStream(path)) {
            byte[] buf = new byte[65536];
            for (int n; (n=in.read(buf))!=-1;) {
                if (n==0) return false;
                md.update(buf,0,n);
            }
        }
        if (!DriverFingerprint.MUBEMU_360.equals(hex(md.digest()))) return false;
        DriverElf.check(path.toFile(), 4096);
        return true;
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }
    private static String hex(byte[] digest) {
        StringBuilder s = new StringBuilder(digest.length*2);
        for (byte b : digest) s.append(Character.forDigit((b>>4)&15,16)).append(Character.forDigit(b&15,16));
        return s.toString();
    }
}
