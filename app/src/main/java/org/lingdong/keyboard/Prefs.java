package org.lingdong.keyboard;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

/** All user settings for Lingdong IME. Stored locally only. */
public final class Prefs {
    public static final String NAME = "settings";

    public static final String KEY_VIBRATE = "vibrate";
    public static final String KEY_VIBRATE_STRENGTH = "vibrate_strength"; // 0 weak 1 medium 2 strong
    public static final String KEY_SOUND = "sound";
    public static final String KEY_THEME = "theme"; // 0 system, 1 light, 2 dark
    public static final String KEY_ACCENT = "accent"; // 0 default 1 blue 2 green 3 purple 4 orange
    // v2 key: default changed to 15, old stored value must not win
    public static final String KEY_CANDIDATES = "candidates_v2";
    public static final String KEY_LAYOUT = "layout"; // 0 = 26-key, 1 = T9 nine-grid
    public static final String KEY_ZH_LAYOUT = "zh_layout"; // 0 = 拼音26键, 1 = 拼音9键
    public static final String KEY_SHUANGPIN = "shuangpin"; // 0 off, 1 Xiaohe, 2 Ziranma
    public static final String KEY_FUZZY_ZCS = "fuzzy_zcs"; // zh/ch/sh <-> z/c/s
    public static final String KEY_FUZZY_NL = "fuzzy_nl";
    public static final String KEY_FUZZY_FH = "fuzzy_fh";
    public static final String KEY_FUZZY_RL = "fuzzy_rl";
    public static final String KEY_FUZZY_NASAL = "fuzzy_nasal"; // an/ang, en/eng, in/ing
    public static final String KEY_ASSOCIATION = "association";
    public static final String KEY_TRADITIONAL = "traditional";
    public static final String KEY_ENGLISH_PREDICT = "english_predict";
    public static final String KEY_AUTO_CAP = "auto_cap";
    public static final String KEY_CLIPBOARD_RECORD = "clipboard_record";
    public static final String KEY_HEIGHT = "height"; // 0 small 1 medium 2 large
    public static final String KEY_ONE_HAND = "one_hand"; // 0 off 1 left 2 right
    public static final String KEY_NUMBER_ROW = "number_row";
    public static final String KEY_SHOW_PINYIN = "show_pinyin";
    public static final String KEY_LONG_PRESS = "long_press";

    private Prefs() {
    }

    public static SharedPreferences get(Context ctx) {
        return ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public static boolean bool(Context ctx, String key, boolean def) {
        return get(ctx).getBoolean(key, def);
    }

    public static int integer(Context ctx, String key, int def) {
        return get(ctx).getInt(key, def);
    }

    public static boolean vibrate(Context ctx) {
        return bool(ctx, KEY_VIBRATE, true);
    }

    public static int candidateLimit(Context ctx) {
        int n = integer(ctx, KEY_CANDIDATES, 15);
        return Math.max(1, Math.min(999, n));
    }

    public static boolean dark(Context ctx) {
        int theme = integer(ctx, KEY_THEME, 0);
        if (theme == 1) return false;
        if (theme == 2) return true;
        int night = ctx.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Accent colour used for the pressed key and the first candidate. */
    public static int accentColor(Context ctx) {
        switch (integer(ctx, KEY_ACCENT, 0)) {
            case 1:
                return 0xFF2F6FDE;
            case 2:
                return 0xFF1E9E6A;
            case 3:
                return 0xFF7A4FD0;
            case 4:
                return 0xFFE07B24;
            default:
                return dark(ctx) ? 0xFF9EC1E8 : 0xFF3A6EA5;
        }
    }
}
