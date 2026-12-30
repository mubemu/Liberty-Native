package com.libertyrecomp;

import java.io.File;
import java.io.IOException;

/** Read-only native classification of approved source paths. Does not copy or install. */
final class StagedInstallProbe {
    enum Role { UNAVAILABLE, UNVERIFIED, AMBIGUOUS, GAME, UPDATE, TLAD, TBOGT }
    private StagedInstallProbe() {}
    private static native int nativeClassify(String base, String candidate);

    // Called on the install worker, immediately before nativeInstall. Never search other locations.
    static String check(File dataRoot, String game, String update, String tlad, String tbogt) throws IOException {
        File root = new File(new File(dataRoot.getCanonicalFile(), "install"), SafSourceCopy.FOLDER);
        String[] inputs = {game, update, tlad, tbogt};
        Role[] expected = {Role.GAME, Role.UPDATE, Role.TLAD, Role.TBOGT};
        String[] labels = {"game disc", "title update", "The Lost and Damned", "The Ballad of Gay Tony"};
        File base = null;
        for (int i = 0; i < inputs.length; i++) {
            if (inputs[i] == null || inputs[i].isEmpty()) continue;
            File source = new File(inputs[i]);
            if (!source.isFile() || !source.canRead() || !source.equals(source.getCanonicalFile())
                    || !root.equals(source.getParentFile()) || !SafSourceCopy.isSlot(source.getName(), i))
                return "Reselect the " + labels[i] + " file. Its temporary copy is unavailable.";
            // Episode-only updates use the installed game. In that case the native installer validates the DLC.
            if (i != 0 && base == null) continue;
            Role actual = probe(base, source);
            if (i == 0) base = source;
            // Builds without this optional symbol and inconclusive probes still use nativeInstall validation.
            if (actual == Role.UNAVAILABLE || actual == Role.UNVERIFIED) continue;
            if (actual == Role.AMBIGUOUS || actual != expected[i])
                return "Check the " + labels[i] + " selection. The file matches a different or ambiguous role.";
        }
        return null;
    }

    private static Role probe(File base, File candidate) {
        try {
            int result = nativeClassify(base == null ? "" : base.getPath(), candidate.getPath());
            switch (result) {
                case -2: return Role.AMBIGUOUS;
                case 0: return Role.UNVERIFIED;
                case 1: return base == null ? Role.GAME : Role.UNAVAILABLE;
                case 2: return base != null ? Role.UPDATE : Role.UNAVAILABLE;
                case 3: return base != null ? Role.TLAD : Role.UNAVAILABLE;
                case 4: return base != null ? Role.TBOGT : Role.UNAVAILABLE;
                default: return Role.UNAVAILABLE;
            }
        } catch (SecurityException | UnsatisfiedLinkError unavailable) {
            // The native installer remains the final authority on compatibility.
            return Role.UNAVAILABLE;
        }
    }
}
