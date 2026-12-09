package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.File;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Displays and rotates a theme's local wallpaper images while Home is visible. */
final class WallpaperPlayer {
    private final FrameLayout root;
    private final ImageView image;
    /**
     * The shown picture's foreground cut-out (NN-name.fg.png beside it), drawn over the centred clock so the clock
     * stands behind the landscape. Root child 1: HeaderExtras puts the clock under it. Empty for a picture without one.
     */
    private final ImageView foreground;
    private Bitmap currentForeground;
    private final int backgroundColor;
    private final List<File> files;
    private final long interval;
    private final String order;
    private final SharedPreferences preferences;
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final Random random = new Random();
    private final int width;
    /** config wallpaper_true_color: ARGB_8888 instead of RGB_565. */
    private final Bitmap.Config bitmapConfig;
    private final int height;
    /** wallpaper_dim as an ARGB black, painted into each picture once instead of a full-screen shade view. */
    private final int dimColor;
    /** The picture on screen, released once the next one has been drawn. */
    private Bitmap current;
    private boolean active;
    private boolean closed;
    private boolean loading;
    private String displayed = "";
    /** wallpaper_captions: the shown picture's name from wallpapers/captions.txt; null when off or there are none. */
    private final TextView caption;
    private final Map<String, String> names;
    /** wallpaper_moods: the collection's groups by time of day; empty rotates through all of it. */
    private final Map<String, Set<String>> moods;
    /** config.xml latitude and longitude for the sun's times, and today's {sunrise, sunset} once worked out. */
    private final String latitude, longitude;
    private LocalDate sunDay;
    private int[] sun;

