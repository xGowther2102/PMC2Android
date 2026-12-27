package com.pmc2android.xgowther2102;

import android.content.Context;
import android.content.SharedPreferences;

/** Ajustes de "gráficos" y arranque. Persistidos en SharedPreferences. */
public final class GameConfig {

    public static final int RENDERER_GLES3 = 0;
    public static final int RENDERER_GLES2 = 1;
    public static final int SCHEME_MODERN = 0;
    public static final int SCHEME_CLASSIC = 1;

    private static final String PREFS = "mc2_settings";

    public static final int PRESET_RECOMMENDED = 0;
    public static final int PRESET_LOW = 1;
    public static final int PRESET_MID = 2;
    public static final int PRESET_HIGH = 3;
    public static final int PRESET_CUSTOM = 4;

    public int renderer = RENDERER_GLES3;
    public int gfxPreset = PRESET_RECOMMENDED;
    public int scalePercent = 100;   // 50..200 (Supersampling >100% en GLES 3)
    public int fpsCap = 60;          // 0 = sin límite
    public boolean linearFilter = true;
    public static final int PERF_POS_TOP_CENTER = 0;
    public static final int PERF_POS_TOP_LEFT = 1;
    public static final int PERF_POS_TOP_RIGHT = 2;

    public static final int PERF_STYLE_FPS_ONLY = 0;
    public static final int PERF_STYLE_BAR = 1;
    public static final int PERF_STYLE_DETAILED = 2;

    public static final int BG_THEME_MC2_PURPLE = 0;
    public static final int BG_THEME_LA_SUNSET = 1;
    public static final int BG_THEME_PARIS_CYAN = 2;
    public static final int BG_THEME_TOKYO_NITRO = 3;
    public static final int BG_THEME_MULTICOLOR_FADE = 4;

    public static final int ASPECT_16_9 = 0;
    public static final int ASPECT_FULLSCREEN = 1;
    public static final int ASPECT_4_3 = 2;

    public boolean vsync = true;
    public int anisoLevel = 8;         // 0, 4, 8, 16
    public boolean depth24 = true;     // EGL_DEPTH_SIZE=24 vs 16
    public boolean fogEnabled = true;  // Niebla atmosférica D3D9 real
    public int msaaSamples = 0;        // 0, 2, 4 (FBO offscreen GLES 3)
    public boolean bloomEnabled = true;  // Nivel 3: Bloom selectivo luces/neón
    public boolean fxaaEnabled = true;   // Nivel 3: Anti-aliasing rápido FXAA
    public boolean nightEnhance = true;  // Nivel 3: Nitidez y contraste nocturno
    public boolean hwVertexTransform = true; // Transformación de vértices del mundo en GPU (GLES 3)
    public boolean mipmapsEnabled = true;    // Generación de mipmaps (GL_LINEAR_MIPMAP_LINEAR)
    public int aspectMode = ASPECT_16_9;     // 0=16:9 original, 1=Pantalla completa, 2=4:3 clasico
    public boolean widescreenFix = true;     // Correccion Hor+ 3D (evita estirado en 16:9 / 20:9)
    public int widescreenFov = 100;          // 85..125 (%)
    public int bloomStrength = 42;           // 10..100 (%)
    public int gammaPercent = 100;           // 80..130 (%)
    public boolean ditherEnabled = false;    // GL_DITHER en bandas de color nocturnas
    public boolean debugOverlay = false;
    public boolean showFpsCounter = false;
    public int perfPos = PERF_POS_TOP_CENTER;
    public int perfStyle = PERF_STYLE_BAR;
    public int perfTextSize = 1;       // 0=pequeño, 1=normal, 2=grande
    public int perfBgOpacity = 70;     // 0..100
    public boolean perfShowCpu = true;
    public boolean perfShowGpu = true;
    public boolean perfShowRam = true;
    public boolean perfShowTemp = false;

    public int bgTheme = BG_THEME_MC2_PURPLE;
    public int bgSpeed = 45;           // 0..150 (%)
    public int bgIntensity = 100;      // 30..150 (%)
    public int bgWaveCount = 6;        // 3..8
    public boolean bgParticles = true;
    public boolean bgScanlines = true;
    public int appLanguage = AppLang.LANG_AUTO; // 0=Auto, 1=ES, 2=EN

    // Preferencias de UI del launcher y menu in-game (persistidas via ProcessPrefs)
    public String uiTheme = Mc2Theme.ID_LA_NIGHT;
    public String homeStyle = "split";       // "split" | "hero"
    public boolean bgmEnabled = true;
    public int bgmVol = 60;                  // 0..100
    public boolean uiSfx = true;
    public String qmSide = "left";           // "left" | "right"
    public String padPrompts = "auto";       // "auto" | "xbox" | "ps" | "switch"
    public int stickDeadzone = 15;           // 0..30 (%)
    public int quickOnboardVer = 0;
    public int quickWelcomeVer = 0;

