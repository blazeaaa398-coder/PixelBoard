package com.akshaykadam.pixelboard.patches.gboard.features.roundedkeyboard

import com.akshaykadam.pixelboard.patches.shared.resourcePatch
import com.akshaykadam.pixelboard.patches.gboard.shared.applyFeatureMarker
import com.akshaykadam.pixelboard.patches.shared.Constants.COMPATIBILITY_GBOARD_1883

internal val gboardRoundedKeyboardFeatureMarkerPatch = resourcePatch(
    description = "Mark the Rounded Keyboard Panel feature as patched into the target APK.",
) {
    compatibleWith(COMPATIBILITY_GBOARD_1883)

    finalize {
        applyFeatureMarker(ROUNDED_KEYBOARD_FEATURE_MARKER)
    }
}

internal const val ROUNDED_KEYBOARD_FEATURE_MARKER =
    "com.akshaykadam.pixelboard.feature.rounded_keyboard_panel"
