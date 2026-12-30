package com.libertyrecomp;

/** Two native targets. Retain the old on-disk IDs for safe upgrades. */
final class NativeFrameCap {
    static final int FPS30_ID=1, FPS60_ID=2;
    static int sane(int id) { return id==FPS60_ID ? FPS60_ID : FPS30_ID; }
    static int launchValue(int id, boolean safe) { return !safe && id==FPS60_ID ? 60 : 30; }

    private NativeFrameCap() {}
}
