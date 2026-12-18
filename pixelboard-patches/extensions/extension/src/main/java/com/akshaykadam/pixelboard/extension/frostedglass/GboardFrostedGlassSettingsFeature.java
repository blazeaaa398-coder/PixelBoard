package com.akshaykadam.pixelboard.extension.frostedglass;

import android.os.Build;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.util.Collections;

import com.akshaykadam.pixelboard.extension.R;
import com.akshaykadam.pixelboard.extension.frostedglass.GboardFrostedGlassSettings;
import com.akshaykadam.pixelboard.extension.settings.GboardPatchesSettingsContract;
import com.akshaykadam.pixelboard.extension.settings.GboardPatchesSettings;
import com.akshaykadam.pixelboard.extension.settings.GboardPatchesFeatureAvailability;
import com.akshaykadam.pixelboard.extension.settings.GboardSettingsText;

/** Settings entry for the Android 12+ live Window blur PoC. */
public final class GboardFrostedGlassSettingsFeature
        implements GboardPatchesSettingsContract.Feature {
    private static final String TAG = "GboardPatches";
    private final String entryTitle;
    private final String entrySummary;
    private final String headerBadge;
    private final String errorTitle;
    private final String errorSummary;
    private final String sectionTitle;
    private final String enabledTitle;
    private final String enabledSummary;
    private final String transparencyHelpTitle;
    private final String transparencyHelpSummary;
    private final String radiusTitle;
    private final String radiusSummary;
    private final String zonedFrostTitle;
    private final String zonedFrostSummary;
    private final String frostStyleTitle;
    private final String frostStyleSummary;
    private final String frostStyleAsd;
    private final String frostStyleToolbar;
    private final String frostedKeysTitle;
    private final String frostedKeysSummary;
    private final String transparencyTitle;
    private final String transparencySummary;
    private final String transparencyTheme;
    private final String transparencyCustom;
    private final String opacityTitle;
    private final String opacitySummary;
    private final String keyTransparencyTitle;
    private final String keyTransparencySummary;
    private final String keyOpacityTitle;
    private final String keyOpacitySummary;
    private final String seamlessTitle;
    private final String seamlessSummary;
    private final String previewTitle;
    private final String previewSummary;

    public GboardFrostedGlassSettingsFeature(Context context) {
        entryTitle = text(context, R.string.gboard_patches_frosted_glass_title);
        entrySummary = text(context, R.string.gboard_patches_frosted_glass_summary);
        headerBadge = text(context, R.string.gboard_patches_header_badge);
        errorTitle = text(context, R.string.gboard_patches_frosted_glass_error_title);
        errorSummary = text(context, R.string.gboard_patches_frosted_glass_error_summary);
        sectionTitle = text(context, R.string.gboard_patches_frosted_glass_section);
        enabledTitle = text(context, R.string.gboard_patches_frosted_glass_enabled_title);
        enabledSummary = text(context, R.string.gboard_patches_frosted_glass_enabled_summary);
        transparencyHelpTitle = text(context, R.string.gboard_patches_frosted_glass_transparency_help_title);
        transparencyHelpSummary = text(context, R.string.gboard_patches_frosted_glass_transparency_help_summary);
        radiusTitle = text(context, R.string.gboard_patches_frosted_glass_radius_title);
        radiusSummary = text(context, R.string.gboard_patches_frosted_glass_radius_summary);
        zonedFrostTitle = text(context, R.string.gboard_patches_frosted_glass_zoned_frost_title);
        zonedFrostSummary = text(context, R.string.gboard_patches_frosted_glass_zoned_frost_summary);
        frostStyleTitle = text(context, R.string.gboard_patches_frosted_glass_frost_style_title);
        frostStyleSummary = text(context, R.string.gboard_patches_frosted_glass_frost_style_summary);
        frostStyleAsd = text(context, R.string.gboard_patches_frosted_glass_frost_style_asd);
        frostStyleToolbar = text(context, R.string.gboard_patches_frosted_glass_frost_style_toolbar);
        frostedKeysTitle = text(context, R.string.gboard_patches_frosted_glass_frosted_keys_title);
        frostedKeysSummary = text(context, R.string.gboard_patches_frosted_glass_frosted_keys_summary);
        transparencyTitle = text(context, R.string.gboard_patches_frosted_glass_transparency_title);
        transparencySummary = text(context, R.string.gboard_patches_frosted_glass_transparency_summary);
        transparencyTheme = text(context, R.string.gboard_patches_frosted_glass_transparency_theme);
        transparencyCustom = text(context, R.string.gboard_patches_frosted_glass_transparency_custom);
        opacityTitle = text(context, R.string.gboard_patches_frosted_glass_opacity_title);
        opacitySummary = text(context, R.string.gboard_patches_frosted_glass_opacity_summary);
        keyTransparencyTitle = text(context, R.string.gboard_patches_frosted_glass_key_transparency_title);
        keyTransparencySummary = text(context, R.string.gboard_patches_frosted_glass_key_transparency_summary);
        keyOpacityTitle = text(context, R.string.gboard_patches_frosted_glass_key_opacity_title);
        keyOpacitySummary = text(context, R.string.gboard_patches_frosted_glass_key_opacity_summary);
        seamlessTitle = text(context, R.string.gboard_patches_frosted_glass_seamless_nav_bar_title);
        seamlessSummary = text(context, R.string.gboard_patches_frosted_glass_seamless_nav_bar_summary);
        previewTitle = text(context,
                R.string.gboard_patches_frosted_glass_preview_title);
        previewSummary = text(context,
                R.string.gboard_patches_frosted_glass_preview_summary);
    }

    private static String text(Context context, int resourceId) {
        return GboardSettingsText.get(context, resourceId);
    }

    @Override
    public String getEntryTitle() {
        return entryTitle;
    }

    @Override
    public String getEntrySummary() {
        return entrySummary;
    }

    @Override
    public boolean isAvailable(Context context) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && GboardPatchesFeatureAvailability.hasFeature(
                context, GboardPatchesFeatureAvailability.FEATURE_FROSTED_GLASS);
    }

    @Override
    public GboardPatchesSettingsContract.Screen buildScreen(
            GboardPatchesSettingsContract.FeatureHost host) {
        try {
            if (host == null || host.getContext() == null) {
                return errorScreen();
            }
            Context context = host.getContext();
            SharedPreferences preferences = GboardPatchesSettings.preferences(context);
            GboardFrostedGlassSettings.ensureDefaults(preferences);
            boolean enabled = GboardFrostedGlassSettings.readEnabled(preferences);
            int strength = GboardFrostedGlassSettings.readBlurStrength(preferences);
            String transparencyMode = GboardFrostedGlassSettings.readTransparencyMode(preferences);
            int opacity = GboardFrostedGlassSettings.readCustomOpacity(preferences);
            java.util.List<GboardPatchesSettingsContract.Row> rows =
                    new java.util.ArrayList<>();
            rows.add(new GboardPatchesSettingsContract.ToggleRow(
                    enabledTitle, enabledSummary, true, enabled, value -> {
                        if (!GboardFrostedGlassSettings.writeEnabled(context, value)) {
                            Log.w(TAG, "Failed to persist frosted glass state");
                        }
                        GboardPatchesSettingsContract.refresh(host);
                        requestRestart(host);
                    }));
            rows.add(new GboardPatchesSettingsContract.InfoRow(
                    transparencyHelpTitle, transparencyHelpSummary, true));
            // BOS 1.5.27: live miniature preview. The settings screen is
            // full-screen and hides the real keyboard, so the sliders
            // below update this preview while dragging.
            java.util.concurrent.atomic.AtomicReference<GboardFrostedGlassPreviewView>
                    previewRef = new java.util.concurrent.atomic.AtomicReference<>();
            int previewTransparency = GboardFrostedGlassSettings
                    .TRANSPARENCY_MODE_CUSTOM.equals(transparencyMode) ? opacity : -1;
            int previewKeyTransparency = GboardFrostedGlassSettings
                    .TRANSPARENCY_MODE_CUSTOM.equals(
                            GboardFrostedGlassSettings.readKeyTransparencyMode(preferences))
                    ? GboardFrostedGlassSettings.readKeyCustomOpacity(preferences) : -1;
            boolean previewZoned = GboardFrostedGlassSettings.readZonedFrost(preferences);
            boolean previewFrostedKeys = GboardFrostedGlassSettings.readFrostedKeys(preferences);
            String frostStyle = GboardFrostedGlassSettings.readFrostStyle(preferences);
            int previewFrostStyle = GboardFrostedGlassSettings.FROST_STYLE_TOOLBAR
                    .equals(frostStyle) ? 1 : 0;
            rows.add(new GboardPatchesSettingsContract.CustomViewRow(
                    previewTitle, previewSummary, enabled, previewContext -> {
                        GboardFrostedGlassPreviewView preview =
                                new GboardFrostedGlassPreviewView(previewContext);
                        preview.setBlurStrength(strength);
                        preview.setZonedFrost(previewZoned);
                        preview.setFrostStyle(previewFrostStyle);
                        preview.setTransparency(previewTransparency);
                        preview.setKeyTransparency(previewKeyTransparency);
                        preview.setFrostedKeys(previewFrostedKeys);
                        previewRef.set(preview);
                        return preview;
                    }));
            // BOS 1.5.25: percentages are sliders now, not typed numbers.
            // The label follows the thumb live; the value is saved on
            // release and the keyboard picks it up when it next opens
            // (blur strength keeps its existing restart request).
            rows.add(new GboardPatchesSettingsContract.SliderRow(
                    radiusTitle, radiusSummary, enabled, 0, 100, strength, "%", value -> {
                        if (!GboardFrostedGlassSettings.writeBlurStrength(context, value)) {
                            Log.w(TAG, "Failed to persist frosted glass radius");
                        }
                        GboardPatchesSettingsContract.refresh(host);
                        requestRestart(host);
                    }, value -> {
                        GboardFrostedGlassPreviewView preview = previewRef.get();
                        if (preview != null) preview.setBlurStrength(value);
                    }));
            // BOS 1.5.30: one toggle - zoned frost vs previous look.
            rows.add(new GboardPatchesSettingsContract.ToggleRow(
                    zonedFrostTitle, zonedFrostSummary, enabled, previewZoned, value -> {
                        if (!GboardFrostedGlassSettings.writeZonedFrost(context, value)) {
                            Log.w(TAG, "Failed to persist zoned frost state");
                        }
                        GboardFrostedGlassPreviewView preview = previewRef.get();
                        if (preview != null) preview.setZonedFrost(value);
                        GboardPatchesSettingsContract.refresh(host);
                    }));
            // BOS 1.5.44: two Raised-frost styles to compare.
            rows.add(new GboardPatchesSettingsContract.SelectorRow(
                    frostStyleTitle, frostStyleSummary,
                    previewFrostStyle == 1 ? frostStyleToolbar : frostStyleAsd,
                    enabled, () -> GboardPatchesSettingsContract.showChoiceDialog(
                            host, frostStyleTitle,
                            new String[]{frostStyleAsd, frostStyleToolbar},
                            new String[]{GboardFrostedGlassSettings.FROST_STYLE_ASD,
                                    GboardFrostedGlassSettings.FROST_STYLE_TOOLBAR},
                            frostStyle, "", () -> { }, value -> {
                                if (!GboardFrostedGlassSettings.writeFrostStyle(context, value)) {
                                    Log.w(TAG, "Failed to persist frost style");
                                }
                                GboardFrostedGlassPreviewView preview = previewRef.get();
                                if (preview != null) {
                                    preview.setFrostStyle(
                                            GboardFrostedGlassSettings.FROST_STYLE_TOOLBAR
                                                    .equals(value) ? 1 : 0);
                                }
                                GboardPatchesSettingsContract.refresh(host);
                            })));
            // BOS 1.5.46: frosted keycaps toggle.
            rows.add(new GboardPatchesSettingsContract.ToggleRow(
                    frostedKeysTitle, frostedKeysSummary, enabled, previewFrostedKeys, value -> {
                        if (!GboardFrostedGlassSettings.writeFrostedKeys(context, value)) {
                            Log.w(TAG, "Failed to persist frosted keys state");
                        }
                        GboardPatchesSettingsContract.refresh(host);
                    }));
            addTransparencyRows(rows, host, context, enabled, false, transparencyMode,
                    opacity, previewRef);
            addTransparencyRows(rows, host, context, enabled, true,
                    GboardFrostedGlassSettings.readKeyTransparencyMode(preferences),
                    GboardFrostedGlassSettings.readKeyCustomOpacity(preferences),
                    previewRef);
            rows.add(new GboardPatchesSettingsContract.ToggleRow(
                    seamlessTitle, seamlessSummary, enabled,
                    GboardFrostedGlassSettings.readSeamlessNavBarEnabled(preferences), value -> {
                        if (!GboardFrostedGlassSettings.writeSeamlessNavBarEnabled(context, value)) {
                            Log.w(TAG, "Failed to persist seamless navigation bar state");
                        }
                        GboardPatchesSettingsContract.refresh(host);
                        requestRestart(host);
                    }));
            return new GboardPatchesSettingsContract.Screen(
                    entryTitle,
                    headerBadge,
                    entryTitle,
                    "",
                    Collections.emptyList(),
                    java.util.Collections.singletonList(
                            new GboardPatchesSettingsContract.Section(sectionTitle, rows)),
                    GboardPatchesSettingsContract.RefreshPolicy.none(),
                    GboardPatchesSettingsContract.PanelStyle.FLAT);
        } catch (Throwable throwable) {
            Log.w(TAG, "Failed to render frosted glass settings", throwable);
            return errorScreen();
        }
    }

    private void addTransparencyRows(java.util.List<GboardPatchesSettingsContract.Row> rows,
            GboardPatchesSettingsContract.FeatureHost host, Context context, boolean enabled,
            boolean keys, String mode, int opacity,
            java.util.concurrent.atomic.AtomicReference<GboardFrostedGlassPreviewView>
                    previewRef) {
        String title = keys ? keyTransparencyTitle : transparencyTitle;
        String customTitle = keys ? keyOpacityTitle : opacityTitle;
        rows.add(new GboardPatchesSettingsContract.SelectorRow(
                title, keys ? keyTransparencySummary : transparencySummary,
                GboardFrostedGlassSettings.TRANSPARENCY_MODE_CUSTOM.equals(mode)
                        ? transparencyCustom : transparencyTheme,
                enabled, () -> GboardPatchesSettingsContract.showChoiceDialog(host, title,
                        new String[]{transparencyTheme, transparencyCustom},
                        new String[]{GboardFrostedGlassSettings.TRANSPARENCY_MODE_THEME,
                                GboardFrostedGlassSettings.TRANSPARENCY_MODE_CUSTOM},
                        mode, "", () -> { }, value -> {
                            if (keys) GboardFrostedGlassSettings.writeKeyTransparencyMode(context, value);
                            else GboardFrostedGlassSettings.writeTransparencyMode(context, value);
                            GboardPatchesSettingsContract.refresh(host);
                        })));
        if (GboardFrostedGlassSettings.TRANSPARENCY_MODE_CUSTOM.equals(mode)) {
            rows.add(new GboardPatchesSettingsContract.SliderRow(
                    customTitle, keys ? keyOpacitySummary : opacitySummary, enabled,
                    0, 100, opacity, "%", value -> {
                        if (keys) GboardFrostedGlassSettings.writeKeyCustomOpacity(context, value);
                        else GboardFrostedGlassSettings.writeCustomOpacity(context, value);
                        GboardPatchesSettingsContract.refresh(host);
                    }, value -> {
                        GboardFrostedGlassPreviewView preview = previewRef.get();
                        if (preview == null) return;
                        if (keys) preview.setKeyTransparency(value);
                        else preview.setTransparency(value);
                    }));
        }
    }

    private GboardPatchesSettingsContract.Screen errorScreen() {
        return new GboardPatchesSettingsContract.Screen(
                entryTitle,
                headerBadge,
                entryTitle,
                "",
                Collections.singletonList(new GboardPatchesSettingsContract.StatusBlock(
                        errorTitle,
                        errorSummary,
                        GboardPatchesSettingsContract.StatusTone.WARNING)),
                Collections.emptyList());
    }

    private static void requestRestart(GboardPatchesSettingsContract.FeatureHost host) {
        if (host instanceof GboardPatchesSettingsContract.Host) {
            try {
                ((GboardPatchesSettingsContract.Host) host).requestTargetRestart();
            } catch (Throwable ignored) {
                // The next keyboard lifecycle still picks up the persisted value.
            }
        }
    }
}
