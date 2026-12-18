package com.sadabmunshi.trio.connectors

import android.content.Context
import android.content.SharedPreferences
import com.sadabmunshi.trio.BuildConfig
import com.sadabmunshi.trio.auth.OAuthCallbackPayload
import com.sadabmunshi.trio.auth.ProfileAndConfigRepository
import com.sadabmunshi.trio.network.NetworkHttp
import com.sadabmunshi.trio.util.EncryptedPrefsFactory
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** One enabled row from the admin-curated connector catalog. */
@Serializable
data class ConnectorCatalogEntry(
    val id: String,
    val slug: String,
    val name: String,
    val description: String? = null,
    val category: String = "",
    @SerialName("icon_url") val iconUrl: String? = null,
    val kind: String = "mcp_remote",
    @SerialName("mcp_url") val mcpUrl: String? = null,
    @SerialName("auth_type") val authType: String = "none",
    @SerialName("header_schema") val headerSchema: JsonArray = JsonArray(emptyList()),
    val enabled: Boolean = true,
    val featured: Boolean = false,
    @SerialName("sort_order") val sortOrder: Int = 0,
    @SerialName("min_app_version") val minAppVersion: String? = null,
) {
    /** Header names/labels only; values are held separately in encrypted device storage. */
    val headerFields: List<ConnectorHeaderField>
        get() = parseHeaderFields(headerSchema)
}

/** A header definition from the public catalog. It never contains a credential value. */
data class ConnectorHeaderField(
    val name: String,
    val label: String? = null,
    val description: String? = null,
    val required: Boolean = true,
)

/** Providers supported by the signed-state OAuth Edge Functions. */
enum class ConnectorOAuthProvider(
    val id: String,
    val functionName: String,
    val connectorSlug: String,
    val connectorKind: String,
    val authType: String,
) {
    GOOGLE("google", "oauth-google", "google-workspace", "builtin_google", "oauth_google"),
    MICROSOFT("microsoft", "oauth-microsoft", "microsoft-365", "builtin_microsoft", "oauth_microsoft");

    fun matches(connector: ConnectorCatalogEntry): Boolean =
        connector.slug == connectorSlug && connector.kind == connectorKind && connector.authType == authType

    companion object {
        fun forAuthType(authType: String): ConnectorOAuthProvider? = when (authType.lowercase(Locale.ROOT)) {
            "oauth_google" -> GOOGLE
            "oauth_microsoft" -> MICROSOFT
            else -> null
        }
    }
}

/** Sanitized status response; provider tokens are never returned by the backend. */
@Serializable
data class ConnectorOAuthStatus(
    val connected: Boolean = false,
    @SerialName("provider_email") val providerEmail: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
)

data class ConnectorsUiState(
    val catalog: List<ConnectorCatalogEntry> = emptyList(),
    /** Only explicit user_connector rows are stored; absent rows default to enabled. */
    val enabledByConnectorId: Map<String, Boolean> = emptyMap(),
    val oauthStatus: Map<ConnectorOAuthProvider, ConnectorOAuthStatus> = emptyMap(),
    /** Changes when local header credentials change, without exposing their values in state. */
    val credentialRevision: Long = 0L,
    val loading: Boolean = false,
    val offline: Boolean = false,
    val togglingConnectorIds: Set<String> = emptySet(),
    val oauthBusyProviders: Set<ConnectorOAuthProvider> = emptySet(),
) {
    fun isEnabled(connectorId: String): Boolean = enabledByConnectorId[connectorId] ?: true

    fun connection(provider: ConnectorOAuthProvider): ConnectorOAuthStatus =
        oauthStatus[provider] ?: ConnectorOAuthStatus()
}

sealed interface ConnectorOAuthCallbackResult {
    data object Ignored : ConnectorOAuthCallbackResult
    data object Connected : ConnectorOAuthCallbackResult
    /** OAuth succeeded, but the matching catalog connector could not be enabled. */
    data object ConnectedDisabled : ConnectorOAuthCallbackResult
    data object Failed : ConnectorOAuthCallbackResult
}

