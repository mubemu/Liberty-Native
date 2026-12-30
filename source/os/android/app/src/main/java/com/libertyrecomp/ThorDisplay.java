package com.libertyrecomp;

import android.app.Activity;
import android.app.Presentation;
import android.content.Context;
import android.graphics.*;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.Locale;
import static com.libertyrecomp.OverdriveMath.*;

/** Only immutable display snapshots cross from the sampler to the UI thread. */
final class ThorDisplay implements DisplayManager.DisplayListener {
    private final Activity activity;
    private final Overdrive c;
    private final DisplayManager displays;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private TextView overlay;
    private volatile boolean overlayVisible;
    private Presentation panel;
    private Board board;
    private volatile Sampler sampler;
    private final HandlerThread thread=new HandlerThread("Liberty display",android.os.Process.THREAD_PRIORITY_BACKGROUND);
    private Handler worker;
    private Snapshot data;
    private static final int ACCENT=0xffd4eebd, WHITE=0xffecf1e8, SOFT=0xffadbaac,
            INK=0xff121714, PANEL=0xff1e2822, RULE=0xff405047, ALERT=0xffffa393;
    private static String val(double d,String unit,int n){return Double.isFinite(d)?fmt(d,n)+unit:"—";}
    private static String temp(double d){return val(d,"°C",1);}
    ThorDisplay(Activity activity,Overdrive config) {
        this.activity=activity;c=config;
        displays=activity.getSystemService(DisplayManager.class);
        if (c.overlay) setOverlayVisible(true);
    }