    public int controlScheme = SCHEME_MODERN;
    public int touchOpacity = 85;    // 20..100
    public boolean autoHideTouchOnGamepad = true;
    public String padTemplate = "velocity";  // "velocity" | "xbox" | "ps" | "switch"
    public int touchSteerMode = 0;           // 0=STICK, 1=ARROWS
    public boolean touchFloatingStick = true;
    public boolean touchHaptic = true;
    public boolean touchHidePill = false;
    public String launchArgs = "-skipintro";

    // Modulo integrado MC2HOOK (adaptacion nativa ARM64 de jtxredline/mc2hook)
    public boolean mc2hEnabled = false;
    public boolean mc2hOpenSpy = true;
    public boolean mc2hMultiDat = false;
    public int mc2hReflectionRes = 512;     // 128, 256, 512, 1024
    public boolean mc2hReflNoSkip = true;
    public boolean mc2hAiPlayerModels = true;
    public int mc2hShadowPercent = 100;     // 50..150 (100 = 1.0f)
    public boolean mc2hBodyShader = true;
    public int mc2hDrawDistPercent = 120;   // 100..250 (1.0x..2.5x)
    public boolean mc2hMenuScrollFix = true;
    public boolean mc2hBurnoutFpsFix = true;
    public boolean mc2hManualReverse = true;
    public boolean mc2hExpandWorld = false;
    public int mc2hTimeWarpPercent = 100;   // 50, 100, 125, 150
    public int mc2hGravityDeci = -98;       // -98 (-9.8), -65, -40, -135

    // Trucos integrados MC2 PC y trainer en vivo (persistidos via ProcessPrefs)
    public static final int CHEAT_BI_STARPOWER = 1 << 0;
    public static final int CHEAT_BI_YERBAMATE = 1 << 1;
    public static final int CHEAT_BI_DOOM = 1 << 2;
    public static final int CHEAT_BI_UNLOCKALL = 1 << 3;
    public static final int CHEAT_BI_TUMBLER = 1 << 4;
    public static final int CHEAT_BI_STARLITE = 1 << 5;
    public static final int CHEAT_BI_HAPPYHOUR = 1 << 6;
    public static final int CHEAT_BI_AQUASPARK = 1 << 7;
    public static final int CHEAT_BI_UNLOCK_RACES = 1 << 8;
    public static final int CHEAT_BI_UNLOCK_CITIES = 1 << 9;
    public static final int CHEAT_BI_UNLOCK_VEHICLES = 1 << 10;
    public static final int CHEAT_BI_UNLOCK_CUSTOM = 1 << 11;
    public static final int CHEAT_BI_UNLOCK_ABILITIES = 1 << 12;
    public static final int CHEAT_BI_MASK_ALL = (1 << 13) - 1;

    public static final int CHEAT_TR_REFILL = 1 << 0;
    public static final int CHEAT_TR_NOBURNOUTDMG = 1 << 1;
    public static final int CHEAT_TR_NOCOPS = 1 << 2;
    public static final int CHEAT_TR_FREEZETIMER = 1 << 3;
    public static final int CHEAT_TR_FREEZEAI = 1 << 4;
    public static final int CHEAT_TR_AUTOREPAIR = 1 << 5;
    public static final int CHEAT_TR_SUPERGRIP = 1 << 6;
    public static final int CHEAT_TR_SUPERACCEL = 1 << 7;
    public static final int CHEAT_TR_MASK_ALL = (1 << 8) - 1;

    public int cheatBuiltinMask = 0;
    public int cheatTrainerMask = 0;
    public int cheatAiDiffTenths = -10;     // -10=Normal, 1=0.1f, 5=0.5f, 10=1.0f
    public int cheatGameSpeedPct = 0;       // 0=Normal, 70, 140, 210, 350
    public int cheatNitroMultTenths = 10;   // 10=1.0x, 15, 20, 30
    public int cheatTrafficDensity = 4;     // 4=Default, 0..3
    public int cheatPedDensity = 4;         // 4=Default, 0..3
    public int cheatTimeOfDay = -1;         // -1=Default, 0..2
    public int cheatWeather = -1;           // -1=Default, 0..2

