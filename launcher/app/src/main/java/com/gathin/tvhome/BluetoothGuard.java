package com.gathin.tvhome;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

/**
 * The theme's bluetooth_guard: brings the remote back when the TV's Bluetooth has died for good.
 *
 * Seen on a Formovie C045RGN (Android 14, MediaTek USB Bluetooth, 2026-12-12): in standby the firmware suspends and
 * resumes every 16 seconds, the USB bus resets each time, and the Bluetooth stack aborts when the chip's vendor event
 * (0xfcce) arrives while it waits for an LE connection to the remote. Android restarts Bluetooth after each abort, but
 * every restart leaks one of the system's service connections; after about 2,750 of them the system cannot bind the
 * Bluetooth service at all ("bindService exceeded max service connection number per process"). Bluetooth then stays
 * off with the setting still on: the remote is dead, Remotes &amp; Accessories is empty, and only a restart helps.
 *
 * With the key on, when the screen comes on or Bluetooth turns off while it is on, and Bluetooth is wanted (the
 * setting) but still not on {@link #GRACE_MS} later, this asks the setup app to restart the TV (its REBOOT action,
 * the same one as the panel's Restart). At most once per {@link #MIN_GAP_MS}, never in the first minutes after a
 * boot and never while the screen is off, so a TV whose Bluetooth will not come back is not restarted in a loop.
 * With the key off nothing is registered and nothing runs.
 */
final class BluetoothGuard {
    private static final String TAG = "BluetoothGuard";
    static final String KEY = "bluetooth_guard";
    /** Android brings a crashed stack back within about a second; a stack still off after this is not coming back. */
    static final long GRACE_MS = 20_000L;
    /** Boot brings Bluetooth up late on a loaded TV: no verdict this soon after a start. */
    static final long BOOT_QUIET_MS = 3 * 60_000L;
    /** At most one restart of ours per this, wall clock, so a broken chip does not restart the TV in a loop. */
    static final long MIN_GAP_MS = 30 * 60_000L;
    private static final String PREFS = "bluetooth_guard";
    private static final String LAST_RESTART = "last_restart";

    private static BroadcastReceiver receiver;
    /** Made on first use, so the rules below load in a plain JVM test. */
    private static Handler main;
    private static final Runnable[] pending = new Runnable[1];

    private static Handler main() {
        if (main == null) main = new Handler(Looper.getMainLooper());
        return main;
    }

    private BluetoothGuard() {
    }

    /** Starts watching, once per process, when the theme turns the key on. */
    static void watch(Context context) {
        if (receiver != null || !HeaderExtras.themeFlag(context, KEY)) return;
        Context app = context.getApplicationContext();
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())
                        || intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_OFF) {
                    checkSoon(app);
                }
            }
        };
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        try {
            // System broadcasts; RECEIVER_NOT_EXPORTED still receives them.
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                app.registerReceiver(receiver, filter);
            }
        } catch (RuntimeException e) {
            receiver = null;
            return;
        }
        checkSoon(app);
    }

    /** Looks again after the grace time; a newer request replaces an older one. */
    static void checkSoon(Context app) {
        if (!HeaderExtras.themeFlag(app, KEY)) return;
        if (pending[0] != null) main().removeCallbacks(pending[0]);
        pending[0] = () -> {
            pending[0] = null;
            check(app);
        };
        main().postDelayed(pending[0], GRACE_MS);
    }

    /** Bluetooth is wanted (the setting is on) but the adapter is not on: the state the guard is for. */
    static boolean dead(Context context) {
        return wanted(context) && !on(context);
    }

    static boolean wanted(Context context) {
        try {
            return Settings.Global.getInt(context.getContentResolver(), "bluetooth_on", 0) != 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    static boolean on(Context context) {
        try {
            BluetoothManager manager = context.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = manager != null ? manager.getAdapter() : null;
            if (adapter == null) return false;
            int state = adapter.getState();
            return state == BluetoothAdapter.STATE_ON || state == BluetoothAdapter.STATE_TURNING_ON;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static void check(Context app) {
        if (!dead(app)) return;
        PowerManager power = app.getSystemService(PowerManager.class);
        boolean interactive = power == null || power.isInteractive();
        long sinceLast = System.currentTimeMillis()
                - app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(LAST_RESTART, 0);
        if (!shouldRestart(SystemClock.elapsedRealtime(), interactive, sinceLast)) {
            Log.i(TAG, "Bluetooth is wanted but off; not restarting now (boot, screen off or restarted lately)");
            return;
        }
        Log.w(TAG, "Bluetooth is wanted but has stayed off: restarting the TV so the remote works again");
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(LAST_RESTART, System.currentTimeMillis()).commit();
        Toast.makeText(app, R.string.bt_guard_restarting, Toast.LENGTH_LONG).show();
        // A moment for the message to be read.
        main().postDelayed(() -> QuickSettingsActivity.requestRestart(app), 3000);
    }

    /** The guard's rules, apart from the TV, for the unit test. */
    static boolean shouldRestart(long uptimeMs, boolean interactive, long sinceLastRestartMs) {
        return interactive && uptimeMs >= BOOT_QUIET_MS && sinceLastRestartMs >= MIN_GAP_MS;
    }
}
