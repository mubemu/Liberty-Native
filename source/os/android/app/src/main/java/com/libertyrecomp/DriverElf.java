package com.libertyrecomp;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.LinkOption;

/** Structural checks only. A valid ELF still runs arbitrary native code. */
final class DriverElf {
    private DriverElf() {}
    static final long MAX_BYTES = 256L << 20;
    static final int MAX_FILES = 128;

    static void check(File file, long pageSize) throws IOException {
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("The selected driver library is missing or linked.");
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            long size = in.length();
            if (size < 64 || size > MAX_BYTES) throw new IOException("Invalid driver size.");
            byte[] buffer = new byte[64];
            in.readFully(buffer);
            ByteBuffer b = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN);
            if (b.getInt(0) != 0x464c457f || b.get(4) != 2 || b.get(5) != 1 || b.get(6) != 1
                    || b.getShort(16) != 3 || b.getShort(18) != 183 || b.getInt(20) != 1
                    || b.getShort(52) != 64 || b.getShort(54) != 56)
                throw new IOException("A little-endian ARM64 shared driver library is required.");
            long offset = b.getLong(32);
            int count = Short.toUnsignedInt(b.getShort(56));
            if (count == 0 || count > 1024 || offset < 64 || offset > size - 56L * count)
                throw new IOException("Invalid driver program header table.");
            boolean executable = false, dynamic = false;
            in.seek(offset);
            for (int i = 0; i < count; i++) {
                in.readFully(buffer, 0, 56);
                int type = b.getInt(0);
                if (type != 1 && type != 2) continue;
                long start = b.getLong(8), length = b.getLong(32);
                if (start < 0 || length < 0 || length > size || start > size - length
                        || b.getLong(40) < length)
                    throw new IOException("Invalid driver segment.");
                if (type == 2) {
                    dynamic |= length > 0;
                    continue;
                }
                long alignment = b.getLong(48);
                if (pageSize <= 0 || alignment < pageSize || (alignment & (alignment - 1)) != 0
                        || ((start ^ b.getLong(16)) & (pageSize - 1)) != 0)
                    throw new IOException("Driver is incompatible with this device's memory page size.");
                executable |= length > 0 && (b.getInt(4) & 1) != 0;
            }
            if (!executable || !dynamic) throw new IOException("Incomplete shared driver library.");
        }
    }
}