    public static GameConfig load(Context c) {
        java.util.Properties sp = ProcessPrefs.load(c, PREFS);
        GameConfig g = new GameConfig();
        if (!ProcessPrefs.getBoolean(sp, "preset_auto_init", false)) {
            if (!ProcessPrefs.contains(sp, "scale")) {
                g.applyPreset(c, PRESET_RECOMMENDED);
                ProcessPrefs.update(c, PREFS, p -> ProcessPrefs.putBoolean(p, "preset_auto_init", true));
                return g;
            }
            ProcessPrefs.update(c, PREFS, p -> ProcessPrefs.putBoolean(p, "preset_auto_init", true));
        }
        g.renderer = ProcessPrefs.getInt(sp, "renderer", g.renderer);
        g.gfxPreset = clamp(ProcessPrefs.getInt(sp, "gfx_preset", g.gfxPreset), 0, 4);
        g.scalePercent = clamp(ProcessPrefs.getInt(sp, "scale", g.scalePercent), 50, 200);
        g.fpsCap = ProcessPrefs.getInt(sp, "fps", g.fpsCap);
        if (!ProcessPrefs.getBoolean(sp, "filter_v2_migrated", false)) {
            g.linearFilter = true;
            ProcessPrefs.update(c, PREFS, p -> {
                ProcessPrefs.putBoolean(p, "filter", true);
                ProcessPrefs.putBoolean(p, "filter_v2_migrated", true);
            });
        } else {
            g.linearFilter = ProcessPrefs.getBoolean(sp, "filter", g.linearFilter);
        }
        g.vsync = ProcessPrefs.getBoolean(sp, "vsync", g.vsync);
        g.anisoLevel = clamp(ProcessPrefs.getInt(sp, "aniso_level", g.anisoLevel), 0, 16);
        g.depth24 = ProcessPrefs.getBoolean(sp, "depth_24", g.depth24);
        g.fogEnabled = ProcessPrefs.getBoolean(sp, "fog_enabled", g.fogEnabled);
        g.msaaSamples = clamp(ProcessPrefs.getInt(sp, "msaa_samples", g.msaaSamples), 0, 4);
        g.bloomEnabled = ProcessPrefs.getBoolean(sp, "bloom_enabled", g.bloomEnabled);
        g.fxaaEnabled = ProcessPrefs.getBoolean(sp, "fxaa_enabled", g.fxaaEnabled);
        g.nightEnhance = ProcessPrefs.getBoolean(sp, "night_enhance", g.nightEnhance);
        g.hwVertexTransform = ProcessPrefs.getBoolean(sp, "hw_vtx_transform", g.hwVertexTransform);
        g.mipmapsEnabled = ProcessPrefs.getBoolean(sp, "mipmaps_enabled", g.mipmapsEnabled);
        g.aspectMode = clamp(ProcessPrefs.getInt(sp, "aspect_mode", g.aspectMode), 0, 2);
        g.widescreenFix = ProcessPrefs.getBoolean(sp, "ws_fix", g.widescreenFix);
        g.widescreenFov = clamp(ProcessPrefs.getInt(sp, "ws_fov", g.widescreenFov), 85, 125);
        g.bloomStrength = clamp(ProcessPrefs.getInt(sp, "bloom_strength", g.bloomStrength), 10, 100);
        g.gammaPercent = clamp(ProcessPrefs.getInt(sp, "gamma_percent", g.gammaPercent), 80, 130);
        g.ditherEnabled = ProcessPrefs.getBoolean(sp, "dither_enabled", g.ditherEnabled);
        g.debugOverlay = ProcessPrefs.getBoolean(sp, "overlay", g.debugOverlay);
        g.showFpsCounter = ProcessPrefs.getBoolean(sp, "fps_counter", g.showFpsCounter);
        g.perfPos = clamp(ProcessPrefs.getInt(sp, "perf_pos", g.perfPos), 0, 2);
        g.perfStyle = clamp(ProcessPrefs.getInt(sp, "perf_style", g.perfStyle), 0, 2);
        g.perfTextSize = clamp(ProcessPrefs.getInt(sp, "perf_size", g.perfTextSize), 0, 2);
        g.perfBgOpacity = clamp(ProcessPrefs.getInt(sp, "perf_bg_op", g.perfBgOpacity), 0, 100);
        g.perfShowCpu = ProcessPrefs.getBoolean(sp, "perf_cpu", g.perfShowCpu);
        g.perfShowGpu = ProcessPrefs.getBoolean(sp, "perf_gpu", g.perfShowGpu);
        g.perfShowRam = ProcessPrefs.getBoolean(sp, "perf_ram", g.perfShowRam);
        g.perfShowTemp = ProcessPrefs.getBoolean(sp, "perf_temp", g.perfShowTemp);
        g.bgTheme = clamp(ProcessPrefs.getInt(sp, "bg_theme", g.bgTheme), 0, 4);
        g.bgSpeed = clamp(ProcessPrefs.getInt(sp, "bg_speed", g.bgSpeed), 0, 150);
        g.bgIntensity = clamp(ProcessPrefs.getInt(sp, "bg_intensity", g.bgIntensity), 30, 150);
        g.bgWaveCount = clamp(ProcessPrefs.getInt(sp, "bg_waves", g.bgWaveCount), 3, 8);
        g.bgParticles = ProcessPrefs.getBoolean(sp, "bg_particles", g.bgParticles);
        g.bgScanlines = ProcessPrefs.getBoolean(sp, "bg_scanlines", g.bgScanlines);
        g.appLanguage = clamp(ProcessPrefs.getInt(sp, "app_language", g.appLanguage), 0, 2);
        AppLang.apply(g.appLanguage);
        g.uiTheme = ProcessPrefs.getString(sp, "ui_theme", g.uiTheme);
        if (!Mc2Theme.ID_LA_NIGHT.equals(g.uiTheme)
                && !Mc2Theme.ID_PARIS_NOIR.equals(g.uiTheme)
                && !Mc2Theme.ID_TOKYO_NEON.equals(g.uiTheme)
                && !Mc2Theme.ID_MONO.equals(g.uiTheme)) {
            g.uiTheme = Mc2Theme.ID_LA_NIGHT;
        }
        g.homeStyle = "hero".equals(ProcessPrefs.getString(sp, "home_style", g.homeStyle)) ? "hero" : "split";
        g.bgmEnabled = ProcessPrefs.getBoolean(sp, "bgm_enabled", g.bgmEnabled);
        g.bgmVol = clamp(ProcessPrefs.getInt(sp, "bgm_vol", g.bgmVol), 0, 100);
        g.uiSfx = ProcessPrefs.getBoolean(sp, "ui_sfx", g.uiSfx);
        g.qmSide = "right".equals(ProcessPrefs.getString(sp, "qm_side", g.qmSide)) ? "right" : "left";
        g.padPrompts = ProcessPrefs.getString(sp, "pad_prompts", g.padPrompts);
        if (g.padPrompts == null || g.padPrompts.isEmpty()) g.padPrompts = "auto";
        g.stickDeadzone = clamp(ProcessPrefs.getInt(sp, "stick_deadzone", g.stickDeadzone), 0, 30);
        g.quickOnboardVer = ProcessPrefs.getInt(sp, "quick_onboard_ver", 0);
        g.quickWelcomeVer = ProcessPrefs.getInt(sp, "quick_welcome_ver", 0);
        g.controlScheme = ProcessPrefs.getInt(sp, "control_scheme", g.controlScheme);
        g.touchOpacity = clamp(ProcessPrefs.getInt(sp, "touch_opacity", g.touchOpacity), 20, 100);
        g.autoHideTouchOnGamepad = ProcessPrefs.getBoolean(sp, "auto_hide_touch", g.autoHideTouchOnGamepad);
        String pt = ProcessPrefs.getString(sp, "pad_template", g.padTemplate);
        if ("xbox".equals(pt) || "ps".equals(pt) || "switch".equals(pt) || "velocity".equals(pt)) {
            g.padTemplate = pt;
        } else {
            g.padTemplate = "velocity";
        }
        g.touchSteerMode = clamp(ProcessPrefs.getInt(sp, "touch_steer_mode", g.touchSteerMode), 0, 1);
        g.touchFloatingStick = ProcessPrefs.getBoolean(sp, "touch_float_stick", g.touchFloatingStick);
        g.touchHaptic = ProcessPrefs.getBoolean(sp, "touch_haptic", g.touchHaptic);
        g.touchHidePill = ProcessPrefs.getBoolean(sp, "touch_hide_pill", g.touchHidePill);
        String args = ProcessPrefs.getString(sp, "launch_args", g.launchArgs);
        g.launchArgs = args != null ? args.trim() : "";
        g.mc2hEnabled = ProcessPrefs.getBoolean(sp, "mc2h_enabled", g.mc2hEnabled);
        g.mc2hOpenSpy = ProcessPrefs.getBoolean(sp, "mc2h_openspy", g.mc2hOpenSpy);
        g.mc2hMultiDat = ProcessPrefs.getBoolean(sp, "mc2h_multidat", g.mc2hMultiDat);
        g.mc2hReflectionRes = ProcessPrefs.getInt(sp, "mc2h_refl_res", g.mc2hReflectionRes);
        if (g.mc2hReflectionRes != 128 && g.mc2hReflectionRes != 256
                && g.mc2hReflectionRes != 512 && g.mc2hReflectionRes != 1024) {
            g.mc2hReflectionRes = 512;
        }
        g.mc2hReflNoSkip = ProcessPrefs.getBoolean(sp, "mc2h_refl_noskip", g.mc2hReflNoSkip);
        g.mc2hAiPlayerModels = ProcessPrefs.getBoolean(sp, "mc2h_ai_models", g.mc2hAiPlayerModels);
        g.mc2hShadowPercent = clamp(ProcessPrefs.getInt(sp, "mc2h_shadow_pct", g.mc2hShadowPercent), 50, 150);
        g.mc2hBodyShader = ProcessPrefs.getBoolean(sp, "mc2h_body_shader", g.mc2hBodyShader);
        g.mc2hDrawDistPercent = clamp(ProcessPrefs.getInt(sp, "mc2h_draw_dist_pct", g.mc2hDrawDistPercent), 100, 250);
        g.mc2hMenuScrollFix = ProcessPrefs.getBoolean(sp, "mc2h_menu_scroll", g.mc2hMenuScrollFix);
        g.mc2hBurnoutFpsFix = ProcessPrefs.getBoolean(sp, "mc2h_burnout_fps", g.mc2hBurnoutFpsFix);
        g.mc2hManualReverse = ProcessPrefs.getBoolean(sp, "mc2h_manual_rev", g.mc2hManualReverse);
        g.mc2hExpandWorld = ProcessPrefs.getBoolean(sp, "mc2h_expand_world", g.mc2hExpandWorld);
        g.mc2hTimeWarpPercent = clamp(ProcessPrefs.getInt(sp, "mc2h_time_warp", g.mc2hTimeWarpPercent), 50, 150);
        g.mc2hGravityDeci = clamp(ProcessPrefs.getInt(sp, "mc2h_gravity", g.mc2hGravityDeci), -150, -30);
        g.cheatBuiltinMask = ProcessPrefs.getInt(sp, "cheat_bi_mask", g.cheatBuiltinMask) & CHEAT_BI_MASK_ALL;
        g.cheatTrainerMask = ProcessPrefs.getInt(sp, "cheat_tr_mask", g.cheatTrainerMask) & CHEAT_TR_MASK_ALL;
        g.cheatAiDiffTenths = ProcessPrefs.getInt(sp, "cheat_ai_diff", g.cheatAiDiffTenths);
        if (g.cheatAiDiffTenths != -10 && g.cheatAiDiffTenths != 1
                && g.cheatAiDiffTenths != 5 && g.cheatAiDiffTenths != 10) {
            g.cheatAiDiffTenths = -10;
        }
        g.cheatGameSpeedPct = ProcessPrefs.getInt(sp, "cheat_speed_pct", g.cheatGameSpeedPct);
        if (g.cheatGameSpeedPct != 0 && g.cheatGameSpeedPct != 70 && g.cheatGameSpeedPct != 140
                && g.cheatGameSpeedPct != 210 && g.cheatGameSpeedPct != 350) {
            g.cheatGameSpeedPct = 0;
        }
        g.cheatNitroMultTenths = ProcessPrefs.getInt(sp, "cheat_nitro_mult", g.cheatNitroMultTenths);
        if (g.cheatNitroMultTenths != 10 && g.cheatNitroMultTenths != 15
                && g.cheatNitroMultTenths != 20 && g.cheatNitroMultTenths != 30) {
            g.cheatNitroMultTenths = 10;
        }
        g.cheatTrafficDensity = clamp(ProcessPrefs.getInt(sp, "cheat_traffic", g.cheatTrafficDensity), 0, 4);
        g.cheatPedDensity = clamp(ProcessPrefs.getInt(sp, "cheat_peds", g.cheatPedDensity), 0, 4);
        g.cheatTimeOfDay = clamp(ProcessPrefs.getInt(sp, "cheat_time", g.cheatTimeOfDay), -1, 2);
        g.cheatWeather = clamp(ProcessPrefs.getInt(sp, "cheat_weather", g.cheatWeather), -1, 2);
        if (g.renderer != RENDERER_GLES3 && g.renderer != RENDERER_GLES2) {
            g.renderer = RENDERER_GLES3;
        }
        if (g.controlScheme != SCHEME_MODERN && g.controlScheme != SCHEME_CLASSIC) {
            g.controlScheme = SCHEME_MODERN;
        }
        return g;
    }

