package com.rudra.radio;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Offline runtime audio intelligence & DSP controller for Detox Music & Live Radio.
 * Handles TV speaker EQ presets, PCM loudness leveling, DJ crossfade, radio health ranking,
 * dead-air failover, skip-aware shuffle history, smart auto-playlists, and radio song log.
 */
final class DetoxAudioSmartEngine {
    private static final String CONFIG = "config";
    private static final String RADIO_HEALTH = "detox_radio_health";
    private static final String MUSIC_HABITS = "detox_music_habits";
    private static final String RADIO_SONG_LOG = "detox_radio_song_log";

    static final String KEY_LEVELER = "audioSmartLeveler";
    static final String KEY_CROSSFADE = "audioSmartCrossfade";
    static final String KEY_PRESET = "audioSoundPreset";
    static final String KEY_RANKER = "audioSmartRanker";
    static final String KEY_SKIP_BRAIN = "audioSmartSkipBrain";
    static final String KEY_DEAD_AIR = "audioSmartDeadAir";
    static final String KEY_TIMESHIFT = "audioRadioTimeshift";
    static final String KEY_SMART_PLAYLIST = "audioSmartPlaylistMode";

    private static final Object LOG_LOCK = new Object();

    private static final Object DSP_LOCK = new Object();
    private static final ExecutorService DSP_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "DetoxAudioDSP");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicInteger desiredSessionId = new AtomicInteger(-1);
    private static final int MAX_PREF_TRACKED_KEYS = 300;
    private static int activeSessionId = -1;
    private static Equalizer equalizer;
    private static BassBoost bassBoost;
    private static LoudnessEnhancer loudness;

    private static SharedPreferences cfg(Context c) { return c.getSharedPreferences(CONFIG, Context.MODE_PRIVATE); }

    static boolean levelerEnabled(Context c) { return c != null && cfg(c).getBoolean(KEY_LEVELER, true); }
    static boolean crossfadeEnabled(Context c) { return c != null && cfg(c).getBoolean(KEY_CROSSFADE, true); }
    static boolean rankerEnabled(Context c) { return c != null && cfg(c).getBoolean(KEY_RANKER, true); }
    static boolean skipBrainEnabled(Context c) { return c != null && cfg(c).getBoolean(KEY_SKIP_BRAIN, true); }
    static boolean deadAirEnabled(Context c) { return c != null && cfg(c).getBoolean(KEY_DEAD_AIR, true); }
    static boolean timeshiftEnabled(Context c) { return c != null && cfg(c).getBoolean(KEY_TIMESHIFT, true); }
    static int smartPlaylistMode(Context c) {
        return c == null ? 0 : DetoxAudioSmartPolicy.normalizeSmartPlaylist(cfg(c).getInt(KEY_SMART_PLAYLIST, 0));
    }
    static void setSmartPlaylistMode(Context c, int mode) {
        if (c == null) return;
        cfg(c).edit().putInt(KEY_SMART_PLAYLIST, DetoxAudioSmartPolicy.normalizeSmartPlaylist(mode)).apply();
    }
    static int soundPreset(Context c) {
        return c == null ? 0 : DetoxAudioSmartPolicy.normalizePreset(cfg(c).getInt(KEY_PRESET, 0));
    }

    /** Safely attach Android AudioFX DSP to the current AudioTrack or MediaPlayer session. */
    static void attachSession(Context context, int sessionId) {
        if (context == null || sessionId <= 0) return;
        final int preset = soundPreset(context);
        desiredSessionId.set(sessionId);
        DSP_EXECUTOR.execute(() -> {
            synchronized (DSP_LOCK) {
                if (desiredSessionId.get() != sessionId) return;
                if (activeSessionId != sessionId) {
                    releaseDspLocked();
                    activeSessionId = sessionId;
                }
                applyPresetLocked(preset);
            }
        });
    }

    static void applyPresetNow(Context context) {
        if (context == null) return;
        final int preset = soundPreset(context);
        DSP_EXECUTOR.execute(() -> {
            synchronized (DSP_LOCK) {
                int target = desiredSessionId.get();
                if (target <= 0) {
                    releaseDspLocked();
                    activeSessionId = -1;
                    return;
                }
                if (activeSessionId != target) {
                    releaseDspLocked();
                    activeSessionId = target;
                }
                applyPresetLocked(preset);
            }
        });
    }

    interface DialogHook {
        void onDialogShown(AlertDialog dialog);
    }

    static void releaseSession(int sessionId) {
        if (sessionId <= 0) return;
        desiredSessionId.compareAndSet(sessionId, -1);
        DSP_EXECUTOR.execute(() -> {
            synchronized (DSP_LOCK) {
                if (sessionId == activeSessionId) {
                    releaseDspLocked();
                    activeSessionId = -1;
                }
            }
        });
    }

    private static void applyPresetLocked(int preset) {
        if (activeSessionId <= 0) return;
        boolean eqActive = preset != DetoxAudioSmartPolicy.PRESET_NORMAL;
        if (!eqActive) {
            releaseDspLocked();
            return;
        }
        if (equalizer == null) {
            try { equalizer = new Equalizer(0, activeSessionId); } catch (Throwable ignored) { equalizer = null; }
        }
        if (equalizer != null) {
            try {
                short bands = equalizer.getNumberOfBands();
                short[] range = equalizer.getBandLevelRange();
                short min = range != null && range.length >= 2 ? range[0] : -1500;
                short max = range != null && range.length >= 2 ? range[1] : 1500;
                for (short b = 0; b < bands; b++) {
                    float ratio = bands <= 1 ? 0.5f : b / (float) (bands - 1);
                    int level = DetoxAudioSmartPolicy.eqDeltaMb(preset, ratio);
                    short clamped = (short) Math.max(min, Math.min(max, level));
                    equalizer.setBandLevel(b, clamped);
                }
                equalizer.setEnabled(true);
            } catch (Throwable ignored) { }
        }
        short strength = DetoxAudioSmartPolicy.bassBoostStrength(preset);
        if (strength > 0) {
            if (bassBoost == null) {
                try { bassBoost = new BassBoost(0, activeSessionId); } catch (Throwable ignored) { bassBoost = null; }
            }
            if (bassBoost != null) {
                try {
                    if (bassBoost.getStrengthSupported()) bassBoost.setStrength(strength);
                    bassBoost.setEnabled(true);
                } catch (Throwable ignored) { }
            }
        } else if (bassBoost != null) {
            try { bassBoost.release(); } catch (Throwable ignored) { }
            bassBoost = null;
        }
        int gainMb = DetoxAudioSmartPolicy.loudnessGainMb(preset);
        if (gainMb > 0 && Build.VERSION.SDK_INT >= 19) {
            if (loudness == null) {
                try { loudness = new LoudnessEnhancer(activeSessionId); } catch (Throwable ignored) { loudness = null; }
            }
            if (loudness != null) {
                try {
                    loudness.setTargetGain(gainMb);
                    loudness.setEnabled(true);
                } catch (Throwable ignored) { }
            }
        } else if (loudness != null) {
            try { loudness.release(); } catch (Throwable ignored) { }
            loudness = null;
        }
    }

    private static void releaseDspLocked() {
        if (equalizer != null) { try { equalizer.release(); } catch (Throwable ignored) { } equalizer = null; }
        if (bassBoost != null) { try { bassBoost.release(); } catch (Throwable ignored) { } bassBoost = null; }
        if (loudness != null) { try { loudness.release(); } catch (Throwable ignored) { } loudness = null; }
    }

    /** Record successful live radio connect and its latency locally. */
    static void recordRadioSuccess(Context context, String url, long connectMs) {
        if (context == null || url == null || url.isEmpty()) return;
        String k = stationKey(url);
        SharedPreferences sp = context.getSharedPreferences(RADIO_HEALTH, Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = sp.edit();
        int ok = Math.min(999, sp.getInt("ok:" + k, 0) + 1);
        long prevAvg = sp.getLong("ms:" + k, 0L);
        long nextAvg = prevAvg <= 0L ? Math.max(1L, connectMs) : (prevAvg * 2L + Math.max(1L, connectMs)) / 3L;
        ed.putInt("ok:" + k, ok).putLong("ms:" + k, nextAvg);
        pruneRadioHealthIfOversized(sp, ed, k);
        ed.apply();
    }

    static void recordRadioFailure(Context context, String url) {
        if (context == null || url == null || url.isEmpty()) return;
        String k = stationKey(url);
        SharedPreferences sp = context.getSharedPreferences(RADIO_HEALTH, Context.MODE_PRIVATE);
        int fail = Math.min(999, sp.getInt("fail:" + k, 0) + 1);
        sp.edit().putInt("fail:" + k, fail).apply();
    }

    static int radioScore(Context context, String url) {
        if (context == null || url == null || url.isEmpty()) return 0;
        String k = stationKey(url);
        SharedPreferences sp = context.getSharedPreferences(RADIO_HEALTH, Context.MODE_PRIVATE);
        return DetoxAudioSmartPolicy.stationScore(
                sp.getInt("ok:" + k, 0),
                sp.getInt("fail:" + k, 0),
                sp.getLong("ms:" + k, 0L));
    }

    static void sortStationsByHealth(Context context, List<RadioDirectory.Station> stations) {
        if (context == null || stations == null || stations.size() < 2 || !rankerEnabled(context)) return;
        Collections.sort(stations, Comparator.comparingInt((RadioDirectory.Station s) -> radioScore(context, s.streamUrl)).reversed());
    }

    private static String stationKey(String url) {
        return Integer.toHexString(url.trim().toLowerCase(java.util.Locale.ROOT).hashCode());
    }

    /** Record early skip or completed listen for skip-aware shuffle. */
    static void recordTrackSkip(Context context, String trackKey, long positionMs) {
        if (context == null || trackKey == null || trackKey.isEmpty() || !skipBrainEnabled(context)) return;
        if (!DetoxAudioSmartPolicy.isEarlySkip(positionMs)) return;
        String k = stationKey(trackKey);
        SharedPreferences sp = context.getSharedPreferences(MUSIC_HABITS, Context.MODE_PRIVATE);
        sp.edit().putInt("sk:" + k, Math.min(999, sp.getInt("sk:" + k, 0) + 1)).apply();
    }

    static void recordTrackCompleted(Context context, String trackKey) {
        if (context == null || trackKey == null || trackKey.isEmpty() || !skipBrainEnabled(context)) return;
        String k = stationKey(trackKey);
        SharedPreferences sp = context.getSharedPreferences(MUSIC_HABITS, Context.MODE_PRIVATE);
        sp.edit().putInt("cp:" + k, Math.min(999, sp.getInt("cp:" + k, 0) + 1)).apply();
    }

    static boolean shouldAvoidTrack(Context context, String trackKey) {
        if (context == null || trackKey == null || trackKey.isEmpty() || !skipBrainEnabled(context)) return false;
        String k = stationKey(trackKey);
        SharedPreferences sp = context.getSharedPreferences(MUSIC_HABITS, Context.MODE_PRIVATE);
        return DetoxAudioSmartPolicy.shouldDeprioritizeSkip(sp.getInt("sk:" + k, 0), sp.getInt("cp:" + k, 0));
    }

    private static void pruneRadioHealthIfOversized(SharedPreferences sp, SharedPreferences.Editor ed, String keepKey) {
        Map<String, ?> all = sp.getAll();
        if (all.size() <= MAX_PREF_TRACKED_KEYS * 3) return;
        int removed = 0;
        for (String key : all.keySet()) {
            if (key.startsWith("ok:") || key.startsWith("fail:") || key.startsWith("ms:")) {
                String id = key.substring(key.indexOf(':') + 1);
                if (id.equals(keepKey)) continue;
                ed.remove(key);
                if (++removed >= 60) break;
            }
        }
    }

    private static void pruneMusicHabitsIfOversized(SharedPreferences sp, SharedPreferences.Editor ed, String keepKey) {
        Map<String, ?> all = sp.getAll();
        if (all.size() <= MAX_PREF_TRACKED_KEYS * 4) return;
        int removed = 0;
        for (String key : all.keySet()) {
            if (key.startsWith("pl:") || key.startsWith("lp:") || key.startsWith("sk:") || key.startsWith("cp:")) {
                String id = key.substring(key.indexOf(':') + 1);
                if (id.equals(keepKey)) continue;
                ed.remove(key);
                if (++removed >= 80) break;
            }
        }
    }

    /** Record local track start for Smart Auto-Playlists (Most Played / Recent / Gems). */
    static void recordTrackPlayed(Context context, String trackKey) {
        if (context == null || trackKey == null || trackKey.isEmpty()) return;
        String k = stationKey(trackKey);
        SharedPreferences sp = context.getSharedPreferences(MUSIC_HABITS, Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = sp.edit();
        int plays = Math.min(9999, sp.getInt("pl:" + k, 0) + 1);
        ed.putInt("pl:" + k, plays).putLong("lp:" + k, System.currentTimeMillis());
        pruneMusicHabitsIfOversized(sp, ed, k);
        ed.apply();
    }

    /**
     * Builds a filtered/sorted list of original indices into {@code refs} for the given smart mode.
     * Falls back cleanly to all tracks if a smart filter has no matching history yet.
     */
    static List<Integer> buildSmartOrder(Context context, List<GamingMusicPlayer.TrackRef> refs, int mode) {
        List<Integer> out = new ArrayList<>();
        if (refs == null || refs.isEmpty()) return out;
        int normalized = DetoxAudioSmartPolicy.normalizeSmartPlaylist(mode);
        if (context == null || normalized == DetoxAudioSmartPolicy.SMART_PLAYLIST_ALL) {
            for (int i = 0; i < refs.size(); i++) out.add(i);
            return out;
        }
        SharedPreferences sp = context.getSharedPreferences(MUSIC_HABITS, Context.MODE_PRIVATE);
        Map<String, ?> all = sp.getAll();
        final int[] plays = new int[refs.size()];
        final long[] last = new long[refs.size()];
        for (int i = 0; i < refs.size(); i++) {
            String k = stationKey(refs.get(i).key);
            Object plVal = all.get("pl:" + k);
            Object lpVal = all.get("lp:" + k);
            plays[i] = plVal instanceof Number ? ((Number) plVal).intValue() : 0;
            last[i] = lpVal instanceof Number ? ((Number) lpVal).longValue() : 0L;
        }
        long now = System.currentTimeMillis();
        if (normalized == DetoxAudioSmartPolicy.SMART_MOST_PLAYED) {
            for (int i = 0; i < refs.size(); i++) if (plays[i] > 0) out.add(i);
            Collections.sort(out, (a, b) -> DetoxAudioSmartPolicy.compareMostPlayed(plays[a], last[a], plays[b], last[b]));
        } else if (normalized == DetoxAudioSmartPolicy.SMART_RECENTLY_PLAYED) {
            for (int i = 0; i < refs.size(); i++) if (last[i] > 0L) out.add(i);
            Collections.sort(out, (a, b) -> Long.compare(last[b], last[a]));
        } else if (normalized == DetoxAudioSmartPolicy.SMART_FORGOTTEN_GEMS) {
            for (int i = 0; i < refs.size(); i++) {
                if (DetoxAudioSmartPolicy.isForgottenGem(plays[i], last[i], now)) out.add(i);
            }
            Collections.sort(out, (a, b) -> Long.compare(last[a], last[b]));
        }
        return out;
    }

    static final class SongLogEntry {
        final String title;
        final String station;
        final long timestampMs;
        SongLogEntry(String title, String station, long timestampMs) {
            this.title = title;
            this.station = station;
            this.timestampMs = timestampMs;
        }
    }

    /** Persist live ICY radio track title offline (deduplicated against the latest entry). */
    static void recordRadioSongLog(Context context, String songTitle, String stationName) {
        if (context == null || songTitle == null) return;
        String cleanTitle = songTitle.trim();
        String cleanStation = stationName == null ? "Live Radio" : stationName.trim();
        if (cleanStation.isEmpty()) cleanStation = "Live Radio";
        synchronized (LOG_LOCK) {
            SharedPreferences sp = context.getSharedPreferences(RADIO_SONG_LOG, Context.MODE_PRIVATE);
            String raw = sp.getString("entries", "[]");
            try {
                JSONArray arr = new JSONArray(raw);
                String lastTitle = arr.length() > 0 ? arr.getJSONObject(0).optString("t", "") : null;
                if (!DetoxAudioSmartPolicy.shouldLogRadioTitle(cleanTitle, lastTitle)) return;
                JSONArray next = new JSONArray();
                JSONObject item = new JSONObject();
                item.put("t", cleanTitle);
                item.put("s", cleanStation);
                item.put("at", System.currentTimeMillis());
                next.put(item);
                int limit = Math.min(arr.length(), DetoxAudioSmartPolicy.MAX_RADIO_SONG_LOG - 1);
                for (int i = 0; i < limit; i++) {
                    next.put(arr.getJSONObject(i));
                }
                sp.edit().putString("entries", next.toString()).apply();
            } catch (Exception ignored) { }
        }
    }

    static List<SongLogEntry> loadRadioSongLog(Context context) {
        List<SongLogEntry> out = new ArrayList<>();
        if (context == null) return out;
        synchronized (LOG_LOCK) {
            SharedPreferences sp = context.getSharedPreferences(RADIO_SONG_LOG, Context.MODE_PRIVATE);
            String raw = sp.getString("entries", "[]");
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    String t = o.optString("t", "").trim();
                    if (t.isEmpty()) continue;
                    out.add(new SongLogEntry(t, o.optString("s", "Live Radio"), o.optLong("at", 0L)));
                }
            } catch (Exception ignored) { }
        }
        return out;
    }

    static void clearRadioSongLog(Context context) {
        if (context == null) return;
        synchronized (LOG_LOCK) {
            context.getSharedPreferences(RADIO_SONG_LOG, Context.MODE_PRIVATE).edit().clear().apply();
        }
    }

    static AlertDialog showRadioSongLogDialog(final Activity activity) {
        return showRadioSongLogDialog(activity, true);
    }

    private static AlertDialog showRadioSongLogDialog(final Activity activity, boolean registerCompanion) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return null;
        List<SongLogEntry> entries = loadRadioSongLog(activity);
        if (entries.isEmpty()) {
            AlertDialog empty = DetoxDialogStyle.builder(activity)
                    .setTitle("Radio Song Log (Offline)")
                    .setMessage("No live radio song titles captured yet.\nPlay a radio station with live song metadata to build your offline log.")
                    .setPositiveButton("OK", null)
                    .create();
            empty.show();
            if (registerCompanion) CompanionInput.dialog(empty);
            return empty;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("dd MMM · HH:mm", Locale.ROOT);
        String[] labels = new String[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            SongLogEntry e = entries.get(i);
            String when = e.timestampMs > 0L ? fmt.format(new Date(e.timestampMs)) : "";
            labels[i] = e.title + "\n" + e.station + (when.isEmpty() ? "" : "  ·  " + when);
        }
        AlertDialog dialog = DetoxDialogStyle.builder(activity)
                .setTitle("Radio Song Log (" + entries.size() + ")")
                .setItems(labels, null)
                .setNeutralButton("Clear Log", (d, w) -> {
                    clearRadioSongLog(activity);
                    Toast.makeText(activity, "Radio song log cleared", Toast.LENGTH_SHORT).show();
                })
                .setPositiveButton("Done", null)
                .create();
        dialog.show();
        if (registerCompanion) CompanionInput.dialog(dialog);
        return dialog;
    }

    static void showSettingsDialog(final Activity activity, final Runnable onChanged) {
        showSettingsDialog(activity, onChanged, null);
    }

    static void showSettingsDialog(final Activity activity, final Runnable onChanged, final DialogHook dialogHook) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        final SharedPreferences prefs = cfg(activity);
        final float density = Math.max(1f, activity.getResources().getDisplayMetrics().density);
        final float sp = Math.max(1f, activity.getResources().getDisplayMetrics().scaledDensity);
        final boolean highContrast = prefs.getBoolean("highContrastFocus", false);

        final int[] presetHolder = {soundPreset(activity)};
        final boolean[] levelerHolder = {levelerEnabled(activity)};
        final boolean[] crossfadeHolder = {crossfadeEnabled(activity)};
        final boolean[] timeshiftHolder = {timeshiftEnabled(activity)};
        final boolean[] rankerHolder = {rankerEnabled(activity)};
        final boolean[] deadAirHolder = {deadAirEnabled(activity)};
        final boolean[] skipBrainHolder = {skipBrainEnabled(activity)};

        LinearLayout outer = new LinearLayout(activity);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(Math.round(24 * density), Math.round(20 * density),
                Math.round(24 * density), Math.round(18 * density));
        GradientDrawable cardBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xEE0D1524, 0xF2080E18});
        cardBg.setCornerRadius(20 * density);
        cardBg.setStroke(Math.max(1, Math.round(1 * density)), 0x44B8E4FF);
        outer.setBackground(cardBg);

        // Header
        TextView title = new TextView(activity);
        title.setText("Smart Audio & EQ");
        title.setTextColor(Color.WHITE);
        title.setSingleLine(true);
        MenuTypography.set(title, true, 20 * sp);
        outer.addView(title, new LinearLayout.LayoutParams(-1, -2));

        TextView subtitle = new TextView(activity);
        subtitle.setText("Offline DSP & radio tuning");
        subtitle.setTextColor(0x99C8DAEC);
        subtitle.setSingleLine(true);
        MenuTypography.set(subtitle, false, 12 * sp);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
        subLp.topMargin = Math.round(2 * density);
        subLp.bottomMargin = Math.round(14 * density);
        outer.addView(subtitle, subLp);

        final int sh = activity.getResources().getDisplayMetrics().heightPixels;
        final int maxScrollH = Math.max(Math.round(180 * density), sh - Math.round(200 * density));
        ScrollView scroll = new ScrollView(activity) {
            @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int mode = MeasureSpec.getMode(heightMeasureSpec);
                int size = MeasureSpec.getSize(heightMeasureSpec);
                int capped = (mode == MeasureSpec.UNSPECIFIED)
                        ? MeasureSpec.makeMeasureSpec(maxScrollH, MeasureSpec.AT_MOST)
                        : MeasureSpec.makeMeasureSpec(Math.min(size, maxScrollH), MeasureSpec.AT_MOST);
                super.onMeasure(widthMeasureSpec, capped);
            }
        };
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, -2);
        outer.addView(scroll, scrollLp);

        // Sound Preset pill row (in-place cycling, no reopen flash)
        final TextView presetBadge = makeAudioValuePill(activity,
                DetoxAudioSmartPolicy.PRESET_NAMES[presetHolder[0]] + "  ›", density, sp, 0xFF75E9FF);
        View presetRow = makeAudioRow(activity, "Sound Preset", presetBadge, density, sp, highContrast, () -> {
            presetHolder[0] = (presetHolder[0] + 1) % DetoxAudioSmartPolicy.PRESET_NAMES.length;
            prefs.edit().putInt(KEY_PRESET, presetHolder[0]).apply();
            applyPresetNow(activity);
            presetBadge.setText(DetoxAudioSmartPolicy.PRESET_NAMES[presetHolder[0]] + "  ›");
            if (onChanged != null) onChanged.run();
        });
        list.addView(presetRow, audioRowLp(density, 6));

        list.addView(makeAudioDivider(activity, density), audioDividerLp(density));

        // 6 clean toggle rows — NO redundant ": ON" / ": OFF" text
        final String[] toggleTitles = {
                "Smart Volume Leveler",
                "Smooth DJ Crossfade",
                "Radio Timeshift (Rewind)",
                "Radio Stability Ranker",
                "Radio Dead-Air Guard",
                "Skip-Aware Shuffle"
        };
        final String[] toggleKeys = {KEY_LEVELER, KEY_CROSSFADE, KEY_TIMESHIFT, KEY_RANKER, KEY_DEAD_AIR, KEY_SKIP_BRAIN};
        final boolean[][] toggleStates = {levelerHolder, crossfadeHolder, timeshiftHolder, rankerHolder, deadAirHolder, skipBrainHolder};
        for (int i = 0; i < toggleTitles.length; i++) {
            final int idx = i;
            final DetoxToggleSwitchDrawable toggleDrawable = new DetoxToggleSwitchDrawable(density, toggleStates[idx][0]);
            final ImageView toggleIcon = new ImageView(activity);
            toggleIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            toggleIcon.setImageDrawable(toggleDrawable);
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(
                    Math.round(44 * density), Math.round(24 * density));
            toggleIcon.setLayoutParams(iconLp);
            View row = makeAudioRow(activity, toggleTitles[idx], toggleIcon, density, sp, highContrast, () -> {
                toggleStates[idx][0] = !toggleStates[idx][0];
                prefs.edit().putBoolean(toggleKeys[idx], toggleStates[idx][0]).apply();
                toggleDrawable.setChecked(toggleStates[idx][0]);
                if (KEY_TIMESHIFT.equals(toggleKeys[idx])) {
                    Toast.makeText(activity, "Applies on next station connect", Toast.LENGTH_SHORT).show();
                }
            });
            list.addView(row, audioRowLp(density, 4));
        }

        list.addView(makeAudioDivider(activity, density), audioDividerLp(density));

        // Radio Song Log & Reset
        final TextView logBadge = makeAudioValuePill(activity,
                loadRadioSongLog(activity).size() + "  ›", density, sp, 0xFFBFDBFE);
        View logRow = makeAudioRow(activity, "Radio Song Log", logBadge, density, sp, highContrast, () -> {
            AlertDialog logDialog = showRadioSongLogDialog(activity, dialogHook == null);
            if (logDialog != null && dialogHook != null) dialogHook.onDialogShown(logDialog);
        });
        list.addView(logRow, audioRowLp(density, 4));

        View resetRow = makeAudioRow(activity, "Reset Audio Stats", null, density, sp, highContrast, () -> {
            activity.getSharedPreferences(RADIO_HEALTH, Context.MODE_PRIVATE).edit().clear().apply();
            activity.getSharedPreferences(MUSIC_HABITS, Context.MODE_PRIVATE).edit().clear().apply();
            clearRadioSongLog(activity);
            logBadge.setText("0  ›");
            Toast.makeText(activity, "Audio smart stats reset", Toast.LENGTH_SHORT).show();
            if (onChanged != null) onChanged.run();
        });
        list.addView(resetRow, audioRowLp(density, 2));

        // Footer Done pill
        final AlertDialog[] dialogRef = new AlertDialog[1];
        LinearLayout footer = new LinearLayout(activity);
        footer.setGravity(Gravity.END);
        LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(-1, -2);
        footerLp.topMargin = Math.round(14 * density);
        TextView doneBtn = new TextView(activity);
        doneBtn.setText("Done");
        doneBtn.setTextColor(Color.WHITE);
        doneBtn.setSingleLine(true);
        doneBtn.setGravity(Gravity.CENTER);
        doneBtn.setFocusable(true);
        doneBtn.setClickable(true);
        doneBtn.setPadding(Math.round(24 * density), Math.round(8 * density),
                Math.round(24 * density), Math.round(8 * density));
        MenuTypography.set(doneBtn, true, 13.5f * sp);
        final GradientDrawable doneNormalBg = audioPillButtonBg(false, density, highContrast);
        final GradientDrawable doneFocusedBg = audioPillButtonBg(true, density, highContrast);
        doneBtn.setBackground(doneNormalBg);
        doneBtn.setOnFocusChangeListener((v, focused) ->
                doneBtn.setBackground(focused ? doneFocusedBg : doneNormalBg));
        doneBtn.setOnClickListener(v -> {
            if (dialogRef[0] != null) dialogRef[0].dismiss();
        });
        footer.addView(doneBtn, new LinearLayout.LayoutParams(-2, -2));
        outer.addView(footer, footerLp);

        AlertDialog dialog = new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_NoActionBar)
                .setView(outer)
                .create();
        dialogRef[0] = dialog;
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            int sw = activity.getResources().getDisplayMetrics().widthPixels;
            window.setLayout(Math.min(Math.round(580 * density), sw - Math.round(80 * density)),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setDimAmount(0.55f);
            window.getDecorView().setPadding(0, Math.round(16 * density), 0, Math.round(16 * density));
        }
        presetRow.requestFocus();
        if (dialogHook != null) dialogHook.onDialogShown(dialog);
    }

    private static View makeAudioRow(Activity activity, String labelText, View trailing,
                                     float density, float sp, boolean highContrast, Runnable onClick) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setFocusable(true);
        row.setClickable(true);
        row.setMinimumHeight(Math.round(40 * density));
        row.setPadding(Math.round(14 * density), Math.round(6 * density),
                Math.round(14 * density), Math.round(6 * density));
        final GradientDrawable normalBg = audioRowBg(false, density, highContrast);
        final GradientDrawable focusedBg = audioRowBg(true, density, highContrast);
        row.setBackground(normalBg);

        TextView label = new TextView(activity);
        label.setText(labelText);
        label.setTextColor(0xFFEAF2FA);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        MenuTypography.set(label, false, 14 * sp);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(0, -2, 1f);
        labelLp.rightMargin = Math.round(12 * density);
        row.addView(label, labelLp);

        if (trailing != null) row.addView(trailing);

        row.setOnFocusChangeListener((v, focused) -> {
            row.setBackground(focused ? focusedBg : normalBg);
            label.setTextColor(focused ? Color.WHITE : 0xFFEAF2FA);
        });
        row.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });
        DetoxPointerFocus.install(row);
        return row;
    }

    private static TextView makeAudioValuePill(Activity activity, String text, float density, float sp, int textColor) {
        TextView pill = new TextView(activity);
        pill.setText(text);
        pill.setTextColor(textColor);
        pill.setSingleLine(true);
        pill.setPadding(Math.round(11 * density), Math.round(3 * density),
                Math.round(11 * density), Math.round(3 * density));
        MenuTypography.set(pill, true, 12 * sp);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(999 * density);
        bg.setColor(0x2275E9FF);
        bg.setStroke(Math.max(1, Math.round(1 * density)), 0x5575E9FF);
        pill.setBackground(bg);
        return pill;
    }

    private static GradientDrawable audioRowBg(boolean focused, float density, boolean highContrast) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(12 * density);
        if (focused) {
            bg.setColor(highContrast ? 0x4DFFFFFF : 0x2E75E9FF);
            bg.setStroke(Math.max(1, Math.round((highContrast ? 2 : 1.5f) * density)),
                    highContrast ? Color.WHITE : 0xD075E9FF);
        } else {
            bg.setColor(0x14FFFFFF);
            bg.setStroke(Math.max(1, Math.round(1 * density)), 0x1AFFFFFF);
        }
        return bg;
    }

    private static GradientDrawable audioPillButtonBg(boolean focused, float density, boolean highContrast) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(999 * density);
        if (focused) {
            bg.setColor(highContrast ? 0x55FFFFFF : 0xCC0EA5E9);
            bg.setStroke(Math.max(1, Math.round((highContrast ? 2 : 1.5f) * density)), Color.WHITE);
        } else {
            bg.setColor(0x24FFFFFF);
            bg.setStroke(Math.max(1, Math.round(1 * density)), 0x44FFFFFF);
        }
        return bg;
    }

    private static View makeAudioDivider(Activity activity, float density) {
        View v = new View(activity);
        v.setBackgroundColor(0x22FFFFFF);
        return v;
    }

    private static LinearLayout.LayoutParams audioRowLp(float density, int bottomDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = Math.round(bottomDp * density);
        return lp;
    }

    private static LinearLayout.LayoutParams audioDividerLp(float density) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, Math.round(1 * density)));
        lp.topMargin = Math.round(6 * density);
        lp.bottomMargin = Math.round(8 * density);
        return lp;
    }

    private DetoxAudioSmartEngine() {}
}
