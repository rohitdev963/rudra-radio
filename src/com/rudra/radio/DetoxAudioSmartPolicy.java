package com.rudra.radio;

/**
 * Pure, zero-Android DSP and audio-intelligence policies for Detox Music & Live Radio.
 * 100% offline, deterministic, and allocation-free on hot PCM loops.
 */
final class DetoxAudioSmartPolicy {
    static final int PRESET_NORMAL = 0;
    static final int PRESET_WARM_BASS = 1;
    static final int PRESET_CLEAR_RADIO = 2;
    static final int PRESET_NIGHT_SOFT = 3;
    static final String[] PRESET_NAMES = {"Normal", "Warm Bass", "Clear Radio", "Night Soft"};

    static final float TARGET_RMS = 0.16f;
    static final float MIN_GAIN = 0.55f;
    static final float MAX_GAIN = 1.85f;
    static final long FADE_IN_MS = 600L;
    static final long FADE_OUT_MS = 2500L;
    static final long EARLY_SKIP_MS = 10_000L;
    static final long DEAD_AIR_MS = 10_000L;
    static final long FOCUS_RAMP_MS = 1200L;

    static int normalizePreset(int preset) {
        return Math.max(PRESET_NORMAL, Math.min(PRESET_NIGHT_SOFT, preset));
    }

    /** BassBoost strength [0..1000] per TV speaker preset. */
    static short bassBoostStrength(int preset) {
        switch (normalizePreset(preset)) {
            case PRESET_WARM_BASS: return 650;
            case PRESET_CLEAR_RADIO: return 120;
            case PRESET_NIGHT_SOFT: return 0;
            default: return 0;
        }
    }

    /** LoudnessEnhancer target gain (millibels) per TV speaker preset. */
    static int loudnessGainMb(int preset) {
        switch (normalizePreset(preset)) {
            case PRESET_WARM_BASS: return 220;
            case PRESET_CLEAR_RADIO: return 360;
            case PRESET_NIGHT_SOFT: return 0;
            default: return 0;
        }
    }

    /** 3-zone EQ curve (low / mid / high) in millibels relative to flat. */
    static int eqDeltaMb(int preset, float bandRatio) {
        float t = Math.max(0f, Math.min(1f, bandRatio));
        switch (normalizePreset(preset)) {
            case PRESET_WARM_BASS:
                return t < 0.35f ? 320 : t < 0.7f ? 40 : 120;
            case PRESET_CLEAR_RADIO:
                return t < 0.3f ? -180 : t < 0.75f ? 340 : 160;
            case PRESET_NIGHT_SOFT:
                return t < 0.35f ? -420 : t < 0.7f ? 140 : -180;
            default:
                return 0;
        }
    }

    /** Smooth asymmetric RMS loudness leveler step (zero allocations). */
    static float nextLevelerGain(float rms, float currentGain) {
        if (rms <= 0.015f || !Float.isFinite(rms)) return currentGain;
        float desired = TARGET_RMS / rms;
        if (desired < MIN_GAIN) desired = MIN_GAIN;
        if (desired > MAX_GAIN) desired = MAX_GAIN;
        // Fast attack on loud spikes, smooth slow lift on quiet passages.
        float alpha = desired < currentGain ? 0.22f : 0.045f;
        return currentGain + (desired - currentGain) * alpha;
    }

    /** Smooth DJ fade-in / fade-out envelope for track transitions. */
    static float transitionGain(long positionMs, long durationMs, boolean enabled) {
        if (!enabled) return 1f;
        float in = positionMs < FADE_IN_MS
                ? Math.max(0.05f, positionMs / (float) FADE_IN_MS) : 1f;
        float out = (durationMs > FADE_OUT_MS + FADE_IN_MS && positionMs >= durationMs - FADE_OUT_MS)
                ? Math.max(0.05f, (durationMs - positionMs) / (float) FADE_OUT_MS) : 1f;
        return Math.min(in, out);
    }

