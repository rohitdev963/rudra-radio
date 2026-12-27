package com.rudra.radio;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Standalone entry Activity for Rudra Radio & Hi-Fi (Android TV + phone/tablet).
 * Launches directly into HomeMusicPlayerPanel with a sleek obsidian landing screen
 * and Screen-Off audio listening mode.
 */
public final class RadioMainActivity extends Activity {
    private GamingMusicPlayer music;
    private HomeMusicPlayerPanel panel;
    private Dialog screenOffDialog;
    private boolean resumed;
    private boolean panelAutoOpened;
    private TextView statusLine;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window w = getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0xFF060A12));
            w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        // Enable lean defaults on first run so Radio & Music work out of the box.
        SharedPreferences prefs = getSharedPreferences("config", 0);
        if (!prefs.getBoolean("rudraRadioSeeded", false)) {
            prefs.edit()
                    .putBoolean("rudraRadioSeeded", true)
                    .putBoolean("gamingMusicEnabled", true)
                    .putString("font", "jakarta")
                    .putInt("fontScalePercent", 100)
                    .putInt("fontColor", Color.WHITE)
                    .apply();
        }
        music = GamingMusicPlayer.shared(this);
        music.setStateListener(this::updateLandingStatus);
        panel = new HomeMusicPlayerPanel(this, music, this::updateLandingStatus);
        setContentView(buildLandingView());
        updateLandingStatus();
    }

    private View buildLandingView() {
        float d = getResources().getDisplayMetrics().density;
        FrameLayout root = new FrameLayout(this);
        root.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF0C1626, 0xFF060A12, 0xFF04070D}));

        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER_HORIZONTAL);
        center.setPadding(Math.round(32 * d), Math.round(28 * d), Math.round(32 * d), Math.round(28 * d));

        // Option 3 Rudra brand lockup
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.HORIZONTAL);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        int markId = getResources().getIdentifier("detox_brand_mark", "drawable", getPackageName());
        if (markId != 0) {
            ImageView mark = new ImageView(this);
            mark.setImageBitmap(decodeRaw(markId));
            mark.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(Math.round(48 * d), Math.round(48 * d));
            mp.rightMargin = Math.round(14 * d);
            brand.addView(mark, mp);
        }
        LinearLayout stack = new LinearLayout(this);
        stack.setOrientation(LinearLayout.VERTICAL);
        TextView eyebrow = new TextView(this);
        eyebrow.setText("●  RADIO & HI-FI");
        eyebrow.setTextColor(0xFF48F0C8);
        eyebrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        eyebrow.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        eyebrow.setLetterSpacing(0.18f);
        stack.addView(eyebrow);
        int wmId = getResources().getIdentifier("detox_wordmark", "drawable", getPackageName());
        if (wmId != 0) {
            ImageView wm = new ImageView(this);
            wm.setImageBitmap(decodeRaw(wmId));
            wm.setScaleType(ImageView.ScaleType.FIT_START);
            LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(Math.round(186 * d), Math.round(40 * d));
            wp.topMargin = Math.round(2 * d);
            stack.addView(wm, wp);
        } else {
            TextView title = new TextView(this);
            title.setText("RUDRA RADIO");
            title.setTextColor(Color.WHITE);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            stack.addView(title);
        }
        brand.addView(stack);
        center.addView(brand);

        statusLine = new TextView(this);
        statusLine.setTextColor(0xFFB4C8DE);
        statusLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        statusLine.setFontFeatureSettings("tnum");
        statusLine.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-2, -2);
        sp.topMargin = Math.round(14 * d);
        sp.bottomMargin = Math.round(28 * d);
        center.addView(statusLine, sp);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER);

        TextView openBtn = makePill("Open Player", true, d, this::openPlayer);
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(-2, -2);
        b1.rightMargin = Math.round(12 * d);
        buttons.addView(openBtn, b1);

        TextView screenOffBtn = makePill("Screen Off Audio", false, d, this::enterScreenOff);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(-2, -2);
        b2.rightMargin = Math.round(12 * d);
        buttons.addView(screenOffBtn, b2);

        TextView diagBtn = makePill("Diagnostics", false, d, () -> MusicRadioWatchdog.showDiagnosticsDialog(this));
        buttons.addView(diagBtn);

        center.addView(buttons);
        root.addView(center, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        openBtn.requestFocus();
        return root;
    }

    private TextView makePill(String label, boolean primary, float d, Runnable onClick) {
        TextView btn = new TextView(this);
        btn.setText(label);
        btn.setFocusable(true);
        btn.setClickable(true);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        btn.setPadding(Math.round(22 * d), Math.round(12 * d), Math.round(22 * d), Math.round(12 * d));
        applyPillStyle(btn, primary, false, d);
        btn.setOnFocusChangeListener((v, focused) -> {
            applyPillStyle(btn, primary, focused, d);
            v.animate().scaleX(focused ? 1.05f : 1f).scaleY(focused ? 1.05f : 1f).setDuration(120L).start();
        });
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    private void applyPillStyle(TextView btn, boolean primary, boolean focused, float d) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(999f * d);
        if (focused) {
            bg.setColor(0xFF48F0C8);
            bg.setStroke(Math.max(1, Math.round(2 * d)), 0xFFFFFFFF);
            btn.setTextColor(0xFF04151C);
        } else if (primary) {
            bg.setColor(0x2E48F0C8);
            bg.setStroke(Math.max(1, Math.round(1.2f * d)), 0xAA48F0C8);
            btn.setTextColor(0xFFE8FFF9);
        } else {
            bg.setColor(0x20152236);
            bg.setStroke(Math.max(1, Math.round(d)), 0x44B4C8DE);
            btn.setTextColor(0xFFE2ECF7);
        }
        btn.setBackground(bg);
    }

    private Bitmap decodeRaw(int resId) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inScaled = false;
        return BitmapFactory.decodeResource(getResources(), resId, o);
    }

    private void updateLandingStatus() {
        if (statusLine == null || music == null) return;
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (music.playing()) {
                String t = music.title();
                statusLine.setText((music.isRadioMode() ? "LIVE  ·  " : "Playing  ·  ") + (t == null ? "" : t));
            } else if (music.loading()) {
                statusLine.setText("Connecting to stream…");
            } else {
                statusLine.setText("Live world radio & local music · Press Open Player");
            }
        });
    }

    private void openPlayer() {
        if (panel == null || isFinishing() || isDestroyed()) return;
        panel.open(null);
    }

    private void enterScreenOff() {
        if (isFinishing() || isDestroyed() || (screenOffDialog != null && screenOffDialog.isShowing())) return;
        Dialog d = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        screenOffDialog = d;
        FrameLayout shade = new FrameLayout(this);
        shade.setBackgroundColor(Color.BLACK);
        shade.setFocusable(true);
        shade.setClickable(true);
        shade.setKeepScreenOn(true);
        TextView hint = new TextView(this);
        hint.setText("Screen Off · Audio continues · Press any key to wake");
        hint.setTextColor(0x88E2E8F0);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = Math.round(36 * getResources().getDisplayMetrics().density);
        shade.addView(hint, lp);
        shade.postDelayed(() -> {
            if (screenOffDialog == d && d.isShowing()) {
                hint.animate().alpha(0f).setDuration(600L).withEndAction(() -> hint.setVisibility(View.GONE)).start();
            }
        }, 2600L);
        shade.setOnClickListener(v -> d.dismiss());
        d.setOnKeyListener((dlg, code, ev) -> {
            if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_MUTE) {
                return false;
            }
            if (ev.getAction() == KeyEvent.ACTION_DOWN) {
                d.dismiss();
                return true;
            }
            return true;
        });
        d.setOnDismissListener(dlg -> { if (screenOffDialog == d) screenOffDialog = null; });
        d.setContentView(shade);
        d.show();
        shade.requestFocus();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (!panelAutoOpened) {
            panelAutoOpened = true;
            getWindow().getDecorView().post(this::openPlayer);
        }
        updateLandingStatus();
    }

    @Override protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        GamingMusicLibrary.handlePermissionResult(this, requestCode, permissions, grantResults, (count, error) -> {
            if (music != null) music.reloadTrackMeta();
            updateLandingStatus();
            if (resumed && panel != null && !panel.showing()) openPlayer();
        });
    }

    @Override protected void onDestroy() {
        if (screenOffDialog != null) { screenOffDialog.dismiss(); screenOffDialog = null; }
        if (panel != null) panel.dismiss();
        if (music != null) music.setStateListener(null);
        super.onDestroy();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
    }
}
