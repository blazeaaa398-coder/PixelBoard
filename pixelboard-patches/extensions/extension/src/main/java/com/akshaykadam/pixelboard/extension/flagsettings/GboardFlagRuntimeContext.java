package com.akshaykadam.pixelboard.extension.flagsettings;

import android.content.Context;
import android.content.SharedPreferences;

import com.akshaykadam.pixelboard.extension.settings.GboardPatchesSettings;

/**
 * Runtime settings lookup for hooks without a Context argument.
 * Local only: resolves the running application context and reads this app's
 * private preferences. No network, no identifiers, no clipboard.
 */
public final class GboardFlagRuntimeContext {
    private GboardFlagRuntimeContext() {
    }

    public static SharedPreferences preferencesOrNull() {
        return preferencesOrNull(resolveContext());
    }

    public static SharedPreferences preferencesOrNull(Context context) {
        return GboardPatchesSettings.preferencesOrNull(context);
    }

    public static boolean isUserUnlocked(Context context) {
        return GboardPatchesSettings.isUserUnlocked(context);
    }

    public static Context resolveContext() {
        return GboardPatchesSettings.resolveApplicationContext();
    }
}
