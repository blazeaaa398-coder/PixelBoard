package com.akshaykadam.pixelboard.extension.frostedglass;

import org.junit.Assert;
import org.junit.Test;

public final class GboardFrostedGlassSettingsTest {

    @Test
    public void blurStrengthZeroIsClearGlassAndHundredIsMaxFrost() {
        Assert.assertEquals(0, GboardFrostedGlassSettings.sanitizeBlurStrength(0));
        Assert.assertEquals(0, GboardFrostedGlassSettings.sanitizeBlurStrength(-5));
        Assert.assertEquals(100, GboardFrostedGlassSettings.sanitizeBlurStrength(140));
        Assert.assertEquals(0, GboardFrostedGlassSettings.blurStrengthToRadiusPx(0));
        Assert.assertTrue(GboardFrostedGlassSettings.blurStrengthToRadiusPx(55) > 0);
        Assert.assertEquals(GboardFrostedGlassSettings.MAX_BLUR_RADIUS_PX,
                GboardFrostedGlassSettings.blurStrengthToRadiusPx(100));
    }

    @Test
    public void blurLiftIsClampedAndDefaultsSubtle() {
        Assert.assertEquals(0, GboardFrostedGlassSettings.sanitizeBlurLift(-1));
        Assert.assertEquals(100, GboardFrostedGlassSettings.sanitizeBlurLift(101));
        Assert.assertEquals(60, GboardFrostedGlassSettings.DEFAULT_BLUR_LIFT);
        Assert.assertEquals(60, GboardFrostedGlassSettings.readBlurLift(null));
    }
}
