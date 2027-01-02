package com.libertyrecomp;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import android.content.ContentResolver;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.view.InputDevice;
import android.view.MotionEvent;
import java.util.function.IntConsumer;
import static com.libertyrecomp.ReleaseMenu.*;
import static com.libertyrecomp.GameBuild.State;

/** Controller and touch share one navigation model. A separate process owns each game session. */
public final class LauncherActivity extends Activity implements ReleaseMenu.Input {
    private static final String TAG="LibertyLauncher",GAME_PROCESS_SUFFIX=":game";
    private static final int REQUEST_DRIVER_ZIP=1,REQUEST_SOURCE=10,DLL=20,DLL_FOLDER=21;
    private static final long MAX_DRIVER_BYTES=256L<<20;
    private enum Page { HOME,FILES,GRAPHICS,FRAMES,LSFG,SETTINGS,DRIVERS,CUSTOM,ABOUT,COCOON,STORAGE,HELP }
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final int[] positions=new int[Page.values().length];
    private final String[] sources=new String[4];
    private final List<IntConsumer> actions=new ArrayList<>();
    private final Runnable poll=this::monitor;
    private Page page=Page.HOME,helpParent=Page.FILES;
    private ReleaseMenu menu;
    private Model model;
    private File mDataRoot;
    private State state=State.MISSING;
    private FrameOptions frames,draft;
    private GraphicsLaunchPolicy.Preset graphic;
    private LsfgStore lsfg;
    private CrashReports.Report mCrash;
    private int stick,customStart,storageStart,progress=-1;
    private boolean checked,shortcutPending,hasFrames,checking,installing;
    private boolean useIso,canLink,linked;
    private String issue="",operation="",description="";
    private String dialog,detail,yes;
    private int decision;
    private Runnable accepted;
    private CancellationSignal cancellation;
    private final String[] sourceNames={"Disc image","Title Update 8","The Lost and Damned","The Ballad of Gay Tony"};
    private final String[] sourceTips={
        "Choose the USA Xbox 360 retail 1.00 ISO. Keep it available until setup finishes.",
        "Select the update package for Media ID 6AC07221, its ZIP, or the matching default.xexp.",
        "Optional. Choose your episode package to install it with the game or add it later.",
        "Optional. Choose your episode package to install it with the game or add it later."};

