package com.libertyrecomp;

import java.util.Arrays;
import java.util.Locale;

/** Android-independent metrics. All time intervals are monotonic. */
final class OverdriveMath {
    static final double NA=Double.NaN;
    static String fmt(double v,int places) {
        return Double.isFinite(v) ? String.format(Locale.ROOT,"%."+places+"f",v) : "—";
    }
    static double ratio(double a,double b) { return b>0 ? a/b : NA; }
    static double millidegrees(String raw) {
        try {
            int n=Integer.parseInt(raw);
            // Reject ambiguous degrees, sentinel values and implausible encodings.
            return (n>=1000 && n<150000) ? n/1000.0 : NA;
        } catch (RuntimeException e) { return NA; }
    }
    static String zone(String name) {
        String k=name.toLowerCase(Locale.ROOT).trim().replaceFirst("[-_](thermal|therm|usr)$","");
        if (k.matches("cpu[0-7](-(top|bot|bottom|[0-3]))?")) return k.replace("bottom","bot");
        if (k.matches("cpuss[-_]?[0-9]")) return "cpuss"+k.charAt(k.length()-1);
        if (k.matches("(gpu|gpuss)([-_]?[0-9])?")) return k.replace("gpuss","gpu").replace("_","").replace("-","");
        if (k.equals("skin") || k.equals("surface")) return "skin";
        return "";
    }
    static class Rolling {
        final double[] vals=new double[8];
        final long[] times=new long[8];
        int cursor;
        double add(long ms,double v) {
            if(!Double.isFinite(v)) return NA;
            int i=cursor++ & 7;
            times[i]=ms; vals[i]=v;
            double total=0; int n=0;
            for(i=0;i<8;i++) if(times[i]>0 && ms-times[i]<5000){total+=vals[i]; n++;}
            return ratio(total,n);
        }
        void resetWindow(){Arrays.fill(times,0);}
    }
    static int budget(long freeMiB,long thresholdMiB,boolean pressure,int previous,int requested) {
        if(pressure || freeMiB<=thresholdMiB+256)return 8;
        if(freeMiB<=thresholdMiB+640)return 32;
        if(freeMiB>=thresholdMiB+1152)return requested;
        return Math.max(32,Math.min(requested,previous));
    }
}
