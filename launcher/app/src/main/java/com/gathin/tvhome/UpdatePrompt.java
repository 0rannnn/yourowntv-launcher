package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * "A new version is available to download!": each time Home comes up (the TV turned on, or Back/Home from an app)
 * while the version online is newer than this Home, a card says so, with the version, a button that opens our setup
 * app (which downloads and installs the new version itself) and one that closes the card. Oran asked for it on every
 * return to Home until the TV is updated (2026-12-09).
 *
 * The version online is version.json on the download site (deploy.py writes it on every publish; its "version" is the
 * pack number both apps carry as versionName). The site's address is read from the setup app's own assets/site.txt, so
 * nothing is written here twice. The answer is kept for a while, so coming back to Home does not ask the site each
 * time.
 */
final class UpdatePrompt {
    private static final String TAG = "UpdatePrompt";
    private static final String PREFS = "update_prompt";
    /** How long an answer from the site counts. */
    private static final long FRESH_MS = 20 * 60_000L;
    private static final String KIT = AppUpdates.KIT;

    private static View shown;
    private static volatile boolean checking;

    private UpdatePrompt() {
    }

    /** Home came up: show the card if a newer version is online (looked up in the background when due). */
    static void onResume(Activity activity, FrameLayout root) {
        // A card left on a Home that was rebuilt (language, theme change) is gone with it.
        if (shown != null && (shown.getParent() != root)) shown = null;
        int own = ownVersion(activity);
        if (own <= 0 || root == null || shown != null) return;
        if (activity.getPackageManager().getLaunchIntentForPackage(KIT) == null
                && activity.getPackageManager().getLeanbackLaunchIntentForPackage(KIT) == null) return;
        SharedPreferences prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        int known = prefs.getInt("online", -1);
        long at = prefs.getLong("at", 0);
        if (known > own) show(activity, root, known, own);
        if (System.currentTimeMillis() - at < FRESH_MS || checking) return;
        checking = true;
        Context app = activity.getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            int online = onlineVersion(app);
            if (online > 0) prefs.edit().putInt("online", online).putLong("at", System.currentTimeMillis()).apply();
            main.post(() -> {
                checking = false;
                if (online > own && !activity.isFinishing() && activity.hasWindowFocus()) show(activity, root, online, own);
            });
        }, "update-check").start();
    }

    /** 1001 is shown as "V1.1", 1010 as "V2.0"; an old pack number as it was. */
    static String label(int version) {
        if (version < 1000) return String.valueOf(version);
        int step = version - 1000;
        return "V" + (1 + step / 10) + "." + (step % 10);
    }

    /** This Home's version: its versionCode from V1.0 on (1000 + the step), else the old pack number; 0 without one. */
    private static int ownVersion(Context ctx) {
        try {
            android.content.pm.PackageInfo info = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (info.getLongVersionCode() >= 1000) return (int) info.getLongVersionCode();
            String name = info.versionName;
            return name != null && name.matches("\\d+") ? Integer.parseInt(name) : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    /** The pack number online, -1 when no site answers. Network: off the main thread. */
    private static int onlineVersion(Context ctx) {
        for (String site : sites(ctx)) {
            HttpURLConnection http = null;
            try {
                http = (HttpURLConnection) new URL(site + "/version.json").openConnection();
                http.setConnectTimeout(8000);
                http.setReadTimeout(8000);
                http.setUseCaches(false);
                if (http.getResponseCode() != 200) continue;
                return new JSONObject(read(http.getInputStream())).optInt("code", -1);   // "code" since V1.0; older uploads had only the pack number
            } catch (Exception e) {
                Log.i(TAG, site + ": " + e.getMessage());
            } finally {
                if (http != null) http.disconnect();
            }
        }
        return -1;
    }

    /** The download sites, from the setup app's assets/site.txt (one https:// address per line). */
    private static String[] sites(Context ctx) {
        try (InputStream in = ctx.createPackageContext(KIT, 0).getAssets().open("site.txt")) {
            java.util.List<String> out = new java.util.ArrayList<>();
            for (String line : read(in).split("\n")) if (line.trim().startsWith("https://")) out.add(line.trim());
            return out.toArray(new String[0]);
        } catch (Exception e) {
            return new String[0];
        }
    }

    private static String read(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        for (int n; (n = in.read(buf)) > 0; ) bytes.write(buf, 0, n);
        return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
    }

    // ---- the card ------------------------------------------------------------------------------------------------

    private static void show(Activity activity, FrameLayout root, int online, int own) {
        if (shown != null) return;
        float d = activity.getResources().getDisplayMetrics().density;
        boolean hebrew = HebrewFont.hebrew(activity);

        FrameLayout shade = new FrameLayout(activity);
        shade.setBackgroundColor(0x99000000);
        shade.setClickable(true);
        shade.setElevation(40 * d);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable sheet = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xF22A2F3A, 0xF2181B22});
        sheet.setCornerRadius(26 * d);
        sheet.setStroke(Math.round(1.5f * d), 0x40FFFFFF);
        card.setBackground(sheet);
        int pad = Math.round(32 * d);
        card.setPadding(pad, Math.round(28 * d), pad, Math.round(26 * d));

        // The title is Oran's own words, in Hebrew on every TV; a TV in another language gets its translation below.
        TextView title = text(activity, "גרסה חדשה זמינה להורדה!", 28, R.string.font_medium, 0xFFFFFFFF);
        TextView detail = text(activity, activity.getString(R.string.update_prompt_detail, label(online),
                label(own)), 17, R.string.font_regular, 0xCCFFFFFF);
        LinearLayout.LayoutParams full = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        card.addView(title, full);
        if (!hebrew) {
            TextView local = text(activity, activity.getString(R.string.update_prompt_title), 18, R.string.font_regular, 0xE6FFFFFF);
            LinearLayout.LayoutParams localLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            localLp.topMargin = Math.round(6 * d);
            card.addView(local, localLp);
        }
        LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        detailLp.topMargin = Math.round(10 * d);
        card.addView(detail, detailLp);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        // Room for the focused button to grow without its edge being cut.
        row.setClipChildren(false);
        row.setClipToPadding(false);
        int grow = Math.round(8 * d);
        row.setPadding(grow, grow, grow, grow);
        card.setClipChildren(false);
        TextView download = button(activity, activity.getString(R.string.update_prompt_download), true);
        TextView later = button(activity, activity.getString(R.string.update_prompt_later), false);
        // The launcher lays out left to right: in Hebrew the main button goes on the right by hand.
        TextView first = hebrew ? later : download, second = hebrew ? download : later;
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(Math.round(170 * d), Math.round(52 * d));
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(Math.round(170 * d), Math.round(52 * d));
        b2.leftMargin = Math.round(16 * d);
        row.addView(first, b1);
        row.addView(second, b2);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = Math.round(16 * d);
        card.addView(row, rowLp);

        shade.addView(card, new FrameLayout.LayoutParams(Math.round(600 * d),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(shade, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        shown = shade;

        Runnable close = () -> {
            if (shown != shade) return;
            root.removeView(shade);
            shown = null;
            keyHandler = null;
        };
        download.setOnClickListener(v -> {
            close.run();
            Intent open = activity.getPackageManager().getLeanbackLaunchIntentForPackage(KIT);
            if (open == null) open = activity.getPackageManager().getLaunchIntentForPackage(KIT);
            if (open != null) {
                try {
                    activity.startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    AppUpdates.opened(activity, KIT);
                } catch (Exception e) {
                    Log.w(TAG, "could not open the setup app", e);
                }
            }
        });
        later.setOnClickListener(v -> close.run());
        // While the card is up Home hands it every key (MainActivity.dispatchKeyEvent): Left/Right pick a button,
        // OK presses it, Back closes the card. Done by hand, not with view focus, which Home's ring takes back.
        TextView[] order = {first, second};
        int[] at = {first == download ? 0 : 1};
        Runnable paintAll = () -> {
            for (int i = 0; i < 2; i++) ((Runnable) order[i].getTag()).run();
        };
        Runnable[] select = new Runnable[1];
        select[0] = () -> {
            for (int i = 0; i < 2; i++) order[i].setSelected(i == at[0]);
            paintAll.run();
        };
        select[0].run();
        keyHandler = event -> {
            int code = event.getKeyCode();
            boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
            switch (code) {
                case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_ESCAPE:
                    if (!down) close.run();
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (down) { at[0] = 0; select[0].run(); }
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (down) { at[0] = 1; select[0].run(); }
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    if (!down) order[at[0]].performClick();
                    return true;
                case KeyEvent.KEYCODE_HOME:
                case KeyEvent.KEYCODE_SETTINGS:
                case KeyEvent.KEYCODE_VOLUME_UP:
                case KeyEvent.KEYCODE_VOLUME_DOWN:
                case KeyEvent.KEYCODE_VOLUME_MUTE:
                case KeyEvent.KEYCODE_POWER:
                    return false;
                default:
                    return true;
            }
        };
        HebrewFont.apply(shade);
    }

    private static java.util.function.Predicate<KeyEvent> keyHandler;

    /** A key while the card is up: true when the card used it (Home does nothing more with it). */
    static boolean key(KeyEvent event) {
        return keyHandler != null && keyHandler.test(event);
    }

    /** Whether the card is on screen (Home's Back handling leaves it to the card). */
    static boolean showing() {
        return shown != null && shown.isAttachedToWindow();
    }

    private static TextView text(Activity activity, String value, int sp, int font, int color) {
        TextView t = new TextView(activity);
        t.setText(value);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(UiFont.get(activity, font));
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private static TextView button(Activity activity, String label, boolean main) {
        float d = activity.getResources().getDisplayMetrics().density;
        TextView b = text(activity, label, 18, R.string.font_medium, main ? 0xFF10131A : 0xFFFFFFFF);
        b.setFocusable(false);
        b.setClickable(true);
        Runnable paint = () -> {
            boolean focused = b.isSelected();
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(26 * d);
            if (main) bg.setColor(focused ? 0xFFFFFFFF : 0xD9FFFFFF);
            else bg.setColor(focused ? 0x4DFFFFFF : 0x1FFFFFFF);
            if (focused) bg.setStroke(Math.round(3 * d), 0xFF5FB4FF);
            b.setBackground(bg);
            b.setTextColor(main ? 0xFF10131A : 0xFFFFFFFF);
            b.animate().scaleX(focused ? 1.06f : 1f).scaleY(focused ? 1.06f : 1f).setDuration(140).start();
        };
        b.setTag(paint);
        paint.run();
        return b;
    }
}
