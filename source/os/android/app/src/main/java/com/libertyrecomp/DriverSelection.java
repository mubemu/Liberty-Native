package com.libertyrecomp;

import java.io.File;
import java.io.IOException;

/** Resolve old choices without rewriting driver.txt or auto-selecting imports. */
final class DriverSelection {
    private DriverSelection() {}
    static final String PREFIX = "custom:";
    static final String BUILTIN = "mubemu360";
    enum Origin { IMPORTED, SYSTEM, BUNDLED }

    interface Inputs {
        default File prepareBundled() throws IOException {
            throw new IOException("Built-in graphics driver unavailable.");
        }
        File prepareImported(String directory) throws IOException;
        String importedLibrary(File directory) throws IOException;
    }

    static final class Prepared {
        final Origin origin;
        final File directory;
        final String library;
        Prepared(Origin origin, File directory, String library) {
            this.origin = origin;
            this.directory = directory;
            this.library = library;
        }
        boolean useCustomLoader() { return origin == Origin.IMPORTED || origin == Origin.BUNDLED; }
    }

    static Origin requested(String mode) {
        if (BUILTIN.equals(mode)) return Origin.BUNDLED;
        return mode != null && mode.startsWith(PREFIX) ? Origin.IMPORTED : Origin.SYSTEM;
    }

    // The game accepts paired 32-bit addresses and has a clip-distance
    // fallback. Neither optional capability belongs in the startup gate.
    static String firstMissing(java.util.function.Predicate<String> absent) {
        for (String key : new String[]{"swapchain","depth_clamp","sample_rate_shading",
                "independent_blend","runtime_descriptor_array","partially_bound",
                "buffer_device_address","dynamic_rendering"})
            if (absent.test(key)) return key.replace('_',' ');
        return "";
    }

    static boolean validBasename(String name) {
        return name != null && !name.isEmpty() && name.length() <= 160
                && !name.startsWith(".") && !name.contains("..") && !name.contains("/")
                && !name.contains("\\") && !name.matches("(?s).*\\p{Cntrl}.*");
    }

    static Prepared prepare(String mode, boolean hasKgsl, Inputs in) throws IOException {
        // Includes the retired "turnip" value previously used for the bundled ZIP.
        if (requested(mode) == Origin.SYSTEM) return new Prepared(Origin.SYSTEM, null, "");
        if (!hasKgsl) throw new IOException("AdrenoTools drivers require a Qualcomm Adreno GPU with KGSL.");
        if (requested(mode) == Origin.BUNDLED)
            return new Prepared(Origin.BUNDLED, in.prepareBundled(), MubEmu360.LIBRARY);
        String name = mode.substring(PREFIX.length()).trim();
        if (!validBasename(name)) throw new IOException("Invalid imported driver name.");
        File dir = in.prepareImported(name);
        String library = in.importedLibrary(dir);
        if (!validBasename(library) || !library.endsWith(".so"))
            throw new IOException("Imported driver requires a valid libraryName basename.");
        // Keep a failed manual selection intact. Recovery requires choosing System and relaunching.
        return new Prepared(Origin.IMPORTED, dir, library);
    }
}
