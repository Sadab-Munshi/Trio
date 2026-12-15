package com.sadabmunshi.trio.auth

import android.content.Context
import com.sadabmunshi.trio.ProductionSources
import io.github.jan.supabase.auth.user.UserSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class EncryptedAuthStorageTest {

    private val preferences by lazy {
        RuntimeEnvironment.getApplication().getSharedPreferences("auth_storage_test", Context.MODE_PRIVATE)
    }

    @Before
    fun clear() {
        preferences.edit().clear().commit()
    }

    @Test
    fun `encrypted store persists and restores session and PKCE verifier`() = runBlocking {
        val storage = EncryptedAuthStorage(preferences)
        val session = UserSession(
            accessToken = "access-token",
            refreshToken = "refresh-token",
            expiresIn = 3600,
            tokenType = "bearer",
        )

        storage.saveSession(session)
        storage.saveCodeVerifier("pkce-verifier")

        assertEquals(session, storage.loadSession())
        assertEquals("pkce-verifier", storage.loadCodeVerifier())

        storage.deleteSession()
        assertNull(storage.loadSession())
        assertEquals("the PKCE verifier is cleared independently", "pkce-verifier", storage.loadCodeVerifier())

        storage.deleteCodeVerifier()
        assertNull(storage.loadCodeVerifier())
    }

    @Test
    fun `malformed persisted session is cleared without authenticating`() = runBlocking {
        preferences.edit().putString("auth_session", "not-json").commit()

        assertNull(EncryptedAuthStorage(preferences).loadSession())
        assertFalse(preferences.contains("auth_session"))
    }

    @Test
    fun `auth credential persistence is wired to the fail closed encrypted store`() {
        val source = ProductionSources.read("auth/EncryptedAuthStorage.kt")
        assertTrue(source.contains("EncryptedPrefsFactory.secureCreate"))
        assertTrue(source.contains(".commit())"))
        assertTrue("auth data is not written through the plaintext fallback", !source.contains("safeCreate"))
    }
}
