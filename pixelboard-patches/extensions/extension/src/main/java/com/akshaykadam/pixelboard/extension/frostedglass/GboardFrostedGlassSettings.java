package com.akshaykadam.pixelboard.extension.frostedglass;

import android.content.Context;
import android.content.SharedPreferences;

import com.akshaykadam.pixelboard.extension.settings.GboardPatchesSettings;

/** Settings owned by the module; the theme ZIP remains the source of palette and alpha. */
public final class GboardFrostedGlassSettings {
    public static final String PREF_KEY_ENABLED = "pref_frosted_glass_enabled";
    public static final String PREF_KEY_BLUR_RADIUS_PX = "pref_frosted_glass_blur_radius_px";
    public static final String PREF_KEY_TRANSPARENCY_MODE = "pref_frosted_glass_transparency_mode";
    public static final String PREF_KEY_CUSTOM_OPACITY = "pref_frosted_glass_custom_opacity";
    public static final String PREF_KEY_KEY_TRANSPARENCY_MODE = "pref_frosted_glass_key_transparency_mode";
    public static final String PREF_KEY_KEY_CUSTOM_OPACITY = "pref_frosted_glass_key_custom_opacity";
    public static final String PREF_KEY_BLUR_LIFT = "pref_frosted_glass_blur_lift";
    public static final String PREF_KEY_ZONED_FROST = "pref_frosted_glass_zoned_frost";
    // BOS 1.5.44: two Raised-frost styles Bos asked to compare
    // (2026-12-18 21:41): "asd" = frost decreases after the ASD row
    // and transitions to transparent above it; "toolbar" = frost
    // held higher, only the header above the QWE row gradually
    // becomes transparent through the digit row, transparent on the
    // top mic/settings panel itself.
    public static final String PREF_KEY_FROST_STYLE = "pref_frosted_glass_frost_style";
    // BOS 1.5.50: frameless voice-input strip (Bos 2026-12-18 23:05,
    // voice dumps + screenshots). On: the stock strip frame is removed
    // and its sound glow dissipates edge to edge across the buttons.
    // Off: the exact stock strip drawable is restored.
    public static final String PREF_KEY_VOICE_STRIP_FRAMELESS =
            "pref_frosted_glass_voice_strip_frameless";
    public static final boolean DEFAULT_VOICE_STRIP_FRAMELESS = true;
    public static final String FROST_STYLE_ASD = "asd";
    public static final String FROST_STYLE_TOOLBAR = "toolbar";
    public static final String DEFAULT_FROST_STYLE = FROST_STYLE_ASD;
    // BOS 1.5.30: toggle between zoned frost (Bos zones) and previous look.
    public static final boolean DEFAULT_ZONED_FROST = true;
    // Keep the seamless navigation bar preference in the Frosted Glass settings page.
    public static final String PREF_KEY_SEAMLESS_NAV_BAR_ENABLED = "pref_seamless_nav_bar_enabled";
    public static final boolean DEFAULT_SEAMLESS_NAV_BAR_ENABLED = true;
    private static final String PREF_KEY_HEADER_ALPHA = "pref_frosted_glass_header_alpha";
    private static final String PREF_KEY_BODY_ALPHA = "pref_frosted_glass_body_alpha";
    private static final String PREF_KEY_KEYTOP_ALPHA = "pref_frosted_glass_keytop_alpha";
    public static final boolean DEFAULT_ENABLED = false;
    public static final int DEFAULT_BLUR_STRENGTH = 55;
    public static final String TRANSPARENCY_MODE_THEME = "theme";
    public static final String TRANSPARENCY_MODE_CUSTOM = "custom";
    public static final int DEFAULT_CUSTOM_OPACITY = 45;
    public static final int DEFAULT_KEY_CUSTOM_OPACITY = 20;
    // BOS 1.5.25/1.5.26: blur lift 0-100% (Bos spec 2026-12-18).
    // Minimum 0 is the exact 1.5.24 look (no veil drawn at all).
    // Maximum: strong frost over the top of the panel, dissipation
    // starts at the A (home) row level and fades to nothing below it.
    // Default 60 so the experiment is clearly visible for his test;
    // drag to 0 to return to the original look.
    public static final int DEFAULT_BLUR_LIFT = 60;
    public static final int MIN_BLUR_LIFT = 0;
    public static final int MAX_BLUR_LIFT = 100;
    // 0 is least blur; the panel veil stays frosted. 100 is maximum frost.
    public static final int MIN_BLUR_STRENGTH = 0;
    public static final int MAX_BLUR_STRENGTH = 100;
    public static final int MIN_BLUR_RADIUS_PX = 0;
    public static final int MAX_BLUR_RADIUS_PX = 160;

