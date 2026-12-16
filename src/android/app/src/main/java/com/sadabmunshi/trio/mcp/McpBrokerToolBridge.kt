package com.sadabmunshi.trio.mcp

import android.content.Context
import android.content.SharedPreferences
import com.sadabmunshi.trio.BuildConfig
import com.sadabmunshi.trio.auth.NumericSemVer
import com.sadabmunshi.trio.auth.TrioAuthRepository
import com.sadabmunshi.trio.connectors.ConnectorCatalogEntry
import com.sadabmunshi.trio.connectors.ConnectorOAuthProvider
import com.sadabmunshi.trio.connectors.ConnectorsRepository
import com.sadabmunshi.trio.data.model.AgentSchemaNode
import com.sadabmunshi.trio.data.model.AgentToolDefinition
import com.sadabmunshi.trio.data.model.AgentToolParam
import com.sadabmunshi.trio.logging.RemoteErrorLogReporter
import com.sadabmunshi.trio.tools.ToolExecutionResult
import com.sadabmunshi.trio.util.EncryptedPrefsFactory
import com.sadabmunshi.trio.network.NetworkHttp
import io.github.jan.supabase.auth.status.SessionStatus
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** A pending or completed external-write confirmation attached to its tool-use block. */
enum class McpApprovalState { WAITING, APPROVED, CANCELLED, TIMED_OUT }

data class McpApprovalCard(
    val toolCallId: String,
    val connectorName: String,
    val connectorSlug: String,
    val remoteToolName: String,
    val argumentsPretty: String,
    val state: McpApprovalState,
)

private enum class McpApprovalDecision { APPROVED, CANCELLED, TIMED_OUT }

/**
 * Adapts the authenticated Supabase `mcp-broker` contract into Trio's existing
 * provider-neutral agent tool registry. Connector credentials are read from
 * fail-closed encrypted storage only for the duration of a request; tool schemas
 * (which contain no credentials) may be cached separately.
 */
class McpBrokerToolBridge(context: Context) {
    private val appContext = context.applicationContext
    private val connectors = ConnectorsRepository.get(appContext)
    private val authRepository: TrioAuthRepository? = runCatching {
        TrioAuthRepository.get(appContext)
    }.getOrNull()
    private val projectUrl = BuildConfig.SUPABASE_URL.trim().trimEnd('/').toHttpUrlOrNull()
    private val publishableKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim()
    private val cachePreferences: SharedPreferences? = runCatching {
        EncryptedPrefsFactory.secureCreate(appContext, PREFS_FILE)
    }.getOrNull()

    private val cacheLock = Any()
    @Volatile private var activeUserId: String? = null
    @Volatile private var stateFingerprint: String? = null
    @Volatile private var lastConnectorRefreshMs: Long = 0L
    @Volatile private var cachedTools: List<McpBrokerTool> = emptyList()
    private val pendingApprovals = ConcurrentHashMap<String, CompletableDeferred<McpApprovalDecision>>()
    private val mutableApprovalCards = MutableStateFlow<Map<String, McpApprovalCard>>(emptyMap())

    /** UI-only approval state, keyed by the provider's tool-use id. */
    val approvalCards: StateFlow<Map<String, McpApprovalCard>> = mutableApprovalCards.asStateFlow()

    /** Definitions are read by the existing agent loop alongside local tools. */
    fun toolDefinitions(): List<AgentToolDefinition> {
        val userId = currentSession()?.userId
        if (userId.isNullOrBlank() || userId != activeUserId) {
            clearDiscoveredTools()
            return emptyList()
        }
        invalidateIfConnectorStateChanged(userId)
        return cachedTools.map { it.definition }
    }

