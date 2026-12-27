package com.rudra.radio;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;

/** Bundled headphone artwork with a restrained, lifecycle-gated ON pulse. */
final class GamingMusicPulseIcon extends Drawable implements Runnable {
    private static final long FRAME_INTERVAL_MS = 50L;
    private static final int ACTIVE_PARTICLE_COUNT = 4;
    private final float density;
    private final Drawable artwork;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean enabled;
    private boolean focused;
    private boolean attached;
    private boolean animationAllowed = true;
    private boolean scheduled;
    private long animationStartedAt;
    private int alpha = 255;
    private ColorFilter colorFilter;

    GamingMusicPulseIcon(Drawable artwork, float density) {
        this.artwork = artwork;
        if (this.artwork != null) {
            this.artwork.setBounds(2, 1, 24, 23);
            this.artwork.setAlpha(alpha);
        }
        this.density = Math.max(0.5f, density);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    void setEnabled(boolean value) {
        if (enabled == value) return;
        enabled = value;
        syncAnimation();
    }

    void setFocused(boolean value) {
        if (focused == value) return;
        focused = value;
        invalidateSelf();
    }

    void setAttached(boolean value) {
        if (attached == value) return;
        attached = value;
        syncAnimation();
    }

    void setAnimationAllowed(boolean value) {
        if (animationAllowed == value) return;
        animationAllowed = value;
        syncAnimation();
    }

    private void syncAnimation() {
        boolean shouldAnimate = enabled && attached && animationAllowed && isVisible() && getCallback() != null;
        if (shouldAnimate && !scheduled) {
            scheduled = true;
            animationStartedAt = SystemClock.uptimeMillis();
            scheduleSelf(this, animationStartedAt + FRAME_INTERVAL_MS);
        } else if (!shouldAnimate && scheduled) {
            scheduled = false;
            unscheduleSelf(this);
        }
        invalidateSelf();
    }

    @Override public boolean setVisible(boolean visible, boolean restart) {
        boolean changed = super.setVisible(visible, restart);
        syncAnimation();
        return changed;
    }

    @Override public void run() {
        if (!scheduled || !enabled || !attached || !animationAllowed || !isVisible() || getCallback() == null) {
            scheduled = false;
            return;
        }
        invalidateSelf();
        scheduleSelf(this, SystemClock.uptimeMillis() + FRAME_INTERVAL_MS);
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        if (bounds.isEmpty()) return;

        float scale = Math.min(bounds.width() / 26f, bounds.height() / 24f);
        float left = bounds.centerX() - 13f * scale;
        float top = bounds.centerY() - 12f * scale;
        canvas.save();
        canvas.translate(left, top);
        canvas.scale(scale, scale);

        paint.setColorFilter(colorFilter);
        paint.setColor(enabled ? (focused ? 0xFFBDF6FF : 0xFF52DDF5)
                : (focused ? 0xFFD8EDF5 : 0xFF8C9BA8));
        paint.setAlpha(alpha);

        float elapsed = scheduled ? (SystemClock.uptimeMillis() - animationStartedAt) / 1000f : 0f;
        if (scheduled) {
            drawActiveParticles(canvas, elapsed);
        }
        if (artwork != null) {
            artwork.draw(canvas);
        } else {
            drawFallbackNote(canvas);
        }
        canvas.restore();
    }

    private void drawFallbackNote(Canvas canvas) {
        paint.setColorFilter(colorFilter);
        paint.setColor(enabled ? 0xFF52DDF5 : 0xFF8C9BA8);
        paint.setAlpha(alpha);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2f);
        canvas.drawLine(9f, 5f, 9f, 16f, paint);
        canvas.drawLine(9f, 5f, 17f, 3f, paint);
        canvas.drawLine(17f, 3f, 17f, 13f, paint);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawOval(5f, 15f, 11f, 19f, paint);
        canvas.drawOval(13f, 12f, 19f, 16f, paint);
    }

    /** Four light motes orbit the glyph while music is enabled, echoing the CodePen button. */
    private void drawActiveParticles(Canvas canvas, float elapsed) {
        paint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < ACTIVE_PARTICLE_COUNT; i++) {
            double angle = elapsed * 0.72d + i * (Math.PI / 2d);
            float shimmer = 0.5f + 0.5f * (float) Math.sin(elapsed * 3.1f + i * 1.7f);
            float x = 13f + 11.3f * (float) Math.cos(angle);
            float y = 12f + 10.1f * (float) Math.sin(angle);
            float radius = 0.72f + 0.36f * shimmer;
            paint.setAlpha(Math.round(alpha * (0.28f + 0.42f * shimmer)));
            canvas.drawCircle(x, y, radius, paint);
        }
        paint.setAlpha(alpha);
    }

    @Override public int getIntrinsicWidth() { return Math.round(26f * density); }
    @Override public int getIntrinsicHeight() { return Math.round(24f * density); }
    @Override public void setAlpha(int value) {
        int next = Math.max(0, Math.min(255, value));
        if (alpha == next) return;
        alpha = next;
        if (artwork != null) artwork.setAlpha(alpha);
        invalidateSelf();
    }
    @Override public void setColorFilter(ColorFilter value) {
        if (colorFilter == value) return;
        colorFilter = value;
        if (artwork != null) artwork.setColorFilter(value);
        invalidateSelf();
    }
    @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
