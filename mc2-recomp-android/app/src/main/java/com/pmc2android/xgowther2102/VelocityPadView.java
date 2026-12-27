package com.pmc2android.xgowther2102;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;
import java.util.Properties;

/**
 * Gamepad virtual nativo "Velocity" diseñado específicamente para Midnight Club II.
 * Soporta 4 plantillas (velocity / xbox / ps / switch), modo dirección (stick flotante o flechas),
 * multi-touch hasta 10 dedos, háptica, respeto de zonas seguras del HUD (minimapa, velocímetro/nitro)
 * y editor visual de posición/escala (60%–165%) persistido vía ProcessPrefs.
 */
public final class VelocityPadView extends View {

    public static final float MIN_SCALE = 0.60f;
    public static final float MAX_SCALE = 1.65f;

    public static final String TPL_VELOCITY = "velocity";
    public static final String TPL_XBOX = "xbox";
    public static final String TPL_PS = "ps";
    public static final String TPL_SWITCH = "switch";

    public static final int STEER_STICK = 0;
    public static final int STEER_ARROWS = 1;

    private static final String PREFS_LAYOUT = "mc2_pad_layout";
    private static final String[] ALL_TPLS = { TPL_VELOCITY, TPL_XBOX, TPL_PS, TPL_SWITCH };

    // DIK codes (DirectInput PC scancodes)
    private static final int DIK_ESCAPE = 0x01;
    private static final int DIK_MINUS = 0x0C;
    private static final int DIK_EQUALS = 0x0D;
    private static final int DIK_TAB = 0x0F;
    private static final int DIK_W = 0x11;
    private static final int DIK_RETURN = 0x1C;
    private static final int DIK_A = 0x1E;
    private static final int DIK_S = 0x1F;
    private static final int DIK_D = 0x20;
    private static final int DIK_F = 0x21;
    private static final int DIK_H = 0x23;
    private static final int DIK_SEMICOLON = 0x27;
    private static final int DIK_APOSTROPHE = 0x28;
    private static final int DIK_LSHIFT = 0x2A;
    private static final int DIK_X = 0x2D;
    private static final int DIK_C = 0x2E;
    private static final int DIK_B = 0x30;
    private static final int DIK_M = 0x32;
    private static final int DIK_SPACE = 0x39;
    private static final int DIK_NUMPAD0 = 0x52;
    private static final int DIK_UP = 0xC8;
    private static final int DIK_LEFT = 0xCB;
    private static final int DIK_RIGHT = 0xCD;
    private static final int DIK_DOWN = 0xD0;

    public interface ActionSink {
        void set(String source, int dikCode, boolean pressed);
    }

    public interface OnSelectionListener {
        void onControlSelected(String key, String label, float scale);
    }

    public interface OnUtilityListener {
        void onEditRequested();
    }

    private enum Shape { CIRCLE, PILL, PEDAL_GAS, PEDAL_BRAKE, ARROW_L, ARROW_R, STICK }

    private static final class Ctrl {
        final String key;
        final String displayNameEs;
        final String displayNameEn;
        String label;
        String sub;
        final int dik1;
        final int dik2;
        final Shape shape;
        int accent;
        boolean steerOnlyStick;
        boolean steerOnlyArrows;
        boolean isPrimaryBoost;
        boolean isMenuPill;
        int iconIdx = -1;

        // Default normalized position & dp base half-size
        float defNx, defNy;
        float baseHwDp, baseHhDp;

        // Custom overrides
        boolean hasCustom;
        float custNx, custNy;
        float scale = 1.0f;

        // Computed px bounds
        float cx, cy, hw, hh;
        int activePtr = -1;

        Ctrl(String key, String nameEs, String nameEn, String label, String sub,
             int dik1, int dik2, Shape shape, float defNx, float defNy, float baseHwDp, float baseHhDp) {
            this.key = key;
            this.displayNameEs = nameEs;
            this.displayNameEn = nameEn;
            this.label = label;
            this.sub = sub;
            this.dik1 = dik1;
            this.dik2 = dik2;
            this.shape = shape;
            this.defNx = defNx;
            this.defNy = defNy;
            this.baseHwDp = baseHwDp;
            this.baseHhDp = baseHhDp;
        }

        boolean hit(float x, float y, float slop) {
            if (shape == Shape.CIRCLE || shape == Shape.STICK) {
                float r = Math.max(hw, hh) + slop;
                float dx = x - cx, dy = y - cy;
                return dx * dx + dy * dy <= r * r;
            }
            return x >= cx - hw - slop && x <= cx + hw + slop
                && y >= cy - hh - slop && y <= cy + hh + slop;
        }
    }

    private final ActionSink sink;
    private Mc2Theme theme;
    private String template = TPL_VELOCITY;
    private int steerMode = STEER_STICK;
    private boolean floatingStick = true;
    private boolean hapticEnabled = true;
    private boolean hidePill = false;
    private int opacityPct = 85;
    private boolean editMode = false;
    private boolean es = true;
    private int insetL, insetT, insetR, insetB;
    private boolean hudVisible = false;
    private int hudPerfPos = GameConfig.PERF_POS_TOP_CENTER;
    private int hudLeftPx = 0, hudRightPx = 0, hudBottomPx = 0;

    private final Ctrl[] ctrls;
    private int selectedIdx = 0;
    private int dragPtr = -1;
    private float dragOffX, dragOffY;

    // Analog steering stick state
    private float stickOriginX, stickOriginY;
    private float stickKnobX, stickKnobY;
    private boolean stickHeld = false;
    private int stickPtr = -1;
    private float stickDeadzone = 0.16f;
    private boolean stLeft, stRight, stUp, stDown;

    // Quick edit pill
    private final RectF editPillRect = new RectF();
    private OnSelectionListener selectionListener;
    private OnUtilityListener utilityListener;

    private static final int[] VEL_ICON_RES = {
        R.drawable.ic_vel_gas,       // 0
        R.drawable.ic_vel_brake,     // 1
        R.drawable.ic_vel_nitro,     // 2
        R.drawable.ic_vel_handbrake, // 3
        R.drawable.ic_vel_steer_l,   // 4
        R.drawable.ic_vel_steer_r,   // 5
        R.drawable.ic_vel_weight,    // 6
        R.drawable.ic_vel_camera,    // 7
        R.drawable.ic_vel_rear,      // 8
        R.drawable.ic_vel_lights,    // 9
        R.drawable.ic_vel_horn,      // 10
        R.drawable.ic_vel_map,       // 11
        R.drawable.ic_vel_view,      // 12
        R.drawable.ic_vel_pause      // 13
    };

    private Bitmap[] velIcons;
    private boolean velIconsLoaded = false;

    // Paints & scratch objects
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guideTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF rect = new RectF();
    private final RectF iconRect = new RectF();
    private final Path path = new Path();

    // Nitro subtle pulse
    private float pulsePhase = 0f;
    private final Runnable pulseTick = new Runnable() {
        @Override
        public void run() {
            if (!isAttachedToWindow() || getVisibility() != VISIBLE || !TPL_VELOCITY.equals(template)) return;
            pulsePhase += 0.18f;
            invalidate();
            postDelayed(this, 65L);
        }
    };

