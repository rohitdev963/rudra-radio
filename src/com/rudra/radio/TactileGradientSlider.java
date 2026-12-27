/*
 * From Uiverse.io by Stavros2410 - https://uiverse.io/Stavros2410/wet-duck-69
 * MIT License, Copyright (c) Stavros2410 (Stavros Varelopoulos)
 */
package com.rudra.radio;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.widget.SeekBar;

/**
 * Sleek Rudra frosted-glass volume slider with glowing gradient progress fill,
 * soft bloom halo, zero-clipPath rounded drawing, and luminous glass pill thumb.
 */
final class TactileGradientSlider {
    static final int[] GRADIENT_CYAN = {0xFF287EFF, 0xFF00C2FF, 0xFF48F0C8};

    private TactileGradientSlider() {}

    static GradientDrawable applyDarkTitaniumFrame(GradientDrawable target, float density, boolean focused) {
        GradientDrawable frame = target != null ? target : new GradientDrawable();
        frame.setShape(GradientDrawable.RECTANGLE);
        frame.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
        frame.setColors(focused
                ? new int[]{0x8A102033, 0x70091421}
                : new int[]{0x5C0A1320, 0x46060C16});
        frame.setCornerRadius(Math.round(30f * density));
        frame.setStroke(Math.max(1, Math.round((focused ? 1.6f : 1f) * density)),
                focused ? 0xD874ECFF : 0x38DCEFFF);
        return frame;
    }

    static TrackDrawable style(SeekBar bar, float density, int[] gradientColors, int knobSizeDp, int trackHeightDp) {
        if (bar == null) return null;
        float safeDensity = Math.max(0.5f, density);
        int[] colors = gradientColors != null && gradientColors.length >= 2 ? gradientColors : GRADIENT_CYAN;

        bar.setProgressTintList(null);
        bar.setProgressBackgroundTintList(null);
        bar.setThumbTintList(null);
        bar.setSplitTrack(false);

        TrackDrawable track = new TrackDrawable(colors, safeDensity, trackHeightDp);
        KnobDrawable knob = new KnobDrawable(colors[colors.length - 1], safeDensity, knobSizeDp);
        bar.setProgressDrawable(track);
        bar.setThumb(knob);
        bar.setThumbOffset(Math.round(knobSizeDp * 0.5f * safeDensity));
        int max = bar.getMax();
        track.setLevel(max > 0 ? Math.max(0, Math.min(10000, Math.round(bar.getProgress() * 10000f / max))) : 0);
        return track;
    }

    static final class TrackDrawable extends Drawable {
        private int[] colors;
        private final float density;
        private final float trackHeightPx;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();
        private final RectF activeRect = new RectF();
        private final RectF glowRect = new RectF();
        private final RectF gleamRect = new RectF();
        private static final int TICK_COUNT = 20;
        private static final float[] STEP_TICK_FRACS = new float[TICK_COUNT];
        private static final boolean[] STEP_TICK_MAJOR = new boolean[TICK_COUNT];
        static {
            for (int i = 0; i < TICK_COUNT; i++) {
                int step = i + 1;
                STEP_TICK_FRACS[i] = step * 0.05f;
                STEP_TICK_MAJOR[i] = (step % 5) == 0;
            }
        }
        private final float[] cachedTickX = new float[TICK_COUNT];
        private Shader gradientShader;
        private int cachedLeft = Integer.MIN_VALUE;
        private int cachedRight = Integer.MIN_VALUE;
        private float cachedRadius = -1f;
        private int alpha = 255;

        TrackDrawable(int[] colors, float density, int trackHeightDp) {
            this.colors = colors.clone();
            this.density = density;
            this.trackHeightPx = Math.max(6f, Math.min(10f, trackHeightDp * 0.65f) * density);
            fillPaint.setStyle(Paint.Style.FILL);
            basePaint.setStyle(Paint.Style.FILL);
            glowPaint.setStyle(Paint.Style.FILL);
            rimPaint.setStyle(Paint.Style.STROKE);
            tickPaint.setStyle(Paint.Style.STROKE);
            tickPaint.setStrokeCap(Paint.Cap.ROUND);
        }

