package com.libertyrecomp;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/**
 * Stage only a document the user explicitly selected with ACTION_OPEN_DOCUMENT.
 * No provider scans, direct-path guesses or access beyond the returned URI permission.
 */
final class SafSourceCopy {
    private static final long MAX_DISC_BYTES = 9L << 30;
    private static final long MAX_COMPANION_BYTES = 3L << 30;
    private static final long MAX_STORED_BYTES = MAX_DISC_BYTES + 3 * MAX_COMPANION_BYTES;
    private static final long MIN_HEADROOM = 128L << 20;
    static final String FOLDER = ".thor-selected-files-v1";
    private static final String[] COLS = {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};

    static boolean isSlot(String name, int role) {
        if (name == null || role < 0 || role > 3) return false;
        if (role == 0) return name.equals("source-0.iso");
        return name.equals("source-" + role + ".stfs") || role == 1 && name.equals("source-1.xexp");
    }

    static final class Selection {
        final String source, label;
        final Installer.Inspection inspection;
        Selection(String source, String label, Installer.Inspection inspection) {
            this.source = source;
            this.label = label;
            this.inspection = inspection;
        }
    }

    static synchronized Selection stage(Context context, File target, int role, Uri selected, CancellationSignal signal,
                        BooleanSupplier stopped, java.util.function.Consumer<String> progress) throws IOException {
        if (role < 0 || role > 3 || selected == null || signal == null || stopped == null
                || !ContentResolver.SCHEME_CONTENT.equals(selected.getScheme()) || selected.getAuthority() == null) {
            throw new IOException("Choose a file using the Android document picker.");
        }
        check(signal, stopped);
        ContentResolver service = context.getContentResolver();
        String name = null;
        long size = -1;
        try (Cursor cursor = service.query(selected, COLS, null, null, null, signal)) {
            if (cursor != null && cursor.moveToFirst()) {
                int ni = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int si = cursor.getColumnIndex(OpenableColumns.SIZE);
                name = ni < 0 ? null : cursor.getString(ni);
                size = si < 0 || cursor.isNull(si) ? -1 : cursor.getLong(si);
            }
        } catch (IllegalArgumentException | UnsupportedOperationException unsupported) {
            // Some providers can open documents without exposing both metadata fields.
        }
        if (size < 0) {
            try (ParcelFileDescriptor fd = service.openFileDescriptor(selected, "r", signal)) {
                if (fd != null) size = fd.getStatSize();
            }
            if (size < 0) throw new IOException("File size unavailable. Choose a local copy.");
        }
        if (name == null || name.isEmpty()) name = selected.getLastPathSegment();
        if (name == null || name.isEmpty()) name = "Selected file";
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}\\u202A-\\u202E\\u2066-\\u2069]", "").trim();
        String fileName = name.toLowerCase(Locale.ROOT);
        if (name.length() > 160) name = name.substring(0, 96) + "…" + name.substring(name.length()-48);
        final String label = name;
        if (role == 0 && !fileName.endsWith(".iso")) throw new IOException("Choose the GTA IV disc image (.iso).");
        String suffix = role == 0 ? ".iso" : role == 1 && fileName.endsWith(".xexp") ? ".xexp" : ".stfs";
        if (size <= 0 || size > (role == 0 ? MAX_DISC_BYTES : role == 1 ? TitleUpdate.LIMIT : MAX_COMPANION_BYTES))
            throw new IOException(size == 0 ? "This file is empty." : "The selected file exceeds the supported size.");
        if (role == 0) {
            // Only a later explicit in-place install retains this read grant. Never resolve a document URI to a path.
            try (ParcelFileDescriptor fd = service.openFileDescriptor(selected, "r", signal)) {
                if (fd != null && fd.getStatSize() == size && Installer.nativeCanMap(fd.getFd())) {
                    check(signal, stopped);
                    progress.accept("Checking " + label);
                    Installer.Inspection inspection = Installer.inspect("", fd.getFd());
                    check(signal, stopped);
                    return new Selection(selected.toString(), label + "  ·  Reading directly", inspection);
                }
            }
        }
        progress.accept("Preparing " + label);

        if (!ThorStorage.mounted(context).contains(target)) throw new IOException("The selected storage volume is unavailable.");
        File install = new File(target.getCanonicalFile(), "install");
        File stage = new File(install, FOLDER);
        if (!install.equals(install.getCanonicalFile()) || !stage.equals(stage.getCanonicalFile())
                || Files.isSymbolicLink(install.toPath()) || Files.isSymbolicLink(stage.toPath()))
            throw new IOException("The staging folder is not a safe app-owned path.");
        Path dir = Files.createDirectories(stage.toPath());
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Staging unavailable.");

        long bytesOnDisk = 0; int count = 0;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(dir)) {
            for (Path path : entries) {
                if (++count > 12 || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Unexpected files in the staging folder.");
                String base = path.getFileName().toString();
                if (base.startsWith("temporary-") && base.endsWith(".part")) {
                    // Only unpublished copies we created in this dedicated dir; one worker per process.
                    Files.delete(path);
                } else if (!isSlot(base, role)) {
                    // A same-role replacement consumes temporary space but only one retained slot.
                    long length = Files.size(path);
                    if (length > MAX_STORED_BYTES - bytesOnDisk) throw new IOException("Staging limit reached.");
                    bytesOnDisk += length;
                }
            }
        }
        if (size > MAX_STORED_BYTES - bytesOnDisk || target.getUsableSpace() < size + MIN_HEADROOM)
            throw new IOException(String.format(Locale.ROOT,
                    "Needs %.2f GiB temporary space. %.2f GiB free. Choose another install location or free up space.",
                    (size+MIN_HEADROOM)/1073741824.0, target.getUsableSpace()/1073741824.0));
        Path unpublished = Files.createTempFile(dir, "temporary-", ".part");
        try {
            try (ParcelFileDescriptor.AutoCloseInputStream source = open(service,selected,size,signal);
                 FileOutputStream output = new FileOutputStream(unpublished.toFile())) {
                copyExactly(source, output, size, () -> signal.isCanceled() || stopped.getAsBoolean(),
                        percent -> progress.accept("Copying " + label + "  ·  " + percent + "%"));
                output.getFD().sync();
            }
            check(signal, stopped);
            if (!ThorStorage.mounted(context).contains(target) || !stage.equals(stage.getCanonicalFile()))
                throw new IOException("The selected storage volume changed.");
            if (role == 1) {
                progress.accept("Checking Title Update 8");
                TitleUpdate.prepare(unpublished,fileName.endsWith(".zip"),suffix.equals(".xexp"),
                        () -> signal.isCanceled() || stopped.getAsBoolean());
            }
            check(signal, stopped);
            Path destination = dir.resolve("source-" + role + suffix);
            Files.move(unpublished,destination,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            if (role == 1) Files.deleteIfExists(dir.resolve("source-1" + (suffix.equals(".xexp") ? ".stfs" : ".xexp")));
            Installer.Inspection inspection = null;
            if (role == 0) {
                progress.accept("Checking " + label);
                inspection = Installer.inspect(destination.toString(), -1);
            }
            return new Selection(destination.toString(), label + "  ·  Selected", inspection);
        } finally {
            Files.deleteIfExists(unpublished);
        }
    }

    private static ParcelFileDescriptor.AutoCloseInputStream open(ContentResolver service,Uri selected,
            long expected,CancellationSignal signal)throws IOException {
        ParcelFileDescriptor fd = service.openFileDescriptor(selected,"r",signal);
        if (fd == null) throw new IOException("The chosen source could not be opened.");
        try {
            long size=fd.getStatSize();
            if(size>=0&&size!=expected)throw new IOException("The source changed before copying.");
            return new ParcelFileDescriptor.AutoCloseInputStream(fd);
        } catch (IOException | RuntimeException failure) {
            fd.close();
            throw failure;
        }
    }

    static synchronized void discardCopies(File target,String[] used) {
        try {
            File parent=new File(new File(target.getCanonicalFile(),"install"),FOLDER);
            if (!parent.equals(parent.getCanonicalFile())) return;
            for(String path:used) {
                if (path==null) continue;
                File copy=new File(path);
                if (parent.equals(copy.getParentFile()) && copy.getName().matches("source-[0-3]\\.(iso|xexp|stfs)")
                        && Files.isRegularFile(copy.toPath(),LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(copy.toPath());
            }
        } catch (IOException | RuntimeException ignored) {} // Next manual import can still reuse the slot.
    }

    static void copyExactly(InputStream source, java.io.OutputStream out, long size,
                            BooleanSupplier stopped) throws IOException {
        copyExactly(source, out, size, stopped, percent -> {});
    }

    static void copyExactly(InputStream source, java.io.OutputStream out, long size,
                            BooleanSupplier stopped, java.util.function.IntConsumer progress) throws IOException {
        int lastPercent = -1;
        byte[] buffer = new byte[256 * 1024];
        long written = 0;
        while (written < size) {
            if (stopped.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("File copy cancelled.");
            int n = source.read(buffer,0,(int)Math.min(buffer.length,size-written));
            if (n <= 0) throw new IOException("The source ended early.");
            out.write(buffer,0,n);
            written += n;
            int percent = (int)(written * 100L / size);
            if (percent != lastPercent) {
                lastPercent = percent;
                progress.accept(percent);
            }
        }
        if (stopped.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("File copy cancelled.");
        if (source.read() != -1) throw new IOException("The file grew during copying.");
    }

    private static void check(CancellationSignal signal,BooleanSupplier stopped) throws IOException {
        if (signal.isCanceled() || Thread.currentThread().isInterrupted() || stopped.getAsBoolean())
            throw new IOException("File copy cancelled.");
    }

    private SafSourceCopy() {}
}
