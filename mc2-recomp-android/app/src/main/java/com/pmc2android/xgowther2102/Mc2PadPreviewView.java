package com.pmc2android.xgowther2102;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.View;

/**
 * Vista esquemática en vivo del gamepad virtual Velocity / Xbox / PS / Switch
 * con zonas seguras del HUD de Midnight Club II.
 */
public final class Mc2PadPreviewView extends View {
    private Mc2Theme theme;
    private String template = VelocityPadView.TPL_VELOCITY;
    private int steerMode = VelocityPadView.STEER_STICK;
    private String prompts = "auto";
    private int touchOpacity = 85;
    private int customCount = 0;
    private boolean es = true;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint monoPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF rect = new RectF();
    private final RectF iconRect = new RectF();
    private final Path path = new Path();

    private static final int ICON_GAS = 0, ICON_BRAKE = 1, ICON_NITRO = 2, ICON_HAND = 3, ICON_STEER_L = 4, ICON_STEER_R = 5;
    private static final int[] PREVIEW_ICON_RES = {
        R.drawable.ic_vel_gas,
        R.drawable.ic_vel_brake,
        R.drawable.ic_vel_nitro,
        R.drawable.ic_vel_handbrake,
        R.drawable.ic_vel_steer_l,
        R.drawable.ic_vel_steer_r
    };
    private Bitmap[] previewIcons;
    private boolean previewIconsLoaded = false;

    private Bitmap getIcon(int idx) {
        if (!previewIconsLoaded) {
            previewIconsLoaded = true;
            previewIcons = new Bitmap[PREVIEW_ICON_RES.length];
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inScaled = false;
            for (int i = 0; i < PREVIEW_ICON_RES.length; i++) {
                try {
                    previewIcons[i] = BitmapFactory.decodeResource(getResources(), PREVIEW_ICON_RES[i], opts);
                } catch (Throwable ignored) {
                    previewIcons[i] = null;
                }
            }
        }
        return (previewIcons != null && idx >= 0 && idx < previewIcons.length) ? previewIcons[idx] : null;
    }

    private void drawIcon(Canvas c, Bitmap bmp, float cx, float cy, float size, int alpha) {
        float half = size * 0.5f;
        iconRect.set(cx - half, cy - half, cx + half, cy + half);
        bmpPaint.setAlpha(alpha);
        c.drawBitmap(bmp, null, iconRect, bmpPaint);
    }

    public Mc2PadPreviewView(Context ctx, Mc2Theme theme) {
        super(ctx);
        this.theme = theme;
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(Math.max(1.2f, Mc2Theme.dp(ctx, 1.2f)));
        textPaint.setTypeface(Mc2Theme.fontExtraBold(ctx));
        textPaint.setTextAlign(Paint.Align.CENTER);
        monoPaint.setTypeface(Typeface.MONOSPACE);
        monoPaint.setTextAlign(Paint.Align.CENTER);
        guidePaint.setStyle(Paint.Style.STROKE);
        guidePaint.setStrokeWidth(Math.max(1f, Mc2Theme.dp(ctx, 1f)));
        guidePaint.setPathEffect(new DashPathEffect(new float[]{ Mc2Theme.dp(ctx, 4), Mc2Theme.dp(ctx, 3) }, 0));
    }

