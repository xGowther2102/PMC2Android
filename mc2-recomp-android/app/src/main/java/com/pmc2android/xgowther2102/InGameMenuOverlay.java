package com.pmc2android.xgowther2102;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * Menú in-game estilo Steam Deck con paridad completa de PP4DAndroid (Back Menu + Quick Menu)
 * adaptado a Midnight Club II: VelocityPad, editor en vivo, swap Nintendo, tema live,
 * métricas diagnósticas y accesos rápidos de MC2HOOK.
 */
public final class InGameMenuOverlay extends FrameLayout {
    public interface Listener {
        void onOverlayVisibilityChanged(boolean open);
        void onToggleTouchHud(boolean visible);
        void onToggleTouchMouse(boolean enabled);
        void onPerfChanged();
        void onTouchConfigChanged();
        void onOpenLayoutEditor();
        void onThemeChanged(Mc2Theme newTheme);
        void onWidescreenChanged();
        void onRemapChanged();
        void onMc2HookChanged();
        void onCheatsChanged();
        void onCheatAction(int actionId);
        void onPulseKey(int dikCode);
        void onOpenKeyboard();
        void onExportLogs();
        void onConfirmExit();
    }

    private static final int DIK_F1 = 0x3B;
    private static final int DIK_R = 0x13;

    private static final int STATE_HIDDEN = 0;
    private static final int STATE_BACK_DOCK = 1;
    private static final int STATE_QUICK_MENU = 2;
    private static final int STATE_EXIT_CONFIRM = 3;

    private static final int QTAB_PAD = 0;
    private static final int QTAB_SETTINGS = 1;
    private static final int QTAB_METRICS = 2;
    private static final int QTAB_ACTIONS = 3;
    private static final int QTAB_CHEATS = 4;
    private static final int QTAB_COUNT = 5;

    private static final DecelerateInterpolator UI_DECEL = new DecelerateInterpolator(1.7f);

    private GameConfig cfg;
    private final Listener listener;
    private Mc2Theme theme;
    private boolean showVelGuide = false;

    private int state = STATE_HIDDEN;
    private int quickTab = QTAB_PAD;
    private boolean quickLeft = true;
    private boolean touchVisible = true;
    private boolean mouseEnabled = false;
    private boolean gamepadConnected = false;
    private int insetL, insetT, insetR, insetB;
    private String lastTelemetry = "-- FPS";
    private String lastDiagSummary = "";

    private LinearLayout dockContainer;
    private LinearLayout backDock;
    private LinearLayout quickCard;
    private LinearLayout exitCard;

    private TextView dockPadBadge;
    private TextView dockHudBadge;
    private TextView dockCheatsBadge;
    private TextView quickSideBtn;
    private TextView quickMetaTv;
    private TextView quickSectionTitle;
    private final View[] tabRowRoots = new View[QTAB_COUNT];
    private final View[] tabRowBars = new View[QTAB_COUNT];
    private final TextView[] tabRowIcons = new TextView[QTAB_COUNT];
    private final TextView[] tabRowLabels = new TextView[QTAB_COUNT];
    private final TextView[] quickTabChips = new TextView[QTAB_COUNT];
    private FrameLayout quickBody;
    private TextView perfDiagTv;
    private TextView resumeRowView;
    private TextView exitCancelBtn;

    public InGameMenuOverlay(Context ctx, GameConfig cfg, Listener listener) {
        super(ctx);
        this.cfg = cfg;
        this.listener = listener;
        this.theme = Mc2Theme.byId(cfg != null ? cfg.uiTheme : Mc2Theme.ID_LA_NIGHT);
        this.quickLeft = cfg == null || !"right".equals(cfg.qmSide);

        setBackgroundColor(theme.scrimInGame());
        setVisibility(GONE);
        setClickable(true);
        setFocusable(true);
        setOnClickListener(v -> {
            if (state == STATE_BACK_DOCK || state == STATE_QUICK_MENU) {
                UiSfxPlayer.play(getContext(), UiSfxPlayer.Sfx.BACK);
                hideAll();
            } else if (state == STATE_EXIT_CONFIRM) {
                UiSfxPlayer.play(getContext(), UiSfxPlayer.Sfx.BACK);
                showBackDock();
            }
        });

        rebuildUi();
    }

    private String t(String esTxt, String enTxt) { return AppLang.t(esTxt, enTxt); }
    private int dp(float v) { return Mc2Theme.dp(getContext(), v); }
    private String promptPref() { return cfg != null ? cfg.padPrompts : "auto"; }

    public boolean isOpen() { return state != STATE_HIDDEN; }

    public void setConfig(GameConfig newCfg) {
        if (newCfg == null) return;
        this.cfg = newCfg;
        this.quickLeft = !"right".equals(newCfg.qmSide);
        this.theme = Mc2Theme.byId(newCfg.uiTheme);
        if (quickSideBtn != null) quickSideBtn.setText(quickLeft ? "L/R" : "R/L");
        refreshDockBadges();
    }

    public void setSafeInsets(int l, int t, int r, int b) {
        insetL = l; insetT = t; insetR = r; insetB = b;
        applySafeMargins();
    }

    public void syncTouchState(boolean touchVis, boolean mouseEn, boolean padConn) {
        this.touchVisible = touchVis;
        this.mouseEnabled = mouseEn;
        this.gamepadConnected = padConn;
        refreshDockBadges();
        if (state == STATE_QUICK_MENU && (quickTab == QTAB_PAD || quickTab == QTAB_ACTIONS)) {
            renderQuickTab(false);
        }
    }

    public void updateTelemetry(String text, String diagSummary) {
        lastTelemetry = (text != null && !text.isEmpty()) ? text : "-- FPS";
        if (diagSummary != null) lastDiagSummary = diagSummary;
        if (quickMetaTv != null) quickMetaTv.setText(lastTelemetry);
        if (perfDiagTv != null) {
            String body = lastTelemetry + "\n" + (lastDiagSummary.isEmpty()
                ? t("Esperando telemetria...", "Waiting for telemetry...") : lastDiagSummary);
            perfDiagTv.setText(body);
        }
    }

    public void openBackDock() {
        this.theme = Mc2Theme.byId(cfg != null ? cfg.uiTheme : Mc2Theme.ID_LA_NIGHT);
        setBackgroundColor(theme.scrimInGame());
        UiSfxPlayer.play(getContext(), UiSfxPlayer.Sfx.CONFIRM);
        showBackDock();
    }

    public void handleBack() {
        if (state == STATE_HIDDEN) openBackDock();
        else if (state == STATE_QUICK_MENU || state == STATE_EXIT_CONFIRM) {
            UiSfxPlayer.play(getContext(), UiSfxPlayer.Sfx.BACK);
            showBackDock();
        } else {
            UiSfxPlayer.play(getContext(), UiSfxPlayer.Sfx.BACK);
            hideAll();
        }
    }

    public boolean handleKeyEvent(KeyEvent event) {
        if (!isOpen() || event == null) return false;
        int code = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B
                    || code == KeyEvent.KEYCODE_ESCAPE) {
                handleBack();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                View f = findFocus();
                if (f instanceof SeekBar) {
                    SeekBar sb = (SeekBar) f;
                    int np = Math.max(0, Math.min(sb.getMax(), sb.getProgress() + (code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1)));
                    if (np != sb.getProgress()) sb.setProgress(np);
                    return true;
                }
            }
            if (code == KeyEvent.KEYCODE_BUTTON_A || code == KeyEvent.KEYCODE_DPAD_CENTER
                    || code == KeyEvent.KEYCODE_ENTER) {
                View f = findFocus();
                if (f != null && f != this && !(f instanceof SeekBar)) {
                    f.performClick();
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event) || true;
    }

    public void hideAll() {
        if (state == STATE_HIDDEN) return;
        state = STATE_HIDDEN;
        setVisibility(GONE);
        if (dockContainer != null) dockContainer.setVisibility(GONE);
        if (quickCard != null) quickCard.setVisibility(GONE);
        if (exitCard != null) exitCard.setVisibility(GONE);
        if (listener != null) listener.onOverlayVisibilityChanged(false);
    }