    // Only the game window gets this view. The secondary presentation has its own palette and layout.
    void setOverlayVisible(boolean visible) {
        if (visible && overlay == null) {
            float density = activity.getResources().getDisplayMetrics().density;
            int inset = Math.round(8 * density);
            overlay = new TextView(activity);
            overlay.setTypeface(activity.getResources().getFont(R.font.dm_mono));
            overlay.setTextSize(11);
            overlay.setTextColor(0xffe1e5e0);
            overlay.setIncludeFontPadding(false);
            overlay.setPadding(inset, inset / 2, inset, inset / 2);
            android.graphics.drawable.GradientDrawable background = new android.graphics.drawable.GradientDrawable();
            background.setColor(0xe6171c19);
            background.setCornerRadius(5 * density);
            background.setStroke(Math.max(1,Math.round(density)),0xff8c9c89);
            overlay.setBackground(background);
            overlay.setVisibility(View.GONE);
            FrameLayout.LayoutParams layout = new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.LEFT);
            layout.setMargins(inset,inset,inset,0);
            if (Build.VERSION.SDK_INT >= 28) {
                overlay.setOnApplyWindowInsetsListener((view,insets) -> {
                    DisplayCutout cutout = insets.getDisplayCutout();
                    int left = inset + (cutout == null ? 0 : cutout.getSafeInsetLeft());
                    int top = inset + (cutout == null ? 0 : cutout.getSafeInsetTop());
                    if (layout.leftMargin != left || layout.topMargin != top) {
                        layout.setMargins(left,top,inset,0);
                        view.setLayoutParams(layout);
                    }
                    return insets;
                });
            }
            activity.addContentView(overlay,layout);
        }
        overlayVisible = visible;
        if (!visible && overlay != null) overlay.setVisibility(View.GONE);
    }

    void start(){
        if(sampler!=null)return;
        if(c.radar){displays.registerDisplayListener(this,ui);updateDisplay();}
        if(worker==null){thread.start();worker=new Handler(thread.getLooper());}
        Sampler s=new Sampler();sampler=s;
        worker.post(s);
    }
    void shutdown(){
        stop();
        if(worker!=null)thread.quitSafely();
    }
    void stop(){
        Sampler s=sampler;sampler=null;data=null;
        if(s==null)return;
        if(c.radar)displays.unregisterDisplayListener(this);
        if(overlay!=null)overlay.setVisibility(View.GONE);
        dismiss();
        worker.removeCallbacks(s);
    }

    private static final class Snapshot {
        String overlay,session,game,generated,submitted,temperature,primary,refresh;
        String cpu,gpu,battery,free,state,batteryTemp;
        boolean paired,hot;
    }

    private final class Sampler implements Runnable {
        private final ThorSensors sensors=new ThorSensors(activity);
        private final FrameMeter meter=new FrameMeter();
        private final long start=SystemClock.elapsedRealtime();
        private long nextReview;
        private boolean previousPaired,visible;

        @Override public void run() {
            if(this!=sampler)return;
            try { poll(SystemClock.elapsedRealtime()); }
            catch (RuntimeException | LinkageError ignored) {}
            if(this==sampler)worker.postDelayed(this,c.monitor?c.period:3000);
        }

        private void poll(long now) {
            // Memory pressure stays independent of the FPS overlay. No Vulkan
            // objects or game frame data cross this boundary.
            if(c.adaptive && now>=nextReview) {
                c.pool=budget(Overdrive.memory(activity),0,false,c.pool,c.ceiling);
                DriverBridge.setPoolBudget(c.pool);
                nextReview=now+3000;
            }
            if(!c.radar && !overlayVisible){ visible=false;return; }
            boolean paired=DriverBridge.frameStatus()==3;
            long originals=DriverBridge.originalFrames();
            long generated=paired ? DriverBridge.acceptedPairs() : 0;
            if(!visible || previousPaired!=paired)meter.update(now,0,0,false);
            meter.update(now,originals,generated,true);
            visible=true;
            previousPaired=paired;
            sensors.sample(now);
            Snapshot d=new Snapshot();
            d.paired=paired;
            d.game=meter.valid()?Integer.toString(meter.originals):"—";
            d.generated=meter.valid()?Integer.toString(meter.generated):"—";
            d.submitted=meter.valid()?Integer.toString(meter.submitted()):"—";
            d.primary=sensors.primary(); d.temperature=temp(sensors.degrees());
            d.hot=sensors.severity>=3;d.state=sensors.state();
            if(overlayVisible) {
                d.overlay=paired ? "Game "+d.game+"   Generated "+d.generated+"   Submitted "+d.submitted+" FPS"
                        : activity.getString(R.string.app_name)+"  ·  "+d.game+" native FPS";
                if(Double.isFinite(sensors.degrees()))d.overlay+="\n"+d.primary+" "+d.temperature;
                if(d.hot)d.overlay+="   "+d.state;
            }
            if(c.radar) {
                long secs=(now-start)/1000;
                d.session=String.format(Locale.ROOT,"%d:%02d",secs/60,secs%60);
                d.cpu=temp(sensors.cpuAvg); d.gpu=temp(sensors.gpu);
                d.free=sensors.memory.totalMem>0?val(sensors.memory.availMem/1073741824.0," GiB",1):"—";
                d.battery=sensors.battery>=0?sensors.battery+"%":"—";
                d.batteryTemp=temp(sensors.batteryC);
                Display display=activity.getWindowManager().getDefaultDisplay();
                d.refresh=display!=null?val(display.getRefreshRate()," Hz",0):"—";
            }
            ui.post(()->{
                if(this!=sampler)return;
                data=d;
                if (overlayVisible && overlay!=null && d.overlay!=null) {
                    if (!d.overlay.contentEquals(overlay.getText())) overlay.setText(d.overlay);
                    if (overlay.getVisibility()!=View.VISIBLE)overlay.setVisibility(View.VISIBLE);
                }
                if(board!=null)board.invalidate();
            });
        }
    }

    private void dismiss(){
        if(panel!=null)panel.dismiss();
        panel=null;
        board=null;
    }
    private void updateDisplay(){
        int main=activity.getWindowManager().getDefaultDisplay().getDisplayId();
        for(Display screen:displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)){
            if(screen.getDisplayId()==main || screen.getState()==Display.STATE_OFF)continue;
            if(panel!=null&&panel.isShowing()&&panel.getDisplay().getDisplayId()==screen.getDisplayId())return;
            dismiss();
            try{
                Presentation p=new Presentation(activity,screen);
                Board view=new Board(p.getContext());
                p.setContentView(view);
                p.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_FULLSCREEN);
                p.getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
                if(c.on("dim"))view.setAlpha(.42f);
                p.show();panel=p;board=view;return;
            }catch(WindowManager.InvalidDisplayException ignored){}
        }
        dismiss();
    }
    public void onDisplayAdded(int id){if(sampler!=null)updateDisplay();}
    public void onDisplayRemoved(int id){if(sampler!=null)updateDisplay();}
    public void onDisplayChanged(int id){if(sampler!=null)updateDisplay();}

    private final class Board extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final Typeface big=getResources().getFont(R.font.bebas_neue);
        final Typeface small=getResources().getFont(R.font.dm_mono);
        Board(Context ctx) {
            super(ctx);
            setBackgroundColor(INK);
            setContentDescription("Liberty Native game performance");
        }
        void text(Canvas a,String value,float x,float y,float size,int color,Typeface face,float width){
            paint.setTextSize(size);paint.setTypeface(face);paint.setColor(color);
            float w=paint.measureText(value);
            if(w>width)paint.setTextSize(size*width/w);
            a.drawText(value,x,y,paint);
        }
        void metric(Canvas a,String title,String value,float x,float y,int color){
            text(a,title,x,y,12,SOFT,small,141);
            text(a,value,x,y+35,34,color,big,142);
        }
        @Override protected void onDraw(Canvas a){
            float k=Math.min(getWidth()/520f,getHeight()/390f);
            a.save();
            a.translate((getWidth()-520*k)/2,(getHeight()-390*k)/2);
            a.scale(k,k);
            paint.setColor(PANEL);
            a.drawRect(0,0,520,56,paint);
            text(a,"LIBERTY NATIVE",22,37,26,ACCENT,big,148);
            Snapshot d=data;
            if(d==null) {
                text(a,"Starting…",22,207,32,SOFT,big,455);
                a.restore();
                return;
            }
            text(a,c.name()+"  /  "+c.driver,183,33,13,WHITE,small,232);
            text(a,d.session,435,36,24,SOFT,big,68);
            boolean minimal=c.view==2;
            float top=minimal?150:92;
            text(a,"GAME FPS",23,top,15,SOFT,small,188);
            text(a,d.game,19,top+102,116,ACCENT,big,192);
            metric(a,d.paired?"GENERATED FPS":d.primary,d.paired?d.generated:d.temperature,260,top+4,WHITE);
            metric(a,d.paired?"SUBMITTED FPS":"DISPLAY",d.paired?d.submitted:d.refresh,260,top+69,WHITE);
            if(!minimal){
                paint.setColor(RULE);
                a.drawRect(22,218,498,219,paint);
                float y=c.view==1?249:269;
                metric(a,"BATTERY",d.battery,23,y,WHITE);
                metric(a,"FREE RAM",d.free,189,y,WHITE);
                metric(a,d.paired?d.primary:"THERMAL",d.paired?d.temperature:d.state,354,y,d.hot?ALERT:WHITE);
                if(c.view==1) {
                    metric(a,"CPU AVG",d.cpu,23,332,WHITE);
                    metric(a,"GPU",d.gpu,189,332,WHITE);
                    metric(a,"BATTERY TEMP",d.batteryTemp,354,332,WHITE);
                }else{
                    text(a,d.paired?"LSFG 2×   /   "+d.state:"Native frames",23,363,15,d.hot?ALERT:SOFT,small,470);
                }
            }
            a.restore();
        }
    }
}