    private SharedPreferences options(){return getSharedPreferences("thor",MODE_PRIVATE);}
    private GraphicsLaunchPolicy.Preset preset(){
        return GraphicsLaunchPolicy.Preset.from(options().getString(GraphicsLaunchPolicy.PRESET,"ORIGINAL"));
    }
    @Override protected void onCreate(Bundle saved){
        super.onCreate(saved);
        Intent launch=getIntent();
        if(!isTaskRoot()&&launch!=null&&Intent.ACTION_MAIN.equals(launch.getAction())&&launch.hasCategory(Intent.CATEGORY_LAUNCHER)){
            finish();return;
        }
        shortcutPending=saved==null&&launch!=null&&"com.mubemu.libertynative.PLAY".equals(launch.getAction());
        mDataRoot=ThorStorage.selected(this);
        lsfg=new LsfgStore(getNoBackupFilesDir().toPath());
        frames=FrameOptions.read(getFilesDir().toPath());
        if(saved!=null&&mDataRoot.getAbsolutePath().equals(saved.getString("volume"))){
            useIso=saved.getBoolean("useIso");
            canLink=saved.getBoolean("canLink");
            String[] picks=saved.getStringArray("sources");
            if(picks!=null&&picks.length==sources.length)System.arraycopy(picks,0,sources,0,picks.length);
            try{page=Page.valueOf(saved.getString("page","HOME"));}catch(IllegalArgumentException ignored){}
            positions[page.ordinal()]=saved.getInt("row",0);
            if(page==Page.FRAMES||page==Page.LSFG)draft=frames;
            if(page==Page.GRAPHICS)graphic=preset();
        }
        menu=new ReleaseMenu(this,this);
        setContentView(menu);menu.requestFocus();hideSystemBars();
        publishShortcut();
        redraw();
    }
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        if("com.mubemu.libertynative.PLAY".equals(intent.getAction()))shortcutPending=true;
    }
    @Override protected void onSaveInstanceState(Bundle out){
        out.putBoolean("useIso",useIso);out.putBoolean("canLink",canLink);
        out.putString("volume",mDataRoot.getAbsolutePath());out.putStringArray("sources",sources);
        out.putString("page",page.name());out.putInt("row",positions[page.ordinal()]);
        super.onSaveInstanceState(out);
    }
    @Override protected void onResume(){
        super.onResume();
        if(menu==null)return;
        frames=FrameOptions.read(getFilesDir().toPath());applyPendingOverlay();
        if(installing||Installer.running()||Installer.hasResult())monitor();
        else if(!busy())refresh();
    }
    @Override public void onWindowFocusChanged(boolean yes){
        super.onWindowFocusChanged(yes);if(yes)hideSystemBars();
    }
    @Override protected void onDestroy(){
        if(cancellation!=null)cancellation.cancel();
        worker.shutdownNow();main.removeCallbacksAndMessages(null);super.onDestroy();
    }
    private boolean alive(){return !isFinishing()&&!isDestroyed();}
    private boolean busy(){return installing||!operation.isEmpty();}
    private boolean mounted(){return ThorStorage.mounted(this).contains(mDataRoot);}
    private boolean volumeReady(){
        if(mounted())return true;
        open(Page.STORAGE);return false;
    }
    private void refresh(){
        if(checking||busy())return;
        File root=mDataRoot;checking=true;
        worker.execute(()->{
            boolean valid=false;
            try{lsfg.verify();valid=true;}catch(IOException|RuntimeException ignored){}
            State result=State.MISSING;String error="";boolean readsIso=false;
            try{
                if(ThorStorage.mounted(this).contains(root)){
                    result=GameBuild.inspect(this,root);
                    if(result!=State.MISSING)readsIso=!LinkedIso.identifier(GameBuild.game(root)).isEmpty();
                }
                else error="Reconnect the selected storage or choose a new location.";
            }catch(Exception e){error=problem(e);}
            final boolean fromDisc=readsIso;final State next=result;final String reason=error;final boolean available=valid;
            main.post(()->{
                if(!alive())return;
                checking=false;
                if(!root.equals(mDataRoot)||installing){refresh();return;}
                checked=true;linked=fromDisc;state=next;issue=reason;hasFrames=available;
                redraw();
                if(shortcutPending&&!busy()){
                    shortcutPending=false;
                    if(state.playable()&&dialog==null)play();else open(Page.FILES);
                }
            });
            CrashReports.Report report=CrashReports.collect(this,root);
            main.post(()->{
                if(alive()&&root.equals(mDataRoot)){mCrash=report;if(page==Page.ABOUT)redraw();}
            });
        });
    }
    private static String problem(Throwable error){
        String msg=error.getMessage();
        if(msg==null||msg.trim().isEmpty())return "Check the selected file and free storage, then try again.";
        return msg.replaceAll("[\\r\\n]+"," ").trim();
    }
    private void confirm(String title,String copy,String button,Runnable action){
        dialog=title;detail=copy;yes=button;accepted=action;decision=action==null?0:1;redraw();
    }
    private void info(String title,String copy){confirm(title,copy,"OK",null);}
    private void closeDialog(){accepted=null;dialog=null;redraw();}
    private void open(Page next){
        if(page==Page.HOME&&next!=Page.HOME)shortcutPending=false;
        if(next==Page.FILES&&page==Page.HOME&&canCompile())positions[next.ordinal()]=2;
        if(next==Page.GRAPHICS){
            graphic=preset();positions[next.ordinal()]=graphic.ordinal();
        }
        if(next==Page.FRAMES&&page!=Page.LSFG)draft=frames;
        if(next==Page.HELP)helpParent=page;
        if(next==Page.CUSTOM)customStart=0;
        if(next==Page.STORAGE)storageStart=0;
        page=next;redraw();
    }
    private Entry row(String name,String value,String hint,Runnable action){
        actions.add(direction->action.run());return model.add(name,value,hint);
    }
    private Entry row(String name,String hint,Runnable action){return row(name,"",hint,action);}
    private Entry option(String name,String value,String hint,IntConsumer action){
        actions.add(action);return model.add(name,value,hint).adjustable();
    }
    private void heading(String title,String caption,String summary){
        model.title=title;model.caption=caption;model.summary=summary;
    }
    private int selected(){
        if(model==null||model.rows.isEmpty())return 0;
        return Math.max(0,Math.min(model.rows.size()-1,dialog!=null?decision:busy()?0:positions[page.ordinal()]));
    }
    private String frameLabel(FrameOptions f){
        return f.wantsFrames()&&hasFrames?f.value(FrameOptions.Option.RATE):"Native "+f.rate();
    }
    private String driverLabel(){
        String mode=currentDriverMode();
        return mode.equals(DriverSelection.BUILTIN)?MubEmu360.LABEL:
                mode.startsWith(DriverBridge.CUSTOM_PREFIX)?mode.substring(DriverBridge.CUSTOM_PREFIX.length()):"System driver";
    }
    private String summary(){return preset().label+"    /    "+frameLabel(frames)+"    /    "+driverLabel();}
    private void redraw(){
        if(!alive()||menu==null)return;
        model=new Model();actions.clear();model.id=page.name();
        if(dialog!=null){
            model.id="notice";model.title=dialog;model.intro=detail;model.status="Liberty Native";
            row(yes,accepted==null?"Return to the menu.":"Confirm this choice.",()->{
                Runnable run=accepted;closeDialog();if(run!=null)run.run();
            });
            if(accepted!=null)row("Cancel","Keep the current selection.",this::closeDialog);
        }else if(busy())waiting();
        else switch(page){
            case HOME:home();break;
            case FILES:files();break;
            case FRAMES:framePage();break;
            case GRAPHICS:graphics();break;
            case LSFG:lossless();break;
            case SETTINGS:settings();break;
            case DRIVERS:drivers();break;
            case CUSTOM:custom();break;
            case STORAGE:storage();break;
            case COCOON:cocoon();break;
            case HELP:help();break;
            case ABOUT:about();break;
        }
        menu.show(model,selected());
    }
    private void home(){
        model.cover=true;model.caption=state.playable()?"Ready to play":canCompile()?"Game installed":"First setup";
        model.summary=summary();
        boolean picked=sources[0]!=null||sources[1]!=null;
        String primary=state.playable()?"Play game":canCompile()?buildLabel():picked?"Continue setup":"Select ISO";
        String tip=state.playable()?"Launch Grand Theft Auto IV with your saved settings.":
                canCompile()?"Finish compiling on this device. Your installed game files are ready.":
                "Choose your USA Xbox 360 disc image and Title Update 8. Liberty builds the game on this device.";
        row(primary,issue.isEmpty()?tip:issue,()->{
            if(!volumeReady())return;
            if(!checked){toast("Checking your installation.");return;}
            if(!issue.isEmpty()){open(Page.FILES);info("Setup",issue);return;}
            if(state.playable())play();
            else if(canCompile())start(true);
            else{open(Page.FILES);if(sources[0]==null)pick(REQUEST_SOURCE);}
        });
        row("Graphics","Choose one of three graphics presets. Changes apply at the next launch.",()->open(Page.GRAPHICS));
        row("Frame generation","Choose your frame rate, set up LSFG and adjust motion quality.",()->open(Page.FRAMES));
        row("Game files","Install the game and optional episodes or change the storage location.",()->open(Page.FILES));
        row("Drivers","Choose the Vulkan driver used when the game starts.",()->open(Page.DRIVERS));
        row("Settings","Manage the FPS overlay and the second display.",()->open(Page.SETTINGS));
        row("About","View setup help, version details and credits.",()->open(Page.ABOUT));
        row("Add to Cocoon","Create a shortcut to launch the game with your saved settings.",()->open(Page.COCOON));
    }
    private boolean canCompile(){return state==State.BUILD||state==State.RESUME;}
    private String buildLabel(){return state==State.RESUME?"Resume build":"Build game";}
    private String volumeName(){return ThorStorage.primary(this).equals(mDataRoot)?"Internal storage":"SD card";}
    private static String free(File path){
        return String.format(Locale.getDefault(),"%.1f GB free",path.getUsableSpace()/1e9);
    }
    private void files(){
        boolean present=state!=State.MISSING,volume=mounted();
        boolean base=sources[0]!=null||sources[1]!=null,episodes=sources[2]!=null||sources[3]!=null;
        boolean required=sources[0]!=null&&sources[1]!=null;
        heading("Game files",volume?volumeName()+"   /   "+free(mDataRoot):"Storage unavailable",
                "USA retail 1.00    /    Title Update 8    /    "+TitleUpdate.MEDIA);
        model.intro=required?"Ready to install":!issue.isEmpty()?issue:sources[0]!=null?"Choose Title Update 8":
                sources[1]!=null?"Choose your disc image":state.playable()?"Ready to play":canCompile()?"Game installed":
                "Choose your game files";
        for(int n=0;n<2;n++)source(n,present,volume);
        boolean readyToInstall=required||present&&!base;
        String action=base||!present?"Install and build":episodes?"Install episodes":canCompile()?buildLabel():"Play game";
        row(action,base&&useIso?"Read game data directly from this ISO. Keep the file in place and the drive connected.":
            base||!present?"Copy the disc and install the update. Keep the app open while the game builds.":
            episodes?"Add the selected episodes without changing the base game.":canCompile()?
            "Compile the installed files. You can pause and resume this step.":"Start the game.",
            ()->{
                if(!volumeReady())return;
                if(base||!present){
                    if(!required){pick(REQUEST_SOURCE+(sources[0]==null?0:1));return;}
                    if(present)confirm("Reinstall game","Replace the installed game with this disc and update? Your saves and settings will stay in place.","Reinstall",()->start(false));
                    else start(false);
                }else if(episodes)start(false);
                else if(canCompile())start(true);
                else play();
            }).disabled(!volume||!checked||(!issue.isEmpty()&&!required)||!readyToInstall);
        if(canLink&&sources[0]!=null)row("Install mode",useIso?"Use ISO in place":"Copy files",
                useIso?"Faster setup. The ISO must stay in place whenever you play. Select to copy files instead.":
                       "Copy all game files. Select to skip the large copy and play from the ISO.",
                ()->{useIso=!useIso;redraw();});
        for(int n=2;n<4;n++)source(n,false,volume);
        row("Install location",volume?volumeName():"Unavailable","Store game data internally or on a mounted SD card. Saves and the compiler stay internal.",()->open(Page.STORAGE));
        if(base||episodes)row("Clear selection","Remove the temporary copies and keep your original files.",()->{
            clearPicks();positions[page.ordinal()]=0;redraw();
        });
        if(state.playable()&&!base&&!episodes&&state!=State.LEGACY)row("Rebuild game","Compile again from installed files. Your current build stays available until the new one is ready.",
                ()->confirm("Rebuild game","Compile again from your installed files? You can pause during compilation.","Rebuild",()->start(true)));
        row("Setup help","Check the required disc, update and free space.",()->open(Page.HELP));
    }
    private void source(int n,boolean present,boolean volume){
        boolean selected=sources[n]!=null;
        boolean replacing=sources[0]!=null||sources[1]!=null;
        boolean installed=present&&!replacing;
        String status=selected?"Selected":installed?"Installed":n<2?"Required":"Optional";
        if(n==0&&installed&&linked)status="Linked ISO";
        row(sourceNames[n],status,n==0&&installed&&linked?"Keep the original ISO accessible to play. Select to replace it.":sourceTips[n],()->pick(REQUEST_SOURCE+n)).checked(selected||installed).disabled(!volume);
    }
    private void clearPicks(){
        File root=mDataRoot;String[] old=sources.clone();Arrays.fill(sources,null);
        canLink=useIso=false;
        worker.execute(()->SafSourceCopy.discardCopies(root,old));
    }
    private void storage(){
        heading("Install location","Game data only","Saves stay in internal storage");
        model.intro="Changing locations leaves the existing files in place. Select the old location to use them again.";
        List<File> roots=ThorStorage.mounted(this);
        if(storageStart>=roots.size())storageStart=0;
        for(int i=storageStart;i<Math.min(storageStart+7,roots.size());i++){
            File root=roots.get(i);
            row(i==0?"Internal storage":"SD card "+i,free(root),"Use this location for new installs. Switching clears pending file selections.",()->{
                if(!root.equals(mDataRoot)){
                    clearPicks();mDataRoot=root;options().edit().putString("volume",root.getAbsolutePath()).apply();
                    state=State.MISSING;checked=false;issue="";mCrash=null;refresh();
                }
                open(Page.FILES);
            }).checked(root.equals(mDataRoot));
        }
        if(roots.size()>7)row("More locations","View more mounted locations.",()->{
            storageStart+=7;positions[page.ordinal()]=0;redraw();
        });
    }
    private void help(){
        heading("Setup help","Xbox 360   /   USA","Select a step for details");
        row("1. Select ISO","Use your original USA retail 1.00 disc image. The Xbox 360 media ID is 6AC07221.",()->open(Page.FILES));
        row("2. Select Title Update 8","Choose the matching package, ZIP or default.xexp. Other updates cannot be used.",()->open(Page.FILES));
        row("3. Install and build","Keep 1.5 GB free internally. Copy files needs space for the game. Use ISO in place skips the copy when available.",()->open(Page.FILES));
        row("4. Play game","Keep the app open until setup completes. The next launch uses the saved build.",()->open(Page.HOME));
    }
    private void graphics(){
        heading("Graphics","Applies next launch","Choose a preset    ·    Save with Apply");
        model.editor=true;
        model.intro="Graphics preset";
        for(GraphicsLaunchPolicy.Preset item:GraphicsLaunchPolicy.Preset.values()){
            row(item.label,graphic==item?"Selected":"",item.description,()->{
                graphic=item;redraw();
            }).checked(item==graphic);
        }
    }
    private String tip(FrameOptions.Option o){
        switch(o){
            case RATE:
                if(!draft.wantsFrames())return "Render each frame in game. Native 60 needs more GPU power.";
                if(!hasFrames)return "Add Lossless.dll to use LSFG. Until then the game runs at a native "+draft.rate()+" FPS target.";
                return draft.rate()+" game frames plus "+draft.rate()+" generated frames target "+draft.output(true)+" FPS."+(draft.rate()==60?" Requires a 120 Hz display.":"");
            case PACE:return "Synced spaces output evenly. Low latency submits the next original frame slightly earlier.";
            case LEAD:return "Reserve time before presentation. A shorter lead can reduce delay or cause uneven motion.";
            case FLOW:return "Higher scale keeps more detail when estimating motion between frames.";
            case QUALITY:return "Quality favors motion detail. Performance reduces GPU work.";
            case HISTORY:return "Strict discards old motion data sooner after a long frame.";
            case GUARD:return "Reduce double images around moving edges.";
            default:return "";
        }
    }
    private void framePage(){
        heading("Frame\ngeneration","Applies next launch","Left / right to adjust    ·    Save with Apply");
        model.editor=true;
        model.intro=draft.wantsFrames()&&!hasFrames?"LSFG unavailable   /   Native "+draft.rate()+" fallback":frameLabel(draft)+" target";
        for(FrameOptions.Option o:FrameOptions.Option.values()){
            option(o.label,draft.value(o),tip(o),d->{
                draft=draft.with(o,Math.floorMod(draft.get(o)+d,o.choices.length));redraw();
            }).disabled(!draft.adjustable(o));
        }
        row("LSFG data",hasFrames?"Ready":"Add file","Import the supported data from your own copy of Lossless Scaling.",()->open(Page.LSFG));
    }
    private void lossless(){
        heading("LSFG data",hasFrames?"Ready":"Optional","Lossless Scaling    /    Local import");
        row("Choose Lossless.dll","Select the file from your copy of Lossless Scaling. The app checks the data before use.",()->pick(DLL));
        row("Choose folder","Select a folder containing a single Lossless.dll.",()->pick(DLL_FOLDER));
        row("Remove data","Delete the private LSFG data. The original file remains in place.",()->
            confirm("Remove LSFG","Remove the app's private copy? Your original file stays in place.","Remove",()->importFrames(null,false))).disabled(!lsfg.exists());
    }
    @Override public void defaults(){
        if(dialog!=null||busy())return;
        if(page==Page.GRAPHICS)graphic=GraphicsLaunchPolicy.Preset.ORIGINAL;
        else if(page==Page.FRAMES)draft=new FrameOptions();
        else return;
        positions[page.ordinal()]=0;redraw();
    }
    @Override public void apply(){
        if(dialog!=null||busy())return;
        if(page==Page.FRAMES){
            if(!draft.save(getFilesDir().toPath())){info("Frame settings","Could not save frame settings. Check internal storage.");return;}
            frames=draft;
        }else if(page==Page.GRAPHICS)options().edit().putString(GraphicsLaunchPolicy.PRESET,graphic.name()).apply();
        else return;
        open(Page.HOME);
    }
    private void toggle(String key,String name,String hint){
        boolean on=options().getBoolean(key,false);
        option(name,on?"On":"Off",hint,d->{options().edit().putBoolean(key,!on).apply();redraw();});
    }
    private void values(String key,String name,String hint,String... labels){
        int index=Math.floorMod(options().getInt(key,0),labels.length);
        option(name,labels[index],hint,d->{
            options().edit().putInt(key,Math.floorMod(index+d,labels.length)).apply();redraw();
        });
    }
    private void settings(){
        heading("Settings","Display","Changes are saved automatically");
        toggle("overlay","FPS overlay","Show performance information over the game.");
        toggle("radar","Second display","Show the companion view on a supported second screen.");
        values("view","Panel layout","Choose the information shown on the second screen.","Compact","Detailed","Minimal");
        values("hz","Panel refresh","Adjust how often the companion view updates.","2 Hz","4 Hz","1 Hz");
        toggle("dim","Dim panel","Reduce the brightness of the second display.");
    }
    private void drivers(){
        String current=currentDriverMode();
        heading("Drivers","Vulkan","Current    /    "+driverLabel());
        row("System driver","Use the graphics driver included with your device.",()->selectDriver(DriverBridge.SYSTEM)).checked(current.equals(DriverBridge.SYSTEM));
        boolean supported=DriverBridge.bundledSupported();
        row(MubEmu360.LABEL,supported?"Built in":"Unavailable",
                supported?"Use the bundled Mesa driver for Adreno 740.":"Requires Adreno 740, Android 12 or later and 4 KB memory pages.",
                ()->selectDriver(DriverSelection.BUILTIN)).checked(current.equals(DriverSelection.BUILTIN)).disabled(!supported);
        row("Installed drivers","Select a driver you imported from a ZIP.",()->open(Page.CUSTOM));
        row("Import driver ZIP","Choose a driver package you trust. After import, select it in Installed drivers.",()->pick(REQUEST_DRIVER_ZIP));
        if(supportsVerifiedTurnipZ())row("Download TurnipZ","0.5.0","Download and verify the supported driver package.",()->
                confirm("Download driver","Download TurnipZ 0.5.0 and check it before adding it to Installed drivers?","Download",this::download));
        if(current.startsWith(DriverBridge.CUSTOM_PREFIX))row("Remove selected driver","Return to the system driver and remove this package.",()->{
            String name=current.substring(DriverBridge.CUSTOM_PREFIX.length());
            confirm("Remove driver","Remove "+name+" and select the system driver?","Remove",()->{
                if(!current.equals(currentDriverMode())||!writeDriverMode(DriverBridge.SYSTEM))return;
                if(DriverSelection.validBasename(name))deleteRecursively(new File(customRoot(),name));
                redraw();
            });
        });
    }
    private void selectDriver(String mode){if(writeDriverMode(mode))redraw();}
    private void custom(){
        heading("Installed drivers","Imported packages","Current    /    "+driverLabel());
        File[] dirs=customRoot().listFiles(f->DriverSelection.validBasename(f.getName())&&f.isDirectory()&&
                !java.nio.file.Files.isSymbolicLink(f.toPath())&&hasLibrary(f));
        if(dirs==null||dirs.length==0){
            model.intro="No drivers imported yet. Choose a compatible ZIP to add one.";
            row("Import driver ZIP","Choose a driver package you trust.",()->pick(REQUEST_DRIVER_ZIP));return;
        }
        Arrays.sort(dirs);
        int count=dirs.length;
        if(customStart>=count)customStart=0;
        model.intro=count+" installed";
        for(int i=customStart;i<Math.min(customStart+7,count);i++){
            String name=dirs[i].getName(),mode=DriverBridge.CUSTOM_PREFIX+name;
            boolean pinned=name.equals(VerifiedTurnipZ.DIRECTORY);
            row(pinned?"TurnipZ 0.5.0":name,"Use this driver at the next launch.",()->{
                if(writeDriverMode(mode))open(Page.DRIVERS);
            }).checked(mode.equals(currentDriverMode())).disabled(pinned&&!supportsVerifiedTurnipZ());
        }
        if(count>7)row(customStart+7<count?"Next page":"First page","Browse more installed packages.",()->{
            customStart+=7;positions[page.ordinal()]=0;redraw();
        });
    }
    private void cocoon(){
        heading("Add to Cocoon","Quick launch","Liberty Native");
        ComponentName game=new ComponentName(this,"com.libertyrecomp.CocoonGame");
        PackageManager pm=getPackageManager();
        boolean visible=pm.getComponentEnabledSetting(game)==PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        model.intro="Show the game in Cocoon's Android apps list or pin a shortcut to your home screen.";
        row("Cocoon app icon",visible?"Shown":"Hidden","Toggle the separate game shortcut for Android launchers.",()->{
            pm.setComponentEnabledSetting(game,visible?PackageManager.COMPONENT_ENABLED_STATE_DEFAULT:
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,PackageManager.DONT_KILL_APP);
            redraw();
        });
        row("Pin shortcut","Add Play to your Android home screen.",()->{
            ShortcutManager sm=getSystemService(ShortcutManager.class);
            if(sm==null||!sm.isRequestPinShortcutSupported()||!sm.requestPinShortcut(gameShortcut(),null))
                info("Pin shortcut","Your launcher cannot pin this shortcut. Turn on the Cocoon app icon instead.");
        });
    }
    private void about(){
        heading("Liberty Native","Version 1.1.1","mubemu    /    Android ARM64");
        row("Setup help","Check disc compatibility, the title update and free space requirements.",()->open(Page.HELP));
        row("Project on GitHub","Open the source, build instructions and releases.",()->{
            try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://github.com/mubemu/Liberty-Native")));}
            catch(RuntimeException unavailable){toast("No browser available.");}
        });
        row("Credits","View project credits and license information.",()->info("Credits",
                "Liberty Native by mubemu. Built with ReXGlue, SDL, LLVM and Mesa. Barlow by Jeremy Tribby. See GitHub for credits, source and licenses. Game data and Lossless Scaling are supplied separately by the player."));
        if(mCrash!=null){
            row("Share crash report",mCrash.headline,this::shareCrash);
            row("Dismiss report","Hide the last crash notification.",()->{CrashReports.dismiss(this,mCrash);mCrash=null;redraw();});
        }
    }
    private void waiting(){
        boolean copying=installing&&Installer.copying();
        GameBuild.Update build=installing?GameBuild.status:null;
        GameBuild.Update update=copying?null:build;
        model.id="working";model.waiting=true;
        model.title=installing?update==null?"Installing":"Building game":operation;
        model.caption=installing?"On this device":"Liberty Native";
        model.status=installing?"Keep Liberty Native open until setup finishes.":"Keep this screen open.";
        model.progress=progress;model.intro=description;
        if(installing){
            boolean stopping=Installer.stopping();
            model.summary=stopping?"Stopping safely…":update==null?"Copying your game files":"Completed work is saved on pause";
            if(copying&&build!=null&&!stopping){
                model.summary=build.label+(build.total>0?"    "+build.done+" / "+build.total:"");
            }
            if(update!=null){
                model.intro=update.label;
                if(update.total>0)model.intro+="    "+update.done+" / "+update.total;
                model.progress=update.total>0?(int)(1000L*update.done/update.total):-1;
            }
            if(!stopping&&(update==null||!update.finishing)){
                model.action=update==null?"Cancel":"Pause";
                row(update==null?"Cancel installation":"Pause build","Stop after the current step.",()->{Installer.cancel();redraw();});
            }
        }else if(cancellation!=null&&!cancellation.isCanceled()){
            model.action="Cancel";row("Cancel","Stop reading this document.",()->{cancellation.cancel();redraw();});
        }
    }
    private void start(boolean resume){
        if(busy()||!volumeReady())return;
        if(gameProcessRunning()){info("Game open","Close the game before modifying the installation.");return;}
        if(!Installer.start(getApplicationContext(),resume?null:sources[0],resume?null:sources[1],
                resume?null:sources[2],resume?null:sources[3],mDataRoot,!resume&&canLink&&useIso&&sources[0]!=null)){
            info("Setup","The installer is unavailable. Close Liberty Native and open it again.");return;
        }
        monitor();
    }
    private void monitor(){
        main.removeCallbacks(poll);
        if(!alive())return;
        installing=Installer.running();menu.setKeepScreenOn(installing);progress=-1;
        if(installing){
            description="Preparing game files";
            long[] p=Installer.progress();
            if(p!=null&&p.length>=2&&p[1]>0){
                progress=(int)Math.min(1000L,p[0]*1000L/p[1]);
                description=String.format(Locale.getDefault(),"Installing files    %.2f / %.2f GB",p[0]/1e9,p[1]/1e9);
            }
            redraw();main.postDelayed(poll,300);return;
        }
        String result=Installer.takeResult();
        if(Installer.installed()){Arrays.fill(sources,null);canLink=useIso=false;}
        // A completed install may have replaced an older game or only added an episode.
        // Re-read the verified state from storage before offering Play.
        state=State.MISSING;
        checked=false;positions[Page.HOME.ordinal()]=0;
        if(result==null||result.isEmpty())open(Page.HOME);
        else{
            open(Page.FILES);
            if(Installer.stopping())toast(result);else info("Setup stopped",result);
        }
        refresh();
    }
    private void begin(String title,String text){
        operation=title;description=text;progress=-1;menu.setKeepScreenOn(true);redraw();
    }
    private void end(){
        operation=description="";progress=-1;cancellation=null;menu.setKeepScreenOn(false);redraw();
    }
    @SuppressWarnings("deprecation")
    private void pick(int request){
        if(busy())return;
        boolean folder=request==DLL_FOLDER;
        Intent intent=new Intent(folder?Intent.ACTION_OPEN_DOCUMENT_TREE:Intent.ACTION_OPEN_DOCUMENT);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(request==REQUEST_SOURCE)intent.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if(!folder)intent.addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,false);
        try{startActivityForResult(intent,request);}
        catch(RuntimeException ex){info("File picker","Android could not open a file picker. Enable the system Files app and try again.");}
    }
    @Override protected void onActivityResult(int request,int code,Intent data){
        super.onActivityResult(request,code,data);
        if(code!=RESULT_OK||busy())return;
        Uri file=singleSource(data);
        if(file==null||!"content".equals(file.getScheme())){info("Choose a file","Select one document using the Android file picker.");return;}
        if(request>=REQUEST_SOURCE&&request<REQUEST_SOURCE+4)stage(request-REQUEST_SOURCE,file,
                (data.getFlags()&Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)!=0);
        else if(request==DLL||request==DLL_FOLDER)importFrames(file,request==DLL_FOLDER);
        else if(request==REQUEST_DRIVER_ZIP)runImport("Importing driver",()->importDriver(file));
    }
    private void stage(int index,Uri file,boolean persistent){
        if(!volumeReady())return;
        File root=mDataRoot;
        CancellationSignal stop=new CancellationSignal();cancellation=stop;
        begin("Checking file",sourceNames[index]);
        worker.execute(()->{
            try{
                if(!Installer.load(this))throw new IOException("This device could not load the ARM64 installer.");
                SafSourceCopy.Selection pick=SafSourceCopy.stage(this,root,index,file,stop,stop::isCanceled,
                    label->main.post(()->{
                        if(!alive()||cancellation!=stop)return;
                        description=label;
                        int at=label.lastIndexOf(' ');
                        if(at>=0&&label.endsWith("%")){
                            try{progress=Integer.parseInt(label.substring(at+1,label.length()-1))*10;}
                            catch(NumberFormatException ignored){}
                        }else progress=-1;
                        redraw();
                    }));
                boolean valid=index!=0||pick.inspection!=null&&pick.inspection.supported;
                if(!valid)SafSourceCopy.discardCopies(root,new String[]{pick.source});
                main.post(()->{
                    if(!alive())return;
                    end();
                    if(index==0){
                        canLink=valid&&persistent&&pick.source.startsWith("content://");
                        useIso=false;
                    }
                    if(!valid){
                        sources[index]=null;
                        String why=pick.inspection==null?"":pick.inspection.summary;
                        info("Check disc image",why.isEmpty()?"Select a USA Xbox 360 retail 1.00 ISO.":why);
                    }else{
                        String previous=sources[index];
                        if(index==0&&pick.source.startsWith("content://")&&previous!=null&&!previous.startsWith("content://"))
                            worker.execute(()->SafSourceCopy.discardCopies(root,new String[]{previous}));
                        sources[index]=pick.source;
                        positions[Page.FILES.ordinal()]=sources[0]!=null&&sources[1]==null?1:sources[0]==null&&state==State.MISSING?0:2;
                        open(Page.FILES);
                    }
                    refresh();
                });
            }catch(Exception e){
                main.post(()->{
                    if(!alive())return;
                    end();if(!stop.isCanceled())info("Check file",problem(e));refresh();
                });
            }
        });
    }
    private interface ImportJob{String run()throws Exception;}
    private void runImport(String title,ImportJob work){
        begin(title,"Checking and saving the selected data.");
        worker.execute(()->{
            try{
                String result=work.run();
                main.post(()->{if(alive()){end();refresh();toast(result);}});
            }catch(Exception e){
                main.post(()->{if(alive()){end();info("Import failed",problem(e));refresh();}});
            }
        });
    }
    private void importFrames(Uri file,boolean tree){
        runImport("LSFG data",()->{
            if(file==null){lsfg.remove();return "Private LSFG data removed.";}
            ContentResolver resolver=getContentResolver();
            try(InputStream in=resolver.openInputStream(tree?locate(resolver,file):file)){
                if(in==null)throw new IOException("Android could not open Lossless.dll.");
                lsfg.install(in);
            }catch(LsfgStore.Invalid wrong){throw new IOException("Choose a supported Lossless.dll from your own installation.");}
            return "LSFG data ready.";
        });
    }
    private void download(){
        runImport("Getting driver",()->{
            try{VerifiedTurnipZ.downloadAndInstall(customRoot().toPath());}
            catch(Exception failed){throw new IOException("Driver download or verification failed. Your current driver is unchanged.");}
            return "Verified TurnipZ added to Installed drivers.";
        });
    }
    private void play(){
        if(busy()||!volumeReady()||!state.playable())return;
        if(!gameProcessRunning()&&DriverStartup.incomplete(this,currentDriverMode())){
            confirm("Driver startup","The previous driver did not finish starting. Use the system driver for one launch? Your choice stays saved.","Use System once",()->launchReady(true));
            return;
        }
        launchReady(false);
    }
    private void launchReady(boolean systemOnce){
        begin("Starting game","Checking this installation.");
        File root=mDataRoot;
        worker.execute(()->{
            try{
                State verified=GameBuild.inspect(this,root);
                if(!verified.playable())throw new IOException("The installation changed. Check Game files and finish setup.");
                stopGameProcess();
                main.post(()->{
                    if(!alive())return;
                    end();
                    Intent intent=new Intent(this,LibertyActivity.class);
                    intent.putExtra("thorRoot",root.getAbsolutePath());
                    intent.putExtra(DriverStartup.SYSTEM_ONCE,systemOnce);
                    Overdrive.pack(intent,options());
                    intent.putExtra("cap",frames.cap());intent.putExtra("lnRequestLSFG",frames.wantsFrames());
                    startActivity(intent);
                });
            }catch(Exception e){main.post(()->{if(alive()){end();info("Check game files",problem(e));refresh();}});}
        });
    }
    @Override public void choose(int index,int direction){
        if(index<0||index>=actions.size()||model.rows.get(index).disabled)return;
        if(!busy()&&dialog==null)positions[page.ordinal()]=index;
        actions.get(index).accept(direction);
    }
    @Override public void back(){
        if(dialog!=null){closeDialog();return;}
        if(busy())return;
        switch(page){
            case HOME:finish();break;
            case LSFG:open(Page.FRAMES);break;
            case CUSTOM:open(Page.DRIVERS);break;
            case STORAGE:open(Page.FILES);break;
            case HELP:open(helpParent);break;
            default:open(Page.HOME);break;
        }
    }
    @Override public void onBackPressed(){back();}
    private void move(int delta){
        if(busy()||model==null||model.rows.isEmpty())return;
        int index=selected();
        for(int i=0;i<model.rows.size();i++){
            index=Math.floorMod(index+delta,model.rows.size());
            if(!model.rows.get(index).disabled)break;
        }
        if(dialog!=null)decision=index;else positions[page.ordinal()]=index;
        redraw();
    }
    private void adjust(int delta){
        if(busy()||model==null||model.rows.isEmpty())return;
        if(page==Page.GRAPHICS&&dialog==null){
            move(delta);choose(selected(),delta);return;
        }
        if(model.rows.get(selected()).adjust)choose(selected(),delta);
        else if(dialog!=null)move(delta);
    }
    @Override public boolean dispatchKeyEvent(KeyEvent e){
        if(menu==null||model==null)return super.dispatchKeyEvent(e);
        boolean down=e.getAction()==KeyEvent.ACTION_DOWN&&!e.isCanceled();
        boolean first=down&&e.getRepeatCount()==0;
        switch(e.getKeyCode()){
            case KeyEvent.KEYCODE_DPAD_DOWN:if(down)move(1);break;
            case KeyEvent.KEYCODE_DPAD_UP:if(down)move(-1);break;
            case KeyEvent.KEYCODE_DPAD_LEFT:if(first)adjust(-1);break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:if(first)adjust(1);break;
            case KeyEvent.KEYCODE_ESCAPE:case KeyEvent.KEYCODE_BACK:case KeyEvent.KEYCODE_BUTTON_B:
                if(first)back();break;
            case KeyEvent.KEYCODE_BUTTON_X:case KeyEvent.KEYCODE_X:if(first)defaults();break;
            case KeyEvent.KEYCODE_BUTTON_START:
                if(first){if(model.editor)apply();else if(dialog==null&&page==Page.HOME&&!busy())choose(0,1);}
                break;
            case KeyEvent.KEYCODE_ENTER:case KeyEvent.KEYCODE_DPAD_CENTER:case KeyEvent.KEYCODE_BUTTON_A:
                if(first)choose(selected(),1);break;
            default:return super.dispatchKeyEvent(e);
        }
        return true;
    }
    @Override public boolean dispatchGenericMotionEvent(MotionEvent e){
        if(e.getActionMasked()!=MotionEvent.ACTION_MOVE||!e.isFromSource(InputDevice.SOURCE_JOYSTICK))
            return super.dispatchGenericMotionEvent(e);
        float x=e.getAxisValue(MotionEvent.AXIS_HAT_X),y=e.getAxisValue(MotionEvent.AXIS_HAT_Y);
        if(x==0&&y==0){x=e.getX();y=e.getY();}
        float power=Math.max(Math.abs(x),Math.abs(y));
        if(power<.36f)stick=0;
        if(power>=.65f){
            int active=Math.abs(y)>=Math.abs(x)?(y>0?1:-1):(x>0?2:-2);
            if(active!=stick){stick=active;if(Math.abs(active)==1)move(active);else adjust(active/2);}
        }
        return true;
    }
    private boolean gameProcessRunning() {
        ActivityManager manager = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        List<ActivityManager.RunningAppProcessInfo> processes =
                manager != null ? manager.getRunningAppProcesses() : null;
        if (processes == null) return false;
        String game = getPackageName() + GAME_PROCESS_SUFFIX;
        for (ActivityManager.RunningAppProcessInfo info : processes) {
            if (game.equals(info.processName)) return true;
        }
        return false;
    }

    private void applyPendingOverlay() {
        Boolean pending = ThorQuickMenu.pendingOverlay(getFilesDir());
        if (pending == null) return;
        if (options().edit().putBoolean("overlay",pending).commit()) {
            ThorQuickMenu.clearPendingOverlay(getFilesDir());
        }
    }
    private void shareCrash() {
        if (mCrash == null) return;
        String text = mCrash.text;
        if (text.length() > 100000) text = text.substring(0, 100000) + "\n... (truncated)";
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, "Liberty Native crash report: " + mCrash.headline);
        send.putExtra(Intent.EXTRA_TEXT, text);
        try {
            startActivity(Intent.createChooser(send, "Share crash report"));
        } catch (Exception e) {
            toast("No sharing app available. The report is saved in Liberty Native.");
        }
    }

    private static Uri singleSource(Intent data) {
        if (data == null) return null;
        if (data.getData() != null) return data.getData();
        android.content.ClipData clip = data.getClipData();
        return clip != null && clip.getItemCount() == 1 ? clip.getItemAt(0).getUri() : null;
    }

    private static Uri locate(ContentResolver resolver, Uri tree) throws IOException {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(
                tree, DocumentsContract.getTreeDocumentId(tree));
        String[] fields = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE};
        Uri found = null;
        try (Cursor rows = resolver.query(children, fields, null, null, null)) {
            if (rows == null) throw new IOException("Folder unavailable.");
            int count = 0;
            while (rows.moveToNext()) {
                if (++count > 4096) throw new IOException("Folder too large.");
                if (!"Lossless.dll".equalsIgnoreCase(rows.getString(1))
                        || Document.MIME_TYPE_DIR.equals(rows.getString(2))) continue;
                if (found != null) throw new IOException("Multiple candidates.");
                found = DocumentsContract.buildDocumentUriUsingTree(tree, rows.getString(0));
            }
        }
        if (found == null) throw new IOException("No match.");
        return found;
    }

    private File customRoot() {
        return new File(ThorStorage.primary(this), "drivers");
    }

    private String currentDriverMode() {
        String line = readFirstLine(new File(mDataRoot, "driver.txt"));
        if (line == null) return DriverBridge.SYSTEM;
        String lower = line.toLowerCase(Locale.ROOT);
        if (lower.equals(DriverBridge.SYSTEM)) return DriverBridge.SYSTEM;
        if (lower.equals(DriverSelection.BUILTIN)) return DriverSelection.BUILTIN;
        if (lower.startsWith(DriverBridge.CUSTOM_PREFIX)) {
            return DriverBridge.CUSTOM_PREFIX + line.substring(DriverBridge.CUSTOM_PREFIX.length()).trim();
        }
        return DriverBridge.SYSTEM;
    }

    private boolean writeDriverMode(String mode) {
        if (!volumeReady()) return false;
        android.util.AtomicFile choice = new android.util.AtomicFile(new File(mDataRoot, "driver.txt"));
        FileOutputStream out = null;
        try {
            out = choice.startWrite();
            out.write((mode+"\n").getBytes(StandardCharsets.UTF_8));
            choice.finishWrite(out);
            DriverStartup.clear(this);
            return true;
        } catch (IOException | SecurityException e) {
            if (out != null) choice.failWrite(out);
            Log.e(TAG, "writing driver.txt failed", e);
            toast("Could not save the driver choice.");
            return false;
        }
    }

    private boolean supportsVerifiedTurnipZ(){
        try { return DriverBridge.pinnedSupported(); }
        catch(RuntimeException e){return false;}
    }
    private String importDriver(Uri uri) throws IOException {
        java.nio.file.Path root = java.nio.file.Files.createDirectories(customRoot().toPath());
        if (java.nio.file.Files.isSymbolicLink(root)) throw new IOException("Invalid driver folder.");
        File staging = java.nio.file.Files.createTempDirectory(root, ".import-").toFile();
        try {
            try (InputStream raw = getContentResolver().openInputStream(uri)) {
                if (raw == null) throw new IOException("Could not open the driver ZIP.");
                java.io.BufferedInputStream source = new java.io.BufferedInputStream(raw);
                if (VerifiedTurnipZ.importIfPinned(root, source, Build.VERSION.SDK_INT,
                        android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE))) {
                    return "TurnipZ 0.5.0 is available. Select it in Drivers.";
                }
                try (ZipInputStream zip = new ZipInputStream(source)) {
                    byte[] buffer = new byte[1 << 16];
                    long total = 0;
                    int count = 0;
                    ZipEntry entry;
                    while ((entry = zip.getNextEntry()) != null) {
                        if (++count > 256) throw new IOException("Too many driver ZIP entries.");
                        if (entry.isDirectory()) {
                            if (zip.read() != -1) throw new IOException("Invalid directory entry.");
                            continue;
                        }
                        String path = entry.getName().replace('\\', '/');
                        String name = path.substring(path.lastIndexOf('/') + 1);
                        if (!DriverSelection.validBasename(name)) throw new IOException("Invalid ZIP member name.");
                        // CREATE_NEW rejects duplicate basenames even across different ZIP folders.
                        try (OutputStream out = java.nio.file.Files.newOutputStream(staging.toPath().resolve(name),
                                java.nio.file.StandardOpenOption.CREATE_NEW,java.nio.file.StandardOpenOption.WRITE)) {
                            int read;
                            while ((read = zip.read(buffer)) > 0) {
                                total += read;
                                if (total > MAX_DRIVER_BYTES) throw new IOException("Driver ZIP is too large.");
                                out.write(buffer, 0, read);
                            }
                        }
                    }
                }
            }
            DriverBridge.customLibrary(staging);
            JSONObject meta = readMeta(staging);
            String base = meta != null && !meta.optString("name").isEmpty()
                    ? meta.optString("name") : displayName(uri);
            String name = sanitize(base);
            if (!DriverSelection.validBasename(name) || name.equalsIgnoreCase(VerifiedTurnipZ.DIRECTORY))
                throw new IOException("Invalid or reserved driver name.");
            try {
                java.nio.file.Files.move(staging.toPath(),root.resolve(name));
                return "Driver imported. Select it in Drivers to use it.";
            } catch (java.nio.file.FileAlreadyExistsException duplicate) {
                throw new IOException("A driver with this name is already installed.");
            }
        } finally {
            deleteRecursively(staging);
        }
    }

    private String displayName(Uri uri) {
        String name = null;
        try (Cursor cursor = getContentResolver().query(uri,
                new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
        } catch (RuntimeException ignored) {
        }
        if (name == null) name = "driver";
        if (name.toLowerCase(Locale.ROOT).endsWith(".zip")) name = name.substring(0, name.length() - 4);
        return name;
    }

    private static String sanitize(String name) {
        String clean = name.trim().replaceAll("[^A-Za-z0-9._-]+", "_").replaceAll("^[._]+", "");
        if (clean.length() > 48) clean = clean.substring(0, 48);
        return clean.isEmpty() ? "driver" : clean;
    }

    private static boolean hasLibrary(File dir) {
        String[] names = dir.list();
        if (names == null) return false;
        for (String name : names) if (name.endsWith(".so")) return true;
        return false;
    }

    private static JSONObject readMeta(File dir) {
        File meta = new File(dir, "meta.json");
        if (!meta.isFile() || meta.length() > 65536) return null;
        try (InputStream in = new FileInputStream(meta)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) > 0) {
                if (bytes.size()+read > 65536) return null;
                bytes.write(buffer, 0, read);
            }
            return new JSONObject(bytes.toString("UTF-8").replace("﻿", ""));
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------- play

    private android.content.pm.ShortcutInfo gameShortcut() {
        return new android.content.pm.ShortcutInfo.Builder(this, "gta4")
                .setShortLabel("Liberty Native").setLongLabel("Liberty Native · Play")
                .setIcon(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ln_mark))
                .setIntent(new Intent(this, GameShortcut.class)
                        .setAction("com.mubemu.libertynative.PLAY")).build();
    }

    private void publishShortcut() {
        android.content.pm.ShortcutManager shortcuts = getSystemService(android.content.pm.ShortcutManager.class);
        try {
            if (shortcuts != null && !shortcuts.isRateLimitingActive())
                shortcuts.setDynamicShortcuts(java.util.Collections.singletonList(gameShortcut()));
        } catch (IllegalStateException | SecurityException unavailable) {
            Log.w(TAG, "Launcher shortcuts unavailable");
        }
    }

    private void stopGameProcess() {
        ActivityManager manager = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        if (manager == null) return;
        String gameProcess = getPackageName() + GAME_PROCESS_SUFFIX;
        for (int attempt = 0; attempt < 40; ++attempt) {
            boolean running = false;
            List<ActivityManager.RunningAppProcessInfo> processes = manager.getRunningAppProcesses();
            if (processes != null) {
                for (ActivityManager.RunningAppProcessInfo info : processes) {
                    if (gameProcess.equals(info.processName)) {
                        running = true;
                        android.os.Process.killProcess(info.pid);
                    }
                }
            }
            if (!running) return;
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                return;
            }
        }
        Log.w(TAG, "the previous game process did not exit in time");
    }

    private void toast(String message) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private static String readFirstLine(File file) {
        if (!file.isFile()) return null;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line = reader.readLine();
            return line == null ? null : line.replace("﻿", "").trim();
        } catch (IOException e) {
            return null;
        }
    }

    private static void deleteRecursively(File file) {
        File[] children = java.nio.file.Files.isSymbolicLink(file.toPath()) ? null : file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
