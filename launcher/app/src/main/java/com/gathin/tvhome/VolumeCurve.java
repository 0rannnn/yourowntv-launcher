package com.gathin.tvhome;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

/**
 * A louder volume curve for a WiiM on the network (the balcony Xiaomi, WiiM Amp over HDMI ARC). Oran, 2026-11-28:
 * "keep the sound correspond to the volume level, it was on 12 but i could barely hear it". The WiiM's own scale is
 * very quiet at the bottom, so the number on our meter is no longer the WiiM's: meter d sets the WiiM to
 * 100 * (d / 100)^EXPONENT (12 -> 30, 25 -> 45, 50 -> 67, 100 -> 100), and a WiiM level read back is shown as the meter
 * number that leads to it.
 *
 * Oran OK'd our app setting the WiiM's volume over the network on every press for this (2026-11-28, "Yes, louder
 * curve"). Still nothing over CEC and no routing or eARC setting: only the WiiM's own HTTP volume, and only for a
 * volume key the remote really pressed (VolumeHold). The TV's own CEC step for the press still goes out; the exact
 * level is set again after it lands (RESET_MS), so the WiiM ends on the curve.
 */
final class VolumeCurve {
    private static final String TAG = "tvhome-volume";
    /** 12 on the meter = 30 on the WiiM: 0.12^x = 0.30. */
    static final double EXPONENT = Math.log(0.30) / Math.log(0.12);
    /** After a press the meter keeps the intended number this long, whatever the WiiM reports meanwhile. */
    static final long HOLD_INTENT_MS = 4000;

    private static volatile int intended = -1;
    private static volatile long intendedAt;

    private VolumeCurve() {
    }

    /** The curve is in use: an external sound device and a WiiM on the network that answers. */
    static boolean active(Context context) {
        return VolumeHold.externalOutput(context) && WiimLink.ready() != null;
    }

    /** Meter number 0-100 to the WiiM's volume 0-100. */
    static int toDevice(int display) {
        int d = Math.max(0, Math.min(100, display));
        if (d == 0) return 0;
        return Math.max(1, (int) Math.round(100 * Math.pow(d / 100.0, EXPONENT)));
    }

    /** The WiiM's volume 0-100 to the meter number: the smallest number that leads to it (or the nearest below). */
    static int toDisplay(int device) {
        int w = Math.max(0, Math.min(100, device));
        int d = intended;
        if (d >= 0 && toDevice(d) == w) return d;   // our own last number, as it was set
        int best = 0;
        for (int i = 0; i <= 100; i++) {
            if (toDevice(i) <= w) best = i;
            else break;
        }
        return best;
    }

    /** The meter number to show for this WiiM level: the intended one right after a press, else the WiiM's. */
    static int shown(int device) {
        if (intended >= 0 && SystemClock.uptimeMillis() - intendedAt < HOLD_INTENT_MS) return intended;
        return toDisplay(device);
    }

    /** The next meter number for a press (+1 / -1): from the last one while presses follow, else from the WiiM. */
    static int next(int direction, int devicePercent) {
        long now = SystemClock.uptimeMillis();
        int base = intended >= 0 && now - intendedAt < HOLD_INTENT_MS ? intended : toDisplay(devicePercent);
        return Math.max(0, Math.min(100, base + direction));
    }

    /** The meter number we are taking the WiiM to. */
    static void intend(int display) {
        intended = Math.max(0, Math.min(100, display));
        intendedAt = SystemClock.uptimeMillis();
    }

    static int intended() {
        return intended;
    }

    static void log(String what) {
        Log.i(TAG, what);
    }
}
