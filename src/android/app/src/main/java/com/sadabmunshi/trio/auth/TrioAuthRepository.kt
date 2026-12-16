package com.sadabmunshi.trio.auth

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Patterns
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.sadabmunshi.trio.BuildConfig
import com.sadabmunshi.trio.connectors.ConnectorsRepository
import com.sadabmunshi.trio.logging.AppLogger
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.FlowType
import io.github.jan.supabase.auth.OtpType
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.Google
import io.github.jan.supabase.auth.providers.builtin.OTP
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.createSupabaseClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.put

/** Supabase Auth endpoints and the Android callback registered for this app. */
class TrioAuthRepository internal constructor(
    private val supabase: SupabaseClient,
) {
    private val mutableCallbackError = MutableStateFlow<String?>(null)
    val callbackError: StateFlow<String?> = mutableCallbackError.asStateFlow()
    val sessionStatus: StateFlow<SessionStatus>
        get() = supabase.auth.sessionStatus

    fun hasAuthenticatedSession(): Boolean =
        sessionStatus.value is SessionStatus.Authenticated

    /** Read the SDK's latest session bearer for each proxy request; never cache it in a provider. */
    fun currentAccessTokenOrNull(): String? =
        (sessionStatus.value as? SessionStatus.Authenticated)?.session?.accessToken

    suspend fun sendEmailCode(rawEmail: String) {
        val email = requireEmail(rawEmail)
        mutableCallbackError.value = null
        supabase.auth.signInWith(OTP, redirectUrl = CALLBACK_URI) {
            this.email = email
            createUser = true
        }
    }

    /** A resend repeats the same PKCE-backed OTP request for both new and existing users. */
    suspend fun resendEmailCode(rawEmail: String) = sendEmailCode(rawEmail)

    suspend fun verifyEmailCode(rawEmail: String, rawCode: String) {
        val email = requireEmail(rawEmail)
        val code = rawCode.trim()
        require(isSixDigitCode(code)) { "Enter the six-digit code from your email." }
        supabase.auth.verifyEmailOtp(OtpType.Email.EMAIL, email, code)
    }

    suspend fun startGoogleSignIn() {
        mutableCallbackError.value = null
        supabase.auth.signInWith(Google, redirectUrl = CALLBACK_URI)
    }

    suspend fun signOut() {
        supabase.auth.signOut()
    }

    /** The current consent checkbox explicitly covers both Terms and Privacy. */
    suspend fun acceptPrivacyAndTerms(): String {
        val acceptedAt = java.time.Instant.now().toString()
        supabase.auth.updateUser {
            data {
                put("trio_privacy_consent_version", PRIVACY_CONSENT_VERSION)
                put("trio_privacy_consent_at", acceptedAt)
                put("trio_terms_consent_version", TERMS_CONSENT_VERSION)
                put("trio_terms_consent_at", acceptedAt)
            }
        }
        return acceptedAt
    }

    suspend fun saveDisplayName(rawName: String): String {
        val name = normalizeDisplayName(rawName)
        supabase.auth.updateUser {
            data { put("full_name", name) }
        }
        return name
    }

    /**
     * Exchanges an OAuth PKCE code through auth-kt. Doing the suspend exchange
     * in the Activity's lifecycle scope gives the UI a safe error path instead
     * of letting the SDK's fire-and-forget deeplink coroutine surface a
     * network exception as an uncaught process error.
     */
    suspend fun handleAuthCallback(uri: Uri) {
        if (!isCallbackUri(uri)) return
        mutableCallbackError.value = null
        val providerError = uri.getQueryParameter("error")
        if (providerError != null) {
            mutableCallbackError.value = GOOGLE_SIGN_IN_ERROR
            AppLogger.info("TrioAuth", "OAuth callback returned an error")
            return
        }
        val code = uri.getQueryParameter("code")
        if (code.isNullOrBlank()) {
            mutableCallbackError.value = GOOGLE_SIGN_IN_ERROR
            AppLogger.info("TrioAuth", "OAuth callback did not include an authorization code")
            return
        }
        try {
            supabase.auth.exchangeCodeForSession(code)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            mutableCallbackError.value = GOOGLE_SIGN_IN_ERROR
            // Do not log the URL, authorization code, tokens, or backend body.
            AppLogger.info("TrioAuth", "OAuth PKCE exchange failed (${failure.javaClass.simpleName})")
        }
    }

    internal companion object {
        const val CALLBACK_SCHEME = "trio"
        const val CALLBACK_HOST = "oauth"
        const val CALLBACK_PATH = "/callback"
        const val CALLBACK_URI = "trio://oauth/callback"
        const val GOOGLE_SIGN_IN_ERROR = "Google sign-in could not be completed. Please try again."
        const val PRIVACY_CONSENT_VERSION = "trio-privacy-v1"
        const val TERMS_CONSENT_VERSION = "trio-terms-v1"

        private val instanceLock = Any()

        @Volatile
        private var instance: TrioAuthRepository? = null

        // No credentials at all keeps Auth opt-in for local/public builds. A
        // partial or invalid configuration still enters the gate and fails
        // closed instead of silently allowing the app shell to bypass sign-in.
        fun isConfigured(): Boolean = BuildConfig.SUPABASE_URL.isNotBlank() ||
            BuildConfig.SUPABASE_PUBLISHABLE_KEY.isNotBlank()

        fun get(context: Context): TrioAuthRepository? {
            val endpoint = configuredSupabaseUrl() ?: return null
            val key = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim()
            if (key.isEmpty()) return null
            instance?.let { return it }
            return synchronized(instanceLock) {
                instance ?: create(context.applicationContext, endpoint, key).also { instance = it }
            }
        }

        fun isCallbackUri(uri: Uri?): Boolean =
            uri?.scheme == CALLBACK_SCHEME && uri.host == CALLBACK_HOST && uri.path == CALLBACK_PATH

        internal fun requireEmail(rawEmail: String): String {
            val email = rawEmail.trim()
            require(email.isNotEmpty() && Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
                "Enter a valid email address."
            }
            return email
        }

        internal fun isSixDigitCode(code: String): Boolean =
            code.length == 6 && code.all { it in '0'..'9' }

        internal fun normalizeDisplayName(rawName: String): String {
            val name = rawName.trim()
            require(name.isNotEmpty() && name.length <= 60 && name.none { java.lang.Character.isISOControl(it) }) {
                "Enter a display name between 1 and 60 characters."
            }
            return name
        }

        private fun configuredSupabaseUrl(): String? {
            val raw = BuildConfig.SUPABASE_URL.trim().trimEnd('/')
            if (raw.isEmpty()) return null
            val parsed = Uri.parse(raw)
            // Never put auth bearer credentials onto a cleartext or path-based
            // endpoint. Local builds can opt into a project HTTPS URL as usual.
            if (
                parsed.scheme != "https" || parsed.host.isNullOrBlank() ||
                parsed.path.orEmpty().isNotEmpty() || parsed.query != null || parsed.fragment != null
            ) {
                return null
            }
            return raw
        }

        private fun create(context: Context, endpoint: String, publishableKey: String): TrioAuthRepository {
            val storage = EncryptedAuthStorage(context)
            val supabase = createSupabaseClient(endpoint, publishableKey) {
                httpEngine = OkHttp.create()
                install(io.github.jan.supabase.auth.Auth) {
                    flowType = FlowType.PKCE
                    scheme = CALLBACK_SCHEME
                    host = CALLBACK_HOST
                    defaultRedirectUrl = CALLBACK_URI
                    sessionManager = storage
                    codeVerifierCache = storage
                }
            }
            return TrioAuthRepository(supabase)
        }
    }
}