    public void save(Context c) {
        final String argsTrim = launchArgs != null ? launchArgs.trim() : "";
        ProcessPrefs.update(c, PREFS, p -> {
            ProcessPrefs.putInt(p, "renderer", renderer);
            ProcessPrefs.putInt(p, "gfx_preset", gfxPreset);
            ProcessPrefs.putInt(p, "scale", scalePercent);
            ProcessPrefs.putInt(p, "fps", fpsCap);
            ProcessPrefs.putBoolean(p, "filter", linearFilter);
            ProcessPrefs.putBoolean(p, "vsync", vsync);
            ProcessPrefs.putInt(p, "aniso_level", anisoLevel);
            ProcessPrefs.putBoolean(p, "depth_24", depth24);
            ProcessPrefs.putBoolean(p, "fog_enabled", fogEnabled);
            ProcessPrefs.putInt(p, "msaa_samples", msaaSamples);
            ProcessPrefs.putBoolean(p, "bloom_enabled", bloomEnabled);
            ProcessPrefs.putBoolean(p, "fxaa_enabled", fxaaEnabled);
            ProcessPrefs.putBoolean(p, "night_enhance", nightEnhance);
            ProcessPrefs.putBoolean(p, "hw_vtx_transform", hwVertexTransform);
            ProcessPrefs.putBoolean(p, "mipmaps_enabled", mipmapsEnabled);
            ProcessPrefs.putInt(p, "aspect_mode", clamp(aspectMode, 0, 2));
            ProcessPrefs.putBoolean(p, "ws_fix", widescreenFix);
            ProcessPrefs.putInt(p, "ws_fov", clamp(widescreenFov, 85, 125));
            ProcessPrefs.putInt(p, "bloom_strength", bloomStrength);
            ProcessPrefs.putInt(p, "gamma_percent", gammaPercent);
            ProcessPrefs.putBoolean(p, "dither_enabled", ditherEnabled);
            ProcessPrefs.putBoolean(p, "overlay", debugOverlay);
            ProcessPrefs.putBoolean(p, "fps_counter", showFpsCounter);
            ProcessPrefs.putInt(p, "perf_pos", perfPos);
            ProcessPrefs.putInt(p, "perf_style", perfStyle);
            ProcessPrefs.putInt(p, "perf_size", perfTextSize);
            ProcessPrefs.putInt(p, "perf_bg_op", perfBgOpacity);
            ProcessPrefs.putBoolean(p, "perf_cpu", perfShowCpu);
            ProcessPrefs.putBoolean(p, "perf_gpu", perfShowGpu);
            ProcessPrefs.putBoolean(p, "perf_ram", perfShowRam);
            ProcessPrefs.putBoolean(p, "perf_temp", perfShowTemp);
            ProcessPrefs.putInt(p, "bg_theme", bgTheme);
            ProcessPrefs.putInt(p, "bg_speed", bgSpeed);
            ProcessPrefs.putInt(p, "bg_intensity", bgIntensity);
            ProcessPrefs.putInt(p, "bg_waves", bgWaveCount);
            ProcessPrefs.putBoolean(p, "bg_particles", bgParticles);
            ProcessPrefs.putBoolean(p, "bg_scanlines", bgScanlines);
            ProcessPrefs.putInt(p, "app_language", appLanguage);
            ProcessPrefs.putString(p, "ui_theme", uiTheme != null ? uiTheme : Mc2Theme.ID_LA_NIGHT);
            ProcessPrefs.putString(p, "home_style", "hero".equals(homeStyle) ? "hero" : "split");
            ProcessPrefs.putBoolean(p, "bgm_enabled", bgmEnabled);
            ProcessPrefs.putInt(p, "bgm_vol", clamp(bgmVol, 0, 100));
            ProcessPrefs.putBoolean(p, "ui_sfx", uiSfx);
            ProcessPrefs.putString(p, "qm_side", "right".equals(qmSide) ? "right" : "left");
            ProcessPrefs.putString(p, "pad_prompts", padPrompts != null ? padPrompts : "auto");
            ProcessPrefs.putInt(p, "stick_deadzone", clamp(stickDeadzone, 0, 30));
            ProcessPrefs.putInt(p, "quick_onboard_ver", quickOnboardVer);
            ProcessPrefs.putInt(p, "quick_welcome_ver", quickWelcomeVer);
            ProcessPrefs.putInt(p, "control_scheme", controlScheme);
            ProcessPrefs.putInt(p, "touch_opacity", clamp(touchOpacity, 20, 100));
            ProcessPrefs.putBoolean(p, "auto_hide_touch", autoHideTouchOnGamepad);
            ProcessPrefs.putString(p, "pad_template", padTemplate != null ? padTemplate : "velocity");
            ProcessPrefs.putInt(p, "touch_steer_mode", clamp(touchSteerMode, 0, 1));
            ProcessPrefs.putBoolean(p, "touch_float_stick", touchFloatingStick);
            ProcessPrefs.putBoolean(p, "touch_haptic", touchHaptic);
            ProcessPrefs.putBoolean(p, "touch_hide_pill", touchHidePill);
            ProcessPrefs.putString(p, "launch_args", argsTrim);
            ProcessPrefs.putBoolean(p, "mc2h_enabled", mc2hEnabled);
            ProcessPrefs.putBoolean(p, "mc2h_openspy", mc2hOpenSpy);
            ProcessPrefs.putBoolean(p, "mc2h_multidat", mc2hMultiDat);
            ProcessPrefs.putInt(p, "mc2h_refl_res", mc2hReflectionRes);
            ProcessPrefs.putBoolean(p, "mc2h_refl_noskip", mc2hReflNoSkip);
            ProcessPrefs.putBoolean(p, "mc2h_ai_models", mc2hAiPlayerModels);
            ProcessPrefs.putInt(p, "mc2h_shadow_pct", mc2hShadowPercent);
            ProcessPrefs.putBoolean(p, "mc2h_body_shader", mc2hBodyShader);
            ProcessPrefs.putInt(p, "mc2h_draw_dist_pct", mc2hDrawDistPercent);
            ProcessPrefs.putBoolean(p, "mc2h_menu_scroll", mc2hMenuScrollFix);
            ProcessPrefs.putBoolean(p, "mc2h_burnout_fps", mc2hBurnoutFpsFix);
            ProcessPrefs.putBoolean(p, "mc2h_manual_rev", mc2hManualReverse);
            ProcessPrefs.putBoolean(p, "mc2h_expand_world", mc2hExpandWorld);
            ProcessPrefs.putInt(p, "mc2h_time_warp", mc2hTimeWarpPercent);
            ProcessPrefs.putInt(p, "mc2h_gravity", mc2hGravityDeci);
            ProcessPrefs.putInt(p, "cheat_bi_mask", cheatBuiltinMask & CHEAT_BI_MASK_ALL);
            ProcessPrefs.putInt(p, "cheat_tr_mask", cheatTrainerMask & CHEAT_TR_MASK_ALL);
            ProcessPrefs.putInt(p, "cheat_ai_diff", cheatAiDiffTenths);
            ProcessPrefs.putInt(p, "cheat_speed_pct", cheatGameSpeedPct);
            ProcessPrefs.putInt(p, "cheat_nitro_mult", cheatNitroMultTenths);
            ProcessPrefs.putInt(p, "cheat_traffic", clamp(cheatTrafficDensity, 0, 4));
            ProcessPrefs.putInt(p, "cheat_peds", clamp(cheatPedDensity, 0, 4));
            ProcessPrefs.putInt(p, "cheat_time", clamp(cheatTimeOfDay, -1, 2));
            ProcessPrefs.putInt(p, "cheat_weather", clamp(cheatWeather, -1, 2));
        });
        AppLang.apply(appLanguage);
    }

