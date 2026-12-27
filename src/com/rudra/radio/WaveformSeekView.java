package com.rudra.radio;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Interactive amplitude waveform seekbar (local music) & DVR timeshift bar (live radio).
 * Scans real track peaks once offline on a daemon thread and caches them in SharedPreferences.
 */
final class WaveformSeekView extends View {
    interface OnSeekFractionListener {
        void onSeekFraction(float fraction);
    }

    private static final int BARS = DetoxAudioSmartPolicy.WAVEFORM_BARS;
    private static final int RADIO_EQ_BARS = 7;
    private static final long RADIO_EQ_FRAME_MS = 44L;
    private static final float[] RADIO_EQ_FREQ = {3.6f, 4.9f, 4.1f, 5.7f, 4.4f, 5.2f, 3.8f};
    private static final float[] RADIO_EQ_PHASE = {0.0f, 1.3f, 2.5f, 0.7f, 3.4f, 1.9f, 2.9f};
    private static final float[] RADIO_EQ_BASE = {0.56f, 0.84f, 0.68f, 1.00f, 0.74f, 0.90f, 0.52f};
    private static final int MAX_CACHED_WAVEFORMS = 200;
    private static final String UNSUPPORTED_SENTINEL = "!";
    private static final String WAVEFORM_PREFS = "detox_waveforms";
    private static final ExecutorService SCANNER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "DetoxWaveformScan");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint headPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF barRect = new RectF();
    private final AtomicInteger scanToken = new AtomicInteger(0);
    private final Runnable indeterminateTick = new Runnable() {
        @Override public void run() {
            if (radioMode && radioIndeterminate && motionAllowed
                    && isAttachedToWindow() && isShown() && getWindowVisibility() == View.VISIBLE) {
                invalidate();
            }
        }
    };
    private final Runnable radioEqTick = new Runnable() {
        @Override public void run() {
            if (!shouldAnimateRadioEq()) {
                radioEqRunning = false;
                return;
            }
            invalidate();
            postDelayed(this, RADIO_EQ_FRAME_MS);
        }
    };

    private float[] peaks = DetoxAudioSmartPolicy.fallbackWaveform(0, BARS);
    private String currentTrackKey = "";
    private int accentColor = 0xFF7BE4FF;
    private int highlightColor = 0xFFEAFBFF;
    private float progressFraction;
    private boolean playing;
    private boolean radioMode;
    private boolean radioIndeterminate;
    private boolean radioTimeshiftActive;
    private float radioBufferFraction;
    private float radioPosFraction = 1f;
    private long indeterminStartMs;
    private long radioEqStartMs;
    private boolean radioEqRunning;
    private boolean motionAllowed = true;
    private OnSeekFractionListener seekListener;

    WaveformSeekView(Context context) {
        super(context);
        barPaint.setStyle(Paint.Style.FILL);
        trackPaint.setStyle(Paint.Style.FILL);
        headPaint.setStyle(Paint.Style.FILL);
        motionAllowed = readMotionAllowed(context);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
    }

    private static boolean readMotionAllowed(Context ctx) {
        if (ctx == null) return true;
        SharedPreferences cfg = ctx.getSharedPreferences("config", Context.MODE_PRIVATE);
        return TvMotionPolicy.motionAllowed(
                cfg.getBoolean("gamingMotion", true),
                cfg.contains("launcherMotionPreset"),
                cfg.getInt("launcherMotionPreset", 0),
                cfg.getInt("launcherAnimationMode", 0),
                Build.VERSION.SDK_INT < 26 || android.animation.ValueAnimator.areAnimatorsEnabled());
    }

    void setOnSeekFractionListener(OnSeekFractionListener listener) {
        this.seekListener = listener;
    }

    void setColors(int accent, int highlight) {
        if (this.accentColor == accent && this.highlightColor == highlight) return;
        this.accentColor = accent;
        this.highlightColor = highlight;
        invalidate();
    }

    private boolean shouldAnimateRadioEq() {
        return radioMode && !radioIndeterminate && !radioTimeshiftActive && playing
                && motionAllowed && !DetoxSmartEngine.isLowRamDevice(getContext())
                && isAttachedToWindow() && hasWindowFocus() && isShown() && getWindowVisibility() == View.VISIBLE;
    }

    private void stopAnimations() {
        radioEqRunning = false;
        removeCallbacks(indeterminateTick);
        removeCallbacks(radioEqTick);
    }

    private void syncRadioEqLoop() {
        boolean want = shouldAnimateRadioEq();
        if (want && !radioEqRunning) {
            radioEqRunning = true;
            radioEqStartMs = android.os.SystemClock.uptimeMillis();
            removeCallbacks(radioEqTick);
            postDelayed(radioEqTick, RADIO_EQ_FRAME_MS);
        } else if (!want && radioEqRunning) {
            radioEqRunning = false;
            removeCallbacks(radioEqTick);
        }
    }

    void setLocalState(int positionMs, int durationMs, boolean playing) {
        boolean changed = radioMode;
        if (radioMode) stopAnimations();
        radioMode = false;
        radioIndeterminate = false;
        this.playing = playing;
        float next = durationMs > 0 ? Math.max(0f, Math.min(1f, positionMs / (float) durationMs)) : 0f;
        if (!Float.isFinite(next)) next = 0f;
        if (Math.abs(next - progressFraction) > 0.002f) {
            progressFraction = next;
            changed = true;
        }
        if (changed) invalidate();
    }

    void setRadioState(boolean playing, boolean loading, boolean timeshiftActive,
                       float bufferFraction, float playbackFraction) {
        float safeBuf = Float.isFinite(bufferFraction) ? Math.max(0f, Math.min(1f, bufferFraction)) : 0f;
        float safePos = Float.isFinite(playbackFraction) ? Math.max(0f, Math.min(1f, playbackFraction)) : 1f;
        boolean changed = !radioMode || this.playing != playing || this.radioIndeterminate != loading
                || this.radioTimeshiftActive != timeshiftActive
                || Math.abs(this.radioBufferFraction - safeBuf) > 0.01f
                || Math.abs(this.radioPosFraction - safePos) > 0.01f;
        boolean enteringLoading = loading && !this.radioIndeterminate;
        boolean enteringEq = playing && !loading && !timeshiftActive
                && (!radioMode || !this.playing || this.radioIndeterminate || this.radioTimeshiftActive);
        radioMode = true;
        this.playing = playing;
        if (enteringLoading) {
            indeterminStartMs = android.os.SystemClock.uptimeMillis();
            motionAllowed = readMotionAllowed(getContext());
        } else if (enteringEq) {
            motionAllowed = readMotionAllowed(getContext());
        }
        if (!loading) removeCallbacks(indeterminateTick);
        this.radioIndeterminate = loading;
        this.radioTimeshiftActive = timeshiftActive;
        this.radioBufferFraction = safeBuf;
        this.radioPosFraction = safePos;
        syncRadioEqLoop();
        if (changed) invalidate();
    }

    void setTrack(Context context, String trackKey, String trackUri) {
        String key = trackKey == null ? "" : trackKey;
        if (key.equals(currentTrackKey)) return;
        currentTrackKey = key;
        final int token = scanToken.incrementAndGet();
        if (key.isEmpty() || context == null) {
            peaks = DetoxAudioSmartPolicy.fallbackWaveform(0, BARS);
            invalidate();
            return;
        }
        String cacheKey = "w:" + Integer.toHexString(key.hashCode());
        SharedPreferences sp = context.getSharedPreferences(WAVEFORM_PREFS, Context.MODE_PRIVATE);
        String saved = sp.getString(cacheKey, null);
        if (UNSUPPORTED_SENTINEL.equals(saved)) {
            peaks = DetoxAudioSmartPolicy.fallbackWaveform(key.hashCode(), BARS);
            invalidate();
            return;
        }
        if (saved != null && saved.length() == BARS) {
            peaks = decodePeaks(saved);
            invalidate();
            return;
        }
        peaks = DetoxAudioSmartPolicy.fallbackWaveform(key.hashCode(), BARS);
        invalidate();
        if (trackUri == null || trackUri.isEmpty()) return;
        final Context appCtx = context.getApplicationContext();
        SCANNER.execute(() -> {
            if (scanToken.get() != token) return;
            float[] scanned = scanAudioPeaks(appCtx, trackUri, BARS, scanToken, token);
            if (scanToken.get() != token) return;
            SharedPreferences cacheSp = appCtx.getSharedPreferences(WAVEFORM_PREFS, Context.MODE_PRIVATE);
            SharedPreferences.Editor ed = cacheSp.edit();
            if (scanned == null) {
                pruneWaveformCacheIfNeeded(cacheSp, ed, cacheKey);
                ed.putString(cacheKey, UNSUPPORTED_SENTINEL).apply();
                return;
            }
            float[] norm = DetoxAudioSmartPolicy.normalizeWaveform(scanned);
            pruneWaveformCacheIfNeeded(cacheSp, ed, cacheKey);
            ed.putString(cacheKey, encodePeaks(norm)).apply();
            MAIN.post(() -> {
                if (scanToken.get() != token) return;
                peaks = norm;
                invalidate();
            });
        });
    }

    private static void pruneWaveformCacheIfNeeded(SharedPreferences sp, SharedPreferences.Editor ed, String keepKey) {
        Map<String, ?> all = sp.getAll();
        if (all.size() < MAX_CACHED_WAVEFORMS) return;
        int toRemove = Math.max(20, all.size() - MAX_CACHED_WAVEFORMS + 20);
        int removed = 0;
        for (String k : all.keySet()) {
            if (k.equals(keepKey)) continue;
            ed.remove(k);
            if (++removed >= toRemove) break;
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (radioMode && !radioIndeterminate && !radioTimeshiftActive && playing) {
            motionAllowed = readMotionAllowed(getContext());
            syncRadioEqLoop();
        }
    }

    @Override protected void onDetachedFromWindow() {
        stopAnimations();
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != View.VISIBLE) {
            stopAnimations();
        } else if (radioMode && !radioIndeterminate && !radioTimeshiftActive && playing) {
            motionAllowed = readMotionAllowed(getContext());
            syncRadioEqLoop();
        }
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != View.VISIBLE) {
            stopAnimations();
        } else if (radioMode && !radioIndeterminate && !radioTimeshiftActive && playing) {
            motionAllowed = readMotionAllowed(getContext());
            syncRadioEqLoop();
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (radioMode && !radioTimeshiftActive) return super.onTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            if (action == MotionEvent.ACTION_UP) {
                int padL = getPaddingLeft();
                int usable = Math.max(1, getWidth() - padL - getPaddingRight());
                float frac = Math.max(0f, Math.min(1f, (event.getX() - padL) / (float) usable));
                if (seekListener != null) seekListener.onSeekFraction(frac);
                performClick();
            }
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override public boolean performClick() {
        return super.performClick();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int padL = getPaddingLeft();
        int padR = getPaddingRight();
        int w = getWidth() - padL - padR;
        int h = getHeight();
        if (w <= 8 || h <= 4) return;
        float cy = h * 0.5f;

        if (radioMode) {
            float barH = Math.max(4f, h * 0.28f);
            float r = barH * 0.5f;
            trackPaint.setColor(0x3896A8BF);
            barRect.set(padL, cy - barH * 0.5f, padL + w, cy + barH * 0.5f);
            canvas.drawRoundRect(barRect, r, r, trackPaint);

            if (radioIndeterminate) {
                float u = 0.5f;
                if (motionAllowed) {
                    float t = (android.os.SystemClock.uptimeMillis() - indeterminStartMs) / 900f;
                    u = 0.5f + 0.5f * (float) Math.sin(t * Math.PI);
                }
                float segW = w * 0.28f;
                float left = padL + u * (w - segW);
                barPaint.setColor(accentColor);
                barRect.set(left, cy - barH * 0.5f, left + segW, cy + barH * 0.5f);
                canvas.drawRoundRect(barRect, r, r, barPaint);
                removeCallbacks(indeterminateTick);
                if (motionAllowed && !DetoxSmartEngine.isLowRamDevice(getContext())
                        && isAttachedToWindow() && hasWindowFocus() && isShown() && getWindowVisibility() == View.VISIBLE) {
                    postDelayed(indeterminateTick, 50L);
                }
                return;
            }
            if (radioTimeshiftActive && radioBufferFraction > 0.01f) {
                // Buffer fill segment (anchored to right edge if full, else grows from left)
                float fillW = Math.max(barH, w * radioBufferFraction);
                barPaint.setColor((accentColor & 0x00FFFFFF) | 0x45000000);
                barRect.set(padL, cy - barH * 0.5f, padL + fillW, cy + barH * 0.5f);
                canvas.drawRoundRect(barRect, r, r, barPaint);

                float playX = padL + fillW * radioPosFraction;
                boolean nearLive = radioPosFraction >= 0.96f;
                barPaint.setColor(nearLive ? 0xFF75F5B8 : accentColor);
                barRect.set(padL, cy - barH * 0.5f, Math.max(padL + barH, playX), cy + barH * 0.5f);
                canvas.drawRoundRect(barRect, r, r, barPaint);

                headPaint.setColor(nearLive ? 0xFF75F5B8 : highlightColor);
                float headR = Math.max(4f, barH * 0.82f);
                float drawPlayX = Math.max(padL + headR, Math.min(padL + w - headR, playX));
                canvas.drawCircle(drawPlayX, cy, headR, headPaint);
            } else if (playing) {
                // Live radio playing: subtle full-width rail + 7 staggered rounded EQ bars
                float eqClusterW = Math.min(w, Math.max(h * 2.8f, w * 0.46f));
                float eqSlotW = eqClusterW / RADIO_EQ_BARS;
                float eqBarW = Math.max(2.5f, Math.min(h * 0.24f, eqSlotW * 0.56f));
                float eqStartX = padL + (w - eqClusterW) * 0.5f;
                float eqEndX = eqStartX + eqClusterW;
                float eqMaxH = Math.max(barH + 2f, h * 0.80f);
                float eqMinH = Math.max(3f, eqMaxH * 0.20f);
                float railGap = Math.max(3f, eqBarW * 1.1f);
                barPaint.setColor(0x5275F5B8);
                if (eqStartX - railGap > padL + barH * 0.5f) {
                    barRect.set(padL, cy - barH * 0.38f, eqStartX - railGap, cy + barH * 0.38f);
                    canvas.drawRoundRect(barRect, r, r, barPaint);
                }
                if (padL + w > eqEndX + railGap + barH * 0.5f) {
                    barRect.set(eqEndX + railGap, cy - barH * 0.38f, padL + w, cy + barH * 0.38f);
                    canvas.drawRoundRect(barRect, r, r, barPaint);
                }

                float tSec = radioEqRunning
                        ? (android.os.SystemClock.uptimeMillis() - radioEqStartMs) * 0.001f
                        : 0f;
                float eqR = eqBarW * 0.5f;
                for (int i = 0; i < RADIO_EQ_BARS; i++) {
                    float level;
                    if (radioEqRunning) {
                        float wave = 0.5f + 0.5f * (float) Math.sin(tSec * RADIO_EQ_FREQ[i] + RADIO_EQ_PHASE[i]);
                        float harmonic = 0.5f + 0.5f * (float) Math.sin(tSec * (RADIO_EQ_FREQ[i] * 0.62f) + RADIO_EQ_PHASE[i] * 1.7f);
                        level = RADIO_EQ_BASE[i] * (0.28f + 0.72f * (wave * 0.7f + harmonic * 0.3f));
                    } else {
                        level = RADIO_EQ_BASE[i] * 0.78f;
                    }
                    float bh = Math.max(eqMinH, Math.min(eqMaxH, eqMaxH * level));
                    float bx = eqStartX + i * eqSlotW + eqSlotW * 0.5f;
                    barRect.set(bx - eqR, cy - bh * 0.5f, bx + eqR, cy + bh * 0.5f);
                    barPaint.setColor(level > 0.66f ? 0xFFA5FFD2 : 0xFF75F5B8);
                    canvas.drawRoundRect(barRect, eqR, eqR, barPaint);
                }
            }
            return;
        }

        // Local Music Amplitude Waveform Seekbar
        int count = peaks.length;
        if (count == 0) return;
        float slotW = w / (float) count;
        float barW = Math.max(2f, slotW * 0.58f);
        float maxBarH = h * 0.86f;
        float headX = padL + w * progressFraction;

        for (int i = 0; i < count; i++) {
            float u = (i + 0.5f) / count;
            float cx = padL + i * slotW + slotW * 0.5f;
            boolean passed = u <= progressFraction;
            float dist = Math.abs(u - progressFraction);
            float bh = Math.max(barW, Math.min(maxBarH, maxBarH * peaks[i]));
            barRect.set(cx - barW * 0.5f, cy - bh * 0.5f, cx + barW * 0.5f, cy + bh * 0.5f);
            if (passed) {
                barPaint.setColor(dist < 0.045f ? highlightColor : accentColor);
            } else {
                barPaint.setColor(0x46A6C2D8);
            }
            canvas.drawRoundRect(barRect, barW * 0.5f, barW * 0.5f, barPaint);
        }

        // Crisp subtle playhead tick clamped within track bounds
        headPaint.setColor(highlightColor);
        float tickW = Math.max(2.2f, barW * 0.72f);
        float drawHeadX = Math.max(padL + tickW * 0.5f, Math.min(padL + w - tickW * 0.5f, headX));
        barRect.set(drawHeadX - tickW * 0.5f, cy - maxBarH * 0.5f, drawHeadX + tickW * 0.5f, cy + maxBarH * 0.5f);
        canvas.drawRoundRect(barRect, tickW * 0.5f, tickW * 0.5f, headPaint);
    }

    private static String encodePeaks(float[] norm) {
        StringBuilder sb = new StringBuilder(norm.length);
        for (float v : norm) {
            int level = Math.max(0, Math.min(35, Math.round(v * 35f)));
            sb.append(Integer.toString(level, 36));
        }
        return sb.toString();
    }

    private static float[] decodePeaks(String raw) {
        float[] out = new float[raw.length()];
        for (int i = 0; i < raw.length(); i++) {
            int val = Character.digit(raw.charAt(i), 36);
            out[i] = val < 0 ? 0.25f : Math.max(0.14f, val / 35f);
        }
        return out;
    }

    /** Samples real PCM RMS energy at evenly-spaced seek offsets without decoding the full file. */
    private static float[] scanAudioPeaks(Context context, String uriStr, int bars,
                                          AtomicInteger tokenRef, int expectedToken) {
        if (tokenRef.get() != expectedToken) return null;
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            if (uriStr.startsWith("asset:")) {
                android.content.res.AssetFileDescriptor afd = context.getAssets().openFd(uriStr.substring(6));
                try { extractor.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength()); }
                finally { try { afd.close(); } catch (Exception ignored) {} }
            } else {
                extractor.setDataSource(context, Uri.parse(uriStr), null);
            }
            int audioIdx = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    audioIdx = i;
                    format = f;
                    break;
                }
            }
            if (audioIdx < 0 || format == null) return null;
            long durUs = format.containsKey(MediaFormat.KEY_DURATION) ? format.getLong(MediaFormat.KEY_DURATION) : 0L;
            if (durUs <= 500_000L) return null;
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (Build.VERSION.SDK_INT >= 24) {
                format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
            }
            extractor.selectTrack(audioIdx);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();

            int pcmEncoding = AudioFormat.ENCODING_PCM_16BIT;
            float[] peaks = new float[bars];
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            byte[] sampleBuf = new byte[0];
            for (int b = 0; b < bars; b++) {
                if (tokenRef.get() != expectedToken) return null;
                long seekUs = (long) ((b + 0.5) / bars * durUs);
                extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                codec.flush();
                double sumSq = 0.0;
                long samples = 0L;
                for (int tries = 0; tries < 4 && samples < 1024L; tries++) {
                    int inIdx = codec.dequeueInputBuffer(8_000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                        int n = inBuf == null ? -1 : extractor.readSampleData(inBuf, 0);
                        if (n > 0) {
                            codec.queueInputBuffer(inIdx, 0, n, extractor.getSampleTime(), 0);
                            extractor.advance();
                        } else {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        }
                    }
                    int outIdx = codec.dequeueOutputBuffer(info, 12_000);
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat outFmt = codec.getOutputFormat();
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING);
                        }
                    } else if (outIdx >= 0) {
                        if (info.size > 1 && info.offset >= 0 && pcmEncoding == AudioFormat.ENCODING_PCM_16BIT) {
                            ByteBuffer outBuf = codec.getOutputBuffer(outIdx);
                            if (outBuf != null && info.offset + info.size <= outBuf.capacity()) {
                                outBuf.position(info.offset);
                                outBuf.limit(info.offset + info.size);
                                outBuf.order(ByteOrder.LITTLE_ENDIAN);
                                if (sampleBuf.length < info.size) sampleBuf = new byte[info.size];
                                outBuf.get(sampleBuf, 0, info.size);
                                for (int idx = 0; idx < info.size - 1; idx += 2) {
                                    short sv = (short) ((sampleBuf[idx] & 0xFF) | (sampleBuf[idx + 1] << 8));
                                    double norm = sv / 32768.0;
                                    sumSq += norm * norm;
                                    samples++;
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false);
                    }
                }
                if (pcmEncoding != AudioFormat.ENCODING_PCM_16BIT) return null;
                peaks[b] = samples > 0L ? (float) Math.sqrt(sumSq / samples) : 0.12f;
            }
            return peaks;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Throwable ignored) { }
                try { codec.release(); } catch (Throwable ignored) { }
            }
            try { extractor.release(); } catch (Throwable ignored) { }
        }
    }
}
