package com.pmc2android.xgowther2102;

import android.content.Context;
import android.util.SparseIntArray;
import android.view.KeyEvent;

import java.util.Locale;
import java.util.Properties;

/**
 * Remapeador de 12 botones para mandos físicos adaptado a Midnight Club II.
 * Persistencia atómica vía ProcessPrefs (compatible con proceso aislado :game).
 */
final class GamepadRemapper {
    private static final String PREFS_NAME = "mc2_gp_remap";
    private static final String PREF_PREFIX = "gp_v1_";

    static final class ActionSlot {
        final int gameKeyCode;
        final String labelEs;
        final String labelEn;

        ActionSlot(int gameKeyCode, String labelEs, String labelEn) {
            this.gameKeyCode = gameKeyCode;
            this.labelEs = labelEs;
            this.labelEn = labelEn;
        }
    }

    static final ActionSlot[] SLOTS = new ActionSlot[]{
        new ActionSlot(KeyEvent.KEYCODE_BUTTON_A,      "Acelerar / Confirmar",       "Gas / Confirm"),
        new ActionSlot(KeyEvent.KEYCODE_BUTTON_B,      "Freno de mano / Atrás",      "Handbrake / Back"),
        new ActionSlot(KeyEvent.KEYCODE_BUTTON_X,      "Freno / Reversa",            "Brake / Reverse"),
        new ActionSlot(KeyEvent.KEYCODE_BUTTON_Y,      "Cambiar cámara",             "Cycle Camera"),
        new ActionSlot(KeyEvent.KEYCODE_BUTTON_L1,     "Peso / Freno mano",          "Weight / Handbrake"),
        new ActionSlot(KeyEvent.KEYCODE_BUTTON_R1,     "Nitro / Claxon",             "Nitro / Horn"),
        new ActionSlot(KeyEvent.KEYCODE_BUTTON_L2,     "Freno / Mirar atrás",        "Brake / Look Back"),
        new ActionSlot(KeyEvent.KEYCODE_BUTTON_R2,     "Acelerar / Nitro",           "Gas / Nitro"),
        new ActionSlot(KeyEvent.KEYCODE_BUTTON_THUMBL, "Luces / Claxon",             "Lights / Horn"),
        new ActionSlot(KeyEvent.KEYCODE_BUTTON_THUMBR, "Mapa rápido",                "Quick Map"),
        new ActionSlot(KeyEvent.KEYCODE_BUTTON_START,  "Pausa / Menú",               "Pause / Menu"),
        new ActionSlot(KeyEvent.KEYCODE_BUTTON_SELECT, "Tabla / Vista",              "Scoreboard / View")
    };

    static final int[] ASSIGNABLE_KEYS = new int[]{
        KeyEvent.KEYCODE_BUTTON_A,
        KeyEvent.KEYCODE_BUTTON_B,
        KeyEvent.KEYCODE_BUTTON_X,
        KeyEvent.KEYCODE_BUTTON_Y,
        KeyEvent.KEYCODE_BUTTON_L1,
        KeyEvent.KEYCODE_BUTTON_R1,
        KeyEvent.KEYCODE_BUTTON_L2,
        KeyEvent.KEYCODE_BUTTON_R2,
        KeyEvent.KEYCODE_BUTTON_THUMBL,
        KeyEvent.KEYCODE_BUTTON_THUMBR,
        KeyEvent.KEYCODE_BUTTON_START,
        KeyEvent.KEYCODE_BUTTON_SELECT
    };

    static final class RuntimeTable {
        private final SparseIntArray physToGame = new SparseIntArray(16);

        int translate(int physicalKeyCode) {
            return physToGame.get(physicalKeyCode, physicalKeyCode);
        }

        boolean isRemapped(int physicalKeyCode) {
            return physToGame.indexOfKey(physicalKeyCode) >= 0
                && physToGame.get(physicalKeyCode) != physicalKeyCode;
        }
    }

    private GamepadRemapper() {}

    static boolean isSupportedButtonKey(int keyCode) {
        for (int k : ASSIGNABLE_KEYS) {
            if (k == keyCode) return true;
        }
        return false;
    }

    static int getPhysicalForAction(Context ctx, int gameKeyCode) {
        Properties p = ProcessPrefs.load(ctx, PREFS_NAME);
        return ProcessPrefs.getInt(p, PREF_PREFIX + gameKeyCode, gameKeyCode);
    }

    static void assignPhysicalToAction(Context ctx, int gameKeyCode, int newPhysKeyCode) {
        if (!isSupportedButtonKey(gameKeyCode) || !isSupportedButtonKey(newPhysKeyCode)) return;
        ProcessPrefs.update(ctx, PREFS_NAME, p -> {
            int oldPhysOfTarget = ProcessPrefs.getInt(p, PREF_PREFIX + gameKeyCode, gameKeyCode);
            for (ActionSlot slot : SLOTS) {
                if (slot.gameKeyCode == gameKeyCode) continue;
                int curPhys = ProcessPrefs.getInt(p, PREF_PREFIX + slot.gameKeyCode, slot.gameKeyCode);
                if (curPhys == newPhysKeyCode) {
                    if (oldPhysOfTarget == slot.gameKeyCode) {
                        p.remove(PREF_PREFIX + slot.gameKeyCode);
                    } else {
                        ProcessPrefs.putInt(p, PREF_PREFIX + slot.gameKeyCode, oldPhysOfTarget);
                    }
                }
            }
            if (newPhysKeyCode == gameKeyCode) {
                p.remove(PREF_PREFIX + gameKeyCode);
            } else {
                ProcessPrefs.putInt(p, PREF_PREFIX + gameKeyCode, newPhysKeyCode);
            }
        });
    }

