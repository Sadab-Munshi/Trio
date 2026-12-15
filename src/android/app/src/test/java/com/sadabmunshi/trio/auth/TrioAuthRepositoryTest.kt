package com.sadabmunshi.trio.auth

import android.net.Uri
import com.sadabmunshi.trio.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TrioAuthRepositoryTest {

    @Test
    fun `only the exact Trio OAuth callback is claimed`() {
        assertTrue(TrioAuthRepository.isCallbackUri(Uri.parse("trio://oauth/callback?code=abc")))
        assertFalse(TrioAuthRepository.isCallbackUri(Uri.parse("trio://oauth/other?code=abc")))
        val unrelatedUri = Uri.Builder().scheme("minis").authority("session").appendPath("123").build()
        assertFalse(TrioAuthRepository.isCallbackUri(unrelatedUri))
        assertFalse(TrioAuthRepository.isCallbackUri(Uri.parse("trio://other/callback?code=abc")))
    }

    @Test
    fun `email and six digit OTP inputs are validated before auth requests`() {
        assertEquals("user@example.com", TrioAuthRepository.requireEmail("  user@example.com  "))
        assertTrue(TrioAuthRepository.isSixDigitCode("004219"))
        assertFalse(TrioAuthRepository.isSixDigitCode("04219"))
        assertFalse(TrioAuthRepository.isSixDigitCode("00421x"))
        assertFalse(TrioAuthRepository.isSixDigitCode("１２３４５６"))
        assertEquals("Trio User", TrioAuthRepository.normalizeDisplayName(" Trio User "))
        assertFalse(runCatching { TrioAuthRepository.normalizeDisplayName(" ") }.isSuccess)
        assertFalse(runCatching { TrioAuthRepository.normalizeDisplayName("x".repeat(61)) }.isSuccess)
    }

    @Test
    fun `resend UI keeps the 30 second cooldown and explains server throttling`() {
        val screen = ProductionSources.read("ui/auth/TrioAuthGate.kt")
        val strings = ProductionSources.read("../../../../res/values/strings_trio_auth.xml")
        assertTrue(screen.contains("RESEND_COOLDOWN_MILLIS = 30_000L"))
        assertTrue(screen.contains("failure.statusCode == 429"))
        assertTrue(strings.contains("up to 60 seconds between messages"))
    }

    @Test
    fun `PKCE configuration and redirect stay aligned with manifest callback`() {
        val source = ProductionSources.read("auth/TrioAuthRepository.kt")
        val manifest = ProductionSources.read("../../../../AndroidManifest.xml")
        assertTrue(source.contains("flowType = FlowType.PKCE"))
        assertTrue(source.contains("defaultRedirectUrl = CALLBACK_URI"))
        assertTrue(source.contains("fun isConfigured(): Boolean = BuildConfig.SUPABASE_URL.isNotBlank() ||"))
        assertTrue(source.contains("const val CALLBACK_URI = \"trio://oauth/callback\""))
        assertTrue(manifest.contains("android:scheme=\"trio\""))
        assertTrue(manifest.contains("android:host=\"oauth\""))
        assertTrue(manifest.contains("android:path=\"/callback\""))
        assertTrue(manifest.contains("android:scheme=\"minis\""))
    }
}