    /** Smooth ramp-in gain after transient audio focus interruption. */
    static float focusRampGain(long elapsedMs, long durationMs) {
        if (durationMs <= 0L || elapsedMs >= durationMs) return 1f;
        float t = Math.max(0f, elapsedMs / (float) durationMs);
        return 0.15f + 0.85f * t * (2f - t); // ease-out
    }

    /** Higher score = faster, more reliable radio station. */
    static int stationScore(int okCount, int failCount, long avgConnectMs) {
        int score = okCount * 4 - failCount * 7;
        if (avgConnectMs > 0L) {
            if (avgConnectMs <= 1200L) score += 6;
            else if (avgConnectMs <= 3000L) score += 2;
            else if (avgConnectMs >= 6000L) score -= 4;
        }
        return score;
    }

    static boolean isEarlySkip(long positionMs) {
        return positionMs >= 0L && positionMs < EARLY_SKIP_MS;
    }

    static boolean shouldDeprioritizeSkip(int earlySkips, int completions) {
        return earlySkips >= 2 && earlySkips > completions;
    }

    static boolean isDeadAirTimeout(long silentMs) {
        return silentMs >= DEAD_AIR_MS;
    }

    // ---- #3 Live Radio Timeshift Ring-Buffer Policy ----
    static final int TIMESHIFT_MAX_BYTES = 12 * 1024 * 1024; // 12 MB rolling cap
    static final int TIMESHIFT_STEP_SEC = 15;
    static final long MIN_BYTES_PER_SEC = 4_000L;   // ~32 kbps
    static final long MAX_BYTES_PER_SEC = 64_000L;  // ~512 kbps
    static final long DEFAULT_BYTES_PER_SEC = 16_000L; // ~128 kbps

    static long estimateBytesPerSecond(long totalBytes, long elapsedMs, int hintBitrateKbps) {
        if (totalBytes > 32_768L && elapsedMs >= 2_000L) {
            long measured = (totalBytes * 1000L) / elapsedMs;
            if (measured >= MIN_BYTES_PER_SEC && measured <= MAX_BYTES_PER_SEC) return measured;
        }
        if (hintBitrateKbps >= 24 && hintBitrateKbps <= 512) {
            return (hintBitrateKbps * 1000L) / 8L;
        }
        return DEFAULT_BYTES_PER_SEC;
    }

    static long timeshiftSeekByteOffset(long totalWritten, long windowBytes, long currentOffset,
                                        int deltaSec, long bytesPerSec) {
        long safeBps = Math.max(MIN_BYTES_PER_SEC, Math.min(MAX_BYTES_PER_SEC, bytesPerSec));
        long safeWindow = Math.max(0L, Math.min(windowBytes, totalWritten));
        long minOffset = Math.max(0L, totalWritten - safeWindow);
        long clampedCurrent = Math.max(minOffset, Math.min(totalWritten, currentOffset));
        long target = clampedCurrent + (long) deltaSec * safeBps;
        // Keep a tiny 1-second safety margin at live edge when seeking forward, otherwise snap to live.
        if (target >= totalWritten - safeBps) return totalWritten;
        if (target < minOffset) return minOffset;
        return target;
    }

    static int timeshiftLagSeconds(long totalWritten, long currentOffset, long bytesPerSec) {
        long safeBps = Math.max(MIN_BYTES_PER_SEC, bytesPerSec);
        long lagBytes = Math.max(0L, totalWritten - currentOffset);
        return (int) (lagBytes / safeBps);
    }

    static int timeshiftBufferSeconds(long bufferedBytes, long bytesPerSec) {
        long safeBps = Math.max(MIN_BYTES_PER_SEC, bytesPerSec);
        return (int) (Math.max(0L, bufferedBytes) / safeBps);
    }

