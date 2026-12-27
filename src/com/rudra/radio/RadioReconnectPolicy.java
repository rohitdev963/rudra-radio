package com.rudra.radio;

/** Small bounded backoff for temporary live-radio stream failures. */
final class RadioReconnectPolicy {
    static final long STABLE_PLAY_RESET_MS = 60_000L;
    private RadioReconnectPolicy() { }

    static int delayMillisForAttempt(int attempt) {
        switch (attempt) {
            case 1: return 1_000;
            case 2: return 3_000;
            case 3: return 8_000;
            default: return -1;
        }
    }
}
