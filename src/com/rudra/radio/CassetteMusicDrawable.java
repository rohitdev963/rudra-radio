/*
 * From Uiverse.io by Praashoo7 - https://uiverse.io/Praashoo7/jolly-bulldog-31
 * MIT License, Copyright (c) Praashoo7 (Prashant)
 */
package com.rudra.radio;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import java.util.Objects;

/** Native retro cassette icon adapted from Uiverse jolly-bulldog-31 with playback-synced spools. */
final class CassetteMusicDrawable extends Drawable implements Runnable {
    private static final long FRAME_INTERVAL_MS = 50L;
    private static final long ROTATION_PERIOD_MS = 2000L;
    private static final float DESIGN_W = 300f;
    private static final float DESIGN_H = 200f;

    private final float density;
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint spoolDashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path creamPath = new Path();
    private final Path yellowPath = new Path();
    private final Path orangePath = new Path();
    private final Path trapPath = new Path();

    private boolean playing;
    private boolean focused;
    private boolean attached;
    private boolean animationAllowed = true;
    private boolean scheduled;
    private long animationStartedAt;
    private float pausedAngleDeg;
    private int alpha = 255;
    private ColorFilter colorFilter;

    CassetteMusicDrawable(float density) {
        this.density = Math.max(0.5f, density);
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        spoolDashPaint.setStyle(Paint.Style.STROKE);
        spoolDashPaint.setStrokeWidth(2.2f);
        spoolDashPaint.setStrokeCap(Paint.Cap.BUTT);

        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        textPaint.setTextAlign(Paint.Align.CENTER);
        buildStaticPaths();
    }

    private void buildStaticPaths() {
        // card1: width 230, height 115, centered horizontally at x=35..265, y=22..137
        // CSS clip-path: polygon(5% 0, 95% 0, 100% 10%, 100% 100%, 0 100%, 0 10%)
        float cLeft = 35f, cTop = 22f, cRight = 265f, cBottom = 137f;
        float chamX = 230f * 0.05f;
        float chamY = 115f * 0.10f;
        creamPath.rewind();
        creamPath.moveTo(cLeft + chamX, cTop);
        creamPath.lineTo(cRight - chamX, cTop);
        creamPath.lineTo(cRight, cTop + chamY);
        creamPath.lineTo(cRight, cBottom);
        creamPath.lineTo(cLeft, cBottom);
        creamPath.lineTo(cLeft, cTop + chamY);
        creamPath.close();

        // yl band inside cream card
        yellowPath.rewind();
        yellowPath.addRect(36f, 65f, 264f, 114f, Path.Direction.CW);

        // or band along bottom of cream card
        orangePath.rewind();
        rect.set(35f, 119f, 265f, 137f);
        orangePath.addRoundRect(rect, new float[]{0f, 0f, 0f, 0f, 4f, 4f, 4f, 4f}, Path.Direction.CW);

        // card2 trapezoid: width 150, height 50, centered x=75..225, y=144..194
        // CSS clip-path: polygon(10% 0%, 90% 0%, 100% 100%, 0% 100%)
        trapPath.rewind();
        float tLeft = 75f, tRight = 225f, tTop = 144f, tBot = 194f;
        float tInset = 150f * 0.10f;
        trapPath.moveTo(tLeft + tInset, tTop);
        trapPath.lineTo(tRight - tInset, tTop);
        trapPath.lineTo(tRight, tBot);
        trapPath.lineTo(tLeft, tBot);
        trapPath.close();
    }