    /** Finds a likely MPEG audio / ADTS AAC frame sync offset within [start, start + len). */
    static int findMpegSyncOffset(byte[] buf, int start, int len) {
        if (buf == null || len < 2) return start;
        int end = Math.min(buf.length - 1, start + len - 1);
        int from = Math.max(0, start);
        for (int i = from; i < end; i++) {
            if ((buf[i] & 0xFF) == 0xFF && (buf[i + 1] & 0xE0) == 0xE0) {
                return i;
            }
        }
        return from;
    }

    static String formatLagLabel(int lagSec) {
        if (lagSec <= 2) return "● LIVE";
        int m = lagSec / 60;
        int s = lagSec % 60;
        return "-" + m + ":" + (s < 10 ? "0" : "") + s;
    }

    // ---- #6 Smart Auto-Playlists & Radio Song Log Policy ----
    static final int SMART_PLAYLIST_ALL = 0;
    static final int SMART_MOST_PLAYED = 1;
    static final int SMART_RECENTLY_PLAYED = 2;
    static final int SMART_FORGOTTEN_GEMS = 3;
    static final String[] SMART_PLAYLIST_LABELS = {"All", "Most", "Recent", "Gems"};
    static final long GEM_MIN_AGE_MS = 3L * 24L * 60L * 60L * 1000L; // 3 days
    static final int MAX_RADIO_SONG_LOG = 40;

    static int normalizeSmartPlaylist(int mode) {
        return Math.max(SMART_PLAYLIST_ALL, Math.min(SMART_FORGOTTEN_GEMS, mode));
    }

    static int compareMostPlayed(int playsA, long lastA, int playsB, long lastB) {
        int c = Integer.compare(playsB, playsA);
        return c != 0 ? c : Long.compare(lastB, lastA);
    }

    static boolean isForgottenGem(int plays, long lastPlayedMs, long nowMs) {
        if (plays <= 0 || lastPlayedMs <= 0L) return true;
        return (nowMs - lastPlayedMs) >= GEM_MIN_AGE_MS;
    }

    static boolean shouldLogRadioTitle(String nextTitle, String lastTitle) {
        if (nextTitle == null) return false;
        String clean = nextTitle.trim();
        if (clean.length() < 3) return false;
        if (lastTitle != null && clean.equalsIgnoreCase(lastTitle.trim())) return false;
        return true;
    }

    // ---- #7 Amplitude Waveform Seekbar Policy ----
    static final int WAVEFORM_BARS = 48;

    /** Normalizes raw peak amplitudes into [0.14..1.0] for balanced TV waveform rendering. */
    static float[] normalizeWaveform(float[] peaks) {
        if (peaks == null || peaks.length == 0) return new float[0];
        float max = 0f;
        for (float p : peaks) {
            if (Float.isFinite(p) && p > max) max = p;
        }
        float[] out = new float[peaks.length];
        if (max <= 0.0001f) {
            for (int i = 0; i < out.length; i++) out[i] = 0.22f;
            return out;
        }
        for (int i = 0; i < out.length; i++) {
            float v = Float.isFinite(peaks[i]) ? Math.max(0f, peaks[i] / max) : 0f;
            out[i] = 0.14f + 0.86f * (float) Math.sqrt(v);
        }
        return out;
    }

    /** Deterministic placeholder waveform while a local track's real peaks scan offline. */
    static float[] fallbackWaveform(int seed, int bars) {
        int count = Math.max(8, bars);
        float[] out = new float[count];
        float phase = (seed & 0xFF) * 0.19f;
        for (int i = 0; i < count; i++) {
            float u = i / (float) Math.max(1, count - 1);
            float env = 0.45f + 0.55f * (float) Math.sin(u * Math.PI);
            float wave = 0.55f + 0.45f * (float) Math.abs(Math.sin(u * 13.5f + phase) * Math.cos(u * 5.2f - phase));
            out[i] = Math.max(0.16f, Math.min(0.95f, env * wave));
        }
        return out;
    }

    private DetoxAudioSmartPolicy() {}
}
