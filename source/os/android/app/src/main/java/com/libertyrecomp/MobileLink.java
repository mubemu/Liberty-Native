package com.libertyrecomp;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.TRUNCATE_EXISTING;
import static java.nio.file.StandardOpenOption.WRITE;

/** Final ARM64 link for the app's own private build. No Android or native loading dependency. */
final class MobileLink {
    private MobileLink() {}
    private static final String TITLE = "libmain.so";
    private static final String SERVICES = "14fd1573b1c512f15b7b0d8c9a361b1abc1d5a0da44ed5c9e93ddb161cc27cdc";
    private static void check(boolean ok, String reason) throws IOException {
        if (!ok) throw new IOException(reason);
    }
    private static String sha(String input) {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte b : digest.digest(input.getBytes(StandardCharsets.UTF_8))) {
            hex.append(Character.forDigit((b & 255) >>> 4, 16)).append(Character.forDigit(b & 15, 16));
        }
        return hex.toString();
    }
    private static Path file(Path root, String name) throws IOException {
        Path path = root.resolve(name);
        check(Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) > 0,
                "Missing build input " + path.getFileName() + ".");
        return path;
    }
    /** Return an argv vector for ProcessBuilder. Every path is supplied as a separate argument. */
    static List<String> arguments(File kit, File workspace, File nativeDir,
                                  List<File> objects, File output) throws IOException {
        Path dir = workspace.toPath().toAbsolutePath().normalize();
        Path dest = output.toPath().toAbsolutePath().normalize();
        Path nativeRoot = nativeDir.toPath().toAbsolutePath().normalize();
        Path tools = kit.toPath().toAbsolutePath().normalize();
        Path bridge = tools.resolve("link");
        Path sdk = tools.resolve("compiler/sysroot");
        Path crt = sdk.resolve("usr/lib/aarch64-linux-android/29");
        Path rt = tools.resolve("compiler/lib/clang/19/lib/linux");
        check(dest.startsWith(dir) && !Files.exists(dest, NOFOLLOW_LINKS),
                "Choose a fresh private build output.");
        check(objects.size() >= 4 && objects.size() <= 515, "The mobile compile is incomplete.");
        TreeMap<String, Path> units = new TreeMap<>();
        for (File item : objects) {
            Path obj = item.toPath().toAbsolutePath().normalize();
            check(obj.startsWith(dir) && Files.isRegularFile(obj, NOFOLLOW_LINKS) && Files.size(obj) > 0
                    && units.put(item.getName(), obj) == null, "Invalid compiled unit.");
        }
        check(units.containsKey("gta4_init.cpp.o") && units.containsKey("gta4_register.cpp.o")
                && units.containsKey("liberty_hooks.cpp.o"), "A startup or hook object is missing.");
        for (int index = 0; index < units.size()-3; index++) {
            check(units.containsKey("gta4_recomp." + index + ".cpp.o"), "A translated unit is missing.");
        }
        List<String> argv = new ArrayList<>();
        Collections.addAll(argv, file(nativeRoot, "libllvm.so").toString(), "ld.lld",
                "--sysroot=" + sdk, "--threads=1", "-EL", "--fix-cortex-a53-843419",
                "-m", "aarch64linux", "-shared", "-soname", TITLE,
                "-z", "defs", "-z", "now", "-z", "relro", "-z", "noexecstack", "-z", "max-page-size=16384",
                "--hash-style=gnu", "--eh-frame-hdr", "--gc-sections", "--no-undefined-version",
                "--use-android-relr-tags", "--pack-dyn-relocs=android+relr", "--strip-all", "-Bsymbolic-functions",
                "--version-script=" + file(bridge, "exports.map"), "-o", dest.toString(),
                // libunwind's dependent-library record resolves dl through -L.
                "-L" + crt, "-L" + rt.resolve("aarch64"), file(crt, "crtbegin_so.o").toString());
        argv.add(file(bridge,"host.o").toString());
        for (File obj : objects) argv.add(obj.getAbsolutePath());
        String builtins = file(rt, "libclang_rt.builtins-aarch64-android.a").toString();
        String unwind = file(rt, "aarch64/libunwind.a").toString();
        String dl = file(crt, "libdl.so").toString();
        Collections.addAll(argv, file(nativeRoot, "librexruntime.so").toString(),
                file(nativeRoot, "libSDL3.so").toString(), file(bridge,"libxxhash.a").toString(), file(bridge, "libspdlog.a").toString(),
                file(bridge, "libfmt.a").toString(), file(crt,"libz.so").toString(), file(crt, "libandroid.so").toString(),
                file(crt, "liblog.so").toString(), dl, file(crt, "libm.so").toString(),
                file(nativeRoot, "libc++_shared.so").toString(), builtins, unwind, dl,
                file(crt, "libc.so").toString(), builtins, unwind, dl, file(crt, "crtend_so.o").toString());
        return argv;
    }

    private static final String INVALID = "The ARM64 link did not produce a compatible game library.";
    private static void require(boolean ok) throws IOException { check(ok, INVALID); }
    private static ByteBuffer read(FileChannel in, long pos, long count) throws IOException {
        require(pos >= 0 && count > 0 && count <= 1024 * 1024 && pos <= in.size() - count);
        ByteBuffer data = ByteBuffer.allocate((int) count).order(ByteOrder.LITTLE_ENDIAN);
        while (data.hasRemaining()) require(in.read(data, pos + data.position()) > 0);
        data.flip();
        return data;
    }
    private static String string(ByteBuffer pool, long off) throws IOException {
        require(off > 0 && off < pool.limit());
        int start = (int) off, end = start;
        while (end < pool.limit() && end - start <= 4096 && pool.get(end) != 0) end++;
        require(end > start && end < pool.limit() && pool.get(end) == 0);
        return new String(pool.array(), start, end - start, StandardCharsets.US_ASCII);
    }

    /**
     * Inspect the private output after LLD returns, before publishing. This is an
     * ABI check. The installer separately binds the bytes to the active build.
     */
    static void validate(File module) throws IOException {
        Path path = module.toPath();
        require(Files.isRegularFile(path, NOFOLLOW_LINKS));
        try (FileChannel in = FileChannel.open(path, READ, NOFOLLOW_LINKS)) {
            require(in.size() > 1024 * 1024 && in.size() <= 192L * 1024 * 1024);
            ByteBuffer h = read(in, 0, 64);
            require(h.getInt(0) == 0x464c457f && h.get(4) == 2 && h.get(5) == 1 && h.get(6) == 1
                    && h.getShort(16) == 3 && h.getShort(18) == 183 && h.getInt(20) == 1
                    && h.getLong(24) == 0 && h.getShort(52) == 64 && h.getShort(54) == 56
                    && h.getShort(58) == 64);
            int ph = h.getShort(56), sh = h.getShort(60);
            require(ph > 0 && ph <= 128 && sh > 0 && sh <= 512);
            ByteBuffer programs = read(in, h.getLong(32), ph * 56L);
            ByteBuffer sections = read(in, h.getLong(40), sh * 64L);
            ByteBuffer dynamic = null;
            boolean relro = false, stack = false, writable = false;
            long execStart = -1, execEnd = -1, metadataEnd = -1;
            for (int base = 0; base < programs.limit(); base += 56) {
                int type = programs.getInt(base), flags = programs.getInt(base + 4);
                long off = programs.getLong(base + 8), addr = programs.getLong(base + 16);
                long size = programs.getLong(base + 32), mem = programs.getLong(base + 40);
                long align = programs.getLong(base + 48);
                require(off >= 0 && size >= 0 && off <= in.size() - size && addr >= 0 && mem >= size
                        && addr <= Long.MAX_VALUE - mem && type != 3);
                if (type == 1) {
                    require(align >= 16384 && (align & (align - 1)) == 0 && off % align == addr % align
                            && (flags == 4 || flags == 5 || flags == 6));
                    if (flags == 4 && off == 0 && addr == 0) metadataEnd = size;
                    if (flags == 5) {
                        require(execStart < 0);
                        execStart = addr;
                        execEnd = addr + size;
                    }
                    if (flags == 6) writable = true;
                } else if (type == 2) {
                    require(dynamic == null && size % 16 == 0);
                    dynamic = read(in, off, size);
                } else if (type == 0x6474e552) relro = mem > 0;
                else if (type == 0x6474e551) {
                    require((flags & 1) == 0);
                    stack = true;
                }
            }
            require(dynamic != null && stack && writable && relro && metadataEnd > 0 && execStart >= metadataEnd);
            int dyn = -1;
            for (int base = 0; base < sections.limit(); base += 64) {
                if (sections.getInt(base + 4) == 11) {
                    require(dyn < 0);
                    dyn = base;
                }
            }
            require(dyn >= 0 && sections.getLong(dyn + 56) == 24);
            int link = sections.getInt(dyn + 40);
            require(link > 0 && link < sh && sections.getInt(link * 64 + 4) == 3);
            long syms = sections.getLong(dyn + 24), symSize = sections.getLong(dyn + 32);
            long strings = sections.getLong(link * 64 + 24), strSize = sections.getLong(link * 64 + 32);
            require(symSize > 0 && symSize % 24 == 0 && strSize > 0
                    && syms <= metadataEnd - symSize && strings <= metadataEnd - strSize);
            ByteBuffer pool = read(in, strings, strSize);
            ByteBuffer symbols = read(in, syms, symSize);
            checkDynamic(dynamic, pool, syms, strings);
            checkSymbols(symbols, pool, execStart, execEnd);
        }
    }

    private static void checkDynamic(ByteBuffer dynamic, ByteBuffer pool, long syms, long strings) throws IOException {
        Set<String> needed = new HashSet<>(Arrays.asList("librexruntime.so", "libSDL3.so", "libz.so", "libandroid.so",
                "liblog.so", "libdl.so", "libm.so", "libc++_shared.so", "libc.so"));
        boolean name = false, now = false, sym = false, str = false, size = false, end = false;
        while (dynamic.hasRemaining()) {
            long tag = dynamic.getLong(), val = dynamic.getLong();
            if (tag == 0) { end = true; break; }
            require(tag != 15 && tag != 22 && tag != 29);  // No RPATH, TEXTREL or RUNPATH.
            if (tag == 1) require(needed.remove(string(pool, val)));
            if (tag == 5) { require(!str && val == strings); str = true; }
            if (tag == 6) { require(!sym && val == syms); sym = true; }
            if (tag == 10) { require(!size && val == pool.limit()); size = true; }
            if (tag == 11) require(val == 24);
            if (tag == 14) { require(!name && TITLE.equals(string(pool, val))); name = true; }
            if (tag == 30) {
                require((val & 4) == 0);
                now |= (val & 8) != 0;
            }
        }
        require(name && now && str && sym && size && end && needed.isEmpty());
    }

    private static void checkSymbols(ByteBuffer symbols, ByteBuffer pool, long begin, long end) throws IOException {
        Set<String> exports = new HashSet<>(Collections.singletonList("SDL_main"));
        Set<String> imports = new HashSet<>(Arrays.asList("__android_log_print", "SDL_GetTicks", "SDL_GetError"));
        TreeSet<String> services = new TreeSet<>();
        for (int base = 24; base < symbols.limit(); base += 24) {
            String name = string(pool, symbols.getInt(base));
            if (symbols.getShort(base + 6) == 0) {
                imports.remove(name);
                if (name.startsWith("__imp__")) require(services.add(name));
            } else {
                long addr = symbols.getLong(base + 8);
                require(symbols.get(base + 4) == 0x12 && symbols.get(base + 5) == 0 && addr >= begin && addr < end);
                require(exports.remove(name));
            }
        }
        require(exports.isEmpty() && imports.isEmpty() && services.size() == 246
                && sha(String.join("\n", services) + "\n").equals(SERVICES));
    }
}
