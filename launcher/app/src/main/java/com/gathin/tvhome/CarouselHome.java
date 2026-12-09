package com.gathin.tvhome;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The theme's carousel_home: nine apps as round balls on a turning ring, the one in front lowest and biggest, the
 * others rising and shrinking towards the back (a smile seen from the front), each with its shadow on the ground under
 * it. Left and Right turn the ring by one app; OK opens the app in front. The greeting, the weather and the date sit
 * top left, the round buttons (the App library, search, inputs, Wi-Fi, Bluetooth, ... and the quick panel) top right,
 * and the time big at the bottom.
 *
 * The ring is one view that draws ready-made pictures of the balls (made once per app when the apps change), so turning
 * it costs a few bitmap draws a frame and stays smooth on a projector. The turn follows a critically damped spring: a
 * press glides one place and stops without bouncing, and holding the key keeps it rolling.
 *
 * Two looks, set by carousel_style: "light" (glass balls with a white shine on top and a soft shadow under them, made for
 * a sunny sky) and "dark" (dark balls with a coloured glowing aura and a glow on the floor under them, made for a
 * neon grid). Also: carousel_show_buttons / _clock / _name (on unless false).
 */
final class CarouselHome {
    /** Apps on the ring. */
    static final int SLOTS = 9;

    private final Activity activity;
    private final float density;
    private final boolean hebrew;
    private final boolean dark;
    private final JSONObject cfg;
    private final AppAdapter adapter;
    private final Runnable onMove;
    private final Ring ring;
    private final TextView name;
    private final List<View> bar = new ArrayList<>();
    private int lastBar;

    static boolean on(Context ctx) {
        return HeaderExtras.themeFlag(ctx, "carousel_home");
    }