    public void update(Mc2Theme theme, String template, int steerMode, String prompts,
                       int touchOpacity, int customCount, boolean es) {
        this.theme = theme;
        this.template = template != null ? template : VelocityPadView.TPL_VELOCITY;
        this.steerMode = steerMode;
        this.prompts = prompts != null ? prompts : "auto";
        this.touchOpacity = touchOpacity;
        this.customCount = customCount;
        this.es = es;
        invalidate();
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
    }
    private float dp(float v) { return Mc2Theme.dp(getContext(), v); }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0 || theme == null) return;

        float pad = dp(8);
        rect.set(pad, pad, w - pad, h - pad);
        fillPaint.setColor(theme.bgTranslucent(0xEE));
        strokePaint.setColor(theme.border);
        c.drawRoundRect(rect, dp(4), dp(4), fillPaint);
        c.drawRoundRect(rect, dp(4), dp(4), strokePaint);

        boolean vel = VelocityPadView.TPL_VELOCITY.equals(template);
        boolean ps = VelocityPadView.TPL_PS.equals(template);
        boolean sw = VelocityPadView.TPL_SWITCH.equals(template);

        monoPaint.setColor(theme.accent2);
        monoPaint.setTextSize(sp(9f));
        String title = (vel ? "VELOCITY" : template.toUpperCase())
            + " · " + (steerMode == VelocityPadView.STEER_ARROWS ? (es ? "FLECHAS" : "ARROWS") : "STICK")
            + " · " + touchOpacity + "%"
            + (customCount > 0 ? (" · " + customCount + " custom") : "");
        c.drawText(title, w * 0.5f, pad + dp(16), monoPaint);

        int ctrlAlpha = Math.round(235 * Math.max(0.35f, Math.min(1.0f, touchOpacity / 100f)));

        // HUD safe-zone boxes (Minimap + Speedo/Nitro)
        guidePaint.setColor(Mc2Theme.withAlpha(theme.accent2, 110));
        rect.set(pad + dp(8), h * 0.72f, w * 0.28f, h - pad - dp(18));
        c.drawRoundRect(rect, dp(4), dp(4), guidePaint);
        monoPaint.setColor(Mc2Theme.withAlpha(theme.accent2, 160));
        monoPaint.setTextSize(sp(7f));
        c.drawText("MINIMAP", rect.centerX(), rect.centerY() + dp(2), monoPaint);

        guidePaint.setColor(Mc2Theme.withAlpha(theme.accent, 110));
        rect.set(w * 0.72f, h * 0.72f, w - pad - dp(8), h - pad - dp(18));
        c.drawRoundRect(rect, dp(4), dp(4), guidePaint);
        monoPaint.setColor(Mc2Theme.withAlpha(theme.accent, 160));
        c.drawText("SPEEDO", rect.centerX(), rect.centerY() + dp(2), monoPaint);

        // Top bar (clear center for FPS badge; LUX/HORN left, CAM/MAP/VIEW/PAUSE right)
        drawChip(c, pad + dp(8), pad + dp(24), dp(30), dp(14), "LUX", theme.warn, ctrlAlpha, null);
        drawChip(c, pad + dp(42), pad + dp(24), dp(34), dp(14), "HORN", theme.textMuted, ctrlAlpha, null);
        drawChip(c, w - pad - dp(138), pad + dp(24), dp(30), dp(14), "CAM", theme.accent2, ctrlAlpha, null);
        drawChip(c, w - pad - dp(104), pad + dp(24), dp(30), dp(14), "MAP", theme.accent2, ctrlAlpha, null);
        drawChip(c, w - pad - dp(70), pad + dp(24), dp(32), dp(14), "VIEW", theme.textMuted, ctrlAlpha, null);
        drawChip(c, w - pad - dp(34), pad + dp(24), dp(28), dp(14), "ESC", theme.textMuted, ctrlAlpha, null);

        // Left ergonomic thumb cluster (lower arc)
        float ly = h * 0.62f;
        if (steerMode == VelocityPadView.STEER_ARROWS) {
            drawChip(c, w * 0.055f, ly - dp(16), dp(38), dp(30), "<", theme.accent2, ctrlAlpha, vel ? getIcon(ICON_STEER_L) : null);
            drawChip(c, w * 0.195f, ly - dp(16), dp(38), dp(30), ">", theme.accent2, ctrlAlpha, vel ? getIcon(ICON_STEER_R) : null);
        } else {
            drawCircle(c, w * 0.155f, ly, Math.min(dp(24), w * 0.092f), "L", theme.accent2, ctrlAlpha, null);
        }
        drawChip(c, w * 0.055f, h * 0.37f, dp(32), dp(14), "PESO", theme.textMuted, ctrlAlpha, null);
        drawChip(c, w * 0.175f, h * 0.37f, dp(32), dp(14), "REAR", theme.accent2, ctrlAlpha, null);

        // Right ergonomic thumb cluster (Gas edge, Brake beside, Nitro & Drift sweep above)
        float rx = w * 0.89f;
        float ry = h * 0.62f;
        if (vel) {
            float gx = rx, gy = ry;
            path.reset();
            path.moveTo(gx - dp(16) + dp(4), gy - dp(24));
            path.lineTo(gx + dp(16) + dp(4), gy - dp(24));
            path.lineTo(gx + dp(16) - dp(4), gy + dp(24));
            path.lineTo(gx - dp(16) - dp(4), gy + dp(24));
            path.close();
            fillPaint.setColor(Mc2Theme.withAlpha(theme.panelAlt, ctrlAlpha));
            strokePaint.setColor(Mc2Theme.withAlpha(theme.ok, ctrlAlpha));
            c.drawPath(path, fillPaint);
            c.drawPath(path, strokePaint);
            Bitmap gasBmp = getIcon(ICON_GAS);
            if (gasBmp != null) {
                drawIcon(c, gasBmp, gx, gy, dp(28), ctrlAlpha);
            } else {
                textPaint.setColor(Mc2Theme.withAlpha(theme.ok, ctrlAlpha));
                textPaint.setTextSize(sp(8.2f));
                c.drawText("GAS", gx, gy + dp(4), textPaint);
            }
        } else {
            String gGas = ps ? "X" : (sw ? "B" : "A");
            drawCircle(c, rx, ry, dp(18), gGas, theme.ok, ctrlAlpha, null);
        }
        String gBrk = vel ? "BRK" : (ps ? "SQ" : (sw ? "Y" : "X"));
        drawChip(c, rx - dp(64), ry - dp(6), dp(36), dp(22), gBrk, theme.err, ctrlAlpha, vel ? getIcon(ICON_BRAKE) : null);
        drawCircle(c, rx - dp(46), ry - dp(28), dp(15), "NITRO", theme.accent2, ctrlAlpha, vel ? getIcon(ICON_NITRO) : null);
        String gDrf = vel ? "DRIFT" : (ps ? "O" : (sw ? "A" : "B"));
        drawChip(c, rx - dp(20), ry - dp(46), dp(38), dp(15), gDrf, theme.warn, ctrlAlpha, vel ? getIcon(ICON_HAND) : null);

        monoPaint.setColor(theme.textMuted);
        monoPaint.setTextSize(sp(7.8f));
        c.drawText(es ? "Zonas seguras minimapa y velocímetro despejadas" : "Minimap & speedo safe zones kept clear",
            w * 0.5f, h - pad - dp(6), monoPaint);
    }

    private void drawChip(Canvas c, float x, float y, float w, float h, String lbl, int col, int alpha) {
        drawChip(c, x, y, w, h, lbl, col, alpha, null);
    }

    private void drawChip(Canvas c, float x, float y, float w, float h, String lbl, int col, int alpha, Bitmap icon) {
        rect.set(x, y, x + w, y + h);
        fillPaint.setColor(Mc2Theme.withAlpha(theme.panelAlt, alpha));
        strokePaint.setColor(Mc2Theme.withAlpha(col, alpha));
        c.drawRoundRect(rect, dp(4), dp(4), fillPaint);
        c.drawRoundRect(rect, dp(4), dp(4), strokePaint);
        if (icon != null) {
            drawIcon(c, icon, x + w * 0.5f, y + h * 0.5f, Math.min(w * 0.72f, h * 0.86f), alpha);
        } else {
            textPaint.setColor(Mc2Theme.withAlpha(theme.ivory, alpha));
            textPaint.setTextSize(sp(7.5f));
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            c.drawText(lbl, x + w * 0.5f, y + h * 0.5f - (fm.ascent + fm.descent) * 0.5f, textPaint);
        }
    }

    private void drawCircle(Canvas c, float cx, float cy, float r, String lbl, int col, int alpha, Bitmap icon) {
        fillPaint.setColor(Mc2Theme.withAlpha(theme.panelAlt, alpha));
        strokePaint.setColor(Mc2Theme.withAlpha(col, alpha));
        c.drawCircle(cx, cy, r, fillPaint);
        c.drawCircle(cx, cy, r, strokePaint);
        if (icon != null) {
            drawIcon(c, icon, cx, cy, r * 1.48f, alpha);
        } else {
            textPaint.setColor(Mc2Theme.withAlpha(theme.ivory, alpha));
            textPaint.setTextSize(sp(r > dp(16) ? 8.2f : 6.8f));
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            c.drawText(lbl, cx, cy - (fm.ascent + fm.descent) * 0.5f, textPaint);
        }
    }
}
