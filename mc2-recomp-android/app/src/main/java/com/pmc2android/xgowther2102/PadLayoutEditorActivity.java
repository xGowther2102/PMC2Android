package com.pmc2android.xgowther2102;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;

/**
 * Editor a pantalla completa del gamepad virtual Velocity / Xbox / PS / Switch,
 * lanzado desde la pestaña MANDO del launcher.
 */
public class PadLayoutEditorActivity extends Activity {

    private VelocityPadView padView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams wlp = getWindow().getAttributes();
            wlp.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= 30
                ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(wlp);
        }

        GameConfig cfg = GameConfig.load(this);
        Mc2Theme th = Mc2Theme.byId(cfg.uiTheme);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(th.bg);

        padView = new VelocityPadView(this, th, null);
        padView.setPadTemplate(cfg.padTemplate);
        padView.setSteerMode(cfg.touchSteerMode);
        padView.setFloatingStick(cfg.touchFloatingStick);
        padView.setOpacityPct(Math.max(70, cfg.touchOpacity));
        padView.setEditMode(true);
        root.addView(padView, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        PadEditorToolbar toolbar = new PadEditorToolbar(this, padView, th, saved -> {
            if (saved) {
                padView.saveCustomLayout();
                Toast.makeText(this, AppLang.t("Layout táctil guardado", "Touch layout saved"),
                    Toast.LENGTH_SHORT).show();
            }
            finish();
        });
        root.addView(toolbar.getView());
        setContentView(root);
        hideSystemUI();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUI();
    }

    private void hideSystemUI() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController ic = getWindow().getInsetsController();
            if (ic != null) {
                ic.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                ic.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }
}