    public String argsSummary() {
        String s = launchArgs != null ? launchArgs.trim() : "";
        return s.isEmpty() ? AppLang.t("Estándar", "Standard") : s;
    }

    public String rendererName() {
        return renderer == RENDERER_GLES2 ? "OpenGL ES 2" : "OpenGL ES 3";
    }

    public String fpsLabel() {
        return fpsCap == 0 ? AppLang.t("sin límite", "unlimited") : (fpsCap + " fps");
    }

    public String schemeLabel() {
        return controlScheme == SCHEME_CLASSIC
                ? AppLang.t("Clásico PS2/Xbox", "Classic PS2/Xbox")
                : AppLang.t("Xbox Moderno", "Modern Xbox");
    }

    public void applyPreset(Context ctx, int preset) {
        gfxPreset = clamp(preset, 0, 4);
        if (gfxPreset == PRESET_CUSTOM) return;
        int effective = gfxPreset;
        if (gfxPreset == PRESET_RECOMMENDED && ctx != null) {
            GpuTierDetector.HardwareInfo hw = GpuTierDetector.detect(ctx);
            switch (hw.tier) {
                case ULTRA:
                    renderer = RENDERER_GLES3;
                    scalePercent = 125;
                    fpsCap = 60;
                    vsync = true;
                    linearFilter = true;
                    anisoLevel = 16;
                    depth24 = true;
                    fogEnabled = true;
                    msaaSamples = 2;
                    bloomEnabled = true;
                    fxaaEnabled = true;
                    nightEnhance = true;
                    hwVertexTransform = true;
                    mipmapsEnabled = true;
                    bloomStrength = 42;
                    ditherEnabled = false;
                    return;
                case HIGH:
                    effective = PRESET_HIGH;
                    break;
                case MID:
                    effective = PRESET_MID;
                    break;
                default:
                    effective = PRESET_LOW;
                    break;
            }
        }
        if (effective == PRESET_LOW) {
            renderer = RENDERER_GLES3;
            scalePercent = 80;
            fpsCap = 60;
            vsync = true;
            linearFilter = true;
            anisoLevel = 4;
            depth24 = false;
            fogEnabled = true;
            msaaSamples = 0;
            bloomEnabled = false;
            fxaaEnabled = false;
            nightEnhance = false;
            hwVertexTransform = true;
            mipmapsEnabled = false;
            bloomStrength = 35;
            ditherEnabled = false;
        } else if (effective == PRESET_MID) {
            renderer = RENDERER_GLES3;
            scalePercent = 100;
            fpsCap = 60;
            vsync = true;
            linearFilter = true;
            anisoLevel = 8;
            depth24 = true;
            fogEnabled = true;
            msaaSamples = 0;
            bloomEnabled = false;
            fxaaEnabled = true;
            nightEnhance = true;
            hwVertexTransform = true;
            mipmapsEnabled = true;
            bloomStrength = 42;
            ditherEnabled = false;
        } else {
            // HIGH (o fallback Recomendado sin contexto)
            renderer = RENDERER_GLES3;
            scalePercent = 100;
            fpsCap = 60;
            vsync = true;
            linearFilter = true;
            anisoLevel = 16;
            depth24 = true;
            fogEnabled = true;
            msaaSamples = 2;
            bloomEnabled = true;
            fxaaEnabled = true;
            nightEnhance = true;
            hwVertexTransform = true;
            mipmapsEnabled = true;
            bloomStrength = 42;
            ditherEnabled = false;
        }
    }

