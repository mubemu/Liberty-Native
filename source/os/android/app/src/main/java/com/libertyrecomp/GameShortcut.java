package com.libertyrecomp;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Intent;
import android.os.Bundle;

public final class GameShortcut extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String play = "com.mubemu.libertynative.PLAY";
        if (Intent.ACTION_CREATE_SHORTCUT.equals(getIntent().getAction())) {
            Intent result = new Intent().putExtra(Intent.EXTRA_SHORTCUT_NAME, "Grand Theft Auto IV")
                    .putExtra(Intent.EXTRA_SHORTCUT_INTENT, new Intent(this, GameShortcut.class).setAction(play))
                    .putExtra(Intent.EXTRA_SHORTCUT_ICON_RESOURCE,
                            Intent.ShortcutIconResource.fromContext(this, R.drawable.ln_mark));
            setResult(RESULT_OK, result);
        } else {
            for (ActivityManager.AppTask task : getSystemService(ActivityManager.class).getAppTasks()) {
                android.content.ComponentName top = task.getTaskInfo().topActivity;
                if (top != null && LibertyActivity.class.getName().equals(top.getClassName())) {
                    task.moveToFront();
                    finish();
                    return;
                }
            }
            startActivity(new Intent(this, LauncherActivity.class).setAction(play)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        }
        finish();
    }
}
