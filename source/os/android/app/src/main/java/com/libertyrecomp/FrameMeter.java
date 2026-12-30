package com.libertyrecomp;

/** Rates from successful original and midpoint receipts in the same window.
 * These are submitted frames. Only the separate display sampler knows which
 * submissions were displayed. */
final class FrameMeter {
    private long stamp=-1, game, extra;
    private boolean active;
    int originals=-1, generated=-1;
    boolean valid() { return originals>=0 && generated>=0; }
    int submitted() { return valid()?originals+generated:-1; }
    void update(long ms,long source,long midpoints,boolean generating) {
        if(!generating || ms<0 || source<0 || midpoints<0) {
            stamp=-1;
            active=false;
            originals=generated=-1;
            return;
        }
        long dt=ms-stamp;
        long a=source-game, b=midpoints-extra;
        if(!active || dt<0 || dt>2500 || a<0 || b<0) {
            originals=generated=-1;
        } else if(dt<1000) {
            return;
        } else {
            originals=rate(a,dt);
            generated=rate(b,dt);
        }
        game=source; extra=midpoints; stamp=ms; active=true;
    }
    static int rate(long count,long ms) {
        return ms>=1000 && ms<=2500 && count>=0 && count<=ms/3
                ? (int)((count*1000+ms/2)/ms) : -1;
    }
}