    public String presetName() {
        switch (gfxPreset) {
            case PRESET_RECOMMENDED: return AppLang.t("Recomendado", "Recommended");
            case PRESET_LOW: return AppLang.t("Bajos", "Low");
            case PRESET_MID: return AppLang.t("Medios", "Medium");
            case PRESET_HIGH: return AppLang.t("Alto", "High");
            default: return AppLang.t("Personalizado", "Custom");
        }
    }

    public String summary() {
        return presetName() + " · " + scalePercent + "% · " + fpsLabel() + " · " + schemeLabel();
    }

    public String mc2hookSummary() {
        if (!mc2hEnabled) return AppLang.t("Inactivo", "Disabled");
        StringBuilder sb = new StringBuilder(AppLang.t("Activo", "Enabled"));
        if (mc2hOpenSpy) sb.append(" · OpenSpy");
        if (mc2hMultiDat) sb.append(" · Multi-DAT");
        sb.append(" · Ref ").append(mc2hReflectionRes).append("px");
        return sb.toString();
    }

    public void resetCheats() {
        cheatBuiltinMask = 0;
        cheatTrainerMask = 0;
        cheatAiDiffTenths = -10;
        cheatGameSpeedPct = 0;
        cheatNitroMultTenths = 10;
        cheatTrafficDensity = 4;
        cheatPedDensity = 4;
        cheatTimeOfDay = -1;
        cheatWeather = -1;
    }

