package com.pmc2android.xgowther2102;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.input.InputManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Launcher principal de PMC2Android basado en LAUNCHER_UI_TEMPLATE.md:
 * 5 pestañas zero-flicker, navegación híbrida mando+touch, mini-player BGM DirectMusic,
 * SFX de consola, temas propios (la_night / tokyo_neon / mono) y cero AndroidX/Material.
 */
public class MainActivity extends Activity {

    private static final int REQ_TREE = 1003;
    private static final int REQ_BACKUP_ZIP = 1004;
    private static final int REQ_RESTORE_ZIP = 1005;
    private static final int REQ_IMPORT_MOD_ZIP = 1007;
    private static final int REQ_EXPORT_LOGS = 1006;

    private static final int TAB_PLAY = 0;
    private static final int TAB_SETTINGS = 1;
    private static final int TAB_PAD = 2;
    private static final int TAB_FILES = 3;
    private static final int TAB_INFO = 4;
    private static final int TAB_COUNT = 5;

    private static final DecelerateInterpolator UI_DECEL = new DecelerateInterpolator(1.7f);

    private GameConfig cfg;
    private Mc2Theme th;
    private boolean dataReady;
    private boolean pendingAutostart;
    private GameDataManager.Report lastReport;
    private List<ModManager.ModInfo> cachedMods = new ArrayList<>();
    private ModManager.BackupStatus cachedBackup;
    private boolean modsScannedForTree = false;
    private boolean modsScanInFlight = false;
    private String lastModsTreeStr = "";
    private boolean crashPromptShown = false;
    private UpdateChecker.Result lastUpdateResult;
    private boolean checkingUpdates = false;
    private boolean downloadingUpdate = false;
    private volatile boolean cancelUpdateDownload = false;
    private int updateProgressPct = 0;
    private String updateProgressLabel = "";
    private Runnable onModalDismiss;

    private static final int INFO_CAT_COUNT = 9;
    private static final int INFO_CAT_UPDATES = 6;
    private static final int INFO_CAT_LOGS = 2;
    private int activeTab = TAB_PLAY;
    private int settingsCat = 0;
    private int filesCat = 0;
    private int infoCat = 0;
    private int settingsScrollY, filesScrollY, infoScrollY, padScrollY;
    private int insetL, insetT, insetR, insetB;
    private int modalSeq = 0;
    private boolean onboardingShown = false;

    // Root views
    private FrameLayout outerRoot;
    private LinearLayout rootLayout;
    private LinearLayout topBar;
    private TextView topL1Btn, topR1Btn, statusPill, quickPlayBtn;
    private final TextView[] tabBtns = new TextView[TAB_COUNT];
    private FrameLayout contentFrame;
    private FrameLayout modalOverlay;
    private View lastModalView;

    // Dynamic in-place views
    private TextView heroPlayBtn;
    private TextView bgmPlayBtn;
    private RhythmEqualizerView bgmEqView;
    private ScrollView settingsSv, filesSv, infoSv, padSv;
    private LinearLayout settingsDetailCol, filesDetailCol, infoDetailCol, padListCol, padRemapCol;
    private final List<TextView> settingsRailItems = new ArrayList<>();
    private final List<TextView> filesRailItems = new ArrayList<>();
    private final List<TextView> infoRailItems = new ArrayList<>();
    private Mc2PadPreviewView padPreview;
    private TextView padPreviewInfoTv;
    private int remapCaptureGameKey = 0;

    // Stick navigation
    private int stickDir = 0; // 0 none, 1 up, 2 down, 3 left, 4 right
    private long nextStickRepeatMs = 0L;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable stickRepeatTask = new Runnable() {
        @Override
        public void run() {
            if (stickDir == 0) return;
            injectDpadForStickDir(stickDir);
            nextStickRepeatMs = SystemClock.uptimeMillis() + 120L;
            mainHandler.postDelayed(this, 120L);
        }
    };