internal sealed interface OAuthConnectorEnablementPlan {
    data object Unavailable : OAuthConnectorEnablementPlan
    data object AlreadyEnabled : OAuthConnectorEnablementPlan
    data class Enable(val connectorId: String) : OAuthConnectorEnablementPlan
}

/** Pure slug/kind/auth contract shared by callback handling and its regression tests. */
internal fun oauthConnectorEnablementPlan(
    provider: ConnectorOAuthProvider,
    state: ConnectorsUiState,
): OAuthConnectorEnablementPlan {
    val connector = state.catalog.firstOrNull { provider.matches(it) && it.enabled }
        ?: return OAuthConnectorEnablementPlan.Unavailable
    return if (state.isEnabled(connector.id)) OAuthConnectorEnablementPlan.AlreadyEnabled
    else OAuthConnectorEnablementPlan.Enable(connector.id)
}

/**
 * Authenticated PostgREST + Edge Function access for the connector catalog.
 * Catalog and per-user enablement rows are cached for an immediate offline
 * fallback. User-provided MCP headers and OAuth state use fail-closed encrypted
 * preferences and are never included in a Supabase request body.
 */
class ConnectorsRepository(context: Context) {
    private val appContext = context.applicationContext
    private val rawProjectUrl = BuildConfig.SUPABASE_URL.trim()
    private val apiKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim()
    private val projectEndpoint: HttpUrl? = if (rawProjectUrl.isNotEmpty() && apiKey.isNotEmpty()) {
        runCatching { ProfileAndConfigRepository.validateProjectUrl(rawProjectUrl) }.getOrNull()
    } else {
        null
    }

    /** Both public config values are required; two blanks intentionally mean local-only mode. */
    val isConfigured: Boolean
        get() = projectEndpoint != null && apiKey.isNotEmpty()

    /** True only when no public Supabase configuration was supplied at all. */
    val isUnconfiguredLocalMode: Boolean
        get() = rawProjectUrl.isBlank() && apiKey.isBlank()

