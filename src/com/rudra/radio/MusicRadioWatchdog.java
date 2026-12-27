package com.rudra.radio;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * Lightweight, 100% offline health watchdog for Rudra's Music & Live Radio player.
 * Tracks tune reliability, buffering stalls, error loops, audio focus losses,
 * auto-recoveries, and volume slider level sync without any background threads.
 * Uses isolated "audio_watchdog" prefs so launcher backup/restore never corrupts metrics.
 */
final class MusicRadioWatchdog {
    private static final String PREFS = "audio_watchdog";
    private static final String KEY_TUNE_ATTEMPTS = "radioTuneAttempts";
    private static final String KEY_TUNE_SUCCESS = "radioTuneSuccess";
    private static final String KEY_RADIO_ERRORS = "radioErrors";
    private static final String KEY_RADIO_STALLS = "radioStalls";
    private static final String KEY_AUTO_RECOVERIES = "autoRecoveries";
    private static final String KEY_MUSIC_ERRORS = "musicPlayErrors";
    private static final String KEY_FOCUS_LOSSES = "audioFocusLosses";
    private static final String KEY_VOL_DESYNC_FIXES = "volumeDesyncFixes";
    private static final String KEY_LAST_CONNECT_MS = "lastConnectMs";
    private static final String KEY_LAST_ERROR = "lastError";
    private static final String KEY_LAST_RECOVERY = "lastRecovery";

    private static final long THRASH_WINDOW_MS = 15_000L;
    private static final int THRASH_MAX_FAILURES = 8;
    private static final long THRASH_COOLDOWN_MS = 20_000L;
    private static final long STALL_THRESHOLD_MS = 12_000L;

    private static final Object LOCK = new Object();
    private static long failWindowStartMs;
    private static int failWindowCount;
    private static long throttledUntilMs;
    private static long bufferingStartedMs;
    private static String lastStatus = "HEALTHY";

    private MusicRadioWatchdog() {}

