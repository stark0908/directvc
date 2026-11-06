package com.directvc

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UiVerificationTest {

    @Test
    fun testNoExcludedDependencies() {
        val buildGradle = listOf(
            File("build.gradle"),
            File("../build.gradle"),
            File("build.gradle.kts")
        ).firstOrNull { it.exists() }

        val appBuildGradle = listOf(
            File("app/build.gradle"),
            File("build.gradle")
        ).firstOrNull { it.exists() }

        val content = (buildGradle?.readText() ?: "") + (appBuildGradle?.readText() ?: "")

        assertFalse("Compose must not be used", content.contains("androidx.compose"))
        assertFalse("Material 3 must not be used", content.contains("material3"))
        assertFalse("zxing must not be used", content.contains("zxing"))
        assertFalse("material-icons-extended must not be used", content.contains("material-icons-extended"))
    }

    @Test
    fun testManifestHardeningAndNoCallAcceptance() {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml")
        ).firstOrNull { it.exists() }

        assertTrue("Manifest must exist", manifestFile != null && manifestFile.exists())
        val manifest = manifestFile!!.readText()

        // Hardening checks
        assertTrue(manifest.contains("android:allowBackup=\"false\""))
        assertTrue(manifest.contains("android:usesCleartextTraffic=\"false\""))
        assertTrue(manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))

        // Strictly out-of-scope items check (Section 1.2)
        assertFalse("No push notification/telemetry receivers", manifest.contains("com.google.firebase"))
        assertFalse("No boot receiver", manifest.contains("RECEIVE_BOOT_COMPLETED"))
        assertFalse("No ringtone or telecom incoming call ringing", manifest.contains("ACTION_INCOMING_CALL"))
    }
}
