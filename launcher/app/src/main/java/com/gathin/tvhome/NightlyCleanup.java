package com.gathin.tvhome;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.PowerManager;

import java.util.Calendar;

/**
 * Nightly memory cleanup (config nightly_cleanup; Oran, 2026-12-13): at about 4:00, while the TV is in standby and
 * nothing is playing, the setup app closes the apps that sit idle in memory (com.gathin.kit.action.CLEANUP), so the
 * day starts with free memory. No restart: on the Formovie projector a restart turns the lamp on.
 * One inexact alarm a day, set again each time it fires and whenever Home or its key helper starts.
 */
public final class NightlyCleanup extends BroadcastReceiver {
    private static final int HOUR = 4;
    private static final long WINDOW_MS = 30 * 60_000L;

    static void schedule(Context context) {
        try {
            if (!context.getResources().getBoolean(R.bool.nightly_cleanup)) return;
            AlarmManager alarms = context.getSystemService(AlarmManager.class);
            if (alarms == null) return;
            alarms.setWindow(AlarmManager.RTC_WAKEUP, nextRun(System.currentTimeMillis()), WINDOW_MS, intent(context));
        } catch (Exception ignored) {
        }
    }

    /** The next HOUR:00 after now. */
    static long nextRun(long now) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        c.set(Calendar.HOUR_OF_DAY, HOUR);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= now) c.add(Calendar.DAY_OF_MONTH, 1);
        return c.getTimeInMillis();
    }

    private static PendingIntent intent(Context context) {
        return PendingIntent.getBroadcast(context, 4, new Intent(context, NightlyCleanup.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        schedule(context);   // tomorrow's
        PowerManager power = context.getSystemService(PowerManager.class);
        if (power != null && power.isInteractive()) return;   // someone is watching: not tonight
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio != null && audio.isMusicActive()) return;   // music through the projector with the picture off
        QuickSettingsActivity.requestKit(context, "com.gathin.kit.action.CLEANUP", null);
    }
}