    CarouselHome(Activity activity, FrameLayout root, View grid, View hero, List<View> cornerButtons, AppAdapter adapter,
                 Runnable openLibrary, Runnable openPanel, Runnable onMove) {
        this.activity = activity;
        this.adapter = adapter;
        this.onMove = onMove;
        density = activity.getResources().getDisplayMetrics().density;
        hebrew = HebrewFont.hebrew(activity);
        cfg = HeaderExtras.readConfig(activity);
        dark = cfg != null && "dark".equals(cfg.optString("carousel_style", "light"));

        // The ring replaces the grid and the hero; the corner block keeps the greeting, the weather and the date.
        grid.setVisibility(View.GONE);
        hero.setVisibility(View.GONE);
        activity.findViewById(R.id.topButtons).setVisibility(View.GONE);
        restyleCornerBlock();

        ring = new Ring(activity);
        root.addView(ring, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        name = new TextView(activity);
        name.setTextColor(0xFFFFFFFF);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        name.setTypeface(UiFont.get(activity, R.string.font_medium));
        name.setGravity(Gravity.CENTER);
        name.setSingleLine(true);
        name.setLetterSpacing(0.04f);
        name.setShadowLayer(dp(8), 0, dp(1), dark ? 0xFF2AB8FF : 0x99000000);
        name.setIncludeFontPadding(false);
        if (!shows("name")) name.setVisibility(View.GONE);
        // The name and the time stacked at the bottom in one column, so they can never run into each other.
        LinearLayout foot = new LinearLayout(activity);
        foot.setOrientation(LinearLayout.VERTICAL);
        foot.setGravity(Gravity.CENTER_HORIZONTAL);
        foot.addView(name, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams footLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        footLp.bottomMargin = dp(26);
        root.addView(foot, footLp);

        if (shows("clock")) {
            TextClock clock = new TextClock(activity);
            clock.setFormat12Hour("h:mm");
            clock.setFormat24Hour("HH:mm");
            clock.setTextColor(0xFFFFFFFF);
            clock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 64f);
            clock.setIncludeFontPadding(false);
            clock.setGravity(Gravity.CENTER);
            HeaderExtras.applyClockFont(activity, clock);
            clock.setShadowLayer(dp(dark ? 14 : 10), 0, dp(dark ? 0 : 2), dark ? 0xFF2AB8FF : 0x8A000000);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(10);
            foot.addView(clock, lp);
        }
        if (shows("buttons")) root.addView(buttonRow(cornerButtons, openLibrary, openPanel), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | (hebrew ? Gravity.LEFT : Gravity.RIGHT)));

        adapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
            @Override public void onChanged() { ring.reload(); }
            @Override public void onItemRangeChanged(int start, int count) { ring.reload(); }
            @Override public void onItemRangeInserted(int start, int count) { ring.reload(); }
            @Override public void onItemRangeRemoved(int start, int count) { ring.reload(); }
            @Override public void onItemRangeMoved(int from, int to, int count) { ring.reload(); }
        });
        ring.reload();
    }

    /** Focus on the ring (Home coming back, Down from the buttons). */
    boolean focus() {
        return ring.requestFocus();
    }

    /** Up from the ring: the button used last. */
    boolean focusBar() {
        if (bar.isEmpty()) return false;
        return bar.get(Math.max(0, Math.min(lastBar, bar.size() - 1))).requestFocus();
    }

    /** A carousel_show_* setting: on unless the theme turns it off. */
    private boolean shows(String part) {
        return cfg == null || cfg.optBoolean("carousel_show_" + part, true);
    }

    // ---- top left: greeting, weather, date ---------------------------------------------------------------------

    /** The corner block without its clock (the time is at the bottom): a big greeting over the weather and the date. */
    private void restyleCornerBlock() {
        for (int id : new int[]{R.id.clock, R.id.ampm, R.id.clockDivider}) {
            View v = activity.findViewById(id);
            if (v != null) v.setVisibility(View.GONE);
        }
        View block = activity.findViewById(R.id.leftBlock);
        if (block != null) block.setPadding(dp(14), dp(6), 0, 0);
        TextView greeting = activity.findViewById(R.id.greeting);
        if (greeting != null) {
            greeting.setAllCaps(false);
            greeting.setLetterSpacing(0f);
            greeting.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f);
            greeting.setTextColor(0xFFFFFFFF);
            greeting.setTypeface(UiFont.get(activity, R.string.font_medium));
            greeting.setShadowLayer(dp(8), 0, dp(1), dark ? 0xCC2AB8FF : 0x80000000);
        }
        // With the clock gone, the weather starts the row: line it up under the greeting's first letter.
        View divider = activity.findViewById(R.id.clockDivider);
        if (divider != null && divider.getParent() instanceof ViewGroup) {
            ViewGroup row = (ViewGroup) divider.getParent();
            row.setPadding(0, dp(4), 0, 0);
            // The row is [time, am/pm, weather, divider, date]; the weather (hidden until a reading comes) and the
            // date are what is left.
            int at = row.indexOfChild(divider);
            View weather = at > 0 ? row.getChildAt(at - 1) : null;
            View dates = at + 1 < row.getChildCount() ? row.getChildAt(at + 1) : null;
            if (weather != null && weather.getId() != R.id.clock && weather.getId() != R.id.ampm) margins(weather, dp(4));
            if (dates != null) margins(dates, weather != null && weather.getId() != R.id.clock ? dp(14) : dp(4));
        }
        TextView date = activity.findViewById(R.id.date);
        if (date != null) {
            date.setTextColor(0xF2FFFFFF);
            date.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
            date.setShadowLayer(dp(6), 0, dp(1), dark ? 0xAA2AB8FF : 0x80000000);
        }
    }

    /** A child of the weather and date row: this far from what is left of it, centred in the row. */
    private static void margins(View child, int left) {
        if (!(child.getLayoutParams() instanceof LinearLayout.LayoutParams)) return;
        LinearLayout.LayoutParams m = (LinearLayout.LayoutParams) child.getLayoutParams();
        m.leftMargin = left;
        m.setMarginStart(left);
        m.rightMargin = 0;
        m.bottomMargin = 0;
        m.gravity = Gravity.CENTER_VERTICAL;
        child.setLayoutParams(m);
    }

    // ---- top right: the round buttons ---------------------------------------------------------------------------

    private View buttonRow(List<View> cornerButtons, Runnable openLibrary, Runnable openPanel) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setPadding(dp(24), dp(20), dp(26), dp(12));

        List<View> items = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ImageView library = button(R.drawable.ic_apps);
        library.setOnClickListener(v -> openLibrary.run());
        items.add(library);
        names.add(activity.getString(R.string.app_library));
        ImageView search = button(R.drawable.ic_search);
        search.setOnClickListener(v -> search());
        items.add(search);
        names.add(activity.getString(R.string.ps5_search));
        for (View b : cornerButtons) {
            TextView button = (TextView) b;
            CharSequence label = button.getContentDescription();
            items.add(adopt(button));
            names.add(label == null ? "" : label.toString());
        }
        ImageView panel = button(R.drawable.ic_tune);
        panel.setOnClickListener(v -> openPanel.run());
        items.add(panel);
        names.add(activity.getString(R.string.switch_panel));
        if (hebrew) {
            java.util.Collections.reverse(items);
            java.util.Collections.reverse(names);
        }
        for (int i = 0; i < items.size(); i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(46), dp(46));
            if (i > 0) lp.leftMargin = dp(10);
            row.addView(items.get(i), lp);
        }
        bar.addAll(items);
        lastBar = hebrew ? 0 : items.size() - 1;

        for (int i = 0; i < bar.size(); i++) {
            View v = bar.get(i);
            final int index = i;
            v.setContentDescription(names.get(i));
            v.setOnFocusChangeListener((view, focused) -> {
                styleButton(view, focused);
                if (focused) lastBar = index;
            });
            v.setOnKeyListener((view, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                switch (keyCode) {
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                        if (index > 0) bar.get(index - 1).requestFocus();
                        return true;
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                        if (index + 1 < bar.size()) bar.get(index + 1).requestFocus();
                        return true;
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                        ring.requestFocus();
                        return true;
                    case KeyEvent.KEYCODE_DPAD_UP:
                        return true;
                    default:
                        return false;
                }
            });
            styleButton(v, false);
        }
        return row;
    }

    private ImageView button(int drawable) {
        ImageView icon = new ImageView(activity);
        icon.setImageResource(drawable);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = dp(12);
        icon.setPadding(pad, pad, pad, pad);
        icon.setFocusable(true);
        icon.setClickable(true);
        icon.setImageTintList(ColorStateList.valueOf(iconTint(false)));
        return icon;
    }

    private View adopt(TextView button) {
        button.setText(null);
        button.setGravity(Gravity.CENTER);
        int pad = Math.max(0, (dp(46) - dp(22)) / 2);
        button.setPadding(pad, 0, pad, 0);
        button.setCompoundDrawablePadding(0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        return button;
    }

    private int iconTint(boolean focused) {
        if (dark) return focused ? 0xFFFFFFFF : 0xFFBFEFFF;
        return focused ? 0xFF0A4FA3 : 0xFFFFFFFF;
    }

    /** A round glass button (light) or a dark disc with a neon ring (dark); focused, brighter and a little bigger. */
    private void styleButton(View v, boolean focused) {
        GradientDrawable disc = new GradientDrawable();
        disc.setShape(GradientDrawable.OVAL);
        if (dark) {
            disc.setColor(focused ? 0xCC0E3550 : 0x8C060B18);
            disc.setStroke(dp(focused ? 3 : 1.5f), focused ? 0xFF5FE1FF : 0x7F5FE1FF);
            v.setBackground(disc);
        } else {
            disc.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
            disc.setColors(focused ? new int[]{0xFFFFFFFF, 0xFFD6ECFF} : new int[]{0x66FFFFFF, 0x26FFFFFF});
            disc.setStroke(dp(1.5f), focused ? 0xFFFFFFFF : 0xB3FFFFFF);
            GradientDrawable shine = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x99FFFFFF, 0x00FFFFFF});
            shine.setShape(GradientDrawable.OVAL);
            LayerDrawable both = new LayerDrawable(new Drawable[]{disc, shine});
            int in = dp(5);
            both.setLayerInset(1, in, dp(2), in, dp(24));
            v.setBackground(both);
        }
        v.setElevation(dp(focused ? 8 : 3));
        if (v instanceof ImageView) ((ImageView) v).setImageTintList(ColorStateList.valueOf(iconTint(focused)));
        else if (v instanceof TextView) ((TextView) v).setCompoundDrawableTintList(ColorStateList.valueOf(iconTint(focused)));
        v.animate().scaleX(focused ? 1.16f : 1f).scaleY(focused ? 1.16f : 1f).setDuration(170).start();
    }

    /** The system's search (the assistant on Google TV), else the older global search. */
    private void search() {
        for (Intent intent : new Intent[]{new Intent(Intent.ACTION_ASSIST), new Intent("android.search.action.GLOBAL_SEARCH")}) {
            try {
                activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) {
            }
        }
    }

    private int dp(float value) {
        return Math.round(value * density);
    }

    // ---- the ring ----------------------------------------------------------------------------------------------

    /** One ball: the app's place in the adapter, its picture and the colour of its glow. */
    private static final class Ball {
        int position;
        String pkg;
        String label;
        Bitmap sprite;
        int color;
        PorterDuffColorFilter glow;
    }

    private final class Ring extends View {
        private final List<Ball> balls = new ArrayList<>();
        private final Matrix matrix = new Matrix();
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final Paint shadowPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private Bitmap shadow;
        private int spriteFor = -1;
        /** Where the ring is (in apps, unbounded), where it is heading, and how fast it moves. */
        private float at, target, speed;
        private long lastFrame;
        private int shown = Integer.MIN_VALUE;
        private boolean reloadPosted;
        // Per-frame scratch, so drawing allocates nothing.
        private float[] x = new float[0], y = new float[0], scale = new float[0], alpha = new float[0];
        private Integer[] order = new Integer[0];

        Ring(Context context) {
            super(context);
            setFocusable(true);
            setFocusableInTouchMode(true);
            setDefaultFocusHighlightEnabled(false);
        }

        /** The apps changed: new pictures on the next layout, the front app kept in front. */
        void reload() {
            if (reloadPosted) return;
            reloadPosted = true;
            post(() -> {
                reloadPosted = false;
                rebuild();
            });
        }

        private void rebuild() {
            Ball front = balls.isEmpty() ? null : balls.get(frontIndex());
            String keep = front == null ? null : front.pkg;
            for (Ball b : balls) if (b.sprite != null) b.sprite.recycle();
            balls.clear();
            for (int p = 0; p < adapter.appCount() && balls.size() < SLOTS; p++) {
                int kind = adapter.kindAt(p);
                if (kind != AppAdapter.Entry.APP && kind != AppAdapter.Entry.CARD) continue;
                Ball b = new Ball();
                b.position = p;
                b.pkg = adapter.packageAt(p);
                b.label = adapter.labelAt(p);
                b.color = glowColor(adapter.ambientColorAt(p));
                b.glow = new PorterDuffColorFilter(b.color, PorterDuff.Mode.SRC_IN);
                balls.add(b);
            }
            int n = balls.size();
            x = new float[n];
            y = new float[n];
            scale = new float[n];
            alpha = new float[n];
            order = new Integer[n];
            spriteFor = -1;
            if (keep != null) {
                for (int i = 0; i < n; i++) {
                    if (keep.equals(balls.get(i).pkg)) {
                        float shift = i - mod(Math.round(target), n);
                        at += shift;
                        target += shift;
                        break;
                    }
                }
            }
            shown = Integer.MIN_VALUE;
            invalidate();
        }

        /** Front ball's diameter in pixels. */
        private int diameter() {
            return Math.round(Math.min(getHeight() * 0.30f, getWidth() * 0.19f));
        }

        private void ensureSprites() {
            int d = diameter();
            if (d <= 0 || spriteFor == d) return;
            spriteFor = d;
            for (Ball b : balls) {
                if (b.sprite != null) b.sprite.recycle();
                b.sprite = sprite(b, d);
            }
            if (shadow == null) shadow = shadowSprite();
        }

        private int frontIndex() {
            return balls.isEmpty() ? 0 : mod(Math.round(target), balls.size());
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            spriteFor = -1;
        }

        @Override
        public boolean onKeyDown(int keyCode, KeyEvent event) {
            int n = balls.size();
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (n < 2) return true;
                    int step = (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) != hebrew ? 1 : -1;
                    // Held keys: never more than a few apps ahead of the picture, so letting go stops at once.
                    if (Math.abs(target + step - at) <= 2.5f) {
                        target += step;
                        lastFrame = 0;
                        if (onMove != null) onMove.run();
                        postInvalidateOnAnimation();
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (!focusBar()) return true;
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    return true;
                default:
                    return super.onKeyDown(keyCode, event);
            }
        }

        @Override
        public boolean onKeyUp(int keyCode, KeyEvent event) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (!balls.isEmpty() && !event.isCanceled()) adapter.launchAt(balls.get(frontIndex()).position);
                return true;
            }
            return super.onKeyUp(keyCode, event);
        }

        @Override
        protected void onFocusChanged(boolean gained, int direction, android.graphics.Rect previous) {
            super.onFocusChanged(gained, direction, previous);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int n = balls.size();
            if (n == 0) return;
            ensureSprites();
            step();

            float w = getWidth(), h = getHeight();
            float d = spriteFor;
            float cx = w / 2f;
            float rx = w * 0.275f;
            float frontY = h * 0.53f;
            float rise = h * 0.165f;
            double slot = 2 * Math.PI / Math.max(n, 7);
            boolean focused = hasFocus();
            for (int i = 0; i < n; i++) {
                float rel = i - at;
                rel -= n * (float) Math.floor((rel + n / 2f) / n);   // into [-n/2, n/2)
                double angle = rel * slot;
                float z = (float) Math.cos(angle);                     // 1 in front, -1 at the back
                float depth = (z + 1f) / 2f;
                float lift = Math.max(0f, 1f - Math.abs(rel));         // 1 for the app in front
                x[i] = cx + rx * (float) Math.sin(angle);
                y[i] = frontY - rise * (1f - z);
                scale[i] = (0.5f + 0.5f * (float) Math.pow(depth, 1.25)) * (1f + (focused ? 0.07f : 0.03f) * lift);
                alpha[i] = smooth(-0.55f, 0.15f, z);
                order[i] = i;
            }
            // Back to front.
            for (int i = 1; i < n; i++) {
                Integer k = order[i];
                int j = i - 1;
                while (j >= 0 && scale[order[j]] > scale[k]) {
                    order[j + 1] = order[j];
                    j--;
                }
                order[j + 1] = k;
            }
            float shadowW = shadow.getWidth(), shadowH = shadow.getHeight();
            for (int k = 0; k < n; k++) {
                int i = order[k];
                if (alpha[i] <= 0.01f) continue;
                Ball b = balls.get(i);
                float s = scale[i];
                float r = d / 2f * s;
                // The shadow (light) or the floor glow (dark), on the ground right under the ball.
                float groundY = y[i] + r + d * 0.11f * s;
                float sw = d * (dark ? 1.05f : 0.86f) * s, sh = d * (dark ? 0.22f : 0.17f) * s;
                matrix.setScale(sw / shadowW, sh / shadowH);
                matrix.postTranslate(x[i] - sw / 2f, groundY - sh / 2f);
                shadowPaint.setColorFilter(dark ? b.glow : null);
                shadowPaint.setAlpha(Math.round(255 * alpha[i] * (dark ? 0.55f : 1f)));
                canvas.drawBitmap(shadow, matrix, shadowPaint);
                // The ball.
                Bitmap sprite = b.sprite;
                if (sprite == null) continue;
                float spriteScale = s;   // sprites are drawn at the front size
                matrix.setScale(spriteScale, spriteScale);
                matrix.postTranslate(x[i] - sprite.getWidth() * spriteScale / 2f, y[i] - sprite.getHeight() * spriteScale / 2f);
                paint.setAlpha(Math.round(255 * alpha[i]));
                canvas.drawBitmap(sprite, matrix, paint);
            }
            // The name under the front ball, once the ring lands on a new app.
            int front = frontIndex();
            if (front != shown) {
                shown = front;
                name.setText(balls.get(front).label);
                name.setAlpha(0f);
                name.animate().alpha(1f).setDuration(220).start();
            }
            if (Math.abs(target - at) > 0.0005f || Math.abs(speed) > 0.0005f) postInvalidateOnAnimation();
        }

        /** One frame of the spring that carries the ring to its target: no bounce, no lag at the end. */
        private void step() {
            long now = System.nanoTime();
            float dt = lastFrame == 0 ? 1f / 60f : Math.min(0.05f, (now - lastFrame) / 1e9f);
            lastFrame = now;
            final float omega = 13f;
            int sub = 4;
            float h = dt / sub;
            for (int i = 0; i < sub; i++) {
                float accel = omega * omega * (target - at) - 2f * omega * speed;
                speed += accel * h;
                at += speed * h;
            }
            if (Math.abs(target - at) < 0.0005f && Math.abs(speed) < 0.0005f) {
                at = target;
                speed = 0f;
                lastFrame = 0;
            }
        }

        // ---- the pictures --------------------------------------------------------------------------------------

        /** A ball for one app, drawn once at the front size: the art in a circle, then the light. */
        private Bitmap sprite(Ball ball, int d) {
            float margin = dark ? 0.34f : 0.04f;   // room for the aura round a dark ball
            int size = Math.round(d * (1f + 2f * margin));
            Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            float cx = size / 2f, cy = size / 2f, r = d / 2f;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

            if (dark) {
                // The aura: the app's colour fading out round the ball.
                p.setShader(new RadialGradient(cx, cy, r * (1f + 2f * margin) * 0.98f,
                        new int[]{withAlpha(ball.color, 170), withAlpha(ball.color, 120), withAlpha(ball.color, 0)},
                        new float[]{0f, 1f / (1f + 2f * margin), 1f}, Shader.TileMode.CLAMP));
                c.drawCircle(cx, cy, r * (1f + 2f * margin) * 0.98f, p);
                p.setShader(null);
            }

            Path circle = new Path();
            circle.addCircle(cx, cy, r, Path.Direction.CW);
            c.save();
            c.clipPath(circle);
            drawArt(c, ball.position, cx, cy, r);
            // Round shading: darker towards the rim, so the disc reads as a ball.
            p.setShader(new RadialGradient(cx, cy - r * 0.3f, r * 1.3f,
                    new int[]{0x00000000, 0x00000000, dark ? 0x99000000 : 0x66001030},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, r, p);
            if (!dark) {
                // Light bouncing up from below, the glass look.
                p.setShader(new RadialGradient(cx, cy + r * 1.05f, r * 0.95f,
                        new int[]{0x8CFFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
                c.drawCircle(cx, cy, r, p);
            }
            c.restore();

            // The white shine on top.
            RectF shine = new RectF(cx - r * 0.74f, cy - r * 0.95f, cx + r * 0.74f, cy + r * 0.02f);
            p.setShader(new LinearGradient(0, shine.top, 0, shine.bottom,
                    dark ? new int[]{0x59FFFFFF, 0x00FFFFFF} : new int[]{0xE6FFFFFF, 0x0DFFFFFF},
                    null, Shader.TileMode.CLAMP));
            c.drawOval(shine, p);
            // A small bright spot, where the light hits.
            p.setShader(new RadialGradient(cx - r * 0.36f, cy - r * 0.6f, r * 0.2f,
                    new int[]{dark ? 0x66FFFFFF : 0xCCFFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
            c.drawCircle(cx - r * 0.36f, cy - r * 0.6f, r * 0.2f, p);
            p.setShader(null);

            // The rim.
            p.setStyle(Paint.Style.STROKE);
            if (dark) {
                p.setStrokeWidth(r * 0.05f);
                p.setColor(brighter(ball.color));
                c.drawCircle(cx, cy, r - r * 0.025f, p);
                p.setStrokeWidth(r * 0.015f);
                p.setColor(0x80FFFFFF);
                c.drawCircle(cx, cy, r - r * 0.06f, p);
            } else {
                p.setStrokeWidth(r * 0.035f);
                p.setColor(0xD9FFFFFF);
                c.drawCircle(cx, cy, r - r * 0.018f, p);
                p.setStrokeWidth(r * 0.012f);
                p.setColor(0x33002850);
                c.drawCircle(cx, cy, r, p);
            }
            return out;
        }

        /**
         * The app's art filling the ball. The art is first cut to its visible part (a TV icon is usually a rounded
         * square with see-through corners and a margin); a squarish picture is then scaled so the ball shows only its
         * inside, so no square edge or corner is ever seen. A wide banner goes across the middle on its own edge colour.
         */
        private void drawArt(Canvas c, int position, float cx, float cy, float r) {
            Drawable banner = adapter.bannerAt(position);
            Drawable icon = adapter.iconAt(position);
            Drawable art = banner != null && banner.getIntrinsicWidth() > 0 ? banner : icon;
            Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            int color = adapter.ambientColorAt(position);
            fill.setShader(new LinearGradient(0, cy - r, 0, cy + r, brighter(color), darker(color), Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, r, fill);
            fill.setShader(null);
            Bitmap pic = render(art);
            if (pic == null) return;
            android.graphics.Rect seen = opaqueBounds(pic);
            if (seen == null) {
                pic.recycle();
                return;
            }
            float w = seen.width(), h = seen.height();
            boolean squarish = w / h < 1.3f && h / w < 1.3f;
            // The colour under the art: an icon's own background (near its top), a banner's edge colour.
            int bg = squarish ? pic.getPixel(seen.centerX(), seen.top + Math.max(1, seen.height() / 12)) | 0xFF000000
                    : edgeColor(pic, seen);
            fill.setColor(bg);
            c.drawCircle(cx, cy, r, fill);
            // An icon fills the ball (the circle inside it, a hair smaller, so a rounded square's edges never show);
            // a banner goes across the middle.
            float scale = squarish ? 2f * r / (0.95f * Math.min(w, h)) : r * 2f * 0.94f / w;
            // A logo across the middle (a wordmark) must not lose its ends to the round edge: just small enough
            // that the middle band of it fits inside the ball.
            float reach = middleReach(pic, seen, bg);
            boolean shrunk = false;
            if (reach > 0 && reach * scale > 0.86f * r) {
                scale = 0.86f * r / reach;
                shrunk = squarish;
            }
            RectF to = centred(cx, cy, w, h, scale);
            if (!shrunk) {
                c.drawBitmap(pic, seen, to, fill);
            } else {
                // Made smaller than the ball: its square edges fade out into the background colour.
                int layer = c.saveLayer(cx - r, cy - r, cx + r, cy + r, null);
                c.drawBitmap(pic, seen, to, fill);
                float half = Math.min(to.width(), to.height()) / 2f;
                Paint mask = new Paint(Paint.ANTI_ALIAS_FLAG);
                mask.setXfermode(new android.graphics.PorterDuffXfermode(PorterDuff.Mode.DST_IN));
                mask.setShader(new RadialGradient(cx, cy, half, new int[]{0xFF000000, 0xFF000000, 0x00000000},
                        new float[]{0f, 0.86f, 1f}, Shader.TileMode.CLAMP));
                c.drawRect(cx - r, cy - r, cx + r, cy + r, mask);
                c.restoreToCount(layer);
            }
            pic.recycle();
        }

        private RectF centred(float cx, float cy, float w, float h, float scale) {
            return new RectF(cx - w * scale / 2f, cy - h * scale / 2f, cx + w * scale / 2f, cy + h * scale / 2f);
        }

        /**
         * How far, left or right of the picture's centre, the logo reaches in its middle band (the rows round the
         * centre, where a ball is widest): the farthest pixel there that clearly differs from the background colour.
         * In picture pixels; 0 when nothing does.
         */
        private float middleReach(Bitmap b, android.graphics.Rect seen, int bg) {
            float cx = seen.exactCenterX();
            int band = Math.max(1, Math.min(seen.width(), seen.height()) / 5);
            int cy = seen.centerY();
            float far = 0;
            int br = Color.red(bg), bgG = Color.green(bg), bb = Color.blue(bg);
            for (int y = Math.max(seen.top, cy - band); y < Math.min(seen.bottom, cy + band); y += 2) {
                for (int x = seen.left + 2; x < seen.right - 2; x++) {
                    int px = b.getPixel(x, y);
                    if ((px >>> 24) < 200) continue;
                    int diff = Math.abs(Color.red(px) - br) + Math.abs(Color.green(px) - bgG) + Math.abs(Color.blue(px) - bb);
                    if (diff < 120) continue;
                    far = Math.max(far, Math.abs(x - cx));
                }
            }
            return far;
        }

        /** The drawable on a bitmap at up to 512 pixels, keeping its shape; null if it has none. */
        private Bitmap render(Drawable art) {
            if (art == null) return null;
            int iw = art.getIntrinsicWidth(), ih = art.getIntrinsicHeight();
            if (iw <= 0 || ih <= 0) { iw = 256; ih = 256; }
            float k = 512f / Math.max(iw, ih);
            int bw = Math.max(1, Math.round(iw * k)), bh = Math.max(1, Math.round(ih * k));
            try {
                Bitmap out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                art.setBounds(0, 0, bw, bh);
                art.draw(new Canvas(out));
                return out;
            } catch (RuntimeException e) {
                return null;
            }
        }

        /** The box round the picture's solid pixels: the see-through margin and corners left out. */
        private android.graphics.Rect opaqueBounds(Bitmap b) {
            int w = b.getWidth(), h = b.getHeight();
            int[] row = new int[w];
            int top = -1, bottom = -1, left = w, right = -1;
            for (int y = 0; y < h; y++) {
                b.getPixels(row, 0, w, 0, y, w, 1);
                int first = -1, last = -1;
                for (int x = 0; x < w; x++) {
                    if ((row[x] >>> 24) > 200) {
                        if (first < 0) first = x;
                        last = x;
                    }
                }
                if (first < 0) continue;
                if (top < 0) top = y;
                bottom = y;
                left = Math.min(left, first);
                right = Math.max(right, last);
            }
            if (top < 0 || right <= left || bottom <= top) return null;
            return new android.graphics.Rect(left, top, right + 1, bottom + 1);
        }

        /** A soft round shadow, squashed onto the ground when drawn. */
        private Bitmap shadowSprite() {
            int s = 128;
            Bitmap out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new RadialGradient(s / 2f, s / 2f, s / 2f,
                    new int[]{dark ? 0xFFFFFFFF : 0xD9001A0A, dark ? 0x80FFFFFF : 0x80001A0A, 0x00000000},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(s / 2f, s / 2f, s / 2f, p);
            return out;
        }

        /** The colour along a banner's left and right edges, so the ball round it is the same colour. */
        private int edgeColor(Bitmap b, android.graphics.Rect seen) {
            long r = 0, g = 0, bl = 0;
            int count = 0;
            for (int y = seen.top + seen.height() / 8; y < seen.bottom - seen.height() / 8; y += 2) {
                for (int x : new int[]{seen.left + 1, seen.left + 3, seen.right - 4, seen.right - 2}) {
                    int px = b.getPixel(Math.max(0, Math.min(b.getWidth() - 1, x)), y);
                    r += Color.red(px);
                    g += Color.green(px);
                    bl += Color.blue(px);
                    count++;
                }
            }
            if (count == 0) return 0xFF222222;
            return Color.rgb((int) (r / count), (int) (g / count), (int) (bl / count));
        }
    }

    // ---- small helpers -------------------------------------------------------------------------------------------

    /** A glow colour from the app's colour: bright and saturated, so even a dark app glows. */
    private static int glowColor(int color) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        if (hsv[1] < 0.2f) {
            hsv[0] = 196f;   // grey and white apps glow the grid's blue
            hsv[1] = 0.7f;
        } else {
            hsv[1] = Math.max(hsv[1], 0.65f);
        }
        hsv[2] = 1f;
        return Color.HSVToColor(hsv);
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    private static int brighter(int color) {
        return mix(color, 0xFFFFFFFF, 0.25f);
    }

    private static int darker(int color) {
        return mix(color, 0xFF000000, 0.35f);
    }

    private static int mix(int a, int b, float t) {
        return Color.rgb(Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    private static int mod(int value, int n) {
        return ((value % n) + n) % n;
    }

    private static float smooth(float from, float to, float value) {
        float t = Math.max(0f, Math.min(1f, (value - from) / (to - from)));
        return t * t * (3f - 2f * t);
    }
}
