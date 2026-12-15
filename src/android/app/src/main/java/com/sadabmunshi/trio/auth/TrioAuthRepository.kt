package com.sadabmunshi.trio.auth

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Patterns
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.sadabmunshi.trio.BuildConfig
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Supabase Auth endpoints and the Android callback registered for this app. */
class TrioAuthRepository internal constructor(
    private val supabase: SupabaseClient,
) {
    private val mutableCallbackError = MutableStateFlow<String?>(null)
    val callbackError: StateFlow<String?> = mutableCallbackError.asStateFlow()
    val sessionStatus: StateFlow<SessionStatus>
        get() = supabase.auth.sessionStatus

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

        private val instanceLock = Any()

        @Volatile
        private var instance: TrioAuthRepository? = null

        fun isConfigured(): Boolean = configuredSupabaseUrl() != null &&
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
 * Dispatch only Trio's exact OAuth callback URI to auth-kt; unrelated Minis
 * deep links continue through the app's existing navigation parser.
 */
internal fun handleTrioAuthCallback(activity: ComponentActivity, intent: Intent): Boolean {
    val uri = intent.data ?: return false
    if (!TrioAuthRepository.isCallbackUri(uri)) return false
    val repository = try {
        TrioAuthRepository.get(activity.applicationContext)
    } catch (failure: Exception) {
        AppLogger.info("TrioAuth", "secure Auth initialization failed (${failure.javaClass.simpleName})")
        null
    }
    if (repository == null) {
        AppLogger.info("TrioAuth", "OAuth callback ignored because Auth is not configured")
        return true
    }
    activity.lifecycleScope.launch {
        repository.handleAuthCallback(uri)
    }
    return true
}
