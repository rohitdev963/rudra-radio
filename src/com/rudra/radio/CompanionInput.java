package com.rudra.radio;

import android.app.Dialog;
import android.view.KeyEvent;

/** Minimal standalone shim — Rudra Radio does not include the Phone Companion server. */
final class CompanionInput {
    static void dialog(Dialog dialog) {}
    static void clearDialog(Dialog dialog) {}
    static boolean isActive() { return false; }
    static boolean dispatch(KeyEvent event) { return false; }
    private CompanionInput() {}
}