    public int activeCheatsCount() {
        int n = Integer.bitCount(cheatBuiltinMask & CHEAT_BI_MASK_ALL)
                + Integer.bitCount(cheatTrainerMask & CHEAT_TR_MASK_ALL);
        if (cheatAiDiffTenths >= 0) n++;
        if (cheatGameSpeedPct > 0) n++;
        if (cheatNitroMultTenths != 10) n++;
        if (cheatTrafficDensity != 4) n++;
        if (cheatPedDensity != 4) n++;
        if (cheatTimeOfDay != -1) n++;
        if (cheatWeather != -1) n++;
        return n;
    }

    public void resetDefaultsPreserveUi(Context c) {
        GameConfig d = new GameConfig();
        d.appLanguage = appLanguage;
        d.uiTheme = uiTheme;
        d.homeStyle = homeStyle;
        d.bgmEnabled = bgmEnabled;
        d.bgmVol = bgmVol;
        d.uiSfx = uiSfx;
        d.qmSide = qmSide;
        d.padPrompts = padPrompts;
        d.quickOnboardVer = quickOnboardVer;
        d.quickWelcomeVer = quickWelcomeVer;
        d.applyPreset(c, PRESET_RECOMMENDED);

        renderer = d.renderer;
        gfxPreset = d.gfxPreset;
        scalePercent = d.scalePercent;
        fpsCap = d.fpsCap;
        linearFilter = d.linearFilter;
        vsync = d.vsync;
        anisoLevel = d.anisoLevel;
        depth24 = d.depth24;
        fogEnabled = d.fogEnabled;
        msaaSamples = d.msaaSamples;
        bloomEnabled = d.bloomEnabled;
        fxaaEnabled = d.fxaaEnabled;
        nightEnhance = d.nightEnhance;
        hwVertexTransform = d.hwVertexTransform;
        mipmapsEnabled = d.mipmapsEnabled;
        aspectMode = d.aspectMode;
        widescreenFix = d.widescreenFix;
        widescreenFov = d.widescreenFov;
        bloomStrength = d.bloomStrength;
        gammaPercent = d.gammaPercent;
        ditherEnabled = d.ditherEnabled;
        debugOverlay = d.debugOverlay;
        showFpsCounter = d.showFpsCounter;
        perfPos = d.perfPos;
        perfStyle = d.perfStyle;
        perfTextSize = d.perfTextSize;
        perfBgOpacity = d.perfBgOpacity;
        perfShowCpu = d.perfShowCpu;
        perfShowGpu = d.perfShowGpu;
        perfShowRam = d.perfShowRam;
        perfShowTemp = d.perfShowTemp;
        controlScheme = d.controlScheme;
        touchOpacity = d.touchOpacity;
        autoHideTouchOnGamepad = d.autoHideTouchOnGamepad;
        padTemplate = d.padTemplate;
        touchSteerMode = d.touchSteerMode;
        touchFloatingStick = d.touchFloatingStick;
        touchHaptic = d.touchHaptic;
        touchHidePill = d.touchHidePill;
        stickDeadzone = d.stickDeadzone;
        launchArgs = d.launchArgs;
        mc2hEnabled = d.mc2hEnabled;
        mc2hOpenSpy = d.mc2hOpenSpy;
        mc2hMultiDat = d.mc2hMultiDat;
        mc2hReflectionRes = d.mc2hReflectionRes;
        mc2hReflNoSkip = d.mc2hReflNoSkip;
        mc2hAiPlayerModels = d.mc2hAiPlayerModels;
        mc2hShadowPercent = d.mc2hShadowPercent;
        mc2hBodyShader = d.mc2hBodyShader;
        mc2hDrawDistPercent = d.mc2hDrawDistPercent;
        mc2hMenuScrollFix = d.mc2hMenuScrollFix;
        mc2hBurnoutFpsFix = d.mc2hBurnoutFpsFix;
        mc2hManualReverse = d.mc2hManualReverse;
        mc2hExpandWorld = d.mc2hExpandWorld;
        mc2hTimeWarpPercent = d.mc2hTimeWarpPercent;
        mc2hGravityDeci = d.mc2hGravityDeci;
        resetCheats();
        save(c);
    }

    public static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
