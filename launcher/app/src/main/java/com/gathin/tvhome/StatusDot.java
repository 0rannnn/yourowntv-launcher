package com.gathin.tvhome;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/**
 * A small status dot drawn as a view's foreground, at the top-right of a round button, with a dark ring so it reads
 * on any wallpaper. Hidden until {@link #setOn(boolean)} turns it on.
 */
final class StatusDot extends Drawable {
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean on;

    StatusDot(int color) {
        fill.setColor(color);
        ring.setColor(0xCC000000);
    }

    void setOn(boolean on) {
        if (this.on == on) return;
        this.on = on;
        invalidateSelf();
    }

    @Override public void draw(Canvas canvas) {
        if (!on) return;
        Rect b = getBounds();
        float size = Math.min(b.width(), b.height());
        float r = size * 0.11f;
        // On the circle's edge at 45 degrees, so it sits on the ring of a round button.
        float cx = b.exactCenterX() + size * 0.33f;
        float cy = b.exactCenterY() - size * 0.33f;
        canvas.drawCircle(cx, cy, r + Math.max(2f, size * 0.025f), ring);
        canvas.drawCircle(cx, cy, r, fill);
    }

    @Override public void setAlpha(int alpha) { fill.setAlpha(alpha); ring.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter cf) { fill.setColorFilter(cf); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