    /**
     * Refresh the catalog state and discover/cached tool schemas before each
     * interactive model request. The remote schema cache is keyed by the
     * connector/OAuth/header-credential generation, so state changes cannot
     * leave stale tools in the model's next request.
     */
    suspend fun prepareForTurn() {
        if (!isConfigured()) {
            clearDiscoveredTools()
            return
        }
        val session = currentSession()
        if (session == null) {
            clearDiscoveredTools()
            return
        }
        if (activeUserId != session.userId) {
            synchronized(cacheLock) {
                activeUserId = session.userId
                stateFingerprint = null
                cachedTools = emptyList()
                lastConnectorRefreshMs = 0L
            }
            connectors.restoreCachedState(session.userId)
        }

        val now = System.currentTimeMillis()
        if (now - lastConnectorRefreshMs >= CONNECTOR_REFRESH_INTERVAL_MS || connectors.state.value.catalog.isEmpty()) {
            withTimeoutOrNull(CONNECTOR_REFRESH_TIMEOUT_MS) {
                connectors.refresh(session.userId, session.accessToken)
            }
            lastConnectorRefreshMs = System.currentTimeMillis()
        }

        val snapshot = connectors.state.value
        val fingerprint = connectorStateFingerprint(session.userId, snapshot)
        val changed = synchronized(cacheLock) {
            if (stateFingerprint == fingerprint && cachedTools.isNotEmpty()) {
                false
            } else {
                stateFingerprint = fingerprint
                cachedTools = emptyList()
                true
            }
        }
        if (!changed) return

        val eligible = eligibleConnectors(snapshot)
        if (eligible.isEmpty()) return
        val discovered = coroutineScope {
            eligible.map { connector ->
                async(Dispatchers.IO) {
                    discoverConnectorTools(
                        userId = session.userId,
                        accessToken = session.accessToken,
                        connector = connector,
                        fingerprint = fingerprint,
                        state = snapshot,
                    )
                }
            }.flatMap { it.await() }
        }
        synchronized(cacheLock) {
            // Do not publish a discovery result if a connector changed while
            // the parallel list_tools requests were in flight.
            if (connectorStateFingerprint(session.userId, connectors.state.value) == fingerprint) {
                cachedTools = discovered.distinctBy { it.definition.name }
            }
        }
    }

    /** Called by the inline chat card. Stale or already-settled buttons are ignored. */
    fun resolveApproval(toolCallId: String, approve: Boolean) {
        val card = mutableApprovalCards.value[toolCallId] ?: return
        if (card.state != McpApprovalState.WAITING) return
        val decision = if (approve) McpApprovalDecision.APPROVED else McpApprovalDecision.CANCELLED
        updateApprovalCard(card.copy(state = if (approve) McpApprovalState.APPROVED else McpApprovalState.CANCELLED))
        pendingApprovals[toolCallId]?.complete(decision)
    }

