package com.sadabmunshi.trio.auth

import android.content.Context
import android.content.SharedPreferences
import com.sadabmunshi.trio.BuildConfig
import com.sadabmunshi.trio.network.NetworkHttp
import com.sadabmunshi.trio.util.EncryptedPrefsFactory
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** A row from public.user_profiles. */
@Serializable
data class UserProfileRecord(
    @SerialName("user_id") val userId: String,
    val email: String? = null,
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("terms_accepted_at") val termsAcceptedAt: String? = null,
    @SerialName("privacy_accepted_at") val privacyAcceptedAt: String? = null,
    @SerialName("marketing_opt_in") val marketingOptIn: Boolean = false,
    @SerialName("cloud_sync_enabled") val cloudSyncEnabled: Boolean = false,
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
) {
    fun hasCompletedOnboarding(): Boolean =
        hasRecordedConsents() && !displayName.isNullOrBlank()

    fun hasRecordedConsents(): Boolean =
        !termsAcceptedAt.isNullOrBlank() && !privacyAcceptedAt.isNullOrBlank()
}

internal sealed interface ProfileFetchResult {
    data class Remote(val profile: UserProfileRecord?) : ProfileFetchResult
    data object CachedComplete : ProfileFetchResult
    data object Offline : ProfileFetchResult
}

@Serializable
private data class UserProfileUpsert(
    @SerialName("user_id") val userId: String,
    val email: String?,
    @SerialName("display_name") val displayName: String?,
    @SerialName("terms_accepted_at") val termsAcceptedAt: String?,
    @SerialName("privacy_accepted_at") val privacyAcceptedAt: String?,
    @SerialName("marketing_opt_in") val marketingOptIn: Boolean,
    @SerialName("cloud_sync_enabled") val cloudSyncEnabled: Boolean,
    @SerialName("last_seen_at") val lastSeenAt: String,
)

@Serializable
private data class LastSeenPatch(
    @SerialName("last_seen_at") val lastSeenAt: String,
)

/**
 * Direct, authenticated PostgREST access for profile sync.
 * Onboarding completion is cached in the existing fail-closed encrypted preferences.
 * No tokens, email addresses, or user IDs are logged.
 */
