package com.sadabmunshi.trio.auth

import android.content.Context
import android.content.SharedPreferences
import com.sadabmunshi.trio.util.EncryptedPrefsFactory
import io.github.jan.supabase.auth.CodeVerifierCache
import io.github.jan.supabase.auth.SessionManager
import io.github.jan.supabase.auth.user.UserSession
import kotlinx.serialization.decodeFromString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Encrypted persistence for Supabase sessions and PKCE verifiers.
 *
 * Both values are bearer credentials. This class deliberately uses the
 * fail-closed EncryptedPrefsFactory entry point, not its legacy plaintext
 * fallback, and checks synchronous writes before reporting success to Supabase.
 */
class EncryptedAuthStorage internal constructor(
    private val preferences: SharedPreferences,
) : SessionManager, CodeVerifierCache {

    constructor(context: Context) : this(
        EncryptedPrefsFactory.secureCreate(context.applicationContext, PREFS_FILE),
    )

    override suspend fun saveSession(session: UserSession) = withContext(Dispatchers.IO) {
        val encoded = json.encodeToString(UserSession.serializer(), session)
        check(preferences.edit().putString(SESSION_KEY, encoded).commit()) {
            "Could not persist the encrypted Supabase session"
        }
    }

    override suspend fun loadSession(): UserSession? = withContext(Dispatchers.IO) {
        val encoded = preferences.getString(SESSION_KEY, null) ?: return@withContext null
        try {
            json.decodeFromString(UserSession.serializer(), encoded)
        } catch (_: Exception) {
            // A malformed credential must never be imported as an authenticated
            // session. Remove only this invalid value so the SDK can finish
            // startup as signed out instead of crashing its autoload coroutine.
            check(preferences.edit().remove(SESSION_KEY).commit()) {
                "Could not clear the invalid encrypted Supabase session"
            }
            null
        }
    }

    override suspend fun deleteSession() = withContext(Dispatchers.IO) {
        check(preferences.edit().remove(SESSION_KEY).commit()) {
            "Could not remove the encrypted Supabase session"
        }
    }

    override suspend fun saveCodeVerifier(codeVerifier: String) = withContext(Dispatchers.IO) {
        check(preferences.edit().putString(CODE_VERIFIER_KEY, codeVerifier).commit()) {
            "Could not persist the encrypted Supabase PKCE verifier"
        }
    }

    override suspend fun loadCodeVerifier(): String? = withContext(Dispatchers.IO) {
        preferences.getString(CODE_VERIFIER_KEY, null)
    }

    override suspend fun deleteCodeVerifier() = withContext(Dispatchers.IO) {
        check(preferences.edit().remove(CODE_VERIFIER_KEY).commit()) {
            "Could not remove the encrypted Supabase PKCE verifier"
        }
    }

    private companion object {
        const val PREFS_FILE = "supabase_auth_secrets"
        const val SESSION_KEY = "auth_session"
        const val CODE_VERIFIER_KEY = "pkce_code_verifier"

        val json = Json { ignoreUnknownKeys = true }
    }
}
