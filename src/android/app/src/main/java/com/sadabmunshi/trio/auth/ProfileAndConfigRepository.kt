package com.sadabmunshi.trio.auth

import android.content.Context
import android.content.SharedPreferences
import com.sadabmunshi.trio.BuildConfig
import com.sadabmunshi.trio.network.NetworkHttp
import com.sadabmunshi.trio.util.EncryptedPrefsFactory
import java.io.IOException
import java.math.BigInteger
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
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
    @SerialName("chat_sync_enabled") val chatSyncEnabled: Boolean = false,
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
) {
    fun hasCompletedOnboarding(): Boolean =
        hasRecordedConsents() && !displayName.isNullOrBlank()

    fun hasRecordedConsents(): Boolean =
        !termsAcceptedAt.isNullOrBlank() && !privacyAcceptedAt.isNullOrBlank()
}

internal sealed interface ProfileFetchResult {
    data class Remote(val profile: UserProfileRecord?) : ProfileFetchResult
    data class Cached(val profile: UserProfileRecord?) : ProfileFetchResult
    data object CachedComplete : ProfileFetchResult
    data object Offline : ProfileFetchResult
}

/** Chat-transcript consent is separate from the existing profile cloud-sync preference. */
internal fun ProfileFetchResult.chatSyncEnabledOrFalse(): Boolean = when (this) {
    is ProfileFetchResult.Remote -> profile?.chatSyncEnabled == true
    is ProfileFetchResult.Cached -> profile?.chatSyncEnabled == true
    ProfileFetchResult.CachedComplete, ProfileFetchResult.Offline -> false
}

/** The app_config row cached between launches. */
@Serializable
data class AppConfigRecord(
    val id: Int = 1,
    @SerialName("chat_model") val chatModel: String = "",
    @SerialName("agent_model") val agentModel: String = "",
    @SerialName("fallback_models") val fallbackModels: JsonElement = JsonArray(emptyList()),
    @SerialName("min_app_version") val minAppVersion: String = DEFAULT_MIN_APP_VERSION,
    @SerialName("proxy_enabled") val proxyEnabled: Boolean = true,
    @SerialName("default_daily_request_limit") val defaultDailyRequestLimit: Int = 100,
    @SerialName("default_daily_token_limit") val defaultDailyTokenLimit: Long = 500_000,
    @SerialName("enabled_connectors") val enabledConnectors: JsonElement = JsonArray(emptyList()),
    @SerialName("updated_at") val updatedAt: String? = null,
) {
    companion object {
        const val DEFAULT_MIN_APP_VERSION = "0.1.0"
        val DEFAULT = AppConfigRecord()
    }
}

internal data class LaunchCheckResult(
    val config: AppConfigRecord,
    val quotaStatus: String?,
    val suspensionReason: String?,
    /** True only when this launch's app_config response supplied a valid row. */
    val minimumVersionReportedRemotely: Boolean = false,
    /** True only when this launch's quota RPC supplied a recognized status. */
    val quotaStatusReportedRemotely: Boolean = false,
)

private data class AppConfigFetchResult(
    val config: AppConfigRecord,
    val reportedRemotely: Boolean,
)

private data class QuotaFetchResult(
    val status: String?,
    val reportedRemotely: Boolean,
)

// Deliberately excludes `chat_sync_enabled`: PostgREST's merge-duplicates
// updates only the JSON columns supplied here, preserving existing transcript
// consent on conflict while new profiles take the database's default of false.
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

@Serializable
private data class ChatSyncPatch(
    @SerialName("chat_sync_enabled") val enabled: Boolean,
)

@Serializable
private data class QuotaResponse(
    val status: String? = null,
)

@Serializable
private data class UserAdminStateResponse(
    val reason: String? = null,
)

