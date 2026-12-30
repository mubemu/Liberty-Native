package com.libertyrecomp;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Data-only importer. Never map the file as executable or resolve DLL exports. */
final class LsfgStore {
    static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int FIRST = 303, LAST = 400;
    // SHA-256 over the ordered tuples LE32(id), LE32(size), module bytes.
    // An exact shader profile, independent of the Windows executable sections.
    private static final String PROFILE =
            "2e1dc2220c60b06643d19af53f92c9aa4f1e7cc8c96b04ea03172aba2954c2b3";
    private final Path file;

    LsfgStore(Path noBackupDirectory) {
        file = noBackupDirectory.resolve("lsfg").resolve("Lossless.dll");
    }

    boolean exists() { return Files.isRegularFile(file); }
    void verify() throws IOException { inspect(file); }
    void remove() throws IOException {
        Files.deleteIfExists(file);
        Files.deleteIfExists(file.resolveSibling("synthesis.spv"));
        Files.deleteIfExists(staging());
        Files.deleteIfExists(file.resolveSibling("lsfg-write.part"));
        try (var entries=Files.newDirectoryStream(file.getParent(),"Lossless.dll.thor2x.cache*")) {
            for (Path p:entries) if (Files.isRegularFile(p,java.nio.file.LinkOption.NOFOLLOW_LINKS))
                Files.deleteIfExists(p);
        }
    }
    private Path staging() { return file.resolveSibling("candidate.part"); }