    /** Execute a discovered connector tool. Write-like calls pause before any broker request. */
    suspend fun execute(toolName: String, arguments: JSONObject, toolCallId: String): ToolExecutionResult {
        val binding = cachedTools.firstOrNull { it.definition.name == toolName }
            ?: return ToolExecutionResult("MCP tool unavailable. Refresh connectors and try again.", false)
        val initialSession = currentSession()
            ?: return ToolExecutionResult("A signed-in Trio Cloud session is required for MCP tools.", false)
        if (initialSession.userId != activeUserId || !connectorIsCurrentlyUsable(binding)) {
            return ToolExecutionResult("This connector is no longer enabled or connected.", false)
        }

        if (binding.requiresApproval) {
            val decision = awaitApproval(binding, arguments, toolCallId)
            when (decision) {
                McpApprovalDecision.CANCELLED -> return ToolExecutionResult(
                    output = "Cancelled by the user. No network request was made.",
                    success = false,
                    toolTitle = binding.displayTitle,
                )
                McpApprovalDecision.TIMED_OUT -> return ToolExecutionResult(
                    output = "Approval was not received in time. No network request was made.",
                    success = false,
                    toolTitle = binding.displayTitle,
                )
                McpApprovalDecision.APPROVED -> Unit
            }
        }

        // Resolve credentials again after approval: use the latest auth bearer
        // and the encrypted header values that are current at execution time.
        val session = currentSession()
        if (session == null || session.userId != initialSession.userId || !connectorIsCurrentlyUsable(binding)) {
            return ToolExecutionResult(
                output = "The account or connector changed before the request was sent. No network request was made.",
                success = false,
                toolTitle = binding.displayTitle,
            )
        }
        val connector = connectors.state.value.catalog.firstOrNull { it.slug == binding.connector.slug }
            ?: return ToolExecutionResult("This connector is no longer available.", false, toolTitle = binding.displayTitle)
        val requestArguments = JSONObject(arguments.toString())
        if (binding.injectConfirmed) requestArguments.put("confirmed", true)
        val customHeaders = try {
            headersFor(connector)
        } catch (_: Exception) {
            return ToolExecutionResult(
                output = "Connector credentials are unavailable in secure storage. No network request was made.",
                success = false,
                toolTitle = binding.displayTitle,
            )
        }

        return try {
            val response = brokerRequest(
                session = session,
                connector = connector,
                action = "call_tool",
                toolName = binding.remoteToolName,
                arguments = requestArguments,
                customHeaders = customHeaders,
                confirmed = binding.requiresApproval,
            )
            val result = response.optJSONObject("result") ?: response
            val output = result.toString().take(MAX_TOOL_RESULT_CHARS).let { text ->
                if (result.toString().length > MAX_TOOL_RESULT_CHARS) "$text\n[Result truncated by Trio.]" else text
            }
            ToolExecutionResult(
                output = output,
                success = !result.optBoolean("isError", false),
                toolTitle = binding.displayTitle,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: BrokerRequestFailure) {
            RemoteErrorLogReporter.report(
                context = appContext,
                mode = "mcp",
                connectorUsed = binding.connector.slug,
                errorSummary = "MCP broker call failed${failure.statusCode?.let { " with HTTP $it" } ?: ""}.",
            )
            ToolExecutionResult(
                output = "MCP broker request failed${failure.statusCode?.let { " (HTTP $it)" } ?: ""}.",
                success = false,
                toolTitle = binding.displayTitle,
            )
        } catch (_: Exception) {
            RemoteErrorLogReporter.report(
                context = appContext,
                mode = "mcp",
                connectorUsed = binding.connector.slug,
                errorSummary = "MCP broker call failed before a connector response was received.",
            )
            ToolExecutionResult("MCP broker request failed. No connector response was received.", false, toolTitle = binding.displayTitle)
        }
    }

    private suspend fun awaitApproval(
        binding: McpBrokerTool,
        arguments: JSONObject,
        toolCallId: String,
    ): McpApprovalDecision {
        val deferred = CompletableDeferred<McpApprovalDecision>()
        if (pendingApprovals.putIfAbsent(toolCallId, deferred) != null) {
            return McpApprovalDecision.CANCELLED
        }
        val pretty = runCatching { JSONObject(arguments.toString()).toString(2) }
            .getOrElse { arguments.toString() }
            .take(MAX_APPROVAL_ARGUMENT_CHARS)
        updateApprovalCard(
            McpApprovalCard(
                toolCallId = toolCallId,
                connectorName = binding.connector.name,
                connectorSlug = binding.connector.slug,
                remoteToolName = binding.remoteToolName,
                argumentsPretty = pretty,
                state = McpApprovalState.WAITING,
            ),
        )
        return try {
            withTimeout(APPROVAL_TIMEOUT_MS) { deferred.await() }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            updateApprovalState(toolCallId, McpApprovalState.TIMED_OUT)
            McpApprovalDecision.TIMED_OUT
        } catch (cancelled: CancellationException) {
            updateApprovalState(toolCallId, McpApprovalState.CANCELLED)
            throw cancelled
        } finally {
            pendingApprovals.remove(toolCallId, deferred)
        }
    }

    private fun updateApprovalState(toolCallId: String, state: McpApprovalState) {
        mutableApprovalCards.update { current ->
            val card = current[toolCallId] ?: return@update current
            current + (toolCallId to card.copy(state = state))
        }
    }

    private fun updateApprovalCard(card: McpApprovalCard) {
        mutableApprovalCards.update { current ->
            val next = LinkedHashMap(current)
            next[card.toolCallId] = card
            if (next.size > MAX_RETAINED_APPROVAL_CARDS) {
                val remove = next.values.firstOrNull { it.state != McpApprovalState.WAITING }
                if (remove != null) next.remove(remove.toolCallId)
            }
            next
        }
    }

    private fun connectorIsCurrentlyUsable(binding: McpBrokerTool): Boolean {
        val current = connectors.state.value
        val connector = current.catalog.firstOrNull { it.id == binding.connector.id } ?: return false
        if (!connector.enabled || !current.isEnabled(connector.id)) return false
        return when (connector.kind) {
            "builtin_google" -> connector.slug == "google-workspace" &&
                current.connection(ConnectorOAuthProvider.GOOGLE).connected
            "builtin_microsoft" -> connector.slug == "microsoft-365" &&
                current.connection(ConnectorOAuthProvider.MICROSOFT).connected
            "mcp_remote" -> hasCompleteHeaderCredentials(connector)
            else -> false
        }
    }

    private fun eligibleConnectors(state: com.sadabmunshi.trio.connectors.ConnectorsUiState): List<ConnectorCatalogEntry> =
        state.catalog.filter { connector ->
            if (!connector.enabled || !state.isEnabled(connector.id)) return@filter false
            val minimum = connector.minAppVersion?.takeIf(String::isNotBlank)
            if (minimum != null && NumericSemVer.isBelowMinimum(BuildConfig.VERSION_NAME, minimum)) return@filter false
            when (connector.kind) {
                "builtin_google" -> connector.slug == "google-workspace" &&
                    state.connection(ConnectorOAuthProvider.GOOGLE).connected
                "builtin_microsoft" -> connector.slug == "microsoft-365" &&
                    state.connection(ConnectorOAuthProvider.MICROSOFT).connected
                "mcp_remote" -> connector.authType in SUPPORTED_REMOTE_AUTH_TYPES && hasCompleteHeaderCredentials(connector)
                // builtin_local stays in Trio's local registry; it is not an
                // mcp-broker connector kind.
                else -> false
            }
        }

    private fun hasCompleteHeaderCredentials(connector: ConnectorCatalogEntry): Boolean {
        if (connector.authType !in setOf("header", "bearer")) return connector.authType == "none"
        val fields = connector.headerFields
        if (connector.authType in setOf("header", "bearer") && fields.isEmpty()) return false
        val configured = connectors.configuredHeaderNames(connector.slug, fields.map { it.name })
        return fields.filter { it.required }.all { it.name in configured }
    }

    private fun headersFor(connector: ConnectorCatalogEntry): Map<String, String> =
        if (connector.kind == "mcp_remote") {
            connectors.headerCredentials(connector.slug, connector.headerFields.map { it.name })
        } else {
            emptyMap()
        }

    private suspend fun discoverConnectorTools(
        userId: String,
        accessToken: String,
        connector: ConnectorCatalogEntry,
        fingerprint: String,
        state: com.sadabmunshi.trio.connectors.ConnectorsUiState,
    ): List<McpBrokerTool> {
        val cached = readSchemaCache(userId, connector, fingerprint)
        if (cached != null && System.currentTimeMillis() - cached.first < SCHEMA_CACHE_TTL_MS) {
            return parseTools(connector, cached.second)
        }
        val token = accessToken.takeIf(String::isNotBlank) ?: return cached?.let { parseTools(connector, it.second) }.orEmpty()
        return try {
            val response = brokerRequest(
                session = BrokerSession(userId, token),
                connector = connector,
                action = "list_tools",
                customHeaders = headersFor(connector),
            )
            if (response.has("connected") && !response.optBoolean("connected", false)) return emptyList()
            val tools = response.optJSONArray("tools") ?: return emptyList()
            writeSchemaCache(userId, connector, fingerprint, tools)
            parseTools(connector, tools)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep the last known schema available offline. Calls are still
            // authenticated and re-validated by the broker when executed.
            cached?.let { parseTools(connector, it.second) }.orEmpty()
        }
    }

    private fun parseTools(connector: ConnectorCatalogEntry, tools: JSONArray): List<McpBrokerTool> =
        buildList {
            for (index in 0 until minOf(tools.length(), MAX_TOOLS_PER_CONNECTOR)) {
                val raw = tools.optJSONObject(index) ?: continue
                val remoteName = raw.optString("name").trim()
                    .takeIf { TOOL_NAME_PATTERN.matches(it) } ?: continue
                val schema = raw.optJSONObject("inputSchema")
                    ?: raw.optJSONObject("input_schema")
                    ?: JSONObject().put("type", "object")
                val definition = toolDefinition(connector, remoteName, raw, schema)
                val explicitlyRequiresApproval = raw.optBoolean("requires_approval", false)
                val annotations = raw.optJSONObject("annotations")
                val hasMutationName = MUTATION_HINT.containsMatchIn(
                    "$remoteName ${raw.optString("description")}",
                )
                val isReadOnly = annotations?.optBoolean("readOnlyHint", false) == true
                val isBuiltinReadOnly = connector.kind in BUILTIN_KINDS &&
                    remoteName in BUILTIN_READ_ONLY_TOOLS
                val approval = explicitlyRequiresApproval || annotations?.optBoolean("destructiveHint", false) == true ||
                    hasMutationName || when (connector.kind) {
                        "mcp_remote" -> !isReadOnly
                        else -> !isBuiltinReadOnly
                    }
                add(
                    McpBrokerTool(
                        definition = definition,
                        connector = connector,
                        remoteToolName = remoteName,
                        requiresApproval = approval,
                        injectConfirmed = connector.kind in BUILTIN_KINDS && explicitlyRequiresApproval &&
                            schema.optJSONObject("properties")?.has("confirmed") == true,
                    ),
                )
            }
        }

    private fun toolDefinition(
        connector: ConnectorCatalogEntry,
        remoteName: String,
        raw: JSONObject,
        inputSchema: JSONObject,
    ): AgentToolDefinition {
        val safeName = modelToolName(connector.slug, remoteName)
        val properties = inputSchema.optJSONObject("properties") ?: JSONObject()
        val parameters = linkedMapOf<String, AgentToolParam>()
        val keys = properties.keys()
        while (keys.hasNext() && parameters.size < MAX_SCHEMA_PROPERTIES) {
            val name = keys.next().takeIf(String::isNotBlank) ?: continue
            val property = properties.optJSONObject(name) ?: continue
            val description = property.optString("description").takeIf(String::isNotBlank).orEmpty()
            val node = schemaNode(property, description)
            parameters[name] = AgentToolParam(
                type = schemaType(node),
                description = description,
                schema = node,
            )
        }
        val requiredJson = inputSchema.optJSONArray("required") ?: JSONArray()
        val required = (0 until requiredJson.length())
            .mapNotNull { requiredJson.optString(it).takeIf(parameters::containsKey) }
        val description = raw.optString("description")
            .take(MAX_SCHEMA_DESCRIPTION_CHARS)
            .ifBlank { "Tool provided by ${connector.name}." }
        val approvalNote = " Changes to external data require your approval in the chat."
        val annotatedDescription = if (requiresApprovalDescription(connector, raw, remoteName)) {
            "$description$approvalNote"
        } else {
            description
        }
        return AgentToolDefinition(
            name = safeName,
            description = "${connector.name}: $annotatedDescription".take(MAX_SCHEMA_DESCRIPTION_CHARS),
            parameters = parameters,
            required = required,
        )
    }

    private fun requiresApprovalDescription(
        connector: ConnectorCatalogEntry,
        raw: JSONObject,
        remoteName: String,
    ): Boolean {
        val annotations = raw.optJSONObject("annotations")
        return raw.optBoolean("requires_approval", false) ||
            annotations?.optBoolean("destructiveHint", false) == true ||
            MUTATION_HINT.containsMatchIn("$remoteName ${raw.optString("description")}") ||
            (connector.kind == "mcp_remote" && annotations?.optBoolean("readOnlyHint", false) != true) ||
            (connector.kind in BUILTIN_KINDS && remoteName !in BUILTIN_READ_ONLY_TOOLS)
    }

    private fun schemaNode(schema: JSONObject, description: String?): AgentSchemaNode {
        val typeValue = schema.opt("type")
        val type = when (typeValue) {
            is JSONArray -> (0 until typeValue.length()).map { typeValue.optString(it) }
                .firstOrNull { it != "null" }.orEmpty()
            else -> typeValue?.toString().orEmpty()
        }
        return when (type) {
            "string" -> {
                val values = schema.optJSONArray("enum")?.let { array ->
                    (0 until array.length()).map { array.optString(it) }.filter(String::isNotBlank)
                }?.takeIf { it.isNotEmpty() }
                AgentSchemaNode.Str(description, values)
            }
            "integer" -> AgentSchemaNode.Integer(description)
            "number" -> AgentSchemaNode.Number(description)
            "boolean" -> AgentSchemaNode.Bool(description)
            "array" -> {
                val itemSchema = schema.optJSONObject("items") ?: JSONObject().put("type", "string")
                AgentSchemaNode.Arr(
                    description = description,
                    items = schemaNode(itemSchema, itemSchema.optString("description").takeIf(String::isNotBlank)),
                    minItems = schema.optInt("minItems").takeIf { schema.has("minItems") },
                    maxItems = schema.optInt("maxItems").takeIf { schema.has("maxItems") },
                )
            }
            "object" -> {
                val properties = schema.optJSONObject("properties") ?: JSONObject()
                val requiredJson = schema.optJSONArray("required") ?: JSONArray()
                val required = (0 until requiredJson.length()).map { requiredJson.optString(it) }
                val members = buildList {
                    val names = properties.keys()
                    while (names.hasNext() && size < MAX_SCHEMA_PROPERTIES) {
                        val name = names.next()
                        val child = properties.optJSONObject(name) ?: continue
                        add(name to schemaNode(child, child.optString("description").takeIf(String::isNotBlank)))
                    }
                }
                AgentSchemaNode.Obj(description, members, required.filter { requiredName -> members.any { it.first == requiredName } })
            }
            else -> AgentSchemaNode.Str(description ?: "JSON value supplied to the remote MCP tool.")
        }
    }

    private fun schemaType(node: AgentSchemaNode): String = when (node) {
        is AgentSchemaNode.Str -> "string"
        is AgentSchemaNode.Integer -> "integer"
        is AgentSchemaNode.Number -> "number"
        is AgentSchemaNode.Bool -> "boolean"
        is AgentSchemaNode.Arr -> "array"
        is AgentSchemaNode.Obj -> "object"
    }

    private suspend fun brokerRequest(
        session: BrokerSession,
        connector: ConnectorCatalogEntry,
        action: String,
        toolName: String? = null,
        arguments: JSONObject = JSONObject(),
        customHeaders: Map<String, String> = emptyMap(),
        confirmed: Boolean = false,
    ): JSONObject {
        val endpoint = projectUrl ?: throw BrokerRequestFailure(null)
        if (publishableKey.isBlank() || session.accessToken.isBlank()) throw BrokerRequestFailure(401)
        val url = endpoint.newBuilder()
            .addPathSegment("functions")
            .addPathSegment("v1")
            .addPathSegment("mcp-broker")
            .build()
        val payload = JSONObject()
            .put("action", action)
            .put("connector_slug", connector.slug)
        if (toolName != null) payload.put("tool_name", toolName)
        if (action == "call_tool") {
            payload.put("arguments", arguments)
            payload.put("confirmed", confirmed)
        }
        if (connector.kind == "mcp_remote" && customHeaders.isNotEmpty()) {
            payload.put("headers", JSONObject(customHeaders))
        }
        val request = Request.Builder()
            .url(url)
            .header("apikey", publishableKey)
            .header("Authorization", "Bearer ${session.accessToken}")
            .header("Accept", "application/json")
            .header("Content-Type", JSON_MEDIA_TYPE.toString())
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return withContext(Dispatchers.IO) {
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw BrokerRequestFailure(response.code)
                runCatching { JSONObject(body) }.getOrElse { throw BrokerRequestFailure(response.code) }
            }
        }
    }