    void setPlaying(boolean value) {
        if (playing == value) return;
        if (!value && scheduled) {
            pausedAngleDeg = currentSpinDegrees();
        }
        playing = value;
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

    private float currentSpinDegrees() {
        if (!scheduled) return pausedAngleDeg;
        long elapsed = Math.max(0L, SystemClock.uptimeMillis() - animationStartedAt);
        return (pausedAngleDeg + (elapsed % ROTATION_PERIOD_MS) * (360f / ROTATION_PERIOD_MS)) % 360f;
    }

    private void syncAnimation() {
        boolean shouldAnimate = playing && attached && animationAllowed && isVisible() && getCallback() != null;
        if (shouldAnimate && !scheduled) {
            scheduled = true;
            animationStartedAt = SystemClock.uptimeMillis();
            scheduleSelf(this, animationStartedAt + FRAME_INTERVAL_MS);
            invalidateSelf();
        } else if (!shouldAnimate && scheduled) {
            pausedAngleDeg = currentSpinDegrees();
            scheduled = false;
            unscheduleSelf(this);
            if (isVisible()) invalidateSelf();
        }
    }

    @Override public void run() {
        if (!scheduled || !playing || !attached || !animationAllowed || !isVisible()) {
            scheduled = false;
            return;
        }
        invalidateSelf();
        scheduleSelf(this, SystemClock.uptimeMillis() + FRAME_INTERVAL_MS);
    }

    @Override public boolean setVisible(boolean visible, boolean restart) {
        boolean changed = super.setVisible(visible, restart);
        syncAnimation();
        return changed;
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        if (bounds.isEmpty()) return;

        float scale = Math.min(bounds.width() / DESIGN_W, bounds.height() / DESIGN_H);
        float left = bounds.centerX() - (DESIGN_W * scale) * 0.5f;
        float top = bounds.centerY() - (DESIGN_H * scale) * 0.5f;

        int saved = canvas.save();
        canvas.translate(left, top);
        canvas.scale(scale, scale);

        fillPaint.setColorFilter(colorFilter);
        strokePaint.setColorFilter(colorFilter);
        spoolDashPaint.setColorFilter(colorFilter);
        textPaint.setColorFilter(colorFilter);

        // Outer soft focus / elevation shadow (kept inside 0..DESIGN_W x 0..DESIGN_H bounds)
        fillPaint.setColor(applyAlpha(focused ? 0x5245D9FF : 0x55000000));
        rect.set(4f, 5f, DESIGN_W - 2f, DESIGN_H - 1f);
        canvas.drawRoundRect(rect, 10f, 10f, fillPaint);

        // Main cassette body (.card #252525)
        fillPaint.setColor(applyAlpha(0xFF252525));
        rect.set(2f, 2f, DESIGN_W - 5f, DESIGN_H - 5f);
        canvas.drawRoundRect(rect, 8f, 8f, fillPaint);

        // Subtle focus rim highlight when TV focus is active
        if (focused) {
            strokePaint.setStrokeWidth(Math.max(1.5f, 2f / Math.max(0.25f, scale)));
            strokePaint.setColor(applyAlpha(0x88BDF6FF));
            canvas.drawRoundRect(rect, 8f, 8f, strokePaint);
        }

        // Bottom inset shadow line inside shell
        fillPaint.setColor(applyAlpha(0x33000000));
        rect.set(4f, DESIGN_H - 9f, DESIGN_W - 7f, DESIGN_H - 5f);
        canvas.drawRoundRect(rect, 4f, 4f, fillPaint);

        // Corner screws (.screw1 .. .screw4)
        drawScrew(canvas, 14f, 14f, 6f);
        drawScrew(canvas, DESIGN_W - 14f, 14f, 6f);
        drawScrew(canvas, 14f, DESIGN_H - 14f, 6f);
        drawScrew(canvas, DESIGN_W - 14f, DESIGN_H - 14f, 6f);

        // Upper cream label (.card1 #FFFDD0)
        fillPaint.setColor(applyAlpha(0xFFFFFDD0));
        canvas.drawPath(creamPath, fillPaint);

        // Guide lines (.line1, .line2)
        strokePaint.setStrokeWidth(1.5f);
        strokePaint.setColor(applyAlpha(0xFF1A1A1A));
        canvas.drawLine(50f, 38f, 250f, 38f, strokePaint);
        canvas.drawLine(50f, 52f, 250f, 52f, strokePaint);

        // Yellow band (.yl rgb(242, 188, 0))
        fillPaint.setColor(applyAlpha(0xFFF2BC00));
        canvas.drawPath(yellowPath, fillPaint);

        // Dark tape window pill (.roll #171717)
        fillPaint.setColor(applyAlpha(0xFF171717));
        rect.set(78f, 73f, 206f, 106f);
        canvas.drawRoundRect(rect, 16f, 16f, fillPaint);

        // Center tape block (.tape #252525)
        fillPaint.setColor(applyAlpha(0xFF252525));
        rect.set(118f, 77f, 166f, 102f);
        canvas.drawRect(rect, fillPaint);

        // Animated tape spools (.s_wheel & .e_wheel)
        float angle = currentSpinDegrees();
        drawSpool(canvas, 97f, 89.5f, 10.5f, angle);
        drawSpool(canvas, 187f, 89.5f, 10.5f, angle);

        // Side duration label ("90")
        textPaint.setColor(applyAlpha(0xFF161616));
        textPaint.setTextSize(17f);
        canvas.drawText("90", 236f, 95f, textPaint);

        // Orange bottom band (.or rgb(241, 90, 37))
        fillPaint.setColor(applyAlpha(0xFFF15A25));
        canvas.drawPath(orangePath, fillPaint);

        // Bottom tape capacity label ("2×30min")
        textPaint.setColor(applyAlpha(0xFF1A120E));
        textPaint.setTextSize(10.5f);
        canvas.drawText("2×30min", 150f, 131.5f, textPaint);

        // Bottom trapezoid shadow + housing (.card2)
        fillPaint.setColor(applyAlpha(0x88000000));
        canvas.save();
        canvas.translate(2f, 3f);
        canvas.drawPath(trapPath, fillPaint);
        canvas.restore();

        fillPaint.setColor(applyAlpha(0xFF252525));
        canvas.drawPath(trapPath, fillPaint);

        // Trapezoid subtly beveled top rim
        strokePaint.setStrokeWidth(1.2f);
        strokePaint.setColor(applyAlpha(0x38FFFFFF));
        canvas.drawLine(90f, 144.5f, 210f, 144.5f, strokePaint);

        // Center bottom screw (.screw5) & mechanism pins (.c1, .t1, .t2, .c2)
        drawScrew(canvas, 150f, 156f, 6f);
        fillPaint.setColor(applyAlpha(0xFFBEBEBE));
        canvas.drawCircle(103f, 178f, 4.5f, fillPaint);
        rect.set(123f, 166f, 131f, 174f);
        canvas.drawRoundRect(rect, 2f, 2f, fillPaint);
        rect.set(169f, 166f, 177f, 174f);
        canvas.drawRoundRect(rect, 2f, 2f, fillPaint);
        canvas.drawCircle(197f, 178f, 4.5f, fillPaint);

        canvas.restoreToCount(saved);
    }

    private void drawScrew(Canvas canvas, float cx, float cy, float r) {
        fillPaint.setColor(applyAlpha(0xFFD3D3D3));
        canvas.drawCircle(cx, cy, r, fillPaint);
        strokePaint.setStrokeWidth(1.1f);
        strokePaint.setColor(applyAlpha(0xFF111111));
        canvas.drawCircle(cx, cy, r, strokePaint);
        float arm = r * 0.55f;
        canvas.drawLine(cx - arm, cy, cx + arm, cy, strokePaint);
        canvas.drawLine(cx, cy - arm, cx, cy + arm, strokePaint);
    }

    private void drawSpool(Canvas canvas, float cx, float cy, float radius, float angleDeg) {
        // Outer white collar (box-shadow: 0 0 0 4.4px #fff)
        strokePaint.setStrokeWidth(3.6f);
        strokePaint.setColor(applyAlpha(0xFFFFFFFF));
        canvas.drawCircle(cx, cy, radius, strokePaint);

        // Inner dashed spinning teeth drawn as native arcs (HWUI-safe without DashPathEffect)
        float innerR = radius * 0.62f;
        rect.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR);
        spoolDashPaint.setColor(applyAlpha(0xFFFFFFFF));
        for (int i = 0; i < 6; i++) {
            canvas.drawArc(rect, angleDeg + i * 60f, 34f, false, spoolDashPaint);
        }
    }

    private int applyAlpha(int color) {
        int a = ((color >>> 24) * alpha) / 255;
        return (a << 24) | (color & 0x00FFFFFF);
    }

    @Override public void setAlpha(int value) {
        if (alpha == value) return;
        alpha = value;
        invalidateSelf();
    }

    @Override public void setColorFilter(ColorFilter value) {
        if (Objects.equals(colorFilter, value)) return;
        colorFilter = value;
        invalidateSelf();
    }

    @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public int getIntrinsicWidth() { return Math.round(90f * density); }
    @Override public int getIntrinsicHeight() { return Math.round(60f * density); }
}
