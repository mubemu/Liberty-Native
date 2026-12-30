package com.libertyrecomp;

/** Pick an advisory rate for the live game surface only. Lollipop requests a
 * faster output for paired frames. Here 120 Hz also gives a late native frame
 * a second display opportunity within a 60 Hz interval on compatible panels. */
final class GameSurfaceCadence {
    private GameSurfaceCadence() {}
    // Keep the game's aspect ratio and never upscale the render budget through
    // an old args.txt. A resized or split-screen window can always use layout.
    static boolean fixedSizeFits(int sw,int sh,int vw,int vh) {
        return sw>=960 && sh>=540 && sw<=1920 && sh<=1080 && (sw|sh)%2==0 &&
                vw>=sw && vh>=sh && (vw>sw || vh>sh) &&
                Math.abs((double)vw*sh - (double)vh*sw)<=.005*vh*sw &&
                Math.abs(sw*9-sh*16)<=8;
    }
    static float request(int target, boolean seamlessApi, int width, int height,
                         int[] widths, int[] heights, float[] rates) {
        if (target<=0) return 0;
        if (target!=60 || !seamlessApi || width<=0 || height<=0) return target;
        for (int i=0; i<rates.length && i<widths.length && i<heights.length; i++) {
            if (widths[i]==width && heights[i]==height && Math.abs(rates[i]-120f)<0.5f)
                return rates[i];
        }
        return target;
    }
}
