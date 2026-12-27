package com.rudra.radio;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Unified TV Console frosted glass music player with dynamic album glow, cover lookup and side queue drawer. */
final class HomeMusicPlayerPanel {
    private static final int DEFAULT_ACCENT = 0xFF7BE4FF;
    private static final PathInterpolator DRAWER_EASE = new PathInterpolator(0.22f, 1f, 0.36f, 1f);
    private static final String[][] RADIO_COUNTRIES = {
            {"", "Any country"}, {"IN", "India"}, {"US", "United States"}, {"GB", "United Kingdom"},
            {"CA", "Canada"}, {"AU", "Australia"}, {"JP", "Japan"}, {"KR", "South Korea"},
            {"DE", "Germany"}, {"FR", "France"}, {"IT", "Italy"}, {"BR", "Brazil"}
    };
    private static final String[][] RADIO_LANGUAGES = {
            {"", "Any language"}, {"Hindi", "Hindi"}, {"English", "English"}, {"Tamil", "Tamil"},
            {"Bengali", "Bengali"}, {"Telugu", "Telugu"}, {"Spanish", "Spanish"}, {"French", "French"},
            {"German", "German"}, {"Japanese", "Japanese"}, {"Korean", "Korean"}, {"Portuguese", "Portuguese"}
    };
    private static final String[][] RADIO_GENRES = {
            {"", "Any genre"}, {"lofi", "Lo-fi"}, {"chillout", "Chillout"}, {"hindi", "Hindi"},
            {"jazz", "Jazz"}, {"synthwave", "Synthwave"}, {"pop", "Pop"}, {"rock", "Rock"},
            {"classical", "Classical"}, {"news", "News"}, {"devotional", "Devotional"}
    };
    private static final String[][] RADIO_FORMATS = {
            {"", "Any codec"}, {"MP3", "MP3"}, {"AAC", "AAC"}, {"AAC+", "AAC+"},
            {"OGG", "OGG"}, {"OPUS", "Opus"}
    };
    private static final String[][] RADIO_BITRATES = {
            {"0", "Any bitrate"}, {"64", "64 kbps or higher"}, {"96", "96 kbps or higher"},
            {"128", "128 kbps or higher"}, {"192", "192 kbps or higher"}, {"256", "256 kbps or higher"}
    };
    private static Bitmap cachedRadio3dBitmap;
    private static int cachedRadio3dPx;
    private static final java.util.concurrent.ExecutorService DISK_WORKER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "DetoxMusicDisk");
        t.setDaemon(true);
        return t;
    });

    private final Activity activity;
    private final GamingMusicPlayer music;
    private final SharedPreferences prefs;
    private final Runnable playbackChanged;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<AlertDialog> childDialogs = new ArrayList<>();
    private SharedPreferences.OnSharedPreferenceChangeListener activeThemeListener;
    private AlertDialog dialog;
    private boolean closed;
    private boolean lastPlaying;
    private boolean queueOpen;
    private boolean fetchingCovers;
    private boolean folderPickRequested;
    private boolean radioStationsLoading;
    private boolean openingStationActions;
    private String coverProgressText;
    private String radioSearchQuery;
    private String activeRadioPreset = "india";
    private String radioListStatusText;
    private boolean cachedStationFav;
    private RadioDirectory.Station cachedFavStation;
    private boolean favCacheDirty = true;
    private CancellationSignal coverFetchCancel;
    private CancellationSignal radioFetchCancel;
    private Runnable refreshAction;
    private Runnable refreshQueueAction;
    private Runnable stopArtRimAction;

    HomeMusicPlayerPanel(Activity activity, GamingMusicPlayer music, Runnable playbackChanged) {
        this.activity = activity;
        this.music = music;
        this.prefs = activity.getSharedPreferences("config", 0);
        this.playbackChanged = playbackChanged;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private boolean videoWallpaperActive() {
        return false;
    }

    private TextView text(String value, int sp, int color) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        MenuTypography.set(view, false, sp * activity.getResources().getDisplayMetrics().scaledDensity);
        return view;
    }

    boolean showing() {
        return dialog != null && dialog.isShowing();
    }

    boolean consumeFolderPick() {
        boolean requested = folderPickRequested;
        folderPickRequested = false;
        return requested;
    }

    private boolean isActivePanel() {
        return !closed && dialog != null && dialog.isShowing() && !activity.isFinishing() && !activity.isDestroyed();
    }

    private boolean isStationFavoriteCached(RadioDirectory.Station station) {
        if (station == null) {
            cachedFavStation = null;
            cachedStationFav = false;
            favCacheDirty = false;
            return false;
        }
        if (favCacheDirty || !RadioDirectory.sameStation(cachedFavStation, station)) {
            cachedFavStation = station;
            cachedStationFav = RadioDirectory.isFavorite(activity, station);
            favCacheDirty = false;
        }
        return cachedStationFav;
    }

    private void dismissChildDialogs() {
        if (childDialogs.isEmpty()) return;
        List<AlertDialog> snapshot = new ArrayList<>(childDialogs);
        childDialogs.clear();
        for (int i = snapshot.size() - 1; i >= 0; i--) {
            AlertDialog child = snapshot.get(i);
            CompanionInput.clearDialog(child);
            if (child != null && child.isShowing()) child.dismiss();
        }
    }

    void dismiss() {
        openingStationActions = false;
        if (coverFetchCancel != null) { coverFetchCancel.cancel(); coverFetchCancel = null; }
        fetchingCovers = false;
        coverProgressText = null;
        dismissChildDialogs();
        if (stopArtRimAction != null) { stopArtRimAction.run(); stopArtRimAction = null; }
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
    }

    void toggle() {
        if (showing()) { dismiss(); return; }
        open(null);
    }

    void refreshNow() {
        if (!showing()) return;
        if (queueOpen) {
            if (refreshQueueAction != null) {
                refreshQueueAction.run();
                    }
        } else {
            }
        if (refreshAction != null) refreshAction.run();
    }

    void open(Runnable onBack) {
        if (!music.hasLocalTracks() && !music.isRadioMode()) {
            music.setRadioMode(true);
        }
        if (!music.hasLocalTracks() && GamingMusicLibrary.canRefresh(activity)) {
            GamingMusicLibrary.refresh(activity, (count, error) -> {
                if (error != null || count <= 0 || activity.isFinishing() || activity.isDestroyed()) return;
                music.libraryRefreshed();
                if (!prefs.getBoolean("gamingMusicRadioMode", false) && music.isRadioMode()) {
                    music.setRadioMode(false);
                }
                refreshNow();
            });
        }
        dismiss();
        closed = false;
        favCacheDirty = true;
        cachedFavStation = null;
        radioSearchQuery = null;
        radioListStatusText = null;
        queueOpen = music.isRadioMode() && music.activeRadioStation() == null;
        if (prefs.contains("gamingRadioPreset")) {
            activeRadioPreset = prefs.getString("gamingRadioPreset", "india");
        }
        if ("saved".equals(activeRadioPreset) && RadioDirectory.loadFavorites(activity).isEmpty()) {
            activeRadioPreset = "india";
        }
        final RadioDirectory.StationFilters[] activeRadioFilters = {loadRadioFilters()};
        final boolean[] radioFiltersApplied = {prefs.getBoolean("gamingRadioFiltersApplied", false)
                && !activeRadioFilters[0].isEmpty()};

        boolean motion = motionEnabled();
        boolean videoBackgroundActive = videoWallpaperActive();
        int shellRadius = dp(22);
        int borderInset = Math.max(2, dp(2));

        FrameLayout cardShell = new FrameLayout(activity);
        DetoxDialogStyle.disableMatrixBackdrop(cardShell);
        cardShell.setClipChildren(true);
        cardShell.setClipToPadding(true);
        cardShell.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                int w = view.getWidth(), h = view.getHeight();
                if (w > borderInset * 2 && h > borderInset * 2) {
                    outline.setRoundRect(borderInset, borderInset, w - borderInset, h - borderInset,
                            Math.max(0, shellRadius - borderInset));
                } else {
                    outline.setRoundRect(0, 0, w, h, shellRadius);
                }
            }
        });
        cardShell.setClipToOutline(true);
        final boolean initialGlobalTheme = isGlobalThemeActive();
        final int initialAccent = initialGlobalTheme ? baseThemeAccent() : clampThemeAccent(baseThemeAccent());
        final GradientDrawable shellGlow = createGlowDrawable(initialAccent, shellRadius);
        cardShell.setBackground(shellGlow);

        // Clean static obsidian glass surface keeps text, waveform & controls crisp at 60fps on 2GB TVs.
        View bgScrim = new View(activity);
        GradientDrawable scrimFill = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xEE0F1929, 0xF20C1422, 0xF5090F19, 0xF7070B12});
        scrimFill.setCornerRadius(Math.max(0, shellRadius - borderInset));
        bgScrim.setBackground(scrimFill);
        cardShell.addView(bgScrim, new FrameLayout.LayoutParams(0, 0));

        LinearLayout splitRoot = new LinearLayout(activity);
        splitRoot.setOrientation(LinearLayout.HORIZONTAL);
        splitRoot.setClipChildren(false);
        splitRoot.setClipToPadding(false);
        splitRoot.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> {
            int w = r - l, h = b - t;
            if (w <= 0 || h <= 0) return;
            ViewGroup.LayoutParams scLp = bgScrim.getLayoutParams();
            if (scLp.width != w || scLp.height != h) {
                scLp.width = w; scLp.height = h;
                bgScrim.setLayoutParams(scLp);
            }
        });
        cardShell.addView(splitRoot, new FrameLayout.LayoutParams(-1, -2));

        // Left pane: Compact dark frosted hero-art media card (never fullscreen or overly tall)
        LinearLayout consolePane = new LinearLayout(activity);
        consolePane.setOrientation(LinearLayout.VERTICAL);
        consolePane.setClipChildren(false);
        consolePane.setClipToPadding(false);
        consolePane.setPadding(dp(18), dp(13), dp(18), dp(12));
        LinearLayout.LayoutParams consolePaneLp = new LinearLayout.LayoutParams(effectiveConsoleWidth(), -2);
        consolePaneLp.gravity = Gravity.CENTER_VERTICAL;
        splitRoot.addView(consolePane, consolePaneLp);

        // Row 1: Ultra-clean unified top bar — [Music|Radio] pill · live status · uniform icon actions
        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClipChildren(false);
        header.setClipToPadding(false);

        final int[] accentHolder = {initialAccent};
        LinearLayout modeBtn = new LinearLayout(activity);
        modeBtn.setId(View.generateViewId());
        modeBtn.setOrientation(LinearLayout.HORIZONTAL);
        modeBtn.setGravity(Gravity.CENTER);
        modeBtn.setPadding(dp(3), dp(3), dp(3), dp(3));
        modeBtn.setFocusable(true);
        modeBtn.setClickable(true);
        modeBtn.setClipChildren(false);
        modeBtn.setClipToPadding(false);

        FrameLayout localModeSlot = new FrameLayout(activity);
        ImageView localModeIcon = new ImageView(activity);
        localModeIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Drawable localArt = loadBundled3dIconDrawable("ui/3dicons/headphone-dynamic-color.webp", dp(16));
        if (localArt != null) localModeIcon.setImageDrawable(localArt);
        localModeSlot.addView(localModeIcon, new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        modeBtn.addView(localModeSlot, new LinearLayout.LayoutParams(dp(24), dp(19)));

        FrameLayout radioModeSlot = new FrameLayout(activity);
        ImageView radioModeIcon = new ImageView(activity);
        radioModeIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Drawable radioArt = loadRadio3dIconDrawable(dp(16));
        if (radioArt != null) radioModeIcon.setImageDrawable(radioArt);
        radioModeSlot.addView(radioModeIcon, new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        LinearLayout.LayoutParams radioSlotLp = new LinearLayout.LayoutParams(dp(24), dp(19));
        radioSlotLp.leftMargin = dp(2);
        modeBtn.addView(radioModeSlot, radioSlotLp);

        final boolean[] lastPillRadio = {music.isRadioMode()};
        final GradientDrawable modePillBg = new GradientDrawable();
        modePillBg.setCornerRadius(dp(13));
        final GradientDrawable modeActiveSeg = new GradientDrawable();
        modeActiveSeg.setCornerRadius(dp(10));
        Runnable styleModePill = () -> {
            boolean radio = music.isRadioMode();
            boolean focused = modeBtn.hasFocus();
            boolean highContrast = prefs.getBoolean("highContrastFocus", false);
            if (focused) {
                modeBtn.setBackground(DetoxDialogStyle.menuRow(true, highContrast, dp(13)));
            } else {
                modePillBg.setColor(0x26FFFFFF);
                modePillBg.setStroke(Math.max(1, dp(1)), (accentHolder[0] & 0x00FFFFFF) | 0x52000000);
                modeBtn.setBackground(modePillBg);
            }
            modeActiveSeg.setColor((accentHolder[0] & 0x00FFFFFF) | 0x52000000);
            modeActiveSeg.setStroke(Math.max(1, dp(1)), (accentHolder[0] & 0x00FFFFFF) | 0xCC000000);
            localModeSlot.setBackground(radio ? null : modeActiveSeg);
            radioModeSlot.setBackground(radio ? modeActiveSeg : null);

            float localTargetAlpha = radio ? 0.38f : 1f;
            float radioTargetAlpha = radio ? 1f : 0.38f;
            float localTargetScale = radio ? 0.88f : 1.07f;
            float radioTargetScale = radio ? 1.07f : 0.88f;
            if (motion && lastPillRadio[0] != radio) {
                localModeSlot.animate().cancel();
                radioModeSlot.animate().cancel();
                localModeSlot.animate().alpha(localTargetAlpha).scaleX(localTargetScale).scaleY(localTargetScale)
                        .setDuration(150).setInterpolator(DRAWER_EASE).start();
                radioModeSlot.animate().alpha(radioTargetAlpha).scaleX(radioTargetScale).scaleY(radioTargetScale)
                        .setDuration(150).setInterpolator(DRAWER_EASE).start();
            } else {
                localModeSlot.setAlpha(localTargetAlpha);
                localModeSlot.setScaleX(localTargetScale);
                localModeSlot.setScaleY(localTargetScale);
                radioModeSlot.setAlpha(radioTargetAlpha);
                radioModeSlot.setScaleX(radioTargetScale);
                radioModeSlot.setScaleY(radioTargetScale);
            }
            lastPillRadio[0] = radio;
            modeBtn.setContentDescription(radio
                    ? "Live radio active. Select to switch to local music."
                    : "Local music active. Select to switch to live radio.");
        };
        styleModePill.run();
        modeBtn.setOnFocusChangeListener((v, focused) -> {
            styleModePill.run();
            animateControlScale(modeBtn, focused, motion);
        });
        modeBtn.setOnKeyListener((v, key, event) -> {
            if (key != KeyEvent.KEYCODE_BUTTON_A) return false;
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) v.performClick();
            return true;
        });
        DetoxPointerFocus.install(modeBtn);
        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(dp(56), dp(25));
        modeLp.gravity = Gravity.CENTER_VERTICAL;
        header.addView(modeBtn, modeLp);

        // Live status badge neatly placed in the center of the top bar (saves vertical height!)
        LinearLayout statusRow = new LinearLayout(activity);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        View statusDot = new View(activity);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(initialAccent);
        statusDot.setBackground(dotBg);
        final AnimatorSet statusDotPulse = new AnimatorSet();
        ObjectAnimator dotAlphaAnim = ObjectAnimator.ofFloat(statusDot, View.ALPHA, 1f, 0.50f);
        dotAlphaAnim.setRepeatCount(ValueAnimator.INFINITE);
        dotAlphaAnim.setRepeatMode(ValueAnimator.REVERSE);
        ObjectAnimator dotScaleXAnim = ObjectAnimator.ofFloat(statusDot, View.SCALE_X, 0.88f, 1.14f);
        dotScaleXAnim.setRepeatCount(ValueAnimator.INFINITE);
        dotScaleXAnim.setRepeatMode(ValueAnimator.REVERSE);
        ObjectAnimator dotScaleYAnim = ObjectAnimator.ofFloat(statusDot, View.SCALE_Y, 0.88f, 1.14f);
        dotScaleYAnim.setRepeatCount(ValueAnimator.INFINITE);
        dotScaleYAnim.setRepeatMode(ValueAnimator.REVERSE);
        statusDotPulse.playTogether(dotAlphaAnim, dotScaleXAnim, dotScaleYAnim);
        statusDotPulse.setDuration(550L);
        statusDotPulse.setInterpolator(DRAWER_EASE);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(6), dp(6));
        dotLp.rightMargin = dp(6);
        statusRow.addView(statusDot, dotLp);

        TextView state = text("", 10, 0xD8E8F5FF);
        MenuTypography.set(state, true, 9.5f * activity.getResources().getDisplayMetrics().scaledDensity);
        state.setFontFeatureSettings("tnum");
        state.setSingleLine(true);
        state.setEllipsize(TextUtils.TruncateAt.END);
        statusRow.addView(state, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams statusRowLp = new LinearLayout.LayoutParams(0, -2, 1f);
        statusRowLp.leftMargin = dp(10);
        statusRowLp.rightMargin = dp(6);
        header.addView(statusRow, statusRowLp);

        // Clean uniform right utility pill strip with live focus labels in the status bar
        header.setPadding(0, 0, dp(2), 0);
        final String[] lastPlaybackStatus = {""};
        final String[] activeHeaderHint = {null};
        final Runnable refreshHeaderHint = () -> {
            String hint = activeHeaderHint[0];
            if (hint != null) {
                state.setText(hint);
                state.setTextColor(0xFFFFFFFF);
            } else {
                state.setText(lastPlaybackStatus[0]);
                state.setTextColor(0xD8E8F5FF);
            }
        };

        TextView fetchCoverBtn = miniActionPill("♫", "Fetch cover art for all music", null, false);
        MenuTypography.set(fetchCoverBtn, false, 11.5f * activity.getResources().getDisplayMetrics().scaledDensity);
        LinearLayout.LayoutParams fetchLp = new LinearLayout.LayoutParams(dp(28), dp(26));
        fetchLp.gravity = Gravity.CENTER_VERTICAL;
        header.addView(fetchCoverBtn, fetchLp);

        TextView sleepBtn = miniActionPill("☾", "Cycle sleep timer", null, false);
        sleepBtn.setSingleLine(true);
        sleepBtn.setEllipsize(TextUtils.TruncateAt.END);
        sleepBtn.setMinWidth(dp(28));
        sleepBtn.setPadding(dp(6), 0, dp(6), 0);
        MenuTypography.set(sleepBtn, true, 10.5f * activity.getResources().getDisplayMetrics().scaledDensity);
        LinearLayout.LayoutParams sleepLp = new LinearLayout.LayoutParams(-2, dp(26));
        sleepLp.gravity = Gravity.CENTER_VERTICAL;
        sleepLp.leftMargin = dp(6);
        header.addView(sleepBtn, sleepLp);

        TextView eqBtn = miniActionPill("EQ", "Smart audio & DSP presets", () -> {
            final AlertDialog[] eqDialogRef = {null};
            DetoxAudioSmartEngine.showSettingsDialog(activity, this::refreshNow, dlg -> {
                if (dlg == null) return;
                CompanionInput.dialog(dlg);
                if (eqDialogRef[0] == null || !eqDialogRef[0].isShowing()) {
                    eqDialogRef[0] = dlg;
                    restoreParentCompanionOnDismiss(dlg);
                } else {
                    // Nested dialog opened from EQ (e.g. Radio Song Log): restore EQ on dismiss.
                    restoreParentCompanionOnDismiss(dlg, eqDialogRef[0]);
                }
            });
        }, false);
        MenuTypography.set(eqBtn, true, 9.5f * activity.getResources().getDisplayMetrics().scaledDensity);
        LinearLayout.LayoutParams eqLp = new LinearLayout.LayoutParams(dp(28), dp(26));
        eqLp.gravity = Gravity.CENTER_VERTICAL;
        eqLp.leftMargin = dp(6);
        header.addView(eqBtn, eqLp);

        TextView closeBtn = miniActionPill("✕", "Close music player", () -> dismissAndReturn(onBack), false);
        MenuTypography.set(closeBtn, false, 11.5f * activity.getResources().getDisplayMetrics().scaledDensity);
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(dp(28), dp(26));
        closeLp.gravity = Gravity.CENTER_VERTICAL;
        closeLp.leftMargin = dp(6);
        header.addView(closeBtn, closeLp);

        final TextView[] headerHintViews = {fetchCoverBtn, sleepBtn, eqBtn, closeBtn};
        final GradientDrawable[] headerPillBgs = new GradientDrawable[headerHintViews.length];
        for (int i = 0; i < headerHintViews.length; i++) {
            final TextView targetBtn = headerHintViews[i];
            final GradientDrawable pillBg = headerMiniPillBackground(false);
            headerPillBgs[i] = pillBg;
            targetBtn.setBackground(pillBg);
            final int btnIndex = i;
            targetBtn.setOnFocusChangeListener((v, focused) -> {
                applyHeaderMiniPillStyle(headerPillBgs[btnIndex], focused);
                animateControlScale(targetBtn, focused, motion);
                if (focused) {
                    if (btnIndex == 0) activeHeaderHint[0] = "Fetch Cover Art";
                    else if (btnIndex == 1) {
                        long remMs = music.radioSleepRemainingMs();
                        activeHeaderHint[0] = remMs > 0L
                                ? "Sleep · " + Math.max(1L, (remMs + 59_999L) / 60_000L) + "m"
                                : "Sleep Timer";
                    } else if (btnIndex == 2) activeHeaderHint[0] = "Audio EQ & DSP";
                    else activeHeaderHint[0] = "Close Player";
                    refreshHeaderHint.run();
                } else {
                    boolean anyFocused = false;
                    for (TextView other : headerHintViews) if (other.hasFocus()) { anyFocused = true; break; }
                    if (!anyFocused) {
                        activeHeaderHint[0] = null;
                        refreshHeaderHint.run();
                    }
                }
            });
        }
        consolePane.addView(header, new LinearLayout.LayoutParams(-1, dp(30)));

        // Subtle hairline divider below top bar for polished console look
        View headerRule = new View(activity);
        headerRule.setBackgroundColor(0x1EFFFFFF);
        LinearLayout.LayoutParams headerRuleLp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        headerRuleLp.topMargin = dp(6);
        headerRuleLp.bottomMargin = dp(9);
        consolePane.addView(headerRule, headerRuleLp);

        // Row 2: Compact Horizontal Hero Row (Artwork left | Title + Subtitle + Waveform right)
        LinearLayout heroRow = new LinearLayout(activity);
        heroRow.setOrientation(LinearLayout.HORIZONTAL);
        heroRow.setGravity(Gravity.CENTER_VERTICAL);
        heroRow.setClipChildren(false);
        heroRow.setClipToPadding(false);
        consolePane.addView(heroRow, new LinearLayout.LayoutParams(-1, -2));

        int artSize = heroArtSize();
        int artRadius = dp(16);
        FrameLayout artOuter = new FrameLayout(activity);
        artOuter.setElevation(dp(8));
        NeonBeamCardDrawable artNeonRim = new NeonBeamCardDrawable(artRadius,
                2.2f * activity.getResources().getDisplayMetrics().density, motion && !videoBackgroundActive);
        artNeonRim.setBeamColors(initialAccent, accentSecondaryColor(initialAccent));
        stopArtRimAction = artNeonRim::stop;
        artOuter.setBackground(artNeonRim);
        artOuter.setPadding(dp(2), dp(2), dp(2), dp(2));

        FrameLayout artBox = new FrameLayout(activity);
        final int innerArtRadius = Math.max(dp(6), artRadius - dp(2));
        GradientDrawable artBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                accentBoxGradient(initialAccent));
        artBg.setCornerRadius(innerArtRadius);
        artBg.setStroke(Math.max(1, dp(1)), 0xB8D8F8FF);
        artBox.setBackground(artBg);
        artBox.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), innerArtRadius);
            }
        });
        artBox.setClipToOutline(true);
        artOuter.addView(artBox, new FrameLayout.LayoutParams(-1, -1));

        ImageView coverImage = new ImageView(activity);
        coverImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        coverImage.setVisibility(View.GONE);
        FrameLayout.LayoutParams coverLp = new FrameLayout.LayoutParams(-1, -1);
        coverLp.setMargins(dp(1), dp(1), dp(1), dp(1));
        artBox.addView(coverImage, coverLp);

        TextView localArtPlaceholder = text("♪", 32, 0xFFF2FBFF);
        localArtPlaceholder.setGravity(Gravity.CENTER);
        localArtPlaceholder.setVisibility(music.isRadioMode() ? View.GONE : View.VISIBLE);
        localArtPlaceholder.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        artBox.addView(localArtPlaceholder, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        RadioWaveView radioArtPlaceholder = new RadioWaveView(activity, motion);
        radioArtPlaceholder.setContentDescription("Radio artwork unavailable");
        radioArtPlaceholder.setVisibility(music.isRadioMode() ? View.VISIBLE : View.GONE);
        artBox.addView(radioArtPlaceholder, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        LinearLayout.LayoutParams artBoxLp = new LinearLayout.LayoutParams(artSize, artSize);
        artBoxLp.rightMargin = dp(14);
        heroRow.addView(artOuter, artBoxLp);

        // Right side of hero row: left-aligned Title + Subtitle + Waveform Seekbar
        LinearLayout metadata = new LinearLayout(activity);
        metadata.setOrientation(LinearLayout.VERTICAL);
        metadata.setGravity(Gravity.CENTER_VERTICAL);
        metadata.setClipChildren(false);
        metadata.setClipToPadding(false);
        heroRow.addView(metadata, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView title = text("", 15, Color.WHITE);
        MenuTypography.set(title, true, 15 * activity.getResources().getDisplayMetrics().scaledDensity);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        title.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        title.setMarqueeRepeatLimit(-1);
        title.setHorizontallyScrolling(true);
        title.setSelected(true);
        metadata.addView(title, new LinearLayout.LayoutParams(-1, -2));

        TextView subtitle = text("Local Audio", 11, 0xFFD2E5F2);
        subtitle.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        subtitle.setSingleLine(true);
        subtitle.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
        subLp.topMargin = dp(3);
        metadata.addView(subtitle, subLp);

        // Interactive amplitude waveform seekbar (local music) & DVR timeshift bar (live radio).
        LinearLayout timeline = new LinearLayout(activity);
        timeline.setGravity(Gravity.CENTER_VERTICAL);
        timeline.setClipChildren(false);
        timeline.setClipToPadding(false);
        LinearLayout.LayoutParams timelineLp = new LinearLayout.LayoutParams(-1, dp(26));
        timelineLp.topMargin = dp(10);
        metadata.addView(timeline, timelineLp);

        TextView elapsed = text("0:00", 11, 0xFFD8EDF8);
        elapsed.setFontFeatureSettings("tnum");
        elapsed.setSingleLine(true);
        elapsed.setEllipsize(TextUtils.TruncateAt.END);
        timeline.addView(elapsed, new LinearLayout.LayoutParams(-2, -2));

        boolean compactTimeline = effectiveConsoleWidth() < dp(410);
        TextView radioRewindBtn = miniActionPill("-15s", "Rewind live radio 15 seconds", () -> {
            music.seekRadioBySeconds(-DetoxAudioSmartPolicy.TIMESHIFT_STEP_SEC);
            refreshNow();
        });
        MenuTypography.set(radioRewindBtn, true, (compactTimeline ? 8.5f : 9f) * activity.getResources().getDisplayMetrics().scaledDensity);
        radioRewindBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams rwLp = new LinearLayout.LayoutParams(dp(compactTimeline ? 30 : 34), dp(22));
        rwLp.leftMargin = dp(compactTimeline ? 4 : 6);
        timeline.addView(radioRewindBtn, rwLp);

        WaveformSeekView progress = new WaveformSeekView(activity);
        progress.setId(View.generateViewId());
        progress.setColors(initialAccent, accentHighlightColor(initialAccent));
        progress.setPadding(dp(4), dp(2), dp(4), dp(2));
        progress.setContentDescription("Playback waveform. Press Left or Right to seek 10 seconds.");
        progress.setOnSeekFractionListener(frac -> {
            music.seekToFraction(frac);
            refreshNow();
        });
        progress.setOnFocusChangeListener((view, focused) -> progress.setBackground(
                focused ? DetoxDialogStyle.menuRow(true, prefs.getBoolean("highContrastFocus", false), dp(8)) : null));
        LinearLayout.LayoutParams progressLp = new LinearLayout.LayoutParams(0, dp(24), 1);
        progressLp.leftMargin = dp(compactTimeline ? 4 : 6);
        progressLp.rightMargin = dp(compactTimeline ? 4 : 6);
        timeline.addView(progress, progressLp);

        TextView radioLiveBtn = miniActionPill("LIVE", "Jump back to live radio", () -> {
            music.jumpRadioToLive();
            refreshNow();
        });
        MenuTypography.set(radioLiveBtn, true, (compactTimeline ? 8.5f : 9f) * activity.getResources().getDisplayMetrics().scaledDensity);
        radioLiveBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams liveLp = new LinearLayout.LayoutParams(dp(compactTimeline ? 30 : 34), dp(22));
        liveLp.rightMargin = dp(compactTimeline ? 4 : 6);
        timeline.addView(radioLiveBtn, liveLp);

        TextView duration = text("—:—", 11, 0xFFAFC4D6);
        duration.setFontFeatureSettings("tnum");
        duration.setSingleLine(true);
        duration.setEllipsize(TextUtils.TruncateAt.END);
        duration.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        timeline.addView(duration, new LinearLayout.LayoutParams(-2, -2));

        // Row 3: Centered console transport deck (Shuffle, Prev, Hero Play, Next, Repeat, Queue)
        boolean multiple = music.trackCount() > 1;
        TextView shuffle = control("⇄", "Toggle music shuffle", null, false);
        TextView previous = control(multiple ? "⏮" : "↺", multiple ? "Previous track" : "Restart track", music::previous, true);
        TextView play = control(music.playing() ? "Ⅱ" : "▶", music.playing() ? "Pause music" : "Play music", this::togglePlayback, false);
        TextView next = control("⏭", "Next track", music::next, true);
        TextView repeat = control("↻", "Cycle repeat mode", null, false);
        TextView queueBtn = control("☰", "Toggle music queue and library folder", null, false);

        final GradientDrawable playCircleBg = new GradientDrawable();
        playCircleBg.setShape(GradientDrawable.OVAL);
        final MorphingPlayPauseDrawable playPauseIcon = new MorphingPlayPauseDrawable(handler, () ->
                !closed && dialog != null && dialog.isShowing() && play.isAttachedToWindow() && play.isShown());
        playPauseIcon.setAccent(initialAccent);
        final boolean initialRadioRetry = music.isRadioMode() && music.radioRetryAvailable();
        playPauseIcon.setMode(!initialRadioRetry, music.playing() || (music.isRadioMode() && music.radioBuffering()),
                music.loading() || (music.isRadioMode() && music.radioBuffering()), false);
        play.setText(initialRadioRetry ? "↻" : "");
        final LayerDrawable playLayerBg = new LayerDrawable(new Drawable[]{playCircleBg, playPauseIcon});
        Runnable refreshPlayButton = () -> styleHeroPlay(play, playCircleBg, playLayerBg, play.hasFocus(), accentHolder[0]);
        refreshPlayButton.run();
        play.setOnFocusChangeListener((view, focused) -> {
            styleHeroPlay(play, playCircleBg, playLayerBg, focused, accentHolder[0]);
            animateControlScale(play, focused, motion);
        });

        List<TextView> deckButtons = new ArrayList<>();
        deckButtons.add(shuffle);
        deckButtons.add(previous);
        deckButtons.add(play);
        deckButtons.add(next);
        deckButtons.add(repeat);
        deckButtons.add(queueBtn);

        LinearLayout deck = new LinearLayout(activity);
        deck.setGravity(Gravity.CENTER);
        deck.setClipChildren(false);
        deck.setClipToPadding(false);
        LinearLayout.LayoutParams deckLp = new LinearLayout.LayoutParams(-1, dp(42));
        deckLp.topMargin = dp(9);
        consolePane.addView(deck, deckLp);

        for (int i = 0; i < deckButtons.size(); i++) {
            TextView button = deckButtons.get(i);
            boolean isPlay = button == play;
            boolean isSkip = button == previous || button == next;
            int w = dp(isPlay ? 40 : isSkip ? 30 : 28);
            int h = dp(isPlay ? 40 : isSkip ? 30 : 28);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
            if (i > 0) lp.leftMargin = dp(10);
            deck.addView(button, lp);
            button.setNextFocusLeftId(deckButtons.get(Math.max(0, i - 1)).getId());
            button.setNextFocusRightId(deckButtons.get(Math.min(deckButtons.size() - 1, i + 1)).getId());
            button.setNextFocusUpId(progress.getId());
        }

        // Row 6: Sleek minimal Dark-Titanium tactile volume slider flanked by quiet/loud glyphs
        float sliderDensity = activity.getResources().getDisplayMetrics().density;
        LinearLayout volumeRow = new LinearLayout(activity);
        volumeRow.setGravity(Gravity.CENTER_VERTICAL);
        volumeRow.setClipChildren(false);
        volumeRow.setClipToPadding(false);
        GradientDrawable volCapsule = TactileGradientSlider.applyDarkTitaniumFrame(null, sliderDensity, false);
        volumeRow.setBackground(volCapsule);
        volumeRow.setPadding(dp(9), dp(2), dp(9), dp(2));
        LinearLayout.LayoutParams volumeRowLp = new LinearLayout.LayoutParams(-1, dp(28));
        volumeRowLp.topMargin = dp(5);
        consolePane.addView(volumeRow, volumeRowLp);

        int initialVolume = Math.max(0, Math.min(100, prefs.getInt("gamingMusicVolume", 25)));
        final int[] lastNonZeroVolume = {initialVolume > 0 ? initialVolume : 25};
        FrameLayout volumeMuteBtn = new FrameLayout(activity);
        volumeMuteBtn.setId(View.generateViewId());
        volumeMuteBtn.setFocusable(true);
        volumeMuteBtn.setClickable(true);
        volumeMuteBtn.setContentDescription(initialVolume == 0 ? "Unmute music volume" : "Mute music volume");
        final GradientDrawable mutePillBg = new GradientDrawable();
        mutePillBg.setShape(GradientDrawable.OVAL);
        mutePillBg.setColor(Color.TRANSPARENT);
        volumeMuteBtn.setBackground(mutePillBg);
        final VolumeMuteDrawable volumeMuteIcon = new VolumeMuteDrawable(handler, () ->
                !closed && dialog != null && dialog.isShowing() && volumeMuteBtn.isAttachedToWindow() && volumeMuteBtn.isShown());
        volumeMuteIcon.setAccent(initialAccent);
        volumeMuteIcon.setVolumeLevel(initialVolume, false);
        ImageView volumeMuteImage = new ImageView(activity);
        volumeMuteImage.setImageDrawable(volumeMuteIcon);
        volumeMuteImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        volumeMuteImage.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        volumeMuteBtn.addView(volumeMuteImage, new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        Runnable styleMuteBtn = () -> {
            boolean focused = volumeMuteBtn.hasFocus();
            boolean highContrast = prefs.getBoolean("highContrastFocus", false);
            if (focused) {
                mutePillBg.setColor(highContrast ? 0x55FFFFFF : ((accentHolder[0] & 0x00FFFFFF) | 0x42000000));
                mutePillBg.setStroke(Math.max(1, dp(highContrast ? 2 : 1)),
                        highContrast ? Color.WHITE : ((accentHolder[0] & 0x00FFFFFF) | 0xD8000000));
            } else {
                mutePillBg.setColor(Color.TRANSPARENT);
                mutePillBg.setStroke(0, Color.TRANSPARENT);
            }
            volumeMuteIcon.setFocused(focused);
        };
        volumeMuteBtn.setOnFocusChangeListener((view, focused) -> {
            styleMuteBtn.run();
            animateControlScale(volumeMuteBtn, focused, motion);
        });
        installGamepadConfirm(volumeMuteBtn);
        DetoxPointerFocus.install(volumeMuteBtn);
        LinearLayout.LayoutParams volLowLp = new LinearLayout.LayoutParams(dp(24), dp(24));
        volLowLp.rightMargin = dp(4);
        volumeRow.addView(volumeMuteBtn, volLowLp);

        TextView volumeValue = text("", 10, 0xDCEAF6FF);
        volumeValue.setSingleLine(true);
        volumeValue.setFontFeatureSettings("tnum");
        volumeValue.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);

        SeekBar volume = new SeekBar(activity);
        volume.setId(View.generateViewId());
        volume.setMax(100);
        volume.setKeyProgressIncrement(5);
        volume.setContentDescription("Music volume");
        volume.setFocusable(true);
        volume.setFocusableInTouchMode(true);
        volume.setPadding(dp(12), 0, dp(12), 0);
        final TactileGradientSlider.TrackDrawable volumeTrack = TactileGradientSlider.style(
                volume, sliderDensity, accentSliderGradient(initialAccent), 18, 10);
        volume.setProgress(initialVolume);
        volume.setOnFocusChangeListener((view, focused) ->
                TactileGradientSlider.applyDarkTitaniumFrame(volCapsule, sliderDensity, focused));
        volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (value > 0) lastNonZeroVolume[0] = value;
                volumeValue.setText(value + "%");
                volumeMuteIcon.setVolumeLevel(value, motion);
                volumeMuteBtn.setContentDescription(value == 0 ? "Unmute music volume" : "Mute music volume");
                if (fromUser) music.volumeChanged(value);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        volumeMuteBtn.setOnClickListener(view -> {
            int cur = Math.max(0, Math.min(100, prefs.getInt("gamingMusicVolume", 25)));
            int target;
            if (cur > 0) {
                lastNonZeroVolume[0] = cur;
                target = 0;
            } else {
                target = Math.max(1, Math.min(100, lastNonZeroVolume[0]));
            }
            volume.setProgress(target);
            music.volumeChanged(target);
        });
        volume.setOnKeyListener((view, key, event) -> {
            if (key == KeyEvent.KEYCODE_DPAD_LEFT && event.getAction() == KeyEvent.ACTION_DOWN
                    && volume.getProgress() == 0) {
                volumeMuteBtn.requestFocus();
                return true;
            }
            return false;
        });
        volumeValue.setText(volume.getProgress() + "%");
        volumeRow.addView(volume, new LinearLayout.LayoutParams(0, dp(24), 1));
        TextView volumeHighLabel = text("🔊", 11, 0xCCC5E3F5);
        volumeHighLabel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams volHighLp = new LinearLayout.LayoutParams(-2, -2);
        volHighLp.leftMargin = dp(8);
        volumeRow.addView(volumeHighLabel, volHighLp);
        LinearLayout.LayoutParams volValLp = new LinearLayout.LayoutParams(dp(38), -2);
        volValLp.leftMargin = dp(4);
        volumeRow.addView(volumeValue, volValLp);

        for (TextView btn : deckButtons) btn.setNextFocusDownId(volume.getId());
        volumeMuteBtn.setNextFocusUpId(play.getId());
        volumeMuteBtn.setNextFocusDownId(volumeMuteBtn.getId());
        volumeMuteBtn.setNextFocusLeftId(volumeMuteBtn.getId());
        volumeMuteBtn.setNextFocusRightId(volume.getId());
        volume.setNextFocusUpId(play.getId());
        volume.setNextFocusDownId(volume.getId());
        volume.setNextFocusLeftId(volumeMuteBtn.getId());
        volume.setNextFocusRightId(volume.getId());
        modeBtn.setNextFocusLeftId(modeBtn.getId());
        modeBtn.setNextFocusUpId(modeBtn.getId());
        modeBtn.setNextFocusRightId(fetchCoverBtn.getId());
        modeBtn.setNextFocusDownId(progress.getId());
        fetchCoverBtn.setNextFocusLeftId(modeBtn.getId());
        fetchCoverBtn.setNextFocusUpId(fetchCoverBtn.getId());
        fetchCoverBtn.setNextFocusRightId(sleepBtn.getId());
        fetchCoverBtn.setNextFocusDownId(progress.getId());
        sleepBtn.setNextFocusLeftId(fetchCoverBtn.getId());
        sleepBtn.setNextFocusUpId(sleepBtn.getId());
        sleepBtn.setNextFocusRightId(eqBtn.getId());
        sleepBtn.setNextFocusDownId(progress.getId());
        eqBtn.setNextFocusLeftId(sleepBtn.getId());
        eqBtn.setNextFocusUpId(eqBtn.getId());
        eqBtn.setNextFocusRightId(closeBtn.getId());
        eqBtn.setNextFocusDownId(progress.getId());
        closeBtn.setNextFocusLeftId(eqBtn.getId());
        closeBtn.setNextFocusUpId(closeBtn.getId());
        closeBtn.setNextFocusRightId(closeBtn.getId());
        closeBtn.setNextFocusDownId(progress.getId());
        progress.setNextFocusUpId(modeBtn.getId());
        progress.setNextFocusDownId(play.getId());
        progress.setNextFocusLeftId(progress.getId());
        progress.setNextFocusRightId(progress.getId());
        radioRewindBtn.setNextFocusUpId(modeBtn.getId());
        radioRewindBtn.setNextFocusDownId(play.getId());
        radioRewindBtn.setNextFocusLeftId(radioRewindBtn.getId());
        radioRewindBtn.setNextFocusRightId(progress.getId());
        radioLiveBtn.setNextFocusUpId(closeBtn.getId());
        radioLiveBtn.setNextFocusDownId(play.getId());
        radioLiveBtn.setNextFocusLeftId(progress.getId());
        radioLiveBtn.setNextFocusRightId(radioLiveBtn.getId());

        // Right Pane: Side Queue Drawer (toggled smoothly)
        View drawerDivider = new View(activity);
        drawerDivider.setBackgroundColor(0x26FFFFFF);
        drawerDivider.setVisibility(View.GONE);
        splitRoot.addView(drawerDivider, new LinearLayout.LayoutParams(dp(1), -1));

        LinearLayout queuePane = new LinearLayout(activity);
        queuePane.setOrientation(LinearLayout.VERTICAL);
        queuePane.setPadding(dp(14), dp(13), dp(16), dp(12));
        queuePane.setVisibility(View.GONE);
        splitRoot.addView(queuePane, new LinearLayout.LayoutParams(0, -2, 1));

        LinearLayout queueHeader = new LinearLayout(activity);
        queueHeader.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout queueTitles = new LinearLayout(activity);
        queueTitles.setOrientation(LinearLayout.VERTICAL);
        TextView queueHeading = text("Up Next", 14, Color.WHITE);
        MenuTypography.set(queueHeading, true, 14 * activity.getResources().getDisplayMetrics().scaledDensity);
        queueTitles.addView(queueHeading, new LinearLayout.LayoutParams(-2, -2));
        TextView queueCount = text("", 11, 0xFFA6C8DC);
        queueCount.setFontFeatureSettings("tnum");
        queueCount.setSingleLine(true);
        queueCount.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams qcLp = new LinearLayout.LayoutParams(-2, -2);
        qcLp.topMargin = dp(2);
        queueTitles.addView(queueCount, qcLp);
        queueHeader.addView(queueTitles, new LinearLayout.LayoutParams(0, -2, 1));

        TextView refreshBtn = miniActionPill("⟳", "Refresh music library", null);
        TextView radioRefreshBtn = miniActionPill("⟳", "Refresh radio station list", null);
        TextView folderBtn = miniActionPill("📁", "Choose music folder", null);
        TextView stationActionsBtn = miniActionPill("⋯", "Radio station actions", null);
        float qBtnText = 11f * activity.getResources().getDisplayMetrics().scaledDensity;
        for (TextView qb : new TextView[]{refreshBtn, radioRefreshBtn, folderBtn, stationActionsBtn}) {
            qb.setSingleLine(true);
            MenuTypography.set(qb, false, qBtnText);
        }
        LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(dp(26), dp(26));
        refLp.rightMargin = dp(3);
        queueHeader.addView(refreshBtn, refLp);
        LinearLayout.LayoutParams radioRefLp = new LinearLayout.LayoutParams(dp(26), dp(26));
        radioRefLp.rightMargin = dp(3);
        queueHeader.addView(radioRefreshBtn, radioRefLp);
        LinearLayout.LayoutParams folderLp = new LinearLayout.LayoutParams(dp(26), dp(26));
        folderLp.rightMargin = dp(3);
        queueHeader.addView(folderBtn, folderLp);
        queueHeader.addView(stationActionsBtn, new LinearLayout.LayoutParams(dp(26), dp(26)));
        queuePane.addView(queueHeader, new LinearLayout.LayoutParams(-1, -2));

        HorizontalScrollView genreScroll = new HorizontalScrollView(activity);
        genreScroll.setHorizontalScrollBarEnabled(false);
        genreScroll.setClipChildren(false);
        genreScroll.setClipToPadding(false);
        LinearLayout genreRow = new LinearLayout(activity);
        genreRow.setOrientation(LinearLayout.HORIZONTAL);
        genreRow.setGravity(Gravity.CENTER_VERTICAL);
        genreScroll.addView(genreRow, new FrameLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams genreScrollLp = new LinearLayout.LayoutParams(-1, dp(28));
        genreScrollLp.topMargin = dp(6);
        queuePane.addView(genreScroll, genreScrollLp);

        HorizontalScrollView smartPlaylistScroll = new HorizontalScrollView(activity);
        smartPlaylistScroll.setHorizontalScrollBarEnabled(false);
        smartPlaylistScroll.setClipChildren(false);
        smartPlaylistScroll.setClipToPadding(false);
        LinearLayout smartPlaylistRow = new LinearLayout(activity);
        smartPlaylistRow.setOrientation(LinearLayout.HORIZONTAL);
        smartPlaylistRow.setGravity(Gravity.CENTER_VERTICAL);
        smartPlaylistScroll.addView(smartPlaylistRow, new FrameLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams smartScrollLp = new LinearLayout.LayoutParams(-1, dp(28));
        smartScrollLp.topMargin = dp(6);
        queuePane.addView(smartPlaylistScroll, smartScrollLp);

        final int[] activeSmartPlaylist = {DetoxAudioSmartEngine.smartPlaylistMode(activity)};
        final List<TextView> smartChips = new ArrayList<>();
        final GradientDrawable[] smartChipBgs = new GradientDrawable[DetoxAudioSmartPolicy.SMART_PLAYLIST_LABELS.length];
        for (int i = 0; i < DetoxAudioSmartPolicy.SMART_PLAYLIST_LABELS.length; i++) {
            final int modeVal = i;
            smartChipBgs[i] = new GradientDrawable();
            smartChipBgs[i].setCornerRadius(dp(8));
            TextView chip = new TextView(activity);
            chip.setId(View.generateViewId());
            chip.setText(DetoxAudioSmartPolicy.SMART_PLAYLIST_LABELS[i]);
            chip.setTextColor(Color.WHITE);
            chip.setSingleLine(true);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(10), dp(3), dp(10), dp(3));
            chip.setFocusable(true);
            chip.setClickable(true);
            MenuTypography.set(chip, true, 10 * activity.getResources().getDisplayMetrics().scaledDensity);
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(-2, dp(24));
            if (i > 0) chipLp.leftMargin = dp(5);
            smartPlaylistRow.addView(chip, chipLp);
            installGamepadConfirm(chip);
            DetoxPointerFocus.install(chip);
            chip.setOnClickListener(v -> {
                activeSmartPlaylist[0] = modeVal;
                DetoxAudioSmartEngine.setSmartPlaylistMode(activity, modeVal);
                if (refreshQueueAction != null) refreshQueueAction.run();
            });
            smartChips.add(chip);
        }

        final List<TextView> genreChips = new ArrayList<>();
        final Runnable[] loadRadioStationsAction = {null};
        final Runnable[] syncDeckAction = {null};
        final boolean[] radioForceRefreshNext = {false};
        TextView filterChip = new TextView(activity);
        filterChip.setId(View.generateViewId());
        filterChip.setText("Filters");
        filterChip.setTextColor(0xFFD6E7F4);
        filterChip.setSingleLine(true);
        filterChip.setGravity(Gravity.CENTER);
        filterChip.setPadding(dp(9), dp(3), dp(9), dp(3));
        filterChip.setFocusable(true);
        filterChip.setClickable(true);
        filterChip.setContentDescription("Filter radio stations by country, language, genre, codec, and bitrate");
        MenuTypography.set(filterChip, true, 10 * activity.getResources().getDisplayMetrics().scaledDensity);
        LinearLayout.LayoutParams filterChipLp = new LinearLayout.LayoutParams(-2, dp(24));
        genreRow.addView(filterChip, filterChipLp);
        installGamepadConfirm(filterChip);
        DetoxPointerFocus.install(filterChip);

        ListView queueList = new ListView(activity);
        queueList.setId(View.generateViewId());
        queueList.setDivider(null);
        queueList.setDividerHeight(dp(4));
        queueList.setVerticalScrollBarEnabled(false);
        queueList.setFocusable(true);
        queueList.setBackgroundColor(Color.TRANSPARENT);
        queueList.setCacheColorHint(Color.TRANSPARENT);
        queueList.setSelector(DetoxDialogStyle.menuRow(true, prefs.getBoolean("highContrastFocus", false), dp(10)));
        queueList.setItemsCanFocus(false);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(-1, queueListHeight());
        listLp.topMargin = dp(8);
        queuePane.addView(queueList, listLp);

        for (int i = 0; i < RadioDirectory.GENRE_PRESETS.length; i++) {
            final String presetKey = RadioDirectory.GENRE_PRESETS[i][0];
            final String presetLabel = RadioDirectory.GENRE_PRESETS[i][1];
            TextView chip = new TextView(activity);
            chip.setId(View.generateViewId());
            chip.setTag(presetKey);
            chip.setText(presetLabel);
            chip.setTextColor(Color.WHITE);
            chip.setSingleLine(true);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(9), dp(3), dp(9), dp(3));
            chip.setFocusable(true);
            chip.setClickable(true);
            MenuTypography.set(chip, true, 10 * activity.getResources().getDisplayMetrics().scaledDensity);
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(-2, dp(24));
            chipLp.leftMargin = dp(5);
            genreRow.addView(chip, chipLp);
            installGamepadConfirm(chip);
            DetoxPointerFocus.install(chip);
            chip.setOnClickListener(v -> {
                activeRadioPreset = presetKey;
                radioSearchQuery = null;
                radioFiltersApplied[0] = false;
                prefs.edit().putString("gamingRadioPreset", presetKey)
                        .putBoolean("gamingRadioFiltersApplied", false).apply();
                if (loadRadioStationsAction[0] != null) loadRadioStationsAction[0].run();
                queueList.setSelection(0);
            });
            genreChips.add(chip);
        }
        for (int i = 0; i < genreChips.size(); i++) {
            TextView chip = genreChips.get(i);
            chip.setNextFocusLeftId(i == 0 ? filterChip.getId() : genreChips.get(i - 1).getId());
            chip.setNextFocusRightId(i == genreChips.size() - 1 ? chip.getId() : genreChips.get(i + 1).getId());
            chip.setNextFocusUpId(refreshBtn.getId());
            chip.setNextFocusDownId(queueList.getId());
        }
        filterChip.setNextFocusLeftId(modeBtn.getId());
        filterChip.setNextFocusRightId(genreChips.isEmpty() ? filterChip.getId() : genreChips.get(0).getId());
        filterChip.setNextFocusUpId(refreshBtn.getId());
        filterChip.setNextFocusDownId(queueList.getId());

        final String[][] queueNames = {music.trackNames()};
        final int[] queueActiveIdx = {music.trackIndex()};
        final List<Integer>[] queueTrackMap = new List[]{new ArrayList<>()};
        final int[] lastSelectedQueuePos = {-1};
        final List<RadioDirectory.Station>[] queueRadioStations = new List[]{music.radioStations()};
        final Typeface rowActiveTypeface = Typeface.create("sans-serif-medium", Typeface.BOLD);
        final int rowRadius = dp(10);
        final int badgeRadius = dp(6);
        final int strokePx = Math.max(1, dp(1));
        BaseAdapter queueAdapter = new BaseAdapter() {
            @Override public int getCount() { return queueNames[0].length; }
            @Override public Object getItem(int position) { return queueNames[0][position]; }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                LinearLayout row;
                QueueRowHolder holder;
                if (convertView instanceof LinearLayout && convertView.getTag() instanceof QueueRowHolder) {
                    row = (LinearLayout) convertView;
                    holder = (QueueRowHolder) row.getTag();
                } else {
                    row = new LinearLayout(activity);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(10), dp(8), dp(12), dp(8));
                    FrameLayout idxBox = new FrameLayout(activity);
                    TextView idxView = text("", 11, 0xFF8AB4CE);
                    idxView.setFontFeatureSettings("tnum");
                    idxView.setGravity(Gravity.CENTER);
                    idxBox.addView(idxView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
                    row.addView(idxBox, new LinearLayout.LayoutParams(dp(26), dp(20)));
                    LinearLayout labels = new LinearLayout(activity);
                    labels.setOrientation(LinearLayout.VERTICAL);
                    labels.setGravity(Gravity.CENTER_VERTICAL);
                    TextView nameView = text("", 12, Color.WHITE);
                    nameView.setSingleLine(true);
                    nameView.setEllipsize(TextUtils.TruncateAt.END);
                    TextView detailView = text("", 9, 0xFFB8D0E2);
                    detailView.setSingleLine(true);
                    detailView.setEllipsize(TextUtils.TruncateAt.END);
                    LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(-1, -2);
                    detailLp.topMargin = dp(2);
                    labels.addView(nameView, new LinearLayout.LayoutParams(-1, -2));
                    labels.addView(detailView, detailLp);
                    LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(0, -2, 1);
                    nl.leftMargin = dp(6);
                    row.addView(labels, nl);
                    TextView badgeView = text("NOW", 9, initialAccent);
                    badgeView.setSingleLine(true);
                    MenuTypography.set(badgeView, true, 9 * activity.getResources().getDisplayMetrics().scaledDensity);
                    badgeView.setPadding(dp(6), dp(2), dp(6), dp(2));
                    LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-2, -2);
                    bl.leftMargin = dp(6);
                    bl.rightMargin = dp(2);
                    row.addView(badgeView, bl);
                    GradientDrawable rowBg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                            new int[]{0x14FFFFFF, 0x14FFFFFF});
                    rowBg.setCornerRadius(rowRadius);
                    row.setBackground(rowBg);
                    GradientDrawable badgeBg = new GradientDrawable();
                    badgeBg.setCornerRadius(badgeRadius);
                    holder = new QueueRowHolder(idxView, nameView, detailView, badgeView, rowBg, badgeBg);
                    row.setTag(holder);
                }
                boolean radio = music.isRadioMode();
                boolean playingNow = music.playing();
                boolean active = position == queueActiveIdx[0]
                        && (!radio || (music.activeRadioStation() != null
                        && position < queueRadioStations[0].size()
                        && RadioDirectory.sameStation(music.activeRadioStation(), queueRadioStations[0].get(position))));
                if (active) {
                    holder.rowBgColors[0] = (accentHolder[0] & 0x00FFFFFF) | 0x42000000;
                    holder.rowBgColors[1] = (accentHolder[0] & 0x00FFFFFF) | 0x1E000000;
                    holder.rowBg.setColors(holder.rowBgColors);
                    holder.rowBg.setStroke(strokePx, (accentHolder[0] & 0x00FFFFFF) | 0xBA000000);
                    holder.idxView.setVisibility(View.VISIBLE);
                    holder.idxView.setText(radio ? "●" : "♪");
                    holder.idxView.setTextColor(accentHolder[0]);
                    holder.nameView.setTypeface(rowActiveTypeface);
                    holder.nameView.setTextColor(Color.WHITE);
                    holder.badgeView.setText(radio ? (playingNow ? "● LIVE" : "READY") : "NOW");
                    holder.badgeView.setTextColor(radio && playingNow ? 0xFF7BF5BE : (playingNow ? accentHolder[0] : 0xFFE6F4FF));
                    int pillTint = radio && playingNow ? 0xFF7BF5BE : accentHolder[0];
                    holder.badgeBg.setColor((pillTint & 0x00FFFFFF) | 0x26000000);
                    holder.badgeBg.setStroke(strokePx, (pillTint & 0x00FFFFFF) | 0x6E000000);
                    if (holder.badgeView.getBackground() != holder.badgeBg) holder.badgeView.setBackground(holder.badgeBg);
                    holder.badgeView.setVisibility(View.VISIBLE);
                } else {
                    holder.idxView.setVisibility(View.VISIBLE);
                    holder.rowBgColors[0] = 0x14FFFFFF;
                    holder.rowBgColors[1] = 0x14FFFFFF;
                    holder.rowBg.setColors(holder.rowBgColors);
                    holder.rowBg.setStroke(strokePx, 0x22FFFFFF);
                    holder.idxView.setText(String.format(Locale.ROOT, "%02d", position + 1));
                    holder.idxView.setTextColor(0x99C4DCEB);
                    holder.nameView.setTypeface(Typeface.DEFAULT);
                    holder.nameView.setTextColor(0xE8EAF4FC);
                    if (holder.badgeView.getBackground() != null) holder.badgeView.setBackground(null);
                    if (radio && position < queueRadioStations[0].size()) {
                        RadioDirectory.Station listedStation = queueRadioStations[0].get(position);
                        if (listedStation.lastCheckOk) {
                            holder.badgeView.setText("ONLINE");
                            holder.badgeView.setTextColor(0xFF8FE7C1);
                            holder.badgeView.setVisibility(View.VISIBLE);
                        } else if (!listedStation.countryCode.isEmpty()) {
                            holder.badgeView.setText(listedStation.countryCode);
                            holder.badgeView.setTextColor(0xAAB8D8EE);
                            holder.badgeView.setVisibility(View.VISIBLE);
                        } else {
                            holder.badgeView.setVisibility(View.GONE);
                        }
                    } else {
                        holder.badgeView.setVisibility(View.GONE);
                    }
                }
                holder.nameView.setText(queueNames[0][position]);
                if (radio && position < queueRadioStations[0].size()) {
                    holder.detailView.setText(queueRadioStations[0].get(position).subtitle());
                    holder.detailView.setVisibility(View.VISIBLE);
                } else {
                    holder.detailView.setText("");
                    holder.detailView.setVisibility(View.GONE);
                }
                return row;
            }
        };
        queueList.setAdapter(queueAdapter);

        final GradientDrawable[] genreChipBgs = new GradientDrawable[genreChips.size()];
        for (int i = 0; i < genreChipBgs.length; i++) {
            genreChipBgs[i] = new GradientDrawable();
            genreChipBgs[i].setCornerRadius(dp(8));
        }
        final GradientDrawable filterChipBg = new GradientDrawable();
        filterChipBg.setCornerRadius(dp(8));
        Runnable styleGenreChips = () -> {
            boolean highContrast = prefs.getBoolean("highContrastFocus", false);
            boolean filtersSelected = radioFiltersApplied[0] && !activeRadioFilters[0].isEmpty();
            for (int i = 0; i < genreChips.size(); i++) {
                TextView chip = genreChips.get(i);
                String k = String.valueOf(chip.getTag());
                boolean selected = radioSearchQuery == null && k.equals(activeRadioPreset)
                        && ((!filtersSelected || "saved".equals(k)) || (filtersSelected && "recent".equals(k)));
                boolean focused = chip.hasFocus();
                if (focused) {
                    chip.setBackground(DetoxDialogStyle.menuRow(true, highContrast, dp(8)));
                    chip.setTextColor(Color.WHITE);
                } else if (selected) {
                    genreChipBgs[i].setColor((accentHolder[0] & 0x00FFFFFF) | 0x33000000);
                    genreChipBgs[i].setStroke(strokePx, (accentHolder[0] & 0x00FFFFFF) | 0xAA000000);
                    chip.setBackground(genreChipBgs[i]);
                    chip.setTextColor(accentHolder[0]);
                } else {
                    chip.setBackground(DetoxDialogStyle.menuRow(false, false, dp(8)));
                    chip.setTextColor(0xFFD6E7F4);
                }
            }
            boolean filterFocused = filterChip.hasFocus();
            filterChip.setText(filtersSelected
                    ? "Filters · " + radioFilterCount(activeRadioFilters[0])
                    : "Filters");
            filterChip.setContentDescription(filtersSelected
                    ? "Radio filters active: " + radioFilterSummary(activeRadioFilters[0])
                    : "Filter radio stations by country, language, genre, codec, and bitrate");
            if (filterFocused) {
                filterChip.setBackground(DetoxDialogStyle.menuRow(true, highContrast, dp(8)));
                filterChip.setTextColor(Color.WHITE);
            } else if (filtersSelected) {
                filterChipBg.setColor((accentHolder[0] & 0x00FFFFFF) | 0x33000000);
                filterChipBg.setStroke(strokePx, (accentHolder[0] & 0x00FFFFFF) | 0xAA000000);
                filterChip.setBackground(filterChipBg);
                filterChip.setTextColor(accentHolder[0]);
            } else {
                filterChip.setBackground(DetoxDialogStyle.menuRow(false, false, dp(8)));
                filterChip.setTextColor(0xFFD6E7F4);
            }
        };
        for (TextView chip : genreChips) {
            chip.setOnFocusChangeListener((v, focused) -> {
                styleGenreChips.run();
                animateControlScale(chip, focused, motion);
            });
        }
        filterChip.setOnFocusChangeListener((view, focused) -> {
            styleGenreChips.run();
            animateControlScale(filterChip, focused, motion);
        });

        Runnable styleSmartChips = () -> {
            boolean highContrast = prefs.getBoolean("highContrastFocus", false);
            for (int i = 0; i < smartChips.size(); i++) {
                TextView chip = smartChips.get(i);
                boolean selected = i == activeSmartPlaylist[0];
                boolean focused = chip.hasFocus();
                if (focused) {
                    chip.setBackground(DetoxDialogStyle.menuRow(true, highContrast, dp(8)));
                    chip.setTextColor(Color.WHITE);
                } else if (selected) {
                    smartChipBgs[i].setColor((accentHolder[0] & 0x00FFFFFF) | 0x33000000);
                    smartChipBgs[i].setStroke(strokePx, (accentHolder[0] & 0x00FFFFFF) | 0xAA000000);
                    chip.setBackground(smartChipBgs[i]);
                    chip.setTextColor(accentHolder[0]);
                } else {
                    chip.setBackground(DetoxDialogStyle.menuRow(false, false, dp(8)));
                    chip.setTextColor(0xFFD6E7F4);
                }
            }
        };
        for (int i = 0; i < smartChips.size(); i++) {
            TextView chip = smartChips.get(i);
            chip.setNextFocusLeftId(i == 0 ? queueBtn.getId() : smartChips.get(i - 1).getId());
            chip.setNextFocusRightId(i == smartChips.size() - 1 ? chip.getId() : smartChips.get(i + 1).getId());
            chip.setNextFocusUpId(refreshBtn.getId());
            chip.setNextFocusDownId(queueList.getId());
            chip.setOnFocusChangeListener((v, focused) -> {
                styleSmartChips.run();
                animateControlScale(chip, focused, motion);
            });
        }

        refreshQueueAction = () -> {
            boolean radio = music.isRadioMode();
            queueHeading.setText(radio ? "Live Radio" : "Up Next");
            genreScroll.setVisibility(radio ? View.VISIBLE : View.GONE);
            smartPlaylistScroll.setVisibility(radio ? View.GONE : View.VISIBLE);
            refreshBtn.setText(radio ? "🔍" : "⟳");
            refreshBtn.setContentDescription(radio ? "Search radio stations" : "Refresh music library");
            radioRefreshBtn.setVisibility(radio ? View.VISIBLE : View.GONE);
            folderBtn.setText(radio ? "+" : "📁");
            folderBtn.setContentDescription(radio ? "Add custom radio stream URL" : "Choose music folder");
            stationActionsBtn.setVisibility(radio ? View.VISIBLE : View.GONE);
            stationActionsBtn.setContentDescription(radio
                    ? "Manage radio stations: remove saved stations, hide unwanted results, or restore hidden stations"
                    : "Radio station actions");
            refreshBtn.setNextFocusRightId(radio ? radioRefreshBtn.getId() : folderBtn.getId());
            folderBtn.setNextFocusLeftId(radio ? radioRefreshBtn.getId() : refreshBtn.getId());
            folderBtn.setNextFocusRightId(radio ? stationActionsBtn.getId() : folderBtn.getId());
            boolean waitingForRadio = radio && radioStationsLoading;
            radioRefreshBtn.setAlpha(waitingForRadio ? 0.55f : 1f);
            if (radio) {
                queueNames[0] = waitingForRadio ? new String[0] : music.trackNames();
                queueActiveIdx[0] = waitingForRadio ? -1 : music.trackIndex();
                queueRadioStations[0] = waitingForRadio
                        ? java.util.Collections.emptyList() : music.radioStations();
                queueTrackMap[0] = new ArrayList<>();
            } else {
                List<GamingMusicPlayer.TrackRef> refs = music.trackRefs();
                List<Integer> order = DetoxAudioSmartEngine.buildSmartOrder(activity, refs, activeSmartPlaylist[0]);
                queueTrackMap[0] = order;
                String[] names = new String[order.size()];
                int activeReal = music.trackIndex();
                int activePos = -1;
                for (int i = 0; i < order.size(); i++) {
                    int realIdx = order.get(i);
                    names[i] = refs.get(realIdx).title;
                    if (realIdx == activeReal) activePos = i;
                }
                queueNames[0] = names;
                queueActiveIdx[0] = activePos;
                queueRadioStations[0] = java.util.Collections.emptyList();
                styleSmartChips.run();
            }
            if (lastSelectedQueuePos[0] >= queueNames[0].length) lastSelectedQueuePos[0] = -1;
            if (radio) {
                if (radioStationsLoading && radioListStatusText != null) {
                    queueCount.setText(radioListStatusText);
                } else if (queueNames[0].length == 0 && radioListStatusText != null) {
                    queueCount.setText(radioListStatusText);
                } else {
                    boolean globalFilter = radioFiltersApplied[0]
                            && !"saved".equals(activeRadioPreset)
                            && !"recent".equals(activeRadioPreset);
                    String suffix = radioSearchQuery != null
                            ? (radioFiltersApplied[0] ? " · Filtered" : " · Search")
                            : (globalFilter ? " · Global filter" : (radioFiltersApplied[0] ? " · Filtered" : ""));
                    queueCount.setText(queueNames[0].length + (queueNames[0].length == 1 ? " station" : " stations") + suffix);
                }
                styleGenreChips.run();
            } else if (queueNames[0].length == 0) {
                queueCount.setText(activeSmartPlaylist[0] == DetoxAudioSmartPolicy.SMART_PLAYLIST_ALL
                        ? "No local tracks · Tap ⟳ or 📁"
                        : "Play songs to fill " + DetoxAudioSmartPolicy.SMART_PLAYLIST_LABELS[activeSmartPlaylist[0]]);
            } else {
                String prefix = activeSmartPlaylist[0] == DetoxAudioSmartPolicy.SMART_PLAYLIST_ALL
                        ? ""
                        : DetoxAudioSmartPolicy.SMART_PLAYLIST_LABELS[activeSmartPlaylist[0]] + " · ";
                queueCount.setText(prefix + queueNames[0].length + (queueNames[0].length == 1 ? " track" : " tracks"));
            }
            queueAdapter.notifyDataSetChanged();
            if (syncDeckAction[0] != null) syncDeckAction[0].run();
            if (queueOpen) {
                boolean focusOnRadioOnly = filterChip.hasFocus() || radioRefreshBtn.hasFocus() || stationActionsBtn.hasFocus();
                if (!focusOnRadioOnly) {
                    for (TextView chip : genreChips) if (chip.hasFocus()) { focusOnRadioOnly = true; break; }
                }
                boolean focusOnLocalOnly = false;
                for (TextView chip : smartChips) if (chip.hasFocus()) { focusOnLocalOnly = true; break; }
                if (!radio && focusOnRadioOnly) {
                    if (queueList.getCount() > 0) queueList.requestFocus();
                    else if (!smartChips.isEmpty()) smartChips.get(Math.max(0, Math.min(smartChips.size() - 1, activeSmartPlaylist[0]))).requestFocus();
                    else refreshBtn.requestFocus();
                } else if (radio && focusOnLocalOnly) {
                    if (queueList.getCount() > 0) queueList.requestFocus();
                    else filterChip.requestFocus();
                }
            }
        };

        final boolean[] radioDrawerLoaded = {false};
        loadRadioStationsAction[0] = () -> {
            if (radioFetchCancel != null) {
                radioFetchCancel.cancel();
                radioFetchCancel = null;
            }
            radioStationsLoading = false;
            radioDrawerLoaded[0] = true;
            final boolean forceRefresh = radioForceRefreshNext[0];
            radioForceRefreshNext[0] = false;
            if ("saved".equals(activeRadioPreset) && radioSearchQuery == null) {
                List<RadioDirectory.Station> favs = RadioDirectory.loadFavorites(activity);
                boolean hasSavedStations = !favs.isEmpty();
                boolean savedLanguageMissing = false;
                if (radioFiltersApplied[0]) {
                    List<RadioDirectory.Station> filtered = new ArrayList<>();
                    for (RadioDirectory.Station station : favs) {
                        if (!activeRadioFilters[0].language.isEmpty()
                                && station.language.isEmpty() && station.languageCodes.isEmpty()) {
                            savedLanguageMissing = true;
                        }
                        if (activeRadioFilters[0].matches(station)) filtered.add(station);
                    }
                    favs = filtered;
                }
                radioListStatusText = favs.isEmpty()
                        ? (hasSavedStations && savedLanguageMissing
                                ? "Some saved stations lack language data; search and save them again"
                                : (hasSavedStations && radioFiltersApplied[0]
                                        ? "No saved stations match these filters"
                                        : "No saved stations yet — tap ☆ on a station"))
                        : null;
                music.setRadioStations(favs, "saved");
                refreshQueueAction.run();
                if (forceRefresh && !favs.isEmpty()) {
                    Toast.makeText(activity, "Saved stations refreshed", Toast.LENGTH_SHORT).show();
                }
                if (refreshAction != null) refreshAction.run();
                return;
            }
            if ("recent".equals(activeRadioPreset) && radioSearchQuery == null) {
                List<RadioDirectory.Station> recents = RadioDirectory.loadRecents(activity);
                boolean hasRecent = !recents.isEmpty();
                if (radioFiltersApplied[0]) {
                    List<RadioDirectory.Station> filtered = new ArrayList<>();
                    for (RadioDirectory.Station station : recents) {
                        if (activeRadioFilters[0].matches(station)) filtered.add(station);
                    }
                    recents = filtered;
                }
                radioListStatusText = recents.isEmpty()
                        ? (hasRecent && radioFiltersApplied[0]
                                ? "No recent stations match these filters"
                                : "No recent stations yet — play a station first")
                        : null;
                music.setRadioStations(recents, "recent");
                refreshQueueAction.run();
                if (refreshAction != null) refreshAction.run();
                return;
            }
            final CancellationSignal signal = new CancellationSignal();
            radioFetchCancel = signal;
            radioStationsLoading = true;
            radioListStatusText = forceRefresh
                    ? (radioSearchQuery != null ? "Refreshing \"" + radioSearchQuery + "\"…" : "Refreshing stations…")
                    : (radioSearchQuery != null ? "Searching \"" + radioSearchQuery + "\"…" : "Loading stations…");
            refreshQueueAction.run();
            final String querySnapshot = radioSearchQuery;
            final String presetSnapshot = activeRadioPreset;
            final RadioDirectory.StationFilters filtersSnapshot = radioFiltersApplied[0]
                    ? effectiveRadioFilters(presetSnapshot, activeRadioFilters[0]) : null;
            Thread loader = new Thread(() -> {
                if (forceRefresh) {
                    RadioDirectory.refreshMirrorCache();
                }
                List<RadioDirectory.Station> result;
                String errMsg = null;
                try {
                    result = filtersSnapshot != null
                            ? RadioDirectory.searchStations(querySnapshot == null ? "" : querySnapshot, filtersSnapshot, signal)
                            : (querySnapshot != null
                                    ? RadioDirectory.searchStations(querySnapshot, signal)
                                    : RadioDirectory.fetchPreset(presetSnapshot, signal));
                } catch (Exception err) {
                    result = java.util.Collections.emptyList();
                    errMsg = "Radio directory offline — check network";
                }
                final List<RadioDirectory.Station> finalList = result;
                final String finalErr = errMsg;
                handler.post(() -> {
                    if (radioFetchCancel != signal || signal.isCanceled() || dialog == null || !dialog.isShowing()) return;
                    radioStationsLoading = false;
                    List<RadioDirectory.Station> visibleStations = RadioDirectory.visibleStations(activity, finalList);
                    if (finalErr != null) {
                        radioListStatusText = finalErr;
                    } else if (visibleStations.isEmpty() && !finalList.isEmpty()) {
                        radioListStatusText = "All matching stations are hidden — restore hidden stations";
                    } else if (finalList.isEmpty()) {
                        if (querySnapshot != null) {
                            radioListStatusText = filtersSnapshot != null
                                    ? "No matches for \"" + querySnapshot + "\" — try clearing a filter"
                                    : "No stations found for \"" + querySnapshot + "\"";
                        } else {
                            radioListStatusText = filtersSnapshot != null
                                    ? "No matches — try clearing a filter"
                                    : "No stations found";
                        }
                    } else {
                        radioListStatusText = null;
                    }
                    music.setRadioStations(visibleStations, presetSnapshot);
                    refreshQueueAction.run();
                    boolean activeStationVisible = false;
                    RadioDirectory.Station activeSt = music.activeRadioStation();
                    if (activeSt != null) {
                        for (RadioDirectory.Station s : visibleStations) {
                            if (RadioDirectory.sameStation(activeSt, s)) { activeStationVisible = true; break; }
                        }
                    }
                    if (!visibleStations.isEmpty() && (!activeStationVisible || filtersSnapshot != null)) {
                        queueList.setSelection(0);
                    }
                    if (motion && !visibleStations.isEmpty()) {
                        queueList.animate().cancel();
                        queueList.setAlpha(0.75f);
                        queueList.animate().alpha(1f).setDuration(90).setInterpolator(DRAWER_EASE).start();
                    }
                    if (refreshAction != null) refreshAction.run();
                });
            }, "DetoxRadioFetch");
            loader.setDaemon(true);
            loader.start();
        };
        filterChip.setOnClickListener(view -> showRadioFiltersDialog(activeRadioFilters[0], selectedFilters -> {
            activeRadioFilters[0] = selectedFilters;
            radioFiltersApplied[0] = selectedFilters != null && !selectedFilters.isEmpty();
            saveRadioFilters(selectedFilters == null
                    ? new RadioDirectory.StationFilters("", "", "", "", 0)
                    : selectedFilters);
            prefs.edit().putBoolean("gamingRadioFiltersApplied", radioFiltersApplied[0]).apply();
            styleGenreChips.run();
            if (loadRadioStationsAction[0] != null) loadRadioStationsAction[0].run();
        }));
        refreshQueueAction.run();

        queueList.setOnItemClickListener((parentView, itemView, position, id) -> {
            prefs.edit().putBoolean("gamingMusicEnabled", true).apply();
            int targetIdx = position;
            if (!music.isRadioMode() && position >= 0 && position < queueTrackMap[0].size()) {
                targetIdx = queueTrackMap[0].get(position);
            }
            music.select(targetIdx);
            music.settingsChanged();
            playbackChanged.run();
            refreshQueueAction.run();
            if (refreshAction != null) refreshAction.run();
        });

        MenuNavigationPolicy queuePace = new MenuNavigationPolicy();
        queueList.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parentView, View itemView, int position, long id) {
                if (position >= 0 && position < queueNames[0].length) lastSelectedQueuePos[0] = position;
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parentView) { }
        });
        queueList.setOnItemLongClickListener((parentView, itemView, position, id) -> {
            if (!music.isRadioMode() || position < 0 || position >= queueRadioStations[0].size()) return false;
            lastSelectedQueuePos[0] = position;
            showRadioStationActionsDialog(queueRadioStations[0].get(position), position, queueList,
                    itemView != null ? itemView : queueList,
                    () -> { if (loadRadioStationsAction[0] != null) loadRadioStationsAction[0].run(); });
            return true;
        });
        queueList.setOnFocusChangeListener((view, focused) -> {
            if (focused && queueList.getCount() > 0 && queueList.getSelectedItemPosition() < 0) {
                queueList.setSelection(0);
            }
        });
        queueList.setOnKeyListener((view, key, event) -> {
            if (key == KeyEvent.KEYCODE_BUTTON_A) {
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                    int selected = queueList.getSelectedItemPosition();
                    if (selected >= 0 && selected < queueList.getCount()) {
                        queueList.performItemClick(queueList.getSelectedView(), selected,
                                queueList.getAdapter().getItemId(selected));
                    }
                }
                return true;
            }
            if ((key == KeyEvent.KEYCODE_MENU || key == KeyEvent.KEYCODE_BUTTON_X)
                    && event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                if (music.isRadioMode()) {
                    int selected = queueList.getSelectedItemPosition();
                    if (selected < 0 && lastSelectedQueuePos[0] >= 0 && lastSelectedQueuePos[0] < queueRadioStations[0].size()) {
                        selected = lastSelectedQueuePos[0];
                    }
                    if (selected >= 0 && selected < queueRadioStations[0].size()) {
                        lastSelectedQueuePos[0] = selected;
                        View rowView = queueList.getSelectedView();
                        showRadioStationActionsDialog(queueRadioStations[0].get(selected), selected, queueList,
                                rowView != null ? rowView : queueList,
                                () -> { if (loadRadioStationsAction[0] != null) loadRadioStationsAction[0].run(); });
                    } else {
                        showRadioStationActionsDialog(null, -1, queueList,
                                () -> { if (loadRadioStationsAction[0] != null) loadRadioStationsAction[0].run(); });
                    }
                    return true;
                }
                return false;
            }
            if (key == KeyEvent.KEYCODE_DPAD_LEFT && event.getAction() == KeyEvent.ACTION_DOWN) {
                queueBtn.requestFocus();
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT && event.getAction() == KeyEvent.ACTION_DOWN) {
                return true;
            }
            if (key != KeyEvent.KEYCODE_DPAD_UP && key != KeyEvent.KEYCODE_DPAD_DOWN) return false;
            if (event.getAction() == KeyEvent.ACTION_UP) { queuePace.release(); return true; }
            if (event.getAction() != KeyEvent.ACTION_DOWN || !queueList.isEnabled()) return true;
            if (!queuePace.move(key, event.getRepeatCount() == 0, SystemClock.uptimeMillis(), event.getDownTime())) return true;
            int selected = queueList.getSelectedItemPosition();
            if (key == KeyEvent.KEYCODE_DPAD_DOWN && selected < 0 && queueList.getCount() > 0) {
                queueList.setSelection(0);
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_UP && selected <= 0) {
                if (music.isRadioMode() && radioFiltersApplied[0]) {
                    filterChip.requestFocus();
                } else if (music.isRadioMode() && !genreChips.isEmpty()) {
                    for (TextView chip : genreChips) {
                        if (String.valueOf(chip.getTag()).equals(activeRadioPreset)) {
                            chip.requestFocus();
                            return true;
                        }
                    }
                    genreChips.get(0).requestFocus();
                } else if (!music.isRadioMode() && !smartChips.isEmpty()) {
                    smartChips.get(Math.max(0, Math.min(smartChips.size() - 1, activeSmartPlaylist[0]))).requestFocus();
                } else {
                    refreshBtn.requestFocus();
                }
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN
                    && (queueList.getCount() == 0 || selected >= queueList.getCount() - 1)) return true;
            return false;
        });
        queueList.setNextFocusLeftId(queueBtn.getId());
        queueList.setNextFocusRightId(queueList.getId());
        int initialRadioFilterFocus = filterChip.getId();
        if (!genreChips.isEmpty()) {
            initialRadioFilterFocus = genreChips.get(0).getId();
            for (TextView chip : genreChips) {
                if (String.valueOf(chip.getTag()).equals(activeRadioPreset)) {
                    initialRadioFilterFocus = chip.getId();
                    break;
                }
            }
        }
        queueList.setNextFocusUpId(music.isRadioMode()
                ? (radioFiltersApplied[0] ? filterChip.getId() : initialRadioFilterFocus)
                : refreshBtn.getId());
        queueList.setNextFocusDownId(queueList.getId());

        refreshBtn.setNextFocusLeftId(closeBtn.getId());
        refreshBtn.setNextFocusUpId(refreshBtn.getId());
        refreshBtn.setNextFocusRightId(radioRefreshBtn.getId());
        radioRefreshBtn.setNextFocusLeftId(refreshBtn.getId());
        radioRefreshBtn.setNextFocusUpId(radioRefreshBtn.getId());
        radioRefreshBtn.setNextFocusRightId(folderBtn.getId());
        folderBtn.setNextFocusLeftId(radioRefreshBtn.getId());
        folderBtn.setNextFocusUpId(folderBtn.getId());
        folderBtn.setNextFocusRightId(stationActionsBtn.getId());
        stationActionsBtn.setNextFocusLeftId(folderBtn.getId());
        stationActionsBtn.setNextFocusUpId(stationActionsBtn.getId());
        stationActionsBtn.setNextFocusRightId(stationActionsBtn.getId());

        AlertDialog created = new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setView(cardShell).create();

        Runnable updateShuffleLook = () -> {
            boolean on = prefs.getBoolean("gamingMusicShuffle", true);
            styleTogglePill(shuffle, on, accentHolder[0]);
            shuffle.setContentDescription(on ? "Shuffle is on. Select to turn off." : "Shuffle is off. Select to turn on.");
        };
        Runnable updateRepeatLook = () -> {
            int mode = music.repeatMode();
            repeat.setText(mode == GamingMusicPlayer.REPEAT_ONE ? "↻1" : "↻");
            styleTogglePill(repeat, mode != GamingMusicPlayer.REPEAT_OFF, accentHolder[0]);
            repeat.setContentDescription(mode == GamingMusicPlayer.REPEAT_ONE
                    ? "Repeat one track"
                    : mode == GamingMusicPlayer.REPEAT_ALL ? "Repeat all tracks" : "Repeat off");
        };
        shuffle.setOnFocusChangeListener((view, focused) -> {
            updateShuffleLook.run();
            animateControlScale(shuffle, focused, motion);
        });
        repeat.setOnFocusChangeListener((view, focused) -> {
            updateRepeatLook.run();
            animateControlScale(repeat, focused, motion);
        });
        final GradientDrawable activeQueueBg = new GradientDrawable();
        activeQueueBg.setCornerRadius(dp(10));
        Runnable styleQueueToggle = () -> {
            boolean highContrast = prefs.getBoolean("highContrastFocus", false);
            if (queueOpen) {
                activeQueueBg.setColor((accentHolder[0] & 0x00FFFFFF) | (queueBtn.hasFocus() ? 0x52000000 : 0x26000000));
                activeQueueBg.setStroke(dp(queueBtn.hasFocus() ? 2 : 1), (accentHolder[0] & 0x00FFFFFF) | 0xCC000000);
                queueBtn.setBackground(activeQueueBg);
                queueBtn.setTextColor(accentHolder[0]);
            } else {
                queueBtn.setBackground(DetoxDialogStyle.menuRow(queueBtn.hasFocus(), highContrast, dp(10)));
                queueBtn.setTextColor(Color.WHITE);
            }
        };
        queueBtn.setOnFocusChangeListener((view, focused) -> {
            styleQueueToggle.run();
            animateControlScale(queueBtn, focused, motion);
        });

        Runnable syncDeckForMode = () -> {
            boolean radio = music.isRadioMode();
            boolean hasNext = radio || music.trackCount() > 1;
            shuffle.setVisibility(radio ? View.GONE : View.VISIBLE);
            repeat.setVisibility(radio ? View.GONE : View.VISIBLE);
            next.setVisibility(hasNext ? View.VISIBLE : View.GONE);
            previous.setText(radio || music.trackCount() > 1 ? "⏮" : "↺");
            previous.setContentDescription(radio ? "Previous station" : (music.trackCount() > 1 ? "Previous track" : "Restart track"));
            next.setContentDescription(radio ? "Next station" : "Next track");
            queueBtn.setContentDescription(radio ? "Browse radio stations and search" : "Toggle music queue and library folder");

            styleModePill.run();
            boolean isFav = radio && isStationFavoriteCached(music.activeRadioStation());
            fetchCoverBtn.setText(radio ? (isFav ? "★" : "☆") : "♫");
            fetchCoverBtn.setTextColor(radio && isFav ? 0xFFFFD86B : Color.WHITE);
            fetchCoverBtn.setContentDescription(radio ? (isFav ? "Remove saved station" : "Save radio station") : "Fetch cover art for all music");
            boolean tsReady = radio && music.radioTimeshiftActive() && music.radioTimeshiftBufferedSeconds() >= 5;
            progress.setFocusable(!radio || tsReady);
            progress.setFocusableInTouchMode(!radio || tsReady);
            progress.setContentDescription(radio
                    ? (tsReady
                            ? "Live radio timeshift buffer. Press Left or Right to rewind or skip 15 seconds."
                            : "Live radio stream status. Buffering timeshift window.")
                    : "Playback waveform. Press Left or Right to seek 10 seconds.");
            radioRewindBtn.setVisibility(tsReady ? View.VISIBLE : View.GONE);
            radioLiveBtn.setVisibility(tsReady && music.radioTimeshiftLagSeconds() > 2 ? View.VISIBLE : View.GONE);
            progress.setNextFocusLeftId(tsReady ? radioRewindBtn.getId() : progress.getId());
            progress.setNextFocusRightId(tsReady && radioLiveBtn.getVisibility() == View.VISIBLE ? radioLiveBtn.getId() : progress.getId());
            if (!radio && smartChips.size() > 0) {
                for (TextView chip : smartChips) {
                    chip.setNextFocusDownId(queueNames[0].length > 0 ? queueList.getId() : chip.getId());
                }
            }

            List<TextView> visibleDeck = new ArrayList<>();
            for (TextView btn : deckButtons) {
                if (btn.getVisibility() == View.VISIBLE) visibleDeck.add(btn);
            }
            boolean hasListRows = !(radio && radioStationsLoading) && queueNames[0].length > 0;
            int activeGenreId = genreChips.isEmpty() ? filterChip.getId() : genreChips.get(0).getId();
            for (TextView chip : genreChips) {
                if (String.valueOf(chip.getTag()).equals(activeRadioPreset)) {
                    activeGenreId = chip.getId();
                    break;
                }
            }
            int activeSmartId = smartChips.isEmpty()
                    ? refreshBtn.getId()
                    : smartChips.get(Math.max(0, Math.min(smartChips.size() - 1, activeSmartPlaylist[0]))).getId();
            int drawerTargetId = hasListRows
                    ? queueList.getId()
                    : (radio
                            ? (radioFiltersApplied[0] ? filterChip.getId() : activeGenreId)
                            : activeSmartId);
            int headerDownId = (!radio || tsReady) ? progress.getId() : play.getId();
            for (int i = 0; i < visibleDeck.size(); i++) {
                TextView btn = visibleDeck.get(i);
                btn.setNextFocusLeftId(visibleDeck.get(Math.max(0, i - 1)).getId());
                btn.setNextFocusRightId(i + 1 < visibleDeck.size()
                        ? visibleDeck.get(i + 1).getId()
                        : (btn == queueBtn && queueOpen ? drawerTargetId : btn.getId()));
                btn.setNextFocusUpId(radio && !tsReady ? modeBtn.getId() : progress.getId());
                btn.setNextFocusDownId(volume.getId());
            }
            volumeMuteBtn.setNextFocusUpId(visibleDeck.isEmpty() ? play.getId() : visibleDeck.get(0).getId());
            for (TextView chip : genreChips) {
                chip.setNextFocusDownId(hasListRows ? queueList.getId() : chip.getId());
            }
            filterChip.setNextFocusDownId(hasListRows ? queueList.getId() : filterChip.getId());
            int firstChipOrListId = radio
                    ? (radioFiltersApplied[0] ? filterChip.getId() : activeGenreId)
                    : activeSmartId;
            queueList.setNextFocusUpId(radio
                    ? (radioFiltersApplied[0] ? filterChip.getId() : activeGenreId)
                    : activeSmartId);
            refreshBtn.setNextFocusDownId(firstChipOrListId);
            radioRefreshBtn.setNextFocusDownId(firstChipOrListId);
            folderBtn.setNextFocusDownId(firstChipOrListId);
            stationActionsBtn.setNextFocusDownId(firstChipOrListId);
            modeBtn.setNextFocusDownId(headerDownId);
            fetchCoverBtn.setNextFocusDownId(headerDownId);
            sleepBtn.setNextFocusDownId(headerDownId);
            eqBtn.setNextFocusDownId(headerDownId);
            closeBtn.setNextFocusDownId(headerDownId);
        };
        syncDeckAction[0] = syncDeckForMode;

        Runnable applyQueueDrawerVisibility = () -> {
            drawerDivider.setVisibility(queueOpen ? View.VISIBLE : View.GONE);
            queuePane.setVisibility(queueOpen ? View.VISIBLE : View.GONE);
            styleQueueToggle.run();
            syncDeckForMode.run();
            closeBtn.setNextFocusRightId(queueOpen ? refreshBtn.getId() : closeBtn.getId());
            if (queueOpen) {
                refreshQueueAction.run();
                boolean radioPresetStale = !activeRadioPreset.equals(music.radioStationsPreset());
                if (music.isRadioMode()
                        && !radioDrawerLoaded[0]
                        && ((radioFiltersApplied[0] || music.radioStations().isEmpty()) || radioPresetStale)
                        && !radioStationsLoading) {
                    loadRadioStationsAction[0].run();
                } else if (queueNames[0].length > 0) {
                    int targetSel = music.isRadioMode() ? music.trackIndex() : queueActiveIdx[0];
                    queueList.setSelection(Math.max(0, Math.min(queueNames[0].length - 1, targetSel)));
                }
                if (motion && created.isShowing()) {
                    queuePane.animate().cancel();
                    queuePane.setAlpha(0f);
                    queuePane.setTranslationX(dp(14));
                    queuePane.animate().alpha(1f).translationX(0f).setDuration(170).setInterpolator(DRAWER_EASE).start();
                } else {
                    queuePane.setAlpha(1f);
                    queuePane.setTranslationX(0f);
                }
            }
            int targetConsoleW = effectiveConsoleWidth();
            ViewGroup.LayoutParams cpLp = consolePane.getLayoutParams();
            if (cpLp != null && cpLp.width != targetConsoleW) {
                cpLp.width = targetConsoleW;
                consolePane.setLayoutParams(cpLp);
            }
            Window win = created.getWindow();
            if (win != null) win.setLayout(panelTotalWidth(), -2);
        };

        modeBtn.setOnClickListener(view -> {
            boolean nextRadio = !music.isRadioMode();
            if (!nextRadio && !music.hasLocalTracks()) {
                if (GamingMusicLibrary.canRefresh(activity)) {
                    refreshLibrary();
                } else {
                    folderPickRequested = true;
                    GamingMusicLibrary.requestAudioPermission(activity);
                }
                return;
            }
            music.setRadioMode(nextRadio);
            if (!nextRadio && radioFetchCancel != null) {
                radioFetchCancel.cancel();
                radioFetchCancel = null;
                radioStationsLoading = false;
            }
            if (nextRadio && music.radioStations().isEmpty()) {
                queueOpen = true;
                loadRadioStationsAction[0].run();
            }
            applyQueueDrawerVisibility.run();
            refreshQueueAction.run();
            if (refreshAction != null) refreshAction.run();
            playbackChanged.run();
        });

        sleepBtn.setOnClickListener(view -> {
            long remMs = music.radioSleepRemainingMs();
            int curMin = remMs <= 0L ? 0 : (int) ((remMs + 59_999L) / 60_000L);
            int nextMin = curMin <= 0 ? 15 : curMin <= 15 ? 30 : curMin <= 30 ? 60 : 0;
            music.setRadioSleepMinutes(nextMin);
            Toast.makeText(activity, nextMin > 0 ? ("Sleep timer: " + nextMin + " min") : "Sleep timer off", Toast.LENGTH_SHORT).show();
            refreshNow();
        });

        fetchCoverBtn.setOnClickListener(view -> {
            if (music.isRadioMode()) {
                final RadioDirectory.Station st = music.activeRadioStation();
                if (st == null) {
                    Toast.makeText(activity, "Select a station first", Toast.LENGTH_SHORT).show();
                    return;
                }
                final android.content.Context appCtx = activity.getApplicationContext();
                DISK_WORKER.execute(() -> {
                    boolean saved = RadioDirectory.toggleFavorite(appCtx, st);
                    handler.post(() -> {
                        cachedFavStation = st;
                        cachedStationFav = saved;
                        favCacheDirty = false;
                        if (activity.isFinishing() || activity.isDestroyed()) return;
                        Toast.makeText(activity, saved ? "Saved to radio favorites" : "Removed from saved stations", Toast.LENGTH_SHORT).show();
                        if (!isActivePanel()) return;
                        if ("saved".equals(activeRadioPreset) && loadRadioStationsAction[0] != null) {
                            loadRadioStationsAction[0].run();
                        }
                        syncDeckForMode.run();
                    });
                });
                return;
            }
            fetchAllCovers();
        });

        refreshBtn.setOnClickListener(view -> {
            if (music.isRadioMode()) {
                showRadioSearchDialog(q -> {
                    String clean = q == null ? "" : q.replaceAll("\\s+", " ").trim();
                    radioSearchQuery = clean.isEmpty() ? null : clean;
                    loadRadioStationsAction[0].run();
                });
            } else {
                refreshLibrary();
            }
        });

        radioRefreshBtn.setOnClickListener(view -> {
            if (!music.isRadioMode()) return;
            radioForceRefreshNext[0] = true;
            if (loadRadioStationsAction[0] != null) loadRadioStationsAction[0].run();
        });

        folderBtn.setOnClickListener(view -> {
            if (music.isRadioMode()) {
                final android.content.Context appCtx = activity.getApplicationContext();
                showAddCustomStreamDialog((name, url) -> DISK_WORKER.execute(() -> {
                    RadioDirectory.Station added = RadioDirectory.addCustomStation(appCtx, name, url);
                    handler.post(() -> {
                        if (activity.isFinishing() || activity.isDestroyed()) return;
                        if (added == null) {
                            Toast.makeText(activity, "Enter a valid http:// or https:// stream URL", Toast.LENGTH_LONG).show();
                            return;
                        }
                        cachedFavStation = added;
                        cachedStationFav = true;
                        favCacheDirty = false;
                        activeRadioPreset = "saved";
                        radioSearchQuery = null;
                        radioFiltersApplied[0] = false;
                        prefs.edit().putString("gamingRadioPreset", "saved")
                                .putBoolean("gamingRadioFiltersApplied", false).apply();
                        if (!isActivePanel()) return;
                        music.playRadioStation(added);
                        if (loadRadioStationsAction[0] != null) loadRadioStationsAction[0].run();
                        playbackChanged.run();
                        if (refreshAction != null) refreshAction.run();
                    });
                }));
            } else {
                folderPickRequested = true;
                GamingMusicLibrary.chooseFolder(activity);
            }
        });

        stationActionsBtn.setOnClickListener(view -> {
            if (!music.isRadioMode()) return;
            int selected = queueList.getSelectedItemPosition();
            if (selected < 0 && lastSelectedQueuePos[0] >= 0 && lastSelectedQueuePos[0] < queueRadioStations[0].size()) {
                selected = lastSelectedQueuePos[0];
            }
            if (selected < 0) selected = queueActiveIdx[0];
            if (selected < 0 || selected >= queueRadioStations[0].size()) {
                showRadioStationActionsDialog(null, -1, queueList,
                        () -> { if (loadRadioStationsAction[0] != null) loadRadioStationsAction[0].run(); });
                return;
            }
            RadioDirectory.Station station = queueRadioStations[0].get(selected);
            showRadioStationActionsDialog(station, selected, queueList, stationActionsBtn,
                    () -> { if (loadRadioStationsAction[0] != null) loadRadioStationsAction[0].run(); });
        });

        shuffle.setOnClickListener(view -> {
            boolean nextShuffle = !prefs.getBoolean("gamingMusicShuffle", true);
            prefs.edit().putBoolean("gamingMusicShuffle", nextShuffle).apply();
            music.shuffleChanged();
            updateShuffleLook.run();
        });
        repeat.setOnClickListener(view -> {
            music.cycleRepeatMode();
            updateRepeatLook.run();
        });
        queueBtn.setOnClickListener(view -> {
            queueOpen = !queueOpen;
            applyQueueDrawerVisibility.run();
            if (queueOpen) {
                if (queueList.getCount() > 0) queueList.post(queueList::requestFocus);
                else if (music.isRadioMode()) filterChip.post(filterChip::requestFocus);
                else refreshBtn.post(refreshBtn::requestFocus);
            } else {
                queueBtn.requestFocus();
            }
        });

        updateShuffleLook.run();
        updateRepeatLook.run();
        styleQueueToggle.run();
        syncDeckForMode.run();
        applyQueueDrawerVisibility.run();

        final int[] lastMetaTrack = {-1};
        final int[] lastLocalRealTrackIdx = {music.trackIndex()};
        final boolean[] lastRadioMode = {music.isRadioMode()};
        final int[] lastTrackCount = {music.trackCount()};
        final RadioDirectory.Station[] lastActiveStation = {music.activeRadioStation()};
        final String[] lastRadioArtKey = {""};
        final String[] lastRadioArtReqKey = {""};
        final Bitmap[] lastAppliedCover = {null};
        final int[] lastDotColor = {0};
        final boolean[] lastLoading = {music.loading()};
        final String[] lastTitle = {music.title()};
        final String[] lastIcyNow = {music.isRadioMode() ? music.radioNowPlaying() : null};
        final boolean[] lastGlobalTheme = {initialGlobalTheme};
        final int[] lastFocusState = {-1};
        final Runnable onRadioArtReady = () -> handler.post(() -> {
            if (!closed && dialog == created && created.isShowing() && refreshAction != null) refreshAction.run();
        });
        final Runnable onTrackMetaReady = () -> handler.post(() -> {
            if (!closed && dialog == created && created.isShowing() && refreshAction != null) refreshAction.run();
        });
        Runnable refresh = new Runnable() {
            @Override public void run() {
                handler.removeCallbacks(this);
                if (closed || dialog != created || !created.isShowing()) return;
                boolean radio = music.isRadioMode();
                int trackCount = music.trackCount();
                if (radio != lastRadioMode[0] || trackCount != lastTrackCount[0]) {
                    lastRadioMode[0] = radio;
                    lastTrackCount[0] = trackCount;
                    syncDeckForMode.run();
                    refreshQueueAction.run();
                }

                boolean playing = music.playing();
                boolean loadingNow = music.loading();
                boolean radioBuffering = radio && music.radioBuffering();
                String trackTitle = music.title();
                String icyNow = radio ? music.radioNowPlaying() : null;
                boolean playbackMetaChanged = playing != lastPlaying
                        || loadingNow != lastLoading[0]
                        || !TextUtils.equals(trackTitle, lastTitle[0])
                        || !TextUtils.equals(icyNow, lastIcyNow[0]);
                if (playing != lastPlaying && queueOpen) {
                    queueAdapter.notifyDataSetChanged();
                }
                if (playbackMetaChanged) {
                    lastPlaying = playing;
                    lastLoading[0] = loadingNow;
                    lastTitle[0] = trackTitle;
                    lastIcyNow[0] = icyNow;
                    playbackChanged.run();
                }
                boolean radioRetry = radio && music.radioRetryAvailable();
                String targetPlayText = radioRetry ? "↻" : "";
                if (!targetPlayText.contentEquals(play.getText())) play.setText(targetPlayText);
                playPauseIcon.setMode(!radioRetry, playing || radioBuffering, radioBuffering || loadingNow, motion);
                String playDescription = radioRetry ? "Retry radio stream"
                        : radio ? (playing || radioBuffering ? "Pause radio" : "Play radio")
                        : (playing ? "Pause music" : "Play music");
                if (!playDescription.contentEquals(play.getContentDescription()))
                    play.setContentDescription(playDescription);

                int idx = music.trackIndex();
                RadioDirectory.Station station = radio ? music.activeRadioStation() : null;
                GamingMusicPlayer.TrackMeta meta = radio ? null : music.trackMeta(idx);
                if (!radio && meta == null) music.loadTrackMeta(idx, onTrackMetaReady);
                if (radio && station != null) {
                    String artReqKey = station.id + "|" + station.favicon;
                    if (!artReqKey.equals(lastRadioArtReqKey[0])) {
                        lastRadioArtReqKey[0] = artReqKey;
                        music.loadRadioArtwork(station, onRadioArtReady);
                    }
                } else {
                    lastRadioArtReqKey[0] = "";
                }

                if (!trackTitle.contentEquals(title.getText())) {
                    if (title.getText().length() > 0 && motion) {
                        title.animate().cancel();
                        title.setAlpha(0f);
                        title.setTranslationY(dp(3));
                        title.setText(trackTitle);
                        title.animate().alpha(1f).translationY(0f).setDuration(160).setInterpolator(DRAWER_EASE).start();
                    } else {
                        title.setText(trackTitle);
                    }
                }

                String radioErr = radio ? music.radioError() : null;
                String subText = radio
                        ? (radioErr != null ? radioErr
                                : (icyNow != null && !icyNow.isEmpty()
                                        ? "♪ " + icyNow + (station != null && !station.subtitle().isEmpty() ? "  ·  " + station.subtitle() : "")
                                        : (station != null ? station.subtitle() : "Browse India, Lo-Fi, Hindi, Synth & more")))
                        : buildSubtitle(meta);
                if (!subText.contentEquals(subtitle.getText())) subtitle.setText(subText);

                long sleepLeftMs = music.radioSleepRemainingMs();
                long sleepMins = sleepLeftMs > 0L ? Math.max(1L, (sleepLeftMs + 59_999L) / 60_000L) : 0L;
                String sleepText = sleepMins > 0L ? "☾ " + sleepMins + "m" : "☾";
                if (!sleepText.contentEquals(sleepBtn.getText())) {
                    sleepBtn.setText(sleepText);
                    sleepBtn.setContentDescription(sleepMins > 0L
                            ? "Sleep timer: " + sleepMins + " minutes remaining. Select to cycle."
                            : "Sleep timer off. Select to cycle.");
                }
                int baseAccent = baseThemeAccent();
                boolean globalThemeActive = isGlobalThemeActive();
                boolean globalThemeChanged = globalThemeActive != lastGlobalTheme[0];
                lastGlobalTheme[0] = globalThemeActive;
                int rawAccent = globalThemeActive
                        ? baseAccent
                        : (radio
                                ? radioFallbackAccent(music.radioAccentColor(), activeRadioPreset, station, baseAccent, false)
                                : (meta != null && meta.accentColor != DEFAULT_ACCENT ? meta.accentColor : baseAccent));
                int nextAccent = globalThemeActive ? rawAccent : clampThemeAccent(rawAccent);
                if (accentHolder[0] != nextAccent) {
                    accentHolder[0] = nextAccent;
                    shellGlow.setColors(new int[]{
                            (nextAccent & 0x00FFFFFF) | 0x44000000,
                            (nextAccent & 0x00FFFFFF) | 0x16000000,
                            0x00000000
                    });
                    artNeonRim.setBeamColors(nextAccent, accentSecondaryColor(nextAccent));
                    artBg.setColors(accentBoxGradient(nextAccent));
                    boolean hasAppliedCover = lastAppliedCover[0] != null && !lastAppliedCover[0].isRecycled();
                    artBg.setStroke(Math.max(1, dp(1)), (nextAccent & 0x00FFFFFF) | (hasAppliedCover ? 0xB3000000 : 0xA6000000));
                    drawerDivider.setBackgroundColor((nextAccent & 0x00FFFFFF) | 0x38000000);
                    progress.setColors(nextAccent, accentHighlightColor(nextAccent));
                    playPauseIcon.setAccent(nextAccent);
                    volumeMuteIcon.setAccent(nextAccent);
                    styleMuteBtn.run();
                    if (volumeTrack != null) volumeTrack.setColors(accentSliderGradient(nextAccent));
                    refreshPlayButton.run();
                    updateShuffleLook.run();
                    updateRepeatLook.run();
                    styleQueueToggle.run();
                    styleModePill.run();
                    styleGenreChips.run();
                    styleSmartChips.run();
                    if (queueOpen) queueAdapter.notifyDataSetChanged();
                }
                int sleepColor = sleepLeftMs > 0L ? accentHolder[0] : 0xFFE6F4FF;
                if (sleepBtn.getCurrentTextColor() != sleepColor) sleepBtn.setTextColor(sleepColor);

                Bitmap cover = radio ? music.radioArtwork() : (meta != null ? meta.artwork : null);
                String radioArtToken = station != null ? station.id : "";
                boolean coverChanged = radio
                        ? (cover != lastAppliedCover[0] || !radioArtToken.equals(lastRadioArtKey[0]))
                        : (cover != lastAppliedCover[0] || lastMetaTrack[0] != idx);
                boolean artChanged = coverChanged || globalThemeChanged;
                if (artChanged) {
                    lastAppliedCover[0] = cover;
                    lastMetaTrack[0] = idx;
                    lastRadioArtKey[0] = radioArtToken;
                    if (cover != null && !cover.isRecycled()) {
                        Drawable currentCover = coverImage.getDrawable();
                        if (currentCover instanceof RoundedCoverDrawable) {
                            ((RoundedCoverDrawable) currentCover).setBitmap(cover);
                        } else {
                            coverImage.setImageDrawable(new RoundedCoverDrawable(cover, artRadius, 255, false));
                        }
                        coverImage.setVisibility(View.VISIBLE);
                        artBg.setStroke(Math.max(1, dp(1)), (nextAccent & 0x00FFFFFF) | 0xB3000000);
                        if (motion && coverChanged) {
                            coverImage.animate().cancel();
                            coverImage.setAlpha(0f);
                            coverImage.animate().alpha(1f).setDuration(180).start();
                        }
                    } else {
                        coverImage.setImageDrawable(null);
                        coverImage.setVisibility(View.GONE);
                        artBg.setStroke(Math.max(1, dp(1)), (nextAccent & 0x00FFFFFF) | 0xA6000000);
                    }
                }

                boolean hasCoverArt = cover != null && !cover.isRecycled();
                int localPlaceholderVisibility = !hasCoverArt && !radio ? View.VISIBLE : View.GONE;
                if (localArtPlaceholder.getVisibility() != localPlaceholderVisibility)
                    localArtPlaceholder.setVisibility(localPlaceholderVisibility);
                float placeholderAlpha = playing ? 1f : 0.58f;
                if (Math.abs(localArtPlaceholder.getAlpha() - placeholderAlpha) > 0.01f) {
                    if (motion && localPlaceholderVisibility == View.VISIBLE) {
                        localArtPlaceholder.animate().cancel();
                        localArtPlaceholder.animate().alpha(placeholderAlpha).setDuration(180).start();
                    } else {
                        localArtPlaceholder.setAlpha(placeholderAlpha);
                    }
                }
                int radioPlaceholderVisibility = !hasCoverArt && radio ? View.VISIBLE : View.GONE;
                if (radioArtPlaceholder.getVisibility() != radioPlaceholderVisibility)
                    radioArtPlaceholder.setVisibility(radioPlaceholderVisibility);
                radioArtPlaceholder.setState(playing, radio && music.loading(), nextAccent);

                boolean activeChanged = radio
                        ? !RadioDirectory.sameStation(lastActiveStation[0], station)
                        : lastLocalRealTrackIdx[0] != idx;
                lastActiveStation[0] = station;
                lastLocalRealTrackIdx[0] = idx;
                if (queueOpen && activeChanged) refreshQueueAction.run();

                artNeonRim.setAnimationEnabled(motion && !videoWallpaperActive(), playing || music.loading());

                int nextDotColor = !radio && fetchingCovers ? 0xFF7BE4FF
                        : music.loading() ? 0xFFFFCC66
                        : radioErr != null ? 0xFFFF7A7A
                        : playing ? (radio ? 0xFF75F5B8 : accentHolder[0]) : 0x70FFFFFF;
                if (lastDotColor[0] != nextDotColor) {
                    lastDotColor[0] = nextDotColor;
                    dotBg.setColor(nextDotColor);
                }
                boolean wantDotPulse = motion && !DetoxSmartEngine.isLowRamDevice(activity) && !videoWallpaperActive()
                        && radio && (playing || music.loading());
                if (wantDotPulse && !statusDotPulse.isStarted()) {
                    statusDotPulse.start();
                } else if (!wantDotPulse) {
                    if (statusDotPulse.isStarted()) statusDotPulse.cancel();
                    if (statusDot.getAlpha() != 1f) statusDot.setAlpha(1f);
                    if (statusDot.getScaleX() != 1f) statusDot.setScaleX(1f);
                    if (statusDot.getScaleY() != 1f) statusDot.setScaleY(1f);
                }
                String statusText;
                if (radio) {
                    boolean radioEnabled = prefs.getBoolean("gamingMusicEnabled", true);
                    boolean stationInList = station != null
                            && idx >= 0 && idx < queueRadioStations[0].size()
                            && RadioDirectory.sameStation(station, queueRadioStations[0].get(idx));
                    statusText = (!radioEnabled ? "RADIO OFF"
                            : station == null ? "CHOOSE STATION"
                            : radioBuffering ? "BUFFERING"
                            : playing ? "LIVE RADIO"
                            : music.loading() ? (radioErr != null ? "RECONNECTING" : "CONNECTING")
                            : radioRetry ? "OFFLINE · SELECT RETRY"
                            : radioErr != null ? "STREAM OFFLINE" : "RADIO READY")
                            + (trackCount > 1 && stationInList ? "  ·  " + (idx + 1) + " / " + trackCount : "");
                } else {
                    statusText = fetchingCovers && coverProgressText != null
                            ? coverProgressText
                            : (music.loading() ? "PREPARING" : !prefs.getBoolean("gamingMusicEnabled", true)
                                    ? "MUSIC OFF" : playing ? "NOW PLAYING" : "PAUSED")
                                    + (trackCount > 1 ? "  ·  " + (idx + 1) + " / " + trackCount : "");
                }
                lastPlaybackStatus[0] = statusText;
                if (activeHeaderHint[0] == null && !statusText.contentEquals(state.getText())) state.setText(statusText);

                if (radio) {
                    boolean connecting = music.loading();
                    boolean tsReady = music.radioTimeshiftActive() && music.radioTimeshiftBufferedSeconds() >= 5;
                    int lagSec = tsReady ? music.radioTimeshiftLagSeconds() : 0;
                    int bufSec = tsReady ? music.radioTimeshiftBufferedSeconds() : 0;
                    boolean showLiveBtn = tsReady && lagSec > 2;
                    if (!tsReady && (radioRewindBtn.hasFocus() || radioLiveBtn.hasFocus() || progress.hasFocus())) {
                        play.requestFocus();
                    } else if (!showLiveBtn && radioLiveBtn.hasFocus()) {
                        progress.requestFocus();
                    }
                    int nextFocusState = tsReady ? (showLiveBtn ? 3 : 2) : 1;
                    if (lastFocusState[0] != nextFocusState) {
                        int prevState = lastFocusState[0];
                        lastFocusState[0] = nextFocusState;
                        radioRewindBtn.setVisibility(tsReady ? View.VISIBLE : View.GONE);
                        radioLiveBtn.setVisibility(showLiveBtn ? View.VISIBLE : View.GONE);
                        progress.setFocusable(tsReady);
                        progress.setFocusableInTouchMode(tsReady);
                        progress.setNextFocusLeftId(tsReady ? radioRewindBtn.getId() : progress.getId());
                        progress.setNextFocusRightId(showLiveBtn ? radioLiveBtn.getId() : progress.getId());
                        boolean prevTsReady = prevState == 2 || prevState == 3;
                        if (prevState == -1 || prevState == 0 || prevTsReady != tsReady) {
                            int headerDownId = tsReady ? progress.getId() : play.getId();
                            modeBtn.setNextFocusDownId(headerDownId);
                            fetchCoverBtn.setNextFocusDownId(headerDownId);
                            sleepBtn.setNextFocusDownId(headerDownId);
                            eqBtn.setNextFocusDownId(headerDownId);
                            closeBtn.setNextFocusDownId(headerDownId);
                            for (TextView btn : deckButtons) {
                                btn.setNextFocusUpId(tsReady ? progress.getId() : modeBtn.getId());
                            }
                        }
                    }
                    progress.setRadioState(playing, connecting, tsReady,
                            music.radioTimeshiftBufferFraction(), music.radioTimeshiftPosFraction());
                    String elText = playing ? (tsReady ? DetoxAudioSmartPolicy.formatLagLabel(lagSec) : "● LIVE")
                            : connecting ? (radioErr != null ? "RECONNECTING" : "BUFFERING")
                            : radioRetry ? "RETRY"
                            : radioErr != null ? "OFFLINE"
                            : station == null ? "NO STATION"
                            : !prefs.getBoolean("gamingMusicEnabled", true) ? "RADIO OFF" : "READY";
                    if (!elText.contentEquals(elapsed.getText())) elapsed.setText(elText);
                    int elColor = playing ? (lagSec > 2 ? 0xFFFFD86B : 0xFF75F5B8) : 0xFFD8EDF8;
                    if (elapsed.getCurrentTextColor() != elColor) elapsed.setTextColor(elColor);
                    String codecLabel = tsReady && bufSec >= 5
                            ? "BUF " + time(bufSec * 1000)
                            : (station != null && !station.codec.isEmpty()
                                    ? station.codec + (station.bitrate > 0 ? " " + station.bitrate + "k" : "")
                                    : "STREAM");
                    if (!codecLabel.contentEquals(duration.getText())) duration.setText(codecLabel);
                } else {
                    if (lastFocusState[0] != 0) {
                        lastFocusState[0] = 0;
                        radioRewindBtn.setVisibility(View.GONE);
                        radioLiveBtn.setVisibility(View.GONE);
                        progress.setFocusable(true);
                        progress.setFocusableInTouchMode(true);
                        progress.setNextFocusLeftId(progress.getId());
                        progress.setNextFocusRightId(progress.getId());
                        modeBtn.setNextFocusDownId(progress.getId());
                        fetchCoverBtn.setNextFocusDownId(progress.getId());
                        sleepBtn.setNextFocusDownId(progress.getId());
                        eqBtn.setNextFocusDownId(progress.getId());
                        closeBtn.setNextFocusDownId(progress.getId());
                        for (TextView btn : deckButtons) {
                            btn.setNextFocusUpId(progress.getId());
                        }
                    }
                    if (elapsed.getCurrentTextColor() != 0xFFD8EDF8) elapsed.setTextColor(0xFFD8EDF8);
                    int durationMs = music.durationMillis(), position = music.positionMillis();
                    progress.setTrack(activity, music.currentTrackKey(), music.currentTrackUri());
                    progress.setLocalState(position, durationMs, playing);
                    String elText = music.loading() ? "0:00" : time(position);
                    if (!elText.contentEquals(elapsed.getText())) elapsed.setText(elText);
                    String durText = durationMs > 0 ? time(durationMs) : "—:—";
                    if (!durText.contentEquals(duration.getText())) duration.setText(durText);
                }
                int currentVolume = Math.max(0, Math.min(100, prefs.getInt("gamingMusicVolume", 25)));
                if (currentVolume > 0) lastNonZeroVolume[0] = currentVolume;
                MusicRadioWatchdog.ensureSeekBarLevelSynced(activity, volume, currentVolume);
                volumeMuteIcon.setVolumeLevel(currentVolume, motion);
                String muteDesc = currentVolume == 0 ? "Unmute music volume" : "Mute music volume";
                if (!muteDesc.contentEquals(volumeMuteBtn.getContentDescription())) volumeMuteBtn.setContentDescription(muteDesc);
                String volText = currentVolume + "%";
                if (!volText.contentEquals(volumeValue.getText())) volumeValue.setText(volText);
                if (radio) {
                    boolean favNow = isStationFavoriteCached(station);
                    String starGlyph = favNow ? "★" : "☆";
                    int starColor = favNow ? 0xFFFFD86B : Color.WHITE;
                    if (!starGlyph.contentEquals(fetchCoverBtn.getText())) fetchCoverBtn.setText(starGlyph);
                    if (fetchCoverBtn.getCurrentTextColor() != starColor) fetchCoverBtn.setTextColor(starColor);
                }
                handler.postDelayed(this, radio ? (music.loading() ? 500L : 900L) : (playing || music.loading() ? 450L : 750L));
            }
        };
        refreshAction = refresh;

        progress.setOnKeyListener((view, key, event) -> {
            if (key != KeyEvent.KEYCODE_DPAD_LEFT && key != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            boolean radio = music.isRadioMode();
            if (radio && !music.radioTimeshiftActive()) return false;
            if (radio) {
                int durMs = Math.max(0, music.durationMillis());
                int bufSec = Math.max(0, music.radioTimeshiftBufferedSeconds());
                int lagSec = Math.max(0, music.radioTimeshiftLagSeconds());
                if (key == KeyEvent.KEYCODE_DPAD_LEFT && bufSec <= lagSec + 2) return false;
                if (key == KeyEvent.KEYCODE_DPAD_RIGHT && (lagSec <= 2 || (durMs > 0 && music.positionMillis() >= durMs))) return false;
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                int stepMs = radio
                        ? (DetoxAudioSmartPolicy.TIMESHIFT_STEP_SEC * 1000)
                        : 10_000;
                music.seekBy(key == KeyEvent.KEYCODE_DPAD_RIGHT ? stepMs : -stepMs);
                refresh.run();
            }
            return true;
        });

        DetoxDialogStyle.prepareEntrance(created);
        created.setOnShowListener(ignored -> {
            styleAndPosition(created);
            cardShell.post(() -> DetoxDialogStyle.animateEntrance(created));
        });
        created.setOnKeyListener((d, key, event) -> {
            if (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_BUTTON_B) {
                if (event.getAction() == KeyEvent.ACTION_UP && event.getRepeatCount() == 0) {
                    if (queueOpen) {
                        queueOpen = false;
                        applyQueueDrawerVisibility.run();
                        queueBtn.requestFocus();
                    } else {
                        dismissAndReturn(onBack);
                    }
                }
                return true;
            }
            if (event.getAction() != KeyEvent.ACTION_UP || event.getRepeatCount() != 0) return false;
            if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                togglePlayback();
                return true;
            }
            if (key == KeyEvent.KEYCODE_MEDIA_PLAY) {
                if (!music.playing() && !music.loading()) togglePlayback();
                return true;
            }
            if (key == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                if (music.playing() || music.loading()) togglePlayback();
                return true;
            }
            if (key == KeyEvent.KEYCODE_MEDIA_NEXT) {
                music.next();
                refreshNow();
                return true;
            }
            if (key == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                music.previous();
                refreshNow();
                return true;
            }
            if (key == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
                music.seekBy(10_000);
                refreshNow();
                return true;
            }
            if (key == KeyEvent.KEYCODE_MEDIA_REWIND) {
                music.seekBy(-10_000);
                refreshNow();
                return true;
            }
            return false;
        });
        if (activeThemeListener != null) {
            try { prefs.unregisterOnSharedPreferenceChangeListener(activeThemeListener); } catch (Exception ignored) {}
            activeThemeListener = null;
        }
        final SharedPreferences.OnSharedPreferenceChangeListener autoThemeListener = (sp, key) -> {
            if ("detoxGlobalTheme".equals(key) || "detoxGlobalThemeActive".equals(key) || "homePremiumTheme".equals(key)) {
                handler.post(this::refreshNow);
            }
        };
        activeThemeListener = autoThemeListener;
        prefs.registerOnSharedPreferenceChangeListener(autoThemeListener);

        created.setOnDismissListener(d -> {
            if (activeThemeListener == autoThemeListener) activeThemeListener = null;
            prefs.unregisterOnSharedPreferenceChangeListener(autoThemeListener);
            handler.removeCallbacks(refresh);
            if (statusDotPulse.isStarted()) statusDotPulse.cancel();
            playPauseIcon.stop();
            volumeMuteIcon.stop();
            artNeonRim.stop();
            if (dialog == created) {
                stopArtRimAction = null;
                dismissChildDialogs();
                if (radioFetchCancel != null) {
                    radioFetchCancel.cancel();
                    radioFetchCancel = null;
                }
                radioStationsLoading = false;
                radioSearchQuery = null;
                radioListStatusText = null;
                dialog = null;
                refreshAction = null;
                refreshQueueAction = null;
            }
            CompanionInput.clearDialog(created);
        });

        dialog = created;
        Window preWindow = created.getWindow();
        if (preWindow != null) {
            preWindow.setBackgroundDrawable(DetoxDialogStyle.menuSurface(shellRadius, dp(1)));
            preWindow.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
            WindowManager.LayoutParams preParams = preWindow.getAttributes();
            preParams.x = 0;
            preParams.y = bottomOffset();
            preWindow.setAttributes(preParams);
            preWindow.setLayout(panelTotalWidth(), -2);
        }
        try {
            created.show();
        } catch (RuntimeException err) {
            if (activeThemeListener == autoThemeListener) activeThemeListener = null;
            prefs.unregisterOnSharedPreferenceChangeListener(autoThemeListener);
            artNeonRim.stop();
            if (dialog == created) dialog = null;
            return;
        }
        CompanionInput.dialog(created);
        if (music.isRadioMode() && music.activeRadioStation() == null) {
            if (radioFiltersApplied[0]) {
                filterChip.requestFocus();
            } else {
                TextView presetFocus = null;
                for (TextView chip : genreChips) {
                    if (String.valueOf(chip.getTag()).equals(activeRadioPreset)) {
                        presetFocus = chip;
                        break;
                    }
                }
                if (presetFocus != null) presetFocus.requestFocus();
                else if (!genreChips.isEmpty()) genreChips.get(0).requestFocus();
                else filterChip.requestFocus();
            }
        } else {
            play.requestFocus();
        }
        lastPlaying = music.playing();
        playbackChanged.run();
        refresh.run();
    }

    /** Loads and progressively downsamples the bundled 3D radio icon for sharp TV pill rendering. */
    private Drawable loadRadio3dIconDrawable(int targetPx) {
        int size = Math.max(16, targetPx);
        Bitmap bmp = cachedRadio3dBitmap;
        if (bmp == null || bmp.isRecycled() || cachedRadio3dPx != size) {
            try (InputStream boundsIn = activity.getAssets().open("ui/3dicons/radio-dynamic-color.png")) {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeStream(boundsIn, null, bounds);
                int sample = 1;
                int bw = bounds.outWidth, bh = bounds.outHeight;
                while (bw / (sample * 2) >= size && bh / (sample * 2) >= size) {
                    sample *= 2;
                }
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inScaled = false;
                opts.inSampleSize = sample;
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                Bitmap src;
                try (InputStream in = activity.getAssets().open("ui/3dicons/radio-dynamic-color.png")) {
                    src = BitmapFactory.decodeStream(in, null, opts);
                }
                if (src == null) return null;
                Bitmap cur = src;
                int w = src.getWidth(), h = src.getHeight();
                while (w / 2 > size && h / 2 > size) {
                    int nw = Math.max(size, w / 2), nh = Math.max(size, h / 2);
                    Bitmap next = Bitmap.createScaledBitmap(cur, nw, nh, true);
                    if (cur != src && cur != next) cur.recycle();
                    cur = next;
                    w = nw;
                    h = nh;
                }
                Bitmap scaled = (w == size && h == size) ? cur : Bitmap.createScaledBitmap(cur, size, size, true);
                if (cur != scaled) cur.recycle();
                if (src != scaled) src.recycle();
                cachedRadio3dBitmap = scaled;
                cachedRadio3dPx = size;
                bmp = scaled;
            } catch (Exception ignored) {
                return null;
            }
        }
        BitmapDrawable drawable = new BitmapDrawable(activity.getResources(), bmp);
        drawable.setFilterBitmap(true);
        drawable.setDither(true);
        drawable.setAntiAlias(true);
        return drawable;
    }

    /** Loads and downsamples a bundled 3D UI icon asset for standalone Rudra Radio. */
    private Drawable loadBundled3dIconDrawable(String assetPath, int targetPx) {
        int size = Math.max(16, targetPx);
        try (InputStream boundsIn = activity.getAssets().open(assetPath)) {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(boundsIn, null, bounds);
            int sample = 1;
            int bw = bounds.outWidth, bh = bounds.outHeight;
            while (bw / (sample * 2) >= size && bh / (sample * 2) >= size) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inScaled = false;
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap src;
            try (InputStream in = activity.getAssets().open(assetPath)) {
                src = BitmapFactory.decodeStream(in, null, opts);
            }
            if (src == null) return null;
            Bitmap scaled = (src.getWidth() == size && src.getHeight() == size)
                    ? src : Bitmap.createScaledBitmap(src, size, size, true);
            if (src != scaled) src.recycle();
            BitmapDrawable drawable = new BitmapDrawable(activity.getResources(), scaled);
            drawable.setFilterBitmap(true);
            drawable.setDither(true);
            drawable.setAntiAlias(true);
            return drawable;
        } catch (Exception ignored) {
            return null;
        }
    }

    private String buildSubtitle(GamingMusicPlayer.TrackMeta meta) {
        if (meta == null) return "Local Audio";
        boolean hasArtist = meta.artist != null && !meta.artist.isEmpty();
        boolean hasAlbum = meta.album != null && !meta.album.isEmpty();
        if (hasArtist && hasAlbum) return meta.artist + "  ·  " + meta.album;
        if (hasArtist) return meta.artist;
        if (hasAlbum) return meta.album;
        return "Local Audio";
    }

    private boolean motionEnabled() {
        return TvMotionPolicy.motionAllowed(prefs.getBoolean("gamingMotion", true),
                prefs.contains("launcherMotionPreset"), prefs.getInt("launcherMotionPreset", 0),
                prefs.getInt("launcherAnimationMode", 0),
                Build.VERSION.SDK_INT < 26 || android.animation.ValueAnimator.areAnimatorsEnabled());
    }

    private boolean isGlobalThemeActive() {
        return prefs.getBoolean("detoxGlobalThemeActive", false);
    }

    private int baseThemeAccent() {
        return isGlobalThemeActive() ? DetoxThemeEngine.accent(activity) : DEFAULT_ACCENT;
    }

    private int radioFallbackAccent(int artworkAccent, String presetKey, RadioDirectory.Station station,
                                    int fallbackAccent, boolean globalThemeActive) {
        if (globalThemeActive) return fallbackAccent;
        if (artworkAccent != DEFAULT_ACCENT) return artworkAccent;
        String key = presetKey == null ? "" : presetKey.toLowerCase(Locale.ROOT);
        if ("india".equals(key)) return 0xFFFFB469;
        if ("lofi".equals(key)) return 0xFFB892FF;
        if ("hindi".equals(key)) return 0xFFFF7EA8;
        if ("chill".equals(key)) return 0xFF5CE1E6;
        if ("synthwave".equals(key)) return 0xFFF472B6;
        if ("jazz".equals(key)) return 0xFFFBBF24;
        if ("news".equals(key)) return 0xFF7DD3FC;
        if ("saved".equals(key) || (station != null && station.custom)) return 0xFF67E8F9;
        return fallbackAccent;
    }

    private static int clampThemeAccent(int accent) {
        float[] hsv = new float[3];
        Color.colorToHSV(accent, hsv);
        hsv[1] = Math.max(0.42f, Math.min(0.82f, hsv[1]));
        hsv[2] = Math.max(0.76f, Math.min(0.96f, hsv[2]));
        return Color.HSVToColor(hsv);
    }

    private static int accentSecondaryColor(int accent) {
        float[] hsv = new float[3];
        Color.colorToHSV(accent, hsv);
        hsv[0] = (hsv[0] + 52f) % 360f;
        hsv[1] = Math.max(0.55f, hsv[1]);
        hsv[2] = Math.max(0.75f, hsv[2]);
        return Color.HSVToColor(hsv);
    }

    private static int accentHighlightColor(int accent) {
        float[] hsv = new float[3];
        Color.colorToHSV(accent, hsv);
        hsv[0] = (hsv[0] + 28f) % 360f;
        hsv[1] = Math.max(0.28f, hsv[1] * 0.58f);
        hsv[2] = Math.min(1f, Math.max(0.92f, hsv[2] + 0.16f));
        return Color.HSVToColor(hsv);
    }

    private static int[] accentSliderGradient(int accent) {
        float[] hsv = new float[3];
        Color.colorToHSV(accent, hsv);
        int start = Color.HSVToColor(new float[]{hsv[0], Math.min(0.92f, Math.max(0.55f, hsv[1])), 0.48f});
        int mid = accent;
        int end = accentHighlightColor(accent);
        return new int[]{start, mid, end};
    }

    private int[] accentBoxGradient(int accent) {
        float[] hsv = new float[3];
        Color.colorToHSV(accent, hsv);
        float secondaryHue = (hsv[0] + 44f) % 360f;
        int start = Color.HSVToColor(new float[]{hsv[0], Math.min(0.82f, Math.max(0.45f, hsv[1])), 0.78f});
        int end = Color.HSVToColor(new float[]{secondaryHue, 0.68f, 0.56f});
        return new int[]{start, end};
    }

    private GradientDrawable createGlowDrawable(int accent, int radiusPx) {
        GradientDrawable glow = new GradientDrawable();
        glow.setShape(GradientDrawable.RECTANGLE);
        glow.setCornerRadius(radiusPx);
        glow.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        glow.setGradientRadius(dp(300));
        glow.setGradientCenter(0.24f, 0.25f);
        glow.setColors(new int[]{(accent & 0x00FFFFFF) | 0x52000000, (accent & 0x00FFFFFF) | 0x1E000000, 0x00000000});
        return glow;
    }

    private void styleTogglePill(TextView button, boolean active, int accent) {
        boolean focused = button.hasFocus();
        boolean highContrast = prefs.getBoolean("highContrastFocus", false);
        button.setBackground(DetoxDialogStyle.menuRow(focused, highContrast, dp(10)));
        button.setTextColor(focused ? Color.WHITE : (active ? accent : 0x7AFFFFFF));
    }

    private void animateControlScale(View view, boolean focused, boolean motion) {
        if (!motion) return;
        view.animate().cancel();
        float target = focused ? 1.07f : 1f;
        view.animate().scaleX(target).scaleY(target).setDuration(120).setInterpolator(DRAWER_EASE).start();
    }

    private void styleHeroPlay(TextView play, GradientDrawable circle, LayerDrawable layerBg, boolean focused, int accent) {
        int fill = focused ? ((accent & 0x00FFFFFF) | 0x6A000000) : 0x24FFFFFF;
        int stroke = focused ? 0xFFFFFFFF : ((accent & 0x00FFFFFF) | 0x80000000);
        circle.setColor(fill);
        circle.setStroke(dp(focused ? 2 : 1), stroke);
        if (play.getBackground() != layerBg) play.setBackground(layerBg);
        play.setTextColor(Color.WHITE);
    }

    private void applyHeaderMiniPillStyle(GradientDrawable bg, boolean focused) {
        boolean highContrast = prefs.getBoolean("highContrastFocus", false);
        bg.setCornerRadius(dp(10));
        if (focused) {
            bg.setColor(highContrast ? 0x55FFFFFF : 0x3AFFFFFF);
            bg.setStroke(Math.max(1, dp(highContrast ? 2 : 1)), highContrast ? Color.WHITE : 0xE6BDF6FF);
        } else {
            bg.setColor(0x16FFFFFF);
            bg.setStroke(Math.max(1, dp(1)), 0x26FFFFFF);
        }
    }

    private GradientDrawable headerMiniPillBackground(boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        applyHeaderMiniPillStyle(bg, focused);
        return bg;
    }

    private TextView miniActionPill(String glyph, String description, Runnable action) {
        return miniActionPill(glyph, description, action, true);
    }

    private TextView miniActionPill(String glyph, String description, Runnable action, boolean attachDefaultFocus) {
        TextView btn = new TextView(activity);
        btn.setId(View.generateViewId());
        btn.setText(glyph);
        btn.setTextColor(Color.WHITE);
        btn.setGravity(Gravity.CENTER);
        btn.setContentDescription(description);
        btn.setFocusable(true);
        btn.setClickable(true);
        MenuTypography.set(btn, false, 13 * activity.getResources().getDisplayMetrics().scaledDensity);
        final GradientDrawable pillBg = headerMiniPillBackground(false);
        btn.setBackground(pillBg);
        if (attachDefaultFocus) {
            boolean motion = motionEnabled();
            btn.setOnFocusChangeListener((v, focused) -> {
                applyHeaderMiniPillStyle(pillBg, focused);
                animateControlScale(btn, focused, motion);
            });
        }
        if (action != null) btn.setOnClickListener(v -> action.run());
        btn.setOnKeyListener((v, key, event) -> {
            if (key != KeyEvent.KEYCODE_BUTTON_A) return false;
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) v.performClick();
            return true;
        });
        DetoxPointerFocus.install(btn);
        return btn;
    }

    private TextView control(String glyph, String description, Runnable action, boolean attachDefaultFocus) {
        boolean motion = motionEnabled();
        TextView button = new TextView(activity);
        button.setText(glyph);
        button.setTextColor(Color.WHITE);
        MenuTypography.set(button, false, 16 * activity.getResources().getDisplayMetrics().scaledDensity);
        button.setId(View.generateViewId());
        button.setContentDescription(description);
        button.setGravity(Gravity.CENTER);
        button.setFocusable(true);
        button.setClickable(true);
        button.setBackground(DetoxDialogStyle.menuRow(false, prefs.getBoolean("highContrastFocus", false), dp(10)));
        if (attachDefaultFocus) {
            button.setOnFocusChangeListener((view, focused) -> {
                button.setBackground(DetoxDialogStyle.menuRow(focused, prefs.getBoolean("highContrastFocus", false), dp(10)));
                animateControlScale(button, focused, motion);
            });
        }
        if (action != null) button.setOnClickListener(view -> action.run());
        button.setOnKeyListener((view, key, event) -> {
            if (key != KeyEvent.KEYCODE_BUTTON_A) return false;
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) view.performClick();
            return true;
        });
        DetoxPointerFocus.install(button);
        return button;
    }

    private void togglePlayback() {
        boolean shouldPlay = !(music.playing() || music.loading() || music.radioBuffering());
        boolean retryingRadio = shouldPlay && music.radioRetryAvailable();
        if (shouldPlay && music.isRadioMode()
                && music.activeRadioStation() == null
                && music.radioStations().isEmpty()) {
            Toast.makeText(activity, "Pick a radio station or genre first", Toast.LENGTH_SHORT).show();
            return;
        }
        prefs.edit().putBoolean("gamingMusicEnabled", shouldPlay).apply();
        if (retryingRadio) {
            music.retryRadio();
        } else if (shouldPlay) {
            music.startPlayback();
        } else {
            music.active(false);
            music.settingsChanged();
        }
        playbackChanged.run();
        refreshNow();
        if (retryingRadio) Toast.makeText(activity, "Retrying radio stream…", Toast.LENGTH_SHORT).show();
    }

    private void fetchAllCovers() {
        if (fetchingCovers) {
            Toast.makeText(activity, "Cover search already in progress", Toast.LENGTH_SHORT).show();
            return;
        }
        List<GamingMusicPlayer.TrackRef> refs = music.trackRefs();
        if (refs.isEmpty()) {
            Toast.makeText(activity, "No music tracks available", Toast.LENGTH_SHORT).show();
            return;
        }
        fetchingCovers = true;
        coverProgressText = "SEARCHING COVERS · 0 / " + refs.size();
        if (coverFetchCancel != null) coverFetchCancel.cancel();
        final CancellationSignal signal = new CancellationSignal();
        coverFetchCancel = signal;
        refreshNow();
        Toast.makeText(activity, "Searching cover art for " + refs.size() + " tracks…", Toast.LENGTH_SHORT).show();
        Thread t = new Thread(() -> {
            final long[] lastPostMs = {0L};
            int downloaded = GamingMusicArtwork.fetchAllCovers(activity.getApplicationContext(), refs, signal,
                    (checked, total, foundCount, currentTitle) -> {
                        long now = SystemClock.uptimeMillis();
                        if (checked < total && now - lastPostMs[0] < 250L) return;
                        lastPostMs[0] = now;
                        handler.post(() -> {
                            if (coverFetchCancel != signal || signal.isCanceled()) return;
                            coverProgressText = "FETCHING COVERS · " + checked + " / " + total
                                    + (foundCount > 0 ? "  ·  " + foundCount + " found" : "");
                            if (isActivePanel() && refreshAction != null) refreshAction.run();
                        });
                    });
            if (downloaded > 0) music.reloadTrackMeta();
            handler.post(() -> {
                if (coverFetchCancel != signal) return;
                fetchingCovers = false;
                coverProgressText = null;
                coverFetchCancel = null;
                if (signal.isCanceled() || activity.isFinishing() || activity.isDestroyed()) return;
                if (isActivePanel()) refreshNow();
                playbackChanged.run();
                String msg = downloaded > 0
                        ? "Music covers updated · " + downloaded + " found"
                        : "Music cover check finished · all checked";
                Toast.makeText(activity, msg, Toast.LENGTH_LONG).show();
            });
        }, "DetoxMusicCoverFetch");
        t.setDaemon(true);
        t.start();
    }

    private void refreshLibrary() {
        if (!GamingMusicLibrary.canRefresh(activity)) {
            folderPickRequested = true;
            GamingMusicLibrary.requestAudioPermission(activity);
            return;
        }
        Toast.makeText(activity, "Scanning music library…", Toast.LENGTH_SHORT).show();
        GamingMusicLibrary.refresh(activity, (count, error) -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            if (error != null) {
                Toast.makeText(activity, "Could not scan music. Check audio access or folder.", Toast.LENGTH_LONG).show();
                return;
            }
            music.libraryRefreshed();
            if (count > 0) music.setRadioMode(false);
            refreshNow();
            Toast.makeText(activity, "Music library updated · " + count + " tracks", Toast.LENGTH_LONG).show();
        });
    }

    private void dismissAndReturn(Runnable onBack) {
        AlertDialog active = dialog;
        if (active != null) active.dismiss();
        if (onBack != null) handler.post(() -> {
            if (!activity.isFinishing() && !activity.isDestroyed()) onBack.run();
        });
    }

    private String time(int millis) {
        int seconds = Math.max(0, millis) / 1000;
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    private void styleAndPosition(AlertDialog target) {
        boolean videoPriority = videoWallpaperActive();
        DetoxDialogStyle.apply(target, prefs.getBoolean("menuBlur", false) && !videoPriority, dp(1));
        Window window = target.getWindow();
        if (window == null) return;
        if (videoPriority) {
            // Avoid continuous window blur/glow composition over a live video surface.
            window.setBackgroundDrawable(DetoxDialogStyle.menuSurface(dp(22), dp(1)));
        }
        window.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
        WindowManager.LayoutParams params = window.getAttributes();
        params.x = 0;
        params.y = bottomOffset();
        window.setAttributes(params);
        window.setLayout(panelTotalWidth(), -2);
    }

    private int bottomOffset() {
        int screenHeight = activity.getResources().getDisplayMetrics().heightPixels;
        return Math.min(dp(48), Math.max(dp(18), Math.round(screenHeight * 0.06f)));
    }

    private int heroArtSize() {
        int screenHeight = activity.getResources().getDisplayMetrics().heightPixels;
        return Math.max(dp(82), Math.min(dp(96), Math.round(screenHeight * 0.165f)));
    }

    private int consoleWidth() {
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        return Math.max(dp(408), Math.min(dp(476), Math.round(screenWidth * 0.42f)));
    }

    private int effectiveConsoleWidth() {
        int base = consoleWidth();
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        int maxWidth = Math.max(dp(320), screenWidth - dp(32));
        if (!queueOpen) return Math.min(base, maxWidth);
        int desired = base + dp(1) + drawerWidth();
        if (desired <= maxWidth) return base;
        int minDrawer = Math.min(dp(260), Math.round(maxWidth * 0.48f));
        return Math.max(dp(280), maxWidth - dp(1) - minDrawer);
    }

    private int drawerWidth() {
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        int available = Math.max(dp(260), screenWidth - dp(40) - consoleWidth() - dp(1));
        return Math.max(dp(260), Math.min(dp(360), available));
    }

    private int queueListHeight() {
        int screenHeight = activity.getResources().getDisplayMetrics().heightPixels;
        return Math.max(dp(146), Math.min(dp(178), Math.round(screenHeight * 0.28f)));
    }

    private int panelTotalWidth() {
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        int maxWidth = Math.max(dp(320), screenWidth - dp(32));
        if (!queueOpen) return Math.min(maxWidth, consoleWidth());
        return Math.min(maxWidth, effectiveConsoleWidth() + dp(1) + drawerWidth());
    }

    private interface SearchSubmit { void submit(String query); }
    private interface FilterSubmit { void submit(RadioDirectory.StationFilters filters); }
    private interface FilterValueSubmit { void submit(String value); }
    private interface CustomStreamSubmit { void submit(String name, String url); }

    private RadioDirectory.StationFilters loadRadioFilters() {
        return new RadioDirectory.StationFilters(
                prefs.getString("gamingRadioFilterCountry", ""),
                prefs.getString("gamingRadioFilterLanguage", ""),
                prefs.getString("gamingRadioFilterGenre", ""),
                prefs.getString("gamingRadioFilterFormat", ""),
                prefs.getInt("gamingRadioFilterMinBitrate", 0));
    }

    private RadioDirectory.StationFilters effectiveRadioFilters(String preset, RadioDirectory.StationFilters chosen) {
        RadioDirectory.StationFilters value = chosen == null
                ? new RadioDirectory.StationFilters("", "", "", "", 0) : chosen;
        if (radioSearchQuery != null || !value.isEmpty()) return value;
        String country = value.countryCode;
        String genre = value.genreTag;
        if ("india".equals(preset)) country = "IN";
        if ("news".equals(preset)) {
            country = "IN";
            genre = "news";
        } else if ("lofi".equals(preset)) {
            genre = "lofi";
        } else if ("hindi".equals(preset)) {
            genre = "hindi";
        } else if ("chill".equals(preset)) {
            genre = "chillout";
        } else if ("synthwave".equals(preset)) {
            genre = "synthwave";
        } else if ("jazz".equals(preset)) {
            genre = "jazz";
        }
        return new RadioDirectory.StationFilters(country, value.language, genre, value.codec, value.minBitrate);
    }

    private void saveRadioFilters(RadioDirectory.StationFilters filters) {
        RadioDirectory.StationFilters value = filters == null
                ? new RadioDirectory.StationFilters("", "", "", "", 0) : filters;
        prefs.edit()
                .putString("gamingRadioFilterCountry", value.countryCode)
                .putString("gamingRadioFilterLanguage", value.language)
                .putString("gamingRadioFilterGenre", value.genreTag)
                .putString("gamingRadioFilterFormat", value.codec)
                .putInt("gamingRadioFilterMinBitrate", value.minBitrate)
                .apply();
    }

    private int radioFilterCount(RadioDirectory.StationFilters filters) {
        if (filters == null) return 0;
        int count = 0;
        if (!filters.countryCode.isEmpty()) count++;
        if (!filters.language.isEmpty()) count++;
        if (!filters.genreTag.isEmpty()) count++;
        if (!filters.codec.isEmpty()) count++;
        if (filters.minBitrate > 0) count++;
        return count;
    }

    private String radioFilterSummary(RadioDirectory.StationFilters filters) {
        if (filters == null || filters.isEmpty()) return "none";
        List<String> parts = new ArrayList<>();
        if (!filters.countryCode.isEmpty()) parts.add(filterLabel(RADIO_COUNTRIES, filters.countryCode));
        if (!filters.language.isEmpty()) parts.add(filters.language);
        if (!filters.genreTag.isEmpty()) parts.add(filterLabel(RADIO_GENRES, filters.genreTag));
        if (!filters.codec.isEmpty()) parts.add(filters.codec);
        if (filters.minBitrate > 0) parts.add(filters.minBitrate + "+ kbps");
        return TextUtils.join(" · ", parts);
    }

    private static String filterLabel(String[][] choices, String value) {
        for (String[] choice : choices) if (choice[0].equalsIgnoreCase(value)) return choice[1];
        return value;
    }

    private static int filterChoiceIndex(String[][] choices, String value) {
        for (int i = 0; i < choices.length; i++) if (choices[i][0].equalsIgnoreCase(value)) return i;
        return 0;
    }

    private static void installGamepadConfirm(View target) {
        target.setOnKeyListener((v, key, event) -> {
            if (key != KeyEvent.KEYCODE_BUTTON_A) return false;
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) v.performClick();
            return true;
        });
    }

    private static void installGamepadCancel(AlertDialog target) {
        target.setOnKeyListener((d, key, event) -> {
            if (key == KeyEvent.KEYCODE_BUTTON_B) {
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled() && event.getRepeatCount() == 0) {
                    target.dismiss();
                }
                return true;
            }
            return false;
        });
    }

    private void restoreParentCompanionOnDismiss(AlertDialog child) {
        restoreParentCompanionOnDismiss(child, null);
    }

    private void restoreParentCompanionOnDismiss(AlertDialog child, AlertDialog parent) {
        if (child == null) return;
        childDialogs.add(child);
        child.setOnDismissListener(ignored -> {
            childDialogs.remove(child);
            CompanionInput.clearDialog(child);
            if (parent != null && parent.isShowing() && !closed) CompanionInput.dialog(parent);
            else if (isActivePanel()) CompanionInput.dialog(dialog);
        });
    }

    private void showRadioStationActionsDialog(RadioDirectory.Station station, int selectedPosition,
                                              ListView stationList, Runnable reloadStations) {
        showRadioStationActionsDialog(station, selectedPosition, stationList, null, reloadStations);
    }

    private void showRadioStationActionsDialog(RadioDirectory.Station station, int selectedPosition,
                                              ListView stationList, View anchorView, Runnable reloadStations) {
        if (openingStationActions) return;
        openingStationActions = true;
        final String presetSnapshot = activeRadioPreset;
        final boolean savedPreset = "saved".equals(presetSnapshot) && radioSearchQuery == null;
        final android.content.Context appCtx = activity.getApplicationContext();
        DISK_WORKER.execute(() -> {
            boolean fav = false;
            int hidden = 0;
            int logs = 0;
            boolean ok = false;
            try {
                fav = station != null && RadioDirectory.isFavorite(appCtx, station);
                hidden = RadioDirectory.hiddenStationCount(appCtx);
                logs = DetoxAudioSmartEngine.loadRadioSongLog(appCtx).size();
                ok = true;
            } finally {
                final boolean favorite = fav;
                final int hiddenCount = hidden;
                final int logCount = logs;
                final boolean loaded = ok;
                handler.post(() -> {
                    openingStationActions = false;
                    if (!loaded || !isActivePanel()) return;
                    presentRadioStationActionsDialog(station, selectedPosition, stationList, anchorView,
                            reloadStations, presetSnapshot, savedPreset, favorite, hiddenCount, logCount);
                });
            }
        });
    }

    private void presentRadioStationActionsDialog(RadioDirectory.Station station, int selectedPosition,
                                                 ListView stationList, View anchorView, Runnable reloadStations,
                                                 String presetSnapshot, boolean savedPreset, boolean favorite,
                                                 int hiddenCount, int logCount) {
        List<String> labels = new ArrayList<>();
        List<Integer> actions = new ArrayList<>();
        if (favorite) {
            labels.add("Remove from saved stations");
            actions.add(0);
        }
        if (station != null && !savedPreset) {
            labels.add("Hide from radio results");
            actions.add(1);
        }
        if (hiddenCount > 0) {
            labels.add("Restore hidden stations · " + hiddenCount);
            actions.add(2);
        }
        labels.add("Radio song log · " + logCount);
        actions.add(3);
        if (labels.isEmpty()) {
            Toast.makeText(activity, station == null
                    ? "No station selected and no hidden stations to restore"
                    : "No station actions available", Toast.LENGTH_SHORT).show();
            return;
        }

        List<LiquidGlassDropdown.Item> glassItems = new ArrayList<>(labels.size() + 1);
        boolean seenAction = false;
        for (int i = 0; i < labels.size(); i++) {
            int act = actions.get(i);
            boolean destructive = act == 0 || act == 1;
            String glyph = act == 0 ? "★" : act == 1 ? "◐" : act == 3 ? "♪" : "↻";
            boolean sep = (act == 2 || act == 3) && seenAction;
            glassItems.add(new LiquidGlassDropdown.Item(labels.get(i), glyph, destructive, sep));
            seenAction = true;
        }
        glassItems.add(new LiquidGlassDropdown.Item("Close", "←", false, true));

        float density = activity.getResources().getDisplayMetrics().density;
        float textPx = 13f * activity.getResources().getDisplayMetrics().scaledDensity;
        boolean highContrast = prefs.getBoolean("highContrastFocus", false);
        boolean allowMotion = motionEnabled() && !videoWallpaperActive();
        final AlertDialog[] dialogRef = {null};
        final View[] surfaceRef = {null};
        final int[] boundsRef = {0, 0, dp(160), 0};
        final boolean[] closing = {false};

        Runnable foldClose = () -> {
            AlertDialog d = dialogRef[0];
            if (closing[0] || d == null || !d.isShowing()) return;
            closing[0] = true;
            LiquidGlassDropdown.animateFoldAndFinish(surfaceRef[0], boundsRef[2], boundsRef[3], allowMotion, () -> {
                if (d.isShowing()) d.dismiss();
            });
        };

        LiquidGlassDropdown.BuiltMenu built = LiquidGlassDropdown.buildMenu(
                activity,
                station == null ? "Radio stations" : station.name,
                glassItems,
                density,
                textPx,
                Typeface.create("sans-serif-medium", Typeface.NORMAL),
                true,
                highContrast,
                allowMotion,
                dp(290),
                dp(42),
                which -> {
                    AlertDialog d = dialogRef[0];
                    if (closing[0] || d == null) return;
                    if (which < 0 || which >= actions.size()) {
                        foldClose.run();
                        return;
                    }
                    int action = actions.get(which);
                    closing[0] = true;
                    LiquidGlassDropdown.animateFoldAndFinish(surfaceRef[0], boundsRef[2], boundsRef[3], allowMotion, () -> {
                        if (d.isShowing()) d.dismiss();
                        final android.content.Context appCtx = activity.getApplicationContext();
                        DISK_WORKER.execute(() -> {
                            if (action == 0) {
                                boolean removed = RadioDirectory.removeFavorite(appCtx, station);
                                handler.post(() -> {
                                    if (removed) {
                                        favCacheDirty = true;
                                        if (activity.isFinishing() || activity.isDestroyed()) return;
                                        Toast.makeText(activity, "Removed from saved stations", Toast.LENGTH_SHORT).show();
                                        if (!isActivePanel()) return;
                                        if (savedPreset && reloadStations != null) reloadStations.run();
                                        if (refreshAction != null) refreshAction.run();
                                    }
                                });
                            } else if (action == 1) {
                                boolean hidden = RadioDirectory.hideStation(appCtx, station);
                                handler.post(() -> {
                                    if (activity.isFinishing() || activity.isDestroyed()) return;
                                    if (!hidden) {
                                        Toast.makeText(activity, "Station is already hidden", Toast.LENGTH_SHORT).show();
                                        return;
                                    }
                                    if (!isActivePanel()) return;
                                    if (!presetSnapshot.equals(activeRadioPreset)) {
                                        Toast.makeText(activity, "Station hidden from radio results", Toast.LENGTH_SHORT).show();
                                        return;
                                    }
                                    List<RadioDirectory.Station> updated = music.radioStations();
                                    for (int i = updated.size() - 1; i >= 0; i--) {
                                        if (RadioDirectory.sameStation(updated.get(i), station)) updated.remove(i);
                                    }
                                    music.setRadioStations(updated, presetSnapshot);
                                    radioListStatusText = updated.isEmpty()
                                            ? "No visible stations — restore hidden stations or search again" : null;
                                    if (refreshQueueAction != null) refreshQueueAction.run();
                                    if (stationList != null && stationList.getCount() > 0) {
                                        stationList.post(() -> {
                                            if (stationList.getCount() == 0) return;
                                            stationList.setSelection(Math.max(0, Math.min(selectedPosition, stationList.getCount() - 1)));
                                            stationList.requestFocus();
                                        });
                                    }
                                    Toast.makeText(activity, "Station hidden from radio results", Toast.LENGTH_SHORT).show();
                                    if (refreshAction != null) refreshAction.run();
                                });
                            } else if (action == 2) {
                                RadioDirectory.restoreHiddenStations(appCtx);
                                handler.post(() -> {
                                    if (activity.isFinishing() || activity.isDestroyed()) return;
                                    Toast.makeText(activity, "Hidden stations restored", Toast.LENGTH_SHORT).show();
                                    if (isActivePanel() && reloadStations != null) reloadStations.run();
                                });
                            } else if (action == 3) {
                                handler.post(() -> {
                                    if (activity.isFinishing() || activity.isDestroyed()) return;
                                    AlertDialog logDialog = DetoxAudioSmartEngine.showRadioSongLogDialog(activity);
                                    if (logDialog != null) {
                                        CompanionInput.dialog(logDialog);
                                        restoreParentCompanionOnDismiss(logDialog);
                                    }
                                });
                            }
                        });
                    });
                },
                foldClose);

        AlertDialog actionsDialog = new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_NoActionBar)
                .setView(built.container)
                .create();
        dialogRef[0] = actionsDialog;
        surfaceRef[0] = built.container;
        DetoxDialogStyle.disableMatrixBackdrop(built.container);
        actionsDialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_BUTTON_B) {
                if (event.getAction() == KeyEvent.ACTION_UP && event.getRepeatCount() == 0) foldClose.run();
                return true;
            }
            return false;
        });
        actionsDialog.setOnShowListener(ignored -> {
            Window window = actionsDialog.getWindow();
            if (window == null) return;
            DetoxDialogStyle.disableMatrixBackdrop(window.getDecorView());
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.dimAmount = 0.42f;
            int sw = activity.getResources().getDisplayMetrics().widthPixels;
            int sh = activity.getResources().getDisplayMetrics().heightPixels;
            int margin = dp(20);
            int width = Math.max(dp(290), Math.min(built.estimatedWidthPx, sw - margin * 2));
            int height = Math.min(built.estimatedHeightPx + dp(6), sh - margin * 2);
            View resolvedAnchor = anchorView != null ? anchorView : stationList;
            int[] pos = LiquidGlassDropdown.computeAnchoredBounds(resolvedAnchor, width, height, sw, sh, margin, dp(6), resolvedAnchor == null);
            boundsRef[0] = pos[0];
            boundsRef[1] = pos[1];
            boundsRef[2] = pos[2];
            boundsRef[3] = pos[3];
            window.setGravity(Gravity.TOP | Gravity.LEFT);
            attrs.x = pos[0];
            attrs.y = pos[1];
            attrs.width = width;
            attrs.height = WindowManager.LayoutParams.WRAP_CONTENT;
            window.setAttributes(attrs);
            built.container.post(() -> {
                LiquidGlassDropdown.animateUnfold(built.container, boundsRef[2], boundsRef[3], allowMotion);
                if (!built.rows.isEmpty()) built.rows.get(0).requestFocus();
            });
        });
        restoreParentCompanionOnDismiss(actionsDialog);
        actionsDialog.show();
    }

    private void styleRadioGlassDialog(AlertDialog target, int maxWidthDp) {
        // Radio search is a small focused dialog; use opaque glass and skip backdrop
        // blur/Matrix rain so the station text stays clear and video underneath stays smooth.
        Window beforeStyle = target.getWindow();
        if (beforeStyle != null) DetoxDialogStyle.disableMatrixBackdrop(beforeStyle.getDecorView());
        DetoxDialogStyle.apply(target, false, dp(1));
        Window window = target.getWindow();
        if (window == null) return;
        window.setBackgroundDrawable(DetoxDialogStyle.menuSurface(dp(24), dp(1), true));
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        WindowManager.LayoutParams attributes = window.getAttributes();
        attributes.dimAmount = 0.56f;
        window.setAttributes(attributes);
        int available = Math.max(dp(280), activity.getResources().getDisplayMetrics().widthPixels - dp(64));
        window.setLayout(Math.min(dp(maxWidthDp), available), WindowManager.LayoutParams.WRAP_CONTENT);
    }

    private void showRadioFiltersDialog(RadioDirectory.StationFilters current, FilterSubmit onApply) {
        RadioDirectory.StationFilters initial = current == null
                ? new RadioDirectory.StationFilters("", "", "", "", 0) : current;
        final String[] country = {initial.countryCode};
        final String[] language = {initial.language};
        final String[] genre = {initial.genreTag};
        final String[] format = {initial.codec};
        final int[] minBitrate = {initial.minBitrate};
        final boolean highContrast = prefs.getBoolean("highContrastFocus", false);
        final float sp = Math.max(1f, activity.getResources().getDisplayMetrics().scaledDensity);
        final int accent = clampThemeAccent(baseThemeAccent());

        LinearLayout outer = new LinearLayout(activity);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(22), dp(18), dp(22), dp(16));
        DetoxDialogStyle.disableMatrixBackdrop(outer);
        GradientDrawable cardBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xEE0D1524, 0xF2080E18});
        cardBg.setCornerRadius(dp(20));
        cardBg.setStroke(Math.max(1, dp(1)), 0x44B8E4FF);
        outer.setBackground(cardBg);

        // Header row with active filter count pill
        LinearLayout headerRow = new LinearLayout(activity);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView heading = text("Radio Station Filters", 18, Color.WHITE);
        heading.setSingleLine(true);
        MenuTypography.set(heading, true, 18 * sp);
        titleCol.addView(heading, new LinearLayout.LayoutParams(-1, -2));
        TextView note = text("Combine filters to narrow live stations", 11, 0x99C8DAEC);
        note.setSingleLine(true);
        MenuTypography.set(note, false, 11 * sp);
        LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(-1, -2);
        noteLp.topMargin = dp(2);
        titleCol.addView(note, noteLp);
        headerRow.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView countPill = text("", 11, accent);
        countPill.setSingleLine(true);
        countPill.setPadding(dp(10), dp(3), dp(10), dp(3));
        MenuTypography.set(countPill, true, 11 * sp);
        GradientDrawable countBg = new GradientDrawable();
        countBg.setCornerRadius(dp(999));
        countPill.setBackground(countBg);
        headerRow.addView(countPill, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams hdrLp = new LinearLayout.LayoutParams(-1, -2);
        hdrLp.bottomMargin = dp(12);
        outer.addView(headerRow, hdrLp);

        View topRule = new View(activity);
        topRule.setBackgroundColor(0x22FFFFFF);
        LinearLayout.LayoutParams ruleLp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        ruleLp.bottomMargin = dp(10);
        outer.addView(topRule, ruleLp);

        String[] titles = {"Country", "Language", "Genre", "Codec", "Minimum bitrate"};
        String[][][] choices = {RADIO_COUNTRIES, RADIO_LANGUAGES, RADIO_GENRES, RADIO_FORMATS, RADIO_BITRATES};
        String[][] draft = {country, language, genre, format, {String.valueOf(minBitrate[0])}};
        final LinearLayout[] rowViews = new LinearLayout[titles.length];
        final TextView[] valueBadges = new TextView[titles.length];
        final GradientDrawable[] badgeBgs = new GradientDrawable[titles.length];

        Runnable refreshBadges = () -> {
            int activeCount = 0;
            final AlertDialog[] activeChoiceRef = {null};
        for (int i = 0; i < titles.length; i++) {
                boolean set = i == 4 ? minBitrate[0] > 0 : !draft[i][0].isEmpty();
                if (set) activeCount++;
                String lbl = filterLabel(choices[i], draft[i][0]);
                valueBadges[i].setText(lbl + "  ›");
                valueBadges[i].setTextColor(set ? accent : 0xB8C5D6E8);
                badgeBgs[i].setColor(set ? ((accent & 0x00FFFFFF) | 0x24000000) : 0x1AFFFFFF);
                badgeBgs[i].setStroke(Math.max(1, dp(1)), set ? ((accent & 0x00FFFFFF) | 0x66000000) : 0x28FFFFFF);
            }
            countPill.setText(activeCount > 0 ? activeCount + " active" : "All stations");
            countPill.setTextColor(activeCount > 0 ? accent : 0xB8C5D6E8);
            countBg.setColor(activeCount > 0 ? ((accent & 0x00FFFFFF) | 0x24000000) : 0x1AFFFFFF);
            countBg.setStroke(Math.max(1, dp(1)), activeCount > 0 ? ((accent & 0x00FFFFFF) | 0x66000000) : 0x26FFFFFF);
        };

        AlertDialog dialog = new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_NoActionBar)
                .setView(outer)
                .create();

        final AlertDialog[] activeChoiceRef = {null};
        for (int i = 0; i < titles.length; i++) {
            final int index = i;
            LinearLayout row = new LinearLayout(activity);
            row.setId(View.generateViewId());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setFocusable(true);
            row.setClickable(true);
            row.setPadding(dp(14), dp(8), dp(14), dp(8));
            GradientDrawable rBg = new GradientDrawable();
            rBg.setCornerRadius(dp(12));
            rBg.setColor(0x14FFFFFF);
            rBg.setStroke(Math.max(1, dp(1)), 0x1AFFFFFF);
            row.setBackground(rBg);

            TextView label = text(titles[i], 13, 0xFFEAF2FA);
            label.setSingleLine(true);
            MenuTypography.set(label, false, 13 * sp);
            row.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));

            TextView badge = text("", 11, accent);
            badge.setSingleLine(true);
            badge.setPadding(dp(10), dp(3), dp(10), dp(3));
            MenuTypography.set(badge, true, 11 * sp);
            GradientDrawable bBg = new GradientDrawable();
            bBg.setCornerRadius(dp(999));
            badge.setBackground(bBg);
            row.addView(badge, new LinearLayout.LayoutParams(-2, -2));

            rowViews[i] = row;
            valueBadges[i] = badge;
            badgeBgs[i] = bBg;

            row.setOnFocusChangeListener((v, focused) -> {
                if (focused) {
                    rBg.setColor(highContrast ? 0x4DFFFFFF : ((accent & 0x00FFFFFF) | 0x2E000000));
                    rBg.setStroke(Math.max(1, dp(highContrast ? 2 : 1)),
                            highContrast ? Color.WHITE : ((accent & 0x00FFFFFF) | 0xD0000000));
                    label.setTextColor(Color.WHITE);
                } else {
                    rBg.setColor(0x14FFFFFF);
                    rBg.setStroke(Math.max(1, dp(1)), 0x1AFFFFFF);
                    label.setTextColor(0xFFEAF2FA);
                }
            });
            row.setOnClickListener(view -> {
                if (activeChoiceRef[0] != null && activeChoiceRef[0].isShowing()) return;
                activeChoiceRef[0] = showRadioFilterChoice(
                        titles[index], choices[index], draft[index][0], dialog, selected -> {
                            draft[index][0] = selected;
                            if (index == 0) country[0] = selected;
                            else if (index == 1) language[0] = selected;
                            else if (index == 2) genre[0] = selected;
                            else if (index == 3) format[0] = selected;
                            else {
                                try { minBitrate[0] = Integer.parseInt(selected); }
                                catch (Exception ignored) { minBitrate[0] = 0; }
                            }
                            refreshBadges.run();
                            rowViews[index].post(rowViews[index]::requestFocus);
                        });
            });
            installGamepadConfirm(row);
            DetoxPointerFocus.install(row);

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) rowLp.topMargin = dp(5);
            outer.addView(row, rowLp);
        }
        refreshBadges.run();

        View botRule = new View(activity);
        botRule.setBackgroundColor(0x22FFFFFF);
        LinearLayout.LayoutParams bRuleLp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        bRuleLp.topMargin = dp(12);
        bRuleLp.bottomMargin = dp(12);
        outer.addView(botRule, bRuleLp);

        // Footer pill bar: Clear (left) | Cancel + Apply (right)
        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);

        final TextView clearBtn = text("Clear", 12, 0xFFD1E0EF);
        final TextView cancelBtn = text("Cancel", 12, 0xFFEAF2FA);
        final TextView applyBtn = text("Apply", 12, Color.WHITE);
        TextView[] footerBtns = {clearBtn, cancelBtn, applyBtn};
        for (int i = 0; i < footerBtns.length; i++) {
            final TextView fb = footerBtns[i];
            final boolean isPrimary = i == 2;
            fb.setId(View.generateViewId());
            fb.setSingleLine(true);
            fb.setGravity(Gravity.CENTER);
            fb.setFocusable(true);
            fb.setClickable(true);
            fb.setPadding(dp(isPrimary ? 22 : 16), dp(7), dp(isPrimary ? 22 : 16), dp(7));
            MenuTypography.set(fb, isPrimary, 12 * sp);
            GradientDrawable fBg = new GradientDrawable();
            fBg.setCornerRadius(dp(999));
            fBg.setColor(isPrimary ? ((accent & 0x00FFFFFF) | 0x88000000) : 0x1EFFFFFF);
            fBg.setStroke(Math.max(1, dp(1)), isPrimary ? ((accent & 0x00FFFFFF) | 0xCC000000) : 0x33FFFFFF);
            fb.setBackground(fBg);
            fb.setOnFocusChangeListener((v, focused) -> {
                if (focused) {
                    fBg.setColor(isPrimary ? ((accent & 0x00FFFFFF) | 0xDD000000) : 0x44FFFFFF);
                    fBg.setStroke(Math.max(1, dp(highContrast ? 2 : 1)), Color.WHITE);
                    fb.setTextColor(isPrimary ? 0xFF06101C : Color.WHITE);
                } else {
                    fBg.setColor(isPrimary ? ((accent & 0x00FFFFFF) | 0x88000000) : 0x1EFFFFFF);
                    fBg.setStroke(Math.max(1, dp(1)), isPrimary ? ((accent & 0x00FFFFFF) | 0xCC000000) : 0x33FFFFFF);
                    fb.setTextColor(isPrimary ? Color.WHITE : (fb == clearBtn ? 0xFFD1E0EF : 0xFFEAF2FA));
                }
            });
            installGamepadConfirm(fb);
            DetoxPointerFocus.install(fb);
        }
        footer.addView(clearBtn, new LinearLayout.LayoutParams(-2, -2));
        footer.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(-2, -2);
        cancelLp.rightMargin = dp(8);
        footer.addView(cancelBtn, cancelLp);
        footer.addView(applyBtn, new LinearLayout.LayoutParams(-2, -2));
        outer.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        // D-pad wiring
        for (int i = 0; i < rowViews.length; i++) {
            rowViews[i].setNextFocusUpId(i == 0 ? rowViews[0].getId() : rowViews[i - 1].getId());
            rowViews[i].setNextFocusDownId(i + 1 < rowViews.length ? rowViews[i + 1].getId() : applyBtn.getId());
            rowViews[i].setNextFocusLeftId(rowViews[i].getId());
            rowViews[i].setNextFocusRightId(rowViews[i].getId());
        }
        for (TextView fb : footerBtns) {
            fb.setNextFocusUpId(rowViews[rowViews.length - 1].getId());
            fb.setNextFocusDownId(fb.getId());
        }
        clearBtn.setNextFocusLeftId(clearBtn.getId());
        clearBtn.setNextFocusRightId(cancelBtn.getId());
        cancelBtn.setNextFocusLeftId(clearBtn.getId());
        cancelBtn.setNextFocusRightId(applyBtn.getId());
        applyBtn.setNextFocusLeftId(cancelBtn.getId());
        applyBtn.setNextFocusRightId(applyBtn.getId());

        applyBtn.setOnClickListener(view -> {
            dialog.dismiss();
            if (!isActivePanel()) return;
            if (onApply != null) onApply.submit(new RadioDirectory.StationFilters(
                    country[0], language[0], genre[0], format[0], minBitrate[0]));
        });
        cancelBtn.setOnClickListener(view -> dialog.dismiss());
        clearBtn.setOnClickListener(view -> {
            country[0] = "";
            language[0] = "";
            genre[0] = "";
            format[0] = "";
            minBitrate[0] = 0;
            draft[0][0] = "";
            draft[1][0] = "";
            draft[2][0] = "";
            draft[3][0] = "";
            draft[4][0] = "0";
            refreshBadges.run();
            rowViews[0].requestFocus();
        });

        dialog.setOnShowListener(ignored -> {
            Window window = dialog.getWindow();
            if (window != null) {
                DetoxDialogStyle.disableMatrixBackdrop(window.getDecorView());
                window.setBackgroundDrawableResource(android.R.color.transparent);
                window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                int sw = activity.getResources().getDisplayMetrics().widthPixels;
                window.setLayout(Math.min(dp(520), sw - dp(80)), ViewGroup.LayoutParams.WRAP_CONTENT);
                window.setDimAmount(0.55f);
            }
            rowViews[0].post(rowViews[0]::requestFocus);
        });
        installGamepadCancel(dialog);
        restoreParentCompanionOnDismiss(dialog);
        dialog.show();
    }

    private AlertDialog showRadioFilterChoice(String title, String[][] choices, String selected,
                                              AlertDialog parent, FilterValueSubmit onSelected) {
        String[] labels = new String[choices.length];
        for (int i = 0; i < choices.length; i++) labels[i] = choices[i][1];
        AlertDialog dialog = new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(title)
                .setSingleChoiceItems(labels, filterChoiceIndex(choices, selected), (d, which) -> {
                    String value = choices[which][0];
                    d.dismiss();
                    if (onSelected != null) onSelected.submit(value);
                })
                .setNegativeButton("Back", null)
                .create();
        if (dialog.getListView() != null) DetoxDialogStyle.disableMatrixBackdrop(dialog.getListView());
        dialog.setOnShowListener(ignored -> {
            styleRadioGlassDialog(dialog, 460);
            if (dialog.getListView() != null) dialog.getListView().post(() -> dialog.getListView().requestFocus());
        });
        installGamepadCancel(dialog);
        restoreParentCompanionOnDismiss(dialog, parent);
        dialog.show();
        return dialog;
    }

    private GradientDrawable tvInputBackground() {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(0x22FFFFFF);
        bg.setStroke(Math.max(1, dp(1)), 0x668FE8FF);
        return bg;
    }

    private void showRadioSearchDialog(SearchSubmit onSearch) {
        EditText input = new EditText(activity);
        input.setId(View.generateViewId());
        input.setNextFocusUpId(input.getId());
        input.setHint("Station name (e.g. Lofi, Vividh Bharati, Jazz)");
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(0x90CBE3F5);
        input.setBackground(tvInputBackground());
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        if (radioSearchQuery != null) input.setText(radioSearchQuery);
        FrameLayout box = new FrameLayout(activity);
        box.setPadding(dp(18), dp(10), dp(18), dp(4));
        box.addView(input, new FrameLayout.LayoutParams(-1, -2));

        final boolean[] submitted = {false};
        AlertDialog.Builder builder = new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Search Live Radio")
                .setView(box)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Search", (dlg, w) -> {
                    if (submitted[0]) return;
                    submitted[0] = true;
                    if (!isActivePanel()) return;
                    String q = input.getText().toString().replaceAll("\\s+", " ").trim();
                    onSearch.submit(q.isEmpty() ? null : q);
                });
        if (radioSearchQuery != null && !radioSearchQuery.isEmpty()) {
            builder.setNeutralButton("Clear Search", (dlg, w) -> {
                if (submitted[0]) return;
                submitted[0] = true;
                if (!isActivePanel()) return;
                onSearch.submit(null);
            });
        }
        AlertDialog d = builder.create();
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                if (!submitted[0]) {
                    submitted[0] = true;
                    d.dismiss();
                    if (!isActivePanel()) return true;
                    String q = input.getText().toString().replaceAll("\\s+", " ").trim();
                    onSearch.submit(q.isEmpty() ? null : q);
                }
                return true;
            }
            return false;
        });
        d.setOnShowListener(ignored -> {
            styleRadioGlassDialog(d, 500);
            Button searchBtn = d.getButton(DialogInterface.BUTTON_POSITIVE);
            Button cancelBtn = d.getButton(DialogInterface.BUTTON_NEGATIVE);
            Button clearSearchBtn = d.getButton(DialogInterface.BUTTON_NEUTRAL);
            if (searchBtn != null) {
                input.setNextFocusDownId(searchBtn.getId());
                searchBtn.setNextFocusUpId(input.getId());
            }
            if (cancelBtn != null) {
                cancelBtn.setNextFocusUpId(input.getId());
            }
            if (clearSearchBtn != null && clearSearchBtn.getVisibility() == View.VISIBLE) {
                clearSearchBtn.setNextFocusUpId(input.getId());
            }
            input.requestFocus();
        });
        installGamepadCancel(d);
        restoreParentCompanionOnDismiss(d);
        d.show();
    }

    private void showAddCustomStreamDialog(CustomStreamSubmit onAdd) {
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(18), dp(10), dp(18), dp(4));

        EditText nameInput = new EditText(activity);
        nameInput.setId(View.generateViewId());
        nameInput.setNextFocusUpId(nameInput.getId());
        nameInput.setHint("Station name (optional)");
        nameInput.setSingleLine(true);
        nameInput.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        nameInput.setTextColor(Color.WHITE);
        nameInput.setHintTextColor(0x90CBE3F5);
        nameInput.setBackground(tvInputBackground());
        nameInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        form.addView(nameInput, new LinearLayout.LayoutParams(-1, -2));

        EditText urlInput = new EditText(activity);
        urlInput.setId(View.generateViewId());
        urlInput.setHint("https://stream-url/radio.mp3 or .m3u8");
        urlInput.setSingleLine(true);
        urlInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        urlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setTextColor(Color.WHITE);
        urlInput.setHintTextColor(0x90CBE3F5);
        urlInput.setBackground(tvInputBackground());
        urlInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        nameInput.setNextFocusDownId(urlInput.getId());
        urlInput.setNextFocusUpId(nameInput.getId());
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(-1, -2);
        ulp.topMargin = dp(8);
        form.addView(urlInput, ulp);

        final boolean[] submitted = {false};
        AlertDialog d = new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Add Radio Stream URL")
                .setView(form)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Play & Save", (dlg, w) -> {
                    if (submitted[0]) return;
                    submitted[0] = true;
                    if (!isActivePanel()) return;
                    onAdd.submit(nameInput.getText().toString().trim(), urlInput.getText().toString().trim());
                })
                .create();
        urlInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO) {
                if (!submitted[0]) {
                    submitted[0] = true;
                    d.dismiss();
                    if (!isActivePanel()) return true;
                    onAdd.submit(nameInput.getText().toString().trim(), urlInput.getText().toString().trim());
                }
                return true;
            }
            return false;
        });
        d.setOnShowListener(ignored -> {
            styleRadioGlassDialog(d, 520);
            Button addBtn = d.getButton(DialogInterface.BUTTON_POSITIVE);
            Button cancelBtn = d.getButton(DialogInterface.BUTTON_NEGATIVE);
            if (addBtn != null) {
                urlInput.setNextFocusDownId(addBtn.getId());
                addBtn.setNextFocusUpId(urlInput.getId());
            }
            if (cancelBtn != null) {
                cancelBtn.setNextFocusUpId(urlInput.getId());
            }
            nameInput.requestFocus();
        });
        installGamepadCancel(d);
        restoreParentCompanionOnDismiss(d);
        d.show();
    }

    void close() {
        closed = true;
        openingStationActions = false;
        if (activeThemeListener != null) {
            try { prefs.unregisterOnSharedPreferenceChangeListener(activeThemeListener); } catch (Exception ignored) {}
            activeThemeListener = null;
        }
        if (coverFetchCancel != null) { coverFetchCancel.cancel(); coverFetchCancel = null; }
        if (radioFetchCancel != null) { radioFetchCancel.cancel(); radioFetchCancel = null; }
        fetchingCovers = false;
        radioStationsLoading = false;
        coverProgressText = null;
        radioSearchQuery = null;
        radioListStatusText = null;
        dismissChildDialogs();
        if (stopArtRimAction != null) { stopArtRimAction.run(); stopArtRimAction = null; }
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
        handler.removeCallbacksAndMessages(null);
    }

    private static final class QueueRowHolder {
        final TextView idxView;
        final TextView nameView;
        final TextView detailView;
        final TextView badgeView;
        final GradientDrawable rowBg;
        final GradientDrawable badgeBg;
        final int[] rowBgColors = new int[2];

        QueueRowHolder(TextView idxView, TextView nameView, TextView detailView, TextView badgeView,
                       GradientDrawable rowBg, GradientDrawable badgeBg) {
            this.idxView = idxView;
            this.nameView = nameView;
            this.detailView = detailView;
            this.badgeView = badgeView;
            this.rowBg = rowBg;
            this.badgeBg = badgeBg;
        }
    }

    /** Animated broadcast signal waves rendered inside radio artwork placeholder when cover art is unavailable. */
    private static final class RadioWaveView extends View implements Runnable {
        private static final long FRAME_MS = 50L;
        private final boolean motionAllowed;
        private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arcRect = new RectF();
        private int accent = DEFAULT_ACCENT;
        private boolean playing;
        private boolean loading;
        private boolean active;
        private long startedAt;

        RadioWaveView(Activity activity, boolean motionAllowed) {
            super(activity);
            this.motionAllowed = motionAllowed && !DetoxSmartEngine.isLowRamDevice(activity);
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeCap(Paint.Cap.ROUND);
            glowPaint.setStyle(Paint.Style.FILL);
            corePaint.setStyle(Paint.Style.FILL);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setState(boolean playing, boolean loading, int accent) {
            if (this.playing == playing && this.loading == loading && this.accent == accent) return;
            this.playing = playing;
            this.loading = loading;
            this.accent = accent;
            sync();
        }

        private void sync() {
            boolean shouldRun = motionAllowed && (playing || loading) && isAttachedToWindow() && isShown() && getWindowVisibility() == View.VISIBLE;
            if (shouldRun && !active) {
                active = true;
                startedAt = SystemClock.uptimeMillis();
                post(this);
            } else if (!shouldRun && active) {
                active = false;
                removeCallbacks(this);
            }
            invalidate();
        }

        @Override public void run() {
            if (!active || (!playing && !loading) || !isAttachedToWindow() || !isShown() || getWindowVisibility() != View.VISIBLE) {
                active = false;
                return;
            }
            invalidate();
            postDelayed(this, FRAME_MS);
        }

        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); sync(); }
        @Override protected void onDetachedFromWindow() { active = false; removeCallbacks(this); super.onDetachedFromWindow(); }
        @Override protected void onVisibilityChanged(View changedView, int visibility) { super.onVisibilityChanged(changedView, visibility); sync(); }
        @Override protected void onWindowVisibilityChanged(int visibility) { super.onWindowVisibilityChanged(visibility); sync(); }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;

            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float minDim = Math.min(w, h);
            float t = active ? (SystemClock.uptimeMillis() - startedAt) / 1000f : 0f;

            // Soft center aura
            float haloR = minDim * (playing ? 0.30f + 0.04f * (float) Math.sin(t * 3.4f) : 0.25f);
            glowPaint.setColor((accent & 0x00FFFFFF) | (playing ? 0x42000000 : 0x26000000));
            canvas.drawCircle(cx, cy, haloR, glowPaint);

            // Inner & outer symmetrical broadcast arcs
            ringPaint.setStrokeWidth(Math.max(1.8f, minDim * 0.055f));
            if (loading && !playing) {
                float sweepAngle = (t * 240f) % 360f;
                float rScan = minDim * 0.31f;
                arcRect.set(cx - rScan, cy - rScan, cx + rScan, cy + rScan);
                ringPaint.setColor(0x52FFFFFF);
                canvas.drawArc(arcRect, sweepAngle + 140f, 110f, false, ringPaint);
                ringPaint.setColor(0xFFF4FCFF);
                canvas.drawArc(arcRect, sweepAngle, 105f, false, ringPaint);
            } else {
                float p1 = active ? 0.5f + 0.5f * (float) Math.sin(t * 4.1f) : (playing ? 0.85f : 0.45f);
                float p2 = active ? 0.5f + 0.5f * (float) Math.sin(t * 4.1f - 1.25f) : (playing ? 0.65f : 0.30f);

                float rInner = minDim * (playing && active ? 0.20f + 0.025f * p1 : 0.21f);
                int aInner = (int) ((playing ? 150 + 95 * p1 : 135) + 0.5f);
                ringPaint.setColor((Math.min(255, Math.max(40, aInner)) << 24) | 0x00F4FCFF);
                arcRect.set(cx - rInner, cy - rInner, cx + rInner, cy + rInner);
                canvas.drawArc(arcRect, -52f, 104f, false, ringPaint);
                canvas.drawArc(arcRect, 128f, 104f, false, ringPaint);

                float rOuter = minDim * (playing && active ? 0.33f + 0.03f * p2 : 0.33f);
                int aOuter = (int) ((playing ? 95 + 115 * p2 : 85) + 0.5f);
                ringPaint.setColor((Math.min(255, Math.max(30, aOuter)) << 24) | (accent & 0x00FFFFFF));
                arcRect.set(cx - rOuter, cy - rOuter, cx + rOuter, cy + rOuter);
                canvas.drawArc(arcRect, -58f, 116f, false, ringPaint);
                canvas.drawArc(arcRect, 122f, 116f, false, ringPaint);
            }

            // Crisp beacon center dot + subtle mast tick
            float dotR = minDim * (playing && active ? 0.092f + 0.014f * (float) Math.sin(t * 4.1f) : 0.092f);
            corePaint.setColor(0xFFF6FCFF);
            canvas.drawCircle(cx, cy, dotR, corePaint);
        }
    }

    /** Host visibility check callback used by animated vector drawables for 0% idle CPU. */
    private interface HostActiveCheck {
        boolean isActive();
    }

    /**
     * Two-half morphing Play/Pause icon drawable (~160ms ease-out) with optional rotating buffering arc.
     * Inspired by Hazem's play-pause morph. Zero clipPath, zero allocations in draw(), 0% idle CPU.
     */
    static final class MorphingPlayPauseDrawable extends Drawable implements Runnable {
        private static final long MORPH_DURATION_MS = 160L;
        private static final long FRAME_MS = 16L;
        private static final long BUFFER_FRAME_MS = 42L;

        private final Handler handler;
        private final HostActiveCheck hostActive;
        private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path leftHalf = new Path();
        private final Path rightHalf = new Path();
        private final RectF arcRect = new RectF();

        private boolean visibleIcon = true;
        private boolean showPause;
        private boolean buffering;
        private boolean motionAllowed = true;
        private boolean running;
        private int accent = DEFAULT_ACCENT;
        private int alpha = 255;

        private float morphValue;
        private float startMorph;
        private float targetMorph;
        private long morphStartMs;
        private long bufferStartMs;

        MorphingPlayPauseDrawable(Handler handler, HostActiveCheck hostActive) {
            this.handler = handler;
            this.hostActive = hostActive;
            iconPaint.setStyle(Paint.Style.FILL);
            iconPaint.setColor(Color.WHITE);
            arcTrackPaint.setStyle(Paint.Style.STROKE);
            arcPaint.setStyle(Paint.Style.STROKE);
            arcPaint.setStrokeCap(Paint.Cap.ROUND);
        }

        void setAccent(int accentColor) {
            if (this.accent == accentColor) return;
            this.accent = accentColor;
            if (buffering) invalidateSelf();
        }

        void setMode(boolean visible, boolean pause, boolean loading, boolean motion) {
            boolean nextBuffering = visible && loading;
            boolean stateChanged = visibleIcon != visible || showPause != pause || buffering != nextBuffering
                    || motionAllowed != motion;
            if (!stateChanged) {
                syncLoop();
                return;
            }

            boolean wasBuffering = buffering;
            boolean targetChanged = showPause != pause;
            visibleIcon = visible;
            showPause = pause;
            buffering = visible && loading;
            motionAllowed = motion;
            float nextTarget = pause ? 1f : 0f;

            if (!visible) {
                morphValue = nextTarget;
                targetMorph = nextTarget;
                stop();
                invalidateSelf();
                return;
            }

            if (targetChanged || Math.abs(targetMorph - nextTarget) > 0.001f) {
                targetMorph = nextTarget;
                if (motion) {
                    startMorph = morphValue;
                    morphStartMs = SystemClock.uptimeMillis();
                } else {
                    morphValue = nextTarget;
                }
            }
            if (buffering && !wasBuffering) {
                bufferStartMs = SystemClock.uptimeMillis();
            }
            syncLoop();
            invalidateSelf();
        }

        private void syncLoop() {
            boolean needMorph = motionAllowed && Math.abs(targetMorph - morphValue) > 0.001f;
            boolean needBuffer = motionAllowed && visibleIcon && buffering;
            boolean shouldRun = (needMorph || needBuffer) && hostActive.isActive();
            if (shouldRun && !running) {
                running = true;
                handler.removeCallbacks(this);
                handler.postDelayed(this, needMorph ? FRAME_MS : BUFFER_FRAME_MS);
            } else if (!shouldRun && running) {
                running = false;
                handler.removeCallbacks(this);
            }
        }

        void stop() {
            running = false;
            handler.removeCallbacks(this);
        }

        @Override public void run() {
            if (!hostActive.isActive() || !visibleIcon) {
                running = false;
                return;
            }
            long now = SystemClock.uptimeMillis();
            boolean needMorph = false;
            if (motionAllowed && Math.abs(targetMorph - morphValue) > 0.001f) {
                float u = Math.max(0f, Math.min(1f, (now - morphStartMs) / (float) MORPH_DURATION_MS));
                float inv = 1f - u;
                float eased = 1f - inv * inv * inv;
                morphValue = startMorph + (targetMorph - startMorph) * eased;
                if (u >= 1f) morphValue = targetMorph;
                else needMorph = true;
            } else {
                morphValue = targetMorph;
            }
            boolean needBuffer = motionAllowed && buffering;
            invalidateSelf();
            if (needMorph || needBuffer) {
                handler.postDelayed(this, needMorph ? FRAME_MS : BUFFER_FRAME_MS);
            } else {
                running = false;
            }
        }

        private static float lerp(float a, float b, float t) {
            return a + (b - a) * t;
        }

        @Override public void draw(Canvas canvas) {
            if (!visibleIcon) return;
            Rect b = getBounds();
            if (b.isEmpty()) return;

            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float minDim = Math.min(b.width(), b.height());
            float t = Math.max(0f, Math.min(1f, morphValue));

            if (buffering) {
                float strokeW = Math.max(1.8f, minDim * 0.062f);
                float r = Math.max(4f, minDim * 0.44f - strokeW * 0.5f);
                arcRect.set(cx - r, cy - r, cx + r, cy + r);
                arcTrackPaint.setStrokeWidth(strokeW);
                arcTrackPaint.setColor(applyAlpha(0x2AFFFFFF));
                canvas.drawOval(arcRect, arcTrackPaint);
                float sweepAngle = motionAllowed
                        ? (((SystemClock.uptimeMillis() - bufferStartMs) * 0.28f) % 360f)
                        : -45f;
                arcPaint.setStrokeWidth(strokeW);
                arcPaint.setColor(applyAlpha((accent & 0x00FFFFFF) | 0xE6000000));
                canvas.drawArc(arcRect, sweepAngle, 96f, false, arcPaint);
            }

            // Two-half Play triangle <-> Pause bars morph (optical right nudge at Play t=0)
            float s = minDim * 0.165f;
            float ox = cx + s * 0.10f * (1f - t);

            leftHalf.rewind();
            leftHalf.moveTo(ox + s * lerp(-0.78f, -0.78f, t), cy + s * lerp(-1.02f, -0.92f, t));
            leftHalf.lineTo(ox + s * lerp(0.10f, -0.22f, t), cy + s * lerp(-0.51f, -0.92f, t));
            leftHalf.lineTo(ox + s * lerp(0.10f, -0.22f, t), cy + s * lerp(0.51f, 0.92f, t));
            leftHalf.lineTo(ox + s * lerp(-0.78f, -0.78f, t), cy + s * lerp(1.02f, 0.92f, t));
            leftHalf.close();

            rightHalf.rewind();
            rightHalf.moveTo(ox + s * lerp(0.06f, 0.22f, t), cy + s * lerp(-0.53f, -0.92f, t));
            rightHalf.lineTo(ox + s * lerp(0.96f, 0.78f, t), cy + s * lerp(0f, -0.92f, t));
            rightHalf.lineTo(ox + s * lerp(0.96f, 0.78f, t), cy + s * lerp(0f, 0.92f, t));
            rightHalf.lineTo(ox + s * lerp(0.06f, 0.22f, t), cy + s * lerp(0.53f, 0.92f, t));
            rightHalf.close();

            iconPaint.setColor(applyAlpha(0xFFF6FCFF));
            canvas.drawPath(leftHalf, iconPaint);
            canvas.drawPath(rightHalf, iconPaint);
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
            iconPaint.setColorFilter(colorFilter);
            arcPaint.setColorFilter(colorFilter);
            arcTrackPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override @SuppressWarnings("deprecation") public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * Vector speaker + animated sound wave / mute cross drawable.
     * Inspired by aaroniker's volume toggle. Zero clipPath, zero allocations in draw(), 0% idle CPU.
     */
    static final class VolumeMuteDrawable extends Drawable implements Runnable {
        private static final long ANIM_DURATION_MS = 150L;
        private static final long FRAME_MS = 16L;

        private final Handler handler;
        private final HostActiveCheck hostActive;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path speakerPath = new Path();
        private final RectF waveRect = new RectF();

        private int volumeLevel = 25;
        private int accent = DEFAULT_ACCENT;
        private boolean focused;
        private boolean motionAllowed = true;
        private boolean running;
        private int alpha = 255;

        private float muteProgress;
        private float startMute;
        private float targetMute;
        private long animStartMs;

        VolumeMuteDrawable(Handler handler, HostActiveCheck hostActive) {
            this.handler = handler;
            this.hostActive = hostActive;
            fillPaint.setStyle(Paint.Style.FILL);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
        }

        void setAccent(int accentColor) {
            if (this.accent == accentColor) return;
            this.accent = accentColor;
            invalidateSelf();
        }

        void setFocused(boolean nextFocused) {
            if (this.focused == nextFocused) return;
            this.focused = nextFocused;
            invalidateSelf();
        }

        void setVolumeLevel(int level, boolean motion) {
            int clamped = Math.max(0, Math.min(100, level));
            float nextTarget = clamped == 0 ? 1f : 0f;
            boolean levelChanged = clamped != volumeLevel;
            boolean muteChanged = Math.abs(targetMute - nextTarget) > 0.001f;
            if (!levelChanged && !muteChanged && motionAllowed == motion) return;

            volumeLevel = clamped;
            motionAllowed = motion;
            if (muteChanged) {
                targetMute = nextTarget;
                if (motion && hostActive.isActive()) {
                    startMute = muteProgress;
                    animStartMs = SystemClock.uptimeMillis();
                    if (running) handler.removeCallbacks(this);
                    running = true;
                    handler.postDelayed(this, FRAME_MS);
                } else {
                    muteProgress = nextTarget;
                    stop();
                }
            }
            invalidateSelf();
        }

        void stop() {
            running = false;
            handler.removeCallbacks(this);
        }

        @Override public void run() {
            if (!hostActive.isActive() || !motionAllowed) {
                muteProgress = targetMute;
                running = false;
                invalidateSelf();
                return;
            }
            float u = Math.max(0f, Math.min(1f, (SystemClock.uptimeMillis() - animStartMs) / (float) ANIM_DURATION_MS));
            float inv = 1f - u;
            float eased = 1f - inv * inv * inv;
            muteProgress = startMute + (targetMute - startMute) * eased;
            invalidateSelf();
            if (u < 1f) {
                handler.postDelayed(this, FRAME_MS);
            } else {
                muteProgress = targetMute;
                running = false;
            }
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;

            float w = b.width();
            float h = b.height();
            float s = Math.min(w, h);
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float m = Math.max(0f, Math.min(1f, muteProgress));

            int baseColor = focused ? 0xFFFFFFFF : (m > 0.5f ? 0xB8FFB4B4 : 0xD8CFE8F8);
            fillPaint.setColor(applyAlpha(baseColor));
            strokePaint.setStrokeWidth(Math.max(1.25f, s * 0.095f));

            // Crisp speaker body + cone on the left half
            float spLeft = cx - s * 0.42f;
            float spMid = cx - s * 0.22f;
            float spRight = cx - s * 0.02f;
            speakerPath.rewind();
            speakerPath.moveTo(spLeft, cy - s * 0.14f);
            speakerPath.lineTo(spMid, cy - s * 0.14f);
            speakerPath.lineTo(spRight, cy - s * 0.34f);
            speakerPath.lineTo(spRight, cy + s * 0.34f);
            speakerPath.lineTo(spMid, cy + s * 0.14f);
            speakerPath.lineTo(spLeft, cy + s * 0.14f);
            speakerPath.close();
            canvas.drawPath(speakerPath, fillPaint);

            // Dynamic sound wave arcs (fade & tuck inward as muteProgress -> 1)
            float waveAlpha = 1f - m;
            if (waveAlpha > 0.03f) {
                float r1 = s * (0.20f - 0.05f * m);
                int innerBase = focused ? (accent & 0x00FFFFFF) : (baseColor & 0x00FFFFFF);
                int innerA = Math.round(((baseColor >>> 24) * waveAlpha * alpha) / 255f);
                strokePaint.setColor((innerA << 24) | innerBase);
                waveRect.set(spRight - r1, cy - r1, spRight + r1, cy + r1);
                canvas.drawArc(waveRect, -50f, 100f, false, strokePaint);

                float outerPresence = volumeLevel >= 50 ? 1f : (volumeLevel >= 15 ? 0.35f : 0f);
                float outerAlpha = waveAlpha * outerPresence;
                if (outerAlpha > 0.03f) {
                    float r2 = s * (0.37f - 0.07f * m);
                    int outerA = Math.round(((baseColor >>> 24) * outerAlpha * alpha) / 255f);
                    strokePaint.setColor((outerA << 24) | (baseColor & 0x00FFFFFF));
                    waveRect.set(spRight - r2, cy - r2, spRight + r2, cy + r2);
                    canvas.drawArc(waveRect, -50f, 100f, false, strokePaint);
                }
            }

            // Crisp mute X cross (scales out gently as muteProgress -> 1)
            if (m > 0.03f) {
                float crossCx = cx + s * 0.24f;
                float crossHalf = s * 0.15f * (0.45f + 0.55f * m);
                int crossRgb = focused ? 0x00FFFFFF : 0x00FF9696;
                int crossA = Math.round((235f * m * alpha) / 255f);
                strokePaint.setColor((crossA << 24) | crossRgb);
                canvas.drawLine(crossCx - crossHalf, cy - crossHalf, crossCx + crossHalf, cy + crossHalf, strokePaint);
                canvas.drawLine(crossCx + crossHalf, cy - crossHalf, crossCx - crossHalf, cy + crossHalf, strokePaint);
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
            strokePaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override @SuppressWarnings("deprecation") public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