    private GboardFrostedGlassSettings() {
    }

    public static boolean readEnabled(SharedPreferences preferences) {
        if (preferences == null) {
            return DEFAULT_ENABLED;
        }
        Object raw = preferences.getAll().get(PREF_KEY_ENABLED);
        if (raw instanceof Boolean value) {
            return value.booleanValue();
        }
        if (raw instanceof String value) {
            if ("true".equalsIgnoreCase(value)) {
                return true;
            }
            if ("false".equalsIgnoreCase(value)) {
                return false;
            }
        }
        return DEFAULT_ENABLED;
    }

    public static int readBlurStrength(SharedPreferences preferences) {
        if (preferences == null) {
            return DEFAULT_BLUR_STRENGTH;
        }
        Object raw = preferences.getAll().get(PREF_KEY_BLUR_RADIUS_PX);
        int value;
        try {
            value = raw instanceof Number number
                    ? number.intValue() : Integer.parseInt(String.valueOf(raw));
        } catch (Throwable ignored) {
            return DEFAULT_BLUR_STRENGTH;
        }
        return sanitizeBlurStrength(value);
    }

    public static String readTransparencyMode(SharedPreferences preferences) {
        if (preferences == null) {
            return TRANSPARENCY_MODE_THEME;
        }
        String value = preferences.getString(PREF_KEY_TRANSPARENCY_MODE,
                TRANSPARENCY_MODE_THEME);
        return TRANSPARENCY_MODE_CUSTOM.equals(value)
                ? TRANSPARENCY_MODE_CUSTOM : TRANSPARENCY_MODE_THEME;
    }

    public static int readCustomOpacity(SharedPreferences preferences) {
        return readOpacity(preferences, PREF_KEY_CUSTOM_OPACITY);
    }

    public static String readKeyTransparencyMode(SharedPreferences preferences) {
        Object value = preferences == null ? null : preferences.getAll().get(PREF_KEY_KEY_TRANSPARENCY_MODE);
        return TRANSPARENCY_MODE_CUSTOM.equals(value) ? TRANSPARENCY_MODE_CUSTOM : TRANSPARENCY_MODE_THEME;
    }

    public static int readKeyCustomOpacity(SharedPreferences preferences) {
        return readOpacity(preferences, PREF_KEY_KEY_CUSTOM_OPACITY,
                DEFAULT_KEY_CUSTOM_OPACITY);
    }

    public static int readBlurLift(SharedPreferences preferences) {
        if (preferences == null) {
            return DEFAULT_BLUR_LIFT;
        }
        Object raw = preferences.getAll().get(PREF_KEY_BLUR_LIFT);
        try {
            int value = raw instanceof Number number
                    ? number.intValue() : Integer.parseInt(String.valueOf(raw));
            return sanitizeBlurLift(value);
        } catch (Throwable ignored) {
            return DEFAULT_BLUR_LIFT;
        }
    }

    public static boolean readZonedFrost(SharedPreferences preferences) {
        Object value = preferences == null ? null : preferences.getAll().get(PREF_KEY_ZONED_FROST);
        if (value instanceof Boolean enabled) return enabled;
        if (value instanceof String text) {
            if ("true".equalsIgnoreCase(text)) return true;
            if ("false".equalsIgnoreCase(text)) return false;
        }
        return DEFAULT_ZONED_FROST;
    }

    public static String readFrostStyle(SharedPreferences preferences) {
        Object value = preferences == null ? null
                : preferences.getAll().get(PREF_KEY_FROST_STYLE);
        return FROST_STYLE_TOOLBAR.equals(value)
                ? FROST_STYLE_TOOLBAR : FROST_STYLE_ASD;
    }

    public static boolean readVoiceStripFrameless(SharedPreferences preferences) {
        Object value = preferences == null ? null
                : preferences.getAll().get(PREF_KEY_VOICE_STRIP_FRAMELESS);
        if (value instanceof Boolean enabled) return enabled;
        if (value instanceof String text) {
            if ("true".equalsIgnoreCase(text)) return true;
            if ("false".equalsIgnoreCase(text)) return false;
        }
        return DEFAULT_VOICE_STRIP_FRAMELESS;
    }

