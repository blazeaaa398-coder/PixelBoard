package com.akshaykadam.pixelboard.patches.gboard.shared

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression guard (BOS, 2026-12-24): PixelBoard must not appear in the
 * Android "Open with" chooser for APK files or any other files.
 *
 * The custom-themes activity previously declared an external VIEW filter
 * with scheme=content and a wildcard mime type (its pathPattern was
 * ignored by Android because no android:host was declared), so the
 * keyboard matched every file. An upstream merge must not silently
 * reintroduce generic file VIEW handling: no package-archive mime, no
 * wildcard mime, and the
 * custom-themes activity stays exported=false with VIEW filters removed.
 * In-app theme import uses the ACTION_OPEN_DOCUMENT picker instead.
 */
class GboardCustomThemesNoFileViewFilterSourceTest {
    @Test
    fun `settings patch declares no generic file VIEW handler`() {
        val source = Files.readString(
            repositoryRoot().resolve(
                "patches/src/main/kotlin/com/akshaykadam/pixelboard/patches/gboard/" +
                    "shared/GboardPatchesSettingsPatch.kt",
            ),
            StandardCharsets.UTF_8,
        )

        assertFalse(source.contains("application/vnd.android.package-archive"))
        assertFalse(source.contains("\"mimeType\", \"*/*\""))
        assertFalse(source.contains("setAndroidAttribute(\"mimeType\""))
        assertTrue(
            source.contains(
                "customThemesActivity.setAndroidAttribute(\"exported\", \"false\")",
            ),
        )
        assertTrue(source.contains("customThemesActivity.removeChild(filter)"))
    }

    private fun repositoryRoot(): Path {
        val workingDirectory = Path.of("").toAbsolutePath().normalize()
        return generateSequence(workingDirectory) { it.parent }
            .firstOrNull { Files.isRegularFile(it.resolve("settings.gradle.kts")) }
            ?: error("Could not locate repository root from $workingDirectory")
    }
}