    WallpaperPlayer(Context context, FrameLayout root, Config config) {
        this.root = root;
        backgroundColor = config.backgroundColor;
        files = new ArrayList<>(config.wallpapers);
        interval = config.wallpaperRotationMinutes * 60_000L;
        bitmapConfig = config.wallpaperTrueColor ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
        // The dim is painted into the picture (decode), so no full-screen shade layer is drawn on every frame.
        dimColor = config.wallpaperDim > 0 ? (config.wallpaperDim * 255 / 100) << 24 : 0;
        order = config.wallpaperOrder;
        preferences = context.getSharedPreferences("wallpaper_rotation", Context.MODE_PRIVATE);
        moods = config.wallpaperMoods;
        latitude = moods.isEmpty() ? "" : context.getString(R.string.latitude);
        longitude = moods.isEmpty() ? "" : context.getString(R.string.longitude);
        // Playback state belongs to one collection. Changing the collection starts from its first
        // picture instead of resuming a filename that belonged to the previous one.
        String collection = collectionKey(files);
        if (!collection.equals(preferences.getString("collection", ""))) {
            preferences.edit().putString("collection", collection)
                    .remove("image").remove("changed").apply();
        }
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        width = metrics.widthPixels;
        height = metrics.heightPixels;
        image = new ImageView(context);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        names = config.wallpaperCaptions && config.wallpaperEnabled && !files.isEmpty()
                ? WallpaperCaptions.read(files.get(0).getParentFile()) : Collections.emptyMap();
        caption = names.isEmpty() ? null : makeCaption(context, root);
        foreground = new ImageView(context);
        foreground.setScaleType(ImageView.ScaleType.CENTER_CROP);
        foreground.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        foreground.setTag(FOREGROUND_TAG);
        // The wallpaper's dim is painted into the picture; the cut-out gets the same through a filter, so the two
        // stay pixel for pixel alike where they overlap.
        if (dimColor != 0) foreground.setColorFilter(dimColor, android.graphics.PorterDuff.Mode.SRC_ATOP);
        if (config.wallpaperEnabled && !files.isEmpty()) {
            root.addView(image, 0, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            root.addView(foreground, 1, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            showFirst();
        }
    }

    /**
     * The picture Home opens with is decoded right here, on the main thread, as the single wallpaper always was:
     * Home's first frame already has it instead of drawing the plain colour and the picture popping in later.
     * Only the later changes of a rotation decode in the background.
     */
    private void showFirst() {
        String previous = preferences.getString("image", "");
        List<File> playable = playable();
        File first = WallpaperRotation.find(playable, previous);
        if (first == null) first = WallpaperRotation.pick(playable, previous, order, random);
        while (first != null) {
            Bitmap bitmap = decode(first);
            if (bitmap != null) {
                show(bitmap);
                showForeground(decodeForeground(first));
                shown(first);
                // The picture covers the whole screen: the root's plain colour under it is overdraw.
                root.setBackground(null);
                displayed = first.getName();
                showCaption(false);
                if (!displayed.equals(previous)) {
                    preferences.edit().putString("image", displayed)
                            .putLong("changed", System.currentTimeMillis()).apply();
                }
                return;
            }
            files.remove(first);   // unreadable or over 4K: try another, or keep the plain colour
            playable = playable();
            first = WallpaperRotation.pick(playable, previous, order, random);
        }
    }

    void start() {
        active = true;
        update();
    }

    void stop() {
        active = false;
    }

    /** Drops the wallpaper texture when Home is hidden and Android asks the process to free memory. */
    void releaseForMemoryPressure() {
        if (current == null) return;
        image.setImageDrawable(null);
        foreground.setImageDrawable(null);
        currentForeground = null;
        // The renderer may still have a queued frame that references this hardware bitmap. Drop our references and
        // let Android reclaim its native buffer after rendering releases it instead of recycling it mid-frame.
        current = null;
        displayed = "";
        root.setBackgroundColor(backgroundColor);
    }

    /** The pictures the rotation picks from now: wallpaper_moods' group for the time of day, or the whole collection. */
    private List<File> playable() {
        if (moods.isEmpty()) return files;
        LocalDateTime now = LocalDateTime.now();
        if (!now.toLocalDate().equals(sunDay)) {
            sunDay = now.toLocalDate();
            sun = WallpaperMood.sun(sunDay, latitude, longitude, ZoneId.systemDefault());
        }
        return WallpaperMood.select(files, moods, WallpaperMood.timeOfDay(now.getHour() * 60 + now.getMinute(), sun[0], sun[1]));
    }

    void close() {
        active = false;
        closed = true;
        decoder.shutdownNow();
    }

    void update() {
        if (!active || closed || loading || files.isEmpty()) return;
        String previous = preferences.getString("image", "");
        // A picture outside the time of day's group (the group changed) is replaced at once, not after the interval.
        List<File> playable = playable();
        File selected = WallpaperRotation.find(playable, previous);
        long changed = preferences.getLong("changed", 0);
        if (selected == null || WallpaperRotation.due(changed, System.currentTimeMillis(), interval)) {
            selected = WallpaperRotation.pick(playable, previous, order, random);
        }
        if (selected == null || selected.getName().equals(displayed)) return;
        File next = selected;
        loading = true;
        decoder.execute(() -> {
            Bitmap bitmap = decode(next);
            Bitmap cutOut = bitmap == null ? null : decodeForeground(next);
            root.post(() -> {
                loading = false;
                if (closed || !active) {
                    if (bitmap != null) bitmap.recycle();
                    if (cutOut != null) cutOut.recycle();
                    return;
                }
                if (bitmap == null) {
                    files.remove(next);
                    Log.w("TvHome.Wallpaper", "Skipping unreadable image: " + next.getName());
                    update();
                    return;
                }
                show(bitmap);
                showForeground(cutOut);
                shown(next);
                displayed = next.getName();
                showCaption(true);
                if (!displayed.equals(previous) || changed == 0) {
                    preferences.edit().putString("image", displayed)
                            .putLong("changed", System.currentTimeMillis()).apply();
                }
            });
        });
    }

    /**
     * Small light text under the top-right buttons, above everything else and never focusable. It sits where the
     * top bar ends in every layout, so it does not cover the clock, the stats line or the tiles.
     */
    private static TextView makeCaption(Context context, FrameLayout root) {
        float dp = context.getResources().getDisplayMetrics().density;
        TextView text = new TextView(context);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        text.setTextColor(0xD9FFFFFF);
        text.setShadowLayer(6 * dp, 0, dp, 0xCC000000);
        text.setSingleLine(true);
        text.setEllipsize(TextUtils.TruncateAt.END);
        text.setMaxWidth(Math.round(520 * dp));
        text.setFocusable(false);
        text.setAlpha(0f);
        try {
            text.setTypeface(UiFont.get(context, R.string.font_regular));
        } catch (Exception ignored) {
            // the system font is fine
        }
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        params.topMargin = Math.round(110 * dp);
        params.setMarginEnd(Math.round(62 * dp));
        root.addView(text, params);
        return text;
    }

    /** The displayed picture's name, faded across a change; a picture without a name hides the caption. */
    private void showCaption(boolean fade) {
        if (caption == null) return;
        String name = names.get(displayed);
        caption.animate().cancel();
        if (name == null) {
            caption.setAlpha(0f);
            return;
        }
        caption.setContentDescription(name);
        if (!fade || caption.getAlpha() == 0f) {
            caption.setText(name);
            caption.setAlpha(1f);
            return;
        }
        caption.animate().alpha(0f).setDuration(250).withEndAction(() -> {
            caption.setText(name);
            caption.animate().alpha(1f).setDuration(350).start();
        }).start();
    }

    /** Names plus sizes: enough to notice a different collection without hashing every image. */
    private static String collectionKey(List<File> images) {
        StringBuilder key = new StringBuilder();
        for (File file : images) key.append(file.getName()).append(':').append(file.length()).append(';');
        return key.toString();
    }

    /** Puts a picture on screen and releases the previous one after a frame has drawn the new one. */
    private void show(Bitmap bitmap) {
        Bitmap old = current;
        current = bitmap;
        // The wallpaper covers the whole root; avoid drawing the fallback colour under it.
        root.setBackground(null);
        image.setImageBitmap(bitmap);
        if (surface != null) paintSurface();
        if (old != null && old != bitmap) image.postDelayed(old::recycle, 500);
    }

    /** useSurface(): the picture's own surface behind Home's window, or null. */
    private SurfaceView surface;

    /**
     * Puts the picture on a surface of its own behind Home's window, instead of in the window. The display hardware
     * then lays the picture under Home, and a Home that redraws every frame (carousel_home's turning ring) no longer
     * redraws the whole picture each time: on the projector that full-screen draw alone took half of a frame's time.
     */
    void useSurface() {
        if (surface != null || image.getParent() != root) return;
        surface = new SurfaceView(root.getContext());
        surface.getHolder().setFormat(PixelFormat.OPAQUE);
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) { paintSurface(); }
            @Override public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) { paintSurface(); }
            @Override public void surfaceDestroyed(SurfaceHolder holder) { }
        });
        root.addView(surface, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        image.setVisibility(View.GONE);
    }

    /** Draws the picture on its surface, cropped to fill it as the ImageView's CENTER_CROP does. */
    private void paintSurface() {
        if (surface == null || !surface.getHolder().getSurface().isValid()) return;
        Canvas c = null;
        try {
            c = surface.getHolder().lockCanvas();
            if (c == null) return;
            c.drawColor(0xFF000000 | backgroundColor);
            Bitmap b = current;
            if (b != null && !b.isRecycled()) {
                float scale = Math.max(c.getWidth() / (float) b.getWidth(), c.getHeight() / (float) b.getHeight());
                int sw = Math.round(c.getWidth() / scale), sh = Math.round(c.getHeight() / scale);
                int sx = (b.getWidth() - sw) / 2, sy = (b.getHeight() - sh) / 2;
                c.drawBitmap(b, new Rect(sx, sy, sx + sw, sy + sh), new Rect(0, 0, c.getWidth(), c.getHeight()),
                        new Paint(Paint.FILTER_BITMAP_FLAG));
            }
        } catch (RuntimeException e) {
            Log.w("WallpaperPlayer", "surface: " + e);
        } finally {
            if (c != null) surface.getHolder().unlockCanvasAndPost(c);
        }
    }

    /**
     * How much the glass clock should firm up over each picture, 0 to 1, by its path: worked out as it is decoded.
     * A dark picture showed through the clock's translucent white as flat grey, and a busy one (the Golden Gate's
     * tower and cables) as clutter inside the digits; over those the clock turns more solid.
     */
    private static final java.util.Map<String, Float> SOLIDITY = new java.util.concurrent.ConcurrentHashMap<>();

    /** The picture's solidity, 0 when it has not been decoded. */
    static float solidity(File picture) {
        Float value = picture == null ? null : SOLIDITY.get(picture.getPath());
        return value == null ? 0f : value;
    }

    /**
     * Brightness and its spread over the band the centred clock covers (prepare.py's CLOCK_BOX), from a coarse grid
     * of samples: dark makes it solid, and so does a busy band, a little less.
     */
    static float clockBandSolidity(Bitmap bitmap) {
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        int cols = 24, rows = 10, n = 0;
        float sum = 0, sumSq = 0;
        for (int r = 0; r < rows; r++) {
            int y = Math.min(h - 1, Math.round(h * (0.12f + 0.30f * (r + 0.5f) / rows)));
            for (int c = 0; c < cols; c++) {
                int x = Math.min(w - 1, Math.round(w * (0.27f + 0.46f * (c + 0.5f) / cols)));
                int p = bitmap.getPixel(x, y);
                float l = (0.2126f * ((p >> 16) & 0xFF) + 0.7152f * ((p >> 8) & 0xFF) + 0.0722f * (p & 0xFF)) / 255f;
                sum += l;
                sumSq += l * l;
                n++;
            }
        }
        float mean = sum / n;
        float spread = (float) Math.sqrt(Math.max(0, sumSq / n - mean * mean));
        float dark = Math.max(0, Math.min(1, (0.45f - mean) / 0.30f));
        float busy = Math.max(0, Math.min(1, (spread - 0.10f) / 0.15f));
        return Math.max(dark, 0.8f * busy);
    }

    /** Tells HeaderExtras each picture's solidity as it comes on screen, and the current one at once. */
    void setOnShown(java.util.function.Consumer<Float> listener) {
        onShown = listener;
        if (shownFile != null) listener.accept(solidity(shownFile));
    }

    private java.util.function.Consumer<Float> onShown;
    private File shownFile;

    private void shown(File picture) {
        shownFile = picture;
        if (onShown != null) onShown.accept(solidity(picture));
    }

    /** Tag of the cut-out view in the root, for HeaderExtras to slide the centred clock under it. */
    static final String FOREGROUND_TAG = "wallpaper_foreground";

    /** The quick panel's clock-depth switch: with it off the clock stands in front of the whole picture. */
    void showCutOut(boolean shown) {
        foreground.setVisibility(shown ? View.VISIBLE : View.GONE);
    }

    /** Puts a picture's cut-out on screen, or clears it for a picture without one. */
    private void showForeground(Bitmap bitmap) {
        Bitmap old = currentForeground;
        currentForeground = bitmap;
        foreground.setImageBitmap(bitmap);
        if (old != null && old != bitmap) foreground.postDelayed(old::recycle, 500);
    }

    /**
     * The cut-out beside a picture, scaled exactly as the picture is so the two line up, with its transparency
     * kept; null when the picture has none or it cannot be read.
     */
    private Bitmap decodeForeground(File wallpaper) {
        return decodeForeground(wallpaper, width, height);
    }

    /** decodeForeground for a screen of screenW x screenH; the Reel screensaver's too. */
    static Bitmap decodeForeground(File wallpaper, int screenW, int screenH) {
        File file = WallpaperRotation.foregroundOf(wallpaper);
        if (!file.isFile()) return null;
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), options);
            int width = options.outWidth, height = options.outHeight;
            if (width <= 0 || height <= 0) return null;
            int sample = WallpaperSize.sampleSize(width, height, screenW, screenH);
            options.inJustDecodeBounds = false;
            options.inSampleSize = sample;
            int[] scale = WallpaperSize.coverScale(width / sample, height / sample, screenW, screenH);
            if (scale != null) {
                options.inScaled = true;
                options.inDensity = scale[0];
                options.inTargetDensity = scale[1];
            }
            options.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap decoded = BitmapFactory.decodeFile(file.getPath(), options);
            if (decoded == null) return null;
            Bitmap gpu = decoded.copy(Bitmap.Config.HARDWARE, false);
            if (gpu == null) return decoded;
            decoded.recycle();
            return gpu;
        } catch (Exception | OutOfMemoryError failure) {
            return null;
        }
    }

    private Bitmap decode(File file) {
        return decode(file, width, height, bitmapConfig, dimColor);
    }

    /** A picture covering a screen of screenW x screenH, with dimColor painted in, as a hardware bitmap. */
    static Bitmap decode(File file, int screenW, int screenH, Bitmap.Config bitmapConfig, int dimColor) {
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), options);
            int width = options.outWidth, height = options.outHeight;
            if (width <= 0 || height <= 0) return null;
            int sample = WallpaperSize.sampleSize(width, height, screenW, screenH);
            if (!WallpaperSize.accepted(width / sample, height / sample)) return null;
            options.inJustDecodeBounds = false;
            options.inSampleSize = sample;
            int[] scale = WallpaperSize.coverScale(width / sample, height / sample, screenW, screenH);
            if (scale != null) {
                options.inScaled = true;
                options.inDensity = scale[0];
                options.inTargetDensity = scale[1];
            }
            options.inPreferredConfig = bitmapConfig;
            options.inMutable = dimColor != 0;
            Bitmap decoded = BitmapFactory.decodeFile(file.getPath(), options);
            if (decoded == null) return null;
            if (dimColor != 0) new Canvas(decoded).drawColor(dimColor);
            // Read while the pixels are still readable: the hardware copy below cannot be.
            SOLIDITY.put(file.getPath(), clockBandSolidity(decoded));
            // One copy in GPU memory instead of a software bitmap plus its texture; the decode stays off the UI
            // thread for rotations, and Home's return no longer uploads 4-8 MB to the GPU.
            Bitmap gpu = decoded.copy(Bitmap.Config.HARDWARE, false);
            if (gpu == null) return decoded;
            decoded.recycle();
            return gpu;
        } catch (Exception | OutOfMemoryError failure) {
            return null;
        }
    }
}