        void setColors(int[] gradientColors) {
            if (gradientColors == null || gradientColors.length < 2) return;
            if (java.util.Arrays.equals(this.colors, gradientColors)) return;
            this.colors = gradientColors.clone();
            this.gradientShader = null;
            invalidateSelf();
        }

        @Override protected boolean onLevelChange(int level) {
            invalidateSelf();
            return true;
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;

            float cy = b.exactCenterY();
            float halfH = Math.min(b.height() * 0.5f, trackHeightPx * 0.5f);
            trackRect.set(b.left, cy - halfH, b.right, cy + halfH);
            float radius = halfH;

            if (cachedLeft != b.left || cachedRight != b.right || cachedRadius != radius || gradientShader == null) {
                cachedLeft = b.left;
                cachedRight = b.right;
                cachedRadius = radius;
                gradientShader = new LinearGradient(b.left, cy, b.right, cy, colors, null, Shader.TileMode.CLAMP);
                fillPaint.setShader(gradientShader);
                float railLeft = trackRect.left + radius;
                float railWidth = Math.max(0f, trackRect.width() - radius * 2f);
                for (int i = 0; i < TICK_COUNT; i++) {
                    cachedTickX[i] = railLeft + railWidth * STEP_TICK_FRACS[i];
                }
            }

            // Sleek dark glass empty track (no clipPath!)
            basePaint.setColor(applyAlpha(0x66162234));
            canvas.drawRoundRect(trackRect, radius, radius, basePaint);

            rimPaint.setStrokeWidth(Math.max(1f, 0.8f * density));
            rimPaint.setColor(applyAlpha(0x28DCEFFF));
            canvas.drawRoundRect(trackRect, radius, radius, rimPaint);

            // Subtle precomputed step ticks (faint 5-step ticks + crisp 25/50/75/100% major ticks)
            float minorHalf = Math.max(1f, halfH * 0.42f);
            float majorHalf = Math.max(1.5f, halfH * 0.72f);
            float minorStroke = Math.max(0.75f, 0.75f * density);
            float majorStroke = Math.max(1f, 1.05f * density);
            int minorColor = applyAlpha(0x22DCEFFF);
            int majorColor = applyAlpha(0x52E8F6FF);
            for (int i = 0; i < TICK_COUNT; i++) {
                boolean major = STEP_TICK_MAJOR[i];
                float tx = cachedTickX[i];
                float th = major ? majorHalf : minorHalf;
                tickPaint.setStrokeWidth(major ? majorStroke : minorStroke);
                tickPaint.setColor(major ? majorColor : minorColor);
                canvas.drawLine(tx, cy - th, tx, cy + th, tickPaint);
            }

            float fraction = Math.max(0f, Math.min(1f, getLevel() / 10000f));
            if (fraction <= 0.004f) return;

            float activeW = Math.max(trackRect.height(), trackRect.width() * fraction);
            float activeRight = Math.min(trackRect.right, trackRect.left + activeW);
            activeRect.set(trackRect.left, trackRect.top, activeRight, trackRect.bottom);

            // Soft outer neon bloom around the active fill
            int accent = colors[colors.length - 1] & 0x00FFFFFF;
            float glowPad = Math.max(2f, 2.8f * density);
            glowRect.set(activeRect.left - glowPad * 0.35f, activeRect.top - glowPad,
                    activeRect.right + glowPad * 0.35f, activeRect.bottom + glowPad);
            glowPaint.setColor(applyAlpha(0x32000000 | accent));
            canvas.drawRoundRect(glowRect, radius + glowPad, radius + glowPad, glowPaint);

            // Crisp active gradient fill
            fillPaint.setAlpha(alpha);
            canvas.drawRoundRect(activeRect, radius, radius, fillPaint);

            // Delicate top glass specular gleam inside active fill
            float gleamH = Math.max(1.2f, activeRect.height() * 0.28f);
            float insetX = Math.min(radius * 0.6f, activeRect.width() * 0.25f);
            gleamRect.set(activeRect.left + insetX, activeRect.top + Math.max(0.8f, 0.9f * density),
                    activeRect.right - insetX, activeRect.top + Math.max(0.8f, 0.9f * density) + gleamH);
            if (gleamRect.width() > 2f) {
                basePaint.setColor(applyAlpha(0x5AFFFFFF));
                canvas.drawRoundRect(gleamRect, gleamH * 0.5f, gleamH * 0.5f, basePaint);
            }

            // Whisper-thin major notches (25/50/75/100%) inside filled portion for tactile precision
            float activeMajorHalf = Math.max(1.2f, halfH * 0.58f);
            tickPaint.setStrokeWidth(majorStroke);
            tickPaint.setColor(applyAlpha(0x3AFFFFFF));
            for (int i = 4; i < TICK_COUNT; i += 5) {
                float tx = cachedTickX[i];
                if (tx <= activeRight - radius * 0.45f) {
                    canvas.drawLine(tx, cy - activeMajorHalf, tx, cy + activeMajorHalf, tickPaint);
                }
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

        @Override public void setColorFilter(ColorFilter colorFilter) {
            fillPaint.setColorFilter(colorFilter);
            basePaint.setColorFilter(colorFilter);
            glowPaint.setColorFilter(colorFilter);
            rimPaint.setColorFilter(colorFilter);
            tickPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public int getIntrinsicHeight() { return Math.round(trackHeightPx); }
    }

    private static final class KnobDrawable extends Drawable {
        private final int accentRgb;
        private final float density;
        private final int sizePx;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean pressed;
        private boolean focused;
        private int alpha = 255;

        KnobDrawable(int accentColor, float density, int sizeDp) {
            this.accentRgb = accentColor & 0x00FFFFFF;
            this.density = density;
            this.sizePx = Math.max(16, Math.round(sizeDp * density));
            fillPaint.setStyle(Paint.Style.FILL);
            strokePaint.setStyle(Paint.Style.STROKE);
        }

        @Override public boolean isStateful() { return true; }

        @Override protected boolean onStateChange(int[] states) {
            boolean nextPressed = false;
            boolean nextFocused = false;
            if (states != null) {
                for (int state : states) {
                    if (state == android.R.attr.state_pressed) nextPressed = true;
                    else if (state == android.R.attr.state_focused) nextFocused = true;
                }
            }
            if (nextPressed == pressed && nextFocused == focused) return false;
            pressed = nextPressed;
            focused = nextFocused;
            invalidateSelf();
            return true;
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;

            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float maxR = Math.min(b.width(), b.height()) * 0.5f;
            float baseR = Math.max(4f, maxR * (focused ? 0.80f : 0.72f));
            if (pressed) baseR *= 0.92f;

            // Soft cyan aura ring when focused on TV
            if (focused) {
                fillPaint.setColor(applyAlpha(0x38000000 | accentRgb));
                canvas.drawCircle(cx, cy, Math.min(maxR, baseR + 2.8f * density), fillPaint);
            }

            // Soft drop shadow
            fillPaint.setColor(applyAlpha(0x6E000000));
            float shadowDy = Math.min(Math.max(1f, 1.4f * density), Math.max(0f, maxR - baseR));
            canvas.drawCircle(cx, cy + shadowDy, baseR, fillPaint);

            // Crisp luminous white-ice glass orb
            fillPaint.setColor(applyAlpha(0xFFF5FAFF));
            canvas.drawCircle(cx, cy, baseR, fillPaint);

            // Thin glowing rim
            strokePaint.setStrokeWidth(Math.max(1f, (focused ? 1.5f : 1.0f) * density));
            strokePaint.setColor(applyAlpha(focused ? (0xFF000000 | accentRgb) : 0x58B4D8F0));
            canvas.drawCircle(cx, cy, baseR, strokePaint);

            // Subtle inner accent core dot for crisp modern polish
            float coreR = Math.max(1.8f, baseR * 0.34f);
            fillPaint.setColor(applyAlpha((focused ? 0xEE000000 : 0xB8000000) | accentRgb));
            canvas.drawCircle(cx, cy, coreR, fillPaint);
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

        @Override public void setColorFilter(ColorFilter colorFilter) {
            fillPaint.setColorFilter(colorFilter);
            strokePaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public int getIntrinsicWidth() { return sizePx; }
        @Override public int getIntrinsicHeight() { return sizePx; }
    }
}