    private void showBackDock() {
        boolean wasHidden = (state == STATE_HIDDEN);
        state = STATE_BACK_DOCK;
        setVisibility(VISIBLE);
        if (exitCard != null) exitCard.setVisibility(GONE);
        if (quickCard != null) quickCard.setVisibility(GONE);
        if (dockContainer != null) dockContainer.setVisibility(VISIBLE);
        if (backDock != null) {
            backDock.setVisibility(VISIBLE);
            if (wasHidden) {
                backDock.setTranslationX(quickLeft ? -dp(36) : dp(36));
                backDock.setAlpha(0f);
                backDock.animate().translationX(0f).alpha(1f).setDuration(170L)
                    .setInterpolator(UI_DECEL).start();
            }
        }
        syncDockOrderAndGravity();
        refreshDockBadges();
        highlightDockRow(-1);
        bringToFront();
        if (wasHidden && listener != null) listener.onOverlayVisibilityChanged(true);
        post(() -> { if (resumeRowView != null) resumeRowView.requestFocus(); });
    }

    private void openQuickTab(int qtab) {
        boolean wasQuickOpen = (state == STATE_QUICK_MENU);
        quickTab = qtab;
        state = STATE_QUICK_MENU;
        setVisibility(VISIBLE);
        if (exitCard != null) exitCard.setVisibility(GONE);
        if (dockContainer != null) dockContainer.setVisibility(VISIBLE);
        if (backDock != null) backDock.setVisibility(VISIBLE);
        if (quickCard != null) {
            quickCard.setVisibility(VISIBLE);
            if (!wasQuickOpen) {
                quickCard.setTranslationX(quickLeft ? -dp(24) : dp(24));
                quickCard.setAlpha(0f);
                quickCard.animate().translationX(0f).alpha(1f).setDuration(155L)
                    .setInterpolator(UI_DECEL).start();
            }
        }
        syncDockOrderAndGravity();
        highlightDockRow(qtab);
        renderQuickTab(wasQuickOpen);
        UiSfxPlayer.play(getContext(), UiSfxPlayer.Sfx.TAB);
    }

    private void showExitConfirm() {
        state = STATE_EXIT_CONFIRM;
        setVisibility(VISIBLE);
        if (dockContainer != null) dockContainer.setVisibility(GONE);
        if (quickCard != null) quickCard.setVisibility(GONE);
        if (exitCard != null) {
            exitCard.setVisibility(VISIBLE);
            exitCard.setScaleX(0.94f); exitCard.setScaleY(0.94f); exitCard.setAlpha(0f);
            exitCard.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(180L)
                .setInterpolator(UI_DECEL).start();
        }
        UiSfxPlayer.play(getContext(), UiSfxPlayer.Sfx.ALERT);
        post(() -> { if (exitCancelBtn != null) exitCancelBtn.requestFocus(); });
    }

    private void applySafeMargins() {
        if (backDock != null) {
            int pl = quickLeft ? Math.max(dp(12), insetL) : dp(10);
            int pr = quickLeft ? dp(10) : Math.max(dp(12), insetR);
            backDock.setPadding(pl, Math.max(dp(10), insetT / 2), pr, Math.max(dp(8), insetB / 2));
        }
        if (quickCard != null) {
            quickCard.setPadding(dp(12), Math.max(dp(10), insetT / 2), dp(12), Math.max(dp(8), insetB / 2));
        }
    }

