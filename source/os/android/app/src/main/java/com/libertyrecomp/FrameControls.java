package com.libertyrecomp;

import static com.libertyrecomp.FrameOptions.Option.*;
import static com.libertyrecomp.LibertyActivity.setenv;

import android.os.Build;
import android.util.Log;
import android.util.SparseBooleanArray;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.widget.Toast;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** One instance in the SDL process. The game always starts with the source
 * rate, including a native fallback if the optional resource is missing. */
final class FrameControls implements FramePanel.Host {
    private final LibertyActivity activity;
    private final Runnable refreshCadence;
    private final SparseBooleanArray menuDown=new SparseBooleanArray();
    private FrameOptions options;
    private FramePanel panel;
    private Overdrive session;
    private boolean available, enabled;

    FrameControls(LibertyActivity host,Runnable refresh) {
        activity=host;
        refreshCadence=refresh;
        options=FrameOptions.read(host.getFilesDir().toPath());
        host.getIntent().putExtra("cap",options.cap());
    }
    boolean available(){return available;}
    int displayHint(){return enabled ? 60 : session.target;}

    void configure(Overdrive od,List<String> arguments) {
        session=od;
        String resource="";
        if (!od.safe) {
            LsfgStore store=new LsfgStore(activity.getNoBackupFilesDir().toPath());
            if (store.exists()) {
                try {
                    Path file=store.prepare();
                    resource=file.toString();
                    available=true;
                } catch(IOException | RuntimeException unavailable) {
                    Log.w("LibertyFrames","Private component failed verification. Using native frames.");
                }
            }
        }
        enabled=available && options.wantsFrames();
        session.intent.putExtra("lnRequestLSFG",enabled);
        if (enabled) {
            Overdrive.set(arguments,"present_mode","vsync");
            Overdrive.set(arguments,"native_frame_generation","off");
        }
        String timing="AYN Thor".equals(Build.MODEL) && "kalama".equals(Build.BOARD) ? "1" : "0";
        setenv("THOR_LSFG_RESOURCE",resource);
        setenv("THOR_LSFG_PANEL",od.safe?"0":"1");
        setenv("THOR_FRAME_LIMIT",Integer.toString(od.target));
        setenv("THOR_LSFG_MODE",enabled?"2":"0");
        setenv("THOR_LSFG_PACING",Integer.toString(options.get(PACE)));
        setenv("THOR_LSFG_HISTORY",Integer.toString(options.get(HISTORY)));
        setenv("THOR_LSFG_LEAD",Integer.toString(options.lead()));
        setenv("THOR_LSFG_FLOW",Integer.toString(options.flow()));
        setenv("THOR_LSFG_QUALITY",Integer.toString(options.get(QUALITY)));
        setenv("THOR_LSFG_REPAIR",options.get(GUARD)==1?"2":"1");
        setenv("THOR_PANEL_CLOCK",timing);
        setenv("THOR_PAIR_TIMING",timing);
        setenv("THOR_PAIR_PHASE",timing);
    }

    void attach() {
        panel=new FramePanel(activity,this,available,options.rate(),enabled);
        panel.configure(options.get(PACE),options.get(HISTORY),options.lead(),options.flow(),options.get(QUALITY));
        activity.addContentView(panel,new ViewGroup.LayoutParams(-1,-1));
    }
    String summary() {
        if(session.safe)return "Safe mode   /   30 FPS native";
        if(!enabled)return session.target+" FPS native"+(available?"":"   /   LSFG component missing");
        return FramePanel.stateTitle(status())+"   /   "+session.target+" game FPS";
    }
    void open(){ if(panel!=null && !activity.isFinishing() && !activity.isDestroyed()) panel.showPanel(); }
    boolean close(){
        if(panel==null || !panel.open())return false;
        panel.closePanel();
        return true;
    }
    @Override public void dismiss(){close();}
    @Override public long originals(){return DriverBridge.originalFrames();}
    @Override public long midpoints(){return DriverBridge.acceptedPairs();}
    @Override public int status(){return DriverBridge.frameStatus();}

    private void persist(FrameOptions next) {
        options=next;
        if (!options.save(activity.getFilesDir().toPath()))
            Toast.makeText(activity,"Frame changes apply to this session only.",Toast.LENGTH_SHORT).show();
    }
    @Override public boolean change(int on,int fps,int pacing,int history,int lead,int flow,int quality){
        if (on!=0 && !available) return false;
        FrameOptions next=options.live(on,fps,pacing,history,lead,flow,quality);
        if (!DriverBridge.setFrames(on,fps,pacing,history,lead,flow,quality)) return false;
        session.target=fps;
        enabled=on!=0;
        session.intent.putExtra("lnRequestLSFG",enabled);
        session.intent.putExtra("cap",next.cap());
        refreshCadence.run();
        persist(next);
        return true;
    }
    @Override public int repair(int on) {
        int result=DriverBridge.frameRepair(on);
        if (on>=0 && result==1) persist(options.with(GUARD,on));
        return result;
    }
    boolean handle(KeyEvent e) {
        if(panel==null)return false;
        int key=e.getKeyCode();
        // Match releases even when Start or B has already closed the menu.
        if(e.getAction()==KeyEvent.ACTION_UP && menuDown.get(key)){
            menuDown.delete(key);
            return true;
        }
        if(panel.open() && (!e.isSystem() || key==KeyEvent.KEYCODE_BACK) &&
                e.getAction()==KeyEvent.ACTION_DOWN){
            menuDown.put(key,true);
            if(!e.isCanceled() && e.getRepeatCount()==0)panel.key(key);
            return true;
        }
        return false;
    }
    boolean motion(MotionEvent e) {
        if (panel==null || !panel.open() || !e.isFromSource(InputDevice.SOURCE_JOYSTICK))return false;
        if (e.getActionMasked()==MotionEvent.ACTION_MOVE) panel.motion(e);
        return true;
    }
}
