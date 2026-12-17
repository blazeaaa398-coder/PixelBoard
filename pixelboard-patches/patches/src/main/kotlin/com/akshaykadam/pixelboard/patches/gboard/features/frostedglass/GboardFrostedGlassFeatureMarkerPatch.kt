package com.akshaykadam.pixelboard.patches.gboard.features.frostedglass

import com.akshaykadam.pixelboard.patches.shared.resourcePatch
import com.akshaykadam.pixelboard.patches.gboard.shared.applyFeatureMarker
import com.akshaykadam.pixelboard.patches.shared.Constants.COMPATIBILITY_GBOARD_1883

internal const val FROSTED_GLASS_FEATURE_MARKER =
    "com.akshaykadam.pixelboard.feature.frosted_glass"

internal val gboardFrostedGlassFeatureMarkerPatch = resourcePatch(
    description = "Mark the Frosted Glass feature as patched into the target APK.",
) {
    compatibleWith(COMPATIBILITY_GBOARD_1883)
    finalize { applyFeatureMarker(FROSTED_GLASS_FEATURE_MARKER) }
}
