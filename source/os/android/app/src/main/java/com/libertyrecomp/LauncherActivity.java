package com.libertyrecomp;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.app.AlertDialog;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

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

/**
 * The first screen of the app: game status and installation, the Vulkan
 * driver choice and Play.
 *
 * <p>The driver has to be chosen before the game loads any native code
 * (DriverBridge sets it up once per process), so this is a plain Android
 * screen, and the game runs in its own process ({@code :game}). Play ends a
 * game process left from an earlier session first, so the selected driver
 * always takes effect.</p>
 *
 * <p>The choice is stored in {@code driver.txt}, which LibertyActivity reads:
 * {@code system}, {@code mubemu360}, or {@code custom:NAME} for a
 * driver package imported from a .zip into {@code files/drivers/NAME/}.</p>
 */
public class LauncherActivity extends Activity {

    private static final String TAG = "LibertyLauncher";
    private static final int REQUEST_DRIVER_ZIP = 1;
    private static final int REQUEST_RUNTIME = 26;
    private static final String GAME_PROCESS_SUFFIX = ":game";
    /** Largest driver package accepted, unpacked. */
    private static final long MAX_DRIVER_BYTES = 256L * 1024 * 1024;

    /** Requests for the four installation sources: REQUEST_SOURCE + row index. */
    private static final int REQUEST_SOURCE = 10;
    private static final int SOURCE_GAME = 0;
    private static final int SOURCE_UPDATE = 1;
    private static final int SOURCE_TLAD = 2;
    private static final int SOURCE_TBOGT = 3;
    private static final String[] SOURCE_LABELS = {
            "Base game (disc image .iso)", "Title Update 8", "The Lost and Damned (optional)",
            "The Ballad of Gay Tony (optional)"};