/**
 * Route Trio's exact OAuth callback URI to either the signed connector Edge
 * Function exchange or auth-kt. Unrelated Trio deep links use the existing
 * navigation parser.
 */
internal fun handleTrioAuthCallback(activity: ComponentActivity, intent: Intent): Boolean {
    val uri = intent.data ?: return false
    if (!TrioAuthRepository.isCallbackUri(uri)) return false

    // Publish synchronously so an already-composed Connectors screen can
    // consume a warm-start callback. The state/code stay process-local here;
    // the signed, expiring start state is stored separately in encrypted prefs.
    val callback = OAuthCallbackPayload(
        code = uri.getQueryParameter("code"),
        state = uri.getQueryParameter("state"),
        error = uri.getQueryParameter("error"),
    )
    val connectorCallback = ConnectorsRepository.isPendingOAuthCallback(
        activity.applicationContext,
        callback.state,
    )
    OAuthCallbackHolder.publish(callback)
    // OAuth codes from the catalog's direct provider flow belong to its Edge
    // Function, not auth-kt's Supabase PKCE session exchange.
    if (connectorCallback) return true

    activity.lifecycleScope.launch {
        val repository = try {
            withContext(Dispatchers.IO) {
                TrioAuthRepository.get(activity.applicationContext)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AppLogger.info("TrioAuth", "secure Auth initialization failed (${failure.javaClass.simpleName})")
            null
        }
        if (repository == null) {
            AppLogger.info("TrioAuth", "OAuth callback ignored because Auth is not configured")
            return@launch
        }
        repository.handleAuthCallback(uri)
    }
    return true
}