class ProfileAndConfigRepository internal constructor(
    projectUrl: String,
    publishableKey: String,
    private val httpClient: OkHttpClient,
    private val preferences: SharedPreferences,
) {
    private val projectEndpoint: HttpUrl = validateProjectUrl(projectUrl)
    private val apiKey: String = publishableKey.trim().also {
        require(it.isNotEmpty()) { "Supabase publishable key is not configured" }
    }

    constructor(context: Context) : this(
        projectUrl = BuildConfig.SUPABASE_URL,
        publishableKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY,
        httpClient = routedClient(),
        preferences = EncryptedPrefsFactory.secureCreate(
            context.applicationContext,
            PREFS_FILE,
        ),
    )

    /** Fetches the signed-in user's profile; offline fallback is only a verified completion. */
    internal suspend fun fetchProfile(userId: String, accessToken: String): ProfileFetchResult =
        withContext(Dispatchers.IO) {
            requireUserId(userId)
            requireAccessToken(accessToken)
            try {
                val url = restUrl("user_profiles").newBuilder()
                    .addQueryParameter("user_id", "eq.$userId")
                    .addQueryParameter("select", "*")
                    .build()
                val responseBody = execute(
                    authorizedRequest(url, accessToken).get().build(),
                )
                val profile = decodeProfileRows(responseBody).firstOrNull()
                setOnboardingCompletion(userId, profile?.hasCompletedOnboarding() == true)
                if (profile?.hasCompletedOnboarding() == true) {
                    updateLastSeenQuietly(userId, accessToken)
                }
                ProfileFetchResult.Remote(profile)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                if (hasCachedOnboardingCompletion(userId)) {
                    ProfileFetchResult.CachedComplete
                } else {
                    ProfileFetchResult.Offline
                }
            }
        }

    /** Upserts profile values after consent/name completion and returns the persisted row. */
    internal suspend fun upsertProfile(
        userId: String,
        email: String?,
        displayName: String?,
        termsAcceptedAt: String?,
        privacyAcceptedAt: String?,
        marketingOptIn: Boolean,
        cloudSyncEnabled: Boolean,
        accessToken: String,
    ): UserProfileRecord = withContext(Dispatchers.IO) {
        requireUserId(userId)
        requireAccessToken(accessToken)
        val lastSeenAt = Instant.now().toString()
        val payload = UserProfileUpsert(
            userId = userId,
            email = email,
            displayName = displayName,
            termsAcceptedAt = termsAcceptedAt,
            privacyAcceptedAt = privacyAcceptedAt,
            marketingOptIn = marketingOptIn,
            cloudSyncEnabled = cloudSyncEnabled,
            lastSeenAt = lastSeenAt,
        )
        val url = restUrl("user_profiles").newBuilder()
            .addQueryParameter("on_conflict", "user_id")
            .build()
        val request = authorizedRequest(url, accessToken)
            .header("Prefer", "resolution=merge-duplicates,return=representation")
            .post(json.encodeToString(UserProfileUpsert.serializer(), payload).toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val body = execute(request)
        val profile = decodeProfileRows(body).firstOrNull() ?: UserProfileRecord(
            userId = userId,
            email = email,
            displayName = displayName,
            termsAcceptedAt = termsAcceptedAt,
            privacyAcceptedAt = privacyAcceptedAt,
            marketingOptIn = marketingOptIn,
            cloudSyncEnabled = cloudSyncEnabled,
            lastSeenAt = lastSeenAt,
        )
        setOnboardingCompletion(userId, profile.hasCompletedOnboarding())
        profile
    }

    /** A best-effort patch; the request runs on OkHttp's dispatcher and never delays launch. */
    private fun updateLastSeenQuietly(userId: String, accessToken: String) {
        try {
            val body = json.encodeToString(
                LastSeenPatch.serializer(),
                LastSeenPatch(Instant.now().toString()),
            ).toRequestBody(JSON_MEDIA_TYPE)
            val request = authorizedRequest(
                restUrl("user_profiles").newBuilder()
                    .addQueryParameter("user_id", "eq.$userId")
                    .build(),
                accessToken,
            )
                .header("Prefer", "return=minimal")
                .patch(body)
                .build()
            httpClient.newCall(request).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) = Unit
                override fun onResponse(call: okhttp3.Call, response: Response) {
                    response.close()
                }
            })
        } catch (_: Exception) {
            // Updating last_seen_at is deliberately best-effort and never blocks launch.
        }
    }

    private fun setOnboardingCompletion(userId: String, complete: Boolean) {
        runCatching {
            preferences.edit()
                .putBoolean(completionCacheKey(userId), complete)
                .commit()
        }
    }

    private fun hasCachedOnboardingCompletion(userId: String): Boolean =
        runCatching { preferences.getBoolean(completionCacheKey(userId), false) }.getOrDefault(false)

    private fun restUrl(vararg path: String): HttpUrl {
        val builder = projectEndpoint.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("v1")
        path.forEach(builder::addPathSegment)
        return builder.build()
    }

    private fun authorizedRequest(url: HttpUrl, accessToken: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("apikey", apiKey)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")

    private fun execute(request: Request): String =
        httpClient.newCall(request).execute().use { response -> requireSuccessfulBody(response) }

    private fun requireSuccessfulBody(response: Response): String {
        if (!response.isSuccessful) throw PostgrestFailure(response.code)
        return response.body?.string().orEmpty()
    }

    private class PostgrestFailure(val statusCode: Int) : Exception("PostgREST request failed ($statusCode)")

    private companion object {
        const val PREFS_FILE = "supabase_profile_config_cache"
        const val COMPLETED_ONBOARDING_PREFIX = "onboarding_complete:"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun routedClient(): OkHttpClient {
            val base = OkHttpClient.Builder()
                .callTimeout(15, TimeUnit.SECONDS)
                .build()
            return NetworkHttp.client(NetworkHttp.DEFAULT_TAG, base)
        }

        fun validateProjectUrl(raw: String): HttpUrl {
            val url = raw.trim().trimEnd('/').toHttpUrlOrNull()
                ?: throw IllegalArgumentException("A valid Supabase project URL is required")
            require(url.isHttps && url.encodedPath == "/" && url.query == null && url.fragment == null) {
                "Supabase project URL must be a path-free HTTPS origin"
            }
            return url
        }

        fun requireUserId(userId: String) {
            require(userId.isNotBlank()) { "Signed-in user ID is required" }
        }

        fun requireAccessToken(accessToken: String) {
            require(accessToken.isNotBlank()) { "Signed-in access token is required" }
        }

        private fun completionCacheKey(userId: String): String =
            "$COMPLETED_ONBOARDING_PREFIX$userId"

        private fun decodeProfileRows(body: String): List<UserProfileRecord> =
            json.decodeFromString(ListSerializer(UserProfileRecord.serializer()), body)

    }
}
