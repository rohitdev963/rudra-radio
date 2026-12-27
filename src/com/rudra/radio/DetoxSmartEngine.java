package com.rudra.radio;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;

/** Lightweight standalone device-RAM helper for Rudra Radio. */
final class DetoxSmartEngine {
    private static volatile Boolean cachedLowRam;

    static boolean isLowRamDevice(Context context) {
        Boolean cached = cachedLowRam;
        if (cached != null) return cached;
        boolean low = false;
        try {
            ActivityManager am = context == null ? null
                    : (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                if (Build.VERSION.SDK_INT >= 19 && am.isLowRamDevice()) {
                    low = true;
                } else {
                    ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                    am.getMemoryInfo(mi);
                    // TVs with <= 1.6 GB total RAM or < 220 MB currently available run in calm low-RAM mode.
                    low = (Build.VERSION.SDK_INT >= 16 && mi.totalMem > 0L && mi.totalMem <= 1700L * 1024L * 1024L);
                }
            }
        } catch (RuntimeException ignored) {}
        cachedLowRam = low;
        return low;
    }

    static boolean shouldAutoReduceMotion(Context context) {
        return isLowRamDevice(context);
    }

    static long availableRamMb(Context context) {
        try {
            ActivityManager am = context == null ? null
                    : (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return -1L;
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.availMem / (1024L * 1024L);
        } catch (RuntimeException ignored) {
            return -1L;
        }
    }

    static boolean isNetworkOnline(Context context) {
        try {
            android.net.ConnectivityManager cm = context == null ? null
                    : (android.net.ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            if (Build.VERSION.SDK_INT >= 23) {
                android.net.Network net = cm.getActiveNetwork();
                if (net == null) return false;
                android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                return caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
            }
            @SuppressWarnings("deprecation")
            android.net.NetworkInfo info = cm.getActiveNetworkInfo();
            return info != null && info.isConnected();
        } catch (RuntimeException ignored) {
            return true;
        }
    }

    private DetoxSmartEngine() {}
}