    private void syncDockOrderAndGravity() {
        if (dockContainer == null || backDock == null || quickCard == null) return;
        dockContainer.removeAllViews();
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int dockW = Math.min(dp(224), Math.round(dm.widthPixels * 0.34f));
        int quickW = Math.min(dp(348), Math.round(dm.widthPixels * 0.50f));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dockW, ViewGroup.LayoutParams.MATCH_PARENT);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(quickW, ViewGroup.LayoutParams.MATCH_PARENT);
        if (quickLeft) {
            qlp.leftMargin = dp(6);
            dockContainer.addView(backDock, dlp);
            dockContainer.addView(quickCard, qlp);
        } else {
            qlp.rightMargin = dp(6);
            dockContainer.addView(quickCard, qlp);
            dockContainer.addView(backDock, dlp);
        }
        dockContainer.setLayoutParams(new LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT,
            quickLeft ? Gravity.START : Gravity.END));
        if (quickSideBtn != null) quickSideBtn.setText(quickLeft ? "R >" : "< L");
        applySafeMargins();
    }

    private void rebuildUi() {
        removeAllViews();
        Context ctx = getContext();
        setBackgroundColor(theme.scrimInGame());

        dockContainer = new LinearLayout(ctx);
        dockContainer.setOrientation(LinearLayout.HORIZONTAL);
        dockContainer.setClickable(false);
        dockContainer.setVisibility(GONE);
        addView(dockContainer);

        buildBackDock(ctx);
        buildQuickCard(ctx);
        buildExitCard(ctx);
        syncDockOrderAndGravity();
        refreshDockBadges();
    }

    private void buildBackDock(Context ctx) {
        backDock = new LinearLayout(ctx);
        backDock.setOrientation(LinearLayout.VERTICAL);
        backDock.setBackground(theme.topAccentBorderBox(ctx, theme.panel, theme.border, theme.accent, 3f));
        backDock.setClickable(true);

        LinearLayout hdr = new LinearLayout(ctx);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView brand = new TextView(ctx);
        brand.setText("MC2");
        brand.setTextColor(theme.accent);
        brand.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        brand.setTypeface(Mc2Theme.fontExtraBold(ctx));
        brand.setLetterSpacing(0.10f);
        hdr.addView(brand, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        quickSideBtn = new TextView(ctx);
        quickSideBtn.setText(quickLeft ? "R >" : "< L");
        quickSideBtn.setTextColor(theme.textMuted);
        quickSideBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        quickSideBtn.setTypeface(Mc2Theme.fontBold(ctx));
        quickSideBtn.setGravity(Gravity.CENTER);
        quickSideBtn.setPadding(dp(6), 0, dp(6), 0);
        quickSideBtn.setBackground(theme.focusableButtonBg(ctx, theme.panelAlt, theme.border, theme.accent2, 2f));
        quickSideBtn.setClickable(true);
        quickSideBtn.setFocusable(true);
        quickSideBtn.setOnClickListener(v -> {
            quickLeft = !quickLeft;
            if (cfg != null) { cfg.qmSide = quickLeft ? "left" : "right"; cfg.save(ctx); }
            UiSfxPlayer.play(ctx, UiSfxPlayer.Sfx.MOVE);
            syncDockOrderAndGravity();
        });
        hdr.addView(quickSideBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)));
        backDock.addView(hdr);

        quickMetaTv = new TextView(ctx);
        quickMetaTv.setText(lastTelemetry);
        quickMetaTv.setTextColor(theme.accent2);
        quickMetaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.6f);
        quickMetaTv.setTypeface(Typeface.MONOSPACE);
        quickMetaTv.setSingleLine(true);
        quickMetaTv.setEllipsize(TextUtils.TruncateAt.END);
        quickMetaTv.setPadding(dp(8), dp(4), dp(8), dp(4));
        quickMetaTv.setBackground(theme.boxRounded(theme.panelAlt, theme.border, Math.max(1, dp(1)), dp(2)));
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        metaLp.topMargin = dp(6);
        metaLp.bottomMargin = dp(8);
        backDock.addView(quickMetaTv, metaLp);
        backDock.addView(theme.dividerH(ctx));

        ScrollView sv = new ScrollView(ctx);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout rows = new LinearLayout(ctx);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(0, dp(6), 0, dp(6));

        resumeRowView = makeActionRow(ctx, t("REANUDAR", "RESUME"), () -> {
            UiSfxPlayer.play(ctx, UiSfxPlayer.Sfx.BACK);
            hideAll();
        });
        rows.addView(resumeRowView);

        dockPadBadge = theme.badge(ctx, "VEL", theme.panelAlt, theme.accent2, theme.border);
        rows.addView(makeTabRow(ctx, QTAB_PAD, "PAD", t("Mando / Velocity", "Controls / Velocity"), dockPadBadge));

        dockHudBadge = theme.badge(ctx, "ON", theme.okPillBg(), theme.ok, theme.okPillBorder());
        rows.addView(makeInlineRow(ctx, "HUD", t("HUD táctil", "Touch HUD"), dockHudBadge, () -> {
            touchVisible = !touchVisible;
            UiSfxPlayer.play(ctx, touchVisible ? UiSfxPlayer.Sfx.TOGGLE_ON : UiSfxPlayer.Sfx.TOGGLE_OFF);
            if (listener != null) listener.onToggleTouchHud(touchVisible);
            refreshDockBadges();
        }));

        rows.addView(makeTabRow(ctx, QTAB_SETTINGS, "CFG", t("Ajustes", "Settings"), null));
        rows.addView(makeTabRow(ctx, QTAB_METRICS, "FPS", t("Métricas", "Metrics"), null));
        rows.addView(makeTabRow(ctx, QTAB_ACTIONS, "MC2", t("MC2 / Acciones", "MC2 / Actions"), null));
        dockCheatsBadge = theme.badge(ctx, "OFF", theme.panelAlt, theme.textMuted, theme.border);
        rows.addView(makeTabRow(ctx, QTAB_CHEATS, "CHT", t("Trucos / Trainer", "Cheats / Trainer"), dockCheatsBadge));

        sv.addView(rows);
        backDock.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        backDock.addView(theme.dividerH(ctx));

        TextView exitBtn = theme.dangerButton(ctx, t("Salir al launcher", "Exit to launcher"), false);
        LinearLayout.LayoutParams exLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        exLp.topMargin = dp(8);
        exitBtn.setOnClickListener(v -> showExitConfirm());
        backDock.addView(exitBtn, exLp);

        TextView hint = new TextView(ctx);
        String acc = GamepadUtils.acceptGlyph(promptPref());
        String bck = GamepadUtils.backGlyph(promptPref());
        hint.setText("[" + acc + "] " + t("Elegir", "Select") + " · [" + bck + "] " + t("Volver", "Back"));
        hint.setTextColor(theme.textMuted);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.6f);
        hint.setTypeface(Typeface.MONOSPACE);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hLp.topMargin = dp(6);
        backDock.addView(hint, hLp);
    }

    private TextView makeActionRow(Context ctx, String text, Runnable onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(theme.ivory);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.4f);
        tv.setTypeface(Mc2Theme.fontBold(ctx));
        tv.setPadding(dp(10), dp(10), dp(10), dp(10));
        tv.setBackground(theme.focusableButtonBg(ctx, theme.panelAlt, theme.border, theme.accent, 2f));
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(5);
        tv.setLayoutParams(lp);
        return tv;
    }

    private View makeInlineRow(Context ctx, String icon, String label, View rightBadge, Runnable onClick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(3), dp(9), dp(8), dp(9));
        row.setBackground(theme.focusableButtonBg(ctx, Color.TRANSPARENT, Color.TRANSPARENT, theme.accent2, 2f));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(v -> onClick.run());
        TextView ico = new TextView(ctx);
        ico.setText(icon); ico.setTextColor(theme.textMuted);
        ico.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.2f);
        ico.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        ico.setSingleLine(true);
        ico.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(34), ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.leftMargin = dp(4);
        row.addView(ico, ilp);
        TextView lbl = new TextView(ctx);
        lbl.setText(label); lbl.setTextColor(theme.text);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.0f); lbl.setTypeface(Mc2Theme.fontMedium(ctx));
        row.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (rightBadge != null) row.addView(rightBadge);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(3);
        row.setLayoutParams(lp);
        return row;
    }

    private View makeTabRow(Context ctx, int idx, String icon, String label, View rightBadge) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(9), dp(8), dp(9));
        row.setBackground(theme.focusableButtonBg(ctx, Color.TRANSPARENT, Color.TRANSPARENT, theme.accent2, 2f));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(v -> openQuickTab(idx));
        View bar = new View(ctx);
        bar.setBackgroundColor(Color.TRANSPARENT);
        row.addView(bar, new LinearLayout.LayoutParams(dp(3), dp(18)));
        TextView ico = new TextView(ctx);
        ico.setText(icon); ico.setTextColor(theme.textMuted);
        ico.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.2f);
        ico.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        ico.setSingleLine(true);
        ico.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(34), ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.leftMargin = dp(4);
        row.addView(ico, ilp);
        TextView lbl = new TextView(ctx);
        lbl.setText(label); lbl.setTextColor(theme.text);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.8f); lbl.setTypeface(Mc2Theme.fontMedium(ctx));
        row.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (rightBadge != null) row.addView(rightBadge);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(3);
        row.setLayoutParams(lp);
        tabRowRoots[idx] = row; tabRowBars[idx] = bar; tabRowIcons[idx] = ico; tabRowLabels[idx] = lbl;
        return row;
    }

    private void highlightDockRow(int activeIdx) {
        for (int i = 0; i < QTAB_COUNT; i++) {
            boolean act = (i == activeIdx);
            if (tabRowBars[i] != null) tabRowBars[i].setBackgroundColor(act ? theme.accent : Color.TRANSPARENT);
            if (tabRowIcons[i] != null) tabRowIcons[i].setTextColor(act ? theme.accent : theme.textMuted);
            if (tabRowLabels[i] != null) {
                tabRowLabels[i].setTextColor(act ? theme.ivory : theme.text);
                tabRowLabels[i].setTypeface(act ? Mc2Theme.fontBold(getContext()) : Mc2Theme.fontMedium(getContext()));
            }
            if (tabRowRoots[i] != null) {
                tabRowRoots[i].setBackground(act
                    ? theme.focusableButtonBg(getContext(), theme.panelAlt, theme.border, theme.accent, 2f)
                    : theme.focusableButtonBg(getContext(), Color.TRANSPARENT, Color.TRANSPARENT, theme.accent2, 2f));
            }
            if (quickTabChips[i] != null) {
                styleChip(quickTabChips[i], act);
            }
        }
    }

    private void refreshDockBadges() {
        if (dockPadBadge != null) {
            if (gamepadConnected) {
                dockPadBadge.setText("PAD");
                dockPadBadge.setTextColor(theme.ok);
            } else {
                String tpl = cfg != null ? cfg.padTemplate : VelocityPadView.TPL_VELOCITY;
                dockPadBadge.setText(VelocityPadView.TPL_XBOX.equals(tpl) ? "XBOX"
                    : (VelocityPadView.TPL_PS.equals(tpl) ? "PS"
                    : (VelocityPadView.TPL_SWITCH.equals(tpl) ? "SW" : "VEL")));
                dockPadBadge.setTextColor(theme.accent2);
            }
        }
        if (dockHudBadge != null) {
            dockHudBadge.setText(touchVisible ? "ON" : "OFF");
            dockHudBadge.setTextColor(touchVisible ? theme.ok : theme.textMuted);
            dockHudBadge.setBackground(theme.boxRounded(
                touchVisible ? theme.okPillBg() : theme.panelAlt,
                touchVisible ? theme.okPillBorder() : theme.border,
                Math.max(1, dp(1)), dp(2)));
        }
        if (dockCheatsBadge != null) {
            int n = cfg != null ? cfg.activeCheatsCount() : 0;
            dockCheatsBadge.setText(n > 0 ? (n + " ON") : "OFF");
            dockCheatsBadge.setTextColor(n > 0 ? theme.ok : theme.textMuted);
            dockCheatsBadge.setBackground(theme.boxRounded(
                n > 0 ? theme.okPillBg() : theme.panelAlt,
                n > 0 ? theme.okPillBorder() : theme.border,
                Math.max(1, dp(1)), dp(2)));
        }
    }

    private void buildQuickCard(Context ctx) {
        quickCard = new LinearLayout(ctx);
        quickCard.setOrientation(LinearLayout.VERTICAL);
        quickCard.setBackground(theme.topAccentBorderBox(ctx, theme.panelAlt, theme.border, theme.accent2, 3f));
        quickCard.setVisibility(GONE);
        quickCard.setClickable(true);

        LinearLayout hdr = new LinearLayout(ctx);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        quickSectionTitle = new TextView(ctx);
        quickSectionTitle.setTextColor(theme.ivory);
        quickSectionTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        quickSectionTitle.setTypeface(Mc2Theme.fontExtraBold(ctx));
        quickSectionTitle.setLetterSpacing(0.05f);
        hdr.addView(quickSectionTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = new TextView(ctx);
        closeBtn.setText("X");
        closeBtn.setTextColor(theme.textMuted);
        closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        closeBtn.setTypeface(Mc2Theme.fontBold(ctx));
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setBackground(theme.focusableButtonBg(ctx, theme.panel, theme.border, theme.accent2, 2f));
        closeBtn.setClickable(true);
        closeBtn.setFocusable(true);
        closeBtn.setOnClickListener(v -> { UiSfxPlayer.play(ctx, UiSfxPlayer.Sfx.BACK); showBackDock(); });
        hdr.addView(closeBtn, new LinearLayout.LayoutParams(dp(28), dp(28)));
        quickCard.addView(hdr);

        LinearLayout tabStrip = new LinearLayout(ctx);
        tabStrip.setOrientation(LinearLayout.HORIZONTAL);
        String[] tabCodes = { "PAD", "CFG", "FPS", "MC2", "CHT" };
        for (int i = 0; i < QTAB_COUNT; i++) {
            final int idx = i;
            TextView chip = new TextView(ctx);
            chip.setText(tabCodes[i]);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.0f);
            chip.setTypeface(Mc2Theme.fontBold(ctx));
            chip.setSingleLine(true);
            chip.setEllipsize(TextUtils.TruncateAt.END);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(2), 0, dp(2), 0);
            chip.setClickable(true);
            chip.setFocusable(true);
            styleChip(chip, i == quickTab);
            chip.setOnClickListener(v -> openQuickTab(idx));
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, dp(26), 1f);
            if (i > 0) cLp.leftMargin = dp(3);
            tabStrip.addView(chip, cLp);
            quickTabChips[i] = chip;
        }
        LinearLayout.LayoutParams tsLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tsLp.topMargin = dp(6);
        quickCard.addView(tabStrip, tsLp);

        View div = theme.dividerH(ctx);
        LinearLayout.LayoutParams dlp = (LinearLayout.LayoutParams) div.getLayoutParams();
        dlp.topMargin = dp(6); dlp.bottomMargin = dp(6);
        quickCard.addView(div);

        quickBody = new FrameLayout(ctx);
        quickCard.addView(quickBody, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void buildExitCard(Context ctx) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int cardW = Math.min(dp(390), Math.round(dm.widthPixels * 0.86f));
        exitCard = new LinearLayout(ctx);
        exitCard.setOrientation(LinearLayout.VERTICAL);
        exitCard.setPadding(dp(22), dp(18), dp(22), dp(18));
        exitCard.setBackground(theme.topAccentBorderBox(ctx, theme.panel, theme.accent2, theme.accent, 3f));
        exitCard.setVisibility(GONE);
        exitCard.setClickable(true);

        TextView tag = new TextView(ctx);
        tag.setText("MIDNIGHT CLUB II"); tag.setTextColor(theme.accent);
        tag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        tag.setTypeface(Mc2Theme.fontExtraBold(ctx)); tag.setLetterSpacing(0.08f);
        exitCard.addView(tag);

        TextView title = new TextView(ctx);
        title.setText(t("¿Salir al launcher?", "Exit to launcher?"));
        title.setTextColor(theme.ivory); title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setTypeface(Mc2Theme.fontExtraBold(ctx));
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(4);
        exitCard.addView(title, tLp);

        TextView desc = new TextView(ctx);
        desc.setText(t("Se sincronizarán los guardados locales con tu carpeta SAF antes de cerrar :game.",
            "Local saves will sync back to your SAF folder before closing :game."));
        desc.setTextColor(theme.textMuted); desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.4f);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = dp(6); dLp.bottomMargin = dp(16);
        exitCard.addView(desc, dLp);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        exitCancelBtn = theme.actionButton(ctx, t("CANCELAR", "CANCEL") + " [" + GamepadUtils.backGlyph(promptPref()) + "]", false);
        exitCancelBtn.setOnClickListener(v -> { UiSfxPlayer.play(ctx, UiSfxPlayer.Sfx.BACK); showBackDock(); });
        row.addView(exitCancelBtn, new LinearLayout.LayoutParams(0, dp(46), 1f));

        TextView confirmExit = theme.dangerButton(ctx, t("SALIR", "EXIT") + " [" + GamepadUtils.acceptGlyph(promptPref()) + "]", true);
        confirmExit.setOnClickListener(v -> {
            UiSfxPlayer.play(ctx, UiSfxPlayer.Sfx.CONFIRM);
            if (listener != null) listener.onConfirmExit();
        });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, dp(46), 1.25f);
        cLp.leftMargin = dp(10);
        row.addView(confirmExit, cLp);
        exitCard.addView(row);
        addView(exitCard, new LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
    }

    private void renderQuickTab(boolean animate) {
        if (quickBody == null || cfg == null) return;
        Context ctx = getContext();
        quickBody.removeAllViews();
        perfDiagTv = null;

        ScrollView sv = new ScrollView(ctx);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);

        if (quickTab == QTAB_PAD) {
            quickSectionTitle.setText(t("VELOCITY Y MANDOS", "VELOCITY & GAMEPADS"));
            // 4-template bar matching PP4D
            addChipRow(col, t("PLANTILLA TÁCTIL", "TOUCH TEMPLATE"),
                new String[]{ "VELOCITY", "XBOX", "PS", "SWITCH" },
                tplIdx(cfg.padTemplate), idx -> {
                    cfg.padTemplate = idx == 1 ? VelocityPadView.TPL_XBOX
                        : (idx == 2 ? VelocityPadView.TPL_PS
                        : (idx == 3 ? VelocityPadView.TPL_SWITCH : VelocityPadView.TPL_VELOCITY));
                    cfg.save(ctx);
                    refreshDockBadges();
                    if (listener != null) listener.onTouchConfigChanged();
                });
            addChipRow(col, t("DIRECCIÓN TÁCTIL", "STEERING MODE"),
                new String[]{ "STICK", t("FLECHAS", "ARROWS") },
                cfg.touchSteerMode, idx -> {
                    cfg.touchSteerMode = idx;
                    cfg.save(ctx);
                    if (listener != null) listener.onTouchConfigChanged();
                });
            addSeekRow(col, t("OPACIDAD BOTONES", "BUTTON OPACITY"), cfg.touchOpacity, 20, 100, 5, "%", val -> {
                cfg.touchOpacity = val;
                cfg.save(ctx);
                if (listener != null) listener.onTouchConfigChanged();
            });
            TextView editBtn = theme.actionButton(ctx,
                t("EDITAR POSICIÓN / TAMAÑO (EN VIVO)", "EDIT POSITION / SIZE (LIVE)"), false);
            editBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.4f);
            editBtn.setPadding(dp(8), dp(6), dp(8), dp(6));
            editBtn.setOnClickListener(v -> {
                UiSfxPlayer.play(ctx, UiSfxPlayer.Sfx.CONFIRM);
                hideAll();
                if (listener != null) listener.onOpenLayoutEditor();
            });
            LinearLayout.LayoutParams edLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
            edLp.topMargin = dp(6); edLp.bottomMargin = dp(4);
            col.addView(editBtn, edLp);

            TextView guideBtn = theme.actionButton(ctx,
                showVelGuide
                    ? t("OCULTAR GUÍA DE BOTONES VELOCITY", "HIDE VELOCITY BUTTON GUIDE")
                    : t("GUÍA DE BOTONES VELOCITY (14)", "VELOCITY BUTTON GUIDE (14)"), false);
            guideBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f);
            guideBtn.setPadding(dp(8), dp(6), dp(8), dp(6));
            guideBtn.setOnClickListener(v -> {
                showVelGuide = !showVelGuide;
                UiSfxPlayer.play(ctx, UiSfxPlayer.Sfx.MOVE);
                renderQuickTab(false);
            });
            LinearLayout.LayoutParams gdLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
            gdLp.bottomMargin = dp(6);
            col.addView(guideBtn, gdLp);
            if (showVelGuide) {
                col.addView(VelocityPadView.buildButtonGuideView(ctx, theme, !AppLang.isEn()));
            }
            col.addView(theme.dividerH(ctx));

            addChipRow(col, t("Stick flotante", "Floating stick"), new String[]{ "OFF", "ON" },
                cfg.touchFloatingStick ? 1 : 0, idx -> {
                    cfg.touchFloatingStick = idx == 1; cfg.save(ctx);
                    if (listener != null) listener.onTouchConfigChanged();
                });
            addChipRow(col, t("Háptica táctil", "Touch haptics"), new String[]{ "OFF", "ON" },
                cfg.touchHaptic ? 1 : 0, idx -> {
                    cfg.touchHaptic = idx == 1; cfg.save(ctx);
                    if (listener != null) listener.onTouchConfigChanged();
                });
            addChipRow(col, t("Ocultar MENU / EDIT", "Hide MENU / EDIT"), new String[]{ "OFF", "ON" },
                cfg.touchHidePill ? 1 : 0, idx -> {
                    cfg.touchHidePill = idx == 1; cfg.save(ctx);
                    if (listener != null) listener.onTouchConfigChanged();
                });
            addChipRow(col, t("Auto-ocultar con mando", "Auto-hide w/ gamepad"), new String[]{ "OFF", "ON" },
                cfg.autoHideTouchOnGamepad ? 1 : 0, idx -> {
                    cfg.autoHideTouchOnGamepad = idx == 1; cfg.save(ctx);
                    if (listener != null) listener.onTouchConfigChanged();
                });
            addChipRow(col, t("Swap Nintendo (A/B - X/Y)", "Nintendo Swap (A/B - X/Y)"),
                new String[]{ "OFF", "ON" }, GamepadRemapper.isNintendoSwapped(ctx) ? 1 : 0, idx -> {
                    boolean want = (idx == 1);
                    if (want != GamepadRemapper.isNintendoSwapped(ctx)) {
                        GamepadRemapper.applyNintendoSwap(ctx);
                    }
                    if (listener != null) listener.onRemapChanged();
                });
            addChipRow(col, t("Ratón táctil", "Touch mouse"), new String[]{ "OFF", "ON" },
                mouseEnabled ? 1 : 0, idx -> {
                    mouseEnabled = (idx == 1);
                    if (listener != null) listener.onToggleTouchMouse(mouseEnabled);
                });
            addQuickExitBtn(col);
        } else if (quickTab == QTAB_SETTINGS) {
            quickSectionTitle.setText(t("AJUSTES RÁPIDOS", "QUICK SETTINGS"));
            addChipRow(col, t("Tema menú", "Menu theme"),
                new String[]{ "L.A.", "PARIS", "TOKYO", "MONO" },
                Mc2Theme.ID_PARIS_NOIR.equals(cfg.uiTheme) ? 1
                    : (Mc2Theme.ID_TOKYO_NEON.equals(cfg.uiTheme) ? 2
                    : (Mc2Theme.ID_MONO.equals(cfg.uiTheme) ? 3 : 0)),
                idx -> {
                    cfg.uiTheme = idx == 1 ? Mc2Theme.ID_PARIS_NOIR
                        : (idx == 2 ? Mc2Theme.ID_TOKYO_NEON
                        : (idx == 3 ? Mc2Theme.ID_MONO : Mc2Theme.ID_LA_NIGHT));
                    cfg.save(ctx);
                    theme = Mc2Theme.byId(cfg.uiTheme);
                    if (listener != null) listener.onThemeChanged(theme);
                    rebuildUi();
                    openQuickTab(QTAB_SETTINGS);
                });
            addChipRow(col, t("Aspecto (en vivo)", "Aspect (live)"),
                new String[]{ "16:9", t("Completa", "Full"), "4:3" },
                Math.max(0, Math.min(2, cfg.aspectMode)),
                idx -> {
                    cfg.aspectMode = idx; cfg.save(ctx);
                    if (listener != null) listener.onWidescreenChanged();
                });
            addChipRow(col, "Widescreen Hor+",
                new String[]{ "OFF", "ON" },
                cfg.widescreenFix ? 1 : 0,
                idx -> {
                    cfg.widescreenFix = idx == 1; cfg.save(ctx);
                    if (listener != null) listener.onWidescreenChanged();
                });
            addSeekRow(col, "FOV 3D", cfg.widescreenFov, 85, 125, 5, "%", val -> {
                cfg.widescreenFov = val; cfg.save(ctx);
                if (listener != null) listener.onWidescreenChanged();
            });
            addChipRow(col, t("Escala (próx. inicio)", "Scale (next boot)"),
                new String[]{ "75%", "100%", "125%", "150%" },
                cfg.scalePercent <= 80 ? 0 : (cfg.scalePercent <= 105 ? 1 : (cfg.scalePercent <= 135 ? 2 : 3)),
                idx -> { cfg.scalePercent = idx == 0 ? 75 : (idx == 1 ? 100 : (idx == 2 ? 125 : 150)); cfg.gfxPreset = GameConfig.PRESET_CUSTOM; cfg.save(ctx); });
            addChipRow(col, t("FPS (próx. inicio)", "FPS (next boot)"),
                new String[]{ "30", "60", "90", t("Libre", "Free") },
                cfg.fpsCap == 30 ? 0 : (cfg.fpsCap == 60 ? 1 : (cfg.fpsCap == 90 ? 2 : 3)),
                idx -> { cfg.fpsCap = idx == 0 ? 30 : (idx == 1 ? 60 : (idx == 2 ? 90 : 0)); cfg.save(ctx); });
            addChipRow(col, "Bloom", new String[]{ "OFF", "ON" }, cfg.bloomEnabled ? 1 : 0,
                idx -> { cfg.bloomEnabled = idx == 1; cfg.gfxPreset = GameConfig.PRESET_CUSTOM; cfg.save(ctx); });
            addChipRow(col, "FXAA", new String[]{ "OFF", "ON" }, cfg.fxaaEnabled ? 1 : 0,
                idx -> { cfg.fxaaEnabled = idx == 1; cfg.gfxPreset = GameConfig.PRESET_CUSTOM; cfg.save(ctx); });
            addChipRow(col, t("Nitidez nocturna", "Night enhance"), new String[]{ "OFF", "ON" }, cfg.nightEnhance ? 1 : 0,
                idx -> { cfg.nightEnhance = idx == 1; cfg.gfxPreset = GameConfig.PRESET_CUSTOM; cfg.save(ctx); });
            addChipRow(col, t("Niebla", "Fog"), new String[]{ "OFF", "ON" }, cfg.fogEnabled ? 1 : 0,
                idx -> { cfg.fogEnabled = idx == 1; cfg.gfxPreset = GameConfig.PRESET_CUSTOM; cfg.save(ctx); });
            addNote(col, t("Escala/FPS/post-proceso aplican al reiniciar desde el launcher.",
                "Scale/FPS/post-FX apply on next launch from the launcher."));
            addQuickExitBtn(col);
        } else if (quickTab == QTAB_METRICS) {
            quickSectionTitle.setText(t("MÉTRICAS EN PANTALLA", "ON-SCREEN METRICS"));
            addChipRow(col, t("Barra FPS", "FPS Bar"), new String[]{ "OFF", "ON" }, cfg.showFpsCounter ? 1 : 0, idx -> {
                cfg.showFpsCounter = idx == 1; cfg.save(ctx); if (listener != null) listener.onPerfChanged();
            });
            addChipRow(col, t("Estilo", "Style"), new String[]{ "FPS", "COMP", "FULL" },
                cfg.perfStyle, idx -> { cfg.perfStyle = idx; cfg.save(ctx); if (listener != null) listener.onPerfChanged(); });
            addChipRow(col, t("Posición", "Position"), new String[]{ t("IZQ", "LEFT"), t("CEN", "CTR"), t("DER", "RIGHT") },
                cfg.perfPos == GameConfig.PERF_POS_TOP_LEFT ? 0
                    : (cfg.perfPos == GameConfig.PERF_POS_TOP_RIGHT ? 2 : 1),
                idx -> {
                    cfg.perfPos = idx == 0 ? GameConfig.PERF_POS_TOP_LEFT
                        : (idx == 2 ? GameConfig.PERF_POS_TOP_RIGHT : GameConfig.PERF_POS_TOP_CENTER);
                    cfg.save(ctx);
                    if (listener != null) listener.onPerfChanged();
                });
            addChipRow(col, t("Tamaño", "Size"), new String[]{ "S", "M", "L" },
                cfg.perfTextSize, idx -> { cfg.perfTextSize = idx; cfg.save(ctx); if (listener != null) listener.onPerfChanged(); });
            addSeekRow(col, t("Fondo HUD", "HUD Opacity"), cfg.perfBgOpacity, 0, 100, 5, "%", val -> {
                cfg.perfBgOpacity = val; cfg.save(ctx); if (listener != null) listener.onPerfChanged();
            });
            addChipRow(col, "CPU", new String[]{ "OFF", "ON" }, cfg.perfShowCpu ? 1 : 0,
                idx -> { cfg.perfShowCpu = idx == 1; cfg.save(ctx); if (listener != null) listener.onPerfChanged(); });
            addChipRow(col, "GPU", new String[]{ "OFF", "ON" }, cfg.perfShowGpu ? 1 : 0,
                idx -> { cfg.perfShowGpu = idx == 1; cfg.save(ctx); if (listener != null) listener.onPerfChanged(); });
            addChipRow(col, "RAM", new String[]{ "OFF", "ON" }, cfg.perfShowRam ? 1 : 0,
                idx -> { cfg.perfShowRam = idx == 1; cfg.save(ctx); if (listener != null) listener.onPerfChanged(); });
            addChipRow(col, "Temp", new String[]{ "OFF", "ON" }, cfg.perfShowTemp ? 1 : 0,
                idx -> { cfg.perfShowTemp = idx == 1; cfg.save(ctx); if (listener != null) listener.onPerfChanged(); });
            addChipRow(col, t("Overlay Debug / Logs", "Debug / Logs Overlay"), new String[]{ "OFF", "ON" },
                cfg.debugOverlay ? 1 : 0, idx -> {
                    cfg.debugOverlay = idx == 1; cfg.save(ctx); if (listener != null) listener.onPerfChanged();
                });

            perfDiagTv = new TextView(ctx);
            perfDiagTv.setText(lastTelemetry + "\n" + (lastDiagSummary.isEmpty()
                ? t("Esperando telemetria...", "Waiting for telemetry...") : lastDiagSummary));
            perfDiagTv.setTextColor(theme.accent2);
            perfDiagTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.6f);
            perfDiagTv.setTypeface(Typeface.MONOSPACE);
            perfDiagTv.setPadding(dp(8), dp(6), dp(8), dp(6));
            perfDiagTv.setBackground(theme.boxRounded(theme.panel, theme.border, Math.max(1, dp(1)), dp(2)));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = dp(8);
            col.addView(perfDiagTv, dlp);

            addQuickAction(col, t("EXPORTAR LOGS (.ZIP)", "EXPORT LOGS (.ZIP)"),
                t("Genera y comparte paquete de diagnóstico y crash logs",
                  "Bundles and shares diagnostic and crash logs"),
                false, () -> { if (listener != null) listener.onExportLogs(); });
        } else if (quickTab == QTAB_ACTIONS) {
            quickSectionTitle.setText(t("MC2 / ACCIONES Y HOOKS", "MC2 / ACTIONS & HOOKS"));
            addQuickAction(col, "COLOR (F1)", t("Acción rápida F1 (pintura/menú)", "Quick F1 action"),
                false, () -> { if (listener != null) listener.onPulseKey(DIK_F1); hideAll(); });
            addQuickAction(col, "RESPAWN (R)", t("Reaparecer vehículo en pista", "Reset vehicle on road"),
                false, () -> { if (listener != null) listener.onPulseKey(DIK_R); hideAll(); });
            addQuickAction(col, t("TECLADO VIRTUAL", "VIRTUAL KEYBOARD"),
                t("Escribir nombre de partida o perfil", "Type save or profile name"),
                true, () -> { if (listener != null) listener.onOpenKeyboard(); });
            addQuickAction(col, t("LIBERAR TECLAS PEGADAS", "RESET STUCK INPUTS"),
                t("Libera todos los DIK activos", "Release all active DIK states"),
                false, () -> { if (listener != null) listener.onOverlayVisibilityChanged(true); hideAll(); });

            col.addView(theme.sectionHeader(ctx, "MC2HOOK (PRÓX. INICIO / LIVE)"));
            addChipRow(col, "MC2HOOK", new String[]{ "OFF", "ON" }, cfg.mc2hEnabled ? 1 : 0, idx -> {
                cfg.mc2hEnabled = idx == 1; cfg.save(ctx); if (listener != null) listener.onMc2HookChanged();
            });
            addChipRow(col, "Burnout 60 FPS Fix", new String[]{ "OFF", "ON" }, cfg.mc2hBurnoutFpsFix ? 1 : 0, idx -> {
                cfg.mc2hBurnoutFpsFix = idx == 1; cfg.save(ctx); if (listener != null) listener.onMc2HookChanged();
            });
            addChipRow(col, t("Reversa manual", "Manual reverse"), new String[]{ "OFF", "ON" }, cfg.mc2hManualReverse ? 1 : 0, idx -> {
                cfg.mc2hManualReverse = idx == 1; cfg.save(ctx); if (listener != null) listener.onMc2HookChanged();
            });
            addChipRow(col, "Time Warp", new String[]{ "50%", "100%", "125%", "150%" },
                cfg.mc2hTimeWarpPercent == 50 ? 0 : (cfg.mc2hTimeWarpPercent == 125 ? 2 : (cfg.mc2hTimeWarpPercent == 150 ? 3 : 1)),
                idx -> { cfg.mc2hTimeWarpPercent = idx == 0 ? 50 : (idx == 2 ? 125 : (idx == 3 ? 150 : 100)); cfg.save(ctx); if (listener != null) listener.onMc2HookChanged(); });
            addChipRow(col, t("Gravedad", "Gravity"), new String[]{ "-6.5", "-9.8", "-13.5", "-4.0" },
                cfg.mc2hGravityDeci == -65 ? 0 : (cfg.mc2hGravityDeci == -135 ? 2 : (cfg.mc2hGravityDeci == -40 ? 3 : 1)),
                idx -> { cfg.mc2hGravityDeci = idx == 0 ? -65 : (idx == 2 ? -135 : (idx == 3 ? -40 : -98)); cfg.save(ctx); if (listener != null) listener.onMc2HookChanged(); });
            addQuickExitBtn(col);
        } else if (quickTab == QTAB_CHEATS) {
            renderCheatsTab(ctx, col);
        }

        sv.addView(col);
        quickBody.addView(sv);
        if (animate) {
            quickBody.setAlpha(0.75f);
            quickBody.animate().alpha(1f).setDuration(110L).setInterpolator(UI_DECEL).start();
        }
    }

    private void renderCheatsTab(Context ctx, LinearLayout col) {
        quickSectionTitle.setText(t("TRUCOS / TRAINER", "CHEATS / TRAINER"));
        final Runnable apply = () -> {
            cfg.save(ctx);
            refreshDockBadges();
            if (listener != null) listener.onCheatsChanged();
        };

        col.addView(theme.sectionHeader(ctx, t("ACCIONES RÁPIDAS", "QUICK ACTIONS")));
        addQuickAction(col, t("SALTAR COCHE", "HOP CAR"),
            t("Impulso vertical inmediato", "Immediate vertical car hop"),
            false, () -> { if (listener != null) listener.onCheatAction(1); });
        addQuickAction(col, t("RECARGAR NOS + SLIPSTREAM", "REFILL NOS + SLIPSTREAM"),
            t("Llena las barras al instante", "Refills boost gauges instantly"),
            false, () -> { if (listener != null) listener.onCheatAction(2); });
        addQuickAction(col, t("REPARAR COCHE", "REPAIR CAR"),
            t("Restaura el daño físico acumulado", "Clears accumulated vehicle damage"),
            false, () -> { if (listener != null) listener.onCheatAction(4); });
        addQuickAction(col, t("BOOST TURBO FRONTAL", "FORWARD TURBO BOOST"),
            t("Impulso rápido hacia adelante (<=100 m/s)", "Quick forward boost (<=100 m/s)"),
            false, () -> { if (listener != null) listener.onCheatAction(5); });
        addQuickAction(col, t("FRENO TOTAL", "INSTANT STOP"),
            t("Detiene velocidad e impulso del vehículo al instante", "Zeroes vehicle velocity and impulse instantly"),
            false, () -> { if (listener != null) listener.onCheatAction(6); });
        addQuickAction(col, t("GANAR CARRERA", "INSTANT RACE WIN"),
            t("Solo Carrera / Campaña (no aplica en modo libre)", "Race / Campaign only (ignored in free roam)"),
            false, () -> { if (listener != null) listener.onCheatAction(7); });
        addQuickAction(col, t("COMBO MAESTRO (rimbuk)", "MASTER COMBO (rimbuk)"),
            t("Activa invulnerable, NOS inf., armas y desbloquear todo",
              "Enables invulnerable, infinite NOS, weapons and unlock all"),
            true, () -> {
                cfg.cheatBuiltinMask |= GameConfig.CHEAT_BI_STARPOWER
                    | GameConfig.CHEAT_BI_YERBAMATE
                    | GameConfig.CHEAT_BI_DOOM
                    | GameConfig.CHEAT_BI_UNLOCKALL;
                apply.run();
                renderQuickTab(false);
            });
        addQuickAction(col, t("DESACTIVAR TODOS", "DISABLE ALL"),
            t("Restablece trucos, trainer y entorno", "Resets cheats, trainer and environment"),
            false, () -> {
                cfg.resetCheats();
                cfg.save(ctx);
                refreshDockBadges();
                if (listener != null) {
                    listener.onCheatAction(3);
                    listener.onCheatsChanged();
                }
                renderQuickTab(false);
            });

        col.addView(theme.sectionHeader(ctx, t("TRUCOS DEL JUEGO (OPCIONES -> TRUCOS)", "GAME CHEATS (OPTIONS -> CHEATS)")));
        addCheatBitRow(col, "Invulnerable", true, GameConfig.CHEAT_BI_STARPOWER, apply);
        addCheatBitRow(col, t("NOS infinito", "Infinite NOS"), true, GameConfig.CHEAT_BI_YERBAMATE, apply);
        addCheatBitRow(col, t("Armas misil+gun", "Missile+gun weapons"), true, GameConfig.CHEAT_BI_DOOM, apply);
        addCheatBitRow(col, t("Desbloquear todo", "Unlock all"), true, GameConfig.CHEAT_BI_UNLOCKALL, apply);
        addCheatBitRow(col, t("Física Tumbler", "Tumbler physics"), true, GameConfig.CHEAT_BI_TUMBLER, apply);
        addCheatBitRow(col, "Turbo-Blur", true, GameConfig.CHEAT_BI_STARLITE, apply);
        addCheatBitRow(col, t("Peatones 2x", "Pedestrians 2x"), true, GameConfig.CHEAT_BI_HAPPYHOUR, apply);
        addCheatBitRow(col, "AquaSpark", true, GameConfig.CHEAT_BI_AQUASPARK, apply);

        final int[] aiDiffVals = { -10, 1, 5, 10 };
        int aiSel = cfg.cheatAiDiffTenths == 1 ? 1 : (cfg.cheatAiDiffTenths == 5 ? 2 : (cfg.cheatAiDiffTenths == 10 ? 3 : 0));
        addChipRow(col, t("Dificultad IA", "AI Difficulty"),
            new String[]{ "Normal", t("Fácil", "Easy"), t("Media", "Med"), t("Extrema", "Extreme") },
            aiSel, idx -> { cfg.cheatAiDiffTenths = aiDiffVals[idx]; apply.run(); });

        final int[] speedVals = { 0, 70, 140, 210, 350 };
        int spdSel = 0;
        for (int i = 0; i < speedVals.length; i++) if (cfg.cheatGameSpeedPct == speedVals[i]) spdSel = i;
        addChipRow(col, t("Velocidad", "Game speed"),
            new String[]{ "Normal", "0.7x", "1.4x", "2.1x", "3.5x" },
            spdSel, idx -> { cfg.cheatGameSpeedPct = speedVals[idx]; apply.run(); });

        col.addView(theme.sectionHeader(ctx, t("DESBLOQUEOS (CAMPAÑA SEGURA)", "UNLOCKS (CAMPAIGN SAFE)")));
        addCheatBitRow(col, t("Carreras", "Races"), true, GameConfig.CHEAT_BI_UNLOCK_RACES, apply);
        addCheatBitRow(col, t("Ciudades (sin música)", "Cities (no music)"), true, GameConfig.CHEAT_BI_UNLOCK_CITIES, apply);
        addCheatBitRow(col, t("Vehículos", "Vehicles"), true, GameConfig.CHEAT_BI_UNLOCK_VEHICLES, apply);
        addCheatBitRow(col, t("Personalización", "Customization"), true, GameConfig.CHEAT_BI_UNLOCK_CUSTOM, apply);
        addCheatBitRow(col, t("Habilidades", "Abilities"), true, GameConfig.CHEAT_BI_UNLOCK_ABILITIES, apply);

        col.addView(theme.sectionHeader(ctx, t("TRAINER EN VIVO", "LIVE TRAINER")));
        addCheatBitRow(col, t("Recarga NOS + Slip", "Refill NOS + Slip"), false, GameConfig.CHEAT_TR_REFILL, apply);
        addCheatBitRow(col, t("Burnout sin daño", "No burnout dmg"), false, GameConfig.CHEAT_TR_NOBURNOUTDMG, apply);
        addCheatBitRow(col, t("Sin policía / arresto", "No cops / bust"), false, GameConfig.CHEAT_TR_NOCOPS, apply);
        addCheatBitRow(col, t("Congelar reloj", "Freeze timer"), false, GameConfig.CHEAT_TR_FREEZETIMER, apply);
        addCheatBitRow(col, t("Congelar rivales IA", "Freeze AI rivals"), false, GameConfig.CHEAT_TR_FREEZEAI, apply);
        addCheatBitRow(col, t("Auto-reparación", "Auto-repair"), false, GameConfig.CHEAT_TR_AUTOREPAIR, apply);
        addCheatBitRow(col, t("Super agarre", "Super grip"), false, GameConfig.CHEAT_TR_SUPERGRIP, apply);
        addCheatBitRow(col, t("Turbo aceleración", "Super accel"), false, GameConfig.CHEAT_TR_SUPERACCEL, apply);

        final int[] nitroVals = { 10, 15, 20, 30 };
        int nitroSel = 0;
        for (int i = 0; i < nitroVals.length; i++) if (cfg.cheatNitroMultTenths == nitroVals[i]) nitroSel = i;
        addChipRow(col, t("Potencia NOS", "NOS power"),
            new String[]{ "1x", "1.5x", "2x", "3x" },
            nitroSel, idx -> { cfg.cheatNitroMultTenths = nitroVals[idx]; apply.run(); });

        col.addView(theme.sectionHeader(ctx, t("ENTORNO (PRÓX. CARGA)", "ENVIRONMENT (NEXT LOAD)")));
        final int[] densVals = { 4, 0, 1, 2, 3 };
        int trafSel = 0;
        int pedSel = 0;
        for (int i = 0; i < densVals.length; i++) {
            if (cfg.cheatTrafficDensity == densVals[i]) trafSel = i;
            if (cfg.cheatPedDensity == densVals[i]) pedSel = i;
        }
        String[] densLabels = { "Def", t("Sin", "Off"), t("Bajo", "Low"), "Med", t("Alto", "High") };
        addChipRow(col, t("Tráfico", "Traffic"), densLabels, trafSel,
            idx -> { cfg.cheatTrafficDensity = densVals[idx]; apply.run(); });
        addChipRow(col, t("Peatones", "Pedestrians"), densLabels, pedSel,
            idx -> { cfg.cheatPedDensity = densVals[idx]; apply.run(); });

        final int[] envVals = { -1, 0, 1, 2 };
        int timeSel = 0;
        int wthSel = 0;
        for (int i = 0; i < envVals.length; i++) {
            if (cfg.cheatTimeOfDay == envVals[i]) timeSel = i;
            if (cfg.cheatWeather == envVals[i]) wthSel = i;
        }
        addChipRow(col, t("Hora", "Time of day"),
            new String[]{ "Def", t("Aman", "Dawn"), t("Noche", "Night"), t("Tarde", "Dusk") },
            timeSel, idx -> { cfg.cheatTimeOfDay = envVals[idx]; apply.run(); });
        addChipRow(col, t("Clima", "Weather"),
            new String[]{ "Def", t("Desp", "Clear"), t("Nubl", "Cloud"), t("Lluvia", "Rain") },
            wthSel, idx -> { cfg.cheatWeather = envVals[idx]; apply.run(); });

        addNote(col, t(
            "Los trucos de MC2 no bloquean los guardados. Los ajustes de Entorno aplican en la próxima carga de carrera o modo libre.",
            "MC2 cheats do not block saves. Environment settings apply on next race or free-roam load."));
    }

    private void addCheatBitRow(LinearLayout col, String label, boolean builtin, int bit, Runnable apply) {
        int cur = builtin ? cfg.cheatBuiltinMask : cfg.cheatTrainerMask;
        addChipRow(col, label, new String[]{ "OFF", "ON" }, (cur & bit) != 0 ? 1 : 0, idx -> {
            if (builtin) {
                if (idx == 1) cfg.cheatBuiltinMask |= bit;
                else cfg.cheatBuiltinMask &= ~bit;
            } else {
                if (idx == 1) cfg.cheatTrainerMask |= bit;
                else cfg.cheatTrainerMask &= ~bit;
            }
            apply.run();
        });
    }

    private static int tplIdx(String tpl) {
        if (VelocityPadView.TPL_XBOX.equals(tpl)) return 1;
        if (VelocityPadView.TPL_PS.equals(tpl)) return 2;
        if (VelocityPadView.TPL_SWITCH.equals(tpl)) return 3;
        return 0;
    }

    private void addQuickExitBtn(LinearLayout col) {
        TextView exitBtn = theme.dangerButton(getContext(), t("SALIR AL LAUNCHER", "EXIT TO LAUNCHER"), false);
        exitBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        exitBtn.setOnClickListener(v -> showExitConfirm());
        LinearLayout.LayoutParams exLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(36));
        exLp.topMargin = dp(10);
        col.addView(exitBtn, exLp);
    }

    private interface IntCb { void onChange(int val); }

    private void addChipRow(LinearLayout parent, String label, String[] items, int selectedIdx, IntCb cb) {
        Context ctx = getContext();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(5), 0, dp(5));
        TextView lbl = new TextView(ctx);
        lbl.setText(label); lbl.setTextColor(theme.text);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.6f); lbl.setTypeface(Mc2Theme.fontMedium(ctx));
        row.addView(lbl);

        LinearLayout chips = new LinearLayout(ctx);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = dp(4);
        final TextView[] btns = new TextView[items.length];
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            TextView b = new TextView(ctx);
            b.setText(items[i]);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f);
            b.setTypeface(Mc2Theme.fontBold(ctx));
            b.setSingleLine(true);
            b.setEllipsize(TextUtils.TruncateAt.END);
            b.setGravity(Gravity.CENTER);
            b.setPadding(dp(4), dp(6), dp(4), dp(6));
            styleChip(b, i == selectedIdx);
            b.setClickable(true);
            b.setFocusable(true);
            b.setOnClickListener(v -> {
                for (int k = 0; k < btns.length; k++) styleChip(btns[k], k == idx);
                if (items.length == 2) UiSfxPlayer.play(ctx, idx == 1 ? UiSfxPlayer.Sfx.TOGGLE_ON : UiSfxPlayer.Sfx.TOGGLE_OFF);
                else UiSfxPlayer.play(ctx, UiSfxPlayer.Sfx.MOVE);
                cb.onChange(idx);
            });
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) bLp.leftMargin = dp(4);
            chips.addView(b, bLp);
            btns[i] = b;
        }
        row.addView(chips, cLp);
        parent.addView(row);
        parent.addView(theme.dividerH(ctx));
    }

    private void styleChip(TextView tv, boolean sel) {
        tv.setTextColor(sel ? theme.accentText : theme.textMuted);
        tv.setBackground(sel
            ? theme.focusableButtonBg(getContext(), theme.accent, theme.accent, theme.ivory, 2f)
            : theme.focusableButtonBg(getContext(), theme.panel, theme.border, theme.accent2, 2f));
    }

    private void addSeekRow(LinearLayout parent, String label, int current, int min, int max, int step,
                            String unit, IntCb cb) {
        Context ctx = getContext();
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setPadding(0, dp(6), 0, dp(2));
        TextView lbl = new TextView(ctx);
        lbl.setText(label); lbl.setTextColor(theme.text);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.6f); lbl.setTypeface(Mc2Theme.fontMedium(ctx));
        top.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView valTv = new TextView(ctx);
        valTv.setText(current + unit); valTv.setTextColor(theme.accent);
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
        valTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        top.addView(valTv);
        parent.addView(top);

        SeekBar sb = new SeekBar(ctx);
        sb.setMax((max - min) / step);
        sb.setProgress(Math.max(0, Math.min(sb.getMax(), (current - min) / step)));
        sb.setProgressTintList(ColorStateList.valueOf(theme.accent));
        sb.setThumbTintList(ColorStateList.valueOf(theme.accent));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) {
                int v = min + p * step; valTv.setText(v + unit); cb.onChange(v);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        parent.addView(sb);
        parent.addView(theme.dividerH(ctx));
    }

    private void addQuickAction(LinearLayout parent, String label, String desc, boolean primary, Runnable action) {
        Context ctx = getContext();
        TextView btn = theme.actionButton(ctx, label, primary);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        btn.setOnClickListener(v -> { UiSfxPlayer.play(ctx, UiSfxPlayer.Sfx.CONFIRM); action.run(); });
        parent.addView(btn, lp);
        if (desc != null && !desc.isEmpty()) {
            TextView d = new TextView(ctx);
            d.setText(desc); d.setTextColor(theme.textMuted);
            d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
            d.setPadding(dp(2), dp(2), dp(2), dp(3));
            parent.addView(d);
        }
    }

    private void addNote(LinearLayout parent, String text) {
        TextView tv = new TextView(getContext());
        tv.setText(text); tv.setTextColor(theme.textMuted);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.4f);
        tv.setPadding(dp(2), dp(6), dp(2), dp(6));
        parent.addView(tv);
    }
}