    // All calls run on a single worker in the launcher process. A process death
    // before rename leaves only the old selection and a disposable partial file.
    void install(InputStream stream) throws IOException {
        if (stream == null) throw new IOException("The document could not be opened.");
        Files.createDirectories(file.getParent());
        Path tmp = staging();
        try {
            try (FileOutputStream out = new FileOutputStream(tmp.toFile())) {
                byte[] block = new byte[65536];
                int total = 0;
                for (int n; (n = stream.read(block)) != -1; ) {
                    if (n <= 0 || n > MAX_BYTES - total)
                        throw new IOException("Empty read or file larger than 16 MiB.");
                    out.write(block, 0, n);
                    total += n;
                }
                out.getFD().sync();
            }
            inspect(tmp);
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    static final class Invalid extends IOException {
        private static final long serialVersionUID = 1L;
        Invalid(String message) { super(message); }
    }

    private static void check(boolean ok) throws Invalid {
        if (!ok) throw new Invalid("Invalid x64 DLL or damaged shader resources.");
    }

    private static void range(int start, int count, int limit) throws Invalid {
        check(start >= 0 && count >= 0 && start <= limit - count);
    }

    private static int word(ByteBuffer b, int pos) { return b.getShort(pos) & 65535; }

    // Returns an offset relative to the resource directory, never a file offset.
    private static int find(ByteBuffer r, int pos, int id, boolean directory) throws Invalid {
        range(pos, 16, r.limit());
        int names = word(r, pos + 12), ids = word(r, pos + 14);
        check((pos & 3) == 0 && names + ids <= 4096);
        range(pos + 16, (names + ids) * 8, r.limit());
        int result = -1;
        for (int j = 0; j < names + ids; ++j) {
            int entry = pos + 16 + j * 8, key = r.getInt(entry);
            check(j < names ? key < 0 : key >= 0 && key <= 65535);
            if (key != id) continue;
            int pointer = r.getInt(entry + 4);
            check(result < 0 && (pointer < 0) == directory);
            result = pointer & Integer.MAX_VALUE;
            check((result & 3) == 0 && result >= pos + 16 + (names + ids) * 8);
        }
        if (result < 0) throw new Invalid("Required LSFG resources missing. Check your DLL version.");
        return result;
    }

    private static void compute(ByteBuffer r, int at, int size) throws Invalid {
        range(at, size, r.limit());
        check(size >= 20 && size <= 1024 * 1024 && ((at | size) & 3) == 0);
        int bound = r.getInt(at + 12);
        check(r.getInt(at) == 0x07230203 && r.getInt(at + 4) == 0x10000
                && bound > 1 && bound <= 1048576 && r.getInt(at + 16) == 0);
        int main = 0, group = 0;
        for (int p = at + 20; p < at + size; ) {
            int op = r.getInt(p), bytes = (op >>> 16) * 4;
            check(bytes != 0 && bytes <= at + size - p);
            if ((op & 65535) == 15) { // OpEntryPoint GLCompute main
                check(bytes >= 20 && main == 0 && r.getInt(p + 4) == 5
                        && r.getInt(p + 12) == 0x6e69616d && r.getInt(p + 16) == 0);
                main = r.getInt(p + 8);
                check(main > 0 && main < bound);
            } else if ((op & 65535) == 16) { // OpExecutionMode LocalSize
                check(bytes == 24 && group == 0 && r.getInt(p + 8) == 17);
                group = r.getInt(p + 4);
                int width = r.getInt(p + 12);
                check((width == 8 || width == 16 || width == 32)
                        && r.getInt(p + 16) == width && r.getInt(p + 20) == 1);
            }
            p += bytes;
        }
        check(main != 0 && main == group);
    }

    Path prepare() throws IOException {
        if (!Files.isRegularFile(file,java.nio.file.LinkOption.NOFOLLOW_LINKS))
            throw new Invalid("Missing private LSFG resource.");
        verify();
        // Lollipop reads the entire verified shader set as data. Never execute
        // the Windows library or rebuild the obsolete synthesis-only cache.
        return file;
    }
    static void inspect(Path file) throws IOException {
        long length = Files.size(file);
        check(length >= 256 && length <= MAX_BYTES);
        byte[] data = new byte[(int) length];
        try (java.io.DataInputStream in = new java.io.DataInputStream(Files.newInputStream(file))) {
            in.readFully(data);
            check(in.read() == -1);
        }
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int pe = b.getInt(60);
        check(word(b, 0) == 0x5a4d && pe >= 64);
        range(pe, 24, data.length);
        check(b.getInt(pe) == 0x4550 && word(b, pe + 4) == 0x8664
                && (word(b, pe + 22) & 0x2002) == 0x2002);
        int sections = word(b, pe + 6), optional = word(b, pe + 20), opt = pe + 24;
        range(opt, optional, data.length);
        check(sections >= 1 && sections <= 96 && optional >= 136 && word(b, opt) == 0x20b
                && b.getInt(opt + 108) >= 3);
        int rva = b.getInt(opt + 128), size = b.getInt(opt + 132);
        check(rva > 0 && size >= 16);
        int table = opt + optional, base = -1;
        range(table, sections * 40, data.length);
        for (int i = 0; i < sections; ++i) {
            int p = table + 40 * i, va = b.getInt(p + 12), raw = b.getInt(p + 20);
            int virtSize = b.getInt(p + 8), fileSize = b.getInt(p + 16);
            range(raw, fileSize, data.length);
            check(va >= 0 && virtSize >= 0 && (fileSize == 0 || raw >= table + sections * 40));
            if (rva < va || rva - va >= virtSize) continue;
            range(rva - va, size, Math.min(virtSize, fileSize));
            check(base < 0);
            base = raw + rva - va;
        }
        check(base >= 0);
        b.position(base).limit(base + size);
        ByteBuffer r = b.slice().order(ByteOrder.LITTLE_ENDIAN);
        int type = find(r, 0, 10, true); // RT_RCDATA
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
        ByteBuffer prefix = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        int end = 0;
        for (int id = FIRST; id <= LAST; ++id) {
            int entry = find(r, find(r, type, id, true), 1033, false);
            range(entry, 16, size);
            int address = r.getInt(entry), bytes = r.getInt(entry + 4);
            check(address >= rva && address - rva >= end);
            int at = address - rva;
            compute(r, at, bytes);
            end = at + bytes;
            prefix.putInt(0, id).putInt(4, bytes);
            digest.update(prefix.array());
            digest.update(data, base + at, bytes);
        }
        byte[] sum = digest.digest();
        for (int i = 0; i < sum.length; ++i) {
            if ((sum[i] & 255) != Integer.parseInt(PROFILE.substring(i * 2, i * 2 + 2), 16))
                throw new Invalid("Unrecognized LSFG shader set. Check your DLL version.");
        }
    }
}