    static void resetAll(Context ctx) {
        ProcessPrefs.update(ctx, PREFS_NAME, p -> {
            for (ActionSlot slot : SLOTS) {
                p.remove(PREF_PREFIX + slot.gameKeyCode);
            }
        });
    }

    static boolean isNintendoSwapped(Context ctx) {
        Properties p = ProcessPrefs.load(ctx, PREFS_NAME);
        return ProcessPrefs.getInt(p, PREF_PREFIX + KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_A) == KeyEvent.KEYCODE_BUTTON_B
            && ProcessPrefs.getInt(p, PREF_PREFIX + KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_B) == KeyEvent.KEYCODE_BUTTON_A
            && ProcessPrefs.getInt(p, PREF_PREFIX + KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_X) == KeyEvent.KEYCODE_BUTTON_Y
            && ProcessPrefs.getInt(p, PREF_PREFIX + KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_Y) == KeyEvent.KEYCODE_BUTTON_X;
    }

    static void applyNintendoSwap(Context ctx) {
        final boolean swapped = isNintendoSwapped(ctx);
        ProcessPrefs.update(ctx, PREFS_NAME, p -> {
            if (swapped) {
                p.remove(PREF_PREFIX + KeyEvent.KEYCODE_BUTTON_A);
                p.remove(PREF_PREFIX + KeyEvent.KEYCODE_BUTTON_B);
                p.remove(PREF_PREFIX + KeyEvent.KEYCODE_BUTTON_X);
                p.remove(PREF_PREFIX + KeyEvent.KEYCODE_BUTTON_Y);
            } else {
                ProcessPrefs.putInt(p, PREF_PREFIX + KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B);
                ProcessPrefs.putInt(p, PREF_PREFIX + KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_A);
                ProcessPrefs.putInt(p, PREF_PREFIX + KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y);
                ProcessPrefs.putInt(p, PREF_PREFIX + KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_X);
            }
        });
    }

    static int countCustomBindings(Context ctx) {
        if (ctx == null) return 0;
        Properties p = ProcessPrefs.load(ctx, PREFS_NAME);
        int n = 0;
        for (ActionSlot slot : SLOTS) {
            if (ProcessPrefs.getInt(p, PREF_PREFIX + slot.gameKeyCode, slot.gameKeyCode) != slot.gameKeyCode) {
                n++;
            }
        }
        return n;
    }

    static RuntimeTable loadRuntimeTable(Context ctx) {
        RuntimeTable t = new RuntimeTable();
        if (ctx == null) return t;
        Properties p = ProcessPrefs.load(ctx, PREFS_NAME);
        for (ActionSlot slot : SLOTS) {
            int phys = ProcessPrefs.getInt(p, PREF_PREFIX + slot.gameKeyCode, slot.gameKeyCode);
            t.physToGame.put(phys, slot.gameKeyCode);
        }
        return t;
    }

    static String keyLabel(int keyCode, String style) {
        String s = style != null ? style.toLowerCase(Locale.ROOT) : "xbox";
        boolean isPs = "ps".equals(s) || "ps4".equals(s) || "ps5".equals(s);
        boolean isSwitch = "switch".equals(s);
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_A:      return isPs ? "\u2715" : (isSwitch ? "B" : "A");
            case KeyEvent.KEYCODE_BUTTON_B:      return isPs ? "\u25CB" : (isSwitch ? "A" : "B");
            case KeyEvent.KEYCODE_BUTTON_X:      return isPs ? "\u25A1" : (isSwitch ? "Y" : "X");
            case KeyEvent.KEYCODE_BUTTON_Y:      return isPs ? "\u25B3" : (isSwitch ? "X" : "Y");
            case KeyEvent.KEYCODE_BUTTON_L1:     return isPs ? "L1" : (isSwitch ? "L" : "LB");
            case KeyEvent.KEYCODE_BUTTON_R1:     return isPs ? "R1" : (isSwitch ? "R" : "RB");
            case KeyEvent.KEYCODE_BUTTON_L2:     return isPs ? "L2" : (isSwitch ? "ZL" : "LT");
            case KeyEvent.KEYCODE_BUTTON_R2:     return isPs ? "R2" : (isSwitch ? "ZR" : "RT");
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return isPs || isSwitch ? "L3" : "LS";
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return isPs || isSwitch ? "R3" : "RS";
            case KeyEvent.KEYCODE_BUTTON_START:  return isPs ? "OPTIONS" : (isSwitch ? "+" : "MENU");
            case KeyEvent.KEYCODE_BUTTON_SELECT: return isPs ? "SHARE" : (isSwitch ? "-" : "VIEW");
            default:                             return KeyEvent.keyCodeToString(keyCode);
        }
    }
}
