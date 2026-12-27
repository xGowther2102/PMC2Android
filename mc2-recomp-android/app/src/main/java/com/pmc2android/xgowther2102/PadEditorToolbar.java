package com.pmc2android.xgowther2102;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * Barra flotante acoplable (arriba/abajo) para editar posición y tamaño (60%–165%)
 * de los controles táctiles de VelocityPadView.
 */
final class PadEditorToolbar {

    interface Host {
        void onEditorFinished(boolean saved);
    }

    private final VelocityPadView padView;
    private final Mc2Theme theme;
    private final LinearLayout bar;
    private final TextView selLabel;
    private final TextView sizeLabel;
    private final SeekBar sizeSeek;
    private boolean dockBottom = false;
    private boolean updatingSeek = false;

    PadEditorToolbar(Context ctx, VelocityPadView padView, Mc2Theme theme, Host host) {
        this.padView = padView;
        this.theme = theme;

        bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 8));
        bar.setBackground(theme.topAccentBorderBox(ctx, theme.panelTranslucent(0xF2), theme.border, theme.accent, 3f));
        bar.setClickable(true);

        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        selLabel = new TextView(ctx);
        selLabel.setTextColor(theme.ivory);
        selLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        selLabel.setTypeface(Mc2Theme.fontExtraBold(ctx));
        selLabel.setSingleLine(true);
        selLabel.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(selLabel);

        TextView sub = new TextView(ctx);
        sub.setText(AppLang.t("Arrastra cualquier control · Ajusta escala abajo",
                              "Drag any control · Adjust scale below"));
        sub.setTextColor(theme.textMuted);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        sub.setSingleLine(true);
        titleCol.addView(sub);

        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.rightMargin = dp(ctx, 8);
        topRow.addView(titleCol, tLp);

        topRow.addView(makeChip(ctx, "POS", false, v -> {
            UiSfxPlayer.play(ctx, UiSfxPlayer.Sfx.MOVE);
            dockBottom = !dockBottom;
            applyDockLp(ctx);
        }));
        topRow.addView(makeChip(ctx, AppLang.t("RESET", "RESET"), false, v -> {
            UiSfxPlayer.play(ctx, UiSfxPlayer.Sfx.BACK);
            padView.resetCustomLayout();
            syncSelection(padView.getSelectedLabel(), padView.getSelectedScale());
        }));
        topRow.addView(makeChip(ctx, AppLang.t("CANCELAR", "CANCEL"), false, v -> {
            UiSfxPlayer.play(ctx, UiSfxPlayer.Sfx.BACK);
            host.onEditorFinished(false);
        }));
        topRow.addView(makeChip(ctx, AppLang.t("GUARDAR", "SAVE"), true, v -> {
            UiSfxPlayer.play(ctx, UiSfxPlayer.Sfx.CONFIRM);
            host.onEditorFinished(true);
        }));
        bar.addView(topRow);

        LinearLayout sizeRow = new LinearLayout(ctx);
        sizeRow.setOrientation(LinearLayout.HORIZONTAL);
        sizeRow.setGravity(Gravity.CENTER_VERTICAL);
        sizeRow.setPadding(0, dp(ctx, 5), 0, 0);

        sizeLabel = new TextView(ctx);
        sizeLabel.setTextColor(theme.accent2);
        sizeLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f);
        sizeLabel.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        sizeRow.addView(sizeLabel, new LinearLayout.LayoutParams(dp(ctx, 98), ViewGroup.LayoutParams.WRAP_CONTENT));

        sizeSeek = new SeekBar(ctx);
        sizeSeek.setProgressTintList(ColorStateList.valueOf(theme.accent));
        sizeSeek.setThumbTintList(ColorStateList.valueOf(theme.ivory));
        sizeSeek.setMax(Math.round((VelocityPadView.MAX_SCALE - VelocityPadView.MIN_SCALE) * 100f));
        sizeSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                float sc = VelocityPadView.MIN_SCALE + (p / 100f);
                sizeLabel.setText(AppLang.t("Escala ", "Scale ") + Math.round(sc * 100f) + "%");
                if (fromUser && !updatingSeek) padView.setSelectedScale(sc);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        sizeRow.addView(sizeSeek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(sizeRow);

        applyDockLp(ctx);
        padView.setOnSelectionListener((key, label, scale) -> syncSelection(label, scale));
        syncSelection(padView.getSelectedLabel(), padView.getSelectedScale());
    }

    View getView() { return bar; }

    private void syncSelection(String label, float scale) {
        selLabel.setText(label);
        sizeLabel.setText(AppLang.t("Escala ", "Scale ") + Math.round(scale * 100f) + "%");
        updatingSeek = true;
        int prog = Math.round((scale - VelocityPadView.MIN_SCALE) * 100f);
        sizeSeek.setProgress(Math.max(0, Math.min(sizeSeek.getMax(), prog)));
        updatingSeek = false;
    }

    private void applyDockLp(Context ctx) {
        int w = Math.min(dp(ctx, 500), Math.round(ctx.getResources().getDisplayMetrics().widthPixels * 0.90f));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            w, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_HORIZONTAL | (dockBottom ? Gravity.BOTTOM : Gravity.TOP));
        lp.setMargins(dp(ctx, 8), dp(ctx, 8), dp(ctx, 8), dp(ctx, 8));
        bar.setLayoutParams(lp);
    }

    private TextView makeChip(Context ctx, String label, boolean primary, View.OnClickListener onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(primary ? theme.accentText : theme.text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.6f);
        tv.setTypeface(Mc2Theme.fontBold(ctx));
        tv.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));
        tv.setBackground(primary
            ? theme.focusableButtonBg(ctx, theme.accent, theme.accent, theme.ivory, 2f)
            : theme.focusableButtonBg(ctx, theme.panelAlt, theme.border, theme.accent2, 2f));
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setOnClickListener(onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(ctx, 5);
        tv.setLayoutParams(lp);
        return tv;
    }

    private static int dp(Context ctx, float v) { return Mc2Theme.dp(ctx, v); }
}