    private fun readSchemaCache(
        userId: String,
        connector: ConnectorCatalogEntry,
        fingerprint: String,
    ): Pair<Long, JSONArray>? {
        val raw = runCatching { cachePreferences?.getString(schemaCacheKey(userId, connector, fingerprint), null) }
            .getOrNull() ?: return null
        return runCatching {
            val record = JSONObject(raw)
            val tools = record.optJSONArray("tools") ?: return@runCatching null
            record.optLong("cached_at") to tools
        }.getOrNull()
    }

    private fun writeSchemaCache(
        userId: String,
        connector: ConnectorCatalogEntry,
        fingerprint: String,
        tools: JSONArray,
    ) {
        if (tools.toString().length > MAX_SCHEMA_CACHE_CHARS) return
        val encoded = JSONObject()
            .put("cached_at", System.currentTimeMillis())
            .put("tools", tools)
            .toString()
        runCatching {
            cachePreferences?.edit()
                ?.putString(schemaCacheKey(userId, connector, fingerprint), encoded)
                ?.apply()
        }
    }

    private fun schemaCacheKey(userId: String, connector: ConnectorCatalogEntry, fingerprint: String): String =
        "$SCHEMA_CACHE_PREFIX${sha256("$userId|$fingerprint|${connector.id}|${connector.slug}").take(40)}"