    public static boolean readSeamlessNavBarEnabled(SharedPreferences preferences) {
        Object value = preferences == null ? null : preferences.getAll().get(PREF_KEY_SEAMLESS_NAV_BAR_ENABLED);
        if (value instanceof Boolean enabled) return enabled;
        if (value instanceof String text) {
            if ("true".equalsIgnoreCase(text)) return true;
            if ("false".equalsIgnoreCase(text)) return false;
        }
        return DEFAULT_SEAMLESS_NAV_BAR_ENABLED;
    }

    private static int readOpacity(SharedPreferences preferences, String key) {
        return readOpacity(preferences, key, DEFAULT_CUSTOM_OPACITY);
    }

    private static int readOpacity(SharedPreferences preferences, String key,
            int defaultOpacity) {
        if (preferences == null) {
            return defaultOpacity;
        }
        Object raw = preferences.getAll().get(key);
        try {
            int value = raw instanceof Number number
                    ? number.intValue() : Integer.parseInt(String.valueOf(raw));
            return sanitizeOpacity(value);
        } catch (Throwable ignored) {
            return defaultOpacity;
        }
    }

    public static int sanitizeOpacity(int value) {
        return Math.max(0, Math.min(100, value));
    }

    public static int sanitizeBlurLift(int value) {
        return Math.max(MIN_BLUR_LIFT, Math.min(MAX_BLUR_LIFT, value));
    }

    public static int sanitizeBlurStrength(int value) {
        return Math.max(MIN_BLUR_STRENGTH, Math.min(MAX_BLUR_STRENGTH, value));
    }

    public static int blurStrengthToRadiusPx(int value) {
        int strength = sanitizeBlurStrength(value);
        float span = MAX_BLUR_RADIUS_PX - MIN_BLUR_RADIUS_PX;
        float strengthSpan = MAX_BLUR_STRENGTH - MIN_BLUR_STRENGTH;
        return Math.round(MIN_BLUR_RADIUS_PX
                + (strength - MIN_BLUR_STRENGTH) * (span / strengthSpan));
    }

    public static void ensureDefaults(SharedPreferences preferences) {
        if (preferences != null && !preferences.contains(PREF_KEY_ENABLED)) {
            preferences.edit()
                    .putBoolean(PREF_KEY_ENABLED, DEFAULT_ENABLED)
                    .putString(PREF_KEY_BLUR_RADIUS_PX,
                            Integer.toString(DEFAULT_BLUR_STRENGTH))
                    .putString(PREF_KEY_TRANSPARENCY_MODE, TRANSPARENCY_MODE_THEME)
                    .putInt(PREF_KEY_CUSTOM_OPACITY, DEFAULT_CUSTOM_OPACITY)
                    .apply();
        } else if (preferences != null && !preferences.contains(PREF_KEY_BLUR_RADIUS_PX)) {
            preferences.edit().putString(PREF_KEY_BLUR_RADIUS_PX,
                    Integer.toString(DEFAULT_BLUR_STRENGTH)).apply();
        }
        if (preferences != null && !preferences.contains(PREF_KEY_TRANSPARENCY_MODE)) {
            preferences.edit().putString(PREF_KEY_TRANSPARENCY_MODE,
                    TRANSPARENCY_MODE_THEME).apply();
        }
        if (preferences != null && !preferences.contains(PREF_KEY_CUSTOM_OPACITY)) {
            preferences.edit().putInt(PREF_KEY_CUSTOM_OPACITY,
                    DEFAULT_CUSTOM_OPACITY).apply();
        }
        if (preferences != null && !preferences.contains(PREF_KEY_KEY_TRANSPARENCY_MODE)) {
            preferences.edit().putString(PREF_KEY_KEY_TRANSPARENCY_MODE,
                    TRANSPARENCY_MODE_THEME).apply();
        }
        if (preferences != null && !preferences.contains(PREF_KEY_KEY_CUSTOM_OPACITY)) {
            preferences.edit().putInt(PREF_KEY_KEY_CUSTOM_OPACITY,
                    DEFAULT_KEY_CUSTOM_OPACITY).apply();
        }
        if (preferences != null && !preferences.contains(PREF_KEY_BLUR_LIFT)) {
            preferences.edit().putInt(PREF_KEY_BLUR_LIFT,
                    DEFAULT_BLUR_LIFT).apply();
        }
        if (preferences != null && !preferences.contains(PREF_KEY_ZONED_FROST)) {
            preferences.edit().putBoolean(PREF_KEY_ZONED_FROST,
                    DEFAULT_ZONED_FROST).apply();
        }
        if (preferences != null && !preferences.contains(PREF_KEY_FROST_STYLE)) {
            preferences.edit().putString(PREF_KEY_FROST_STYLE,
                    DEFAULT_FROST_STYLE).apply();
        }
        if (preferences != null
                && !preferences.contains(PREF_KEY_VOICE_STRIP_FRAMELESS)) {
            preferences.edit().putBoolean(PREF_KEY_VOICE_STRIP_FRAMELESS,
                    DEFAULT_VOICE_STRIP_FRAMELESS).apply();
        }
    }