    private InputManager inputManager;
    private final InputManager.InputDeviceListener inputListener = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int deviceId) { onControllersChanged(); }
        @Override public void onInputDeviceRemoved(int deviceId) { onControllersChanged(); }
        @Override public void onInputDeviceChanged(int deviceId) { onControllersChanged(); }
    };

    private OnBackInvokedCallback backInvokedCb;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mc2-main-worker");
        t.setDaemon(true);
        return t;
    });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().getDecorView().setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        CrashReporter.installUncaughtHandler(this);
        PortDebug.life("MainActivity.onCreate · UI v2");
        cfg = GameConfig.load(this);
        th = Mc2Theme.byId(cfg.uiTheme);
        if (savedInstanceState != null) {
            infoCat = Math.max(0, Math.min(INFO_CAT_COUNT - 1, savedInstanceState.getInt("info_cat", 0)));
            activeTab = Math.max(0, Math.min(TAB_COUNT - 1, savedInstanceState.getInt("active_tab", TAB_PLAY)));
            filesCat = Math.max(0, Math.min(2, savedInstanceState.getInt("files_cat", 0)));
        }

        if (BuildConfig.DEBUG) {
            String debugTreeId = getIntent().getStringExtra("debug_tree_id");
            if (debugTreeId != null && !debugTreeId.isEmpty()) {
                Uri debugTree = DocumentsContract.buildTreeDocumentUri(
                    "com.android.externalstorage.documents", debugTreeId);
                GameDataManager.saveTree(this, debugTree);
                PortDebug.test("DEBUG · arbol SAF fijado por adb: " + debugTreeId);
            }
        }

        GameDataManager.ensureWritableStructure(this);
        UiSfxPlayer.init(this);
        UiSfxPlayer.setEnabled(this, cfg.uiSfx);
        MenuBgmPlayer.syncFromConfig(this, cfg);
        MenuBgmPlayer.setListener(playing -> {
            if (bgmEqView != null) bgmEqView.setPlaying(playing);
            if (bgmPlayBtn != null) bgmPlayBtn.setText(playing ? t("PAUSA", "PAUSE") : "PLAY");
        });

        registerBackHandler();
        buildUi();
        applyFullscreenAndCutout();
        registerInputListener();
        runSelfCheck();
        worker.execute(() -> GpuTierDetector.detect(getApplicationContext()));

        pendingAutostart = getIntent().getBooleanExtra("autostart", false);
        validateData();
        checkForUpdates(false);

        if (getIntent().getBooleanExtra(UpdateNotifier.EXTRA_OPEN_UPDATES, false)) {
            infoCat = INFO_CAT_UPDATES;
            switchTab(TAB_INFO, false);
        }

        if (!onboardingShown) {
            onboardingShown = true;
            if (cfg.quickOnboardVer < 1) {
                mainHandler.post(() -> showQuickOnboardModal(false));
            } else if (cfg.quickWelcomeVer < 1) {
                mainHandler.post(() -> showWelcomeIntroModal(false));
            }
        }
        checkPendingCrashAsync();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("info_cat", infoCat);
        outState.putInt("active_tab", activeTab);
        outState.putInt("files_cat", filesCat);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra(UpdateNotifier.EXTRA_OPEN_UPDATES, false)) {
            infoCat = INFO_CAT_UPDATES;
            switchTab(TAB_INFO, false);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyFullscreenAndCutout();
        cfg = GameConfig.load(this);
        th = Mc2Theme.byId(cfg.uiTheme);
        UiSfxPlayer.setEnabled(this, cfg.uiSfx);
        MenuBgmPlayer.syncFromConfig(this, cfg);
        MenuBgmPlayer.startOrResume(this);
        refreshTopBarState();
        if (activeTab == TAB_PLAY) renderActiveTab(false, activeTab);
        else if (activeTab == TAB_PAD) refreshPadListInPlace();
        else if (activeTab == TAB_FILES) renderFilesDetail(false);
        if (!crashPromptShown && (modalOverlay == null || modalOverlay.getVisibility() != View.VISIBLE)) {
            checkPendingCrashAsync();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        stickDir = 0;
        mainHandler.removeCallbacks(stickRepeatTask);
        MenuBgmPlayer.pause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyFullscreenAndCutout();
    }

    @Override
    protected void onDestroy() {
        unregisterInputListener();
        unregisterBackHandler();
        mainHandler.removeCallbacks(stickRepeatTask);
        MenuBgmPlayer.setListener(null);
        worker.shutdownNow();
        super.onDestroy();
    }

    private boolean es() { return !AppLang.isEn(); }
    private String t(String esTxt, String enTxt) { return AppLang.t(esTxt, enTxt); }
    private int dp(float v) { return Mc2Theme.dp(this, v); }

    private void registerBackHandler() {
        if (Build.VERSION.SDK_INT >= 33) {
            backInvokedCb = this::handleBackAction;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, backInvokedCb);
        }
    }

    private void unregisterBackHandler() {
        if (Build.VERSION.SDK_INT >= 33 && backInvokedCb != null) {
            try { getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backInvokedCb); }
            catch (Throwable ignored) {}
            backInvokedCb = null;
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        handleBackAction();
    }

    private void handleBackAction() {
        if (modalOverlay != null && modalOverlay.getVisibility() == View.VISIBLE) {
            remapCaptureGameKey = 0;
            UiSfxPlayer.play(this, UiSfxPlayer.Sfx.BACK);
            closeModal();
        } else if (activeTab != TAB_PLAY) {
            switchTab(TAB_PLAY, true);
        } else {
            UiSfxPlayer.play(this, UiSfxPlayer.Sfx.BACK);
            finish();
        }
    }

    private void applyFullscreenAndCutout() {
        try {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            if (Build.VERSION.SDK_INT >= 30) {
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
                getWindow().setAttributes(lp);
                getWindow().setDecorFitsSystemWindows(false);
                WindowInsetsController c = getWindow().getDecorView().getWindowInsetsController();
                if (c != null) {
                    c.hide(WindowInsets.Type.systemBars());
                    c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } else {
                if (Build.VERSION.SDK_INT >= 28) {
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                    getWindow().setAttributes(lp);
                }
                getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            }
        } catch (Throwable ignored) {}
    }

    private void registerInputListener() {
        inputManager = (InputManager) getSystemService(Context.INPUT_SERVICE);
        if (inputManager != null) inputManager.registerInputDeviceListener(inputListener, mainHandler);
    }

    private void unregisterInputListener() {
        if (inputManager != null) inputManager.unregisterInputDeviceListener(inputListener);
    }

    private void onControllersChanged() {
        updatePromptBadgesInPlace();
        if (activeTab == TAB_PAD) refreshPadListInPlace();
        else if (activeTab == TAB_INFO && infoCat == 0) renderInfoDetail(false);
    }

    private void updatePromptBadgesInPlace() {
        String l1 = GamepadUtils.l1Glyph(cfg.padPrompts);
        String r1 = GamepadUtils.r1Glyph(cfg.padPrompts);
        String acc = GamepadUtils.acceptGlyph(cfg.padPrompts);
        if (topL1Btn != null) topL1Btn.setText(l1);
        if (topR1Btn != null) topR1Btn.setText(r1);
        if (heroPlayBtn != null) {
            heroPlayBtn.setText((dataReady ? t("JUGAR", "PLAY") : t("ELEGIR DATOS", "SELECT DATA"))
                + " [" + acc + "]");
        }
        if (padPreview != null) {
            padPreview.update(th, cfg.padTemplate, cfg.touchSteerMode, cfg.padPrompts,
                cfg.touchOpacity, VelocityPadView.countCustomizedControls(this), es());
        }
    }

    // ------------------------------------------------------------------ Root UI

    private void buildUi() {
        th = Mc2Theme.byId(cfg.uiTheme);
        outerRoot = new FrameLayout(this);
        outerRoot.setBackgroundColor(th.bg);

        rootLayout = new LinearLayout(this);
        rootLayout.setOrientation(LinearLayout.VERTICAL);
        rootLayout.setBackgroundColor(th.bg);

        rootLayout.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets b = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                insetL = b.left; insetT = b.top; insetR = b.right; insetB = b.bottom;
            } else if (Build.VERSION.SDK_INT >= 28) {
                DisplayCutout dc = insets.getDisplayCutout();
                if (dc != null) {
                    insetL = dc.getSafeInsetLeft(); insetT = dc.getSafeInsetTop();
                    insetR = dc.getSafeInsetRight(); insetB = dc.getSafeInsetBottom();
                } else {
                    insetL = insets.getSystemWindowInsetLeft(); insetT = insets.getSystemWindowInsetTop();
                    insetR = insets.getSystemWindowInsetRight(); insetB = insets.getSystemWindowInsetBottom();
                }
            }
            applySafePadding();
            return insets;
        });

        // Top bar (46dp)
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(th.panel);

        TextView brand = new TextView(this);
        brand.setText("MC2");
        brand.setTextColor(th.accent);
        brand.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        brand.setTypeface(Mc2Theme.fontExtraBold(this));
        brand.setLetterSpacing(0.10f);
        brand.setPadding(dp(2), 0, dp(10), 0);
        topBar.addView(brand);

        topL1Btn = th.badge(this, GamepadUtils.l1Glyph(cfg.padPrompts), th.panelAlt, th.textMuted, th.border);
        topL1Btn.setClickable(true);
        topL1Btn.setFocusable(true);
        topL1Btn.setOnClickListener(v -> switchTab((activeTab + TAB_COUNT - 1) % TAB_COUNT, true));
        topBar.addView(topL1Btn);

        HorizontalScrollView tabScroll = new HorizontalScrollView(this);
        tabScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setGravity(Gravity.CENTER_VERTICAL);
        tabRow.setPadding(dp(6), 0, dp(6), 0);
        String[] tabLabels = {
            t("JUGAR", "PLAY"), t("AJUSTES", "SETTINGS"), t("MANDO", "CONTROLS"),
            t("ARCHIVOS", "FILES"), "INFO"
        };
        for (int i = 0; i < TAB_COUNT; i++) {
            final int idx = i;
            TextView tv = new TextView(this);
            tv.setText(tabLabels[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.6f);
            tv.setTypeface(Mc2Theme.fontBold(this));
            tv.setLetterSpacing(0.06f);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(dp(10), dp(8), dp(10), dp(8));
            tv.setClickable(true);
            tv.setFocusable(true);
            tv.setOnClickListener(v -> switchTab(idx, true));
            tabRow.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
            tabBtns[i] = tv;
        }
        tabScroll.addView(tabRow);
        topBar.addView(tabScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        topR1Btn = th.badge(this, GamepadUtils.r1Glyph(cfg.padPrompts), th.panelAlt, th.textMuted, th.border);
        topR1Btn.setClickable(true);
        topR1Btn.setFocusable(true);
        topR1Btn.setOnClickListener(v -> switchTab((activeTab + 1) % TAB_COUNT, true));
        topBar.addView(topR1Btn);

        statusPill = th.badge(this, "SETUP", th.warnPillBg(), th.warn, th.warnPillBorder());
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.leftMargin = dp(8);
        topBar.addView(statusPill, spLp);

        quickPlayBtn = th.actionButton(this, t("JUGAR", "PLAY"), true);
        quickPlayBtn.setPadding(dp(14), dp(6), dp(14), dp(6));
        quickPlayBtn.setOnClickListener(v -> triggerPlayOrSelectData());
        LinearLayout.LayoutParams qpLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qpLp.leftMargin = dp(8);
        topBar.addView(quickPlayBtn, qpLp);

        rootLayout.addView(topBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));
        rootLayout.addView(th.dividerH(this));

        contentFrame = new FrameLayout(this);
        rootLayout.addView(contentFrame, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        outerRoot.addView(rootLayout, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Modal overlay [Z1]
        modalOverlay = new FrameLayout(this);
        modalOverlay.setBackgroundColor(th.scrimModal());
        modalOverlay.setVisibility(View.GONE);
        modalOverlay.setClickable(true);
        modalOverlay.setOnClickListener(v -> {
            UiSfxPlayer.play(this, UiSfxPlayer.Sfx.BACK);
            closeModal();
        });
        outerRoot.addView(modalOverlay, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(outerRoot);
        applySafePadding();
        refreshTopBarState();
        renderActiveTab(false, activeTab);
    }

    private void applySafePadding() {
        if (topBar != null) {
            topBar.setPadding(Math.max(dp(10), insetL), Math.max(0, insetT / 2), Math.max(dp(10), insetR), 0);
        }
        if (contentFrame != null) {
            if (activeTab == TAB_PLAY) {
                contentFrame.setPadding(0, 0, 0, 0);
            } else {
                contentFrame.setPadding(Math.max(dp(12), insetL), dp(10),
                    Math.max(dp(12), insetR), Math.max(dp(10), insetB / 2));
            }
        }
    }

    private void refreshTopBarState() {
        boolean hasUpd = lastUpdateResult != null && lastUpdateResult.ok && lastUpdateResult.updateAvailable;
        for (int i = 0; i < TAB_COUNT; i++) {
            TextView tv = tabBtns[i];
            if (tv == null) continue;
            boolean act = (i == activeTab);
            if (i == TAB_INFO) {
                tv.setText(hasUpd ? "INFO \u25CF" : "INFO");
            }
            tv.setTextColor(act ? th.accent : (i == TAB_INFO && hasUpd ? th.warn : th.textMuted));
            tv.setBackground(act
                ? th.topAccentBorderBox(this, th.panelAlt, th.accent, th.accent, 2f)
                : null);
        }
        if (statusPill != null) {
            if (dataReady) {
                statusPill.setText(t("LISTO", "READY"));
                statusPill.setTextColor(th.ok);
                statusPill.setBackground(th.boxRounded(th.okPillBg(), th.okPillBorder(), Math.max(1, dp(1)), dp(2)));
            } else {
                statusPill.setText("SETUP");
                statusPill.setTextColor(th.warn);
                statusPill.setBackground(th.boxRounded(th.warnPillBg(), th.warnPillBorder(), Math.max(1, dp(1)), dp(2)));
            }
        }
        if (quickPlayBtn != null) {
            quickPlayBtn.setText(dataReady ? t("JUGAR", "PLAY") : t("DATOS", "DATA"));
        }
        updatePromptBadgesInPlace();
    }

    private void switchTab(int newTab, boolean withSfx) {
        if (newTab == activeTab && contentFrame.getChildCount() > 0) return;
        int prev = activeTab;
        saveScrollPositions();
        activeTab = newTab;
        if (withSfx) UiSfxPlayer.play(this, newTab == TAB_PLAY && prev != TAB_PLAY
            ? UiSfxPlayer.Sfx.BACK : UiSfxPlayer.Sfx.TAB);
        refreshTopBarState();
        applySafePadding();
        renderActiveTab(true, prev);
    }

    private void saveScrollPositions() {
        if (settingsSv != null) settingsScrollY = settingsSv.getScrollY();
        if (filesSv != null) filesScrollY = filesSv.getScrollY();
        if (infoSv != null) infoScrollY = infoSv.getScrollY();
        if (padSv != null) padScrollY = padSv.getScrollY();
    }

    private void renderActiveTab(boolean animate, int prevTab) {
        contentFrame.removeAllViews();
        View view;
        switch (activeTab) {
            case TAB_PLAY: view = buildPlayTab(); break;
            case TAB_SETTINGS: view = buildSettingsTab(); break;
            case TAB_PAD: view = buildPadTab(); break;
            case TAB_FILES: view = buildFilesTab(); break;
            default: view = buildInfoTab(); break;
        }
        contentFrame.addView(view, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (animate) {
            float dx = (activeTab >= prevTab) ? dp(22) : -dp(22);
            view.setAlpha(0f);
            view.setTranslationX(dx);
            view.animate().alpha(1f).translationX(0f).setDuration(200L)
                .setInterpolator(UI_DECEL).start();
        }
    }

    private void animateSubPaneEnter(View v) {
        v.setAlpha(0f);
        v.setTranslationY(dp(12));
        v.animate().alpha(1f).translationY(0f).setDuration(170L)
            .setInterpolator(UI_DECEL).start();
    }

    // ------------------------------------------------------------------ TAB 0: JUGAR

    private View buildPlayTab() {
        boolean isHero = "hero".equals(cfg.homeStyle);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int safeL = Math.max(dp(16), insetL);
        int safeR = Math.max(dp(16), insetR);
        int safeB = Math.max(dp(8), insetB / 2);

        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(th.bg);

        // Layer 0: Backdrop + directional scrims
        ImageView bgImg = new ImageView(this);
        bgImg.setImageResource(R.drawable.hero_mc2);
        if (isHero) {
            bgImg.setScaleType(ImageView.ScaleType.MATRIX);
            bgImg.post(() -> {
                if (bgImg.getDrawable() == null) return;
                int vw = bgImg.getWidth(), vh = bgImg.getHeight();
                int dw = bgImg.getDrawable().getIntrinsicWidth();
                int dh = bgImg.getDrawable().getIntrinsicHeight();
                if (vw <= 0 || vh <= 0 || dw <= 0 || dh <= 0) return;
                float scale = Math.max((float) vh / dh, (vw * 0.62f) / dw);
                float drawW = dw * scale;
                Matrix m = new Matrix();
                m.setScale(scale, scale);
                m.postTranslate(vw - drawW, (vh - dh * scale) * 0.5f);
                bgImg.setImageMatrix(m);
            });
            stage.addView(bgImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            View scrimH = new View(this);
            scrimH.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{
                th.bgTranslucent(0xFA), th.bgTranslucent(0xEC), th.bgTranslucent(0xCC),
                th.bgTranslucent(0x3A), th.bgTranslucent(0x08)
            }));
            stage.addView(scrimH, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            View scrimV = new View(this);
            scrimV.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{
                th.bgTranslucent(0xF5), th.bgTranslucent(0x60), th.bgTranslucent(0x00)
            }));
            stage.addView(scrimV, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            bgImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            bgImg.setAlpha(0.20f);
            stage.addView(bgImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            View scrim = new View(this);
            scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{
                th.bgTranslucent(0xD0), th.bgTranslucent(0xAA), th.bgTranslucent(0xF2)
            }));
            stage.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        // Layer 1: Foreground
        LinearLayout fg = new LinearLayout(this);
        fg.setOrientation(LinearLayout.VERTICAL);

        LinearLayout heroRow = new LinearLayout(this);
        heroRow.setOrientation(LinearLayout.HORIZONTAL);
        heroRow.setGravity(Gravity.CENTER_VERTICAL);
        heroRow.setPadding(safeL, dp(8), safeR, dp(8));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setGravity(Gravity.CENTER_VERTICAL);

        // Badges
        LinearLayout badges = new LinearLayout(this);
        badges.setOrientation(LinearLayout.HORIZONTAL);
        badges.setGravity(Gravity.CENTER_VERTICAL);
        TextView stBadge = th.badge(this,
            dataReady ? t("LISTO", "READY") : "SETUP",
            dataReady ? th.okPillBg() : th.warnPillBg(),
            dataReady ? th.ok : th.warn,
            dataReady ? th.okPillBorder() : th.warnPillBorder());
        badges.addView(stBadge);
        TextView idBadge = th.badge(this, "MC2 PC · v" + BuildConfig.VERSION_TAG,
            th.panelTranslucent(0xDD), th.ivory, th.border);
        LinearLayout.LayoutParams idLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        idLp.leftMargin = dp(6);
        badges.addView(idBadge, idLp);
        TextView reqBadge = th.badge(this,
            dataReady ? "mc2.exe + .DAT OK" : "mc2.exe + .DAT",
            th.panelTranslucent(0xDD), dataReady ? th.accent2 : th.textMuted, th.border);
        LinearLayout.LayoutParams rqLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rqLp.leftMargin = dp(6);
        badges.addView(reqBadge, rqLp);
        left.addView(badges);

        TextView title = new TextView(this);
        title.setText("Midnight Club II");
        title.setTextColor(th.ivory);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, isHero ? 20f : 18.5f);
        title.setTypeface(Mc2Theme.fontExtraBold(this));
        title.setLineSpacing(0f, 0.94f);
        title.setMaxLines(2);
        LinearLayout.LayoutParams tiLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tiLp.topMargin = dp(4);
        left.addView(title, tiLp);

        TextView sub = new TextView(this);
        sub.setText(t("L.A. · Paris · Tokyo · Recompilación estática ARM64",
                      "L.A. · Paris · Tokyo · ARM64 Static Recomp"));
        sub.setTextColor(th.textMuted);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
        sub.setTypeface(Mc2Theme.fontRegular(this));
        sub.setMaxLines(1);
        LinearLayout.LayoutParams suLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        suLp.topMargin = dp(2);
        left.addView(sub, suLp);

        // BGM mini-player (52dp) using official MC2 Soundtrack cover + DirectMusic fe_hard_01
        LinearLayout player = new LinearLayout(this);
        player.setOrientation(LinearLayout.HORIZONTAL);
        player.setGravity(Gravity.CENTER_VERTICAL);
        player.setPadding(dp(6), dp(5), dp(6), dp(5));
        player.setBackground(th.boxRounded(th.panelTranslucent(0xEE), th.border, Math.max(1, dp(1)), dp(2)));
        LinearLayout.LayoutParams plLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        plLp.topMargin = dp(7);

        ImageView cover = new ImageView(this);
        cover.setImageResource(R.drawable.bgm_menu_cover);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(th.box(th.bg, th.border, Math.max(1, dp(1))));
        player.addView(cover, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout trackInfo = new LinearLayout(this);
        trackInfo.setOrientation(LinearLayout.VERTICAL);
        TextView trTitle = new TextView(this);
        trTitle.setText("Main Menu Theme (fe_hard_01)");
        trTitle.setTextColor(th.ivory);
        trTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.6f);
        trTitle.setTypeface(Mc2Theme.fontBold(this));
        trTitle.setSingleLine(true);
        trTitle.setEllipsize(TextUtils.TruncateAt.END);
        trackInfo.addView(trTitle);
        TextView trSub = new TextView(this);
        trSub.setText("Rockstar San Diego · DirectMusic DLS2 (dmsynth.dll)");
        trSub.setTextColor(th.textMuted);
        trSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.2f);
        trSub.setTypeface(Mc2Theme.fontRegular(this));
        trSub.setMaxLines(2);
        trackInfo.addView(trSub);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        trLp.leftMargin = dp(8);
        trLp.rightMargin = dp(6);
        player.addView(trackInfo, trLp);

        bgmEqView = new RhythmEqualizerView(this, th);
        bgmEqView.setBarsOnly(true);
        bgmEqView.setPlaying(MenuBgmPlayer.isPlaying());
        LinearLayout.LayoutParams eqLp = new LinearLayout.LayoutParams(dp(36), dp(24));
        eqLp.rightMargin = dp(6);
        player.addView(bgmEqView, eqLp);

        bgmPlayBtn = new TextView(this);
        bgmPlayBtn.setText(MenuBgmPlayer.isPlaying() ? t("PAUSA", "PAUSE") : "PLAY");
        bgmPlayBtn.setTextColor(th.accentText);
        bgmPlayBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f);
        bgmPlayBtn.setTypeface(Mc2Theme.fontExtraBold(this));
        bgmPlayBtn.setGravity(Gravity.CENTER);
        bgmPlayBtn.setBackground(th.focusableButtonBg(this, th.accent, th.accent, th.ivory, 2f));
        bgmPlayBtn.setClickable(true);
        bgmPlayBtn.setFocusable(true);
        bgmPlayBtn.setOnClickListener(v -> {
            UiSfxPlayer.play(this, UiSfxPlayer.Sfx.MOVE);
            MenuBgmPlayer.togglePlayPause(this);
            cfg.bgmEnabled = MenuBgmPlayer.isEnabled(this);
            cfg.save(this);
        });
        player.addView(bgmPlayBtn, new LinearLayout.LayoutParams(dp(54), dp(36)));
        left.addView(player, plLp);

        // CTA Row
        LinearLayout ctaRow = new LinearLayout(this);
        ctaRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams ctaLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ctaLp.topMargin = dp(8);

        String acc = GamepadUtils.acceptGlyph(cfg.padPrompts);
        heroPlayBtn = th.actionButton(this,
            (dataReady ? t("JUGAR", "PLAY") : t("ELEGIR DATOS", "SELECT DATA")) + " [" + acc + "]", true);
        heroPlayBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        heroPlayBtn.setPadding(dp(18), dp(9), dp(18), dp(9));
        heroPlayBtn.setOnClickListener(v -> triggerPlayOrSelectData());
        ctaRow.addView(heroPlayBtn, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)));

        TextView padBtn = new TextView(this);
        padBtn.setText(t("MANDO", "CONTROLS"));
        padBtn.setTextColor(th.ivory);
        padBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        padBtn.setTypeface(Mc2Theme.fontBold(this));
        padBtn.setLetterSpacing(0.07f);
        padBtn.setGravity(Gravity.CENTER);
        padBtn.setPadding(dp(15), dp(9), dp(15), dp(9));
        padBtn.setBackground(th.focusableButtonBg(this, th.panelTranslucent(0xCC), th.accent2, th.ivory, 2f));
        padBtn.setClickable(true);
        padBtn.setFocusable(true);
        padBtn.setOnClickListener(v -> switchTab(TAB_PAD, true));
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
        pbLp.leftMargin = dp(10);
        ctaRow.addView(padBtn, pbLp);
        left.addView(ctaRow, ctaLp);

        // Borderless telemetry line
        TextView tel = new TextView(this);
        String folder = GameDataManager.selectedFolderLabel(this);
        tel.setText(cfg.rendererName() + " · " + cfg.scalePercent + "% · " + cfg.fpsLabel()
            + (cfg.mc2hEnabled ? " · MC2HOOK" : "")
            + (folder != null && !folder.isEmpty() ? " · " + folder : ""));
        tel.setTextColor(Mc2Theme.withAlpha(th.text, 0xCC));
        tel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        tel.setTypeface(Typeface.MONOSPACE);
        tel.setSingleLine(true);
        tel.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams telLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        telLp.topMargin = dp(9);
        left.addView(tel, telLp);

        heroRow.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT,
            isHero ? 1.25f : 1.12f));

        if (isHero) {
            heroRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 0.9f));
        } else {
            LinearLayout right = new LinearLayout(this);
            right.setOrientation(LinearLayout.VERTICAL);
            right.setGravity(Gravity.CENTER);
            LinearLayout artFrame = new LinearLayout(this);
            artFrame.setOrientation(LinearLayout.VERTICAL);
            artFrame.setPadding(dp(2), dp(3), dp(2), dp(2));
            artFrame.setBackground(th.topAccentBorderBox(this, th.bgTranslucent(0xF5), th.accent2, th.accent, 3f));

            int maxCardW = Math.min(dp(370), Math.round((dm.widthPixels - safeL - safeR - dp(18)) * 0.44f));
            int maxPosterH = Math.max(dp(120), Math.min(Math.round(maxCardW * 9f / 16f), dm.heightPixels - dp(165)));
            ImageView poster = new ImageView(this);
            poster.setImageResource(R.drawable.hero_mc2);
            poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
            artFrame.addView(poster, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxPosterH));

            TextView cap = new TextView(this);
            String capTxt = lastReport != null && lastReport.ready
                ? (GameDataManager.human(lastReport.totalBytes) + " · " + lastReport.folderLabel)
                : t("Sin carpeta SAF verificada", "No verified SAF folder");
            cap.setText(capTxt);
            cap.setTextColor(th.textMuted);
            cap.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f);
            cap.setTypeface(Typeface.MONOSPACE);
            cap.setSingleLine(true);
            cap.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            cap.setPadding(dp(8), dp(4), dp(8), dp(4));
            cap.setBackgroundColor(th.bgTranslucent(0xE0));
            artFrame.addView(cap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            right.addView(artFrame, new LinearLayout.LayoutParams(maxCardW, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.96f);
            rLp.leftMargin = dp(16);
            heroRow.addView(right, rLp);
        }

        fg.addView(heroRow, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        fg.addView(th.dividerH(this));

        // Bottom strip: 5 interactive tiles
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setBackgroundColor(th.panelTranslucent(0xEE));
        strip.setPadding(safeL, dp(7), safeR, safeB);

        strip.addView(makeHomeTile(t("MANDO", "PAD"),
            GamepadUtils.hasPhysicalGamepad() ? t("Físico OK", "Pad Ready") : cfg.schemeLabel(),
            th.accent2, () -> switchTab(TAB_PAD, true)), tileLp(false));
        strip.addView(makeHomeTile("VIDEO", cfg.presetName() + " · " + cfg.scalePercent + "%",
            th.accent, () -> { settingsCat = 0; switchTab(TAB_SETTINGS, true); }), tileLp(true));
        strip.addView(makeHomeTile(t("DATOS", "DATA"),
            dataReady ? t("Verificado", "Verified") : t("Configurar", "Setup"),
            dataReady ? th.ok : th.warn, () -> { filesCat = 0; switchTab(TAB_FILES, true); }), tileLp(true));
        int modCount = ModManager.getEnabledMods(this).size();
        strip.addView(makeHomeTile("MODS",
            modCount > 0 ? (modCount + t(" activos", " active")) : t("Overlay .ZIP", "Overlay .ZIP"),
            th.accent2, () -> { filesCat = 1; switchTab(TAB_FILES, true); }), tileLp(true));
        strip.addView(makeHomeTile("SAVES / LOGS",
            LauncherDialogs.listLocalUserdata(this).size() + t(" guardados", " saves"),
            th.ivory, () -> { filesCat = 2; switchTab(TAB_FILES, true); }), tileLp(true));

        fg.addView(strip, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        stage.addView(fg, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        heroPlayBtn.post(() -> {
            if (activeTab == TAB_PLAY && modalOverlay.getVisibility() != View.VISIBLE) {
                heroPlayBtn.requestFocus();
            }
        });
        return stage;
    }

    private LinearLayout.LayoutParams tileLp(boolean addGap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (addGap) lp.leftMargin = dp(8);
        return lp;
    }

    private View makeHomeTile(String key, String val, int accentCol, Runnable onClick) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setMinimumHeight(dp(50));
        box.setPadding(dp(10), dp(7), dp(8), dp(7));
        box.setBackground(th.focusableTopAccentTile(this, th.panel, th.panelAlt, th.border, th.accent, accentCol, 2.5f));
        box.setClickable(true);
        box.setFocusable(true);
        box.setOnClickListener(v -> onClick.run());

        TextView k = new TextView(this);
        k.setText(key);
        k.setTextColor(th.textMuted);
        k.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        k.setTypeface(Mc2Theme.fontMedium(this));
        k.setLetterSpacing(0.08f);
        k.setSingleLine(true);
        box.addView(k);

        TextView v = new TextView(this);
        v.setText(val);
        v.setTextColor(th.ivory);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        v.setTypeface(Mc2Theme.fontBold(this));
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vLp.topMargin = dp(2);
        box.addView(v, vLp);
        return box;
    }

    // ------------------------------------------------------------------ TAB 1: AJUSTES

    private View buildSettingsTab() {
        String[] cats = {
            t("GRÁFICOS", "GRAPHICS"), t("RENDIMIENTO", "PERFORMANCE"),
            "MC2HOOK", t("MÉTRICAS", "METRICS"), t("SISTEMA", "SYSTEM")
        };
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);

        settingsRailItems.clear();
        LinearLayout rail = makeRail(dp(148), cats, settingsCat, settingsRailItems, idx -> {
            settingsCat = idx;
            settingsScrollY = 0;
            updateRailSelection(settingsRailItems, settingsCat);
            UiSfxPlayer.play(this, UiSfxPlayer.Sfx.MOVE);
            renderSettingsDetail(true);
        });
        row.addView(rail, new LinearLayout.LayoutParams(dp(148), ViewGroup.LayoutParams.MATCH_PARENT));

        settingsSv = new ScrollView(this);
        settingsSv.setVerticalScrollBarEnabled(false);
        settingsDetailCol = new LinearLayout(this);
        settingsDetailCol.setOrientation(LinearLayout.VERTICAL);
        settingsDetailCol.setPadding(dp(14), dp(10), dp(14), dp(14));
        settingsDetailCol.setBackground(th.box(th.panel, th.border, Math.max(1, dp(1))));
        settingsSv.addView(settingsDetailCol);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        svLp.leftMargin = dp(10);
        row.addView(settingsSv, svLp);

        renderSettingsDetail(false);
        settingsSv.post(() -> settingsSv.scrollTo(0, settingsScrollY));
        return row;
    }

    private void renderSettingsDetail(boolean animate) {
        if (settingsDetailCol == null) return;
        settingsDetailCol.removeAllViews();

        if (settingsCat == 0) {
            addGlossaryBar(settingsDetailCol, GraphicsGlossary.CAT_GFX,
                t("Calidad visual del backend D3D9 → GLES 3.0.", "Visual quality for D3D9 → GLES 3.0 backend."));
            addChoiceRow(settingsDetailCol, t("Perfil rápido", "Graphics preset"),
                t("Ajuste automático según tu GPU; cambiar una opción pasa a Personalizado.",
                  "Auto-tunes options for your GPU tier; changing any setting switches to Custom."),
                new String[]{ t("Rec.", "Rec."), t("Bajos", "Low"), t("Medios", "Mid"), t("Alto", "High"), t("Pers.", "Custom") },
                cfg.gfxPreset, idx -> {
                    cfg.applyPreset(this, idx);
                    cfg.save(this);
                    renderSettingsDetail(false);
                });
            addChoiceRow(settingsDetailCol, t("Backend", "Renderer"),
                t("GLES 3.0 habilita MSAA y escala >100%. Usa GLES 2.0 si tu GPU presenta pantalla negra o fallos de FBO.",
                  "GLES 3.0 enables MSAA and >100% scale. Use GLES 2.0 if your GPU shows a black screen or FBO glitches."),
                new String[]{ "GLES 3.0", "GLES 2.0" },
                cfg.renderer, idx -> { cfg.renderer = idx; cfg.gfxPreset = GameConfig.PRESET_CUSTOM; cfg.save(this); });
            addSeekRow(settingsDetailCol, t("Escala de resolución", "Resolution scale"),
                t("70-80% sube FPS en gamas bajas (Mali-G52); 100% es nativa; >100% supersampling en GLES 3.0.",
                  "70-80% boosts FPS on entry GPUs (Mali-G52); 100% is native; >100% supersamples on GLES 3.0."),
                cfg.scalePercent, 50, 200, 10, "%", val -> {
                    cfg.scalePercent = val; cfg.gfxPreset = GameConfig.PRESET_CUSTOM; cfg.save(this);
                });
            addChoiceRow(settingsDetailCol, t("Relación de aspecto", "Aspect ratio"),
                t("Encuadre de la imagen en pantalla: 16:9 estándar, Completa (20:9/ultrawide) o 4:3 clásico.",
                  "Screen framing: standard 16:9, Fullscreen (20:9/ultrawide) or classic 4:3."),
                new String[]{ "16:9", t("Completa", "Fullscreen"), "4:3" },
                Math.max(0, Math.min(2, cfg.aspectMode)), idx -> { cfg.aspectMode = idx; cfg.save(this); });
            addChoiceRow(settingsDetailCol, t("Widescreen Hor+ (3D)", "Widescreen Hor+ (3D)"),
                t("Evita estirar coches y ruedas en 16:9 / 20:9", "Prevents stretched cars/wheels on 16:9 / 20:9"),
                new String[]{ "OFF", "ON" },
                cfg.widescreenFix ? 1 : 0, idx -> { cfg.widescreenFix = idx == 1; cfg.save(this); });
            addSeekRow(settingsDetailCol, "FOV 3D",
                t("Campo de visión horizontal de la cámara. Más alto amplía los lados sin deformar la cabina.",
                  "Horizontal camera field of view. Higher widens peripheral view without stretching the car."),
                cfg.widescreenFov, 85, 125, 5, "%", val -> {
                    cfg.widescreenFov = val; cfg.save(this);
                });
            addChoiceRow(settingsDetailCol, "MSAA",
                t("Suavizado geométrico por FBO offscreen (solo GLES 3.0). Coste medio-alto en GPU.",
                  "Offscreen FBO geometric anti-aliasing (GLES 3.0 only). Medium-high GPU cost."),
                new String[]{ "OFF", "2×", "4×" },
                cfg.msaaSamples == 4 ? 2 : (cfg.msaaSamples == 2 ? 1 : 0), idx -> {
                    cfg.msaaSamples = (idx == 2 ? 4 : (idx == 1 ? 2 : 0));
                    cfg.gfxPreset = GameConfig.PRESET_CUSTOM; cfg.save(this);
                });
            addChoiceRow(settingsDetailCol, "FXAA",
                t("Suavizado ligero por post-proceso; elimina bordes dentados con mínimo impacto en FPS.",
                  "Lightweight post-process AA; softens jagged edges with minimal FPS cost."),
                new String[]{ "OFF", "ON" },
                cfg.fxaaEnabled ? 1 : 0, idx -> { cfg.fxaaEnabled = idx == 1; cfg.gfxPreset = GameConfig.PRESET_CUSTOM; cfg.save(this); });
            addChoiceRow(settingsDetailCol, "Bloom",
                t("Halo luminoso en faros y neón nocturno. Desactívalo en GPUs de entrada para ganar FPS.",
                  "Glow halo on headlights and night neon. Disable on entry GPUs to gain FPS."),
                new String[]{ "OFF", "ON" },
                cfg.bloomEnabled ? 1 : 0, idx -> { cfg.bloomEnabled = idx == 1; cfg.gfxPreset = GameConfig.PRESET_CUSTOM; cfg.save(this); });
            addSeekRow(settingsDetailCol, t("Intensidad Bloom", "Bloom strength"),
                t("Controla el brillo del halo de luces cuando Bloom está activo.",
                  "Controls headlight and neon glow intensity when Bloom is enabled."),
                cfg.bloomStrength, 10, 100, 5, "%", val -> { cfg.bloomStrength = val; cfg.save(this); });
            addChoiceRow(settingsDetailCol, t("Filtrado anisotrópico", "Anisotropic filtering"),
                t("Mantiene nítido el asfalto a lo lejos y en ángulos bajos; OFF ahorra ancho de banda en Mali.",
                  "Keeps distant road textures sharp at low angles; OFF saves memory bandwidth on Mali."),
                new String[]{ "OFF", "4×", "8×", "16×" },
                cfg.anisoLevel >= 16 ? 3 : (cfg.anisoLevel >= 8 ? 2 : (cfg.anisoLevel >= 4 ? 1 : 0)), idx -> {
                    cfg.anisoLevel = idx == 3 ? 16 : (idx == 2 ? 8 : (idx == 1 ? 4 : 0));
                    cfg.gfxPreset = GameConfig.PRESET_CUSTOM; cfg.save(this);
                });
            addChoiceRow(settingsDetailCol, "Mipmaps",
                t("Reduce el parpadeo de texturas lejanas y mejora caché de GPU; consume un poco más de VRAM.",
                  "Reduces shimmering on distant textures and aids GPU cache; uses slightly more VRAM."),
                new String[]{ "OFF", "ON" },
                cfg.mipmapsEnabled ? 1 : 0, idx -> { cfg.mipmapsEnabled = idx == 1; cfg.gfxPreset = GameConfig.PRESET_CUSTOM; cfg.save(this); });
            addChoiceRow(settingsDetailCol, t("Filtro lineal", "Linear filter"),
                t("Suaviza las texturas (bilineal). OFF da aspecto pixelado retro.",
                  "Smooths textures (bilinear). OFF gives a sharp pixelated retro look."),
                new String[]{ "OFF", "ON" },
                cfg.linearFilter ? 1 : 0, idx -> { cfg.linearFilter = idx == 1; cfg.save(this); });
            addChoiceRow(settingsDetailCol, t("Niebla atmosférica", "Atmospheric fog"),
                t("Niebla original de MC2 que da profundidad nocturna y oculta el horizonte.",
                  "Original MC2 fog adding night depth and blending distant horizon pop-in."),
                new String[]{ "OFF", "ON" },
                cfg.fogEnabled ? 1 : 0, idx -> { cfg.fogEnabled = idx == 1; cfg.save(this); });
            addChoiceRow(settingsDetailCol, t("Nitidez nocturna", "Night enhance"),
                t("Realza contraste y saturación en calles oscuras mediante post-proceso.",
                  "Boosts contrast and saturation on dark streets via post-processing."),
                new String[]{ "OFF", "ON" },
                cfg.nightEnhance ? 1 : 0, idx -> { cfg.nightEnhance = idx == 1; cfg.save(this); });
            addSeekRow(settingsDetailCol, "Gamma",
                t("Ajusta el brillo global de la imagen (100% = neutro).",
                  "Adjusts overall image brightness (100% = neutral)."),
                cfg.gammaPercent, 80, 130, 5, "%", val -> {
                    cfg.gammaPercent = val; cfg.save(this);
                });
            addChoiceRow(settingsDetailCol, "Depth 24-bit",
                t("Z-buffer más preciso para evitar parpadeo en superficies lejanas; 16-bit es más ligero.",
                  "Higher-precision Z-buffer to prevent distant z-fighting; 16-bit is lighter."),
                new String[]{ "16-bit", "24-bit" },
                cfg.depth24 ? 1 : 0, idx -> { cfg.depth24 = idx == 1; cfg.save(this); });
            addChoiceRow(settingsDetailCol, "Dither",
                t("Atenúa bandas de color en cielos y sombras oscuras.",
                  "Reduces color banding in dark skies and gradients."),
                new String[]{ "OFF", "ON" },
                cfg.ditherEnabled ? 1 : 0, idx -> { cfg.ditherEnabled = idx == 1; cfg.save(this); });
        } else if (settingsCat == 1) {
            addGlossaryBar(settingsDetailCol, GraphicsGlossary.CAT_PERF,
                t("Control de cuadros, GPU transform y flags de arranque.", "Frame pacing, GPU vertex transform and launch flags."));
            addChoiceRow(settingsDetailCol, t("Límite FPS", "FPS cap"),
                t("30 FPS ofrece ritmo estable y menor calor en gamas bajas; 60 FPS es la velocidad ideal de MC2.",
                  "30 FPS gives steady pacing and lower heat on entry devices; 60 FPS is ideal for MC2."),
                new String[]{ "30", "60", "90", "120", t("Libre", "Free") },
                cfg.fpsCap == 30 ? 0 : (cfg.fpsCap == 60 ? 1 : (cfg.fpsCap == 90 ? 2 : (cfg.fpsCap == 120 ? 3 : 4))),
                idx -> {
                    cfg.fpsCap = idx == 0 ? 30 : (idx == 1 ? 60 : (idx == 2 ? 90 : (idx == 3 ? 120 : 0)));
                    cfg.save(this);
                });
            addChoiceRow(settingsDetailCol, "VSync",
                t("Sincroniza cuadros con el refresco de pantalla para evitar tearing y estabilizar 30/60 FPS.",
                  "Syncs frames with display refresh to eliminate tearing and lock 30/60 FPS pacing."),
                new String[]{ "OFF", "ON" },
                cfg.vsync ? 1 : 0, idx -> { cfg.vsync = idx == 1; cfg.save(this); });
            addChoiceRow(settingsDetailCol, "HW Vertex Transform",
                t("Vértices estáticos procesados en GPU (GLES 3.0). Reduce carga de CPU; desactívalo si ves geometría corrupta.",
                  "Static world vertices transformed on GPU (GLES 3.0). Offloads CPU; disable if geometry glitches."),
                new String[]{ "OFF", "ON" }, cfg.hwVertexTransform ? 1 : 0,
                idx -> { cfg.hwVertexTransform = idx == 1; cfg.gfxPreset = GameConfig.PRESET_CUSTOM; cfg.save(this); });
            addActionRow(settingsDetailCol,
                t("Argumentos de arranque: ", "Launch args: ") + cfg.argsSummary(),
                t("EDITAR FLAGS", "EDIT FLAGS"), false, this::showArgsModal);
            addNote(settingsDetailCol, t("Consejo: Si la app detectó un crash de arranque previo, se desactiva automáticamente MSAA/Bloom/HW VTX.",
                "Tip: If a previous boot crash is detected, safe mode automatically turns off MSAA/Bloom/HW VTX."));
        } else if (settingsCat == 2) {
            addGlossaryBar(settingsDetailCol, GraphicsGlossary.CAT_HOOK,
                t("Adaptación nativa ARM64 de jtxredline/mc2hook.", "Native ARM64 adaptation of jtxredline/mc2hook."));
            addChoiceRow(settingsDetailCol, t("Activar MC2HOOK", "Enable MC2HOOK"),
                t("Habilita parches comunitarios opcionales (reflejos, física, distancia de dibujado, OpenSpy).",
                  "Enables optional community patches (reflections, physics, draw distance, OpenSpy)."),
                new String[]{ "OFF", "ON" }, cfg.mc2hEnabled ? 1 : 0,
                idx -> { cfg.mc2hEnabled = idx == 1; cfg.save(this); renderSettingsDetail(false); });
            if (cfg.mc2hEnabled) {
                addChoiceRow(settingsDetailCol, "OpenSpy", t("Multijugador comunitario alternativo a GameSpy.", "Community multiplayer replacement for GameSpy."),
                    new String[]{ "OFF", "ON" }, cfg.mc2hOpenSpy ? 1 : 0,
                    idx -> { cfg.mc2hOpenSpy = idx == 1; cfg.save(this); });
                addChoiceRow(settingsDetailCol, "Multi-DAT",
                    t("Monta paquetes .dat extra desde la carpeta de datos/mods.",
                      "Mounts extra .dat archives from the game data/mods folder."),
                    new String[]{ "OFF", "ON" },
                    cfg.mc2hMultiDat ? 1 : 0, idx -> { cfg.mc2hMultiDat = idx == 1; cfg.save(this); });
                addChoiceRow(settingsDetailCol, t("Resolución reflejos", "Reflection res"),
                    t("Nitidez del cubemap reflejado en la carrocería; 512/1024 exigen más GPU.",
                      "Sharpness of car body reflection cubemap; 512/1024 require more GPU power."),
                    new String[]{ "128", "256", "512", "1024" },
                    cfg.mc2hReflectionRes == 128 ? 0 : (cfg.mc2hReflectionRes == 256 ? 1 : (cfg.mc2hReflectionRes == 1024 ? 3 : 2)),
                    idx -> {
                        cfg.mc2hReflectionRes = idx == 0 ? 128 : (idx == 1 ? 256 : (idx == 3 ? 1024 : 512));
                        cfg.save(this);
                    });
                addChoiceRow(settingsDetailCol, t("Reflejos sin salto", "No-skip reflections"),
                    t("Actualiza los reflejos cada cuadro en lugar de intercalar; más fluido pero más pesado.",
                      "Updates reflections every frame instead of skipping frames; smoother but heavier."),
                    new String[]{ "OFF", "ON" }, cfg.mc2hReflNoSkip ? 1 : 0,
                    idx -> { cfg.mc2hReflNoSkip = idx == 1; cfg.save(this); });
                addChoiceRow(settingsDetailCol, t("Modelos IA jugador", "AI player models"),
                    t("Permite usar los modelos de alta calidad del jugador en rivales de IA.",
                      "Allows higher-detail player car models on AI rivals."),
                    new String[]{ "OFF", "ON" }, cfg.mc2hAiPlayerModels ? 1 : 0,
                    idx -> { cfg.mc2hAiPlayerModels = idx == 1; cfg.save(this); });
                addSeekRow(settingsDetailCol, t("Escala sombras", "Shadow scale"),
                    t("Intensidad y densidad de la sombra proyectada bajo los coches (50% = original).",
                      "Darkness and density of cast car shadows (50% = original)."),
                    cfg.mc2hShadowPercent, 50, 150, 10, "%", val -> { cfg.mc2hShadowPercent = val; cfg.save(this); });
                addChoiceRow(settingsDetailCol, "Body Shader",
                    t("Aplica sombreado especular mejorado en carrocerías (experimental).",
                      "Applies enhanced specular shading on car bodies (experimental)."),
                    new String[]{ "OFF", "ON" },
                    cfg.mc2hBodyShader ? 1 : 0, idx -> { cfg.mc2hBodyShader = idx == 1; cfg.save(this); });
                addSeekRow(settingsDetailCol, t("Distancia de dibujado", "Draw distance"),
                    t("Multiplica el alcance de edificios y escenario (100% = original; mayor baja FPS).",
                      "Multiplies building and scenery draw distance (100% = original; higher lowers FPS)."),
                    cfg.mc2hDrawDistPercent, 100, 250, 10, "%", val -> { cfg.mc2hDrawDistPercent = val; cfg.save(this); });
                addChoiceRow(settingsDetailCol, "Menu Scroll Fix",
                    t("Corrige desplazamiento acelerado en listas de menús a 60+ FPS.",
                      "Fixes overly fast menu list scrolling at 60+ FPS."),
                    new String[]{ "OFF", "ON" },
                    cfg.mc2hMenuScrollFix ? 1 : 0, idx -> { cfg.mc2hMenuScrollFix = idx == 1; cfg.save(this); });
                addChoiceRow(settingsDetailCol, "Burnout 60 FPS Fix",
                    t("Ajusta física de quemar rueda y salida para funcionar igual a 60 FPS.",
                      "Compensates burnout launch physics to behave properly at 60 FPS."),
                    new String[]{ "OFF", "ON" },
                    cfg.mc2hBurnoutFpsFix ? 1 : 0, idx -> { cfg.mc2hBurnoutFpsFix = idx == 1; cfg.save(this); });
                addChoiceRow(settingsDetailCol, t("Reversa manual", "Manual reverse"),
                    t("Evita entrar en marcha atrás automáticamente al mantener freno detenido.",
                      "Prevents automatic reverse shifting when holding brake at a standstill."),
                    new String[]{ "OFF", "ON" },
                    cfg.mc2hManualReverse ? 1 : 0, idx -> { cfg.mc2hManualReverse = idx == 1; cfg.save(this); });
                addChoiceRow(settingsDetailCol, t("Expandir mundo", "Expand world"),
                    t("Amplía límites del mapa fuera de las zonas habituales.",
                      "Expands map boundaries beyond standard roam limits."),
                    new String[]{ "OFF", "ON" },
                    cfg.mc2hExpandWorld ? 1 : 0, idx -> { cfg.mc2hExpandWorld = idx == 1; cfg.save(this); });
                addChoiceRow(settingsDetailCol, "Time Warp",
                    t("Velocidad global de la simulación (100% = normal; 50% cámara lenta).",
                      "Global simulation speed (100% = normal; 50% slow motion)."),
                    new String[]{ "50%", "100%", "125%", "150%" },
                    cfg.mc2hTimeWarpPercent == 50 ? 0 : (cfg.mc2hTimeWarpPercent == 125 ? 2 : (cfg.mc2hTimeWarpPercent == 150 ? 3 : 1)),
                    idx -> { cfg.mc2hTimeWarpPercent = idx == 0 ? 50 : (idx == 2 ? 125 : (idx == 3 ? 150 : 100)); cfg.save(this); });
                addChoiceRow(settingsDetailCol, t("Gravedad", "Gravity"),
                    t("Gravedad física (-9.8 = Tierra; -4.0 baja gravedad; -13.5 más peso).",
                      "Physics gravity (-9.8 = Earth; -4.0 low gravity; -13.5 heavier feel)."),
                    new String[]{ "-6.5", "-9.8", "-13.5", "-4.0" },
                    cfg.mc2hGravityDeci == -65 ? 0 : (cfg.mc2hGravityDeci == -135 ? 2 : (cfg.mc2hGravityDeci == -40 ? 3 : 1)),
                    idx -> { cfg.mc2hGravityDeci = idx == 0 ? -65 : (idx == 2 ? -135 : (idx == 3 ? -40 : -98)); cfg.save(this); });
            }
        } else if (settingsCat == 3) {
            addGlossaryBar(settingsDetailCol, GraphicsGlossary.CAT_PERF,
                t("Telemetría en pantalla durante la partida.", "On-screen telemetry during gameplay."));
            addChoiceRow(settingsDetailCol, t("Barra FPS en juego", "In-game FPS bar"),
                t("Muestra el monitor compacto de rendimiento sobre el juego.",
                  "Displays the compact performance monitor overlay during gameplay."),
                new String[]{ "OFF", "ON" }, cfg.showFpsCounter ? 1 : 0,
                idx -> { cfg.showFpsCounter = idx == 1; cfg.save(this); });
            addChoiceRow(settingsDetailCol, t("Estilo", "Style"),
                t("FPS = solo cuadros; COMP = compacto en línea; FULL = detalle CPU/GPU/RAM/temp.",
                  "FPS = framerate only; COMP = compact inline; FULL = full CPU/GPU/RAM/temp."),
                new String[]{ "FPS", "COMP", "FULL" },
                cfg.perfStyle, idx -> { cfg.perfStyle = idx; cfg.save(this); });
            addChoiceRow(settingsDetailCol, t("Posición", "Position"),
                t("Ubicación horizontal de la barra en la parte superior.",
                  "Horizontal anchor for the telemetry bar at the top edge."),
                new String[]{ t("Izquierda", "Left"), t("Centro", "Center"), t("Derecha", "Right") },
                cfg.perfPos == GameConfig.PERF_POS_TOP_LEFT ? 0
                    : (cfg.perfPos == GameConfig.PERF_POS_TOP_RIGHT ? 2 : 1),
                idx -> {
                    cfg.perfPos = idx == 0 ? GameConfig.PERF_POS_TOP_LEFT
                        : (idx == 2 ? GameConfig.PERF_POS_TOP_RIGHT : GameConfig.PERF_POS_TOP_CENTER);
                    cfg.save(this);
                });
            addChoiceRow(settingsDetailCol, t("Tamaño de texto", "Text size"),
                t("Escala tipográfica del contador de métricas.",
                  "Font scale for the metrics readout."),
                new String[]{ t("Pequeño", "Small"), "Normal", t("Grande", "Large") },
                cfg.perfTextSize, idx -> { cfg.perfTextSize = idx; cfg.save(this); });
            addSeekRow(settingsDetailCol, t("Opacidad de fondo", "Background opacity"),
                t("Transparencia de la pastilla detrás de los números (0% = sin fondo).",
                  "Transparency of the pill behind metric values (0% = transparent)."),
                cfg.perfBgOpacity, 0, 100, 5, "%", val -> { cfg.perfBgOpacity = val; cfg.save(this); });
            addChoiceRow(settingsDetailCol, "CPU",
                t("Incluye uso aproximado y tiempo de cuadro en CPU.",
                  "Includes approximate CPU load and frame CPU time."),
                new String[]{ "OFF", "ON" },
                cfg.perfShowCpu ? 1 : 0, idx -> { cfg.perfShowCpu = idx == 1; cfg.save(this); });
            addChoiceRow(settingsDetailCol, "GPU",
                t("Muestra ms reales de GPU si el driver soporta disjoint_timer_query.",
                  "Shows real GPU ms when the driver supports disjoint_timer_query."),
                new String[]{ "OFF", "ON" },
                cfg.perfShowGpu ? 1 : 0, idx -> { cfg.perfShowGpu = idx == 1; cfg.save(this); });
            addChoiceRow(settingsDetailCol, "RAM",
                t("Muestra memoria utilizada por el proceso del juego.",
                  "Shows memory usage for the game process."),
                new String[]{ "OFF", "ON" },
                cfg.perfShowRam ? 1 : 0, idx -> { cfg.perfShowRam = idx == 1; cfg.save(this); });
            addChoiceRow(settingsDetailCol, t("Temperatura", "Temperature"),
                t("Muestra temperatura térmica de batería/SoC para detectar throttling.",
                  "Shows battery/SoC temperature to spot thermal throttling."),
                new String[]{ "OFF", "ON" },
                cfg.perfShowTemp ? 1 : 0, idx -> { cfg.perfShowTemp = idx == 1; cfg.save(this); });
            addChoiceRow(settingsDetailCol, t("Overlay Debug / Logs", "Debug / Logs overlay"),
                t("Panel en vivo con eventos nativos y errores (solo para diagnóstico).",
                  "Live panel showing native events and errors (for troubleshooting)."),
                new String[]{ "OFF", "ON" }, cfg.debugOverlay ? 1 : 0,
                idx -> { cfg.debugOverlay = idx == 1; cfg.save(this); });
        } else {
            // SISTEMA (fixed per template)
            addChoiceRow(settingsDetailCol, t("Idioma", "Language"),
                t("Idioma de la interfaz del launcher y menús rápidos.",
                  "Language for the launcher UI and in-game quick menus."),
                new String[]{ "Auto", "ES", "EN" }, cfg.appLanguage, idx -> {
                    cfg.appLanguage = idx;
                    cfg.save(this);
                    buildUi();
                });
            addChoiceRow(settingsDetailCol, t("Tema visual", "UI Theme"),
                t("Paleta de colores del launcher y el menú in-game.",
                  "Color palette for the launcher and in-game overlay."),
                new String[]{ "L.A. Midnight", "Paris Noir", "Tokyo Drift", "Mono" },
                Mc2Theme.ID_PARIS_NOIR.equals(cfg.uiTheme) ? 1
                    : (Mc2Theme.ID_TOKYO_NEON.equals(cfg.uiTheme) ? 2
                    : (Mc2Theme.ID_MONO.equals(cfg.uiTheme) ? 3 : 0)),
                idx -> {
                    cfg.uiTheme = idx == 1 ? Mc2Theme.ID_PARIS_NOIR
                        : (idx == 2 ? Mc2Theme.ID_TOKYO_NEON
                        : (idx == 3 ? Mc2Theme.ID_MONO : Mc2Theme.ID_LA_NIGHT));
                    cfg.save(this);
                    buildUi();
                });
            addChoiceRow(settingsDetailCol, t("Estilo de inicio", "Home layout"),
                t("Distribución de la pestaña JUGAR: Split (2 columnas) o Hero (portada amplia).",
                  "PLAY tab layout: Split (2 columns) or Hero (wide showcase)."),
                new String[]{ "Split", "Hero" },
                "hero".equals(cfg.homeStyle) ? 1 : 0, idx -> {
                    cfg.homeStyle = (idx == 1) ? "hero" : "split";
                    cfg.save(this);
                });
            addChoiceRow(settingsDetailCol, t("Música del menú (BGM)", "Menu music (BGM)"),
                t("Reproduce la pista del menú principal mientras estás en el launcher.",
                  "Plays the main menu track while browsing the launcher."),
                new String[]{ "OFF", "ON" }, cfg.bgmEnabled ? 1 : 0, idx -> {
                    cfg.bgmEnabled = idx == 1;
                    cfg.save(this);
                    MenuBgmPlayer.setEnabled(this, cfg.bgmEnabled);
                });
            addSeekRow(settingsDetailCol, t("Volumen BGM", "BGM volume"),
                t("Nivel de volumen de la música de fondo del launcher.",
                  "Volume level for the launcher background music."),
                cfg.bgmVol, 0, 100, 5, "%", val -> {
                    cfg.bgmVol = val;
                    cfg.save(this);
                    MenuBgmPlayer.setVolumePercent(this, val);
                });
            addChoiceRow(settingsDetailCol, t("Sonidos de UI (SFX)", "UI sound effects"),
                t("Efectos sonoros al cambiar pestañas, toggles y confirmar opciones.",
                  "Sound feedback when switching tabs, toggles and confirming actions."),
                new String[]{ "OFF", "ON" }, cfg.uiSfx ? 1 : 0, idx -> {
                    cfg.uiSfx = idx == 1;
                    cfg.save(this);
                    UiSfxPlayer.setEnabled(this, cfg.uiSfx);
                });
            addChoiceRow(settingsDetailCol, t("Lado menú in-game", "In-game menu side"),
                t("Borde donde aparece el Back Dock / Quick Menu al pulsar MENU.",
                  "Screen edge where the Back Dock / Quick Menu opens on MENU press."),
                new String[]{ t("Izquierda", "Left"), t("Derecha", "Right") },
                "right".equals(cfg.qmSide) ? 1 : 0, idx -> {
                    cfg.qmSide = (idx == 1) ? "right" : "left";
                    cfg.save(this);
                });

            LinearLayout actRow = new LinearLayout(this);
            actRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            arLp.topMargin = dp(12);
            TextView bOnboard = th.actionButton(this, t("AJUSTES RÁPIDOS", "QUICK SETUP"), false);
            bOnboard.setOnClickListener(v -> showQuickOnboardModal(true));
            actRow.addView(bOnboard, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView bWelcome = th.actionButton(this, t("BIENVENIDA", "WELCOME"), false);
            bWelcome.setOnClickListener(v -> showWelcomeIntroModal(true));
            LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            wLp.leftMargin = dp(8);
            actRow.addView(bWelcome, wLp);

            TextView bReset = th.dangerButton(this, t("RESTAURAR AJUSTES", "RESET DEFAULTS"), false);
            bReset.setOnClickListener(v -> {
                UiSfxPlayer.play(this, UiSfxPlayer.Sfx.ALERT);
                cfg.resetDefaultsPreserveUi(this);
                renderSettingsDetail(false);
                Toast.makeText(this, t("Ajustes restaurados (UI preservada)", "Defaults restored (UI kept)"), Toast.LENGTH_SHORT).show();
            });
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            rLp.leftMargin = dp(8);
            actRow.addView(bReset, rLp);
            settingsDetailCol.addView(actRow, arLp);
        }

        if (animate) animateSubPaneEnter(settingsDetailCol);
    }

    // ------------------------------------------------------------------ TAB 2: MANDO

    private View buildPadTab() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);

        padSv = new ScrollView(this);
        padSv.setVerticalScrollBarEnabled(false);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setPadding(dp(12), dp(8), dp(12), dp(12));
        left.setBackground(th.box(th.panel, th.border, Math.max(1, dp(1))));

        left.addView(th.sectionHeader(this, t("MANDOS FÍSICOS DETECTADOS", "DETECTED CONTROLLERS")));
        padListCol = new LinearLayout(this);
        padListCol.setOrientation(LinearLayout.VERTICAL);
        left.addView(padListCol);
        refreshPadListInPlace();

        left.addView(th.sectionHeader(this, t("VELOCITY · CONTROL TÁCTIL", "VELOCITY · TOUCH CONTROLS")));
        addChoiceRow(left, t("Plantilla virtual", "Virtual template"),
            t("Estilo visual y distribución de botones táctiles en pantalla.",
              "Visual style and layout for on-screen touch controls."),
            new String[]{ "Velocity", "Xbox", "PS", "Switch" },
            VelocityPadView.TPL_XBOX.equals(cfg.padTemplate) ? 1
                : (VelocityPadView.TPL_PS.equals(cfg.padTemplate) ? 2
                : (VelocityPadView.TPL_SWITCH.equals(cfg.padTemplate) ? 3 : 0)),
            idx -> {
                cfg.padTemplate = idx == 1 ? VelocityPadView.TPL_XBOX
                    : (idx == 2 ? VelocityPadView.TPL_PS
                    : (idx == 3 ? VelocityPadView.TPL_SWITCH : VelocityPadView.TPL_VELOCITY));
                cfg.save(this);
                updatePromptBadgesInPlace();
            });
        addChoiceRow(left, t("Modo dirección", "Steering mode"),
            t("Elige entre joystick analógico táctil o flechas izquierda/derecha.",
              "Choose between virtual analog stick or left/right arrow buttons."),
            new String[]{ "Stick", t("Flechas", "Arrows") },
            cfg.touchSteerMode, idx -> {
                cfg.touchSteerMode = idx;
                cfg.save(this);
                updatePromptBadgesInPlace();
            });
        addChoiceRow(left, t("Esquema de botones", "Button layout"),
            t("Xbox Moderno usa gatillos para acelerar/frenar; Clásico PS2 usa botones frontales.",
              "Modern Xbox uses triggers for gas/brake; Classic PS2 uses face buttons."),
            new String[]{ t("Xbox Moderno", "Modern Xbox"), t("Clásico PS2", "Classic PS2") },
            cfg.controlScheme, idx -> {
                cfg.controlScheme = idx;
                cfg.save(this);
                updatePromptBadgesInPlace();
            });
        addSeekRow(left, t("Opacidad táctil", "Touch opacity"),
            t("Transparencia de los controles Velocity sobre la imagen.",
              "Transparency of the Velocity touch controls over gameplay."),
            cfg.touchOpacity, 20, 100, 5, "%", val -> {
                cfg.touchOpacity = val;
                cfg.save(this);
                updatePromptBadgesInPlace();
            });
        addChoiceRow(left, t("Stick flotante", "Floating stick"),
            t("El joystick se centra automáticamente donde apoyas el pulgar izquierdo.",
              "Centers the stick wherever your left thumb touches down."),
            new String[]{ "OFF", "ON" }, cfg.touchFloatingStick ? 1 : 0, idx -> {
                cfg.touchFloatingStick = idx == 1; cfg.save(this);
            });
        addChoiceRow(left, t("Háptica táctil", "Touch haptics"),
            t("Vibración sutil al pulsar los controles virtuales.",
              "Subtle vibration feedback when pressing touch controls."),
            new String[]{ "OFF", "ON" }, cfg.touchHaptic ? 1 : 0, idx -> {
                cfg.touchHaptic = idx == 1; cfg.save(this);
            });
        addChoiceRow(left, t("Ocultar MENU / EDIT", "Hide MENU / EDIT"),
            t("Oculta los botones rápidos superiores; podrás seguir abriendo menú con el botón Atrás.",
              "Hides the top quick pill buttons; Back button still opens the in-game menu."),
            new String[]{ "OFF", "ON" }, cfg.touchHidePill ? 1 : 0, idx -> {
                cfg.touchHidePill = idx == 1; cfg.save(this);
            });
        addChoiceRow(left, t("Auto-ocultar con mando físico", "Auto-hide with gamepad"),
            t("Esconde los botones táctiles automáticamente al detectar un mando conectado.",
              "Automatically hides touch controls when a physical gamepad is used."),
            new String[]{ "OFF", "ON" }, cfg.autoHideTouchOnGamepad ? 1 : 0, idx -> {
                cfg.autoHideTouchOnGamepad = idx == 1;
                cfg.save(this);
            });

        LinearLayout edRow = new LinearLayout(this);
        edRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams edLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        edLp.topMargin = dp(8); edLp.bottomMargin = dp(4);
        TextView openEdBtn = th.actionButton(this, t("EDITAR LAYOUT TÁCTIL", "EDIT TOUCH LAYOUT"), true);
        openEdBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
        openEdBtn.setOnClickListener(v -> {
            UiSfxPlayer.play(this, UiSfxPlayer.Sfx.CONFIRM);
            startActivity(new Intent(this, PadLayoutEditorActivity.class));
        });
        edRow.addView(openEdBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));

        TextView resetLayBtn = th.actionButton(this, t("RESTAURAR LAYOUTS", "RESET LAYOUTS"), false);
        resetLayBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
        resetLayBtn.setOnClickListener(v -> {
            VelocityPadView.resetAllCustomLayouts(this);
            UiSfxPlayer.play(this, UiSfxPlayer.Sfx.BACK);
            updatePromptBadgesInPlace();
            Toast.makeText(this, t("Layouts táctiles restaurados", "Touch layouts reset"), Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams rlLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rlLp.leftMargin = dp(8);
        edRow.addView(resetLayBtn, rlLp);
        left.addView(edRow, edLp);

        TextView velGuideBtn = th.actionButton(this,
            t("GUÍA DE BOTONES VELOCITY (14)", "VELOCITY BUTTON GUIDE (14)"), false);
        velGuideBtn.setPadding(dp(10), dp(7), dp(10), dp(7));
        velGuideBtn.setOnClickListener(v -> showVelocityGuideModal());
        LinearLayout.LayoutParams vgLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vgLp.bottomMargin = dp(6);
        left.addView(velGuideBtn, vgLp);

        left.addView(th.sectionHeader(this, t("AJUSTES DE MANDO FÍSICO", "GAMEPAD SETTINGS")));
        addChoiceRow(left, t("Glifos de botones", "Button glyphs"),
            t("Iconos mostrados en el launcher y ayudas según tu mando.",
              "Button icons shown across the launcher and hints for your controller."),
            new String[]{ "AUTO", "Xbox", "PS", "Switch" },
            "xbox".equals(cfg.padPrompts) ? 1 : ("ps".equals(cfg.padPrompts) ? 2 : ("switch".equals(cfg.padPrompts) ? 3 : 0)),
            idx -> {
                cfg.padPrompts = idx == 1 ? "xbox" : (idx == 2 ? "ps" : (idx == 3 ? "switch" : "auto"));
                cfg.save(this);
                updatePromptBadgesInPlace();
                refreshPadRemapList();
            });
        addChoiceRow(left, t("Zona muerta stick", "Stick deadzone"),
            t("Ignora pequeños desvíos cerca del centro para corregir drift del mando.",
              "Ignores tiny deflections near center to compensate for stick drift."),
            new String[]{ "0%", "10%", "15%", "20%", "30%" },
            cfg.stickDeadzone == 0 ? 0 : (cfg.stickDeadzone <= 10 ? 1 : (cfg.stickDeadzone <= 15 ? 2 : (cfg.stickDeadzone <= 20 ? 3 : 4))),
            idx -> {
                cfg.stickDeadzone = idx == 0 ? 0 : (idx == 1 ? 10 : (idx == 2 ? 15 : (idx == 3 ? 20 : 30)));
                cfg.save(this);
                updatePadPreviewInfo();
            });

        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.topMargin = dp(8); prLp.bottomMargin = dp(4);
        boolean nSwapped = GamepadRemapper.isNintendoSwapped(this);
        TextView ninBtn = th.actionButton(this,
            "NINTENDO A/B - X/Y: " + (nSwapped ? "ON" : "OFF"), nSwapped);
        ninBtn.setPadding(dp(8), dp(7), dp(8), dp(7));
        ninBtn.setOnClickListener(v -> {
            GamepadRemapper.applyNintendoSwap(this);
            boolean on = GamepadRemapper.isNintendoSwapped(this);
            UiSfxPlayer.play(this, on ? UiSfxPlayer.Sfx.TOGGLE_ON : UiSfxPlayer.Sfx.TOGGLE_OFF);
            ninBtn.setText("NINTENDO A/B - X/Y: " + (on ? "ON" : "OFF"));
            refreshPadRemapList();
        });
        presetRow.addView(ninBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));

        TextView rstMapBtn = th.actionButton(this, t("RESTAURAR MAPEO", "RESET MAPPING"), false);
        rstMapBtn.setPadding(dp(8), dp(7), dp(8), dp(7));
        rstMapBtn.setOnClickListener(v -> {
            GamepadRemapper.resetAll(this);
            UiSfxPlayer.play(this, UiSfxPlayer.Sfx.BACK);
            ninBtn.setText("NINTENDO A/B - X/Y: OFF");
            refreshPadRemapList();
        });
        LinearLayout.LayoutParams rmLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rmLp.leftMargin = dp(8);
        presetRow.addView(rstMapBtn, rmLp);
        left.addView(presetRow, prLp);

        left.addView(th.sectionHeader(this, t("REMAPEO (12 BOTONES)", "REMAPPING (12 BUTTONS)")));
        padRemapCol = new LinearLayout(this);
        padRemapCol.setOrientation(LinearLayout.VERTICAL);
        left.addView(padRemapCol);
        refreshPadRemapList();

        addNote(left, t("En juego: botón Guía/Home (MODE) abre Back Menu + Quick Menu. BACK del mando actúa como Select.",
            "In-game: Guide/Home (MODE) opens Back Menu + Quick Menu. Gamepad BACK maps to Select."));
        padSv.addView(left);
        row.addView(padSv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.32f));

        // Right column: Live Pad Preview
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(dp(8), dp(6), dp(8), dp(8));
        right.setBackground(th.box(th.panel, th.border, Math.max(1, dp(1))));
        padPreview = new Mc2PadPreviewView(this, th);
        padPreview.update(th, cfg.padTemplate, cfg.touchSteerMode, cfg.padPrompts,
            cfg.touchOpacity, VelocityPadView.countCustomizedControls(this), es());
        right.addView(padPreview, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        padPreviewInfoTv = new TextView(this);
        padPreviewInfoTv.setTextColor(th.accent2);
        padPreviewInfoTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f);
        padPreviewInfoTv.setTypeface(Typeface.MONOSPACE);
        padPreviewInfoTv.setGravity(Gravity.CENTER);
        padPreviewInfoTv.setPadding(0, dp(6), 0, 0);
        updatePadPreviewInfo();
        right.addView(padPreviewInfoTv);

        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.92f);
        rLp.leftMargin = dp(10);
        row.addView(right, rLp);

        padSv.post(() -> padSv.scrollTo(0, padScrollY));
        return row;
    }

    private void refreshPadListInPlace() {
        if (padListCol == null) return;
        padListCol.removeAllViews();
        List<String> pads = GamepadUtils.listConnectedControllers(es());
        if (pads.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText(t("Ningún mando Bluetooth/USB detectado · Usando controles táctiles.",
                "No Bluetooth/USB controller detected · Using touch controls."));
            tv.setTextColor(th.textMuted);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
            tv.setPadding(dp(8), dp(8), dp(8), dp(8));
            tv.setBackground(th.boxRounded(th.panelAlt, th.border, Math.max(1, dp(1)), dp(2)));
            padListCol.addView(tv);
        } else {
            for (String p : pads) {
                TextView tv = new TextView(this);
                tv.setText("[PAD] " + p);
                tv.setTextColor(th.ok);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
                tv.setTypeface(Typeface.MONOSPACE);
                tv.setPadding(dp(8), dp(7), dp(8), dp(7));
                tv.setBackground(th.boxRounded(th.okPillBg(), th.okPillBorder(), Math.max(1, dp(1)), dp(2)));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.bottomMargin = dp(4);
                padListCol.addView(tv, lp);
            }
        }
        updatePadPreviewInfo();
    }

    private void updatePadPreviewInfo() {
        if (padPreviewInfoTv == null) return;
        boolean has = GamepadUtils.hasPhysicalGamepad();
        padPreviewInfoTv.setText((has ? "PAD OK" : "VELOCITY") + " · "
            + GamepadUtils.resolvePromptStyle(cfg.padPrompts).toUpperCase(Locale.US)
            + " · DZ " + cfg.stickDeadzone + "% · "
            + GamepadRemapper.countCustomBindings(this) + " remap");
    }

    private void refreshPadRemapList() {
        if (padRemapCol == null) return;
        padRemapCol.removeAllViews();
        String style = GamepadUtils.resolvePromptStyle(cfg.padPrompts);
        for (GamepadRemapper.ActionSlot slot : GamepadRemapper.SLOTS) {
            int phys = GamepadRemapper.getPhysicalForAction(this, slot.gameKeyCode);
            boolean custom = (phys != slot.gameKeyCode);
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(dp(4), dp(5), dp(4), dp(5));

            TextView lbl = new TextView(this);
            lbl.setText(t(slot.labelEs, slot.labelEn));
            lbl.setTextColor(th.text);
            lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
            lbl.setTypeface(Mc2Theme.fontMedium(this));
            r.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView chip = th.actionButton(this, GamepadRemapper.keyLabel(phys, style), custom);
            chip.setPadding(dp(12), dp(5), dp(12), dp(5));
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.6f);
            chip.setOnClickListener(v -> showRemapCaptureModal(slot));
            r.addView(chip);
            padRemapCol.addView(r);
            padRemapCol.addView(th.dividerH(this));
        }
        updatePadPreviewInfo();
    }

    private void showRemapCaptureModal(GamepadRemapper.ActionSlot slot) {
        remapCaptureGameKey = slot.gameKeyCode;
        UiSfxPlayer.play(this, UiSfxPlayer.Sfx.CONFIRM);
        LinearLayout card = modalShell(t("REMAPEO DE MANDO", "GAMEPAD REMAPPING"), t(slot.labelEs, slot.labelEn));
        TextView hint = new TextView(this);
        hint.setText(t("Pulsa el botón físico que quieres asignar a esta acción.\nToca CANCELAR o Atrás táctil para abortar.",
            "Press the physical controller button to bind to this action.\nTap CANCEL or touch Back to abort."));
        hint.setTextColor(th.text);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.6f);
        card.addView(hint);

        TextView cancel = th.actionButton(this, t("CANCELAR", "CANCEL"), false);
        cancel.setOnClickListener(v -> {
            remapCaptureGameKey = 0;
            UiSfxPlayer.play(this, UiSfxPlayer.Sfx.BACK);
            closeModal();
        });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = dp(12);
        card.addView(cancel, cLp);
        showModalCard(card, 380);
    }

    // ------------------------------------------------------------------ TAB 3: ARCHIVOS

    private View buildFilesTab() {
        String[] cats = { t("DATOS SAF", "SAF DATA"), "MODS (.ZIP)", t("SAVES Y LOGS", "SAVES & LOGS") };
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);

        filesRailItems.clear();
        LinearLayout rail = makeRail(dp(148), cats, filesCat, filesRailItems, idx -> {
            filesCat = idx;
            filesScrollY = 0;
            updateRailSelection(filesRailItems, filesCat);
            UiSfxPlayer.play(this, UiSfxPlayer.Sfx.MOVE);
            renderFilesDetail(true);
        });
        row.addView(rail, new LinearLayout.LayoutParams(dp(148), ViewGroup.LayoutParams.MATCH_PARENT));

        filesSv = new ScrollView(this);
        filesSv.setVerticalScrollBarEnabled(false);
        filesDetailCol = new LinearLayout(this);
        filesDetailCol.setOrientation(LinearLayout.VERTICAL);
        filesDetailCol.setPadding(dp(14), dp(10), dp(14), dp(14));
        filesDetailCol.setBackground(th.box(th.panel, th.border, Math.max(1, dp(1))));
        filesSv.addView(filesDetailCol);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        svLp.leftMargin = dp(10);
        row.addView(filesSv, svLp);

        renderFilesDetail(false);
        filesSv.post(() -> filesSv.scrollTo(0, filesScrollY));
        return row;
    }

    private void renderFilesDetail(boolean animate) {
        if (filesDetailCol == null) return;
        filesDetailCol.removeAllViews();

        if (filesCat == 0) {
            filesDetailCol.addView(th.sectionHeader(this, t("CARPETA DEL JUEGO (PC)", "PC GAME FOLDER (SAF)")));
            LinearLayout card = filesCard(dataReady ? th.ok : th.warn);
            TextView folderTv = new TextView(this);
            String label = GameDataManager.selectedFolderLabel(this);
            folderTv.setText(label == null || label.isEmpty()
                ? t("Ninguna carpeta SAF seleccionada todavía.", "No SAF folder selected yet.")
                : label);
            folderTv.setTextColor(th.ivory);
            folderTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
            folderTv.setTypeface(Typeface.MONOSPACE);
            card.addView(folderTv);

            LinearLayout btns = new LinearLayout(this);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bLp.topMargin = dp(10);
            TextView pickBtn = th.actionButton(this, t("ELEGIR CARPETA SAF", "SELECT SAF FOLDER"), true);
            pickBtn.setOnClickListener(v -> { UiSfxPlayer.play(this, UiSfxPlayer.Sfx.CONFIRM); openTreePicker(); });
            btns.addView(pickBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));

            TextView revBtn = th.actionButton(this, t("REVALIDAR", "REVALIDATE"), false);
            revBtn.setOnClickListener(v -> { UiSfxPlayer.play(this, UiSfxPlayer.Sfx.MOVE); validateData(); });
            LinearLayout.LayoutParams rvLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            rvLp.leftMargin = dp(8);
            btns.addView(revBtn, rvLp);
            card.addView(btns, bLp);

            TextView deepBtn = th.actionButton(this, t("VERIFICAR A FONDO (MC2 PC)", "DEEP VERIFY (MC2 PC)"), false);
            deepBtn.setOnClickListener(v -> { UiSfxPlayer.play(this, UiSfxPlayer.Sfx.CONFIRM); runDeepVerifyModal(); });
            LinearLayout.LayoutParams dvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dvLp.topMargin = dp(6);
            card.addView(deepBtn, dvLp);
            filesDetailCol.addView(card);

            filesDetailCol.addView(th.sectionHeader(this, t("VERIFICACIÓN DE INTEGRIDAD", "INTEGRITY CHECKLIST")));
            if (lastReport == null) {
                addNote(filesDetailCol, t("Selecciona tu carpeta de Midnight Club II PC (mc2.exe, assets_p.dat, streams_pc.dat).",
                    "Select your PC Midnight Club II folder (mc2.exe, assets_p.dat, streams_pc.dat)."));
            } else {
                addNote(filesDetailCol, lastReport.headline + " · " + lastReport.detail);
                for (GameDataManager.Entry e : lastReport.required) {
                    LinearLayout er = new LinearLayout(this);
                    er.setOrientation(LinearLayout.HORIZONTAL);
                    er.setGravity(Gravity.CENTER_VERTICAL);
                    er.setPadding(dp(8), dp(6), dp(8), dp(6));
                    TextView name = new TextView(this);
                    name.setText(e.name + (e.note != null && !e.note.isEmpty() ? "  (" + e.note + ")" : ""));
                    name.setTextColor(th.text);
                    name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    name.setTypeface(Typeface.MONOSPACE);
                    er.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    TextView st = th.badge(this, e.ok() ? "OK" : e.state.name(),
                        e.ok() ? th.okPillBg() : th.warnPillBg(),
                        e.ok() ? th.ok : th.warn,
                        e.ok() ? th.okPillBorder() : th.warnPillBorder());
                    er.addView(st);
                    filesDetailCol.addView(er);
                    filesDetailCol.addView(th.dividerH(this));
                }
            }
        } else if (filesCat == 1) {
            filesDetailCol.addView(th.sectionHeader(this, t("GESTOR DE MODS (OVERLAY .ZIP)", "MOD MANAGER (OVERLAY .ZIP)")));
            final Uri tree = GameDataManager.loadTree(this);
            LinearLayout topCard = filesCard(th.accent2);
            LinearLayout btns = new LinearLayout(this);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            TextView impBtn = th.actionButton(this, t("IMPORTAR MOD .ZIP", "IMPORT MOD .ZIP"), true);
            impBtn.setOnClickListener(v -> {
                if (tree == null) {
                    UiSfxPlayer.play(this, UiSfxPlayer.Sfx.ALERT);
                    Toast.makeText(this, t("Elige primero la carpeta SAF", "Select SAF folder first"), Toast.LENGTH_SHORT).show();
                    return;
                }
                UiSfxPlayer.play(this, UiSfxPlayer.Sfx.CONFIRM);
                launchImportModZip();
            });
            btns.addView(impBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));

            TextView scanBtn = th.actionButton(this, t("REESCANEAR", "RESCAN"), false);
            scanBtn.setOnClickListener(v -> { UiSfxPlayer.play(this, UiSfxPlayer.Sfx.MOVE); modsScannedForTree = false; scanModsAsync(true); });
            LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            scLp.leftMargin = dp(8);
            btns.addView(scanBtn, scLp);
            topCard.addView(btns);

            ModManager.ModRegisterSummary msum = ModManager.getLastRegisterSummary();
            TextView modStatTv = new TextView(this);
            StringBuilder msb = new StringBuilder();
            if (msum != null) {
                msb.append(t("Último montaje: ", "Last mount: "))
                   .append(msum.activeCount).append(t(" activos · ", " active · "))
                   .append(msum.mountedArchives).append(" .dat/.zip · ")
                   .append(msum.loosePackedFiles).append(t(" sueltos empaquetados · ", " loose packed · "))
                   .append(msum.directOverrides).append(t(" overrides directos", " direct overrides"));
                if (msum.warning != null && !msum.warning.isEmpty()) {
                    msb.append("\nWARN: ").append(msum.warning);
                }
                msb.append('\n');
            }
            msb.append(t(
                "Los mods sueltos se empaquetan automáticamente en cache/mods_overlay.zip y multi_dat se auto-activa cuando hay mods presentes (no afecta stock).",
                "Loose mods auto-pack into cache/mods_overlay.zip and multi_dat auto-activates when mods are present (zero impact on stock play)."));
            modStatTv.setText(msb.toString());
            modStatTv.setTextColor(msum != null && msum.warning != null && !msum.warning.isEmpty() ? th.warn : th.textMuted);
            modStatTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.0f);
            modStatTv.setTypeface(Typeface.MONOSPACE);
            LinearLayout.LayoutParams msLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            msLp.topMargin = dp(8);
            topCard.addView(modStatTv, msLp);

            if (cachedBackup != null) {
                TextView bkInfo = new TextView(this);
                bkInfo.setText(t("Backup original: ", "Original backup: ") + cachedBackup.summary);
                bkInfo.setTextColor(th.textMuted);
                bkInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.6f);
                bkInfo.setTypeface(Typeface.MONOSPACE);
                LinearLayout.LayoutParams bkiLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                bkiLp.topMargin = dp(8);
                topCard.addView(bkInfo, bkiLp);
            }
            LinearLayout bkBtns = new LinearLayout(this);
            bkBtns.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams bbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bbLp.topMargin = dp(6);
            TextView mkBk = th.actionButton(this, t("CREAR BACKUP", "CREATE BACKUP"), false);
            mkBk.setOnClickListener(v -> {
                if (tree == null) return;
                Toast.makeText(this, t("Creando backup original...", "Creating backup..."), Toast.LENGTH_SHORT).show();
                worker.execute(() -> {
                    String msg = ModManager.createOriginalBackup(this, tree, null);
                    mainHandler.post(() -> {
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                        scanModsAsync();
                    });
                });
            });
            bkBtns.addView(mkBk, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView rsBk = th.actionButton(this, t("RESTAURAR ORIGINAL", "RESTORE ORIGINAL"), false);
            rsBk.setOnClickListener(v -> {
                if (tree == null) return;
                worker.execute(() -> {
                    String msg = ModManager.restoreOriginalBackup(this, tree, null);
                    mainHandler.post(() -> {
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                        scanModsAsync();
                    });
                });
            });
            LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            rbLp.leftMargin = dp(8);
            bkBtns.addView(rsBk, rbLp);
            topCard.addView(bkBtns, bbLp);
            filesDetailCol.addView(topCard);

            if (cachedMods.isEmpty()) {
                String treeStr = tree != null ? tree.toString() : "";
                boolean needScan = tree != null && (!modsScannedForTree || !treeStr.equals(lastModsTreeStr));
                addNote(filesDetailCol, tree == null
                    ? t("Selecciona primero una carpeta SAF para escanear mods/.", "Select a SAF folder first to scan mods/.")
                    : (modsScanInFlight ? t("Escaneando mods/...", "Scanning mods/...")
                        : t("No se encontraron mods aún. Pulsa IMPORTAR MOD .ZIP o REESCANEAR.", "No mods found yet. Tap IMPORT MOD .ZIP or RESCAN.")));
                if (needScan && !modsScanInFlight) scanModsAsync(false);
            } else {
                for (ModManager.ModInfo m : cachedMods) {
                    LinearLayout mc = filesCard(m.enabled ? th.ok : th.border);
                    LinearLayout mr = new LinearLayout(this);
                    mr.setOrientation(LinearLayout.HORIZONTAL);
                    mr.setGravity(Gravity.CENTER_VERTICAL);
                    LinearLayout info = new LinearLayout(this);
                    info.setOrientation(LinearLayout.VERTICAL);
                    TextView mn = new TextView(this);
                    mn.setText((m.enabled ? "#" + m.priority + " · " : "") + m.name);
                    mn.setTextColor(th.ivory);
                    mn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                    mn.setTypeface(Mc2Theme.fontBold(this));
                    info.addView(mn);
                    TextView ms = new TextView(this);
                    ms.setText(m.status.name() + " · " + m.assetFiles + " assets · " + GameDataManager.human(m.totalBytes));
                    ms.setTextColor(th.textMuted);
                    ms.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
                    ms.setTypeface(Typeface.MONOSPACE);
                    info.addView(ms);
                    mr.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    TextView tog = th.actionButton(this, m.enabled ? "ON" : "OFF", m.enabled);
                    tog.setPadding(dp(10), dp(6), dp(10), dp(6));
                    tog.setOnClickListener(v -> {
                        ModManager.setModEnabled(this, m.name, !m.enabled);
                        UiSfxPlayer.play(this, !m.enabled ? UiSfxPlayer.Sfx.TOGGLE_ON : UiSfxPlayer.Sfx.TOGGLE_OFF);
                        scanModsAsync();
                    });
                    mr.addView(tog);

                    TextView up = th.actionButton(this, "UP", false);
                    up.setPadding(dp(8), dp(6), dp(8), dp(6));
                    up.setOnClickListener(v -> { ModManager.moveModPriority(this, m.name, -1); scanModsAsync(); });
                    LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    uLp.leftMargin = dp(4);
                    mr.addView(up, uLp);

                    TextView dn = th.actionButton(this, "DN", false);
                    dn.setPadding(dp(8), dp(6), dp(8), dp(6));
                    dn.setOnClickListener(v -> { ModManager.moveModPriority(this, m.name, 1); scanModsAsync(); });
                    LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    dLp.leftMargin = dp(4);
                    mr.addView(dn, dLp);

                    TextView del = th.dangerButton(this, "X", false);
                    del.setPadding(dp(8), dp(6), dp(8), dp(6));
                    del.setOnClickListener(v -> {
                        if (tree == null) return;
                        confirmDeleteMod(tree, m);
                    });
                    LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    delLp.leftMargin = dp(4);
                    mr.addView(del, delLp);

                    mc.addView(mr);
                    filesDetailCol.addView(mc);
                }
            }
        } else {
            filesDetailCol.addView(th.sectionHeader(this, t("GUARDADOS LOCALES (USERDATA)", "LOCAL SAVES (USERDATA)")));
            LinearLayout sc = filesCard(th.accent);
            TextView listing = new TextView(this);
            listing.setText(LauncherDialogs.buildSavesListing(this));
            listing.setTextColor(th.text);
            listing.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
            listing.setTypeface(Typeface.MONOSPACE);
            sc.addView(listing);

            LinearLayout sb = new LinearLayout(this);
            sb.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sblp.topMargin = dp(10);
            TextView bImp = th.actionButton(this, t("IMPORTAR PC", "IMPORT PC"), false);
            bImp.setOnClickListener(v -> worker.execute(() -> {
                String msg = LauncherDialogs.importSavesFromSaf(this);
                mainHandler.post(() -> {
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                    renderFilesDetail(false);
                });
            }));
            sb.addView(bImp, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView bBk = th.actionButton(this, "BACKUP .ZIP", true);
            bBk.setOnClickListener(v -> launchBackupZip());
            LinearLayout.LayoutParams bkLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            bkLp.leftMargin = dp(8);
            sb.addView(bBk, bkLp);

            TextView bRs = th.actionButton(this, t("RESTAURAR .ZIP", "RESTORE .ZIP"), false);
            bRs.setOnClickListener(v -> launchRestoreZip());
            LinearLayout.LayoutParams rsLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            rsLp.leftMargin = dp(8);
            sb.addView(bRs, rsLp);
            sc.addView(sb, sblp);
            filesDetailCol.addView(sc);

            filesDetailCol.addView(th.sectionHeader(this, t("LOGS Y CRASH REPORT", "LOGS & CRASH REPORT")));
            LinearLayout lc = filesCard(th.accent2);
            String crashStatus = CrashReporter.lastCrashShortStatus(this);
            CrashReporter.PendingCrash pc = CrashReporter.checkPendingCrash(this);
            TextView clTv = new TextView(this);
            clTv.setText(crashStatus != null && !crashStatus.isEmpty()
                ? crashStatus
                : t("Sin crash report nativo registrado.", "No native crash report recorded."));
            clTv.setTextColor(pc != null ? th.warn : th.ok);
            clTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
            clTv.setTypeface(Typeface.MONOSPACE);
            lc.addView(clTv);

            LinearLayout lb = new LinearLayout(this);
            lb.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams lblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lblp.topMargin = dp(8);
            TextView viewLogs = th.actionButton(this, t("VER / EXPORTAR LOGS", "VIEW / EXPORT LOGS"), false);
            viewLogs.setOnClickListener(v -> showLogsModal());
            lb.addView(viewLogs, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            lc.addView(lb, lblp);
            filesDetailCol.addView(lc);
        }

        if (animate) animateSubPaneEnter(filesDetailCol);
    }

    private void scanModsAsync() {
        scanModsAsync(false);
    }

    private void scanModsAsync(boolean force) {
        final Uri tree = GameDataManager.loadTree(this);
        if (tree == null) {
            modsScannedForTree = false;
            lastModsTreeStr = "";
            return;
        }
        String treeStr = tree.toString();
        if (!force && modsScanInFlight) return;
        if (!force && modsScannedForTree && treeStr.equals(lastModsTreeStr)) return;
        modsScanInFlight = true;
        lastModsTreeStr = treeStr;
        worker.execute(() -> {
            List<ModManager.ModInfo> list = ModManager.scanMods(this, tree);
            ModManager.BackupStatus bk = ModManager.getBackupStatus(this, tree);
            mainHandler.post(() -> {
                modsScanInFlight = false;
                modsScannedForTree = true;
                cachedMods = list;
                cachedBackup = bk;
                if (activeTab == TAB_FILES && filesCat == 1) renderFilesDetail(false);
            });
        });
    }

    private void confirmDeleteMod(Uri tree, ModManager.ModInfo m) {
        LinearLayout card = modalShell(t("GESTOR DE MODS", "MOD MANAGER"), t("ELIMINAR MOD", "DELETE MOD"));
        addNote(card, t("Se eliminará el mod '", "Mod '") + m.name
            + t("' de tu carpeta mods/ SAF. Esta acción no modifica tus archivos originales.",
                "' will be deleted from your SAF mods/ folder. Your stock files remain untouched."));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(10);
        TextView cancel = th.actionButton(this, t("CANCELAR", "CANCEL"), false);
        cancel.setOnClickListener(v -> { UiSfxPlayer.play(this, UiSfxPlayer.Sfx.BACK); closeModal(); });
        row.addView(cancel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView confirm = th.dangerButton(this, t("ELIMINAR", "DELETE"), true);
        confirm.setOnClickListener(v -> {
            closeModal();
            worker.execute(() -> {
                boolean ok = ModManager.deleteMod(this, tree, m);
                mainHandler.post(() -> {
                    Toast.makeText(this, ok ? t("Mod eliminado", "Mod deleted")
                        : t("No se pudo eliminar", "Delete failed"), Toast.LENGTH_SHORT).show();
                    modsScannedForTree = false;
                    scanModsAsync(true);
                });
            });
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(8);
        row.addView(confirm, clp);
        card.addView(row, rlp);
        showModalCard(card, 420);
    }

    private void runDeepVerifyModal() {
        final Uri tree = GameDataManager.loadTree(this);
        if (tree == null) {
            Toast.makeText(this, t("Elige primero la carpeta SAF", "Select SAF folder first"), Toast.LENGTH_SHORT).show();
            return;
        }
        LinearLayout card = modalShell(t("VERIFICADOR EXTENSO", "EXTENSIVE VERIFIER"),
            t("AUDITORÍA DE ARCHIVOS MC2 PC", "MC2 PC FILE AUDIT"));
        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        TextView loading = new TextView(this);
        loading.setText(t("Verificando mc2.exe, assets_p.dat, streams_pc.dat, ciudad/cpvs, texture_x, videos .bik, DLS/SGT, userdata y almacenamiento...",
            "Verifying mc2.exe, assets_p.dat, streams_pc.dat, city/cpvs, texture_x, .bik videos, DLS/SGT, userdata and storage..."));
        loading.setTextColor(th.accent2);
        loading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.6f);
        loading.setTypeface(Typeface.MONOSPACE);
        body.addView(loading);
        sv.addView(body);
        card.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(240)));

        TextView closeBtn = th.actionButton(this, t("CERRAR", "CLOSE"), false);
        closeBtn.setOnClickListener(v -> { UiSfxPlayer.play(this, UiSfxPlayer.Sfx.BACK); closeModal(); });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(10);
        card.addView(closeBtn, clp);
        showModalCard(card, 620);

        worker.execute(() -> {
            final GameDataManager.DeepVerifyReport r = GameDataManager.runDeepVerify(this, tree);
            mainHandler.post(() -> {
                body.removeAllViews();
                if (r == null) {
                    addNote(body, t("No se pudo ejecutar la verificación.", "Could not run verification."));
                    return;
                }
                TextView head = new TextView(this);
                String statusLine = r.errorCount == 0
                    ? (r.warnCount == 0
                        ? t("Verificación profunda OK", "Deep verification OK")
                        : t("OK con " + r.warnCount + " aviso(s)", "OK with " + r.warnCount + " warning(s)"))
                    : t("Se detectaron " + r.errorCount + " error(es)", r.errorCount + " error(s) detected");
                head.setText(statusLine
                    + "\n" + r.okCount + " OK · " + r.warnCount + " WARN · " + r.errorCount + " ERROR · "
                    + r.totalFiles + " " + t("archivos", "files") + " (" + GameDataManager.human(r.totalBytes) + ")"
                    + "\n" + t("Espacio libre: ", "Free space: ") + GameDataManager.human(r.freeBytes)
                    + " · " + t("FDs est.: ", "Est. FDs: ") + r.fdEstimate);
                head.setTextColor(r.errorCount > 0 ? th.warn : th.ok);
                head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.4f);
                head.setTypeface(Typeface.MONOSPACE);
                head.setPadding(dp(8), dp(6), dp(8), dp(8));
                head.setBackground(th.boxRounded(th.panelAlt, r.errorCount > 0 ? th.warn : th.ok, Math.max(1, dp(1)), dp(2)));
                body.addView(head);

                String lastCat = "";
                if (r.entries != null) {
                    for (GameDataManager.VerifyEntry e : r.entries) {
                        if (e.category != null && !e.category.equals(lastCat)) {
                            lastCat = e.category;
                            body.addView(th.sectionHeader(this, lastCat));
                        }
                        LinearLayout er = new LinearLayout(this);
                        er.setOrientation(LinearLayout.HORIZONTAL);
                        er.setGravity(Gravity.CENTER_VERTICAL);
                        er.setPadding(dp(4), dp(3), dp(4), dp(3));
                        TextView ptv = new TextView(this);
                        ptv.setText(e.path + (e.detail != null && !e.detail.isEmpty() ? "  (" + e.detail + ")" : ""));
                        ptv.setTextColor(th.text);
                        ptv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f);
                        ptv.setTypeface(Typeface.MONOSPACE);
                        er.addView(ptv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                        boolean isOk = "OK".equals(e.status);
                        boolean isWarn = "WARN".equals(e.status);
                        TextView st = th.badge(this, e.status,
                            isOk ? th.okPillBg() : th.warnPillBg(),
                            isOk ? th.ok : (isWarn ? th.accent2 : th.warn),
                            isOk ? th.okPillBorder() : th.warnPillBorder());
                        st.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.0f);
                        er.addView(st);
                        body.addView(er);
                        body.addView(th.dividerH(this));
                    }
                }
            });
        });
    }

    // ------------------------------------------------------------------ TAB 4: INFO

    private View buildInfoTab() {
        boolean hasUpd = lastUpdateResult != null && lastUpdateResult.ok && lastUpdateResult.updateAvailable;
        String[] cats = {
            t("RESUMEN", "SUMMARY"),
            t("PROYECTO", "PROJECT"),
            t("LOGS Y CRASH", "LOGS & CRASH"),
            t("CONTROLES", "CONTROLS"),
            t("TRUCOS Y PATCHES", "CHEATS & PATCHES"),
            t("CAMBIOS / FAQ", "CHANGES / FAQ"),
            hasUpd ? t("ACTUALIZACIONES \u25CF", "UPDATES \u25CF") : t("ACTUALIZACIONES", "UPDATES"),
            t("GLOSARIO", "GLOSSARY"),
            t("CRÉDITOS", "CREDITS")
        };
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);

        ScrollView railSv = new ScrollView(this);
        railSv.setVerticalScrollBarEnabled(false);
        infoRailItems.clear();
        LinearLayout rail = makeRail(dp(158), cats, infoCat, infoRailItems, idx -> {
            infoCat = idx;
            infoScrollY = 0;
            updateRailSelection(infoRailItems, infoCat);
            UiSfxPlayer.play(this, UiSfxPlayer.Sfx.MOVE);
            renderInfoDetail(true);
        });
        railSv.addView(rail);
        row.addView(railSv, new LinearLayout.LayoutParams(dp(158), ViewGroup.LayoutParams.MATCH_PARENT));

        infoSv = new ScrollView(this);
        infoSv.setVerticalScrollBarEnabled(false);
        infoDetailCol = new LinearLayout(this);
        infoDetailCol.setOrientation(LinearLayout.VERTICAL);
        infoDetailCol.setPadding(dp(14), dp(10), dp(14), dp(14));
        infoDetailCol.setBackground(th.box(th.panel, th.border, Math.max(1, dp(1))));
        infoSv.addView(infoDetailCol);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        svLp.leftMargin = dp(10);
        row.addView(infoSv, svLp);

        renderInfoDetail(false);
        infoSv.post(() -> infoSv.scrollTo(0, infoScrollY));
        return row;
    }

    private void addMetaKvRow(LinearLayout card, String k, String v) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, dp(3), 0, dp(3));
        TextView kt = new TextView(this);
        kt.setText(k);
        kt.setTextColor(th.textMuted);
        kt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.6f);
        kt.setTypeface(Mc2Theme.fontMedium(this));
        r.addView(kt, new LinearLayout.LayoutParams(dp(132), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView vt = new TextView(this);
        vt.setText(v);
        vt.setTextColor(th.ivory);
        vt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.6f);
        vt.setTypeface(Typeface.MONOSPACE);
        r.addView(vt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(r);
        card.addView(th.dividerH(this));
    }

    private void renderInfoDetail(boolean animate) {
        if (infoDetailCol == null) return;
        infoDetailCol.removeAllViews();

        if (infoCat == 0) {
            LinearLayout idCard = new LinearLayout(this);
            idCard.setOrientation(LinearLayout.HORIZONTAL);
            idCard.setGravity(Gravity.CENTER_VERTICAL);
            idCard.setPadding(dp(12), dp(10), dp(12), dp(10));
            idCard.setBackground(th.topAccentBorderBox(this, th.panelAlt, th.border, th.accent, 2.5f));

            FrameLayout artBox = new FrameLayout(this);
            artBox.setBackground(th.box(th.bg, th.accent2, Math.max(1, dp(1))));
            ImageView art = new ImageView(this);
            art.setImageResource(R.drawable.hero_mc2);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            artBox.addView(art, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            idCard.addView(artBox, new LinearLayout.LayoutParams(dp(152), dp(86)));

            LinearLayout idRight = new LinearLayout(this);
            idRight.setOrientation(LinearLayout.VERTICAL);

            LinearLayout titleRow = new LinearLayout(this);
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView appT = new TextView(this);
            appT.setText("PMC2Android");
            appT.setTextColor(th.ivory);
            appT.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
            appT.setTypeface(Mc2Theme.fontExtraBold(this));
            LinearLayout.LayoutParams atLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            atLp.rightMargin = dp(8);
            titleRow.addView(appT, atLp);
            titleRow.addView(th.badge(this, "v" + BuildConfig.VERSION_TAG, th.accent, th.accentText, th.accent));
            idRight.addView(titleRow);

            TextView authorTv = new TextView(this);
            authorTv.setText(t("Port Android por xGowther2102 · PMC2Android",
                "Android port by xGowther2102 · PMC2Android"));
            authorTv.setTextColor(th.accent2);
            authorTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.6f);
            authorTv.setTypeface(Mc2Theme.fontBold(this));
            authorTv.setPadding(0, dp(2), 0, dp(3));
            idRight.addView(authorTv);

            TextView desc = new TextView(this);
            desc.setText(t(
                "Recompilación estática de Midnight Club II (PC x86 -> Android ARM64) con GLES 3.0, AAudio, DirectMusic DLS2, MC2HOOK, gestor de mods y trainer en vivo.",
                "Static recompilation of Midnight Club II (PC x86 -> Android ARM64) with GLES 3.0, AAudio, DirectMusic DLS2, MC2HOOK, mod manager and live trainer."));
            desc.setTextColor(th.textMuted);
            desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.6f);
            idRight.addView(desc);

            TextView prioNote = new TextView(this);
            prioNote.setText(t(
                "PRIORIDAD PRINCIPAL: mejorar la estabilidad, compatibilidad y rendimiento del juego está siempre por encima de cualquier cambio visual del launcher.",
                "CORE PRIORITY: improving in-game stability, compatibility, and performance always comes before visual launcher tweaks."));
            prioNote.setTextColor(th.ivory);
            prioNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f);
            prioNote.setTypeface(Mc2Theme.fontBold(this));
            prioNote.setBackground(th.topAccentBorderBox(this, th.panel, th.border, th.accent2, 2f));
            prioNote.setPadding(dp(8), dp(5), dp(8), dp(5));
            LinearLayout.LayoutParams pnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pnLp.topMargin = dp(6);
            idRight.addView(prioNote, pnLp);

            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            mLp.leftMargin = dp(12);
            idCard.addView(idRight, mLp);
            infoDetailCol.addView(idCard);

            infoDetailCol.addView(th.sectionHeader(this, t("METADATOS Y ESTADO EN VIVO", "METADATA & LIVE STATUS")));
            GpuTierDetector.HardwareInfo hw = GpuTierDetector.detect(this);
            android.os.StatFs stat = null;
            long freeBytes = 0L;
            try {
                stat = new android.os.StatFs(getFilesDir().getAbsolutePath());
                freeBytes = stat.getAvailableBytes();
            } catch (Throwable ignored) {}
            int activeMods = 0;
            for (ModManager.ModInfo m : cachedMods) if (m.enabled) activeMods++;
            String folderLbl = GameDataManager.selectedFolderLabel(this);
            String crashShort = CrashReporter.lastCrashShortStatus(this);

            LinearLayout metaCard = filesCard(th.accent2);
            addMetaKvRow(metaCard, t("Proyecto", "Project"), "PMC2Android (Midnight Club II PC)");
            addMetaKvRow(metaCard, t("Creador", "Creator"), "xGowther2102");
            addMetaKvRow(metaCard, t("Versión", "Version"), "v" + BuildConfig.VERSION_TAG + " · Native=" + (Native.LOADED ? Native.version() : "ERR"));
            addMetaKvRow(metaCard, t("Paquete", "Package"), BuildConfig.APPLICATION_ID);
            addMetaKvRow(metaCard, t("Motor / API", "Engine / API"), "ARM64 Static Recomp · GLES 3.0 · AAudio · DLS2");
            addMetaKvRow(metaCard, "ABI / OS", TextUtils.join(", ", Build.SUPPORTED_ABIS) + " · Android " + Build.VERSION.RELEASE);
            addMetaKvRow(metaCard, "Data Dir", (folderLbl == null || folderLbl.isEmpty()) ? t("No seleccionada", "Not selected") : folderLbl);
            addMetaKvRow(metaCard, t("Estado SAF", "SAF Status"), dataReady ? t("VERIFICADO / LISTO", "VERIFIED / READY") : t("CONFIGURACIÓN PENDIENTE", "SETUP REQUIRED"));
            addMetaKvRow(metaCard, "GPU / GL / RAM", hw.summaryLine() + " · " + hw.socName);
            addMetaKvRow(metaCard, t("Almacenamiento", "Storage free"), GameDataManager.human(freeBytes) + t(" libre (interno)", " free (internal)"));
            addMetaKvRow(metaCard, t("Mods activos", "Active mods"), activeMods + " / " + cachedMods.size()
                + (ModManager.getLastRegisterSummary() != null
                    ? " · " + ModManager.getLastRegisterSummary().mountedArchives + " arch" : ""));
            addMetaKvRow(metaCard, t("Trucos activos", "Active cheats"), cfg.activeCheatsCount() + " ON");
            addMetaKvRow(metaCard, "MC2HOOK", cfg.mc2hookSummary());
            addMetaKvRow(metaCard, t("Último crash", "Last crash"), (crashShort == null || crashShort.isEmpty()) ? t("Ninguno", "None") : crashShort);

            HorizontalScrollView tagScroll = new HorizontalScrollView(this);
            tagScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout tags = new LinearLayout(this);
            tags.setOrientation(LinearLayout.HORIZONTAL);
            String[] tg = {
                "GLES 3.0",
                t("ARM64 Nativo", "Native ARM64"),
                "SAF VFS",
                t("Sin fines de lucro", "Non-Profit")
            };
            for (int i = 0; i < tg.length; i++) {
                boolean hl = (i == 3);
                TextView b = th.badge(this, tg[i],
                    hl ? th.okPillBg() : th.panel,
                    hl ? th.ok : th.accent2,
                    hl ? th.okPillBorder() : th.border);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) blp.leftMargin = dp(6);
                tags.addView(b, blp);
            }
            tagScroll.addView(tags);
            LinearLayout.LayoutParams tsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tsLp.topMargin = dp(8);
            metaCard.addView(tagScroll, tsLp);

            LinearLayout ctaRow = new LinearLayout(this);
            ctaRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.topMargin = dp(10);
            TextView bVerify = th.actionButton(this, t("VERIFICAR A FONDO", "DEEP VERIFY"), false);
            bVerify.setOnClickListener(v -> { UiSfxPlayer.play(this, UiSfxPlayer.Sfx.CONFIRM); runDeepVerifyModal(); });
            ctaRow.addView(bVerify, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView bLogs = th.actionButton(this, t("VER LOGS / .ZIP", "VIEW LOGS / .ZIP"), false);
            bLogs.setOnClickListener(v -> { UiSfxPlayer.play(this, UiSfxPlayer.Sfx.CONFIRM); showLogsModal(); });
            LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            blp2.leftMargin = dp(6);
            ctaRow.addView(bLogs, blp2);
            TextView bUpd = th.actionButton(this, t("ACTUALIZACIONES", "UPDATES"), true);
            bUpd.setOnClickListener(v -> {
                infoCat = INFO_CAT_UPDATES;
                infoScrollY = 0;
                updateRailSelection(infoRailItems, infoCat);
                renderInfoDetail(true);
            });
            LinearLayout.LayoutParams blp3 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            blp3.leftMargin = dp(6);
            ctaRow.addView(bUpd, blp3);
            metaCard.addView(ctaRow, cLp);
            infoDetailCol.addView(metaCard);
        } else if (infoCat == 1) {
            infoDetailCol.addView(th.sectionHeader(this, "MIDNIGHT CLUB II (PC · 2003)"));
            LinearLayout hero = filesCard(th.accent);
            addNote(hero, t(
                "Corre por las calles nocturnas de Los Ángeles, París y Tokio en el clásico arcade de Rockstar San Diego. Esta adaptación ejecuta tus archivos originales de PC de forma nativa en ARM64 con soporte de pantalla ancha Hor+, controles táctiles Velocity y mandos Bluetooth/USB.",
                "Race across the midnight streets of Los Angeles, Paris, and Tokyo in Rockstar San Diego's arcade classic. This port runs your original PC files natively on ARM64 with Hor+ widescreen, custom Velocity touch controls, and Bluetooth/USB gamepads."));
            infoDetailCol.addView(hero);

            infoDetailCol.addView(th.sectionHeader(this, t("ARQUITECTURA TÉCNICA", "TECHNICAL ARCHITECTURE")));
            LinearLayout arch = filesCard(th.accent2);
            addMetaKvRow(arch, "CPU", "Static recomp x86 -> ARM64 (11,226 functions, 1 GiB guest arena)");
            addMetaKvRow(arch, t("Gráficos", "Graphics"), "D3D9 -> GLES 3.0 (ping-pong FBO, MSAA, Bloom, FXAA, HW VTX)");
            addMetaKvRow(arch, "Audio", "AAudio low-latency + DirectMusic DLS2 (wsmp, art2, CC7/CC10, LP filter)");
            addMetaKvRow(arch, t("Vídeo", "Video"), "FFmpeg Bink (.bik)");
            addMetaKvRow(arch, t("Aislamiento", "Isolation"), "GameActivity :game process + ProcessPrefs atomic + boot-latch");
            addMetaKvRow(arch, t("Rendimiento", "Performance"), "ADPF, Big/Prime affinity, 16 KB ELF pages, single-pass SAF scan");
            infoDetailCol.addView(arch);

            infoDetailCol.addView(th.sectionHeader(this, t("DISPOSITIVO", "DEVICE")));
            GpuTierDetector.HardwareInfo hw = GpuTierDetector.detect(this);
            LinearLayout dev = filesCard(th.border);
            addMetaKvRow(dev, t("Modelo", "Model"), Build.MANUFACTURER + " " + Build.MODEL);
            addMetaKvRow(dev, "Android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
            addMetaKvRow(dev, "SoC / GPU", hw.socName + " · " + hw.summaryLine());
            addMetaKvRow(dev, "ABIs", TextUtils.join(", ", Build.SUPPORTED_ABIS));
            List<String> pads = GamepadUtils.listConnectedControllers(es());
            addMetaKvRow(dev, t("Mandos", "Controllers"), pads.isEmpty() ? t("Ninguno conectado", "None connected") : TextUtils.join(" | ", pads));
            infoDetailCol.addView(dev);
        } else if (infoCat == INFO_CAT_LOGS) {
            infoDetailCol.addView(th.sectionHeader(this, t("LOGS, DIAGNÓSTICO Y CRASH REPORTS", "LOGS, DIAGNOSTICS & CRASH REPORTS")));
            CrashReporter.PendingCrash pc = CrashReporter.checkPendingCrash(this);
            LinearLayout lc = filesCard(pc != null ? th.warn : th.ok);
            addMetaKvRow(lc, t("Estado crash", "Crash status"), CrashReporter.lastCrashShortStatus(this));
            addMetaKvRow(lc, t("Directorio", "Logs dir"), CrashReporter.logsDir(this).getAbsolutePath());
            LinearLayout rowBtns = new LinearLayout(this);
            rowBtns.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = dp(8);
            TextView bView = th.actionButton(this, t("ABRIR VISOR", "OPEN VIEWER"), true);
            bView.setOnClickListener(v -> showLogsModal());
            rowBtns.addView(bView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView bZip = th.actionButton(this, t("COMPARTIR .ZIP", "SHARE .ZIP"), false);
            bZip.setOnClickListener(v -> exportAndShareLogsZip());
            LinearLayout.LayoutParams zlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            zlp.leftMargin = dp(6);
            rowBtns.addView(bZip, zlp);
            if (pc != null) {
                TextView bDis = th.actionButton(this, t("DESCARTAR", "DISMISS"), false);
                bDis.setOnClickListener(v -> {
                    CrashReporter.dismissPendingCrash(this);
                    renderInfoDetail(false);
                });
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                dlp.leftMargin = dp(6);
                rowBtns.addView(bDis, dlp);
            }
            lc.addView(rowBtns, rlp);
            infoDetailCol.addView(lc);

            TextView tailTv = new TextView(this);
            tailTv.setText(t("Cargando cola de diagnóstico...", "Loading diagnostic tail..."));
            tailTv.setTextColor(th.text);
            tailTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.6f);
            tailTv.setTypeface(Typeface.MONOSPACE);
            tailTv.setPadding(dp(8), dp(8), dp(8), dp(8));
            tailTv.setBackground(th.boxRounded(th.panelAlt, th.border, Math.max(1, dp(1)), dp(2)));
            infoDetailCol.addView(tailTv);
            worker.execute(() -> {
                final String tail = CrashReporter.readDiagnosticTail(this, 6000);
                mainHandler.post(() -> tailTv.setText(tail == null || tail.isEmpty()
                    ? t("Sin eventos recientes.", "No recent events.") : tail));
            });
        } else if (infoCat == 3) {
            infoDetailCol.addView(th.sectionHeader(this, t("REFERENCIA DE CONTROLES", "CONTROLS REFERENCE")));
            LinearLayout cc = filesCard(th.accent2);
            addMetaKvRow(cc, "MENU / Back", t("Abre Back Dock / Quick Menu in-game", "Opens in-game Back Dock / Quick Menu"));
            addMetaKvRow(cc, "L1 / R1", t("Cambia pestaña del launcher", "Switches launcher tab"));
            addMetaKvRow(cc, "L2 / R2", t("Cambia subcategoría del rail izquierdo", "Switches left rail subcategory"));
            addMetaKvRow(cc, "START", t("Jugar / abrir selector SAF", "Play / open SAF picker"));
            addMetaKvRow(cc, t("Plantillas táctiles", "Touch templates"), "Velocity / Xbox / PlayStation / Switch");
            addMetaKvRow(cc, t("Swap Nintendo", "Nintendo swap"), t("Invierte A/B y X/Y en vivo", "Swaps A/B and X/Y live"));
            addMetaKvRow(cc, t("Editor HUD", "HUD editor"), t("Mueve y redimensiona botones en partida", "Move and resize buttons in-game"));
            addMetaKvRow(cc, t("Teclas rápidas", "Hotkeys"), t("F1 (color/menú) · R (respawn) · Teclado virtual", "F1 (color/menu) · R (respawn) · Virtual keyboard"));
            infoDetailCol.addView(cc);
        } else if (infoCat == 4) {
            infoDetailCol.addView(th.sectionHeader(this, t("TRUCOS, TRAINER Y PARCHES ACTIVOS", "CHEATS, TRAINER & ACTIVE PATCHES")));
            LinearLayout tc = filesCard(th.accent);
            addMetaKvRow(tc, t("Trucos activos", "Active cheats"), cfg.activeCheatsCount() + " ON");
            addMetaKvRow(tc, "Builtin mask", "0x" + Integer.toHexString(cfg.cheatBuiltinMask & GameConfig.CHEAT_BI_MASK_ALL).toUpperCase(Locale.US));
            addMetaKvRow(tc, "Trainer mask", "0x" + Integer.toHexString(cfg.cheatTrainerMask & GameConfig.CHEAT_TR_MASK_ALL).toUpperCase(Locale.US));
            addMetaKvRow(tc, "MC2HOOK", cfg.mc2hookSummary());
            addMetaKvRow(tc, "Widescreen Hor+", cfg.widescreenFix ? ("ON · FOV " + cfg.widescreenFov + "%") : "OFF");
            addMetaKvRow(tc, t("Mods overlay", "Mods overlay"),
                ModManager.getLastRegisterSummary() != null
                    ? (ModManager.getLastRegisterSummary().activeCount + " active / " + ModManager.getLastRegisterSummary().mountedArchives + " arch")
                    : t("Auto-pack cache/mods_overlay.zip al arrancar", "Auto-packs cache/mods_overlay.zip at boot"));
            infoDetailCol.addView(tc);
            addNote(infoDetailCol, t(
                "Todos los trucos y desbloqueos granulares (Carreras, Ciudades, Vehículos, Personalización, Habilidades) se gestionan en vivo desde el menú rápido -> pestaña CHT. No bloquean ni reescriben el perfil de campaña.",
                "All cheats and granular unlocks (Races, Cities, Vehicles, Customization, Abilities) are controlled live from the quick menu -> CHT tab. They do not block or rewrite your campaign profile."));
        } else if (infoCat == 5) {
            infoDetailCol.addView(th.sectionHeader(this, t("NOVEDADES v0.9.3 Y PREGUNTAS FRECUENTES", "v0.9.3 CHANGES & FAQ")));
            float density = getResources().getDisplayMetrics().density;
            LinearLayout ch = filesCard(th.accent2);
            TextView chTv = new TextView(this);
            chTv.setText(MarkdownRenderer.render(t(
                "## v0.9.3 — Compatibilidad Mali, RTL y Markdown\n"
                + "- **Backend GLES 3.0 / 2.0 reparado:** el selector de renderer ahora crea el contexto EGL real solicitado (`GLES 2.0` o `3.0`).\n"
                + "- **Pantalla negra en Mali-G52:** `GL_RGBA` seguro en GLES 2.0, renderbuffers de profundidad dedicados por FBO, `blitVbo` en GPU y guard para `glInvalidateFramebuffer` en Mali.\n"
                + "- **Estabilidad de FPS (30/60):** `eglSwapInterval` dinámico y pacing monotónico sin deriva; perfil **Bajos** optimizado (`75%`, sin aniso).\n"
                + "- **Idiomas RTL (árabe):** `supportsRtl=\"false\"` y dirección LTR fija en Launcher, controles táctiles y menú rápido.\n"
                + "- **Notas en Markdown:** modal **QUÉ HAY DE NUEVO** con formato enriquecido y explicaciones en cada ajuste.\n"
                + "- **Diagnóstico `[GFX]`:** el log `mc2_session.log` registra GPU, versión GL real, estado del FBO y primer frame.",
                "## v0.9.3 — Mali Compatibility, RTL & Markdown\n"
                + "- **Fixed GLES 3.0 / 2.0 selector:** the backend toggle now creates the actual requested EGL context (`GLES 2.0` or `3.0`).\n"
                + "- **Mali-G52 black screen fix:** safe `GL_RGBA` on GLES 2.0, dedicated depth renderbuffers per ping-pong FBO, GPU `blitVbo`, and Mali guard for `glInvalidateFramebuffer`.\n"
                + "- **FPS pacing (30/60):** dynamic `eglSwapInterval` with drift-free monotonic deadline; tuned **Low** preset (`75%`, no aniso).\n"
                + "- **RTL locales (Arabic):** `supportsRtl=\"false\"` and locked LTR layout direction on Launcher, touch HUD and quick menu.\n"
                + "- **Markdown release notes:** rich **WHAT'S NEW** modal plus concise descriptions on every launcher setting.\n"
                + "- **`[GFX]` diagnostics:** `mc2_session.log` now records GPU, real GL version, FBO status and first frame."), th, density));
            chTv.setTextColor(th.text);
            chTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.9f);
            chTv.setLineSpacing(dp(2), 1.12f);
            chTv.setMovementMethod(LinkMovementMethod.getInstance());
            chTv.setLinkTextColor(th.accent2);
            ch.addView(chTv);
            if (lastUpdateResult != null && lastUpdateResult.ok && !lastUpdateResult.notes.isEmpty()) {
                TextView openNotes = th.actionButton(this, t("QUÉ HAY DE NUEVO (" + lastUpdateResult.latestTag + ")", "WHAT'S NEW (" + lastUpdateResult.latestTag + ")"), false);
                openNotes.setPadding(dp(10), dp(7), dp(10), dp(7));
                openNotes.setOnClickListener(v -> showReleaseNotesModal(lastUpdateResult));
                LinearLayout.LayoutParams onLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                onLp.topMargin = dp(8);
                ch.addView(openNotes, onLp);
            }
            infoDetailCol.addView(ch);
            infoDetailCol.addView(th.sectionHeader(this, t("SOLUCIÓN DE PROBLEMAS", "TROUBLESHOOTING")));
            LinearLayout faq = filesCard(th.border);
            TextView faqTv = new TextView(this);
            faqTv.setText(MarkdownRenderer.render(t(
                "- **Pantalla negra con audio:** cambia **Backend** a `GLES 2.0`, baja escala a `75%` y revisa `INFO -> LOGS Y CRASH`.\n"
                + "- **FPS inestables:** selecciona perfil **Bajos**, límite `30` FPS y `VSync ON`.\n"
                + "- **Un mod no aparece:** pulsa **REESCANEAR** en `ARCHIVOS -> MODS` y verifica carpetas `tune/`, `city/`, `model/`, `geometry/`, `texture_x/` o un `.dat`/`.zip` válido.\n"
                + "- **Cierre inesperado:** comparte el `.zip` desde `INFO -> LOGS Y CRASH` en [GitHub Issues](https://github.com/xGowther2102/PMC2Android/issues).",
                "- **Black screen with audio:** switch **Renderer** to `GLES 2.0`, lower scale to `75%`, and check `INFO -> LOGS & CRASH`.\n"
                + "- **Unstable FPS:** pick **Low** preset, `30` FPS cap, and `VSync ON`.\n"
                + "- **Mod missing:** tap **RESCAN** under `FILES -> MODS` and confirm `tune/`, `city/`, `model/`, `geometry/`, `texture_x/` or a valid `.dat`/`.zip`.\n"
                + "- **Unexpected exit:** share the `.zip` from `INFO -> LOGS & CRASH` on [GitHub Issues](https://github.com/xGowther2102/PMC2Android/issues)."), th, density));
            faqTv.setTextColor(th.text);
            faqTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
            faqTv.setLineSpacing(dp(2), 1.12f);
            faqTv.setMovementMethod(LinkMovementMethod.getInstance());
            faqTv.setLinkTextColor(th.accent2);
            faq.addView(faqTv);
            infoDetailCol.addView(faq);
        } else if (infoCat == INFO_CAT_UPDATES) {
            renderUpdatesSection(infoDetailCol);
        } else if (infoCat == 7) {
            infoDetailCol.addView(th.sectionHeader(this, t("GLOSARIO TÉCNICO", "TECHNICAL GLOSSARY")));
            final LinearLayout listBox = new LinearLayout(this);
            listBox.setOrientation(LinearLayout.VERTICAL);
            addGlossaryFilterBar(infoDetailCol, listBox, GraphicsGlossary.CAT_ALL);
            infoDetailCol.addView(listBox);
        } else {
            infoDetailCol.addView(th.sectionHeader(this, t("CRÉDITOS", "CREDITS")));
            LinearLayout cr = filesCard(th.accent);
            addMetaKvRow(cr, "PMC2Android Port", "xGowther2102");
            addMetaKvRow(cr, "MC2HOOK", t("Inspirado en jtxredline/mc2hook + OpenSpy", "Inspired by jtxredline/mc2hook + OpenSpy"));
            addMetaKvRow(cr, t("Fuente UI", "UI Font"), "Google Sans Flex (OFL — assets/fonts/OFL_GoogleSansFlex.txt)");
            addMetaKvRow(cr, t("Juego original", "Original game"), "Midnight Club II — Rockstar San Diego / Rockstar Games");
            infoDetailCol.addView(cr);

            infoDetailCol.addView(th.sectionHeader(this, t("AVISO LEGAL", "LEGAL NOTICE")));
            LinearLayout lg = filesCard(th.border);
            addNote(lg, t(
                "Este proyecto NO distribuye ejecutables, texturas, autos, música de carreras ni archivos con derechos de autor de Midnight Club II. Debes aportar tu propia copia legal de PC mediante SAF.",
                "This project does NOT distribute copyrighted executables, textures, vehicles, or race music from Midnight Club II. You must provide your own legal PC copy via SAF."));
            infoDetailCol.addView(lg);
        }

        if (animate) animateSubPaneEnter(infoDetailCol);
    }

    // ------------------------------------------------------------------ Modals

    private void showModalCard(View card, int maxWidthDp) {
        modalSeq++;
        final int seq = modalSeq;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int width = Math.min(dp(maxWidthDp), Math.round(dm.widthPixels * 0.88f));
        modalOverlay.removeAllViews();
        card.setClickable(true);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            width, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        lp.topMargin = dp(12);
        lp.bottomMargin = dp(12);
        modalOverlay.addView(card, lp);
        lastModalView = card;

        modalOverlay.setBackgroundColor(th.scrimModal());
        modalOverlay.setAlpha(0f);
        modalOverlay.setVisibility(View.VISIBLE);
        modalOverlay.animate().alpha(1f).setDuration(160L).setInterpolator(UI_DECEL).start();

        card.setAlpha(0f);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        card.setTranslationY(dp(14));
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
            .setDuration(200L).setInterpolator(UI_DECEL).start();
        card.post(() -> {
            if (seq == modalSeq && modalOverlay.getVisibility() == View.VISIBLE) {
                focusFirstIn(card);
            }
        });
    }

    private void closeModal() {
        modalSeq++;
        final int seq = modalSeq;
        if (modalOverlay.getVisibility() != View.VISIBLE) return;
        View card = lastModalView;
        if (card != null) {
            card.animate().scaleX(0.96f).scaleY(0.96f).translationY(dp(10)).alpha(0f)
                .setDuration(140L).setInterpolator(UI_DECEL).start();
        }
        modalOverlay.animate().alpha(0f).setDuration(140L).withEndAction(() -> {
            if (seq == modalSeq) {
                modalOverlay.setVisibility(View.GONE);
                modalOverlay.removeAllViews();
                lastModalView = null;
                Runnable cb = onModalDismiss;
                onModalDismiss = null;
                if (cb != null) cb.run();
            }
        }).start();
    }

    private LinearLayout modalShell(String tag, String title) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(14), dp(18), dp(14));
        card.setBackground(th.topAccentBorderBox(this, th.panel, th.accent2, th.accent, 3f));

        TextView tg = new TextView(this);
        tg.setText(tag);
        tg.setTextColor(th.accent);
        tg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        tg.setTypeface(Mc2Theme.fontBold(this));
        tg.setLetterSpacing(0.08f);
        card.addView(tg);

        TextView ti = new TextView(this);
        ti.setText(title);
        ti.setTextColor(th.ivory);
        ti.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        ti.setTypeface(Mc2Theme.fontExtraBold(this));
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(2);
        tLp.bottomMargin = dp(8);
        card.addView(ti, tLp);
        return card;
    }

    private void showQuickOnboardModal(boolean manual) {
        LinearLayout card = modalShell("PMC2ANDROID", t("AJUSTES RÁPIDOS", "QUICK SETUP"));
        card.setPadding(dp(18), dp(10), dp(18), dp(10));
        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        addChoiceRow(body, t("Idioma", "Language"), null, new String[]{ "Auto", "ES", "EN" },
            cfg.appLanguage, idx -> { cfg.appLanguage = idx; cfg.save(this); });
        addChoiceRow(body, t("Tema", "Theme"), null, new String[]{ "L.A.", "Paris Noir", "Tokyo", "Mono" },
            Mc2Theme.ID_PARIS_NOIR.equals(cfg.uiTheme) ? 1
                : (Mc2Theme.ID_TOKYO_NEON.equals(cfg.uiTheme) ? 2
                : (Mc2Theme.ID_MONO.equals(cfg.uiTheme) ? 3 : 0)),
            idx -> {
                cfg.uiTheme = idx == 1 ? Mc2Theme.ID_PARIS_NOIR
                    : (idx == 2 ? Mc2Theme.ID_TOKYO_NEON
                    : (idx == 3 ? Mc2Theme.ID_MONO : Mc2Theme.ID_LA_NIGHT));
                cfg.save(this);
            });
        addChoiceRow(body, t("Inicio", "Home style"), null, new String[]{ "Split", "Hero" },
            "hero".equals(cfg.homeStyle) ? 1 : 0, idx -> { cfg.homeStyle = idx == 1 ? "hero" : "split"; cfg.save(this); });
        addChoiceRow(body, "BGM", null, new String[]{ "OFF", "ON" }, cfg.bgmEnabled ? 1 : 0,
            idx -> { cfg.bgmEnabled = idx == 1; cfg.save(this); MenuBgmPlayer.setEnabled(this, cfg.bgmEnabled); });
        addChoiceRow(body, "SFX UI", null, new String[]{ "OFF", "ON" }, cfg.uiSfx ? 1 : 0,
            idx -> { cfg.uiSfx = idx == 1; cfg.save(this); UiSfxPlayer.setEnabled(this, cfg.uiSfx); });
        addChoiceRow(body, t("Controles", "Controls"), null,
            new String[]{ t("Xbox Moderno", "Modern Xbox"), t("Clásico PS2", "Classic PS2") },
            cfg.controlScheme, idx -> { cfg.controlScheme = idx; cfg.save(this); });
        sv.addView(body);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int svH = Math.min(dp(258), Math.max(dp(180), dm.heightPixels - dp(132)));
        card.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, svH));

        TextView apply = th.actionButton(this, t("APLICAR Y CONTINUAR", "APPLY & CONTINUE"), true);
        apply.setPadding(dp(12), dp(9), dp(12), dp(9));
        apply.setOnClickListener(v -> {
            cfg.quickOnboardVer = 1;
            cfg.save(this);
            UiSfxPlayer.play(this, UiSfxPlayer.Sfx.CONFIRM);
            closeModal();
            buildUi();
            if (!manual && cfg.quickWelcomeVer < 1) {
                mainHandler.postDelayed(() -> showWelcomeIntroModal(false), 180L);
            }
        });
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.topMargin = dp(8);
        card.addView(apply, aLp);
        if (!manual) {
            onModalDismiss = () -> {
                if (cfg.quickOnboardVer < 1) { cfg.quickOnboardVer = 1; cfg.save(this); }
            };
        }
        showModalCard(card, 640);
    }

    private void showWelcomeIntroModal(boolean manual) {
        if (!manual && cfg.quickWelcomeVer < 1) {
            cfg.quickWelcomeVer = 1;
            cfg.save(this);
        }
        LinearLayout card = modalShell(t("BIENVENIDO", "WELCOME"), "Midnight Club II · ARM64");
        card.setPadding(dp(18), dp(10), dp(18), dp(10));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.pmc2_project_logo);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        card.addView(logo, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(58)));

        ScrollView sv = new ScrollView(this);
        TextView txt = new TextView(this);
        txt.setText(t("PMC2Android ejecuta tu copia legal de Midnight Club II (PC) de forma nativa en ARM64 con OpenGL ES 3.0, AAudio y DirectMusic DLS2.\n\n"
            + "PRIMEROS PASOS\n"
            + "1. Ve a ARCHIVOS -> DATOS SAF y selecciona tu carpeta de PC (mc2.exe, assets_p.dat, streams_pc.dat).\n"
            + "2. Opcional: ajusta gráficos, FPS, tema (L.A. Midnight, Paris Noir, Tokyo Drift o Mono) y parches MC2HOOK en AJUSTES.\n"
            + "3. En MANDO puedes elegir Velocity (14 iconos propios), Xbox, PS o Switch, stick flotante o flechas, editar posiciones o consultar la guía de botones.\n"
            + "4. Pulsa JUGAR. Durante la partida, MENU o el botón Atrás abren el menú rápido (métricas en vivo, Velocity, tema y ajustes).\n\n"
            + "ACTUALIZACIONES\n"
            + "Puedes buscar nuevas releases y descargarlas desde INFO -> ACTUALIZACIONES (xGowther2102/PMC2Android).",
            "PMC2Android runs your legal PC copy of Midnight Club II natively on ARM64 with OpenGL ES 3.0, AAudio, and DirectMusic DLS2.\n\n"
            + "GETTING STARTED\n"
            + "1. Go to FILES -> SAF DATA and pick your PC folder (mc2.exe, assets_p.dat, streams_pc.dat).\n"
            + "2. Optional: tune graphics, FPS, theme (L.A. Midnight, Paris Noir, Tokyo Drift, or Mono), and MC2HOOK patches in SETTINGS.\n"
            + "3. Under CONTROLS choose Velocity (14 custom icons), Xbox, PS, or Switch, floating stick or arrows, drag-edit layout, or open the button guide.\n"
            + "4. Tap PLAY. In-game, MENU or Back opens the quick menu (live metrics, Velocity, theme, and tweaks).\n\n"
            + "UPDATES\n"
            + "Check and download new GitHub releases under INFO -> UPDATES (xGowther2102/PMC2Android)."));
        txt.setTextColor(th.text);
        txt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
        txt.setLineSpacing(dp(2), 1f);
        sv.addView(txt);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int svH = Math.min(dp(205), Math.max(dp(140), dm.heightPixels - dp(190)));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, svH);
        sLp.topMargin = dp(8);
        card.addView(sv, sLp);

        TextView ok = th.actionButton(this, t("ENTENDIDO", "GOT IT"), true);
        ok.setPadding(dp(12), dp(9), dp(12), dp(9));
        ok.setOnClickListener(v -> {
            cfg.quickWelcomeVer = 1;
            cfg.save(this);
            UiSfxPlayer.play(this, UiSfxPlayer.Sfx.CONFIRM);
            closeModal();
        });
        LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        oLp.topMargin = dp(8);
        card.addView(ok, oLp);
        onModalDismiss = () -> {
            if (cfg.quickWelcomeVer < 1) { cfg.quickWelcomeVer = 1; cfg.save(this); }
        };
        showModalCard(card, 640);
    }

    private void showVelocityGuideModal() {
        UiSfxPlayer.play(this, UiSfxPlayer.Sfx.CONFIRM);
        LinearLayout card = modalShell("VELOCITY HUD", t("GUÍA DE BOTONES (14)", "BUTTON GUIDE (14)"));
        card.setPadding(dp(16), dp(10), dp(16), dp(10));
        ScrollView sv = new ScrollView(this);
        sv.addView(VelocityPadView.buildButtonGuideView(this, th, es()));
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int svH = Math.min(dp(250), Math.max(dp(160), dm.heightPixels - dp(145)));
        card.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, svH));
        TextView close = th.actionButton(this, t("CERRAR", "CLOSE"), false);
        close.setPadding(dp(12), dp(8), dp(12), dp(8));
        close.setOnClickListener(v -> { UiSfxPlayer.play(this, UiSfxPlayer.Sfx.BACK); closeModal(); });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(8);
        card.addView(close, clp);
        showModalCard(card, 640);
    }

    private void showReleaseNotesModal(UpdateChecker.Result res) {
        if (res == null) return;
        UiSfxPlayer.play(this, UiSfxPlayer.Sfx.CONFIRM);
        String subtitle = (res.latestTag == null ? "" : res.latestTag)
            + (res.releaseTitle == null || res.releaseTitle.isEmpty() ? "" : (" · " + res.releaseTitle));
        LinearLayout card = modalShell(t("QUÉ HAY DE NUEVO", "WHAT'S NEW"), subtitle);
        card.setPadding(dp(16), dp(12), dp(16), dp(12));

        ScrollView sv = new ScrollView(this);
        TextView body = new TextView(this);
        if (res.notes != null && !res.notes.trim().isEmpty()) {
            body.setText(MarkdownRenderer.render(res.notes.trim(), th, getResources().getDisplayMetrics().density));
            body.setMovementMethod(LinkMovementMethod.getInstance());
            body.setLinkTextColor(th.accent2);
        } else {
            body.setText(t("Sin notas.", "No notes."));
        }
        body.setTextColor(th.text);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.4f);
        body.setTypeface(Mc2Theme.fontRegular(this));
        body.setLineSpacing(dp(2), 1.14f);
        body.setPadding(0, dp(4), 0, dp(8));
        sv.addView(body);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int svH = Math.min(dp(240), Math.max(dp(150), dm.heightPixels - dp(165)));
        card.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, svH));

        TextView close = th.actionButton(this, t("CERRAR", "CLOSE"), true);
        close.setPadding(dp(12), dp(8), dp(12), dp(8));
        close.setOnClickListener(v -> { UiSfxPlayer.play(this, UiSfxPlayer.Sfx.BACK); closeModal(); });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(8);
        card.addView(close, clp);
        showModalCard(card, 560);
    }

    private void renderUpdatesSection(LinearLayout col) {
        col.addView(th.sectionHeader(this, t("ACTUALIZACIONES (GITHUB RELEASES)", "UPDATES (GITHUB RELEASES)")));
        String curVer = "v" + BuildConfig.VERSION_TAG;
        String statusTxt;
        int statusColor = th.textMuted;
        if (checkingUpdates) {
            statusTxt = t("Consultando github.com/xGowther2102/PMC2Android...", "Checking github.com/xGowther2102/PMC2Android...");
            statusColor = th.accent2;
        } else if (lastUpdateResult == null) {
            statusTxt = t("Pulsa Buscar ahora para comprobar nuevas versiones.", "Tap Check now to look for new releases.");
        } else if (!lastUpdateResult.ok) {
            statusTxt = lastUpdateResult.errorMsg;
            statusColor = th.warn;
        } else if (lastUpdateResult.updateAvailable) {
            statusTxt = t("Nueva version disponible: ", "New version available: ") + lastUpdateResult.latestTag
                + (lastUpdateResult.releaseTitle.isEmpty() ? "" : (" - " + lastUpdateResult.releaseTitle));
            statusColor = th.ok;
        } else {
            statusTxt = t("Tienes la ultima version publicada (", "You are on the latest release (")
                + lastUpdateResult.latestTag + ").";
            statusColor = th.ok;
        }

        TextView st = new TextView(this);
        st.setText(t("Version instalada: ", "Installed version: ") + curVer + "\n" + statusTxt);
        st.setTextColor(statusColor);
        st.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
        st.setPadding(dp(10), dp(8), dp(10), dp(8));
        st.setBackground(th.boxRounded(th.panelAlt, th.border, Math.max(1, dp(1)), dp(2)));
        col.addView(st);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(8);

        TextView checkBtn = th.actionButton(this,
            checkingUpdates ? t("BUSCANDO...", "CHECKING...") : t("BUSCAR AHORA", "CHECK NOW"), true);
        checkBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
        checkBtn.setOnClickListener(v -> {
            if (!checkingUpdates && !downloadingUpdate) checkForUpdates(true);
        });
        btnRow.addView(checkBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView ghBtn = th.actionButton(this, t("VER EN GITHUB", "OPEN GITHUB"), false);
        ghBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
        ghBtn.setOnClickListener(v -> {
            String url = (lastUpdateResult != null && !lastUpdateResult.pageUrl.isEmpty())
                ? lastUpdateResult.pageUrl : UpdateChecker.RELEASES_URL;
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
            catch (Throwable ignored) {}
        });
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        gLp.leftMargin = dp(8);
        btnRow.addView(ghBtn, gLp);
        col.addView(btnRow, brLp);

        if (lastUpdateResult != null && lastUpdateResult.ok && lastUpdateResult.updateAvailable && lastUpdateResult.hasApkAsset) {
            TextView dlBtn = th.actionButton(this,
                downloadingUpdate
                    ? t("CANCELAR DESCARGA", "CANCEL DOWNLOAD")
                    : t("DESCARGAR E INSTALAR APK", "DOWNLOAD & INSTALL APK"),
                !downloadingUpdate);
            dlBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
            dlBtn.setOnClickListener(v -> {
                if (downloadingUpdate) {
                    cancelUpdateDownload = true;
                } else {
                    startUpdateDownload(lastUpdateResult);
                }
            });
            LinearLayout.LayoutParams dlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlLp.topMargin = dp(8);
            col.addView(dlBtn, dlLp);
        }

        if (downloadingUpdate) {
            ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            pb.setMax(100);
            pb.setProgress(updateProgressPct);
            LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pbLp.topMargin = dp(8);
            col.addView(pb, pbLp);
            addNote(col, updateProgressLabel);
        }

        if (Build.VERSION.SDK_INT >= 33 && !UpdateNotifier.hasPermission(this)) {
            TextView permBtn = th.actionButton(this, t("ACTIVAR AVISOS DE UPDATE", "ENABLE UPDATE ALERTS"), false);
            permBtn.setPadding(dp(10), dp(7), dp(10), dp(7));
            permBtn.setOnClickListener(v -> requestPermissions(
                new String[]{ android.Manifest.permission.POST_NOTIFICATIONS }, 7001));
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pLp.topMargin = dp(8);
            col.addView(permBtn, pLp);
        }

        if (lastUpdateResult != null && lastUpdateResult.ok && !lastUpdateResult.notes.isEmpty()) {
            col.addView(th.sectionHeader(this, t("NOTAS DE LA RELEASE", "RELEASE NOTES")));
            LinearLayout notesCard = filesCard(th.accent2);
            TextView previewTv = new TextView(this);
            previewTv.setText(MarkdownRenderer.toPlainPreview(lastUpdateResult.notes));
            previewTv.setTextColor(th.textMuted);
            previewTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
            previewTv.setMaxLines(2);
            previewTv.setEllipsize(TextUtils.TruncateAt.END);
            previewTv.setLineSpacing(dp(2), 1.08f);
            notesCard.addView(previewTv);

            TextView whatsNewBtn = th.actionButton(this,
                t("QUÉ HAY DE NUEVO", "WHAT'S NEW"), true);
            whatsNewBtn.setPadding(dp(10), dp(7), dp(10), dp(7));
            whatsNewBtn.setOnClickListener(v -> showReleaseNotesModal(lastUpdateResult));
            LinearLayout.LayoutParams wnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wnLp.topMargin = dp(8);
            notesCard.addView(whatsNewBtn, wnLp);
            col.addView(notesCard);
        } else {
            col.addView(th.sectionHeader(this, t("REPOSITORIO", "REPOSITORY")));
            addNote(col, UpdateChecker.REPO_URL + "\n"
                + t("Descargas verificadas por tamano, cabecera APK y SHA-256 cuando esta disponible.",
                    "Downloads are verified by size, APK header, and SHA-256 when provided."));
        }
    }

    private void checkForUpdates(boolean manual) {
        if (checkingUpdates) return;
        checkingUpdates = true;
        if (activeTab == TAB_INFO && infoCat == INFO_CAT_UPDATES) renderInfoDetail(false);
        worker.execute(() -> {
            final UpdateChecker.Result res = UpdateChecker.checkLatest(BuildConfig.VERSION_TAG, es());
            mainHandler.post(() -> {
                checkingUpdates = false;
                lastUpdateResult = res;
                if (res.ok && res.updateAvailable) {
                    UpdateNotifier.postUpdateNotification(this, res, es());
                }
                refreshTopBarState();
                if (activeTab == TAB_INFO) {
                    if (infoRailItems.size() > INFO_CAT_UPDATES) {
                        infoRailItems.get(INFO_CAT_UPDATES).setText(res.ok && res.updateAvailable
                            ? t("ACTUALIZACIONES \u25CF", "UPDATES \u25CF") : t("ACTUALIZACIONES", "UPDATES"));
                    }
                    if (infoCat == 0 || infoCat == INFO_CAT_UPDATES) renderInfoDetail(false);
                }
                if (manual) {
                    String msg = !res.ok ? res.errorMsg
                        : (res.updateAvailable ? (t("Actualizacion disponible: ", "Update available: ") + res.latestTag)
                            : t("Estas al dia.", "You are up to date."));
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void startUpdateDownload(UpdateChecker.Result res) {
        if (res == null || !res.hasApkAsset || downloadingUpdate) return;
        downloadingUpdate = true;
        cancelUpdateDownload = false;
        updateProgressPct = 0;
        updateProgressLabel = t("Iniciando descarga...", "Starting download...");
        if (activeTab == TAB_INFO && infoCat == INFO_CAT_UPDATES) renderInfoDetail(false);
        final File out = new File(ApkFileProvider.getUpdatesDir(this),
            res.apkFileName.isEmpty() ? "pmc2android-update.apk" : res.apkFileName);
        worker.execute(() -> {
            try {
                File apk = UpdateChecker.downloadApk(res.downloadUrl, out, res.apkSizeBytes, res.apkSha256,
                    new UpdateChecker.DownloadListener() {
                        @Override public void onProgress(long dl, long tot) {
                            int pct = (tot > 0) ? (int) Math.min(100L, (dl * 100L) / tot) : 0;
                            String lbl = (tot > 0)
                                ? String.format(Locale.US, "%d%% (%.1f / %.1f MB)", pct, dl / 1048576.0, tot / 1048576.0)
                                : String.format(Locale.US, "%.1f MB", dl / 1048576.0);
                            mainHandler.post(() -> {
                                updateProgressPct = pct;
                                updateProgressLabel = lbl;
                                if (activeTab == TAB_INFO && infoCat == INFO_CAT_UPDATES) renderInfoDetail(false);
                            });
                        }
                        @Override public boolean isCancelled() { return cancelUpdateDownload; }
                    });
                mainHandler.post(() -> {
                    downloadingUpdate = false;
                    if (apk != null && apk.isFile()) installDownloadedApk(apk);
                    if (activeTab == TAB_INFO && infoCat == INFO_CAT_UPDATES) renderInfoDetail(false);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    downloadingUpdate = false;
                    Toast.makeText(this, t("Error al descargar: ", "Download error: ") + e.getMessage(),
                        Toast.LENGTH_LONG).show();
                    if (activeTab == TAB_INFO && infoCat == INFO_CAT_UPDATES) renderInfoDetail(false);
                });
            }
        });
    }

    private void installDownloadedApk(File apk) {
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(this, t("Permite instalar apps de esta fuente y pulsa de nuevo.",
                "Allow installing unknown apps from here and try again."), Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())));
            } catch (Throwable ignored) {}
            return;
        }
        try {
            Uri uri = ApkFileProvider.getUriForFile(this, apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable e) {
            Toast.makeText(this, t("No se pudo abrir el instalador: ", "Could not open installer: ") + e.getMessage(),
                Toast.LENGTH_LONG).show();
        }
    }

    private void showGlossaryModal(String initialCat) {
        UiSfxPlayer.play(this, UiSfxPlayer.Sfx.CONFIRM);
        LinearLayout card = modalShell(t("REFERENCIA TÉCNICA", "TECHNICAL REFERENCE"), t("GLOSARIO", "GLOSSARY"));
        ScrollView sv = new ScrollView(this);
        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        addGlossaryFilterBar(card, listBox, initialCat);
        sv.addView(listBox);
        card.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220)));

        TextView close = th.actionButton(this, t("CERRAR", "CLOSE"), false);
        close.setOnClickListener(v -> { UiSfxPlayer.play(this, UiSfxPlayer.Sfx.BACK); closeModal(); });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = dp(10);
        card.addView(close, cLp);
        showModalCard(card, 560);
    }

    private void addGlossaryFilterBar(LinearLayout parent, LinearLayout listBox, String initialCat) {
        String[] cats = GraphicsGlossary.categories();
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.bottomMargin = dp(8);
        final TextView[] btns = new TextView[cats.length];
        for (int i = 0; i < cats.length; i++) {
            final int idx = i;
            final String cat = cats[i];
            TextView b = new TextView(this);
            b.setText(GraphicsGlossary.categoryLabel(cat, es()));
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
            b.setTypeface(Mc2Theme.fontBold(this));
            b.setGravity(Gravity.CENTER);
            b.setPadding(dp(7), dp(5), dp(7), dp(5));
            styleChip(b, cat.equals(initialCat));
            b.setClickable(true);
            b.setFocusable(true);
            b.setOnClickListener(v -> {
                for (int k = 0; k < btns.length; k++) styleChip(btns[k], k == idx);
                UiSfxPlayer.play(this, UiSfxPlayer.Sfx.MOVE);
                populateGlossaryList(listBox, cat);
            });
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) ilp.leftMargin = dp(4);
            bar.addView(b, ilp);
            btns[i] = b;
        }
        parent.addView(bar, bLp);
        populateGlossaryList(listBox, initialCat);
    }

    private void populateGlossaryList(LinearLayout listBox, String cat) {
        listBox.removeAllViews();
        for (GraphicsGlossary.Term tm : GraphicsGlossary.filter(cat)) {
            TextView tt = new TextView(this);
            tt.setText(t(tm.titleEs, tm.titleEn));
            tt.setTextColor(th.accent2);
            tt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.6f);
            tt.setTypeface(Mc2Theme.fontBold(this));
            listBox.addView(tt);

            TextView td = new TextView(this);
            td.setText(t(tm.descEs, tm.descEn));
            td.setTextColor(th.textMuted);
            td.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.6f);
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dLp.bottomMargin = dp(7);
            listBox.addView(td, dLp);
            listBox.addView(th.dividerH(this));
        }
    }

    private void showArgsModal() {
        LinearLayout card = modalShell(t("RENDIMIENTO", "PERFORMANCE"), t("ARGUMENTOS DE ARRANQUE", "LAUNCH ARGUMENTS"));
        EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setText(cfg.launchArgs != null ? cfg.launchArgs : "");
        et.setTextColor(th.ivory);
        et.setHint("-skipintro");
        et.setHintTextColor(th.textMuted);
        et.setTypeface(Typeface.MONOSPACE);
        et.setBackground(th.boxRounded(th.panelAlt, th.border, Math.max(1, dp(1)), dp(2)));
        et.setPadding(dp(10), dp(8), dp(10), dp(8));
        card.addView(et);

        LinearLayout presets = new LinearLayout(this);
        presets.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.topMargin = dp(8);
        String[] flags = { "-skipintro", "-nosound", "-nomovies", "-window" };
        for (int i = 0; i < flags.length; i++) {
            final String fl = flags[i];
            TextView b = th.actionButton(this, fl, false);
            b.setPadding(dp(6), dp(6), dp(6), dp(6));
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f);
            b.setOnClickListener(v -> {
                String cur = et.getText().toString().trim();
                if (cur.contains(fl)) cur = cur.replace(fl, "").replaceAll("\\s+", " ").trim();
                else cur = (cur + " " + fl).trim();
                et.setText(cur);
            });
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) flp.leftMargin = dp(4);
            presets.addView(b, flp);
        }
        card.addView(presets, pLp);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.topMargin = dp(12);
        TextView cancel = th.actionButton(this, t("CANCELAR", "CANCEL"), false);
        cancel.setOnClickListener(v -> { UiSfxPlayer.play(this, UiSfxPlayer.Sfx.BACK); closeModal(); });
        actions.addView(cancel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView save = th.actionButton(this, t("GUARDAR", "SAVE"), true);
        save.setOnClickListener(v -> {
            cfg.launchArgs = et.getText().toString().trim();
            cfg.save(this);
            UiSfxPlayer.play(this, UiSfxPlayer.Sfx.CONFIRM);
            closeModal();
            if (activeTab == TAB_SETTINGS && settingsCat == 1) renderSettingsDetail(false);
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sLp.leftMargin = dp(8);
        actions.addView(save, sLp);
        card.addView(actions, aLp);
        showModalCard(card, 480);
    }

    private String buildExportDeviceSummary() {
        GpuTierDetector.HardwareInfo hw = GpuTierDetector.detect(this);
        return "app=PMC2Android v" + BuildConfig.VERSION_TAG
            + "\ndevice=" + Build.MANUFACTURER + " " + Build.MODEL
            + "\nandroid=" + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"
            + "\nabis=" + TextUtils.join(",", Build.SUPPORTED_ABIS)
            + "\nhw=" + hw.socName + " | " + hw.summaryLine()
            + "\ncfg=" + (cfg != null ? cfg.summary() : "")
            + "\ncheats=" + (cfg != null ? cfg.activeCheatsCount() : 0)
            + "\nmc2hook=" + (cfg != null ? cfg.mc2hookSummary() : "")
            + "\nsaf=" + (dataReady ? "READY" : "SETUP") + " | " + GameDataManager.selectedFolderLabel(this);
    }

    private void exportAndShareLogsZip() {
        Toast.makeText(this, t("Generando paquete .zip...", "Building .zip bundle..."), Toast.LENGTH_SHORT).show();
        final String extra = buildExportDeviceSummary();
        worker.execute(() -> {
            final File zip = CrashReporter.exportLogBundleZip(getApplicationContext(), extra);
            mainHandler.post(() -> {
                if (zip != null && zip.isFile()) {
                    boolean ok = CrashReporter.shareLogBundle(MainActivity.this, zip);
                    if (!ok) {
                        Toast.makeText(this, t("No se pudo compartir ", "Could not share ") + zip.getName(),
                            Toast.LENGTH_SHORT).show();
                    }
                } else {
                    Toast.makeText(this, t("Error al crear el .zip de logs", "Failed to build log .zip"),
                        Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void checkPendingCrashAsync() {
        worker.execute(() -> {
            final CrashReporter.PendingCrash pc = CrashReporter.checkPendingCrash(getApplicationContext());
            if (pc == null) return;
            mainHandler.post(() -> {
                if (crashPromptShown || isFinishing()) return;
                if (modalOverlay != null && modalOverlay.getVisibility() == View.VISIBLE) return;
                crashPromptShown = true;
                showPendingCrashModal(pc);
            });
        });
    }

    private void showPendingCrashModal(CrashReporter.PendingCrash pc) {
        LinearLayout card = modalShell(t("DIAGNÓSTICO DE CIERRE", "CRASH DIAGNOSTICS"),
            pc.title != null && !pc.title.isEmpty() ? pc.title : t("CRASH DETECTADO", "CRASH DETECTED"));
        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText((pc.summary != null ? pc.summary + "\n\n" : "")
            + (pc.fullReport != null ? pc.fullReport : ""));
        tv.setTextColor(th.text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f);
        tv.setTypeface(Typeface.MONOSPACE);
        sv.addView(tv);
        card.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(190)));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(10);

        TextView bShare = th.actionButton(this, t("COMPARTIR .ZIP", "SHARE .ZIP"), true);
        bShare.setOnClickListener(v -> exportAndShareLogsZip());
        row.addView(bShare, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView bLog = th.actionButton(this, t("VER LOG", "VIEW LOG"), false);
        bLog.setOnClickListener(v -> { closeModal(); showLogsModal(); });
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lLp.leftMargin = dp(6);
        row.addView(bLog, lLp);

        TextView bDis = th.actionButton(this, t("DESCARTAR", "DISMISS"), false);
        bDis.setOnClickListener(v -> {
            CrashReporter.dismissPendingCrash(this);
            closeModal();
            if (activeTab == TAB_FILES && filesCat == 2) renderFilesDetail(false);
            else if (activeTab == TAB_INFO && infoCat == INFO_CAT_LOGS) renderInfoDetail(false);
        });
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dLp.leftMargin = dp(6);
        row.addView(bDis, dLp);
        card.addView(row, rlp);
        showModalCard(card, 560);
    }

    private void showLogsModal() {
        LinearLayout card = modalShell(t("DIAGNÓSTICO", "DIAGNOSTICS"), t("LOGS Y CRASH REPORT", "LOGS & CRASH REPORT"));
        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(t("Cargando logs...", "Loading logs..."));
        tv.setTextColor(th.text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f);
        tv.setTypeface(Typeface.MONOSPACE);
        sv.addView(tv);
        card.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220)));

        final String[] exported = { "" };
        worker.execute(() -> {
            exported[0] = CrashReporter.readDiagnosticTail(this, 24000);
            mainHandler.post(() -> tv.setText(exported[0] == null || exported[0].isEmpty()
                ? t("Sin logs disponibles todavía.", "No logs available yet.") : exported[0]));
        });

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = dp(10);

        TextView expZip = th.actionButton(this, t("GUARDAR .ZIP", "SAVE .ZIP"), true);
        expZip.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/zip");
            i.putExtra(Intent.EXTRA_TITLE, "mc2_logs_bundle.zip");
            try { startActivityForResult(i, REQ_EXPORT_LOGS); }
            catch (Exception e) { Toast.makeText(this, e.getMessage(), Toast.LENGTH_SHORT).show(); }
            closeModal();
        });
        row.addView(expZip, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView shareZip = th.actionButton(this, t("COMPARTIR .ZIP", "SHARE .ZIP"), false);
        shareZip.setOnClickListener(v -> exportAndShareLogsZip());
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sLp.leftMargin = dp(6);
        row.addView(shareZip, sLp);

        TextView cl = th.actionButton(this, t("CERRAR", "CLOSE"), false);
        cl.setOnClickListener(v -> { UiSfxPlayer.play(this, UiSfxPlayer.Sfx.BACK); closeModal(); });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f);
        cLp.leftMargin = dp(6);
        row.addView(cl, cLp);
        card.addView(row, rLp);
        showModalCard(card, 600);
    }

    // ------------------------------------------------------------------ Reusable UI builders

    private LinearLayout makeRail(int widthPx, String[] labels, int activeIdx,
                                  List<TextView> outItems, IntCb onSelect) {
        LinearLayout rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setPadding(dp(6), dp(6), dp(6), dp(6));
        rail.setBackground(th.box(th.panel, th.border, Math.max(1, dp(1))));
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView tv = new TextView(this);
            tv.setText(labels[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
            tv.setTypeface(Mc2Theme.fontBold(this));
            tv.setLetterSpacing(0.06f);
            tv.setPadding(dp(10), dp(10), dp(8), dp(10));
            tv.setClickable(true);
            tv.setFocusable(true);
            tv.setOnClickListener(v -> onSelect.onChange(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(4);
            rail.addView(tv, lp);
            outItems.add(tv);
        }
        updateRailSelection(outItems, activeIdx);
        return rail;
    }

    private void updateRailSelection(List<TextView> items, int activeIdx) {
        for (int i = 0; i < items.size(); i++) {
            TextView tv = items.get(i);
            boolean act = (i == activeIdx);
            tv.setTextColor(act ? th.accent : th.textMuted);
            tv.setBackground(act
                ? th.topAccentBorderBox(this, th.panelAlt, th.accent, th.accent, 2f)
                : th.focusableButtonBg(this, Color.TRANSPARENT, Color.TRANSPARENT, th.accent2, 0f));
        }
    }

    private LinearLayout filesCard(int topColor) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(12), dp(10), dp(12), dp(10));
        c.setBackground(th.topAccentBox(this, th.panelAlt, topColor));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        c.setLayoutParams(lp);
        return c;
    }

    private void addGlossaryBar(LinearLayout parent, String cat, String hint) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(10), dp(7), dp(10), dp(7));
        bar.setBackground(th.topAccentBorderBox(this, th.panelAlt, th.border, th.accent2, 2f));
        TextView ht = new TextView(this);
        ht.setText(hint);
        ht.setTextColor(th.textMuted);
        ht.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        bar.addView(ht, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView gb = th.actionButton(this, t("? GLOSARIO", "? GLOSSARY"), false);
        gb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        gb.setPadding(dp(10), dp(5), dp(10), dp(5));
        gb.setOnClickListener(v -> showGlossaryModal(cat));
        bar.addView(gb);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(4);
        parent.addView(bar, lp);
    }

    private interface IntCb { void onChange(int val); }

    private void addChoiceRow(LinearLayout parent, String label, String desc,
                              String[] items, int selectedIdx, IntCb cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(th.text);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.4f);
        lbl.setTypeface(Mc2Theme.fontMedium(this));
        left.addView(lbl);
        if (desc != null && !desc.isEmpty()) {
            TextView d = new TextView(this);
            d.setText(desc);
            d.setTextColor(th.textMuted);
            d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f);
            left.addView(d);
        }
        row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        final TextView[] btns = new TextView[items.length];
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            TextView b = new TextView(this);
            b.setText(items[i]);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.6f);
            b.setTypeface(Mc2Theme.fontBold(this));
            b.setGravity(Gravity.CENTER);
            b.setPadding(dp(9), dp(6), dp(9), dp(6));
            styleChip(b, i == selectedIdx);
            b.setClickable(true);
            b.setFocusable(true);
            b.setOnClickListener(v -> {
                for (int k = 0; k < btns.length; k++) styleChip(btns[k], k == idx);
                if (items.length == 2) {
                    UiSfxPlayer.play(this, idx == 1 ? UiSfxPlayer.Sfx.TOGGLE_ON : UiSfxPlayer.Sfx.TOGGLE_OFF);
                } else {
                    UiSfxPlayer.play(this, UiSfxPlayer.Sfx.MOVE);
                }
                cb.onChange(idx);
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) blp.leftMargin = dp(4);
            chips.addView(b, blp);
            btns[i] = b;
        }
        row.addView(chips);
        parent.addView(row);
        parent.addView(th.dividerH(this));
    }

    private void styleChip(TextView tv, boolean sel) {
        tv.setTextColor(sel ? th.accentText : th.textMuted);
        tv.setBackground(sel
            ? th.focusableButtonBg(this, th.accent, th.accent, th.ivory, 2f)
            : th.focusableButtonBg(this, th.panelAlt, th.border, th.accent2, 2f));
    }

    private void addSeekRow(LinearLayout parent, String label, int current,
                            int min, int max, int step, String unit, IntCb cb) {
        addSeekRow(parent, label, null, current, min, max, step, unit, cb);
    }

    private void addSeekRow(LinearLayout parent, String label, String desc, int current,
                            int min, int max, int step, String unit, IntCb cb) {
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(0, dp(6), 0, dp(2));
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(th.text);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.4f);
        lbl.setTypeface(Mc2Theme.fontMedium(this));
        left.addView(lbl);
        if (desc != null && !desc.isEmpty()) {
            TextView d = new TextView(this);
            d.setText(desc);
            d.setTextColor(th.textMuted);
            d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f);
            left.addView(d);
        }
        top.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView valTv = new TextView(this);
        valTv.setText(current + unit);
        valTv.setTextColor(th.accent);
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f);
        valTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.leftMargin = dp(8);
        top.addView(valTv, vlp);
        parent.addView(top);

        SeekBar sb = new SeekBar(this);
        sb.setMax((max - min) / step);
        sb.setProgress(Math.max(0, Math.min(sb.getMax(), (current - min) / step)));
        sb.setProgressTintList(ColorStateList.valueOf(th.accent));
        sb.setThumbTintList(ColorStateList.valueOf(th.accent));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) {
                int v = min + p * step;
                valTv.setText(v + unit);
                cb.onChange(v);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        parent.addView(sb);
        parent.addView(th.dividerH(this));
    }

    private void addActionRow(LinearLayout parent, String label, String btnLabel, boolean primary, Runnable onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(th.text);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f);
        lbl.setTypeface(Typeface.MONOSPACE);
        row.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView btn = th.actionButton(this, btnLabel, primary);
        btn.setPadding(dp(12), dp(7), dp(12), dp(7));
        btn.setOnClickListener(v -> onClick.run());
        row.addView(btn);
        parent.addView(row);
        parent.addView(th.dividerH(this));
    }

    private void addNote(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(th.textMuted);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        tv.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        parent.addView(tv, lp);
    }

    // ------------------------------------------------------------------ Gamepad + Stick Navigation

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        int action = event.getAction();
        boolean modalOpen = modalOverlay != null && modalOverlay.getVisibility() == View.VISIBLE;

        if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            if (remapCaptureGameKey != 0) {
                if (GamepadUtils.isRealGamepadEvent(event)) {
                    int phys = (code == KeyEvent.KEYCODE_BACK) ? KeyEvent.KEYCODE_BUTTON_SELECT : code;
                    if (GamepadRemapper.isSupportedButtonKey(phys)) {
                        GamepadRemapper.assignPhysicalToAction(this, remapCaptureGameKey, phys);
                        remapCaptureGameKey = 0;
                        UiSfxPlayer.play(this, UiSfxPlayer.Sfx.TROPHY);
                        closeModal();
                        refreshPadRemapList();
                        return true;
                    }
                } else if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                    remapCaptureGameKey = 0;
                    UiSfxPlayer.play(this, UiSfxPlayer.Sfx.BACK);
                    closeModal();
                    return true;
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_BUTTON_B || code == KeyEvent.KEYCODE_ESCAPE) {
                handleBackAction();
                return true;
            }
            if (modalOpen) {
                if (code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1
                        || code == KeyEvent.KEYCODE_BUTTON_L2 || code == KeyEvent.KEYCODE_BUTTON_R2
                        || code == KeyEvent.KEYCODE_BUTTON_START) {
                    return true;
                }
            } else {
                if (code == KeyEvent.KEYCODE_BUTTON_L1) { switchTab((activeTab + TAB_COUNT - 1) % TAB_COUNT, true); return true; }
                if (code == KeyEvent.KEYCODE_BUTTON_R1) { switchTab((activeTab + 1) % TAB_COUNT, true); return true; }
                if (code == KeyEvent.KEYCODE_BUTTON_L2 || code == KeyEvent.KEYCODE_BUTTON_R2) {
                    int delta = (code == KeyEvent.KEYCODE_BUTTON_R2) ? 1 : -1;
                    if (activeTab == TAB_SETTINGS) {
                        settingsCat = (settingsCat + 5 + delta) % 5;
                        updateRailSelection(settingsRailItems, settingsCat);
                        UiSfxPlayer.play(this, UiSfxPlayer.Sfx.MOVE);
                        renderSettingsDetail(true);
                        return true;
                    } else if (activeTab == TAB_FILES) {
                        filesCat = (filesCat + 3 + delta) % 3;
                        updateRailSelection(filesRailItems, filesCat);
                        UiSfxPlayer.play(this, UiSfxPlayer.Sfx.MOVE);
                        renderFilesDetail(true);
                        return true;
                    } else if (activeTab == TAB_INFO) {
                        infoCat = (infoCat + INFO_CAT_COUNT + delta) % INFO_CAT_COUNT;
                        updateRailSelection(infoRailItems, infoCat);
                        UiSfxPlayer.play(this, UiSfxPlayer.Sfx.MOVE);
                        renderInfoDetail(true);
                        return true;
                    }
                }
                if (code == KeyEvent.KEYCODE_BUTTON_START) { triggerPlayOrSelectData(); return true; }
            }

            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                View f = getCurrentFocus();
                if (f instanceof SeekBar) {
                    SeekBar sb = (SeekBar) f;
                    int np = Math.max(0, Math.min(sb.getMax(), sb.getProgress() + (code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1)));
                    sb.setProgress(np);
                    return true;
                }
            }
            if (code == KeyEvent.KEYCODE_BUTTON_A || code == KeyEvent.KEYCODE_DPAD_CENTER
                    || code == KeyEvent.KEYCODE_ENTER) {
                View f = getCurrentFocus();
                if (f != null && !(f instanceof SeekBar) && !(f instanceof EditText)) {
                    f.performClick();
                    return true;
                } else if (f == null && !modalOpen && heroPlayBtn != null) {
                    heroPlayBtn.requestFocus();
                    return true;
                }
            }
        }

        boolean handled = super.dispatchKeyEvent(event);
        if (modalOpen && lastModalView != null) {
            View nf = getCurrentFocus();
            if (nf == null || !isDescendant(lastModalView, nf)) {
                focusFirstIn(lastModalView);
            }
        }
        return handled;
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if ((event.getSource() & InputDevice.SOURCE_JOYSTICK) != 0 && event.getAction() == MotionEvent.ACTION_MOVE) {
            float lx = event.getAxisValue(MotionEvent.AXIS_X);
            float ly = event.getAxisValue(MotionEvent.AXIS_Y);
            float hx = event.getAxisValue(MotionEvent.AXIS_HAT_X);
            float hy = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
            float ax = Math.abs(hx) > Math.abs(lx) ? hx : lx;
            float ay = Math.abs(hy) > Math.abs(ly) ? hy : ly;

            int newDir = 0;
            if (Math.abs(ax) >= 0.55f || Math.abs(ay) >= 0.55f) {
                if (Math.abs(ay) >= Math.abs(ax)) newDir = ay > 0 ? 2 : 1;
                else newDir = ax > 0 ? 4 : 3;
            } else if (stickDir != 0 && (Math.abs(ax) >= 0.35f || Math.abs(ay) >= 0.35f)) {
                newDir = stickDir;
            }

            if (newDir != stickDir) {
                stickDir = newDir;
                mainHandler.removeCallbacks(stickRepeatTask);
                if (stickDir != 0) {
                    injectDpadForStickDir(stickDir);
                    nextStickRepeatMs = SystemClock.uptimeMillis() + 280L;
                    mainHandler.postDelayed(stickRepeatTask, 280L);
                }
            }

            // Right stick smooth scroll on active ScrollView
            float ry = event.getAxisValue(MotionEvent.AXIS_RZ);
            if (Math.abs(ry) < 0.05f) ry = event.getAxisValue(MotionEvent.AXIS_RY);
            if (Math.abs(ry) >= 0.35f) {
                ScrollView sv = activeScrollView();
                if (sv != null) sv.smoothScrollBy(0, (int) (ry * dp(24)));
            }
            return true;
        }
        return super.dispatchGenericMotionEvent(event);
    }

    private ScrollView activeScrollView() {
        if (activeTab == TAB_SETTINGS) return settingsSv;
        if (activeTab == TAB_FILES) return filesSv;
        if (activeTab == TAB_INFO) return infoSv;
        if (activeTab == TAB_PAD) return padSv;
        return null;
    }

    private void injectDpadForStickDir(int dir) {
        int kc = dir == 1 ? KeyEvent.KEYCODE_DPAD_UP
            : (dir == 2 ? KeyEvent.KEYCODE_DPAD_DOWN
            : (dir == 3 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT));
        dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, kc));
        dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, kc));
    }

    private static boolean isDescendant(View root, View child) {
        View cur = child;
        while (cur != null) {
            if (cur == root) return true;
            if (!(cur.getParent() instanceof View)) break;
            cur = (View) cur.getParent();
        }
        return false;
    }

    private static boolean focusFirstIn(View v) {
        if (v == null) return false;
        if (v.isFocusable() && v.getVisibility() == View.VISIBLE && !(v instanceof ViewGroup)) {
            return v.requestFocus();
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (focusFirstIn(vg.getChildAt(i))) return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ Data / Mods / Launch

    private void runSelfCheck() {
        worker.execute(() -> {
            if (Native.LOADED) PortDebug.life("Native runtime: " + Native.version());
            else PortDebug.error("BOOT", "Native no cargado: " + Native.loadError());
        });
    }

    private void validateData() {
        final Uri tree = GameDataManager.loadTree(this);
        if (tree == null) {
            dataReady = false;
            lastReport = null;
            refreshTopBarState();
            if (activeTab == TAB_PLAY) renderActiveTab(false, activeTab);
            else if (activeTab == TAB_FILES) renderFilesDetail(false);
            return;
        }
        worker.execute(() -> {
            try {
                final GameDataManager.Report report = GameDataManager.validate(this, tree);
                mainHandler.post(() -> {
                    lastReport = report;
                    dataReady = report.ready && Native.LOADED;
                    refreshTopBarState();
                    if (activeTab == TAB_PLAY) renderActiveTab(false, activeTab);
                    else if (activeTab == TAB_FILES) renderFilesDetail(false);
                    if (pendingAutostart && dataReady) {
                        pendingAutostart = false;
                        startGame();
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    dataReady = false;
                    lastReport = null;
                    refreshTopBarState();
                });
            }
        });
    }

    private void triggerPlayOrSelectData() {
        if (dataReady && Native.LOADED) {
            UiSfxPlayer.play(this, UiSfxPlayer.Sfx.LAUNCH);
            startGame();
        } else {
            UiSfxPlayer.play(this, UiSfxPlayer.Sfx.ALERT);
            filesCat = 0;
            switchTab(TAB_FILES, false);
            openTreePicker();
        }
    }

    private void launchBackupZip() {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/zip");
        i.putExtra(Intent.EXTRA_TITLE, "mc2_saves_backup.zip");
        try { startActivityForResult(i, REQ_BACKUP_ZIP); }
        catch (Exception e) { Toast.makeText(this, t("Sin selector disponible", "No picker available"), Toast.LENGTH_SHORT).show(); }
    }

    private void launchRestoreZip() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/zip");
        try { startActivityForResult(i, REQ_RESTORE_ZIP); }
        catch (Exception e) { Toast.makeText(this, t("Sin selector disponible", "No picker available"), Toast.LENGTH_SHORT).show(); }
    }

    private void launchImportModZip() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/zip");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
        try { startActivityForResult(i, REQ_IMPORT_MOD_ZIP); }
        catch (Exception e) { Toast.makeText(this, t("Sin selector disponible", "No picker available"), Toast.LENGTH_SHORT).show(); }
    }

    private void openTreePicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(i, REQ_TREE); }
        catch (Exception e) { Toast.makeText(this, t("Sin selector de carpetas", "No folder picker"), Toast.LENGTH_SHORT).show(); }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();

        if (requestCode == REQ_TREE) {
            GameDataManager.saveTree(this, uri);
            modsScannedForTree = false;
            lastModsTreeStr = "";
            PortDebug.data("Carpeta elegida: " + GameDataManager.selectedFolderLabel(this));
            validateData();
            scanModsAsync(true);
        } else if (requestCode == REQ_BACKUP_ZIP) {
            worker.execute(() -> {
                String msg = LauncherDialogs.backupSavesToZip(this, uri);
                mainHandler.post(() -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show());
            });
        } else if (requestCode == REQ_RESTORE_ZIP) {
            worker.execute(() -> {
                String msg = LauncherDialogs.restoreSavesFromZip(this, uri);
                mainHandler.post(() -> {
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                    if (activeTab == TAB_FILES) renderFilesDetail(false);
                });
            });
        } else if (requestCode == REQ_IMPORT_MOD_ZIP) {
            final Uri tree = GameDataManager.loadTree(this);
            final String finalName = ModManager.queryDisplayName(this, uri);
            Toast.makeText(this, t("Importando mod desde ZIP...", "Importing mod ZIP..."), Toast.LENGTH_SHORT).show();
            worker.execute(() -> {
                String msg = ModManager.importZipMod(this, tree, uri, finalName, null);
                mainHandler.post(() -> {
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                    modsScannedForTree = false;
                    scanModsAsync(true);
                });
            });
        } else if (requestCode == REQ_EXPORT_LOGS) {
            final String extra = buildExportDeviceSummary();
            worker.execute(() -> {
                String msg;
                File zip = CrashReporter.exportLogBundleZip(getApplicationContext(), extra);
                if (zip == null || !zip.isFile()) {
                    msg = t("No se pudo generar el .zip de logs", "Could not build log .zip");
                } else {
                    try (java.io.FileInputStream fis = new java.io.FileInputStream(zip);
                         OutputStream os = getContentResolver().openOutputStream(uri)) {
                        if (os != null) {
                            byte[] buf = new byte[16384];
                            int n;
                            while ((n = fis.read(buf)) > 0) os.write(buf, 0, n);
                        }
                        msg = t("Paquete .zip guardado correctamente", "Log .zip saved successfully");
                    } catch (Exception e) {
                        msg = "Error: " + e.getMessage();
                    }
                }
                final String fm = msg;
                mainHandler.post(() -> Toast.makeText(this, fm, Toast.LENGTH_SHORT).show());
            });
        }
    }

    private void startGame() {
        final Uri tree = GameDataManager.loadTree(this);
        if (!Native.LOADED || !dataReady || tree == null) {
            Toast.makeText(this, t("Seleccionar primero la carpeta del juego", "Select the game folder first"), Toast.LENGTH_LONG).show();
            return;
        }
        MenuBgmPlayer.pause();
        PortDebug.test("NIVEL 1 superado · arranque autorizado");
        Intent i = new Intent(this, GameActivity.class);
        i.setData(tree);
        startActivity(i);
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }
}
