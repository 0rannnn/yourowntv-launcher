package com.gathin.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Point;
import android.util.Log;

/**
 * Test hooks for the computer over ADB, guarded by WRITE_SECURE_SETTINGS (which the adb shell has and apps do not):
 *   am broadcast -a com.gathin.tvhome.SHELL --es do panel      opens the quick panel (the Settings key's, for screenshots)
 *   am broadcast -a com.gathin.tvhome.SHELL --es do keystone   logs the projector's keystone corners (tvhome-keystone)
 *   am broadcast -a com.gathin.tvhome.SHELL --es do keystone-rewrite   writes the corners back unchanged (tests the write)
 *   am broadcast -a com.gathin.tvhome.SHELL --es do keystone-set --es to "x,y;x,y;x,y;x,y"   applies corners as read
 *   am broadcast -a com.gathin.tvhome.SHELL --es do lang --es to iw   switches Home's language (iw / en)
 */
public class ShellHooks extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String what = intent.getStringExtra("do");
        if ("panel".equals(what)) {
            context.startActivity(new Intent(context, QuickSettingsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } else if ("lang".equals(what)) {
            LauncherLocale.set(context, "iw".equals(intent.getStringExtra("to")) ? "iw" : "en");
        } else if ("keystone-rewrite".equals(what)) {
            PendingResult pending = goAsync();
            new Thread(() -> {
                Point[] p = Keystone.read(context);
                boolean ok = p != null && Keystone.write(context, p);
                Point[] after = Keystone.read(context);
                Log.i("tvhome-keystone", "rewrite " + (ok ? "ok" : "failed") + ", now "
                        + (after == null ? "?" : Keystone.encode(after)));
                pending.finish();
            }).start();
        } else if ("keystone-set".equals(what)) {
            PendingResult pending = goAsync();
            String to = intent.getStringExtra("to");
            new Thread(() -> {
                boolean ok = Keystone.write(context, Keystone.decode(to));
                Log.i("tvhome-keystone", "set " + to + ": " + (ok ? "ok" : "failed"));
                pending.finish();
            }).start();
        } else if ("keystone".equals(what)) {
            PendingResult pending = goAsync();
            new Thread(() -> {
                Point[] p = Keystone.read(context);
                Log.i("tvhome-keystone", p == null ? "no keystone service" : "corners " + Keystone.encode(p));
                pending.finish();
            }).start();
        }
    }
}
