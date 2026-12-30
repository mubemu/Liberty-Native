package com.libertyrecomp;

/** Public hardware/driver descriptors, never paths or device identifiers. */
final class DriverFingerprint {
    private DriverFingerprint() {}
    private static final int MESA_TURNIP=18;
    static final String MUBEMU_360="7d346e7d60734989515a7f126af348a314f6ca4ea2ac1ab6979a44289dda266a";
    // Exact digest of the stored import, corroborated by independently recorded Adreno 740 report #4244.
    static final String TURNIP_Z_050="c8cc73a2ab7258571efe90fc347e3c1928ad87141d00dd33175e1aef43795308";
    private static final String TURNIP_Z_050_REV="(git-052b2a04bc)";

    static String safeOrigin(String origin) {
        return "SYSTEM".equals(origin) || "IMPORTED".equals(origin) || "BUNDLED".equals(origin) ? origin : "UNKNOWN";
    }
    static String hex(String value, int size) {
        if (value==null || value.length()!=size) return "";
        for(int i=0;i<value.length();i++)
            if("0123456789abcdefABCDEF".indexOf(value.charAt(i))<0) return "";
        return value.toLowerCase(java.util.Locale.ROOT);
    }
    static String known(String origin, boolean mapped, String sha, int driverId, String driverInfo) {
        if (!mapped || driverId!=MESA_TURNIP) return "";
        String safe = hex(sha,64);
        if (("BUNDLED".equals(origin) || "IMPORTED".equals(origin)) && MUBEMU_360.equals(safe))
            return "MubEmu Turnip 360";
        if ("IMPORTED".equals(origin) && TURNIP_Z_050.equals(safe) &&
                driverInfo != null && driverInfo.contains(TURNIP_Z_050_REV))
            return "TurnipZ 0.5.0";
        return "";
    }
}
