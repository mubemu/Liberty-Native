package com.libertyrecomp;

import android.annotation.TargetApi;
import android.app.AlertDialog;
import android.os.Build;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.util.AtomicFile;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;

/** A regular modal game-window dialog (no overlay permission, no new Activity, no game restart).
 * With its own focused window, SDL keeps ownership of the original surface. */
final class ThorQuickMenu {
    private final LibertyActivity host;
    private final Overdrive session;
    private final Path privateDir;
    private AlertDialog dialog;
    private boolean overlayEnabled;
    private static AtomicFile overlayFile(File root) {
        return new AtomicFile(new File(root, "next-overlay-v1"));
    }
    static Boolean pendingOverlay(File root) {
        try (var in = overlayFile(root).openRead()) {
            int value = in.read();
            if ((value == 0 || value == 1) && in.read() == -1) return value != 0;
        } catch (IOException | SecurityException ignored) {}
        return null;
    }
    static void clearPendingOverlay(File root) { overlayFile(root).delete(); }

    private boolean saveOverlay(boolean visible) {
        AtomicFile file = overlayFile(privateDir.toFile());
        java.io.FileOutputStream out = null;
        try {
            out = file.startWrite();
            out.write(visible ? 1 : 0);
            file.finishWrite(out);
            return true;
        } catch (IOException | SecurityException failed) {
            if (out != null) file.failWrite(out);
            return false;
        }
    }
    private Runnable removeSystemBack;
    /** Pair events across repetitions and focus transitions; ignore stale/cross-device releases. */
    private static final class Press {
        private boolean active;
        private int device, scan;
        private long start;
        void reset() { active = false; }
        boolean take(KeyEvent e) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                device = e.getDeviceId(); scan = e.getScanCode(); start = e.getDownTime(); active = true;
            }
            boolean match = active && device == e.getDeviceId() && scan == e.getScanCode()
                    && start == e.getDownTime();
            if (match && e.getAction() == KeyEvent.ACTION_UP) active = false;
            return match;
        }
    }
    private final Press backPress = new Press();
    ThorQuickMenu(LibertyActivity host, Overdrive session) {
        this.host = host; this.session = session; privateDir = host.getFilesDir().toPath();
        overlayEnabled = session.overlay;
        if (Build.VERSION.SDK_INT >= 33) removeSystemBack = Back33.register(host, this::open);
    }
    @TargetApi(33)
    private static final class Back33 {
        static Runnable register(LibertyActivity host, Runnable open) {
            OnBackInvokedDispatcher dispatcher = host.getOnBackInvokedDispatcher();
            OnBackInvokedCallback callback = open::run;
            // SDL may register a default-priority synthetic key callback. This window's menu takes
            // precedence; the Dialog's own window handles Back to dismiss while it has focus.
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY,callback);
            return () -> dispatcher.unregisterOnBackInvokedCallback(callback);
        }
    }
    boolean handle(KeyEvent e) {
        if (e.getKeyCode() != KeyEvent.KEYCODE_BACK || e.isFromSource(InputDevice.SOURCE_MOUSE)) return false;
        // Some handhelds expose their physical Linux KEY_BACK (158) via a composite controller.
        // A controller Select/View button remapped to BACK is not that key; keep its SDL path.
        if (e.getScanCode() != 158) {
            if (e.isFromSource(InputDevice.SOURCE_GAMEPAD) || e.isFromSource(InputDevice.SOURCE_JOYSTICK))
                return false;
            // SDL also checks the device: composite controllers may send KEYBOARD/UNKNOWN events.
            InputDevice input = e.getDevice();
            if (input != null && (input.supportsSource(InputDevice.SOURCE_GAMEPAD)
                    || input.supportsSource(InputDevice.SOURCE_JOYSTICK))) return false;
        }
        int action = e.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false;
        if (backPress.take(e) && action == KeyEvent.ACTION_UP && !e.isCanceled()) open();
        return true;
    }
    private int dp(int value) {
        return Math.round(value * host.getResources().getDisplayMetrics().density);
    }

    private TextView note(LinearLayout pane, String message) {
        TextView text = new TextView(host);
        text.setText(message);
        text.setTextColor(host.getColor(R.color.picker_muted));
        text.setTextSize(14);
        text.setPadding(dp(4), dp(6), dp(4), dp(6));
        pane.addView(text, new LinearLayout.LayoutParams(-1,-2));
        return text;
    }

    private Button action(LinearLayout pane, String label) {
        Button button = new Button(host);
        button.setAllCaps(false);
        button.setText(label);
        button.setFocusable(true);
        MenuPatina.quickButton(button);
        button.setMinimumHeight(dp(48));
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1,-2);
        layout.topMargin = dp(6);
        pane.addView(button,layout);
        return button;
    }

    void open() {
        if (host.isFinishing() || host.isDestroyed() || (dialog != null && dialog.isShowing())) return;
        if(host.closeFramePanel())return;
        ScrollView scroll = new ScrollView(host);
        LinearLayout pane = new LinearLayout(host);
        pane.setOrientation(LinearLayout.VERTICAL);
        pane.setPadding(dp(18),dp(12),dp(18),dp(18));
        scroll.addView(pane);
        TextView heading = note(pane,host.getString(R.string.app_name) + "  /  " + session.name());
        heading.setTypeface(host.getResources().getFont(R.font.dm_sans_700));
        heading.setTextColor(host.getColor(R.color.picker_accent));
        Button resume = action(pane,"Resume");
        TextView status = note(pane,host.generationSummary());
        if (!session.safe) {
            Button frames=action(pane,"Frame settings");
            frames.setOnClickListener(v->{
                if (dialog!=null) dialog.dismiss();
                host.openFramePanel();
            });
        }
        boolean live = session.overlay || session.radar;
        String prefix = live ? "FPS overlay · " : "FPS overlay next launch · ";
        Button overlay = action(pane,prefix + (overlayEnabled ? "On" : "Off"));
        overlay.setOnClickListener(v -> {
            if (!saveOverlay(!overlayEnabled)) {
                status.setText("Couldn’t save the overlay setting.");
                return;
            }
            overlayEnabled = !overlayEnabled;
            if (live) host.setGameplayOverlay(overlayEnabled);
            overlay.setText(prefix + (overlayEnabled ? "On" : "Off"));
        });
        note(pane,session.safe ? "Safe mode  /  720p" : "720p  /  VSync");
        Button exit = action(pane,"Exit gameplay");
        LinearLayout confirm = new LinearLayout(host);
        confirm.setOrientation(LinearLayout.VERTICAL);
        confirm.setVisibility(View.GONE);
        pane.addView(confirm,new LinearLayout.LayoutParams(-1,-2));
        note(confirm,"Unsaved progress will be lost.");
        Button cancel = action(confirm,"Keep playing");
        Button leave = action(confirm,"Exit to launcher");
        AlertDialog menu = new AlertDialog.Builder(host,R.style.LibertyDialog).setView(scroll).create();
        dialog = menu;
        menu.setOnDismissListener(d->{ if (dialog == menu) dialog = null; });
        menu.setCanceledOnTouchOutside(false);
        resume.setOnClickListener(v -> menu.dismiss());
        exit.setOnClickListener(v -> {
            confirm.setVisibility(View.VISIBLE);
            cancel.requestFocus();
            scroll.post(() -> scroll.smoothScrollTo(0,pane.getHeight()));
        });
        cancel.setOnClickListener(v -> menu.dismiss());
        leave.setOnClickListener(v -> {
            menu.dismiss();
            host.finish();
        });
        // Gamepad B/A only have menu semantics in this separate, focused window. Android handles
        // D-pad navigation normally. Deliver A to the focused button/list row as D-pad center.
        final Press menuA = new Press(), menuB = new Press();
        menu.setOnKeyListener((d,code,event)-> {
            int a=event.getAction();
            if (code == KeyEvent.KEYCODE_BUTTON_B) {
                if (menuB.take(event) && a == KeyEvent.ACTION_UP && !event.isCanceled()) menu.dismiss();
                return true;
            }
            if (code == KeyEvent.KEYCODE_BUTTON_A && menu.getWindow()!=null
                    && (a == KeyEvent.ACTION_DOWN || a == KeyEvent.ACTION_UP)) {
                if (!menuA.take(event)) return true;
                menu.getWindow().superDispatchKeyEvent(new KeyEvent(event.getDownTime(),event.getEventTime(),
                        a,KeyEvent.KEYCODE_DPAD_CENTER,event.getRepeatCount(),event.getMetaState(),
                        event.getDeviceId(),event.getScanCode(),event.getFlags(),event.getSource()));
                return true;
            }
            return false;
        });
        menu.show();
        resume.requestFocus();
    }
    void lostFocus() { backPress.reset(); }
    void close() {
        backPress.reset();
        if (removeSystemBack != null) { removeSystemBack.run(); removeSystemBack = null; }
        if (dialog != null) { dialog.dismiss(); dialog = null; }
    }
}