    private fun connectorStateFingerprint(
        userId: String,
        state: com.sadabmunshi.trio.connectors.ConnectorsUiState,
    ): String {
        val serialized = buildString {
            append(userId).append('|')
            state.catalog.sortedBy { it.slug }.forEach { connector ->
                append(connector.id).append(':').append(connector.slug).append(':')
                    .append(connector.kind).append(':').append(connector.authType).append(':')
                    .append(connector.mcpUrl.orEmpty()).append(':').append(connector.enabled).append(':')
                    .append(state.isEnabled(connector.id)).append(':')
                    .append(connector.headerSchema.toString()).append(':')
                    .append(connectors.headerCredentialRevision(connector.slug)).append('|')
            }
            state.oauthStatus.toSortedMap(compareBy { it.id }).forEach { (provider, status) ->
                append(provider.id).append(':').append(status.connected).append(':')
                    .append(status.expiresAt.orEmpty()).append('|')
            }
        }
        return sha256(serialized)
    }

    private fun invalidateIfConnectorStateChanged(userId: String) {
        val fingerprint = connectorStateFingerprint(userId, connectors.state.value)
        synchronized(cacheLock) {
            if (stateFingerprint != fingerprint) {
                stateFingerprint = fingerprint
                cachedTools = emptyList()
            }
        }
    }

