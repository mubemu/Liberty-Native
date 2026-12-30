package com.libertyrecomp;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Lollipop Native frame modes with the Liberty release defaults. The launcher and live panel use the same
 * record. Reopen it on resume because the game runs in a different process. */
final class FrameOptions {
    enum Option {
        RATE("Frame rate",2,"Native 60","Native 30","30 + LSFG 2×","60 + LSFG 2×"),
        PACE("Pacing",0,"Synced","Low latency"),
        LEAD("Present lead",0,"8.3 ms","16.7 ms","25 ms"),
        FLOW("Flow scale",2,"50%","75%","100%"),
        QUALITY("Motion",1,"Performance","Quality"),
        HISTORY("History",1,"Normal","Strict"),
        GUARD("Trail guard",1,"Off","On");
        final String label;
        final int initial;
        final String[] choices;
        Option(String label, int initial, String... choices) {
            this.label=label; this.initial=initial; this.choices=choices;
        }
        boolean valid(int index) { return index>=0 && index<choices.length; }
    }

    private static final Option[] ALL=Option.values();
    private static final String FILE="frame-options-v1";
    private final int[] values=new int[ALL.length];

    FrameOptions() { for (Option o:ALL) values[o.ordinal()]=o.initial; }
    FrameOptions with(Option o,int index) {
        if (!o.valid(index)) throw new IllegalArgumentException(o.label);
        FrameOptions next=new FrameOptions();
        System.arraycopy(values,0,next.values,0,values.length);
        next.values[o.ordinal()]=index;
        return next;
    }
    int get(Option o) { return values[o.ordinal()]; }
    String value(Option o) { return o.choices[get(o)]; }
    int rate() { int r=get(Option.RATE); return (r==1 || r==2) ? 30 : 60; }
    int cap() { return rate()==30 ? NativeFrameCap.FPS30_ID : NativeFrameCap.FPS60_ID; }
    boolean wantsFrames() { return get(Option.RATE)>=2; }
    int lead() { return get(Option.LEAD)+1; }
    int flow() { return 50+25*get(Option.FLOW); }
    int output(boolean available) { return rate() * (available && wantsFrames() ? 2 : 1); }
    boolean adjustable(Option o) {
        if (o==Option.RATE) return true;
        return wantsFrames() && (o!=Option.LEAD || (rate()==30 && get(Option.PACE)==0));
    }
    FrameOptions live(int on,int fps,int pacing,int history,int lead,int flow,int quality) {
        if ((on!=0 && on!=1) || (fps!=30 && fps!=60) ||
            (flow!=50 && flow!=75 && flow!=100)) throw new IllegalArgumentException();
        return with(Option.RATE,on==1 ? (fps==30 ? 2:3) : (fps==30 ? 1:0))
                .with(Option.PACE,pacing).with(Option.HISTORY,history).with(Option.LEAD,lead-1)
                .with(Option.FLOW,(flow-50)/25).with(Option.QUALITY,quality);
    }
    static FrameOptions read(Path root) {
        try (FileInputStream in=new FileInputStream(root.resolve(FILE).toFile())) {
            if (in.read()!=0x46 || in.read()!=1) return new FrameOptions();
            FrameOptions next=new FrameOptions();
            for (Option o:ALL) {
                int i=in.read();
                if (!o.valid(i)) return new FrameOptions();
                next.values[o.ordinal()]=i;
            }
            if (in.read()==-1) return next;
        } catch (IOException | SecurityException ignored) { }
        return new FrameOptions();
    }
    boolean save(Path root) {
        Path tmp=null;
        try {
            tmp=Files.createTempFile(root,".frame-options-", ".tmp");
            try (FileOutputStream out=new FileOutputStream(tmp.toFile())) {
                out.write(0x46); out.write(1);
                for (int value:values) out.write(value);
                out.getFD().sync();
            }
            Files.move(tmp,root.resolve(FILE),StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            tmp=null;
            return true;
        } catch (IOException | SecurityException e) { return false; }
        finally {
            if (tmp!=null) try { Files.deleteIfExists(tmp); } catch (IOException | SecurityException ignored) { }
        }
    }
}