    private val preferences: SharedPreferences by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        EncryptedPrefsFactory.secureCreate(appContext, PREFS_FILE)
    }

    private val mutableState = MutableStateFlow(ConnectorsUiState())
    val state: StateFlow<ConnectorsUiState> = mutableState.asStateFlow()

    /** Restore small encrypted snapshots before attempting network refresh. */
    fun restoreCachedState(userId: String?) {
        val cachedCatalog = readCachedCatalog().orEmpty()
        val cachedRows = userId?.takeIf(String::isNotBlank)?.let(::readCachedUserRows).orEmpty()
        val cachedOAuth = userId?.takeIf(String::isNotBlank)?.let(::readCachedOAuthStatus).orEmpty()
        mutableState.update {
            it.copy(
                catalog = cachedCatalog,
                enabledByConnectorId = cachedRows.associate { row -> row.connectorId to row.enabled },
                oauthStatus = cachedOAuth,
                credentialRevision = 0L,
                loading = false,
                offline = false,
                togglingConnectorIds = emptySet(),
                oauthBusyProviders = emptySet(),
            )
        }
    }

    /**
     * Fetch catalog, the signed-in user's enablement rows, and both OAuth
     * statuses concurrently. Any failed request leaves its last encrypted
     * snapshot in place while successful requests still refresh independently.
     */
    suspend fun refresh(userId: String?, accessToken: String?) {
        restoreCachedState(userId)
        if (!isConfigured || userId.isNullOrBlank() || accessToken.isNullOrBlank()) {
            mutableState.update { it.copy(loading = false, offline = false) }
            return
        }

        mutableState.update { it.copy(loading = it.catalog.isEmpty(), offline = false) }
        val results = coroutineScope {
            val catalog = async { captureNetwork { fetchCatalog(accessToken) } }
            val userRows = async { captureNetwork { fetchUserConnectorRows(userId, accessToken) } }
            val google = async { captureNetwork { fetchOAuthStatus(ConnectorOAuthProvider.GOOGLE, accessToken) } }
            val microsoft = async { captureNetwork { fetchOAuthStatus(ConnectorOAuthProvider.MICROSOFT, accessToken) } }
            RefreshResults(catalog.await(), userRows.await(), google.await(), microsoft.await())
        }

        results.catalog?.let { rows ->
            cacheCatalog(rows)
            mutableState.update { it.copy(catalog = rows) }
        }
        results.userRows?.let { rows ->
            cacheUserRows(userId, rows)
            mutableState.update { it.copy(enabledByConnectorId = rows.associate { row -> row.connectorId to row.enabled }) }
        }
        results.google?.let { cacheOAuthStatus(userId, ConnectorOAuthProvider.GOOGLE, it) }
        results.microsoft?.let { cacheOAuthStatus(userId, ConnectorOAuthProvider.MICROSOFT, it) }
        mutableState.update { current ->
            val nextOAuth = current.oauthStatus.toMutableMap()
            results.google?.let { nextOAuth[ConnectorOAuthProvider.GOOGLE] = it }
            results.microsoft?.let { nextOAuth[ConnectorOAuthProvider.MICROSOFT] = it }
            current.copy(
                oauthStatus = nextOAuth,
                loading = false,
                offline = results.catalog == null || results.userRows == null ||
                    results.google == null || results.microsoft == null,
            )
        }
    }

    /** Toggle a user_connector row without ever transmitting local header credentials. */
    suspend fun setConnectorEnabled(
        connectorId: String,
        enabled: Boolean,
        userId: String,
        accessToken: String,
    ) {
        requireConfiguredSession(userId, accessToken)
        val connector = mutableState.value.catalog.firstOrNull { it.id == connectorId }
            ?: throw IllegalArgumentException("Connector is no longer in the catalog")
        val minimumVersion = connector.minAppVersion?.takeIf(String::isNotBlank)
        if (enabled && minimumVersion != null &&
            com.sadabmunshi.trio.auth.NumericSemVer.isBelowMinimum(BuildConfig.VERSION_NAME, minimumVersion)
        ) {
            throw IllegalStateException("This connector requires a newer app version")
        }

        val previousValue = mutableState.value.enabledByConnectorId[connectorId]
        mutableState.update { current ->
            current.copy(
                enabledByConnectorId = current.enabledByConnectorId + (connectorId to enabled),
                togglingConnectorIds = current.togglingConnectorIds + connectorId,
            )
        }
        try {
            upsertUserConnector(userId, connectorId, enabled, accessToken)
            cacheUserRows(
                userId,
                mutableState.value.enabledByConnectorId.map { (id, value) -> UserConnectorRow(id, value) },
            )
        } catch (cancelled: CancellationException) {
            restoreToggle(connectorId, previousValue)
            throw cancelled
        } catch (failure: Exception) {
            restoreToggle(connectorId, previousValue)
            throw failure
        } finally {
            mutableState.update { it.copy(togglingConnectorIds = it.togglingConnectorIds - connectorId) }
        }
    }

    /** Request a signed-state URL. The returned URL is validated before the caller opens a browser. */
    suspend fun startOAuth(
        provider: ConnectorOAuthProvider,
        userId: String,
        accessToken: String,
    ): String {
        requireConfiguredSession(userId, accessToken)
        markOAuthBusy(provider, true)
        try {
            val response = callOAuthFunction(
                provider = provider,
                accessToken = accessToken,
                body = buildJsonObject {
                    put("action", "start")
                    put("redirect_uri", REDIRECT_URI)
                },
            )
            val start = json.decodeFromString(OAuthStartResponse.serializer(), response)
            val authorizationUrl = start.authorizationUrl.toHttpUrlOrNull()
                ?: throw IOException("The authorization URL was invalid")
            if (!authorizationUrl.isHttps || authorizationUrl.host.isBlank() || start.state.isBlank()) {
                throw IOException("The authorization URL was invalid")
            }
            val expiresAt = System.currentTimeMillis() + start.expiresIn.coerceIn(1, MAX_OAUTH_TTL_SECONDS) * 1_000L
            withContext(Dispatchers.IO) {
                val editor = preferences.edit()
                    .putString(KEY_PENDING_OAUTH_PROVIDER, provider.id)
                    .putString(KEY_PENDING_OAUTH_STATE, start.state)
                    .putString(KEY_PENDING_OAUTH_USER, userId)
                    .putLong(KEY_PENDING_OAUTH_EXPIRY, expiresAt)
                check(editor.commit()) { "Secure OAuth state could not be saved" }
            }
            return authorizationUrl.toString()
        } finally {
            markOAuthBusy(provider, false)
        }
    }

    /**
     * Exchange only a callback whose state matches this device's current
     * encrypted start record. The server independently verifies signature,
     * provider, user, redirect and expiry before accepting the code.
     */
    suspend fun handleOAuthCallback(
        callback: OAuthCallbackPayload,
        userId: String,
        accessToken: String,
    ): ConnectorOAuthCallbackResult {
        val callbackState = callback.state?.takeIf(String::isNotBlank) ?: return ConnectorOAuthCallbackResult.Ignored
        val pending = readPendingOAuth() ?: return ConnectorOAuthCallbackResult.Ignored
        if (pending.state != callbackState) return ConnectorOAuthCallbackResult.Ignored

        val provider = ConnectorOAuthProvider.entries.firstOrNull { it.id == pending.provider }
            ?: run {
                clearPendingOAuth()
                return ConnectorOAuthCallbackResult.Failed
            }
        if (pending.expiresAt < System.currentTimeMillis() || pending.userId != userId) {
            clearPendingOAuth()
            return ConnectorOAuthCallbackResult.Failed
        }
        if (userId.isBlank() || accessToken.isBlank()) return ConnectorOAuthCallbackResult.Failed

        markOAuthBusy(provider, true)
        return try {
            if (!callback.error.isNullOrBlank() || callback.code.isNullOrBlank()) {
                ConnectorOAuthCallbackResult.Failed
            } else {
                val response = callOAuthFunction(
                    provider = provider,
                    accessToken = accessToken,
                    body = buildJsonObject {
                        put("action", "exchange")
                        put("code", callback.code)
                        put("state", callbackState)
                        put("redirect_uri", REDIRECT_URI)
                    },
                )
                val status = json.decodeFromString(ConnectorOAuthStatus.serializer(), response)
                if (!status.connected) {
                    ConnectorOAuthCallbackResult.Failed
                } else {
                    mutableState.update { current ->
                        current.copy(oauthStatus = current.oauthStatus + (provider to status))
                    }
                    cacheOAuthStatus(userId, provider, status)
                    if (enableConnectorAfterOAuth(provider, userId, accessToken)) {
                        ConnectorOAuthCallbackResult.Connected
                    } else {
                        // Keep the successful OAuth status, but make the
                        // disabled user_connector/catalog state explicit in the UI.
                        ConnectorOAuthCallbackResult.ConnectedDisabled
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ConnectorOAuthCallbackResult.Failed
        } finally {
            clearPendingOAuth()
            markOAuthBusy(provider, false)
        }
    }

    private suspend fun enableConnectorAfterOAuth(
        provider: ConnectorOAuthProvider,
        userId: String,
        accessToken: String,
    ): Boolean {
        if (mutableState.value.catalog.none { provider.matches(it) }) {
            // OAuth may finish before the screen's initial catalog fetch. Retry
            // once here so a successful sign-in is not mistaken for a missing
            // connector simply because the callback won the race.
            try {
                refresh(userId, accessToken)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The cached catalog remains available for the enablement check.
            }
        }
        return when (val plan = oauthConnectorEnablementPlan(provider, mutableState.value)) {
            OAuthConnectorEnablementPlan.Unavailable -> false
            OAuthConnectorEnablementPlan.AlreadyEnabled -> true
            is OAuthConnectorEnablementPlan.Enable -> try {
                setConnectorEnabled(plan.connectorId, true, userId, accessToken)
                mutableState.value.isEnabled(plan.connectorId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }
    }

    /** Remove the current user's server-side provider connection. */
    suspend fun disconnectOAuth(
        provider: ConnectorOAuthProvider,
        userId: String,
        accessToken: String,
    ) {
        requireConfiguredSession(userId, accessToken)
        markOAuthBusy(provider, true)
        try {
            val response = callOAuthFunction(
                provider = provider,
                accessToken = accessToken,
                body = buildJsonObject { put("action", "disconnect") },
            )
            val disconnected = json.decodeFromString(ConnectorOAuthStatus.serializer(), response)
            if (disconnected.connected) throw IOException("The provider connection could not be removed")
            mutableState.update { current ->
                current.copy(oauthStatus = current.oauthStatus + (provider to disconnected))
            }
            cacheOAuthStatus(userId, provider, disconnected)
        } finally {
            markOAuthBusy(provider, false)
        }
    }

    /** Saved header names only; values never leave this fail-closed encrypted store. */
    fun configuredHeaderNames(slug: String, headerNames: Collection<String>): Set<String> {
        requireValidSlug(slug)
        val prefs = preferences
        return headerNames.filterTo(linkedSetOf()) { name ->
            prefs.getString(headerPreferenceKey(slug, name), null)?.isNotBlank() == true
        }
    }

    /**
     * Read only the catalog-declared header fields from fail-closed encrypted
     * preferences. The returned values are transient and are never put in
     * repository state, logs, or a persisted Supabase row.
     */
    fun headerCredentials(slug: String, headerNames: Collection<String>): Map<String, String> {
        requireValidSlug(slug)
        val prefs = preferences
        return headerNames.mapNotNull { name ->
            requireValidHeaderName(name)
            prefs.getString(headerPreferenceKey(slug, name), null)
                ?.takeIf(String::isNotBlank)
                ?.let { name to it }
        }.toMap()
    }

    /** A non-secret local generation used to invalidate cached MCP tool schemas. */
    fun headerCredentialRevision(slug: String): Long {
        requireValidSlug(slug)
        return runCatching { preferences.getLong(headerRevisionKey(slug), 0L) }
            .getOrDefault(0L)
    }

    /** Persist custom MCP header values on-device only. This method makes no network request. */
    fun saveHeaderCredentials(slug: String, valuesByHeader: Map<String, String>) {
        requireValidSlug(slug)
        val prefs = preferences
        val editor = prefs.edit()
        valuesByHeader.forEach { (name, value) ->
            requireValidHeaderName(name)
            if (value.isNotBlank()) editor.putString(headerPreferenceKey(slug, name), value)
        }
        val nextRevision = runCatching { prefs.getLong(headerRevisionKey(slug), 0L) }
            .getOrDefault(0L) + 1L
        editor.putLong(headerRevisionKey(slug), nextRevision)
        check(editor.commit()) { "Encrypted connector credentials could not be saved" }
        mutableState.update { it.copy(credentialRevision = nextRevision) }
    }

    /** Delete all locally saved custom headers for one connector slug. */
    fun clearHeaderCredentials(slug: String) {
        requireValidSlug(slug)
        val prefs = preferences
        val prefix = "$HEADER_CREDENTIAL_PREFIX$slug:"
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(prefix) }.forEach(editor::remove)
        val nextRevision = runCatching { prefs.getLong(headerRevisionKey(slug), 0L) }
            .getOrDefault(0L) + 1L
        editor.putLong(headerRevisionKey(slug), nextRevision)
        check(editor.commit()) { "Encrypted connector credentials could not be cleared" }
        mutableState.update { it.copy(credentialRevision = nextRevision) }
    }

    private fun restoreToggle(connectorId: String, previous: Boolean?) {
        mutableState.update { current ->
            val rows = current.enabledByConnectorId.toMutableMap()
            if (previous == null) rows.remove(connectorId) else rows[connectorId] = previous
            current.copy(enabledByConnectorId = rows)
        }
    }

    private suspend fun fetchCatalog(accessToken: String): List<ConnectorCatalogEntry> {
        val url = restUrl("connector_catalog").newBuilder()
            .addQueryParameter("enabled", "eq.true")
            .addQueryParameter(
                "select",
                "id,slug,name,description,category,icon_url,kind,mcp_url,auth_type,header_schema,enabled,featured,sort_order,min_app_version",
            )
            .addQueryParameter("order", "sort_order.asc,name.asc")
            .build()
        val body = execute(authorizedRequest(url, accessToken).get().build())
        return json.decodeFromString(ListSerializer(ConnectorCatalogEntry.serializer()), body)
    }

    private suspend fun fetchUserConnectorRows(userId: String, accessToken: String): List<UserConnectorRow> {
        val url = restUrl("user_connectors").newBuilder()
            .addQueryParameter("user_id", "eq.$userId")
            .addQueryParameter("select", "connector_id,enabled")
            .build()
        val body = execute(authorizedRequest(url, accessToken).get().build())
        return json.decodeFromString(ListSerializer(UserConnectorRow.serializer()), body)
    }

    private suspend fun upsertUserConnector(
        userId: String,
        connectorId: String,
        enabled: Boolean,
        accessToken: String,
    ) {
        val url = restUrl("user_connectors").newBuilder()
            .addQueryParameter("on_conflict", "user_id,connector_id")
            .build()
        val body = json.encodeToString(
            UserConnectorUpsert.serializer(),
            UserConnectorUpsert(userId = userId, connectorId = connectorId, enabled = enabled),
        ).toRequestBody(JSON_MEDIA_TYPE)
        val request = authorizedRequest(url, accessToken)
            .header("Content-Type", JSON_MEDIA_TYPE.toString())
            .header("Prefer", "resolution=merge-duplicates")
            .post(body)
            .build()
        execute(request)
    }

    private suspend fun fetchOAuthStatus(
        provider: ConnectorOAuthProvider,
        accessToken: String,
    ): ConnectorOAuthStatus {
        val body = callOAuthFunction(
            provider = provider,
            accessToken = accessToken,
            body = buildJsonObject { put("action", "status") },
        )
        return json.decodeFromString(ConnectorOAuthStatus.serializer(), body)
    }

    private suspend fun callOAuthFunction(
        provider: ConnectorOAuthProvider,
        accessToken: String,
        body: JsonObject,
    ): String {
        val url = requireNotNull(projectEndpoint).newBuilder()
            .addPathSegment("functions")
            .addPathSegment("v1")
            .addPathSegment(provider.functionName)
            .build()
        val request = authorizedRequest(url, accessToken)
            .header("Content-Type", JSON_MEDIA_TYPE.toString())
            .post(json.encodeToString(JsonObject.serializer(), body).toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return execute(request)
    }

    private fun restUrl(vararg path: String): HttpUrl {
        val builder = requireNotNull(projectEndpoint).newBuilder()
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

    private suspend fun execute(request: Request): String = withContext(Dispatchers.IO) {
        httpClient.newCall(request).execute().use(::successfulBody)
    }

    private fun successfulBody(response: Response): String {
        if (!response.isSuccessful) throw IOException("Connector request failed (${response.code})")
        return response.body?.string().orEmpty()
    }

    private fun requireConfiguredSession(userId: String, accessToken: String) {
        check(isConfigured) { "Supabase is not configured" }
        require(userId.isNotBlank()) { "A signed-in user is required" }
        require(accessToken.isNotBlank()) { "A signed-in access token is required" }
    }

    private suspend fun <T> captureNetwork(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun readCachedCatalog(): List<ConnectorCatalogEntry>? =
        readPreference(KEY_CATALOG_CACHE)?.let { encoded ->
            runCatching { json.decodeFromString(ListSerializer(ConnectorCatalogEntry.serializer()), encoded) }
                .getOrNull()
        }

    private fun readCachedUserRows(userId: String): List<UserConnectorRow> =
        readPreference(userRowsCacheKey(userId))?.let { encoded ->
            runCatching { json.decodeFromString(ListSerializer(UserConnectorRow.serializer()), encoded) }
                .getOrNull()
        }.orEmpty()

    private fun readCachedOAuthStatus(userId: String): Map<ConnectorOAuthProvider, ConnectorOAuthStatus> =
        ConnectorOAuthProvider.entries.mapNotNull { provider ->
            val status = readPreference(oauthCacheKey(userId, provider))?.let { encoded ->
                runCatching { json.decodeFromString(ConnectorOAuthStatus.serializer(), encoded) }.getOrNull()
            }
            status?.let { provider to it }
        }.toMap()

    private fun cacheCatalog(rows: List<ConnectorCatalogEntry>) {
        writePreference(KEY_CATALOG_CACHE, json.encodeToString(ListSerializer(ConnectorCatalogEntry.serializer()), rows))
    }

    private fun cacheUserRows(userId: String, rows: List<UserConnectorRow>) {
        writePreference(userRowsCacheKey(userId), json.encodeToString(ListSerializer(UserConnectorRow.serializer()), rows))
    }

    private fun cacheOAuthStatus(userId: String, provider: ConnectorOAuthProvider, status: ConnectorOAuthStatus) {
        writePreference(oauthCacheKey(userId, provider), json.encodeToString(ConnectorOAuthStatus.serializer(), status))
    }

    private fun readPreference(key: String): String? = runCatching {
        preferences.getString(key, null)
    }.getOrNull()

    private fun writePreference(key: String, value: String) {
        runCatching { preferences.edit().putString(key, value).commit() }
    }

    private fun userRowsCacheKey(userId: String) = "$USER_ROWS_CACHE_PREFIX${stableKey(userId)}"

    private fun oauthCacheKey(userId: String, provider: ConnectorOAuthProvider) =
        "$OAUTH_CACHE_PREFIX${stableKey(userId)}:${provider.id}"

    private fun stableKey(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }

    private suspend fun readPendingOAuth(): PendingOAuth? = withContext(Dispatchers.IO) {
        runCatching {
            val prefs = preferences
            val provider = prefs.getString(KEY_PENDING_OAUTH_PROVIDER, null) ?: return@runCatching null
            val state = prefs.getString(KEY_PENDING_OAUTH_STATE, null) ?: return@runCatching null
            val userId = prefs.getString(KEY_PENDING_OAUTH_USER, null) ?: return@runCatching null
            PendingOAuth(
                provider = provider,
                state = state,
                userId = userId,
                expiresAt = prefs.getLong(KEY_PENDING_OAUTH_EXPIRY, 0L),
            )
        }.getOrNull()
    }

    private suspend fun clearPendingOAuth() = withContext(Dispatchers.IO) {
        runCatching {
            check(
                preferences.edit()
                    .remove(KEY_PENDING_OAUTH_PROVIDER)
                    .remove(KEY_PENDING_OAUTH_STATE)
                    .remove(KEY_PENDING_OAUTH_USER)
                    .remove(KEY_PENDING_OAUTH_EXPIRY)
                    .commit(),
            ) { "Secure OAuth state could not be cleared" }
        }
    }

    private fun markOAuthBusy(provider: ConnectorOAuthProvider, busy: Boolean) {
        mutableState.update { current ->
            val providers = current.oauthBusyProviders.toMutableSet()
            if (busy) providers += provider else providers -= provider
            current.copy(oauthBusyProviders = providers)
        }
    }

    private fun requireValidSlug(slug: String) {
        require(SLUG_PATTERN.matches(slug)) { "Invalid connector slug" }
    }

    private fun requireValidHeaderName(name: String) {
        require(HEADER_NAME_PATTERN.matches(name)) { "Invalid HTTP header name" }
    }

    private fun headerPreferenceKey(slug: String, name: String): String =
        "$HEADER_CREDENTIAL_PREFIX$slug:${name.lowercase(Locale.ROOT)}"

    private fun headerRevisionKey(slug: String): String = "$HEADER_REVISION_PREFIX$slug"

    private data class PendingOAuth(
        val provider: String,
        val state: String,
        val userId: String,
        val expiresAt: Long,
    )

    private data class RefreshResults(
        val catalog: List<ConnectorCatalogEntry>?,
        val userRows: List<UserConnectorRow>?,
        val google: ConnectorOAuthStatus?,
        val microsoft: ConnectorOAuthStatus?,
    )

    @Serializable
    private data class UserConnectorRow(
        @SerialName("connector_id") val connectorId: String,
        val enabled: Boolean,
    )

    @Serializable
    private data class UserConnectorUpsert(
        @SerialName("user_id") val userId: String,
        @SerialName("connector_id") val connectorId: String,
        val enabled: Boolean,
        /** Always empty: custom header credentials are local encrypted values, not Supabase config. */
        val config: JsonObject = JsonObject(emptyMap()),
    )

    @Serializable
    private data class OAuthStartResponse(
        @SerialName("authorization_url") val authorizationUrl: String,
        val state: String,
        @SerialName("expires_in") val expiresIn: Int = DEFAULT_OAUTH_TTL_SECONDS,
    )

    companion object {
        private const val PREFS_FILE = "trio_connector_secrets"
        private const val REDIRECT_URI = "trio://oauth/callback"
        private const val HEADER_REVISION_PREFIX = "header_revision:"
        private val instanceLock = Any()

        @Volatile
        private var instance: ConnectorsRepository? = null

        /** Shared state so chat tool discovery observes connector settings and OAuth changes. */
        fun get(context: Context): ConnectorsRepository {
            instance?.let { return it }
            return synchronized(instanceLock) {
                instance ?: ConnectorsRepository(context.applicationContext).also { instance = it }
            }
        }
        private const val DEFAULT_OAUTH_TTL_SECONDS = 600
        private const val MAX_OAUTH_TTL_SECONDS = 600
        private const val KEY_CATALOG_CACHE = "catalog_cache"
        private const val USER_ROWS_CACHE_PREFIX = "user_rows_cache:"
        private const val OAUTH_CACHE_PREFIX = "oauth_status_cache:"
        private const val HEADER_CREDENTIAL_PREFIX = "header_credential:"
        private const val KEY_PENDING_OAUTH_PROVIDER = "pending_oauth_provider"
        private const val KEY_PENDING_OAUTH_STATE = "pending_oauth_state"
        private const val KEY_PENDING_OAUTH_USER = "pending_oauth_user"
        private const val KEY_PENDING_OAUTH_EXPIRY = "pending_oauth_expiry"
        private val SLUG_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")
        private val HEADER_NAME_PATTERN = Regex("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$")
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        private val httpClient: OkHttpClient by lazy {
            NetworkHttp.client(
                NetworkHttp.DEFAULT_TAG,
                OkHttpClient.Builder()
                    .callTimeout(20, TimeUnit.SECONDS)
                    .build(),
            )
        }

        /** Called by the activity router so a connector callback is not mistaken for a Supabase Auth code. */
        internal fun isPendingOAuthCallback(context: Context, callbackState: String?): Boolean {
            val state = callbackState?.takeIf(String::isNotBlank) ?: return false
            return runCatching {
                val prefs = EncryptedPrefsFactory.secureCreate(
                    context.applicationContext,
                    PREFS_FILE,
                )
                prefs.getString(KEY_PENDING_OAUTH_STATE, null) == state &&
                    prefs.getLong(KEY_PENDING_OAUTH_EXPIRY, 0L) >= System.currentTimeMillis()
            }.getOrDefault(false)
        }
    }
}

private fun parseHeaderFields(schema: JsonArray): List<ConnectorHeaderField> {
    val seen = mutableSetOf<String>()
    return schema.mapNotNull { element ->
        val metadata = element as? JsonObject
        val name = if (metadata == null) {
            (element as? JsonPrimitive)?.contentOrNull
        } else {
            sequenceOf("name", "key", "header").mapNotNull { key ->
                (metadata[key] as? JsonPrimitive)?.contentOrNull
            }.firstOrNull()
        }?.trim()?.takeIf { it.isNotEmpty() && Regex("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$").matches(it) }
            ?: return@mapNotNull null
        if (!seen.add(name.lowercase(Locale.ROOT))) return@mapNotNull null
        val label = metadata?.let { obj ->
            sequenceOf("label", "title", "display_name").mapNotNull { key ->
                (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
            }.firstOrNull()
        }
        val description = metadata?.let { obj ->
            sequenceOf("description", "help", "hint").mapNotNull { key ->
                (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
            }.firstOrNull()
        }
        val required = (metadata?.get("required") as? JsonPrimitive)?.booleanOrNull ?: true
        ConnectorHeaderField(name = name, label = label, description = description, required = required)
    }
}