    private fun currentSession(): BrokerSession? {
        val session = (authRepository?.sessionStatus?.value as? SessionStatus.Authenticated)?.session ?: return null
        val userId = session.user?.id?.takeIf(String::isNotBlank) ?: return null
        val token = session.accessToken.takeIf(String::isNotBlank) ?: return null
        return BrokerSession(userId, token)
    }

    private fun isConfigured(): Boolean = connectors.isConfigured && projectUrl != null && publishableKey.isNotBlank()

    private fun clearDiscoveredTools() {
        synchronized(cacheLock) {
            activeUserId = null
            stateFingerprint = null
            cachedTools = emptyList()
            lastConnectorRefreshMs = 0L
        }
    }

    private fun modelToolName(slug: String, remoteName: String): String {
        val safeSlug = slug.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").trim('_').take(12).ifBlank { "connector" }
        val safeTool = remoteName.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").trim('_').take(30).ifBlank { "tool" }
        val prefix = "mcp_${safeSlug}_${safeTool}"
        return "${prefix.take(54)}_${sha256("$slug/$remoteName").take(8)}"
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }

    private data class BrokerSession(val userId: String, val accessToken: String)

    private data class McpBrokerTool(
        val definition: AgentToolDefinition,
        val connector: ConnectorCatalogEntry,
        val remoteToolName: String,
        val requiresApproval: Boolean,
        val injectConfirmed: Boolean,
    ) {
        val displayTitle: String get() = "${connector.name} · $remoteToolName"
    }