    public VelocityPadView(Context ctx, Mc2Theme theme, ActionSink sink) {
        super(ctx);
        this.theme = theme != null ? theme : Mc2Theme.byId(Mc2Theme.ID_LA_NIGHT);
        this.sink = sink;
        this.es = !AppLang.isEn();

        // Ergonomic racing thumb arcs (CarX / GRID / Asphalt inspired): bottom corners for thumbs, top bar clear
        Ctrl stick = new Ctrl("stick", "Stick dirección", "Steering Stick", "L", "STEER",
            0, 0, Shape.STICK, 0.135f, 0.63f, 54f, 54f);
        stick.steerOnlyStick = true;

        Ctrl arrL = new Ctrl("arr_l", "Giro izquierda", "Steer Left", "<", "",
            DIK_LEFT, DIK_A, Shape.ARROW_L, 0.072f, 0.65f, 46f, 38f);
        arrL.steerOnlyArrows = true;
        arrL.iconIdx = 4;

        Ctrl arrR = new Ctrl("arr_r", "Giro derecha", "Steer Right", ">", "",
            DIK_RIGHT, DIK_D, Shape.ARROW_R, 0.196f, 0.65f, 46f, 38f);
        arrR.steerOnlyArrows = true;
        arrR.iconIdx = 5;

        Ctrl gas = new Ctrl("gas", "Acelerador (Gas)", "Gas Pedal", "GAS", "A",
            DIK_UP, DIK_RETURN, Shape.PEDAL_GAS, 0.922f, 0.65f, 40f, 56f);
        gas.iconIdx = 0;

        Ctrl brake = new Ctrl("brake", "Freno / Reversa", "Brake / Reverse", "BRK", "X",
            DIK_DOWN, 0, Shape.PEDAL_BRAKE, 0.808f, 0.70f, 36f, 38f);
        brake.iconIdx = 1;

        Ctrl nitro = new Ctrl("nitro", "Nitro / Boost", "Nitro / Boost", "NITRO", "RT",
            DIK_X, 0, Shape.CIRCLE, 0.806f, 0.47f, 30f, 30f);
        nitro.isPrimaryBoost = true;
        nitro.iconIdx = 2;

        Ctrl hand = new Ctrl("hand", "Freno de mano", "Handbrake", "DRIFT", "B",
            DIK_SPACE, DIK_B, Shape.PILL, 0.916f, 0.41f, 34f, 18f);
        hand.iconIdx = 3;

        Ctrl cam = new Ctrl("cam", "Cambiar cámara", "Camera", "CAM", "Y",
            DIK_C, 0, Shape.PILL, 0.640f, 0.082f, 24f, 14f);
        cam.iconIdx = 7;

        Ctrl back = new Ctrl("back", "Mirar atrás", "Look Back", "REAR", "LT",
            DIK_NUMPAD0, 0, Shape.PILL, 0.162f, 0.43f, 26f, 15f);
        back.iconIdx = 8;

        Ctrl weight = new Ctrl("weight", "Peso / Slipstream", "Weight / Shift", "PESO", "LB",
            DIK_LSHIFT, 0, Shape.PILL, 0.068f, 0.43f, 26f, 15f);
        weight.iconIdx = 6;

        Ctrl lights = new Ctrl("lights", "Luces", "Lights", "LUX", "L3",
            DIK_F, 0, Shape.PILL, 0.062f, 0.082f, 24f, 14f);
        lights.iconIdx = 9;

        Ctrl horn = new Ctrl("horn", "Claxon", "Horn", "HORN", "RB",
            DIK_H, 0, Shape.PILL, 0.138f, 0.082f, 24f, 14f);
        horn.iconIdx = 10;

        Ctrl map = new Ctrl("map", "Mapa", "Map", "MAP", "R3",
            DIK_M, 0, Shape.PILL, 0.715f, 0.082f, 24f, 14f);
        map.iconIdx = 11;

        Ctrl view = new Ctrl("view", "Vista / Tabla", "View / Board", "VIEW", "",
            DIK_TAB, 0, Shape.PILL, 0.790f, 0.082f, 24f, 14f);
        view.isMenuPill = true;
        view.iconIdx = 12;

        Ctrl menu = new Ctrl("menu", "Pausa / Menú", "Pause / Menu", "MENU", "",
            DIK_ESCAPE, 0, Shape.PILL, 0.865f, 0.082f, 24f, 14f);
        menu.isMenuPill = true;
        menu.iconIdx = 13;

        // Compact diamond D-pad under top-left bar (drawn with vector triangles, zero emoji/symbol glyphs)
        Ctrl dUp = new Ctrl("dup", "D-Pad Arriba", "D-Pad Up", "UP", "",
            DIK_SEMICOLON, DIK_UP, Shape.CIRCLE, 0.088f, 0.195f, 12.5f, 12.5f);
        Ctrl dDn = new Ctrl("ddn", "D-Pad Abajo", "D-Pad Down", "DN", "",
            DIK_APOSTROPHE, DIK_DOWN, Shape.CIRCLE, 0.088f, 0.315f, 12.5f, 12.5f);
        Ctrl dLt = new Ctrl("dlt", "D-Pad Izquierda", "D-Pad Left", "LT", "",
            DIK_MINUS, DIK_LEFT, Shape.CIRCLE, 0.052f, 0.255f, 12.5f, 12.5f);
        Ctrl dRt = new Ctrl("drt", "D-Pad Derecha", "D-Pad Right", "RT", "",
            DIK_EQUALS, DIK_RIGHT, Shape.CIRCLE, 0.124f, 0.255f, 12.5f, 12.5f);

        ctrls = new Ctrl[]{
            stick, arrL, arrR, gas, brake, nitro, hand,
            cam, back, weight, lights, horn, map,
            view, menu, dUp, dDn, dLt, dRt
        };

        strokePaint.setStyle(Paint.Style.STROKE);
        glowPaint.setStyle(Paint.Style.STROKE);
        textPaint.setTypeface(Mc2Theme.fontExtraBold(ctx));
        textPaint.setTextAlign(Paint.Align.CENTER);
        subPaint.setTypeface(Typeface.MONOSPACE);
        subPaint.setTextAlign(Paint.Align.CENTER);
        guidePaint.setStyle(Paint.Style.STROKE);
        guidePaint.setStrokeWidth(Math.max(1f, dp(1.2f)));
        guidePaint.setPathEffect(new DashPathEffect(new float[]{ dp(6), dp(4) }, 0));
        guideTextPaint.setTypeface(Typeface.MONOSPACE);
        guideTextPaint.setTextAlign(Paint.Align.CENTER);
        guideTextPaint.setTextSize(sp(9.5f));

        applyTemplateVisuals();
        loadCustomLayout();
    }

