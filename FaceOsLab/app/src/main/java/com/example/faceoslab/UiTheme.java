package com.example.faceoslab;

import android.content.Context;
import android.content.SharedPreferences;

enum UiTheme {
    SKY_STAR(
            "sky_star",
            "天上星",
            "星轨苍穹 · 冷冽澄明",
            "深邃钴蓝夜空与同心星轨交织，冰蓝星辉映衬暮光琥珀",
            R.drawable.bg_sky_star,
            0xFF091224,
            new int[]{0x42060F22, 0x6809152D, 0x9E060D1C},
            new int[]{0x82071124, 0x9A0A162E, 0xB8070F20},
            new int[]{0xCF122344, 0xC20B162C},
            0xDB0F1D38,
            0xCF172B50,
            0xF20E1B34,
            0xF4101F3B,
            0x588CC2FF,
            0xA6A6D2FF,
            0x388CC2FF,
            0xFFF4F8FF,
            0xFFB9CDE9,
            0xFF82BEFF,
            0xFFC6E2FF,
            0xFF3B76D4,
            0xFF6EB3FF,
            0xFFF8FBFF,
            0xFF7CE2FF,
            0xFF5CE1C6,
            0xFFFFC16B,
            0xFFFF7A88,
            0x48275296,
            0x42155249,
            0x42184B68,
            0x485E1D29,
            0xBD081224,
            0x3382BEFF
    ),
    WATER_MOON(
            "water_moon",
            "水中月",
            "烟波粉月 · 温润如诗",
            "绯霞雪岭映照水畔暖金新月，柔雾粉韵交融流光香槟",
            R.drawable.bg_water_moon,
            0xFF28131F,
            new int[]{0x343D1929, 0x66381626, 0x9228101C},
            new int[]{0x6E361726, 0x8A2F1422, 0xAA240F1A},
            new int[]{0xD4472236, 0xC7341827},
            0xDE3B1C2D,
            0xD14F273D,
            0xF4361A29,
            0xF53B1D2E,
            0x6BFFC6B8,
            0xB2FFE0C8,
            0x42FFC6B8,
            0xFFFFF8F5,
            0xFFF1C8CC,
            0xFFFFB89E,
            0xFFFFE7C4,
            0xFFD96A7E,
            0xFFF49F82,
            0xFFFFFCF9,
            0xFFFFD79A,
            0xFF7BE3BA,
            0xFFFFD07E,
            0xFFFF7E92,
            0x4D8E3F4E,
            0x421E5745,
            0x487C4F2B,
            0x4F6E2030,
            0xC22B131F,
            0x38FFB89E
    );

    private static final String PREFS = "aura_ui_prefs";
    private static final String KEY_THEME = "selected_theme";

    final String id;
    final String title;
    final String subtitle;
    final String description;
    final int backgroundRes;
    final int baseColor;
    final int[] welcomeScrim;
    final int[] pageScrim;
    final int[] glassGradient;
    final int cardSolid;
    final int cardAlt;
    final int dialogBg;
    final int menuBg;
    final int border;
    final int borderStrong;
    final int divider;
    final int textPrimary;
    final int textSecondary;
    final int accent;
    final int accentBright;
    final int btnStart;
    final int btnEnd;
    final int onPrimaryBtn;
    final int secondaryAccent;
    final int success;
    final int warning;
    final int danger;
    final int pillBgAccent;
    final int pillBgSuccess;
    final int pillBgSecondary;
    final int pillBgDanger;
    final int hudPillBg;
    final int ripple;

    UiTheme(String id, String title, String subtitle, String description, int backgroundRes,
            int baseColor, int[] welcomeScrim, int[] pageScrim, int[] glassGradient,
            int cardSolid, int cardAlt, int dialogBg, int menuBg,
            int border, int borderStrong, int divider,
            int textPrimary, int textSecondary,
            int accent, int accentBright, int btnStart, int btnEnd, int onPrimaryBtn,
            int secondaryAccent, int success, int warning, int danger,
            int pillBgAccent, int pillBgSuccess, int pillBgSecondary, int pillBgDanger,
            int hudPillBg, int ripple) {
        this.id = id;
        this.title = title;
        this.subtitle = subtitle;
        this.description = description;
        this.backgroundRes = backgroundRes;
        this.baseColor = baseColor;
        this.welcomeScrim = welcomeScrim;
        this.pageScrim = pageScrim;
        this.glassGradient = glassGradient;
        this.cardSolid = cardSolid;
        this.cardAlt = cardAlt;
        this.dialogBg = dialogBg;
        this.menuBg = menuBg;
        this.border = border;
        this.borderStrong = borderStrong;
        this.divider = divider;
        this.textPrimary = textPrimary;
        this.textSecondary = textSecondary;
        this.accent = accent;
        this.accentBright = accentBright;
        this.btnStart = btnStart;
        this.btnEnd = btnEnd;
        this.onPrimaryBtn = onPrimaryBtn;
        this.secondaryAccent = secondaryAccent;
        this.success = success;
        this.warning = warning;
        this.danger = danger;
        this.pillBgAccent = pillBgAccent;
        this.pillBgSuccess = pillBgSuccess;
        this.pillBgSecondary = pillBgSecondary;
        this.pillBgDanger = pillBgDanger;
        this.hudPillBg = hudPillBg;
        this.ripple = ripple;
    }

    UiTheme toggle() {
        return this == SKY_STAR ? WATER_MOON : SKY_STAR;
    }

    static UiTheme load(Context context) {
        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String saved = sp.getString(KEY_THEME, SKY_STAR.id);
        return WATER_MOON.id.equals(saved) ? WATER_MOON : SKY_STAR;
    }

    static void save(Context context, UiTheme theme) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_THEME, theme.id)
                .apply();
    }
}