    private final LsfgImport lsfg = new LsfgImport();
    private File mDataRoot;
    private RadioGroup mDrivers;
    private TextView mDriverNote;
    private Button mPlay;
    private Button mRemove;
    private final List<String> mDriverModes = new ArrayList<>();
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private boolean mBusy;
    private boolean shortcutPending;
    // Serialize staging and cleanup across Activity recreation. Both use the same private slots.
    private static final ExecutorService SOURCE_IO = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "SelectedGameFiles"));
    private final CancellationSignal[] sourceJobs = new CancellationSignal[SOURCE_LABELS.length];
    private final String[] requested = new String[SOURCE_LABELS.length];
    private final String[] labels = new String[SOURCE_LABELS.length];
    private final String[] notes = new String[SOURCE_LABELS.length];
    private final Button[] chooseButtons = new Button[SOURCE_LABELS.length];
    private final Button[] clearButtons = new Button[SOURCE_LABELS.length];
    private TextView mSourceStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // The app icon over a running game: some home screens start a second
        // launcher on top of the task instead of bringing it forward. Step
        // aside so the game underneath comes back.
        Intent launch = getIntent();
        if (!isTaskRoot() && launch != null && Intent.ACTION_MAIN.equals(launch.getAction())
                && launch.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            finish();
            return;
        }
        shortcutPending = savedInstanceState == null && launch != null
                && "com.mubemu.libertynative.PLAY".equals(launch.getAction());
        mDataRoot = ThorStorage.selected(this);
        if (savedInstanceState != null && mDataRoot.getAbsolutePath().equals(savedInstanceState.getString("setup.target"))) {
            String[] restore = savedInstanceState.getStringArray("setup.documents");
            if (restore != null && restore.length == requested.length)
                System.arraycopy(restore, 0, requested, 0, restore.length);
        }
        initialiseSettings(false);
        frames=FrameOptions.read(getFilesDir().toPath());
        if (savedInstanceState != null) {
            java.util.ArrayList<String> open = savedInstanceState.getStringArrayList("ui.openGroups");
            if (open != null) openGroups.addAll(open);
        }
        setContentView(buildLayout());
        hideSystemBars();
        if (savedInstanceState != null)
            selectPage(Math.max(0,Math.min(tabs.length-1,savedInstanceState.getInt("page",0))),false);
        if (savedInstanceState==null &&
                !new File(getNoBackupFilesDir(),RuntimeStore.FOLDER).isDirectory()) selectPage(2,false);
        if (page == 0) mPlay.requestFocus(); else tabs[page].requestFocus();
        new Thread(() -> {
            boolean loaded = Installer.load(this);
            mMain.post(() -> {
                if (isDestroyed() || isFinishing()) return;
                mInstallerReady = loaded;
                if (loaded) resumePicks();
                refreshInstall();
                refreshStatus();
            });
        }, "InstallerLoad").start();
        publishShortcut();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // onResume refreshes the installation before the pending launch.
        if ("com.mubemu.libertynative.PLAY".equals(intent.getAction())) shortcutPending = true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        frames=FrameOptions.read(getFilesDir().toPath());
        applyPendingOverlay();
        refreshDrivers();
        refreshStatus();
        if (mInstallerReady) refreshInstall();
        refreshCrash();
        updateLaunchDetails();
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

    @Override
    protected void onDestroy() {
        for (int i = 0; i < sourceJobs.length; ++i) stopSource(i);
        super.onDestroy();
        mMain.removeCallbacksAndMessages(null);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    // ----------------------------------------------------------------- layout

    private TextView mStatus;

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("page",page);
        if (!Installer.running() && mDataRoot != null) {
            state.putStringArray("setup.documents", requested.clone());
            state.putString("setup.target", mDataRoot.getAbsolutePath());
        }
        state.putStringArrayList("ui.openGroups",new java.util.ArrayList<>(openGroups));
        super.onSaveInstanceState(state);
    }

    private final Button[] tabs = new Button[4];
    private final ScrollView[] sheets = new ScrollView[4];
    private int page;
    private Typeface display, mono, body, strong;
    private TextView filesDetail, profileDetail, shortcutDetail;
    private android.widget.Switch overlaySwitch;

    // The game and launcher are separate processes. Only the launcher writes its preferences.
    private void applyPendingOverlay() {
        Boolean pending = ThorQuickMenu.pendingOverlay(getFilesDir());
        if (pending == null) return;
        if (options().edit().putBoolean("overlay",pending).commit()) {
            ThorQuickMenu.clearPendingOverlay(getFilesDir());
            if (overlaySwitch != null) overlaySwitch.setChecked(pending);
        }
    }
    private static final int INK = 0xff121714, GREEN = 0xffb6c9af, ICE = 0xffb1c6b0;
    private static final int PANEL = 0xff212823, LINE = 0xff343e36;

    private LinearLayout column() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }

    private TextView heading(String s, int size) {
        TextView v = text(s, size, R.color.picker_text);
        v.setTypeface(display);
        v.setIncludeFontPadding(false);
        v.setLetterSpacing(.025f);
        return v;
    }

    private TextView caption(String s) {
        TextView v = text(s, 11, R.color.picker_muted);
        v.setTypeface(mono);
        v.setLetterSpacing(.055f);
        return v;
    }

    private void section(LinearLayout host, String name) {
        TextView label = caption(name);
        label.setTextColor(ICE);
        label.setPadding(dp(2), dp(4), 0, dp(7));
        host.addView(label, matchWrap(host.getChildCount()==0 ? 0 : dp(12)));
    }

    private LinearLayout.LayoutParams part(float weight, int height, int gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, height, weight);
        lp.leftMargin = dp(gap);
        return lp;
    }

    // UI-only disclosure state: never write or reset a gameplay preference on expansion.
    private final java.util.Set<String> openGroups = new java.util.HashSet<>();
    private LinearLayout disclosure(LinearLayout host, String key, String title) {
        final LinearLayout body = column();
        final Button header = button("",false);
        header.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(dp(48));
        header.setPadding(dp(14),dp(4),dp(12),dp(4));
        host.addView(header,matchWrap(dp(9)));
        host.addView(body,matchWrap(0));
        Runnable refresh = () -> {
            boolean open = openGroups.contains(key);
            body.setVisibility(open ? View.VISIBLE : View.GONE);
            header.setText((open ? "▾  " : "▸  ") + title);
            header.setContentDescription(title + (open ? ", expanded" : ", collapsed"));
        };
        header.setOnClickListener(v -> {
            if (!openGroups.remove(key)) openGroups.add(key);
            refresh.run();
        });
        refresh.run();
        return body;
    }

    private void selectPage(int index, boolean focus) {
        page = index;
        for (int i=0; i<tabs.length; ++i) {
            boolean active = page == i;
            sheets[i].setVisibility(active ? View.VISIBLE : View.GONE);
            tabs[i].setSelected(active);
            tabs[i].setTextColor(active ? GREEN : color(R.color.picker_muted));
            tabs[i].setBackground(focusBackground(active ? MenuPatina.TAB : Color.TRANSPARENT));
        }
        if (focus) tabs[index].requestFocus();
    }

    private View buildLayout() {
        body = getResources().getFont(R.font.dm_sans_400);
        strong = getResources().getFont(R.font.dm_sans_700);
        display = getResources().getFont(R.font.bebas_neue);
        mono = getResources().getFont(R.font.dm_mono);
        LinearLayout root = new LinearLayout(this);
        root.setBackgroundColor(color(R.color.picker_bg));
        boolean small = getResources().getConfiguration().screenHeightDp < 385;
        int pad = dp(small ? 12 : 18);
        LinearLayout left = column();
        left.setBackgroundColor(INK);
        android.widget.FrameLayout poster = new android.widget.FrameLayout(this);
        poster.addView(new CityArt(this), new android.widget.FrameLayout.LayoutParams(-1,-1));
        LinearLayout brand = column();
        brand.setPadding(pad, pad, pad, 0);
        TextView edition = caption("ANDROID   /   "+versionName());
        edition.setTextColor(GREEN);
        brand.addView(edition);
        TextView name = heading(getString(R.string.app_name), small ? 29 : 36);
        name.setSingleLine(true);
        name.setAutoSizeTextTypeUniformWithConfiguration(16, small ? 29 : 36, 1, TypedValue.COMPLEX_UNIT_SP);
        brand.addView(name, new LinearLayout.LayoutParams(-1, dp(small ? 39 : 49)));
        poster.addView(brand);
        left.addView(poster, new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout console = column();
        console.setPadding(pad,0,pad,pad);
        LinearLayout game = new LinearLayout(this);
        game.setGravity(Gravity.CENTER_VERTICAL);
        ImageView iv = new ImageView(this);
        iv.setImageResource(R.drawable.ln_mark);
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        game.addView(iv, new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout info = column();
        TextView title = heading("Grand Theft Auto IV", 23);
        title.setSingleLine(true);
        title.setAutoSizeTextTypeUniformWithConfiguration(12,24,1,TypedValue.COMPLEX_UNIT_SP);
        info.addView(title, new LinearLayout.LayoutParams(-1,dp(30)));
        mStatus = text("Checking game files…", 12, R.color.picker_muted);
        mStatus.setMaxLines(2);
        info.addView(mStatus);
        game.addView(info, part(1,-2,10));
        console.addView(game);
        mPlay = button("Play",true);
        mPlay.setTextSize(25);
        mPlay.setOnClickListener(v -> {
            if (!mInstallerReady && page==2 && setupRetry.getVisibility()==View.VISIBLE) chooseRuntime();
            else if (!mInstallerReady || !mInstalled) selectPage(2,true);
            else play();
        });
        LinearLayout.LayoutParams play = new LinearLayout.LayoutParams(-1,dp(small ? 48 : 55));
        play.topMargin = dp(small ? 10 : 16);
        console.addView(mPlay, play);
        TextView hint = caption("LB / RB   Tabs     START   Play");
        hint.setGravity(Gravity.CENTER);
        hint.setTextSize(10);
        hint.setLetterSpacing(0);
        console.addView(hint, matchWrap(dp(9)));
        left.addView(console,matchWrap(0));
        root.addView(left,part(36,-1,0));
        LinearLayout right = column();
        right.setPadding(pad, dp(small ? 8 : 14),pad,0);
        LinearLayout bar = new LinearLayout(this);
        String[] labels = {"Play", "Graphics", "Files", "Drivers"};
        for (int i=0; i<tabs.length; ++i) {
            final int index = i;
            Button tab = tabs[i] = button(labels[i], false);
            tab.setMaxLines(1);
            tab.setAutoSizeTextTypeUniformWithConfiguration(10, 20, 1, TypedValue.COMPLEX_UNIT_SP);
            tab.setPadding(dp(3),0,dp(3),0);
            tab.setOnClickListener(v -> selectPage(index,false));
            bar.addView(tab,part(i==1 ? 1.25f : 1, dp(48), i==0 ? 0 : 3));
        }
        right.addView(bar);
        right.addView(buildCrashCard(),matchWrap(dp(4)));
        LinearLayout[] panes = {playPage(), graphicsPage(), filesPage(), driversPage()};
        for (int i=0;i<sheets.length;++i) {
            ScrollView scroll = sheets[i] = new ScrollView(this);
            panes[i].setPadding(0,dp(10),0,dp(22));
            scroll.addView(panes[i]);
            scroll.setVerticalScrollBarEnabled(false);
            right.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        }
        mRightScroll = sheets[2];
        root.addView(right,part(64,-1,0));
        selectPage(0,false);
        updateLaunchDetails();
        return root;
    }

    private LinearLayout driversPage() {
        LinearLayout pane = column();
        section(pane,"VULKAN DRIVER   /   APPLIES ON LAUNCH");
        LinearLayout right = column();
        right.setPadding(dp(10),dp(6),dp(10),dp(12));
        right.setBackground(rounded(PANEL,dp(9)));
        pane.addView(right, matchWrap(0));
        mDrivers = new RadioGroup(this);
        right.addView(mDrivers, matchWrap(0));
        mDriverNote = text("",12,R.color.picker_muted);
        right.addView(mDriverNote, matchWrap(dp(5)));
        LinearLayout actions = new LinearLayout(this);
        Button importZip = button("Import driver ZIP",false);
        importZip.setOnClickListener(v -> pickDriverZip());
        actions.addView(importZip,part(1.6f,dp(48),0));
        mRemove = button("Remove",false);
        mRemove.setOnClickListener(v -> removeSelectedDriver());
        actions.addView(mRemove,part(1,dp(48),8));
        right.addView(actions, matchWrap(dp(10)));
        pane.addView(text("Import an AdrenoTools ZIP from a trusted source. Select it here to use it on the next launch. Choose System driver to switch back.",12,R.color.picker_muted),matchWrap(dp(10)));
        action(pane,R.drawable.thor_sd,"Download TurnipZ 0.5.0",
                "Optional publisher download. Keeps your current driver until you select the new one.",
                v->promptVerifiedTurnipZ());
        pane.addView(text(versionLine(),11,R.color.picker_muted),matchWrap(dp(12)));
        return pane;
    }

    private LinearLayout filesPage() {
        LinearLayout pane=column();
        section(pane,"GAME DATA");
        filesDetail=action(pane,R.drawable.thor_sd,"Install location","",v -> chooseVolume());
        mSourceStatus=text("",13,R.color.picker_text);
        pane.addView(mSourceStatus,matchWrap(dp(6)));
        mSourceStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        pane.addView(buildInstallCard(),matchWrap(dp(9)));
        pane.addView(text("Changing the location selects an installation. Existing files stay where they are. Saves are kept on internal storage.",12,R.color.picker_muted),matchWrap(dp(10)));
        return pane;
    }

    private android.content.SharedPreferences options() {
        return getSharedPreferences("thor",MODE_PRIVATE);
    }
    private void initialiseSettings(boolean reset) {
        SharedPreferences prefs=options();
        if (!reset && prefs.contains(GraphicsLaunchPolicy.PRESET)) return;
        SharedPreferences.Editor edit=prefs.edit();
        GraphicsLaunchPolicy.Preset preset=GraphicsLaunchPolicy.Preset.ORIGINAL;
        if (reset) {
            for (String key : new String[]{"overlay","radar","view","dim","hz","lsfg2"})
                edit.remove(key);
        }
        edit.putString(GraphicsLaunchPolicy.PRESET,preset.name()).apply();
    }

    private GraphicsLaunchPolicy.Preset preset() {
        return GraphicsLaunchPolicy.Preset.from(options().getString(GraphicsLaunchPolicy.PRESET,"ORIGINAL"));
    }
    private FrameOptions frames = new FrameOptions();
    private boolean saveFrames(FrameOptions next) {
        if (!next.save(getFilesDir().toPath())) {
            toast("Couldn’t save the frame settings."); return false;
        }
        frames=next;
        updateLaunchDetails();
        return true;
    }
    private void pick(LinearLayout host,String key,int glyph,String title,String[] labels,String help){
        SharedPreferences prefs=options();
        TextView[] ref=new TextView[1];
        int current=Math.max(0,Math.min(labels.length-1,prefs.getInt(key,0)));
        ref[0]=action(host,glyph,title,labels[current]+"   /   "+help,v->{
            int selected=Math.max(0,Math.min(labels.length-1,prefs.getInt(key,0)));
            new AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(labels,selected,(d,which)->{
                prefs.edit().putInt(key,which).apply();
                ref[0].setText(labels[which]+"   /   "+help);
                d.dismiss();updateLaunchDetails();
            }).setNegativeButton("Cancel",null).show();
        });
    }

    private final Button[] qualityButtons=new Button[GraphicsLaunchPolicy.Preset.values().length];
    private final java.util.EnumMap<FrameOptions.Option,Button[]> frameButtons =
            new java.util.EnumMap<>(FrameOptions.Option.class);
    private TextView qualityInfo,rateInfo,driverDetail;
    private LinearLayout playPage() {
        LinearLayout pane=column();
        SharedPreferences prefs=options();
        section(pane,"NEXT LAUNCH");
        profileDetail=action(pane,R.drawable.thor_speed,"Graphics","",v->selectPage(1,true));
        driverDetail=action(pane,R.drawable.thor_bolt,"Vulkan driver","",v->selectPage(3,true));
        overlaySwitch=toggle(pane,prefs,"overlay",R.drawable.thor_graph,"FPS overlay",
                "Show frame rate and temperature during play.");
        LinearLayout secondary=disclosure(pane,"secondary","Second screen");
        toggle(secondary,prefs,"radar",R.drawable.thor_dual,"Dashboard","Show FPS and system information on the lower screen.");
        pick(secondary,"view",R.drawable.thor_dual,"Layout",new String[]{"Compact","Detailed","Minimal"},
                "Detailed adds temperatures, free memory and battery level.");
        pick(secondary,"hz",R.drawable.thor_pulse,"Refresh",new String[]{"2 Hz","4 Hz","1 Hz"},
                "Temperature updates once per second.");
        toggle(secondary,prefs,"dim",R.drawable.thor_sun,"Dim dashboard","Reduce brightness on the second screen.");
        section(pane,"APPLICATION");
        shortcutDetail=action(pane,R.drawable.thor_link,"Cocoon & shortcuts","",v->shortcutOptions());
        LinearLayout tools=new LinearLayout(this);
        segment(tools,"About Liberty Native",v->
                new AlertDialog.Builder(this).setTitle(getString(R.string.app_name))
                        .setMessage(versionName()+"   /   Android ARM64\n\n"
                                +"Based on Liberty Recompiled, the LibertyRecompAndroid port and ReXGlue. "
                                +"Vulkan rendering and LSFG adapted from Lollipop Native.\n\n"
                                +"Use your own local runtime, USA game ISO and Title Update 8. LSFG requires a separate compatible Lossless.dll.\n\n"
                                +"MubEmu Turnip 360 uses Mesa 26.3.3. The APK includes the original driver and its notices.\n\n"
                                +"This project is not affiliated with or endorsed by Rockstar Games or Take-Two Interactive.")
                        .setPositiveButton("Close",null).show());
        segment(tools,"Restore defaults",v->
            new AlertDialog.Builder(this).setTitle("Restore application defaults?")
                .setMessage("Restore Original graphics, 30 + LSFG 2× and default motion settings. Turn off the overlay and dashboard. Without a compatible import the game runs at 30 FPS. Your games, saves, driver choice and imports stay in place.")
                .setNegativeButton("Cancel",null).setPositiveButton("Restore",(d,i)->{
                    if(!saveFrames(new FrameOptions()))return;
                    ThorQuickMenu.clearPendingOverlay(getFilesDir());
                    initialiseSettings(true);
                    recreate();
                }).show());
        pane.addView(tools,matchWrap(dp(10)));
        return pane;
    }

    private LinearLayout settingPanel(LinearLayout pane,String title,String badge) {
        LinearLayout box=column();
        box.setPadding(dp(14),dp(12),dp(14),dp(13));
        box.setBackground(rounded(PANEL,dp(10)));
        pane.addView(box,matchWrap(pane.getChildCount()==0 ? 0 : dp(9)));
        LinearLayout top=new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView label=heading(title,24);
        label.setTextColor(GREEN);
        top.addView(label,part(1,-2,0));
        TextView tag=caption(badge);
        tag.setLetterSpacing(.025f);
        top.addView(tag);
        box.addView(top);
        return box;
    }
    private Button segment(LinearLayout row, String label, View.OnClickListener listener) {
        Button b=button(label,false);
        b.setSingleLine(true);
        b.setPadding(dp(4),0,dp(4),0);
        b.setAutoSizeTextTypeUniformWithConfiguration(12,18,1,TypedValue.COMPLEX_UNIT_SP);
        b.setOnClickListener(listener);
        row.addView(b,part(1,dp(46),row.getChildCount()==0 ? 0 : 6));
        return b;
    }
    private void highlight(Button[] group, int selected) {
        for (int i=0;i<group.length;i++) {
            Button b=group[i];
            boolean active=i==selected;
            b.setSelected(active);
            b.setTextColor(active?INK:color(R.color.picker_text));
            b.setBackground(focusBackground(active ? MenuPatina.BASE : LINE));
        }
    }
    private void frameRow(LinearLayout parent, FrameOptions.Option o) {
        LinearLayout row=new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        if(o!=FrameOptions.Option.RATE) {
            TextView title=text(o.label,15,R.color.picker_text);
            row.addView(title,part(1f,-2,0));
        }
        Button[] buttons=new Button[o.choices.length];
        LinearLayout options=new LinearLayout(this);
        for(int i=0;i<o.choices.length;++i) {
            final int index=i;
            buttons[i]=segment(options,o.choices[i],v->saveFrames(frames.with(o,index)));
            buttons[i].setContentDescription(o.label+", "+o.choices[i]);
        }
        row.addView(options,part(2.55f,-2,0));
        parent.addView(row,matchWrap(dp(8)));
        frameButtons.put(o,buttons);
    }
    private LinearLayout graphicsPage() {
        LinearLayout pane=column();
        LinearLayout top=settingPanel(pane,"Graphics preset","720p   /   OUTPUT");
        LinearLayout quality=new LinearLayout(this);
        for (GraphicsLaunchPolicy.Preset p : GraphicsLaunchPolicy.Preset.values()) {
            qualityButtons[p.ordinal()]=segment(quality,p.label,v->{
                options().edit().putString(GraphicsLaunchPolicy.PRESET,p.name()).apply();
                updateLaunchDetails();
            });
        }
        top.addView(quality,matchWrap(dp(9)));
        qualityInfo=text("",14,R.color.picker_text);
        qualityInfo.setMinLines(2);
        top.addView(qualityInfo,matchWrap(dp(8)));

        LinearLayout lower=settingPanel(pane,"Frame rate","VSYNC   /   ON");
        frameRow(lower,FrameOptions.Option.RATE);
        rateInfo=text("",14,R.color.picker_text);
        lower.addView(rateInfo,matchWrap(dp(8)));
        LinearLayout fg=disclosure(pane,"generation","LSFG settings");
        fg.setPadding(dp(8),dp(3),dp(8),dp(6));
        for (FrameOptions.Option o:FrameOptions.Option.values())
            if(o!=FrameOptions.Option.RATE) frameRow(fg,o);
        Button reset=button("Restore frame defaults",false);
        reset.setOnClickListener(v->saveFrames(new FrameOptions()));
        fg.addView(reset,matchWrap(dp(10)));
        LinearLayout files=disclosure(pane,"lossless","Lossless.dll setup");
        files.setPadding(dp(8),dp(6),dp(8),dp(6));
        lsfg.attach(this,files,this::updateLaunchDetails);
        TextView next=caption("Saved automatically   /   Applies next launch");
        next.setTextSize(TypedValue.COMPLEX_UNIT_SP,12);
        pane.addView(next,matchWrap(dp(14)));
        return pane;
    }

    private void updateLaunchDetails() {
        if (filesDetail==null || qualityInfo==null || rateInfo==null || shortcutDetail==null) return;
        String location = mDataRoot.equals(ThorStorage.primary(this)) ? "Internal storage" : "SD card";
        filesDetail.setText(location + "   /   " + (ThorStorage.mounted(this).contains(mDataRoot)
                ? String.format(Locale.ROOT, "%.1f GiB free. Tap to change storage.", mDataRoot.getUsableSpace()/1073741824.0)
                : "Unavailable. Reconnect this volume or choose another."));
        ComponentName alias = new ComponentName(this, "com.libertyrecomp.CocoonGame");
        boolean visible = getPackageManager().getComponentEnabledSetting(alias)
                == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        shortcutDetail.setText(visible ? "Play icon visible  ·  Manage shortcuts" : "Show a Play icon or pin a shortcut.");
        GraphicsLaunchPolicy.Preset selection=preset();
        highlight(qualityButtons,selection.ordinal());
        qualityInfo.setText(selection.description);
        for (var entry:frameButtons.entrySet()) {
            FrameOptions.Option o=entry.getKey();
            highlight(entry.getValue(),frames.get(o));
            for (Button b:entry.getValue()) {
                boolean enabled=frames.adjustable(o);
                b.setEnabled(enabled);
                b.setAlpha(enabled?1f:.51f);
            }
        }
        boolean missing=frames.wantsFrames()&&!lsfg.available();
        rateInfo.setText(missing
                ? "Import Lossless.dll below to enable 2×. Until then, the game runs at "+frames.rate()+" FPS."
                : frames.wantsFrames()
                    ? frames.rate()==60 ? "120 Hz required. Dense streets can lower the game frame rate."
                                        : "30 game FPS with a 60 FPS output target. Adjust motion in LSFG settings."
                    : frames.rate()==60 ? "Dense streets can slow down on some devices."
                                        : "Recommended for steady native pacing in traffic.");
        profileDetail.setText(selection.label+"   /   "+(selection==GraphicsLaunchPolicy.Preset.PERFORMANCE?"540p → 720p":"720p")+"   /   "+
                (missing ? frames.rate()+" FPS native" : frames.value(FrameOptions.Option.RATE)));
        String driver=currentDriverMode();
        if (DriverSelection.BUILTIN.equals(driver)) driverDetail.setText(MubEmu360.LABEL+"   /   Built in");
        else if (driver.startsWith(DriverBridge.CUSTOM_PREFIX)) {
            String id=driver.substring(DriverBridge.CUSTOM_PREFIX.length());
            String title=VerifiedTurnipZ.DIRECTORY.equals(id) ? "TurnipZ 0.5.0" : id;
            int idx=mDriverModes.indexOf(driver);
            if(idx>=0 && idx<mDrivers.getChildCount()) {
                RadioButton row=(RadioButton)mDrivers.getChildAt(idx);
                if(!row.isEnabled()) { driverDetail.setText("Unavailable   /   Choose another driver"); return; }
                title=row.getText().toString().split("\n",2)[0];
                if(title.endsWith(" (imported)")) title=title.substring(0,title.length()-11);
            }
            driverDetail.setText(title+"   /   Imported");
        } else driverDetail.setText("System driver");
    }

    private LinearLayout option(LinearLayout host, int icon, String title, String note) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(focusBackground(PANEL));
        row.setPadding(dp(14),dp(9),dp(14),dp(9));
        row.setMinimumHeight(dp(60));
        ImageView glyph = new ImageView(this);
        glyph.setImageResource(icon);
        glyph.setColorFilter(MenuPatina.BASE);
        glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(glyph,new LinearLayout.LayoutParams(dp(22),dp(22)));
        LinearLayout labels = column();
        TextView name = text(title,16,R.color.picker_text);
        name.setTypeface(strong);
        labels.addView(name);
        TextView detail = text(note,12,R.color.picker_muted);
        labels.addView(detail,matchWrap(dp(2)));
        detail.setPadding(0,0,dp(8),0);
        row.setTag(detail);
        row.addView(labels,part(1,-2,13));
        host.addView(row,matchWrap(dp(3)));
        return row;
    }

    private TextView action(LinearLayout host,int icon,String title,String note, View.OnClickListener listener) {
        LinearLayout row = option(host,icon,title,note);
        TextView arrow = text("›",28,R.color.picker_accent);
        arrow.setTextColor(MenuPatina.BASE);
        arrow.setGravity(Gravity.CENTER);
        row.addView(arrow,new LinearLayout.LayoutParams(dp(33),dp(40)));
        row.setFocusable(true);
        row.setOnClickListener(listener);
        return (TextView) row.getTag();
    }

    private android.widget.Switch addSwitch(LinearLayout row,String title){
        android.widget.Switch control=new android.widget.Switch(this);
        control.setTag(row.getTag());
        control.setContentDescription(title);
        int[][] states={{android.R.attr.state_checked},{}};
        control.setThumbTintList(new android.content.res.ColorStateList(states,new int[]{MenuPatina.BASE,0xff9fadaa}));
        control.setTrackTintList(new android.content.res.ColorStateList(states,new int[]{0xff3a5446,0xff3d4849}));
        control.setFocusable(false);
        control.setClickable(false);
        control.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(control,new LinearLayout.LayoutParams(-2,-2));
        return control;
    }

    private android.widget.Switch toggle(LinearLayout host, android.content.SharedPreferences prefs,
                                          String key, int icon, String title, String note) {
        LinearLayout row=option(host,icon,title,note);
        android.widget.Switch control=addSwitch(row,title);
        control.setChecked(prefs.getBoolean(key,Overdrive.defaultFor(key)));
        row.setFocusable(true);
        row.setContentDescription(title + ". " + note + (control.isChecked() ? ". On" : ". Off"));
        row.setOnClickListener(v -> control.toggle());
        control.setOnCheckedChangeListener((button,enabled) -> {
            prefs.edit().putBoolean(key,enabled).apply();
            row.setContentDescription(title + ". " + note + (enabled ? ". On" : ". Off"));
            updateLaunchDetails();
        });
        return control;
    }


    private String versionName() {
        String version = "?";
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (info.versionName != null) version = info.versionName;
        } catch (Exception ignored) {
        }
        return version;
    }

    private String versionLine() {
        String version = versionName();
        String soc = Build.VERSION.SDK_INT >= 31 ? Build.SOC_MODEL : null;
        String gpu = readFirstLine(new File("/sys/class/kgsl/kgsl-3d0/gpu_model"));
        return "Liberty Native " + version
                + (soc != null && !soc.isEmpty() && !"unknown".equals(soc) ? "  ·  " + soc : "")
                + (gpu != null ? "  ·  " + gpu : "");
    }

    // ------------------------------------------------------------- game state

    private void refreshStatus() {
        File game = new File(mDataRoot, "LibertyRecomp/game/default.xex");
        // The installer's own check once it is loaded; before that, a quick look.
        boolean installedNow = mInstallerReady ? mInstalled
                : game.isFile();
        if (!mInstallerReady) {
            mStatus.setText(Installer.loadError()==null ? "Checking local runtime…" : "Runtime required");
        } else if (installedNow) {
            mStatus.setText("Ready to play");
        } else {
            mStatus.setText("Installation required");
        }
        mStatus.setTextColor(mInstallerReady && installedNow ? GREEN : color(R.color.picker_muted));
        mPlay.setText(!mInstallerReady || !installedNow ? "Set up game" : "Play");

    }

    // ---------------------------------------------------------------- crashes

    private LinearLayout mCrashCard;
    private TextView mCrashText;
    private CrashReports.Report mCrash;

    /** A red card that says where the last crash report was saved, with Share. */
    private View buildCrashCard() {
        mCrashCard = new LinearLayout(this);
        mCrashCard.setOrientation(LinearLayout.VERTICAL);
        mCrashCard.setPadding(dp(14), dp(10), dp(14), dp(10));
        android.graphics.drawable.GradientDrawable background = rounded(0x33FF5A5A, dp(10));
        background.setStroke(dp(2), 0xFFFF5A5A);
        mCrashCard.setBackground(background);
        TextView title = text("The game crashed - a crash report was saved", 15,
                R.color.picker_text);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        mCrashCard.addView(title);
        mCrashText = text("", 12, R.color.picker_muted);
        mCrashCard.addView(mCrashText, matchWrap(dp(4)));
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button share = button("Share report", false);
        share.setOnClickListener(v -> shareCrash());
        actions.addView(share, new LinearLayout.LayoutParams(0, dp(44), 1f));
        Button dismiss = button("Dismiss", false);
        dismiss.setOnClickListener(v -> {
            if (mCrash != null) CrashReports.dismiss(this, mCrash);
            mCrash = null;
            mCrashCard.setVisibility(View.GONE);
        });
        LinearLayout.LayoutParams dismissParams = new LinearLayout.LayoutParams(dp(110), dp(44));
        dismissParams.leftMargin = dp(10);
        actions.addView(dismiss, dismissParams);
        mCrashCard.addView(actions, matchWrap(dp(8)));
        mCrashCard.setVisibility(View.GONE);
        return mCrashCard;
    }

    private void refreshCrash() {
        new Thread(() -> {
            CrashReports.Report report = CrashReports.collect(this, mDataRoot);
            mMain.post(() -> {
                mCrash = report;
                if (report == null) {
                    mCrashCard.setVisibility(View.GONE);
                    return;
                }
                mCrashText.setText(report.headline + "\n\nSaved in Liberty Native · crash_reports/" + report.file.getName()
                        + "\nReview the report for personal information before sharing.");
                mCrashCard.setVisibility(View.VISIBLE);
            });
        }, "CrashReports").start();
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

    // ----------------------------------------------------------- installation

    private final Runnable installPoll = this::showInstallProgress;
    private Button setupRetry;
    private Button setupGuide;
    private boolean mInstallerReady;
    private void chooseRuntime() {
        if (mBusy || mInstallerReady || Installer.running()) return;
        if (gameProcessRunning()) { toast("Exit the game before changing the runtime."); return; }
        if (LocalRuntime.verified()) { retrySetup(); return; }
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").putExtra(Intent.EXTRA_LOCAL_ONLY,true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivityForResult(pick, REQUEST_RUNTIME); }
        catch (android.content.ActivityNotFoundException e) { toast("Open a local file picker to choose your runtime."); }
    }

    private void importRuntime(Uri file) {
        if (mInstallerReady || mBusy || Installer.running() || gameProcessRunning()) return;
        if (file==null || !"content".equals(file.getScheme())) { toast("Choose one local runtime ZIP."); return; }
        setupRetry.setEnabled(false);
        setupGuide.setEnabled(false);
        mInstallNote.setText("Checking the runtime and copying it to private storage…");
        setBusy(true, "Checking runtime…");
        Context app = getApplicationContext();
        SOURCE_IO.execute(() -> {
            String issue = null;
            try { LocalRuntime.install(app,file); }
            catch (IOException | SecurityException e) {
                issue = e.getMessage();
                if (issue==null || issue.length()>160) issue="Check the runtime ZIP and free space, then try again.";
            } catch (RuntimeException e) {
                issue = "Android could not read this file. Choose your local runtime ZIP.";
            }
            final String message = issue;
            final boolean loaded = message==null && Installer.load(app);
            mMain.post(() -> {
                if (isDestroyed() || isFinishing()) return;
                mInstallerReady=loaded;
                setupGuide.setEnabled(true);
                setBusy(false,null);
                setupRetry.setEnabled(true);
                if (loaded) resumePicks();
                refreshStatus();
                refreshInstall();
                if (message!=null) new AlertDialog.Builder(this).setTitle("Runtime not imported")
                    .setMessage(message).setPositiveButton("Close",null).show();
                else if (loaded) toast("Runtime ready. Choose your game files.");
            });
        });
    }

    private void retrySetup() {
        if (mInstallerReady || mBusy || Installer.running()) return;
        setupRetry.setEnabled(false);
        setBusy(true, "Checking game setup");
        SOURCE_IO.execute(() -> {
            boolean loaded = Installer.load(getApplicationContext());
            mMain.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                mInstallerReady = loaded;
                setBusy(false, null);
                setupRetry.setEnabled(true);
                resumePicks();
                refreshInstall();
                refreshStatus();
            });
        });
    }
    private boolean mInstalled;
    private boolean mExpanded;
    private final String[] mSources = new String[SOURCE_LABELS.length];
    private final TextView[] mSourceValues = new TextView[SOURCE_LABELS.length];
    private Installer.Inspection mInspection;
    private TextView mInstallTitle;
    private TextView mInstallNote;
    private TextView mInspectionText;
    private LinearLayout mInstallBody;
    private LinearLayout mSourceRows;
    private ScrollView mRightScroll;
    private Button mExpand;
    private Button mInstall;
    private Button mCancelInstall;
    private ProgressBar mProgress;
    private TextView mProgressText;

    private View buildInstallCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(12), dp(16), dp(12));
        card.setBackground(rounded(color(R.color.picker_card), dp(10)));

        mInstallTitle = heading("Game", 24);
        card.addView(mInstallTitle);
        mInstallNote = text("Checking the installation...", 12, R.color.picker_muted);
        card.addView(mInstallNote, matchWrap(dp(2)));
        setupRetry = button("Import runtime", true);
        setupRetry.setVisibility(View.GONE);
        setupRetry.setOnClickListener(v -> chooseRuntime());
        card.addView(setupRetry,matchWrap(dp(10)));
        setupGuide=button("PC setup guide",false);
        setupGuide.setVisibility(View.GONE);
        setupGuide.setOnClickListener(v -> {
            Uri link=Uri.parse("https://github.com/mubemu/Liberty-Native/blob/v1.0.0/docs/guide.md");
            try { startActivity(new Intent(Intent.ACTION_VIEW,link)); }
            catch (android.content.ActivityNotFoundException e) {
                toast("Open github.com/mubemu/Liberty-Native on your PC and select Setup guide.");
            }
        });
        card.addView(setupGuide,matchWrap(dp(5)));

        mExpand = button("Reinstall or add episodes", false);
        mExpand.setOnClickListener(v -> {
            mExpanded = true;
            refreshInstall();
        });
        card.addView(mExpand, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        ((LinearLayout.LayoutParams) mExpand.getLayoutParams()).topMargin = dp(10);

        mInstallBody = new LinearLayout(this);
        mInstallBody.setOrientation(LinearLayout.VERTICAL);
        mSourceRows = new LinearLayout(this);
        mSourceRows.setOrientation(LinearLayout.VERTICAL);
        mInstallBody.addView(mSourceRows, matchWrap(0));
        for (int i = 0; i < SOURCE_LABELS.length; ++i) {
            final int index = i;
            TextView label = text(SOURCE_LABELS[i], 14, R.color.picker_text);
            mSourceRows.addView(label, matchWrap(dp(12)));
            mSourceValues[i] = text("Not selected", 12, R.color.picker_muted);
            mSourceRows.addView(mSourceValues[i], matchWrap(dp(2)));
            if (i == SOURCE_GAME) {
                mInspectionText = text("", 12, R.color.picker_muted);
                mSourceRows.addView(mInspectionText, matchWrap(dp(2)));
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            Button choose = button("Choose file…", false);
            choose.setOnClickListener(v -> chooseSource(index));
            row.addView(choose, new LinearLayout.LayoutParams(0, dp(44), 1f));
            Button clear = button("Clear", false);
            chooseButtons[i] = choose;
            clearButtons[i] = clear;
            clear.setOnClickListener(v -> clearSource(index));
            LinearLayout.LayoutParams clearParams = new LinearLayout.LayoutParams(dp(100), dp(44));
            clearParams.leftMargin = dp(10);
            row.addView(clear, clearParams);
            mSourceRows.addView(row, matchWrap(dp(6)));
        }

        mProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        mProgress.setMax(1000);
        mInstallBody.addView(mProgress, matchWrap(dp(14)));
        mProgressText = text("", 12, R.color.picker_muted);
        mInstallBody.addView(mProgressText, matchWrap(dp(2)));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        mInstall = button("Install", true);
        mInstall.setOnClickListener(v -> startInstall());
        actions.addView(mInstall, new LinearLayout.LayoutParams(0, dp(52), 1f));
        mCancelInstall = button("Cancel", false);
        mCancelInstall.setOnClickListener(v -> {
            Installer.cancel();
            mProgressText.setText("Cancelling...");
        });
        LinearLayout.LayoutParams cancelParams = new LinearLayout.LayoutParams(dp(120), dp(52));
        cancelParams.leftMargin = dp(10);
        actions.addView(mCancelInstall, cancelParams);
        mInstallBody.addView(actions, matchWrap(dp(12)));

        mInstallBody.addView(text("Local ISOs can be read directly. Keep the original files available until installation finishes. "
                + "Other documents may need temporary space on the selected volume.",
                12, R.color.picker_muted), matchWrap(dp(10)));
        card.addView(mInstallBody, matchWrap(0));
        return card;
    }

    /** Re-reads the installation state and the install/ folder, then redraws. */
    private void refreshInstall() {
        int setupVisibility=!mInstallerReady&&Installer.loadError()!=null?View.VISIBLE:View.GONE;
        setupRetry.setVisibility(setupVisibility);
        setupGuide.setVisibility(setupVisibility);
        if (!mInstallerReady) {
            boolean verified=LocalRuntime.verified();
            mInstallTitle.setText(verified ? "Runtime installed" : "Step 1    /    Import your runtime");
            setupRetry.setText(verified ? "Retry setup" : "Import runtime");
            mInstallNote.setText(Installer.loadError()==null ? "Checking local files…"
                    : verified ? "Could not start the native installer. Use an ARM64 device and restart the app."
                    : "Choose the Liberty Native 1.0.0 runtime ZIP you built on your PC. "
                       + "Keep 500 MB free on the device. Next you’ll select the game ISO and Title Update 8.");
            mExpand.setVisibility(View.GONE);
            mInstallBody.setVisibility(View.GONE);
            return;
        }
        if (Installer.running()) {
            showInstallProgress();
            return;
        }
        File checkedRoot = mDataRoot;
        new Thread(() -> {
            String reason = Installer.installState(checkedRoot);
            mMain.post(() -> {
                if (!checkedRoot.equals(mDataRoot) || isFinishing() || isDestroyed() || Installer.running()) return;
                mInstalled = reason == null;
                updateInstallViews(reason);
                refreshStatus();
                if (shortcutPending) {
                    shortcutPending = false;
                    if (mInstalled && !isFinishing() && !isDestroyed()) play();
                }
            });
        }, "InstallState").start();
    }

    private void updateInstallViews(String reason) {
        boolean running = Installer.running();
        mInstallTitle.setText(mInstalled ? "Game installed" : "Step 2    /    Install your game");
        mInstallNote.setText(mInstalled
                ? "GTA IV with Title Update 8 is installed and ready."
                : "You need your own USA disc image and Title Update 8 (0.0.8.5)."
                        + (reason != null && !reason.equals("not installed")
                        && new File(Installer.installRoot(mDataRoot), "game").exists()
                        ? "\nCurrent installation: " + reason : ""));
        boolean showBody = !mInstalled || mExpanded || running;
        mExpand.setVisibility(showBody ? View.GONE : View.VISIBLE);
        mInstallBody.setVisibility(showBody ? View.VISIBLE : View.GONE);
        for (int i = 0; i < SOURCE_LABELS.length; ++i) {
            showSource(i);
        }
        if (sourceJobs[SOURCE_GAME] != null) {
            mInspectionText.setText("");
            mInspectionText.setTextColor(ICE);
        } else if (mInspection != null && mSources[SOURCE_GAME] != null) {
            mInspectionText.setText(mInspection.summary);
            mInspectionText.setTextColor(mInspection.supported ? GREEN : color(R.color.picker_error));
        } else {
            mInspectionText.setText("");
        }
        boolean gameReady = mSources[SOURCE_GAME] != null && mInspection != null
                && mInspection.supported && mSources[SOURCE_UPDATE] != null;
        boolean episodesOnly = mInstalled && mSources[SOURCE_GAME] == null
                && mSources[SOURCE_UPDATE] == null
                && (mSources[SOURCE_TLAD] != null || mSources[SOURCE_TBOGT] != null);
        boolean canInstall = !running && !preparingSources() && (gameReady || episodesOnly);
        mInstall.setEnabled(canInstall);
        mInstall.setAlpha(canInstall ? 1f : 0.4f);
        mInstall.setText(episodesOnly ? "Install episodes" : "Install");
        mCancelInstall.setVisibility(running ? View.VISIBLE : View.GONE);
        if (running && mSourceRows.getVisibility() != View.GONE) selectPage(2,false);
        mSourceRows.setVisibility(running ? View.GONE : View.VISIBLE);
        mInstall.setVisibility(running ? View.GONE : View.VISIBLE);
        mProgress.setVisibility(running ? View.VISIBLE : View.GONE);
        if (!running) mProgressText.setText("");
        mPlay.setAlpha(mBusy || running ? 0.5f : 1f);
    }

    private boolean preparingSources() {
        for (CancellationSignal job : sourceJobs) if (job != null) return true;
        return false;
    }

    private void stopSource(int index) {
        CancellationSignal signal = sourceJobs[index];
        sourceJobs[index] = null;
        if (signal != null) new Thread(signal::cancel, "SetupCopyCancel").start();
    }

    private void clearSource(int index) {
        if (Installer.running()) return;
        stopSource(index);
        File target = mDataRoot;
        String old = mSources[index];
        if (old != null && !old.startsWith("content://")) {
            SOURCE_IO.execute(() -> SafSourceCopy.discardCopies(target, new String[]{old}));
        }
        mSources[index] = requested[index] = labels[index] = notes[index] = null;
        if (index == SOURCE_GAME) mInspection = null;
        updateInstallViews(null);
    }

    private void resetSources() {
        Arrays.fill(mSources, null);
        Arrays.fill(requested, null);
        Arrays.fill(labels, null);
        Arrays.fill(notes, null);
        mInspection = null;
    }

    private void showSource(int index) {
        String line = notes[index] != null ? notes[index] : labels[index];
        mSourceValues[index].setText(line == null ? "Not selected" : line);
        mSourceValues[index].setTextColor(notes[index] != null
                ? (sourceJobs[index] != null ? ICE : color(R.color.picker_error))
                : (labels[index] != null ? GREEN : color(R.color.picker_muted)));
        chooseButtons[index].setEnabled(sourceJobs[index] == null);
        clearButtons[index].setText(sourceJobs[index] == null ? "Clear" : "Cancel");
    }

    private void resumePicks() {
        if (!mInstallerReady || Installer.running() || isDestroyed() || isFinishing()) return;
        for (int i = 0; i < requested.length; i++) {
            if (requested[i] != null && sourceJobs[i] == null && mSources[i] == null)
                onSourcePicked(i, Uri.parse(requested[i]));
        }
    }

    @SuppressWarnings("deprecation")
    private void chooseSource(int index) {
        if (mBusy || Installer.running() || sourceJobs[index] != null) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQUEST_SOURCE + index);
        } catch (RuntimeException unavailable) {
            notes[index] = "No Android file picker is available.";
            showSource(index);
        }
    }

    private static Uri singleSource(Intent data) {
        if (data == null) return null;
        if (data.getData() != null) return data.getData();
        android.content.ClipData clip = data.getClipData();
        return clip != null && clip.getItemCount() == 1 ? clip.getItemAt(0).getUri() : null;
    }

    private void onSourcePicked(int index, Uri uri) {
        if (isFinishing() || isDestroyed() || Installer.running()) return;
        selectPage(2, false);
        mExpanded = true;
        if (uri == null || !"content".equals(uri.getScheme()) || uri.getAuthority() == null) {
            notes[index] = "The picker did not return a readable file. Choose one local file.";
            showSource(index);
            return;
        }
        requested[index] = uri.toString();
        if (!mInstallerReady) return; // Recreated while the Android picker was open.
        stopSource(index);
        CancellationSignal signal = new CancellationSignal();
        sourceJobs[index] = signal;
        notes[index] = "Selected  ·  Waiting to check file…";
        if (index == SOURCE_GAME) mInspection = null;
        File target = mDataRoot;
        Context app = getApplicationContext();
        updateInstallViews(null);
        SOURCE_IO.execute(() -> {
            SafSourceCopy.Selection result = null;
            String trouble = null;
            try {
                result = SafSourceCopy.stage(app, target, index, uri, signal, signal::isCanceled,
                        progress -> mMain.post(() -> {
                            if (sourceJobs[index] != signal || isDestroyed() || isFinishing()) return;
                            notes[index] = progress;
                            showSource(index);
                        }));
            } catch (IOException | RuntimeException unavailable) {
                Log.w(TAG, "Setup selection " + index + " failed: " + unavailable.getClass().getSimpleName());
                trouble = unavailable instanceof IOException ? unavailable.getMessage()
                        : "Could not read this file. Choose a local file with read access.";
            }
            final SafSourceCopy.Selection selection = result;
            final String message = trouble;
            mMain.post(() -> {
                if (sourceJobs[index] != signal || isFinishing() || isDestroyed()) return;
                sourceJobs[index] = null;
                if (selection != null && target.equals(mDataRoot) && !signal.isCanceled()) {
                    mSources[index] = selection.source;
                    labels[index] = selection.label;
                    if (index == SOURCE_GAME) mInspection = selection.inspection;
                    notes[index] = null;
                    Log.i(TAG, "Setup selection " + index + " ready, direct=" + selection.source.startsWith("content://"));
                } else {
                    requested[index] = mSources[index] = labels[index] = null;
                    notes[index] = message == null || message.isEmpty()
                            ? "Could not select this file. Choose it again." : message;
                }
                updateInstallViews(null);
            });
        });
    }



    private void startInstall() {
        if(mBusy || preparingSources() || !mInstallerReady || Installer.running()) return;
        if (!volumeReady()) return;
        boolean episodesOnly = mSources[SOURCE_GAME] == null;
        if (!Installer.start(getApplicationContext(), mSources[SOURCE_GAME], mSources[SOURCE_UPDATE], mSources[SOURCE_TLAD],
                mSources[SOURCE_TBOGT], mDataRoot)) {
            toast("An installation is already running.");
            return;
        }
        Log.i(TAG, "installation started" + (episodesOnly ? " (episodes only)" : ""));
        showInstallProgress();
        mRightScroll.post(() -> mRightScroll.smoothScrollTo(0, 0));
        mCancelInstall.requestFocus();
    }

    private void showInstallProgress() {
        mMain.removeCallbacks(installPoll);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        updateInstallViews(null);
        mInstallTitle.setText("Installing...");
        mInstallNote.setText("Keep the app open. This takes several minutes.");
        long[] progress = Installer.progress();
        long copied = progress[0];
        long total = progress[1];
        mProgress.setProgress(total > 0 ? (int) Math.min(1000, copied * 1000 / total) : 0);
        mProgressText.setText(total > 0
                ? String.format(Locale.ROOT, "%.1f of %.1f GB (%d%%)", copied / 1e9, total / 1e9,
                copied * 100 / total)
                : "Checking the sources...");
        mStatus.setText(total > 0
                ? String.format(Locale.ROOT, "Installing the game... %d%%", copied * 100 / total)
                : "Installing the game...");
        if (Installer.running()) {
            mMain.postDelayed(installPoll, 300);
            return;
        }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        String result = Installer.takeResult();
        if (result != null && result.isEmpty()) {
            toast("Installation complete. Press Play.");
            final File installedRoot=mDataRoot;
            final String[] setupSources=mSources.clone();
            SOURCE_IO.execute(()->SafSourceCopy.discardCopies(installedRoot, setupSources));
            mSourceStatus.setText("");
            resetSources();
            mExpanded = false;
            refreshInstall();
            mPlay.requestFocus();
        } else {
            if (result != null) {
                new AlertDialog.Builder(this)
                        .setTitle("Installation failed")
                        .setMessage(result)
                        .setPositiveButton("OK", null)
                        .show();
            }
            refreshInstall();
        }
    }

    // ---------------------------------------------------------------- drivers

    private File customRoot() {
        return new File(ThorStorage.primary(this), "drivers");
    }

    private void refreshDrivers() {
        String current = currentDriverMode();
        mDrivers.setOnCheckedChangeListener(null);
        mDrivers.clearCheck();
        mDrivers.removeAllViews();
        mDriverModes.clear();
        addDriver(DriverBridge.SYSTEM, "System driver",
                "The Vulkan driver supplied by your device");
        boolean bundled=DriverBridge.bundledSupported();
        if (bundled || DriverSelection.BUILTIN.equals(current)) {
            addDriver(DriverSelection.BUILTIN, MubEmu360.LABEL,
                    bundled ? "Built in  ·  Mesa 26.3.3 for Adreno 740" :
                            "Requires Adreno 740, Android 12+ and 4 KiB pages");
            mDrivers.getChildAt(mDrivers.getChildCount()-1).setEnabled(bundled);
        }
        File[] packages = customRoot().listFiles();
        if (packages != null) {
            Arrays.sort(packages);
            for (File dir : packages) {
                if (!DriverSelection.validBasename(dir.getName()) || !dir.isDirectory()
                        || java.nio.file.Files.isSymbolicLink(dir.toPath()) || !hasLibrary(dir)) continue;
                JSONObject meta = readMeta(dir);
                boolean pinned = VerifiedTurnipZ.DIRECTORY.equals(dir.getName());
                String name = pinned ? "TurnipZ 0.5.0" :
                        meta != null ? meta.optString("name", dir.getName()) : dir.getName();
                if (MubEmu360.LABEL.equalsIgnoreCase(name.trim())) name += " (imported)";
                String details = meta == null ? "Imported driver" : join(
                        meta.optString("description"), meta.optString("driverVersion"),
                        meta.optString("author").isEmpty() ? "" : "by " + meta.optString("author"));
                boolean supported = !pinned || supportsVerifiedTurnipZ();
                if (!supported) details = "Requires Android 11+, 4 KiB pages and an Adreno 650 or 740.";
                addDriver(DriverBridge.CUSTOM_PREFIX + dir.getName(), name,
                        details.isEmpty() ? "Imported driver" : details);
                if (!supported) mDrivers.getChildAt(mDrivers.getChildCount()-1).setEnabled(false);
            }
        }
        if (!mDriverModes.contains(current) && current.startsWith(DriverBridge.CUSTOM_PREFIX)) {
            addDriver(current, "Missing imported driver", "Reimport the ZIP or select the system driver.");
            mDrivers.getChildAt(mDrivers.getChildCount()-1).setEnabled(false);
        }
        int index = mDriverModes.indexOf(current);
        if (index < 0) index = 0;
        mDrivers.check(index + 1);
        mDrivers.setOnCheckedChangeListener((group, id) -> onDriverChecked(id));
        updateDriverNote(index);
        updateLaunchDetails();
    }

    private void addDriver(String mode, String name, String details) {
        mDriverModes.add(mode);
        RadioButton button = new RadioButton(this);
        button.setId(mDriverModes.size());
        if (details.length() > 80) details = details.substring(0, 77).trim() + "...";
        android.text.SpannableStringBuilder label = new android.text.SpannableStringBuilder(name);
        label.append('\n');
        int start = label.length();
        label.append(details);
        label.setSpan(new android.text.style.RelativeSizeSpan(0.8f), start, label.length(), 0);
        label.setSpan(new android.text.style.ForegroundColorSpan(color(R.color.picker_muted)),
                start, label.length(), 0);
        button.setTypeface(body);
        button.setText(label);
        button.setTextColor(color(R.color.picker_text));
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        button.setPadding(dp(6), dp(8), dp(6), dp(8));
        button.setBackground(focusBackground(Color.TRANSPARENT));
        button.setButtonTintList(MenuPatina.radio());
        mDrivers.addView(button, new RadioGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void onDriverChecked(int id) {
        int index = id - 1;
        if (index < 0 || index >= mDriverModes.size()) return;
        if (!mDrivers.getChildAt(index).isEnabled()) { refreshDrivers(); return; }
        if (!writeDriverMode(mDriverModes.get(index))) { refreshDrivers(); return; }
        updateDriverNote(index);
        updateLaunchDetails();
    }

    private void updateDriverNote(int index) {
        String mode = index >= 0 && index < mDriverModes.size() ? mDriverModes.get(index) : "";
        boolean custom = mode.startsWith(DriverBridge.CUSTOM_PREFIX);
        if (index>=0 && !mDrivers.getChildAt(index).isEnabled()) {
            mRemove.setVisibility(View.GONE);
            mRemove.setEnabled(false);
            mRemove.setAlpha(0.4f);
            mDriverNote.setText("Saved driver unavailable. Choose System driver to recover.");
            return;
        }
        mRemove.setVisibility(custom ? View.VISIBLE : View.GONE);
        mRemove.setEnabled(custom);
        mRemove.setAlpha(custom ? 1f : 0.4f);
        mDriverNote.setText(custom ? "Imported driver selected" : "Active on your next launch");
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

    private void removeSelectedDriver() {
        int index = mDrivers.getCheckedRadioButtonId() - 1;
        if (index < 0 || index >= mDriverModes.size()) return;
        String mode = mDriverModes.get(index);
        if (!mode.startsWith(DriverBridge.CUSTOM_PREFIX)) return;
        String name = mode.substring(DriverBridge.CUSTOM_PREFIX.length());
        if (!DriverSelection.validBasename(name)) return;
        File dir = new File(customRoot(), name);
        new AlertDialog.Builder(this).setTitle("Remove imported driver?")
                .setMessage(name + " will be removed. The system driver will be selected.")
                .setNegativeButton("Cancel", null).setPositiveButton("Remove", (d, i) -> {
                    if (!mode.equals(currentDriverMode()) || !writeDriverMode(DriverBridge.SYSTEM)) return;
                    deleteRecursively(dir);
                    refreshDrivers();
                    toast(dir.exists() ? "Some driver files could not be removed." : "Driver removed.");
                }).show();
    }

    private boolean supportsVerifiedTurnipZ(){
        try { return DriverBridge.pinnedSupported(); }
        catch(RuntimeException e){return false;}
    }
    private void promptVerifiedTurnipZ(){
        if(mBusy)return;
        if(!supportsVerifiedTurnipZ()){
            new AlertDialog.Builder(this).setTitle("Unsupported Turnip Z configuration")
                    .setMessage("The pinned release needs Android 11+, 4 KiB pages and a recognised ARM64 Adreno 650 or 740 device. Your driver is unchanged.")
                    .setPositiveButton("OK",null).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle("Download TurnipZ 0.5.0?")
                .setMessage("Download the 3 MB release from its publisher on GitHub and verify it before adding it to the driver list. Your active driver stays selected.")
                .setNegativeButton("Cancel",null).setPositiveButton("Download",(d,which)->downloadVerifiedTurnipZ()).show();
    }
    private void downloadVerifiedTurnipZ(){
        if(mBusy||!supportsVerifiedTurnipZ())return;
        setBusy(true,"Downloading verified driver...");
        new Thread(()->{
            String outcome;
            try{
                VerifiedTurnipZ.downloadAndInstall(customRoot().toPath());
                outcome="Verified TurnipZ added. Select it in Drivers to use it.";
            }catch(IOException|RuntimeException e){
                // Do not log signed redirect queries or arbitrary response text.
                Log.w(TAG,"Pinned driver import failed ("+e.getClass().getSimpleName()+")");
                outcome="Driver download or verification failed. Your current driver is unchanged.";
            }
            String finalOutcome=outcome;
            mMain.post(()->{
                if(isFinishing()||isDestroyed())return;
                setBusy(false,null);refreshDrivers();toast(finalOutcome);
            });
        },"TurnipZVerifiedImport").start();
    }

    @SuppressWarnings("deprecation")
    private void pickDriverZip() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {
                "application/zip", "application/x-zip-compressed", "application/octet-stream"});
        try {
            startActivityForResult(intent, REQUEST_DRIVER_ZIP);
        } catch (Exception e) {
            toast("No file picker is available on this device.");
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode==REQUEST_RUNTIME) {
            if (resultCode==RESULT_OK && data!=null) importRuntime(singleSource(data));
            return;
        }
        if (lsfg.onActivityResult(this, requestCode, resultCode, data)) return;
        if (requestCode >= REQUEST_SOURCE && requestCode < REQUEST_SOURCE + SOURCE_LABELS.length) {
            if (resultCode == RESULT_OK) {
                onSourcePicked(requestCode - REQUEST_SOURCE, singleSource(data));
            }
            return;
        }
        if (requestCode != REQUEST_DRIVER_ZIP || resultCode != RESULT_OK || mBusy) return;
        Uri uri = singleSource(data);
        if (uri == null || !"content".equals(uri.getScheme())) { toast("Select one driver ZIP."); return; }
        setBusy(true, "Importing driver...");
        new Thread(() -> {
            String message;
            try {
                message = importDriver(uri);
            } catch (IOException | RuntimeException e) {
                Log.e(TAG, "driver import failed", e);
                message = "Import failed: " + e.getMessage();
            }
            final String finalMessage = message;
            mMain.post(() -> {
                setBusy(false, null);
                refreshDrivers();
                toast(finalMessage);
            });
        }, "DriverImport").start();
    }

    /** Validate in isolation, then publish without replacing a selected or pinned package. */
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

    private void shortcutOptions() {
        ComponentName game = new ComponentName(this, "com.libertyrecomp.CocoonGame");
        PackageManager packages = getPackageManager();
        boolean visible = packages.getComponentEnabledSetting(game)
                == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        String action = visible ? "Hide GTA IV app icon" : "Show GTA IV app icon for Cocoon";
        new AlertDialog.Builder(this).setTitle("Grand Theft Auto IV")
                .setItems(new String[]{action, "Pin Android shortcut"}, (dialog, item) -> {
                    if (item == 0) {
                        int state = visible ? PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                                : PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
                        packages.setComponentEnabledSetting(game, state, PackageManager.DONT_KILL_APP);
                        updateLaunchDetails();
                        toast(visible ? "GTA IV app icon hidden."
                                : "Add Grand Theft Auto IV from Cocoon’s Android apps list.");
                        return;
                    }
                    ShortcutManager shortcuts = getSystemService(ShortcutManager.class);
                    if (shortcuts == null || !shortcuts.isRequestPinShortcutSupported()
                            || !shortcuts.requestPinShortcut(gameShortcut(), null)) {
                        toast("Pinning unavailable. Use the GTA IV app icon option.");
                    }
                }).show();
    }

    private void chooseVolume() {
        if (preparingSources()) {
            toast("A file is being prepared. Tap Cancel beside the file before changing storage.");
            return;
        }
        if (mBusy || Installer.running()) {
            toast("Finish the current import or installation before changing storage.");
            return;
        }
        List<File> roots = ThorStorage.mounted(this);
        String[] labels = new String[roots.size()];
        for (int i = 0; i < roots.size(); i++) {
            File root = roots.get(i);
            labels[i] = (root.equals(ThorStorage.primary(this)) ? "Internal storage" : "SD card")
                    + " · " + (root.getUsableSpace() >> 30) + " GiB free"
                    + (root.equals(mDataRoot) ? " (selected)" : "");
        }
        new android.app.AlertDialog.Builder(this).setTitle("Install game data on")
                .setItems(labels, (dialog, i) -> {
                    if (mBusy || preparingSources() || Installer.running()) return;
                    if (roots.get(i).equals(mDataRoot)) return;
                    mSourceStatus.setText("");
                    mDataRoot = roots.get(i);
                    // Do not carry selected files or an old inspection into another volume.
                    resetSources();
                    mExpanded = false;
                    updateLaunchDetails();
                    getSharedPreferences("thor", MODE_PRIVATE).edit()
                            .putString("volume", mDataRoot.getAbsolutePath()).apply();
                    mInstalled = false;
                    refreshInstall();
                    refreshStatus();
                    refreshDrivers();
                }).setNegativeButton("Cancel", null).show();
    }

    private boolean volumeReady() {
        if (ThorStorage.mounted(this).contains(mDataRoot)) return true;
        toast("Reconnect this storage or choose Install location in Files.");
        return false;
    }

    private void play() {
        if (mBusy || !volumeReady()) return;
        if (!gameProcessRunning() && DriverStartup.incomplete(this,currentDriverMode())) {
            new AlertDialog.Builder(this).setTitle("Last graphics startup was interrupted")
                    .setMessage("The game closed before the selected driver finished starting. " +
                            "Try System for this launch or retry your saved driver. Your choice stays saved.")
                    .setPositiveButton("Use System once",(dialog,which)->launchReady(true))
                    .setNegativeButton("Retry selected",(dialog,which)->launchReady(false))
                    .setNeutralButton("Cancel",null).show();
            return;
        }
        launchReady(false);
    }

    private void launchReady(boolean systemOnce) {
        if (!volumeReady()) return;
        if (mBusy) return;
        if (Installer.running()) {
            toast("The game is being installed.");
            return;
        }
        if (!mInstallerReady) {
            String error=Installer.loadError();
            toast(error==null ? "Preparing the installer. Please try again shortly." : error);
            return;
        }
        if (!mInstalled) {
            selectPage(2,true);
            toast("Select your game files to install first.");
            return;
        }
        setBusy(true, "Starting...");
        new Thread(() -> {
            try { LibertyActivity.syncResources(this); }
            catch (IOException | SecurityException ex) {
                mMain.post(() -> {
                    setBusy(false,null);
                    new AlertDialog.Builder(this).setTitle("Runtime resources unavailable")
                            .setMessage(ex.getMessage()).setPositiveButton("Close",null).show();
                });
                return;
            }
            // A game process from an earlier session keeps the driver it
            // started with; end it so this launch uses the current choice.
            stopGameProcess();
            mMain.post(() -> {
                setBusy(false, null);
                Intent intent = new Intent(this, LibertyActivity.class);
                intent.putExtra("thorRoot", mDataRoot.getAbsolutePath());
                intent.putExtra(DriverStartup.SYSTEM_ONCE, systemOnce);
                android.content.SharedPreferences thor = getSharedPreferences("thor", MODE_PRIVATE);
                Overdrive.pack(intent,thor);
                FrameOptions latest=FrameOptions.read(getFilesDir().toPath());
                intent.putExtra("cap",latest.cap());
                intent.putExtra("lnRequestLSFG",latest.wantsFrames());
                startActivity(intent);
            });
        }, "LaunchGame").start();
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

    // --------------------------------------------------------------- controls

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_UP) {
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_BUTTON_L1:
                case KeyEvent.KEYCODE_BUTTON_R1:
                    selectPage((page + (event.getKeyCode()==KeyEvent.KEYCODE_BUTTON_R1 ? 1 : -1)
                            + tabs.length) % tabs.length,true);
                    return true;
                case KeyEvent.KEYCODE_BUTTON_START:
                    if (!mBusy) mPlay.performClick();
                    return true;
                case KeyEvent.KEYCODE_BUTTON_A: {
                    View focused = getCurrentFocus();
                    if (focused != null) focused.performClick();
                    return true;
                }
                case KeyEvent.KEYCODE_BUTTON_B:
                    if (mBusy) {
                        toast("Please wait for the current operation to finish.");
                    } else if (Installer.running()) {
                        toast("The game is being installed.");
                    } else {
                        finish();
                    }
                    return true;
                default:
                    break;
            }
        } else if (event.getAction() == KeyEvent.ACTION_DOWN) {
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_BUTTON_L1:
                case KeyEvent.KEYCODE_BUTTON_R1:
                case KeyEvent.KEYCODE_BUTTON_START:
                case KeyEvent.KEYCODE_BUTTON_A:
                case KeyEvent.KEYCODE_BUTTON_B:
                    return true;
                default:
                    break;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // ---------------------------------------------------------------- helpers

    private void setBusy(boolean busy, String text) {
        mBusy = busy;
        mPlay.setEnabled(!busy);
        mPlay.setAlpha(busy ? 0.5f : 1f);
        mPlay.setText(busy && text!=null ? text : (!mInstallerReady || !mInstalled ? "Set up game" : "Play"));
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

    private TextView text(String value, int sp, int colorRes) {
        TextView view = new TextView(this);
        view.setTypeface(body);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color(colorRes));
        return view;
    }

    private Button button(String label, boolean primary) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(primary ? Color.BLACK : color(R.color.picker_text));
        button.setTypeface(display);
        button.setTextSize(18);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(8),0,dp(8),0);
        button.setLetterSpacing(.04f);
        button.setStateListAnimator(null);
        button.setBackground(focusBackground(primary ? MenuPatina.BASE : LINE));
        button.setFocusable(true);
        return button;
    }

    /** A rounded fill with a bright outline while focused, for gamepad navigation. */
    private StateListDrawable focusBackground(int fill) {
        return MenuPatina.background(fill,dp(8),dp(2),dp(3));
    }

    private static GradientDrawable rounded(int fill, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(radius);
        return drawable;
    }

    private LinearLayout.LayoutParams matchWrap(int topMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = topMargin;
        return params;
    }

    private int color(int res) {
        return getResources().getColor(res, getTheme());
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }

    private static String join(String... parts) {
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (part == null || part.isEmpty()) continue;
            if (out.length() > 0) out.append(" | ");
            out.append(part);
        }
        return out.toString();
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