    private float dp(float v) { return Mc2Theme.dp(getContext(), v); }
    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
    }

    public void setTheme(Mc2Theme th) {
        if (th == null) return;
        this.theme = th;
        applyTemplateVisuals();
        invalidate();
    }

    public void setSafeInsets(int l, int t, int r, int b) {
        insetL = l; insetT = t; insetR = r; insetB = b;
        recomputeLayout(getWidth(), getHeight());
        invalidate();
    }

    public void setSteerMode(int mode) {
        int nm = (mode == STEER_ARROWS) ? STEER_ARROWS : STEER_STICK;
        if (nm != steerMode) {
            resetTouches();
            steerMode = nm;
            invalidate();
        }
    }

    public int getSteerMode() { return steerMode; }

    public void setFloatingStick(boolean floating) { this.floatingStick = floating; }
    public void setHapticEnabled(boolean enabled) { this.hapticEnabled = enabled; }
    public void setHidePill(boolean hide) { this.hidePill = hide; invalidate(); }
    public boolean isPillHidden() { return hidePill; }

    public void setOpacityPct(int pct) {
        opacityPct = Math.max(20, Math.min(100, pct));
        invalidate();
    }

    public int getOpacityPct() { return opacityPct; }

    public void setDeadzonePct(int pct) {
        stickDeadzone = Math.max(0.05f, Math.min(0.45f, pct / 100f));
    }

    public void setOnSelectionListener(OnSelectionListener l) { this.selectionListener = l; }
    public void setOnUtilityListener(OnUtilityListener l) { this.utilityListener = l; }

    public String getTemplate() { return template; }

    public void setPadTemplate(String tpl) {
        String norm = (tpl == null) ? TPL_VELOCITY : tpl.trim().toLowerCase(Locale.ROOT);
        if (!TPL_XBOX.equals(norm) && !TPL_PS.equals(norm) && !TPL_SWITCH.equals(norm)) {
            norm = TPL_VELOCITY;
        }
        if (!norm.equals(template)) {
            resetTouches();
            template = norm;
            loadCustomLayout();
        }
        applyTemplateVisuals();
        recomputeLayout(getWidth(), getHeight());
        invalidate();
    }

    public void setEditMode(boolean enabled) {
        if (editMode == enabled) return;
        resetTouches();
        editMode = enabled;
        dragPtr = -1;
        if (editMode) {
            for (int i = 0; i < ctrls.length; i++) {
                if (isCtrlVisible(ctrls[i])) { selectedIdx = i; break; }
            }
            notifySelection();
        }
        invalidate();
    }

    public boolean isEditMode() { return editMode; }

    public String getSelectedLabel() {
        Ctrl c = ctrls[Math.max(0, Math.min(ctrls.length - 1, selectedIdx))];
        return es ? c.displayNameEs : c.displayNameEn;
    }

    public float getSelectedScale() {
        return ctrls[Math.max(0, Math.min(ctrls.length - 1, selectedIdx))].scale;
    }

    public void setSelectedScale(float sc) {
        Ctrl c = ctrls[Math.max(0, Math.min(ctrls.length - 1, selectedIdx))];
        c.scale = Math.max(MIN_SCALE, Math.min(MAX_SCALE, sc));
        c.hasCustom = true;
        recomputeLayout(getWidth(), getHeight());
        invalidate();
    }

    private void notifySelection() {
        if (selectionListener != null) {
            Ctrl c = ctrls[Math.max(0, Math.min(ctrls.length - 1, selectedIdx))];
            selectionListener.onControlSelected(c.key, es ? c.displayNameEs : c.displayNameEn, c.scale);
        }
    }

    public void resetCustomLayout() {
        final String prefix = "tpl_" + template + "_";
        ProcessPrefs.update(getContext(), PREFS_LAYOUT, p -> {
            for (Ctrl c : ctrls) {
                p.remove(prefix + c.key + "_x");
                p.remove(prefix + c.key + "_y");
                p.remove(prefix + c.key + "_s");
            }
        });
        for (Ctrl c : ctrls) {
            c.hasCustom = false;
            c.scale = 1.0f;
        }
        recomputeLayout(getWidth(), getHeight());
        notifySelection();
        invalidate();
    }

    public void saveCustomLayout() {
        final String prefix = "tpl_" + template + "_";
        ProcessPrefs.update(getContext(), PREFS_LAYOUT, p -> {
            for (Ctrl c : ctrls) {
                if (c.hasCustom) {
                    p.setProperty(prefix + c.key + "_x", String.format(Locale.US, "%.4f", c.custNx));
                    p.setProperty(prefix + c.key + "_y", String.format(Locale.US, "%.4f", c.custNy));
                    p.setProperty(prefix + c.key + "_s", String.format(Locale.US, "%.3f", c.scale));
                }
            }
        });
    }

    public void loadCustomLayout() {
        Properties p = ProcessPrefs.load(getContext(), PREFS_LAYOUT);
        String prefix = "tpl_" + template + "_";
        for (Ctrl c : ctrls) {
            String sx = p.getProperty(prefix + c.key + "_x");
            String sy = p.getProperty(prefix + c.key + "_y");
            String ss = p.getProperty(prefix + c.key + "_s");
            if (sx != null && sy != null) {
                try {
                    c.custNx = Float.parseFloat(sx);
                    c.custNy = Float.parseFloat(sy);
                    c.scale = ss != null ? Math.max(MIN_SCALE, Math.min(MAX_SCALE, Float.parseFloat(ss))) : 1.0f;
                    c.hasCustom = true;
                    continue;
                } catch (NumberFormatException ignored) {}
            }
            c.hasCustom = false;
            c.scale = 1.0f;
        }
    }

    public static void resetAllCustomLayouts(Context ctx) {
        ProcessPrefs.clear(ctx, PREFS_LAYOUT);
    }

    public static int countCustomizedControls(Context ctx) {
        if (ctx == null) return 0;
        Properties p = ProcessPrefs.load(ctx, PREFS_LAYOUT);
        int count = 0;
        for (Object k : p.keySet()) {
            String s = String.valueOf(k);
            if (s.endsWith("_x")) count++;
        }
        return count;
    }

    private void applyTemplateVisuals() {
        boolean vel = TPL_VELOCITY.equals(template);
        boolean ps = TPL_PS.equals(template);
        boolean sw = TPL_SWITCH.equals(template);

        for (Ctrl c : ctrls) {
            c.accent = theme.border;
            switch (c.key) {
                case "gas":
                    c.label = vel ? "GAS" : (ps ? "PS_CROSS" : (sw ? "B" : "A"));
                    c.sub = vel ? (es ? "ACEL." : "THROT") : "GAS";
                    c.accent = vel ? theme.ok : (ps ? Color.parseColor("#5B9BFF") : (sw ? Color.parseColor("#E6E6EE") : Color.parseColor("#4CAF50")));
                    break;
                case "brake":
                    c.label = vel ? (es ? "FRENO" : "BRAKE") : (ps ? "PS_SQUARE" : (sw ? "Y" : "X"));
                    c.sub = vel ? (es ? "REV." : "REV") : "BRK";
                    c.accent = vel ? theme.err : (ps ? Color.parseColor("#F072B6") : (sw ? Color.parseColor("#E6E6EE") : Color.parseColor("#2196F3")));
                    break;
                case "hand":
                    c.label = vel ? (es ? "MANO" : "DRIFT") : (ps ? "PS_CIRCLE" : (sw ? "A" : "B"));
                    c.sub = "EB";
                    c.accent = vel ? theme.warn : (ps ? Color.parseColor("#FF5A5F") : (sw ? Color.parseColor("#FF5C5C") : Color.parseColor("#E53935")));
                    break;
                case "cam":
                    c.label = vel ? (es ? "CAM" : "CAM") : (ps ? "PS_TRI" : (sw ? "X" : "Y"));
                    c.sub = "";
                    c.accent = vel ? theme.accent2 : (ps ? Color.parseColor("#4CD964") : (sw ? Color.parseColor("#4FC3F7") : Color.parseColor("#FBC02D")));
                    break;
                case "nitro":
                    c.label = "NITRO";
                    c.sub = ps ? "R2" : (sw ? "ZR" : "RT");
                    c.accent = vel ? theme.accent2 : theme.accent;
                    break;
                case "back":
                    c.label = es ? "ATRÁS" : "REAR";
                    c.sub = ps ? "L2" : (sw ? "ZL" : "LT");
                    c.accent = theme.accent2;
                    break;
                case "weight":
                    c.label = es ? "PESO" : "SHIFT";
                    c.sub = ps ? "L1" : (sw ? "L" : "LB");
                    c.accent = theme.textMuted;
                    break;
                case "horn":
                    c.label = es ? "CLAXON" : "HORN";
                    c.sub = ps ? "R1" : (sw ? "R" : "RB");
                    c.accent = theme.textMuted;
                    break;
                case "lights":
                    c.label = es ? "LUCES" : "LIGHT";
                    c.sub = ps || sw ? "L3" : "LS";
                    c.accent = theme.warn;
                    break;
                case "map":
                    c.label = es ? "MAPA" : "MAP";
                    c.sub = ps || sw ? "R3" : "RS";
                    c.accent = theme.accent2;
                    break;
                case "view":
                    c.label = ps ? "SHARE" : (sw ? "-" : "VIEW");
                    c.accent = theme.textMuted;
                    break;
                case "menu":
                    c.label = ps ? "OPT" : (sw ? "+" : "MENU");
                    c.accent = theme.textMuted;
                    break;
                case "stick":
                case "arr_l":
                case "arr_r":
                    c.accent = theme.accent2;
                    break;
                default:
                    c.accent = theme.textMuted;
                    break;
            }
        }
    }

    private boolean isCtrlVisible(Ctrl c) {
        if (c.steerOnlyStick && steerMode != STEER_STICK) return false;
        if (c.steerOnlyArrows && steerMode != STEER_ARROWS) return false;
        return true;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        removeCallbacks(pulseTick);
        if (TPL_VELOCITY.equals(template)) post(pulseTick);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(pulseTick);
        resetTouches();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        recomputeLayout(w, h);
    }

    private void recomputeLayout(int w, int h) {
        if (w <= 0 || h <= 0) return;
        float safeL = Math.max(dp(6), insetL);
        float safeR = Math.max(dp(6), insetR);
        float safeT = Math.max(dp(6), insetT);
        float safeB = Math.max(dp(6), insetB);
        float usableW = Math.max(1f, w - safeL - safeR);
        float usableH = Math.max(1f, h - safeT - safeB);

        for (Ctrl c : ctrls) {
            float nx = c.hasCustom ? c.custNx : c.defNx;
            float ny = c.hasCustom ? c.custNy : c.defNy;
            c.hw = dp(c.baseHwDp * c.scale);
            c.hh = dp(c.baseHhDp * c.scale);
            c.cx = safeL + nx * usableW;
            c.cy = safeT + ny * usableH;
            c.cx = Math.max(c.hw + dp(4), Math.min(w - c.hw - dp(4), c.cx));
            c.cy = Math.max(c.hh + dp(4), Math.min(h - c.hh - dp(4), c.cy));
        }

        // Edit pill tucked cleanly under top-right MENU button (42x24dp, zero emoji)
        float hw = dp(21), hh = dp(12);
        float ex = w - Math.max(dp(12), insetR) - dp(26);
        float ey = Math.max(dp(12), insetT) + dp(58);
        editPillRect.set(ex - hw, ey - hh, ex + hw, ey + hh);

        // Dynamic evasion against PP4D-style top metrics bar (IZQ / CEN / DER)
        if (!editMode && hudVisible && hudBottomPx > 0 && hudRightPx > hudLeftPx) {
            float padPx = dp(8);
            float hL = hudLeftPx - padPx;
            float hR = hudRightPx + padPx;
            float hB = hudBottomPx + padPx;

            // Check top-left cluster (lights, horn)
            float lMinX = Float.MAX_VALUE, lMaxX = -Float.MAX_VALUE, lMinY = Float.MAX_VALUE;
            for (Ctrl c : ctrls) {
                if (!c.hasCustom && ("lights".equals(c.key) || "horn".equals(c.key))) {
                    lMinX = Math.min(lMinX, c.cx - c.hw);
                    lMaxX = Math.max(lMaxX, c.cx + c.hw);
                    lMinY = Math.min(lMinY, c.cy - c.hh);
                }
            }
            if (lMinX < lMaxX && lMaxX >= hL && lMinX <= hR && lMinY < hB) {
                float dyL = hB - lMinY;
                float dDnBot = 0f;
                for (Ctrl c : ctrls) {
                    if (!c.hasCustom && ("lights".equals(c.key) || "horn".equals(c.key)
                            || "dup".equals(c.key) || "ddn".equals(c.key)
                            || "dlt".equals(c.key) || "drt".equals(c.key))) {
                        c.cy = Math.min(h - c.hh - dp(4), c.cy + dyL);
                        if ("ddn".equals(c.key)) dDnBot = c.cy + c.hh;
                    }
                }
                if (dDnBot > 0f) {
                    float minWtY = dDnBot + dp(6);
                    float wTop = Float.MAX_VALUE;
                    for (Ctrl c : ctrls) {
                        if (!c.hasCustom && ("weight".equals(c.key) || "back".equals(c.key))) {
                            wTop = Math.min(wTop, c.cy - c.hh);
                        }
                    }
                    if (wTop < minWtY) {
                        float dyW = minWtY - wTop;
                        for (Ctrl c : ctrls) {
                            if (!c.hasCustom && ("weight".equals(c.key) || "back".equals(c.key))) {
                                c.cy = Math.min(h - c.hh - dp(4), c.cy + dyW);
                            }
                        }
                    }
                }
            }

            // Check top-right cluster (cam, map, view, menu)
            float rMinX = Float.MAX_VALUE, rMaxX = -Float.MAX_VALUE, rMinY = Float.MAX_VALUE;
            for (Ctrl c : ctrls) {
                if (!c.hasCustom && ("cam".equals(c.key) || "map".equals(c.key)
                        || "view".equals(c.key) || "menu".equals(c.key))) {
                    rMinX = Math.min(rMinX, c.cx - c.hw);
                    rMaxX = Math.max(rMaxX, c.cx + c.hw);
                    rMinY = Math.min(rMinY, c.cy - c.hh);
                }
            }
            if (rMinX < rMaxX && rMaxX >= hL && rMinX <= hR && rMinY < hB) {
                float dyR = hB - rMinY;
                for (Ctrl c : ctrls) {
                    if (!c.hasCustom && ("cam".equals(c.key) || "map".equals(c.key)
                            || "view".equals(c.key) || "menu".equals(c.key))) {
                        c.cy = Math.min(h - c.hh - dp(4), c.cy + dyR);
                    }
                }
            }
        }
    }

    public void setPerfHudBounds(boolean visible, int perfPos, int leftPx, int rightPx, int bottomPx) {
        if (hudVisible == visible && hudPerfPos == perfPos
                && Math.abs(hudLeftPx - leftPx) <= 3
                && Math.abs(hudRightPx - rightPx) <= 3
                && Math.abs(hudBottomPx - bottomPx) <= 3) {
            return;
        }
        hudVisible = visible;
        hudPerfPos = perfPos;
        hudLeftPx = leftPx;
        hudRightPx = rightPx;
        hudBottomPx = bottomPx;
        if (getWidth() > 0 && getHeight() > 0) {
            recomputeLayout(getWidth(), getHeight());
            invalidate();
        }
    }

    public void resetTouches() {
        for (Ctrl c : ctrls) {
            if (c.activePtr != -1) {
                c.activePtr = -1;
                emitCtrl(c, false);
            }
        }
        if (stickHeld || stickPtr != -1) {
            stickHeld = false;
            stickPtr = -1;
            applyStickDirs(false, false, false, false);
        }
        invalidate();
    }

    private void emitCtrl(Ctrl c, boolean down) {
        if (sink == null) return;
        String src = "vel-" + c.key;
        if (c.dik1 > 0) sink.set(src, c.dik1, down);
        if (c.dik2 > 0) sink.set(src, c.dik2, down);
    }

    private void applyStickDirs(boolean l, boolean r, boolean u, boolean d) {
        if (sink == null) return;
        if (l != stLeft) { stLeft = l; sink.set("vel-stk", DIK_LEFT, l); sink.set("vel-stk", DIK_A, l); }
        if (r != stRight) { stRight = r; sink.set("vel-stk", DIK_RIGHT, r); sink.set("vel-stk", DIK_D, r); }
        if (u != stUp) { stUp = u; sink.set("vel-stk", DIK_W, u); }
        if (d != stDown) { stDown = d; sink.set("vel-stk", DIK_S, d); }
    }

    private void hapticTick() {
        if (hapticEnabled) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
    }

    // ------------------------------------------------------------------ Drawing

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (editMode) {
            drawEditorGuides(canvas, w, h);
        }

        float alphaMul = editMode ? Math.max(0.82f, opacityPct / 100f) : (opacityPct / 100f);
        int baseAlpha = Math.round(132 * alphaMul);
        int activeAlpha = Math.round(215 * alphaMul);
        int strokeAlpha = Math.round(205 * alphaMul);
        int textAlpha = Math.round(248 * alphaMul);

        // Quick edit pill ("EDIT") when not hidden and not in edit mode
        if (!editMode && !hidePill && utilityListener != null) {
            fillPaint.setShader(null);
            fillPaint.setColor(Mc2Theme.withAlpha(theme.panel, Math.round(178 * alphaMul)));
            strokePaint.setColor(Mc2Theme.withAlpha(theme.border, strokeAlpha));
            strokePaint.setStrokeWidth(Math.max(1f, dp(1)));
            float rad = editPillRect.height() * 0.4f;
            canvas.drawRoundRect(editPillRect, rad, rad, fillPaint);
            canvas.drawRoundRect(editPillRect, rad, rad, strokePaint);
            textPaint.setColor(Mc2Theme.withAlpha(theme.ivory, textAlpha));
            textPaint.setTextSize(sp(8.2f));
            drawCenteredText(canvas, "EDIT", editPillRect.centerX(), editPillRect.centerY(), textPaint);
        }

        for (int i = 0; i < ctrls.length; i++) {
            Ctrl c = ctrls[i];
            if (!isCtrlVisible(c)) continue;
            boolean pressed = !editMode && (c.activePtr != -1 || (c.shape == Shape.STICK && stickHeld));
            if (c.shape == Shape.STICK) {
                drawStick(canvas, c, baseAlpha, strokeAlpha, textAlpha);
            } else if (c.shape == Shape.PEDAL_GAS || c.shape == Shape.PEDAL_BRAKE) {
                drawPedal(canvas, c, pressed, baseAlpha, activeAlpha, strokeAlpha, textAlpha);
            } else if (c.shape == Shape.ARROW_L || c.shape == Shape.ARROW_R) {
                drawArrowPaddle(canvas, c, pressed, baseAlpha, activeAlpha, strokeAlpha, textAlpha);
            } else if (c.shape == Shape.CIRCLE) {
                drawCircleBtn(canvas, c, pressed, baseAlpha, activeAlpha, strokeAlpha, textAlpha);
            } else {
                drawPillBtn(canvas, c, pressed, baseAlpha, activeAlpha, strokeAlpha, textAlpha);
            }

            if (editMode && i == selectedIdx) {
                rect.set(c.cx - c.hw - dp(4), c.cy - c.hh - dp(4), c.cx + c.hw + dp(4), c.cy + c.hh + dp(4));
                glowPaint.setColor(theme.accent);
                glowPaint.setStrokeWidth(Math.max(2f, dp(2)));
                canvas.drawRoundRect(rect, dp(8), dp(8), glowPaint);
            }
        }
    }

    private void drawEditorGuides(Canvas canvas, int w, int h) {
        guidePaint.setColor(Mc2Theme.withAlpha(theme.border, 95));
        for (int i = 1; i < 6; i++) {
            float x = w * (i / 6f);
            canvas.drawLine(x, 0, x, h, guidePaint);
        }
        for (int i = 1; i < 4; i++) {
            float y = h * (i / 4f);
            canvas.drawLine(0, y, w, y, guidePaint);
        }
        // MC2 HUD safe-zone outlines (Minimap bottom-left, Speedometer + Nitro bottom-right)
        guidePaint.setColor(Mc2Theme.withAlpha(theme.accent2, 160));
        rect.set(dp(10), h * 0.72f, w * 0.24f, h - dp(8));
        canvas.drawRoundRect(rect, dp(8), dp(8), guidePaint);
        guideTextPaint.setColor(Mc2Theme.withAlpha(theme.accent2, 220));
        canvas.drawText("MINIMAP", rect.centerX(), rect.centerY(), guideTextPaint);

        guidePaint.setColor(Mc2Theme.withAlpha(theme.accent, 160));
        rect.set(w * 0.76f, h * 0.72f, w - dp(10), h - dp(8));
        canvas.drawRoundRect(rect, dp(8), dp(8), guidePaint);
        guideTextPaint.setColor(Mc2Theme.withAlpha(theme.accent, 220));
        canvas.drawText("SPEEDO / NITRO", rect.centerX(), rect.centerY(), guideTextPaint);
    }

    private void drawStick(Canvas canvas, Ctrl c, int baseA, int strokeA, int textA) {
        float ox = (floatingStick && stickHeld && !editMode) ? stickOriginX : c.cx;
        float oy = (floatingStick && stickHeld && !editMode) ? stickOriginY : c.cy;
        float kx = (stickHeld && !editMode) ? stickKnobX : ox;
        float ky = (stickHeld && !editMode) ? stickKnobY : oy;
        float r = c.hw;

        // Outer steering ring
        fillPaint.setShader(null);
        fillPaint.setColor(Mc2Theme.withAlpha(theme.bg, Math.round(baseA * 0.85f)));
        canvas.drawCircle(ox, oy, r, fillPaint);
        strokePaint.setColor(Mc2Theme.withAlpha(stickHeld ? theme.accent2 : c.accent, strokeA));
        strokePaint.setStrokeWidth(Math.max(1.5f, dp(stickHeld ? 2.4f : 1.5f)));
        canvas.drawCircle(ox, oy, r, strokePaint);

        // Velocity steering arc chevrons
        if (TPL_VELOCITY.equals(template)) {
            strokePaint.setColor(Mc2Theme.withAlpha(theme.accent2, Math.round(strokeA * 0.55f)));
            strokePaint.setStrokeWidth(Math.max(1f, dp(1.2f)));
            rect.set(ox - r * 0.78f, oy - r * 0.78f, ox + r * 0.78f, oy + r * 0.78f);
            canvas.drawArc(rect, 155, 50, false, strokePaint);
            canvas.drawArc(rect, -25, 50, false, strokePaint);
        }

        // Thumb knob
        float kr = r * 0.44f;
        fillPaint.setColor(Mc2Theme.withAlpha(stickHeld ? theme.accent2 : theme.panelAlt, Math.round(textA * 0.72f)));
        canvas.drawCircle(kx, ky, kr, fillPaint);
        strokePaint.setColor(Mc2Theme.withAlpha(stickHeld ? theme.ivory : c.accent, textA));
        strokePaint.setStrokeWidth(Math.max(1.5f, dp(1.8f)));
        canvas.drawCircle(kx, ky, kr, strokePaint);
    }

    private Bitmap getVelIcon(Ctrl c) {
        if (!TPL_VELOCITY.equals(template) || c.iconIdx < 0 || c.iconIdx >= VEL_ICON_RES.length) {
            return null;
        }
        if (!velIconsLoaded) {
            velIconsLoaded = true;
            velIcons = new Bitmap[VEL_ICON_RES.length];
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inScaled = false;
            for (int i = 0; i < VEL_ICON_RES.length; i++) {
                try {
                    velIcons[i] = BitmapFactory.decodeResource(getResources(), VEL_ICON_RES[i], opts);
                } catch (Throwable ignored) {
                    velIcons[i] = null;
                }
            }
        }
        return velIcons != null ? velIcons[c.iconIdx] : null;
    }

    private void drawIconBitmap(Canvas canvas, Bitmap bmp, float cx, float cy, float size, int alpha) {
        float half = size * 0.5f;
        iconRect.set(cx - half, cy - half, cx + half, cy + half);
        bmpPaint.setAlpha(alpha);
        canvas.drawBitmap(bmp, null, iconRect, bmpPaint);
    }

    private void drawPedal(Canvas canvas, Ctrl c, boolean pressed, int baseA, int activeA, int strokeA, int textA) {
        float l = c.cx - c.hw, t = c.cy - c.hh, r = c.cx + c.hw, b = c.cy + c.hh;
        boolean vel = TPL_VELOCITY.equals(template);
        path.reset();
        if (vel) {
            float skew = (c.shape == Shape.PEDAL_GAS) ? c.hw * 0.16f : -c.hw * 0.12f;
            float rad = dp(8);
            path.moveTo(l + skew + rad, t);
            path.lineTo(r + skew - rad, t);
            path.lineTo(r - skew, b);
            path.lineTo(l - skew, b);
            path.close();
        } else {
            rect.set(l, t, r, b);
            path.addRoundRect(rect, dp(16), dp(16), Path.Direction.CW);
        }

        if (pressed) {
            fillPaint.setShader(new LinearGradient(l, b, l, t,
                Mc2Theme.withAlpha(c.accent, activeA),
                Mc2Theme.withAlpha(theme.panelAlt, activeA), Shader.TileMode.CLAMP));
        } else {
            fillPaint.setShader(null);
            fillPaint.setColor(Mc2Theme.withAlpha(theme.panel, baseA));
        }
        canvas.drawPath(path, fillPaint);
        fillPaint.setShader(null);

        Bitmap icon = getVelIcon(c);
        // Velocity pedal grip ribs only when icon bitmap is unavailable
        if (vel && icon == null) {
            strokePaint.setColor(Mc2Theme.withAlpha(c.accent, Math.round(strokeA * (pressed ? 0.85f : 0.35f))));
            strokePaint.setStrokeWidth(Math.max(1f, dp(1.2f)));
            for (int i = 1; i <= 3; i++) {
                float ry = t + (b - t) * (0.22f + i * 0.12f);
                canvas.drawLine(l + c.hw * 0.42f, ry, r - c.hw * 0.42f, ry, strokePaint);
            }
        }

        strokePaint.setColor(Mc2Theme.withAlpha(pressed ? theme.ivory : c.accent, strokeA));
        strokePaint.setStrokeWidth(Math.max(1.5f, dp(pressed ? 2.4f : 1.6f)));
        canvas.drawPath(path, strokePaint);

        if (icon != null) {
            float sz = Math.min(c.hw * 1.48f, c.hh * 1.30f) * (pressed ? 1.08f : 1.0f);
            drawIconBitmap(canvas, icon, c.cx, c.cy - c.hh * 0.14f, sz, textA);
            textPaint.setColor(Mc2Theme.withAlpha(pressed ? theme.ivory : c.accent, textA));
            textPaint.setTextSize(sp(c.shape == Shape.PEDAL_GAS ? 9.2f : 8.2f));
            drawCenteredText(canvas, c.label, c.cx, b - c.hh * 0.25f, textPaint);
        } else if (isPsGlyph(c.label)) {
            drawPsGlyph(canvas, c.label, c.cx, b - c.hh * 0.58f, Math.min(c.hw, c.hh) * 0.42f,
                Mc2Theme.withAlpha(pressed ? theme.ivory : c.accent, textA));
        } else {
            textPaint.setColor(Mc2Theme.withAlpha(pressed ? theme.ivory : c.accent, textA));
            textPaint.setTextSize(sp(vel ? (c.shape == Shape.PEDAL_GAS ? 13.5f : 10.5f) : 14f));
            drawCenteredText(canvas, c.label, c.cx, b - c.hh * 0.45f, textPaint);
        }
    }

    private void drawArrowPaddle(Canvas canvas, Ctrl c, boolean pressed, int baseA, int activeA, int strokeA, int textA) {
        rect.set(c.cx - c.hw, c.cy - c.hh, c.cx + c.hw, c.cy + c.hh);
        fillPaint.setShader(null);
        fillPaint.setColor(Mc2Theme.withAlpha(pressed ? c.accent : theme.panel, pressed ? activeA : baseA));
        canvas.drawRoundRect(rect, dp(10), dp(10), fillPaint);

        strokePaint.setColor(Mc2Theme.withAlpha(pressed ? theme.ivory : c.accent, strokeA));
        strokePaint.setStrokeWidth(Math.max(1.5f, dp(pressed ? 2.4f : 1.6f)));
        canvas.drawRoundRect(rect, dp(10), dp(10), strokePaint);

        Bitmap icon = getVelIcon(c);
        if (icon != null) {
            float sz = Math.min(c.hw * 1.48f, c.hh * 1.56f) * (pressed ? 1.08f : 1.0f);
            drawIconBitmap(canvas, icon, c.cx, c.cy, sz, textA);
        } else {
            drawTriangle(canvas, c.cx, c.cy, Math.min(c.hw, c.hh) * 0.42f,
                c.shape == Shape.ARROW_L ? 2 : 3,
                Mc2Theme.withAlpha(pressed ? theme.accentText : theme.ivory, textA));
        }
    }

    private void drawCircleBtn(Canvas canvas, Ctrl c, boolean pressed, int baseA, int activeA, int strokeA, int textA) {
        float r = c.hw;
        fillPaint.setShader(null);
        fillPaint.setColor(Mc2Theme.withAlpha(pressed ? c.accent : theme.panel, pressed ? activeA : baseA));
        canvas.drawCircle(c.cx, c.cy, r, fillPaint);

        // Subtle pulse ring on NITRO in Velocity theme
        if (c.isPrimaryBoost && TPL_VELOCITY.equals(template) && !pressed) {
            float p = 0.5f + 0.5f * (float) Math.sin(pulsePhase);
            glowPaint.setColor(Mc2Theme.withAlpha(c.accent, Math.round(45 + 75 * p)));
            glowPaint.setStrokeWidth(Math.max(1.5f, dp(1.5f + 1.5f * p)));
            canvas.drawCircle(c.cx, c.cy, r + dp(2 + 2.5f * p), glowPaint);
        }

        strokePaint.setColor(Mc2Theme.withAlpha(pressed ? theme.ivory : c.accent, strokeA));
        strokePaint.setStrokeWidth(Math.max(1.5f, dp(pressed ? 2.4f : 1.6f)));
        canvas.drawCircle(c.cx, c.cy, r, strokePaint);

        Bitmap icon = getVelIcon(c);
        if (icon != null) {
            float sz = r * 1.46f * (pressed ? 1.08f : 1.0f);
            drawIconBitmap(canvas, icon, c.cx, c.cy, sz, textA);
        } else if ("dup".equals(c.key) || "ddn".equals(c.key) || "dlt".equals(c.key) || "drt".equals(c.key)) {
            int dir = "dup".equals(c.key) ? 0 : ("ddn".equals(c.key) ? 1 : ("dlt".equals(c.key) ? 2 : 3));
            drawTriangle(canvas, c.cx, c.cy, r * 0.42f, dir,
                Mc2Theme.withAlpha(pressed ? theme.accentText : theme.ivory, textA));
        } else {
            textPaint.setColor(Mc2Theme.withAlpha(pressed ? theme.accentText : theme.ivory, textA));
            textPaint.setTextSize(sp(c.isPrimaryBoost ? 9.8f : 10.2f));
            drawCenteredText(canvas, c.label, c.cx, c.cy - (c.sub.isEmpty() ? 0 : dp(2)), textPaint);
            if (!c.sub.isEmpty() && r >= dp(22)) {
                subPaint.setColor(Mc2Theme.withAlpha(pressed ? theme.accentText : theme.textMuted, textA));
                subPaint.setTextSize(sp(7.2f));
                drawCenteredText(canvas, c.sub, c.cx, c.cy + dp(10), subPaint);
            }
        }
    }

    private void drawPillBtn(Canvas canvas, Ctrl c, boolean pressed, int baseA, int activeA, int strokeA, int textA) {
        rect.set(c.cx - c.hw, c.cy - c.hh, c.cx + c.hw, c.cy + c.hh);
        float rad = c.hh;
        fillPaint.setShader(null);
        fillPaint.setColor(Mc2Theme.withAlpha(pressed ? c.accent : theme.panel, pressed ? activeA : baseA));
        canvas.drawRoundRect(rect, rad, rad, fillPaint);

        strokePaint.setColor(Mc2Theme.withAlpha(pressed ? theme.ivory : c.accent, strokeA));
        strokePaint.setStrokeWidth(Math.max(1.2f, dp(pressed ? 2.2f : 1.3f)));
        canvas.drawRoundRect(rect, rad, rad, strokePaint);

        Bitmap icon = getVelIcon(c);
        if (icon != null) {
            float sz = Math.min(c.hh * 1.56f, c.hw * 1.36f) * (pressed ? 1.08f : 1.0f);
            drawIconBitmap(canvas, icon, c.cx, c.cy, sz, textA);
        } else if (isPsGlyph(c.label)) {
            drawPsGlyph(canvas, c.label, c.cx, c.cy, Math.min(c.hh * 0.56f, c.hw * 0.42f),
                Mc2Theme.withAlpha(pressed ? theme.accentText : theme.ivory, textA));
        } else {
            textPaint.setColor(Mc2Theme.withAlpha(pressed ? theme.accentText : theme.ivory, textA));
            textPaint.setTextSize(sp(c.isMenuPill ? 8.2f : 8.8f));
            drawCenteredText(canvas, c.label, c.cx, c.cy, textPaint);
        }
    }

    private static boolean isPsGlyph(String lbl) {
        return "PS_CROSS".equals(lbl) || "PS_SQUARE".equals(lbl)
            || "PS_CIRCLE".equals(lbl) || "PS_TRI".equals(lbl);
    }

    private void drawPsGlyph(Canvas canvas, String lbl, float cx, float cy, float r, int color) {
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(Math.max(1.8f, dp(2.0f)));
        if ("PS_CIRCLE".equals(lbl)) {
            canvas.drawCircle(cx, cy, r, strokePaint);
        } else if ("PS_SQUARE".equals(lbl)) {
            canvas.drawRect(cx - r * 0.88f, cy - r * 0.88f, cx + r * 0.88f, cy + r * 0.88f, strokePaint);
        } else if ("PS_CROSS".equals(lbl)) {
            float d = r * 0.82f;
            canvas.drawLine(cx - d, cy - d, cx + d, cy + d, strokePaint);
            canvas.drawLine(cx + d, cy - d, cx - d, cy + d, strokePaint);
        } else if ("PS_TRI".equals(lbl)) {
            path.reset();
            path.moveTo(cx, cy - r * 0.95f);
            path.lineTo(cx + r * 0.95f, cy + r * 0.78f);
            path.lineTo(cx - r * 0.95f, cy + r * 0.78f);
            path.close();
            canvas.drawPath(path, strokePaint);
        }
    }

    /** dir: 0=up, 1=down, 2=left, 3=right */
    private void drawTriangle(Canvas canvas, float cx, float cy, float r, int dir, int color) {
        path.reset();
        if (dir == 0) {
            path.moveTo(cx, cy - r);
            path.lineTo(cx + r * 0.95f, cy + r * 0.72f);
            path.lineTo(cx - r * 0.95f, cy + r * 0.72f);
        } else if (dir == 1) {
            path.moveTo(cx, cy + r);
            path.lineTo(cx + r * 0.95f, cy - r * 0.72f);
            path.lineTo(cx - r * 0.95f, cy - r * 0.72f);
        } else if (dir == 2) {
            path.moveTo(cx - r, cy);
            path.lineTo(cx + r * 0.72f, cy - r * 0.95f);
            path.lineTo(cx + r * 0.72f, cy + r * 0.95f);
        } else {
            path.moveTo(cx + r, cy);
            path.lineTo(cx - r * 0.72f, cy - r * 0.95f);
            path.lineTo(cx - r * 0.72f, cy + r * 0.95f);
        }
        path.close();
        fillPaint.setShader(null);
        fillPaint.setColor(color);
        canvas.drawPath(path, fillPaint);
    }

    /** Construye la guia visual completa de los 14 botones Velocity con sus iconos reales. */
    public static LinearLayout buildButtonGuideView(Context ctx, Mc2Theme theme, boolean es) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);

        int[] resIds = VEL_ICON_RES;
        String[] titlesEs = {
            "Acelerador (GAS)", "Freno / Reversa (BRK)", "Nitro / Boost (NITRO)", "Freno de mano (DRIFT)",
            "Giro izquierda", "Giro derecha", "Peso / Slipstream", "Cambiar camara",
            "Mirar atras", "Luces (Reto crucero)", "Claxon", "Mapa / Radar",
            "Vista / Clasificacion", "Pausa / Menu MC2"
        };
        String[] titlesEn = {
            "Gas Pedal (GAS)", "Brake / Reverse (BRK)", "Nitro / Boost (NITRO)", "Handbrake (DRIFT)",
            "Steer Left", "Steer Right", "Weight / Slipstream", "Switch Camera",
            "Look Back", "Headlights (Flash)", "Horn", "Map / Radar",
            "View / Standings", "Pause / MC2 Menu"
        };
        String[] keys = {
            "UP / ENTER / A", "DOWN / X", "X / RT", "SPACE / B",
            "LEFT / A", "RIGHT / D", "LSHIFT / LB", "C / Y",
            "NUM0 / LT", "F / L3", "H / RB", "M / R3",
            "TAB / VIEW", "ESC / MENU"
        };
        String[] descsEs = {
            "Acelera el vehiculo. En menus actua como INTRO / aceptar.",
            "Frena y activa reversa al mantener pulsado.",
            "Activa el boost de nitro (manten o pulsa segun el vehiculo).",
            "Bloquea ruedas traseras para derrapar en curvas cerradas.",
            "Gira a la izquierda en modo flechas (o usa el stick flotante).",
            "Gira a la derecha en modo flechas (o usa el stick flotante).",
            "Transferencia de peso, rebufo (slipstream) y caballito en moto.",
            "Alterna entre las camaras chase, defensa, interior y cinematica.",
            "Muestra la vista trasera mientras se mantiene pulsado.",
            "Enciende/apaga luces y permite retar rivales en modo crucero.",
            "Toca el claxon del vehiculo en crucero o carrera.",
            "Alterna la escala y vista del mapa de ciudad.",
            "Muestra tabla de posiciones y tiempos de carrera.",
            "Abre el menu nativo de pausa de Midnight Club II o salta videos."
        };
        String[] descsEn = {
            "Accelerates vehicle. Acts as ENTER / confirm inside menus.",
            "Brakes and engages reverse when held.",
            "Triggers nitro boost (tap or hold depending on vehicle).",
            "Locks rear wheels to initiate drifts around tight corners.",
            "Steers left in arrows mode (or use floating stick).",
            "Steers right in arrows mode (or use floating stick).",
            "Weight transfer, slipstream boost, and motorcycle wheelie.",
            "Cycles through chase, bumper, cockpit, and cinematic cameras.",
            "Looks behind the vehicle while held.",
            "Toggles headlights and flashes rivals in cruise mode.",
            "Sounds the vehicle horn in cruise or race.",
            "Toggles the city map scale and radar view.",
            "Displays race standings and lap timings.",
            "Opens Midnight Club II pause menu or skips intro videos."
        };

        int padH = Mc2Theme.dp(ctx, 10);
        int padV = Mc2Theme.dp(ctx, 7);
        int iconPx = Mc2Theme.dp(ctx, 28);
        for (int i = 0; i < resIds.length; i++) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(padH, padV, padH, padV);
            row.setBackground(theme.boxRounded(
                i % 2 == 0 ? theme.panel : theme.panelAlt, theme.border, Math.max(1, Mc2Theme.dp(ctx, 1)), Mc2Theme.dp(ctx, 3)));

            ImageView iv = new ImageView(ctx);
            iv.setImageResource(resIds[i]);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            row.addView(iv, new LinearLayout.LayoutParams(iconPx, iconPx));

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);

            LinearLayout head = new LinearLayout(ctx);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView tvTitle = new TextView(ctx);
            tvTitle.setText(es ? titlesEs[i] : titlesEn[i]);
            tvTitle.setTextColor(theme.ivory);
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
            tvTitle.setTypeface(Mc2Theme.fontBold(ctx));
            head.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvKey = new TextView(ctx);
            tvKey.setText(keys[i]);
            tvKey.setTextColor(theme.accent2);
            tvKey.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.0f);
            tvKey.setTypeface(Typeface.MONOSPACE);
            head.addView(tvKey);
            col.addView(head);

            TextView tvDesc = new TextView(ctx);
            tvDesc.setText(es ? descsEs[i] : descsEn[i]);
            tvDesc.setTextColor(theme.textMuted);
            tvDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.6f);
            col.addView(tvDesc);

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.leftMargin = Mc2Theme.dp(ctx, 10);
            row.addView(col, clp);

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = Mc2Theme.dp(ctx, 4);
            root.addView(row, rlp);
        }
        return root;
    }

    private static void drawCenteredText(Canvas c, String txt, float cx, float cy, Paint p) {
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(txt, cx, cy - (fm.ascent + fm.descent) * 0.5f, p);
    }

    // ------------------------------------------------------------------ Touch handling

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int act = ev.getActionMasked();
        int idx = ev.getActionIndex();
        int pid = ev.getPointerId(idx);

        if (editMode) {
            return handleEditTouch(ev, act, idx, pid);
        }

        float slop = dp(8);
        switch (act) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                float x = ev.getX(idx), y = ev.getY(idx);
                if (!hidePill && utilityListener != null && editPillRect.contains(x, y)) {
                    hapticTick();
                    utilityListener.onEditRequested();
                    return true;
                }
                // Hit visible buttons first (stick last so buttons win overlaps)
                for (int i = ctrls.length - 1; i >= 0; i--) {
                    Ctrl c = ctrls[i];
                    if (!isCtrlVisible(c) || c.shape == Shape.STICK) continue;
                    if (c.activePtr == -1 && c.hit(x, y, slop)) {
                        c.activePtr = pid;
                        hapticTick();
                        emitCtrl(c, true);
                        invalidate();
                        return true;
                    }
                }
                // Check steering stick (exact hit or floating left steering zone)
                if (steerMode == STEER_STICK && stickPtr == -1) {
                    Ctrl stk = ctrls[0];
                    boolean inFloatZone = floatingStick && x < getWidth() * 0.36f && y > getHeight() * 0.32f;
                    if (stk.hit(x, y, dp(14)) || inFloatZone) {
                        stickPtr = pid;
                        stickHeld = true;
                        stickOriginX = floatingStick ? x : stk.cx;
                        stickOriginY = floatingStick ? y : stk.cy;
                        stickKnobX = stickOriginX;
                        stickKnobY = stickOriginY;
                        updateStick(x, y, stk.hw);
                        invalidate();
                        return true;
                    }
                }
                return false;
            }
            case MotionEvent.ACTION_MOVE: {
                boolean any = false;
                if (stickPtr != -1) {
                    int s = ev.findPointerIndex(stickPtr);
                    if (s >= 0) {
                        updateStick(ev.getX(s), ev.getY(s), ctrls[0].hw);
                        any = true;
                    }
                }
                // Allow thumb sliding between Left/Right arrow paddles effortlessly
                if (steerMode == STEER_ARROWS) {
                    for (int p = 0; p < ev.getPointerCount(); p++) {
                        int pId = ev.getPointerId(p);
                        if (ctrls[1].activePtr == pId || ctrls[2].activePtr == pId) {
                            float mx = ev.getX(p), my = ev.getY(p);
                            boolean hitL = ctrls[1].hit(mx, my, dp(14));
                            boolean hitR = ctrls[2].hit(mx, my, dp(14));
                            if (ctrls[1].activePtr == pId && !hitL && hitR) {
                                ctrls[1].activePtr = -1; emitCtrl(ctrls[1], false);
                                ctrls[2].activePtr = pId; emitCtrl(ctrls[2], true); hapticTick();
                                any = true;
                            } else if (ctrls[2].activePtr == pId && !hitR && hitL) {
                                ctrls[2].activePtr = -1; emitCtrl(ctrls[2], false);
                                ctrls[1].activePtr = pId; emitCtrl(ctrls[1], true); hapticTick();
                                any = true;
                            }
                        }
                    }
                }
                if (any) invalidate();
                return any;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL: {
                boolean handled = false;
                if (act == MotionEvent.ACTION_CANCEL) {
                    resetTouches();
                    return true;
                }
                if (pid == stickPtr) {
                    stickPtr = -1;
                    stickHeld = false;
                    applyStickDirs(false, false, false, false);
                    handled = true;
                }
                for (Ctrl c : ctrls) {
                    if (c.activePtr == pid) {
                        c.activePtr = -1;
                        emitCtrl(c, false);
                        handled = true;
                    }
                }
                if (handled) invalidate();
                return handled;
            }
            default:
                return false;
        }
    }

    private void updateStick(float x, float y, float radius) {
        if (radius <= 1f) return;
        float dx = x - stickOriginX;
        float dy = y - stickOriginY;
        float dist = (float) Math.hypot(dx, dy);
        float sc = dist > radius ? radius / dist : 1f;
        stickKnobX = stickOriginX + dx * sc;
        stickKnobY = stickOriginY + dy * sc;
        float nx = (stickKnobX - stickOriginX) / radius;
        float ny = (stickKnobY - stickOriginY) / radius;
        float mag = (float) Math.hypot(nx, ny);
        if (mag < stickDeadzone) {
            applyStickDirs(false, false, false, false);
        } else {
            applyStickDirs(nx < -stickDeadzone, nx > stickDeadzone, ny < -0.62f, ny > 0.62f);
        }
    }

    private boolean handleEditTouch(MotionEvent ev, int act, int idx, int pid) {
        int w = Math.max(1, getWidth());
        int h = Math.max(1, getHeight());
        float safeL = Math.max(dp(6), insetL);
        float safeR = Math.max(dp(6), insetR);
        float safeT = Math.max(dp(6), insetT);
        float safeB = Math.max(dp(6), insetB);
        float usableW = Math.max(1f, w - safeL - safeR);
        float usableH = Math.max(1f, h - safeT - safeB);

        switch (act) {
            case MotionEvent.ACTION_DOWN: {
                float x = ev.getX(idx), y = ev.getY(idx);
                for (int i = ctrls.length - 1; i >= 0; i--) {
                    Ctrl c = ctrls[i];
                    if (!isCtrlVisible(c)) continue;
                    if (c.hit(x, y, dp(10))) {
                        selectedIdx = i;
                        dragPtr = pid;
                        dragOffX = c.cx - x;
                        dragOffY = c.cy - y;
                        notifySelection();
                        invalidate();
                        return true;
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (dragPtr == -1) return true;
                int s = ev.findPointerIndex(dragPtr);
                if (s < 0) return true;
                Ctrl c = ctrls[selectedIdx];
                float nxPx = ev.getX(s) + dragOffX;
                float nyPx = ev.getY(s) + dragOffY;
                nxPx = Math.max(c.hw + dp(4), Math.min(w - c.hw - dp(4), nxPx));
                nyPx = Math.max(c.hh + dp(4), Math.min(h - c.hh - dp(4), nyPx));
                c.cx = nxPx;
                c.cy = nyPx;
                c.custNx = Math.max(0f, Math.min(1f, (nxPx - safeL) / usableW));
                c.custNy = Math.max(0f, Math.min(1f, (nyPx - safeT) / usableH));
                c.hasCustom = true;
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragPtr = -1;
                return true;
            default:
                return true;
        }
    }
}