/**
 * Direct, authenticated PostgREST access for profile sync and app launch data.
 * Completion/config caches use the existing fail-closed encrypted preferences.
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
                cacheProfile(userId, profile)
                if (profile?.hasCompletedOnboarding() == true) {
                    updateLastSeenQuietly(userId, accessToken)
                }
                ProfileFetchResult.Remote(profile)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                cachedProfile(userId) ?: ProfileFetchResult.Offline
            }
        }

    /** The encrypted per-user profile snapshot available before remote checks finish. */
    internal fun cachedProfile(userId: String): ProfileFetchResult? {
        requireUserId(userId)
        val raw = runCatching { preferences.getString(profileCacheKey(userId), null) }.getOrNull()
        val profile = raw?.let { cached ->
            runCatching { json.decodeFromString(UserProfileRecord.serializer(), cached) }
                .getOrNull()
                ?.takeIf { it.userId == userId }
        }
        if (profile != null) return ProfileFetchResult.Cached(profile)

        // The completion boolean predates full profile snapshots. Keep reading
        // it so users upgrading from that cache can still open the workspace.
        if (hasCachedOnboardingCompletion(userId)) return ProfileFetchResult.CachedComplete
        val hasProfileSnapshot = runCatching {
            preferences.contains(completionCacheKey(userId)) ||
                preferences.contains(profileCacheKey(userId))
        }.getOrDefault(false)
        return if (hasProfileSnapshot) ProfileFetchResult.Cached(null) else null
    }

    /**
     * Read the launch cache only when both its app minimum and this user's
     * quota status are present and valid. Cached values are hints for startup;
     * they never independently trigger an update or suspension gate.
     */
    internal fun cachedLaunchChecks(userId: String): LaunchCheckResult? {
        requireUserId(userId)
        val config = readCachedAppConfig() ?: return null
        val status = runCatching { preferences.getString(quotaStatusCacheKey(userId), null) }
            .getOrNull()
            ?.let(::normalizedQuotaStatus)
            ?: return null
        return LaunchCheckResult(config = config, quotaStatus = status, suspensionReason = null)
    }

    /** Most recently validated cached/remote app_config for authenticated UI labels. */
    internal fun cachedAppConfig(): AppConfigRecord = mutableAppConfig.value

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
        cacheProfile(userId, profile)
        profile
    }

    /** Update only chat transcript consent; this never changes cloud_sync_enabled. */
    internal suspend fun setChatSyncEnabled(
        userId: String,
        enabled: Boolean,
        accessToken: String,
    ): UserProfileRecord = withContext(Dispatchers.IO) {
        requireUserId(userId)
        requireAccessToken(accessToken)
        val url = restUrl("user_profiles").newBuilder()
            .addQueryParameter("user_id", "eq.$userId")
            .build()
        val request = authorizedRequest(url, accessToken)
            .header("Prefer", "return=representation")
            .patch(
                json.encodeToString(ChatSyncPatch.serializer(), ChatSyncPatch(enabled))
                    .toRequestBody(JSON_MEDIA_TYPE),
            )
            .build()
        val profile = decodeProfileRows(execute(request)).firstOrNull()
            ?: throw IOException("The chat-sync preference could not be saved")
        cacheProfile(userId, profile)
        profile
    }

    /** Fetches app_config and the per-user quota RPC concurrently after sign-in. */
    internal suspend fun fetchLaunchChecks(
        userId: String,
        accessToken: String,
    ): LaunchCheckResult = coroutineScope {
        requireUserId(userId)
        requireAccessToken(accessToken)
        val config = async { fetchAppConfig(accessToken) }
        val quota = async { fetchQuota(userId, accessToken) }
        val appConfig = config.await()
        val quotaResult = quota.await()
        val suspensionReason = if (
            quotaResult.reportedRemotely && quotaResult.status.equals("suspended", ignoreCase = true)
        ) {
            fetchSuspensionReason(userId, accessToken)
        } else {
            null
        }
        LaunchCheckResult(
            config = appConfig.config,
            quotaStatus = quotaResult.status,
            suspensionReason = suspensionReason,
            minimumVersionReportedRemotely = appConfig.reportedRemotely,
            quotaStatusReportedRemotely = quotaResult.reportedRemotely,
        )
    }

    private suspend fun fetchAppConfig(accessToken: String): AppConfigFetchResult =
        withContext(Dispatchers.IO) {
            try {
                val url = restUrl("app_config").newBuilder()
                    .addQueryParameter("id", "eq.1")
                    .addQueryParameter("select", "*")
                    .build()
                val rows = decodeAppConfigRows(
                    execute(authorizedRequest(url, accessToken).get().build()),
                )
                val remote = rows.firstOrNull()
                    ?.takeIf { it.id == 1 && NumericSemVer.isValid(it.minAppVersion) }
                    ?: return@withContext AppConfigFetchResult(cachedOrDefaultConfig(), reportedRemotely = false)
                runCatching {
                    preferences.edit()
                        .putString(KEY_APP_CONFIG_CACHE, json.encodeToString(AppConfigRecord.serializer(), remote))
                        .commit()
                }
                mutableAppConfig.value = remote
                AppConfigFetchResult(remote, reportedRemotely = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppConfigFetchResult(cachedOrDefaultConfig(), reportedRemotely = false)
            }
        }

    private suspend fun fetchQuota(userId: String, accessToken: String): QuotaFetchResult =
        withContext(Dispatchers.IO) {
            try {
                val request = authorizedRequest(restUrl("rpc", "get_my_quota"), accessToken)
                    .header("Content-Type", JSON_MEDIA_TYPE.toString())
                    .post("{}".toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                val status = decodeQuota(execute(request))?.status?.let(::normalizedQuotaStatus)
                    ?: return@withContext QuotaFetchResult(status = null, reportedRemotely = false)
                runCatching {
                    preferences.edit()
                        .putString(quotaStatusCacheKey(userId), status)
                        .commit()
                }
                QuotaFetchResult(status = status, reportedRemotely = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                QuotaFetchResult(status = null, reportedRemotely = false)
            }
        }

    private suspend fun fetchSuspensionReason(userId: String, accessToken: String): String? =
        withContext(Dispatchers.IO) {
            try {
                val url = restUrl("user_admin_state").newBuilder()
                    .addQueryParameter("user_id", "eq.$userId")
                    .addQueryParameter("select", "reason")
                    .build()
                decodeAdminStateRows(
                    execute(authorizedRequest(url, accessToken).get().build()),
                ).firstOrNull()?.reason?.takeIf(String::isNotBlank)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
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

    private fun cachedOrDefaultConfig(): AppConfigRecord =
        readCachedAppConfig() ?: AppConfigRecord.DEFAULT

    private fun readCachedAppConfig(): AppConfigRecord? = try {
        preferences.getString(KEY_APP_CONFIG_CACHE, null)
            ?.let { json.decodeFromString(AppConfigRecord.serializer(), it) }
            ?.takeIf { it.id == 1 && NumericSemVer.isValid(it.minAppVersion) }
    } catch (_: Exception) {
        null
    }

    private fun cacheProfile(userId: String, profile: UserProfileRecord?) {
        runCatching {
            val editor = preferences.edit()
                .putBoolean(completionCacheKey(userId), profile?.hasCompletedOnboarding() == true)
            if (profile == null) {
                editor.remove(profileCacheKey(userId))
            } else {
                editor.putString(
                    profileCacheKey(userId),
                    json.encodeToString(UserProfileRecord.serializer(), profile),
                )
            }
            editor.commit()
        }
    }

    private fun hasCachedOnboardingCompletion(userId: String): Boolean =
        runCatching { preferences.getBoolean(completionCacheKey(userId), false) }.getOrDefault(false)

    private fun restUrl(vararg path: String): HttpUrl {
        val builder = projectEndpoint.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("v1")
        path.forEach { segment -> builder.addPathSegment(segment) }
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

    private class PostgrestFailure(statusCode: Int) : Exception("PostgREST request failed ($statusCode)")

    internal companion object {
        const val PREFS_FILE = "supabase_profile_config_cache"
        const val KEY_APP_CONFIG_CACHE = "latest_app_config"
        const val COMPLETED_ONBOARDING_PREFIX = "onboarding_complete:"
        private const val PROFILE_CACHE_PREFIX = "profile_snapshot:"
        private const val QUOTA_STATUS_CACHE_PREFIX = "quota_status:"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        private val mutableAppConfig = MutableStateFlow(AppConfigRecord.DEFAULT)
        val appConfig: StateFlow<AppConfigRecord> = mutableAppConfig.asStateFlow()

        fun currentAppConfig(): AppConfigRecord = mutableAppConfig.value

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

        private fun profileCacheKey(userId: String): String = "$PROFILE_CACHE_PREFIX$userId"

        private fun quotaStatusCacheKey(userId: String): String = "$QUOTA_STATUS_CACHE_PREFIX$userId"

        private fun normalizedQuotaStatus(status: String): String? = when (status.trim().lowercase()) {
            "active", "suspended" -> status.trim().lowercase()
            else -> null
        }

        private fun decodeProfileRows(body: String): List<UserProfileRecord> =
            json.decodeFromString(ListSerializer(UserProfileRecord.serializer()), body)

        private fun decodeAppConfigRows(body: String): List<AppConfigRecord> =
            json.decodeFromString(ListSerializer(AppConfigRecord.serializer()), body)

        private fun decodeQuota(body: String): QuotaResponse? {
            val value = json.parseToJsonElement(body)
            return when (value) {
                is JsonArray -> value.firstOrNull()?.let { json.decodeFromJsonElement<QuotaResponse>(it) }
                is JsonObject -> json.decodeFromJsonElement<QuotaResponse>(value)
                else -> null
            }
        }

        private fun decodeAdminStateRows(body: String): List<UserAdminStateResponse> =
            json.decodeFromString(ListSerializer(UserAdminStateResponse.serializer()), body)
    }
}

/** Strict numeric SemVer comparison used for the mandatory app minimum. */
internal object NumericSemVer {
    private val pattern = Regex(
        "^(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)" +
            "(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?" +
            "(?:\\+([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?$",
    )

    private data class Version(
        val major: BigInteger,
        val minor: BigInteger,
        val patch: BigInteger,
        val prerelease: List<String>?,
    )

    fun isValid(value: String): Boolean = parse(value) != null

    fun isBelowMinimum(installed: String, minimum: String): Boolean {
        val installedVersion = parse(installed) ?: return false
        val minimumVersion = parse(minimum) ?: return false
        return compare(installedVersion, minimumVersion) < 0
    }

    internal fun compare(left: String, right: String): Int? {
        val leftVersion = parse(left) ?: return null
        val rightVersion = parse(right) ?: return null
        return compare(leftVersion, rightVersion)
    }

    private fun compare(left: Version, right: Version): Int {
        left.major.compareTo(right.major).takeIf { it != 0 }?.let { return it }
        left.minor.compareTo(right.minor).takeIf { it != 0 }?.let { return it }
        left.patch.compareTo(right.patch).takeIf { it != 0 }?.let { return it }

        val leftPre = left.prerelease
        val rightPre = right.prerelease
        if (leftPre == null && rightPre == null) return 0
        if (leftPre == null) return 1
        if (rightPre == null) return -1
        for (index in 0 until minOf(leftPre.size, rightPre.size)) {
            val leftPart = leftPre[index]
            val rightPart = rightPre[index]
            val leftNumber = leftPart.takeIf { part -> part.all { it in '0'..'9' } }?.toBigIntegerOrNull()
            val rightNumber = rightPart.takeIf { part -> part.all { it in '0'..'9' } }?.toBigIntegerOrNull()
            val comparison = when {
                leftNumber != null && rightNumber != null -> leftNumber.compareTo(rightNumber)
                leftNumber != null -> -1
                rightNumber != null -> 1
                else -> leftPart.compareTo(rightPart)
            }
            if (comparison != 0) return comparison
        }
        return leftPre.size.compareTo(rightPre.size)
    }

    private fun parse(raw: String): Version? {
        val match = pattern.matchEntire(raw.trim()) ?: return null
        val prerelease = match.groupValues[4].takeIf(String::isNotEmpty)?.split('.')
        if (prerelease?.any { it.length > 1 && it.startsWith('0') && it.all { char -> char in '0'..'9' } } == true) {
            return null
        }
        return Version(
            major = match.groupValues[1].toBigIntegerOrNull() ?: return null,
            minor = match.groupValues[2].toBigIntegerOrNull() ?: return null,
            patch = match.groupValues[3].toBigIntegerOrNull() ?: return null,
            prerelease = prerelease,
        )
    }
}