    private static boolean isUnlocked(Context context) {
        if (context == null) return false;
        if (Build.VERSION.SDK_INT < 24) return true;
        try {
            UserManager users = (UserManager) context.getSystemService(Context.USER_SERVICE);
            return users == null || users.isUserUnlocked();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static void bump(Context context, String key) {
        if (!isUnlocked(context)) return;
        try {
            SharedPreferences p = prefs(context);
            p.edit().putInt(key, p.getInt(key, 0) + 1).apply();
        } catch (RuntimeException ignored) {}
    }

    static void recordRadioTuneAttempt(Context context) {
        synchronized (LOCK) {
            lastStatus = "TUNING";
            bufferingStartedMs = 0L;
        }
        bump(context, KEY_TUNE_ATTEMPTS);
    }

    static void recordRadioSuccess(Context context, long connectMs) {
        synchronized (LOCK) {
            failWindowStartMs = 0L;
            failWindowCount = 0;
            throttledUntilMs = 0L;
            bufferingStartedMs = 0L;
            lastStatus = "HEALTHY";
        }
        if (!isUnlocked(context)) return;
        try {
            SharedPreferences p = prefs(context);
            SharedPreferences.Editor ed = p.edit()
                    .putInt(KEY_TUNE_SUCCESS, p.getInt(KEY_TUNE_SUCCESS, 0) + 1);
            if (connectMs > 0L) ed.putLong(KEY_LAST_CONNECT_MS, connectMs);
            ed.apply();
        } catch (RuntimeException ignored) {}
    }

    static void recordRadioBufferingStart() {
        synchronized (LOCK) {
            if (bufferingStartedMs == 0L) bufferingStartedMs = SystemClock.elapsedRealtime();
            lastStatus = "BUFFERING";
        }
    }

    static void recordRadioBufferingEnd(Context context) {
        boolean wasStall = false;
        synchronized (LOCK) {
            if (bufferingStartedMs > 0L && SystemClock.elapsedRealtime() - bufferingStartedMs >= STALL_THRESHOLD_MS) {
                wasStall = true;
            }
            bufferingStartedMs = 0L;
            lastStatus = "HEALTHY";
        }
        if (wasStall) bump(context, KEY_RADIO_STALLS);
    }

    /** Returns true if failover should pause briefly to prevent an infinite reconnect storm. */
    static boolean shouldThrottleFailover() {
        synchronized (LOCK) {
            return SystemClock.elapsedRealtime() < throttledUntilMs;
        }
    }

    static void recordRadioError(Context context, String message) {
        long now = SystemClock.elapsedRealtime();
        boolean triggeredThrottle = false;
        synchronized (LOCK) {
            if (failWindowStartMs == 0L || now - failWindowStartMs > THRASH_WINDOW_MS) {
                failWindowStartMs = now;
                failWindowCount = 1;
            } else {
                failWindowCount++;
            }
            if (failWindowCount >= THRASH_MAX_FAILURES) {
                throttledUntilMs = now + THRASH_COOLDOWN_MS;
                triggeredThrottle = true;
                lastStatus = "THROTTLED";
            } else {
                lastStatus = "DEGRADED";
            }
            bufferingStartedMs = 0L;
        }
        if (!isUnlocked(context)) return;
        try {
            SharedPreferences p = prefs(context);
            String clean = message == null || message.trim().isEmpty() ? "Stream error" : message.trim();
            SharedPreferences.Editor ed = p.edit()
                    .putInt(KEY_RADIO_ERRORS, p.getInt(KEY_RADIO_ERRORS, 0) + 1)
                    .putString(KEY_LAST_ERROR, clean);
            if (triggeredThrottle) {
                ed.putString(KEY_LAST_RECOVERY, "Paused failover 20s after rapid failures");
            }
            ed.apply();
        } catch (RuntimeException ignored) {}
    }

    static void recordAutoRecovery(Context context, String action) {
        synchronized (LOCK) {
            lastStatus = "RECOVERING";
        }
        if (!isUnlocked(context)) return;
        try {
            SharedPreferences p = prefs(context);
            p.edit()
                    .putInt(KEY_AUTO_RECOVERIES, p.getInt(KEY_AUTO_RECOVERIES, 0) + 1)
                    .putString(KEY_LAST_RECOVERY, action == null ? "Auto-failover" : action)
                    .apply();
        } catch (RuntimeException ignored) {}
    }

    static void recordMusicError(Context context, String message) {
        synchronized (LOCK) {
            lastStatus = "DEGRADED";
        }
        if (!isUnlocked(context)) return;
        try {
            SharedPreferences p = prefs(context);
            p.edit()
                    .putInt(KEY_MUSIC_ERRORS, p.getInt(KEY_MUSIC_ERRORS, 0) + 1)
                    .putString(KEY_LAST_ERROR, message == null ? "Playback error" : message)
                    .apply();
        } catch (RuntimeException ignored) {}
    }

    static void recordAudioFocusLoss(Context context) {
        bump(context, KEY_FOCUS_LOSSES);
    }

    /**
     * Guards custom SeekBar drawables from staying visually empty after ProgressDrawable replacement
     * or missed level updates. Safe to call on UI thread from refresh ticks (zero allocations).
     */
    static void ensureSeekBarLevelSynced(Context context, SeekBar bar, int expectedVolume) {
        if (bar == null) return;
        int max = bar.getMax();
        if (max <= 0) return;
        int clamped = Math.max(0, Math.min(max, expectedVolume));
        boolean fixed = false;
        if (bar.getProgress() != clamped) {
            bar.setProgress(clamped);
            fixed = true;
        }
        Drawable d = bar.getProgressDrawable();
        if (d != null) {
            int expectedLevel = Math.round(clamped * 10000f / max);
            if (Math.abs(d.getLevel() - expectedLevel) > 10) {
                d.setLevel(expectedLevel);
                fixed = true;
            }
        }
        if (fixed && context != null) bump(context, KEY_VOL_DESYNC_FIXES);
    }

    static String healthBadge() {
        synchronized (LOCK) {
            if (SystemClock.elapsedRealtime() < throttledUntilMs) return "THROTTLED";
            return lastStatus;
        }
    }

    static String statusSummary(Context context) {
        if (!isUnlocked(context)) return "Health: " + healthBadge();
        try {
            SharedPreferences p = prefs(context);
            int attempts = p.getInt(KEY_TUNE_ATTEMPTS, 0);
            int ok = p.getInt(KEY_TUNE_SUCCESS, 0);
            int errs = p.getInt(KEY_RADIO_ERRORS, 0);
            int stalls = p.getInt(KEY_RADIO_STALLS, 0);
            int recs = p.getInt(KEY_AUTO_RECOVERIES, 0);
            long ms = p.getLong(KEY_LAST_CONNECT_MS, 0L);
            String rate = attempts > 0 ? (Math.round(ok * 100f / attempts) + "%") : "—";
            return String.format(Locale.US,
                    "Status: %s · Radio OK: %s (%d/%d) · Last tune: %s · Errors: %d · Stalls: %d · Recoveries: %d",
                    healthBadge(), rate, ok, attempts, ms > 0 ? (ms + "ms") : "—", errs, stalls, recs);
        } catch (RuntimeException ignored) {
            return "Health: " + healthBadge();
        }
    }

    static void reset(Context context) {
        synchronized (LOCK) {
            failWindowStartMs = 0L;
            failWindowCount = 0;
            throttledUntilMs = 0L;
            bufferingStartedMs = 0L;
            lastStatus = "HEALTHY";
        }
        if (!isUnlocked(context)) return;
        try {
            prefs(context).edit().clear().apply();
        } catch (RuntimeException ignored) {}
    }

    /** Offline Rudra glass diagnostics card for Music & Live Radio runtime health. */
    static AlertDialog showDiagnosticsDialog(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return null;
        float d = activity.getResources().getDisplayMetrics().density;
        int pad = Math.round(18 * d);
        SharedPreferences p = prefs(activity);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(pad, pad, pad, Math.round(10 * d));

        String badge = healthBadge();
        int badgeColor = "HEALTHY".equals(badge) ? 0xFF48F0C8
                : ("RECOVERING".equals(badge) || "BUFFERING".equals(badge) || "TUNING".equals(badge)) ? 0xFF38BDF8
                : 0xFFFB7185;

        TextView statusTv = new TextView(activity);
        statusTv.setText("● " + badge);
        statusTv.setTextColor(badgeColor);
        statusTv.setTextSize(13f);
        statusTv.setPadding(Math.round(12 * d), Math.round(6 * d), Math.round(12 * d), Math.round(6 * d));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor((badgeColor & 0x00FFFFFF) | 0x22000000);
        pillBg.setCornerRadius(999f);
        pillBg.setStroke(Math.max(1, Math.round(d)), (badgeColor & 0x00FFFFFF) | 0x88000000);
        statusTv.setBackground(pillBg);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-2, -2);
        stLp.bottomMargin = Math.round(12 * d);
        body.addView(statusTv, stLp);

        int attempts = p.getInt(KEY_TUNE_ATTEMPTS, 0);
        int ok = p.getInt(KEY_TUNE_SUCCESS, 0);
        long connectMs = p.getLong(KEY_LAST_CONNECT_MS, 0L);
        String[][] rows = {
                {"Radio tune success", attempts > 0 ? (ok + " / " + attempts + " (" + Math.round(ok * 100f / attempts) + "%)") : "No tunes yet"},
                {"Last tune latency", connectMs > 0 ? connectMs + " ms" : "—"},
                {"Radio errors", String.valueOf(p.getInt(KEY_RADIO_ERRORS, 0))},
                {"Buffering stalls (≥12s)", String.valueOf(p.getInt(KEY_RADIO_STALLS, 0))},
                {"Auto-recoveries", String.valueOf(p.getInt(KEY_AUTO_RECOVERIES, 0))},
                {"Music errors", String.valueOf(p.getInt(KEY_MUSIC_ERRORS, 0))},
                {"Audio focus drops", String.valueOf(p.getInt(KEY_FOCUS_LOSSES, 0))},
                {"Volume sync fixes", String.valueOf(p.getInt(KEY_VOL_DESYNC_FIXES, 0))},
                {"Last error", p.getString(KEY_LAST_ERROR, "None")},
                {"Last recovery", p.getString(KEY_LAST_RECOVERY, "None")}
        };
        for (String[] row : rows) {
            LinearLayout line = new LinearLayout(activity);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(0, Math.round(5 * d), 0, Math.round(5 * d));
            TextView k = new TextView(activity);
            k.setText(row[0]);
            k.setTextColor(0xB8CFE2F2);
            k.setTextSize(13f);
            TextView v = new TextView(activity);
            v.setText(row[1]);
            v.setTextColor(Color.WHITE);
            v.setTextSize(13f);
            v.setGravity(Gravity.END);
            v.setMaxLines(2);
            line.addView(k, new LinearLayout.LayoutParams(0, -2, 1f));
            line.addView(v, new LinearLayout.LayoutParams(-2, -2));
            body.addView(line);
        }
        scroll.addView(body);

        AlertDialog dlog = DetoxDialogStyle.builder(activity)
                .setTitle("Audio & Radio Watchdog")
                .setView(scroll)
                .setPositiveButton("Close", null)
                .setNeutralButton("Reset Stats", (dlg, which) -> {
                    reset(activity);
                    Toast.makeText(activity, "Audio watchdog stats reset", Toast.LENGTH_SHORT).show();
                })
                .create();
        dlog.show();
        return dlog;
    }
}