    private class BrokerRequestFailure(val statusCode: Int?) : IOException("MCP broker request failed")

    companion object {
        const val TOOL_NAME_PREFIX = "mcp_"
        private const val PREFS_FILE = "trio_mcp_schema_cache"
        private const val SCHEMA_CACHE_PREFIX = "tools_cache:"
        private const val CONNECTOR_REFRESH_INTERVAL_MS = 90_000L
        private const val CONNECTOR_REFRESH_TIMEOUT_MS = 24_000L
        private const val SCHEMA_CACHE_TTL_MS = 15 * 60 * 1_000L
        private const val APPROVAL_TIMEOUT_MS = 5 * 60 * 1_000L
        private const val MAX_APPROVAL_ARGUMENT_CHARS = 3_000
        private const val MAX_RETAINED_APPROVAL_CARDS = 100
        private const val MAX_TOOL_RESULT_CHARS = 60_000
        private const val MAX_SCHEMA_CACHE_CHARS = 300_000
        private const val MAX_SCHEMA_DESCRIPTION_CHARS = 2_000
        private const val MAX_SCHEMA_PROPERTIES = 64
        private const val MAX_TOOLS_PER_CONNECTOR = 40
        private val TOOL_NAME_PATTERN = Regex("^[A-Za-z0-9_.-]{1,128}$")
        private val MUTATION_HINT = Regex(
            "(^|[^a-z])(write|create|update|delete|remove|send|submit|post|put|patch|modify|edit|move|rename|upload|insert|execute|run|share|publish|forward|invite|archive|restore|cancel)([^a-z]|$)",
            RegexOption.IGNORE_CASE,
        )
        private val BUILTIN_KINDS = setOf("builtin_google", "builtin_microsoft")
        private val BUILTIN_READ_ONLY_TOOLS = setOf(
            "drive_search", "sheets_read_range", "gmail_search", "calendar_list_events",
            "onedrive_search", "excel_read_range", "outlook_search",
        )
        private val SUPPORTED_REMOTE_AUTH_TYPES = setOf("none", "header", "bearer")
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val httpClient: OkHttpClient by lazy {
            NetworkHttp.client(
                NetworkHttp.DEFAULT_TAG,
                OkHttpClient.Builder()
                    // A remote tool call re-checks tools/list before its execution.
                    .callTimeout(55, TimeUnit.SECONDS)
                    .build(),
            )
        }
    }
}