    public static boolean writeEnabled(Context context, boolean enabled) {
        if (context == null) {
            return false;
        }
        boolean committed = editor(context).putBoolean(PREF_KEY_ENABLED, enabled).commit();
        if (committed) {

        }
        return committed;
    }

    public static boolean writeBlurStrength(Context context, int strength) {
        if (context == null) {
            return false;
        }
        boolean committed = editor(context).putString(PREF_KEY_BLUR_RADIUS_PX,
                        Integer.toString(sanitizeBlurStrength(strength))).commit();
        if (committed) {

        }
        return committed;
    }

    public static boolean writeTransparencyMode(Context context, String mode) {
        return writeMode(context, PREF_KEY_TRANSPARENCY_MODE, mode);
    }

    public static boolean writeKeyTransparencyMode(Context context, String mode) {
        return writeMode(context, PREF_KEY_KEY_TRANSPARENCY_MODE, mode);
    }

    private static boolean writeMode(Context context, String key, String mode) {
        if (context == null) {
            return false;
        }
        String value = TRANSPARENCY_MODE_CUSTOM.equals(mode)
                ? TRANSPARENCY_MODE_CUSTOM : TRANSPARENCY_MODE_THEME;
        return editor(context)
                .putString(key, value).commit();
    }

    public static boolean writeCustomOpacity(Context context, int opacity) {
        return writeOpacity(context, PREF_KEY_CUSTOM_OPACITY, opacity);
    }

    public static boolean writeKeyCustomOpacity(Context context, int opacity) {
        return writeOpacity(context, PREF_KEY_KEY_CUSTOM_OPACITY, opacity);
    }

    private static boolean writeOpacity(Context context, String key, int opacity) {
        if (context == null) {
            return false;
        }
        SharedPreferences.Editor editor = editor(context)
                .putInt(key, sanitizeOpacity(opacity));
        if (PREF_KEY_CUSTOM_OPACITY.equals(key)) {
            editor.putString(PREF_KEY_HEADER_ALPHA, Integer.toString(alphaByte(opacity)))
                    .putString(PREF_KEY_BODY_ALPHA, Integer.toString(alphaByte(opacity)))
                    .putString(PREF_KEY_KEYTOP_ALPHA, Integer.toString(alphaByte(opacity)));
        }
        return editor.commit();
    }

    public static boolean writeBlurLift(Context context, int lift) {
        if (context == null) {
            return false;
        }
        return editor(context)
                .putInt(PREF_KEY_BLUR_LIFT, sanitizeBlurLift(lift)).commit();
    }

    public static boolean writeZonedFrost(Context context, boolean enabled) {
        if (context == null) {
            return false;
        }
        return editor(context)
                .putBoolean(PREF_KEY_ZONED_FROST, enabled).commit();
    }

    public static boolean writeFrostStyle(Context context, String style) {
        if (context == null) {
            return false;
        }
        return editor(context)
                .putString(PREF_KEY_FROST_STYLE,
                        FROST_STYLE_TOOLBAR.equals(style)
                                ? FROST_STYLE_TOOLBAR : FROST_STYLE_ASD)
                .commit();
    }

    public static boolean writeVoiceStripFrameless(Context context, boolean enabled) {
        if (context == null) {
            return false;
        }
        return editor(context)
                .putBoolean(PREF_KEY_VOICE_STRIP_FRAMELESS, enabled).commit();
    }

    public static boolean writeSeamlessNavBarEnabled(Context context, boolean enabled) {
        if (context == null) {
            return false;
        }
        return editor(context)
                .putBoolean(PREF_KEY_SEAMLESS_NAV_BAR_ENABLED, enabled).commit();
    }

    /** The settings page's single write path; runtime reads use the guarded runtime store. */
    private static SharedPreferences.Editor editor(Context context) {
        return GboardPatchesSettings.preferences(context).edit();
    }

    private static int alphaByte(int opacity) {
        return Math.round((100 - sanitizeOpacity(opacity)) * 255f / 100f);
    }
}
