package com.sadabmunshi.trio.mcp

import android.content.Context
import android.content.SharedPreferences
import com.sadabmunshi.trio.BuildConfig
import com.sadabmunshi.trio.auth.NumericSemVer
import com.sadabmunshi.trio.auth.TrioAuthRepository
import com.sadabmunshi.trio.connectors.ConnectorCatalogEntry
import com.sadabmunshi.trio.connectors.ConnectorOAuthProvider
import com.sadabmunshi.trio.connectors.ConnectorsRepository
import com.sadabmunshi.trio.connectors.ConnectorsUiState
import com.sadabmunshi.trio.data.model.AgentSchemaNode
import com.sadabmunshi.trio.data.repository.MCPRepository
import com.sadabmunshi.trio.data.model.AgentToolDefinition
import com.sadabmunshi.trio.data.model.AgentToolParam
import com.sadabmunshi.trio.logging.RemoteErrorLogReporter
import com.sadabmunshi.trio.tools.FileEditTool
import com.sadabmunshi.trio.tools.FileReadTool
import com.sadabmunshi.trio.tools.FileWriteTool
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
class McpBrokerToolBridge(
    context: Context,
    private val localMcpRepository: MCPRepository? = null,
) {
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
    @Volatile private var lastBrowseDiscoveryMs: Long = 0L
    @Volatile private var cachedTools: List<McpBrokerTool> = emptyList()
    @Volatile private var cachedLocalTools: List<McpBrokerTool> = emptyList()
    @Volatile private var cachedBrowseStatuses: List<McpConnectorRuntimeStatus> = emptyList()
    @Volatile private var cachedLocalStatuses: List<McpConnectorRuntimeStatus> = emptyList()
    private val localDiscoveryCache = mutableMapOf<String, LocalDiscoveryCache>()
    private val mutableRuntimeStatuses = MutableStateFlow<List<McpConnectorRuntimeStatus>>(emptyList())
    private val pendingApprovals = ConcurrentHashMap<String, CompletableDeferred<McpApprovalDecision>>()
    private val mutableApprovalCards = MutableStateFlow<Map<String, McpApprovalCard>>(emptyMap())

    /** UI-only approval state, keyed by the provider's tool-use id. */
    val approvalCards: StateFlow<Map<String, McpApprovalCard>> = mutableApprovalCards.asStateFlow()

    /** Live, sanitized status for manual MCP servers and Browse Connectors. */
    val runtimeStatuses: StateFlow<List<McpConnectorRuntimeStatus>> = mutableRuntimeStatuses.asStateFlow()

    /** Definitions are read by the existing agent loop alongside local tools. */
    fun toolDefinitions(): List<AgentToolDefinition> {
        val userId = currentSession()?.userId
        if (userId.isNullOrBlank() || userId != activeUserId) {
            clearBrowseDiscoveredTools()
        } else {
            invalidateIfConnectorStateChanged(userId)
        }
        val discovered = synchronized(cacheLock) { cachedLocalTools + cachedTools }
        return listOf(statusToolDefinition()) + discovered.map { it.definition }
    }

    /**
     * Discover both local/manual MCP servers and cloud Browse Connectors before
     * an interactive request. Local servers do not depend on Supabase Auth or
     * public configuration; that keeps the original local-only mode intact.
     */
    internal suspend fun prepareForTurn(
        localServers: List<LocalMcpServerDescriptor>,
        localToolLister: suspend (LocalMcpServerDescriptor) -> LocalMcpCliBridge.ProcessResult,
        forceRefresh: Boolean = false,
    ) {
        val localStatuses = prepareLocalServers(localServers, localToolLister, forceRefresh)
        val browseStatuses = prepareBrowseConnectors(forceRefresh)
        val statuses = (localStatuses + browseStatuses)
            .sortedWith(compareBy<McpConnectorRuntimeStatus> { it.source }.thenBy { it.displayName.lowercase(Locale.ROOT) })
        mutableRuntimeStatuses.value = statuses
    }

    /** Prompt suffix appended after discovery so the schemas and status agree for this request. */
    fun runtimePromptFragment(): String = buildString {
        append("MCP Connector Status (live for this request):\n")
        val statuses = runtimeStatuses.value
        if (statuses.isEmpty()) {
            append("- No manual MCP servers or Browse Connectors are currently configured for this request.\n")
        } else {
            statuses.take(MAX_STATUS_LINES).forEach { append(it.promptLine()).append('\n') }
            if (statuses.size > MAX_STATUS_LINES) {
                append("- ").append(statuses.size - MAX_STATUS_LINES).append(" additional connector status row(s) omitted.\n")
            }
        }
        append("Ready rows may use a recent schema cache; rows with a list-tools failure can still register their cached schemas, but execution rechecks the connector. One connector's list-tools error is not an empty global MCP catalog.")
    }

    fun statusReport(filter: String = ""): String {
        val cleanFilter = filter.trim()
        val statuses = runtimeStatuses.value.filter { status ->
            cleanFilter.isBlank() || status.slug.contains(cleanFilter, ignoreCase = true) ||
                status.displayName.contains(cleanFilter, ignoreCase = true)
        }
        if (statuses.isEmpty()) return if (cleanFilter.isBlank()) {
            "No manual MCP servers or Browse Connectors are currently configured."
        } else {
            "No MCP connector matched the requested filter."
        }
        return statuses.joinToString("\n") { it.promptLine() }.take(MAX_STATUS_REPORT_CHARS)
    }

    private fun statusToolDefinition(): AgentToolDefinition = AgentToolDefinition(
        name = STATUS_TOOL_NAME,
        description = "List and check the live status of manual MCP servers and Browse Connectors. Set refresh=true to repeat tools/list checks before reporting. This is read-only.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "A concise 5-10 word summary shown in the chat."),
            "connector" to AgentToolParam("string", "Optional connector name or slug to filter the status list."),
            "refresh" to AgentToolParam("boolean", "When true, refresh the catalog and re-check enabled connector tool lists."),
        ),
        required = listOf("tool_title"),
        propertyOrdering = listOf("tool_title", "connector", "refresh"),
    )

    private suspend fun prepareLocalServers(
        servers: List<LocalMcpServerDescriptor>,
        localToolLister: suspend (LocalMcpServerDescriptor) -> LocalMcpCliBridge.ProcessResult,
        forceRefresh: Boolean,
    ): List<McpConnectorRuntimeStatus> {
        val now = System.currentTimeMillis()
        val names = servers.mapTo(linkedSetOf()) { it.name }
        synchronized(cacheLock) {
            localDiscoveryCache.keys.retainAll(names)
        }

        val statuses = mutableListOf<McpConnectorRuntimeStatus>()
        val pending = mutableListOf<Pair<LocalMcpServerDescriptor, LocalDiscoveryCache?>>()
        for (server in servers) {
            if (!server.enabled) {
                statuses += McpConnectorRuntimeStatus(
                    source = "Manual MCP",
                    slug = server.name,
                    displayName = server.name,
                    state = "disabled for this chat",
                )
                continue
            }
            val cached = synchronized(cacheLock) { localDiscoveryCache[server.name] }
            val sameConfig = cached?.fingerprint == server.fingerprint
            val cacheFresh = sameConfig && now - cached!!.lastAttemptMs < LOCAL_TOOL_REFRESH_INTERVAL_MS
            if (!forceRefresh && cacheFresh) {
                statuses += cached.status
            } else {
                pending += server to cached?.takeIf { sameConfig }
            }
        }

        val discovered = coroutineScope {
            pending.map { (server, cached) ->
                async(Dispatchers.IO) {
                    val attemptedAt = System.currentTimeMillis()
                    val result = try {
                        LocalMcpCliBridge.parseToolList(localToolLister(server))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        LocalMcpCliBridge.ToolListResult(null, "CLI_ERROR")
                    }
                    val tools = result.tools?.let {
                        runCatching {
                            parseTools(
                                connector = null,
                                localServerName = server.name,
                                source = McpRuntimeToolSource.MANUAL_LOCAL,
                                tools = it,
                                localFingerprint = server.fingerprint,
                            )
                        }.getOrDefault(emptyList())
                    }
                    val retained = tools ?: cached?.tools.orEmpty()
                    val status = if (tools != null) {
                        McpConnectorRuntimeStatus(
                            source = "Manual MCP",
                            slug = server.name,
                            displayName = server.name,
                            state = McpConnectorRuntimeStatus.STATE_READY,
                            toolCount = tools.size,
                        )
                    } else {
                        McpConnectorRuntimeStatus(
                            source = "Manual MCP",
                            slug = server.name,
                            displayName = server.name,
                            state = "list-tools failed",
                            toolCount = retained.size,
                            note = "${result.errorCode ?: "CLI_ERROR"}${if (retained.isNotEmpty()) "; using ${retained.size} cached tool schema(s)" else "; no tools registered"}",
                        )
                    }
                    server.name to LocalDiscoveryCache(
                        fingerprint = server.fingerprint,
                        lastAttemptMs = attemptedAt,
                        tools = retained,
                        status = status,
                    )
                }
            }.map { it.await() }
        }
        synchronized(cacheLock) {
            discovered.forEach { (name, cache) -> localDiscoveryCache[name] = cache }
            val enabled = servers.filter { it.enabled }.associateBy { it.name }
            cachedLocalTools = enabled.values.flatMap { server ->
                localDiscoveryCache[server.name]
                    ?.takeIf { it.fingerprint == server.fingerprint }
                    ?.tools.orEmpty()
            }.distinctBy { it.definition.name }
            cachedLocalStatuses = statuses + discovered.map { it.second.status }
        }
        return cachedLocalStatuses
    }

    private suspend fun prepareBrowseConnectors(forceRefresh: Boolean): List<McpConnectorRuntimeStatus> {
        if (!isConfigured()) {
            clearBrowseDiscoveredTools()
            return if (connectors.isUnconfiguredLocalMode) emptyList() else listOf(
                McpConnectorRuntimeStatus(
                    source = "Browse",
                    slug = "browse-connectors",
                    displayName = "Browse Connectors",
                    state = "cloud configuration unavailable",
                    note = "No valid Supabase connector configuration is available in this build.",
                ),
            )
        }
        val session = currentSession()
        if (session == null) {
            clearBrowseDiscoveredTools()
            return listOf(
                McpConnectorRuntimeStatus(
                    source = "Browse",
                    slug = "browse-connectors",
                    displayName = "Browse Connectors",
                    state = "sign-in required",
                    note = "Sign in to discover cloud connector tools.",
                ),
            )
        }
        if (activeUserId != session.userId) {
            synchronized(cacheLock) {
                activeUserId = session.userId
                stateFingerprint = null
                cachedTools = emptyList()
                cachedBrowseStatuses = emptyList()
                lastConnectorRefreshMs = 0L
                lastBrowseDiscoveryMs = 0L
            }
            connectors.restoreCachedState(session.userId)
        }

        val now = System.currentTimeMillis()
        var catalogRefreshFailed = false
        if (forceRefresh || now - lastConnectorRefreshMs >= CONNECTOR_REFRESH_INTERVAL_MS ||
            (lastConnectorRefreshMs == 0L && connectors.state.value.catalog.isEmpty())
        ) {
            try {
                val refreshed = withTimeoutOrNull(CONNECTOR_REFRESH_TIMEOUT_MS) {
                    connectors.refresh(session.userId, session.accessToken)
                    true
                }
                catalogRefreshFailed = refreshed != true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                catalogRefreshFailed = true
            }
            lastConnectorRefreshMs = System.currentTimeMillis()
        }

        val snapshot = connectors.state.value
        catalogRefreshFailed = catalogRefreshFailed || snapshot.offline
        val fingerprint = connectorStateFingerprint(session.userId, snapshot)
        val changed = synchronized(cacheLock) {
            if (stateFingerprint == fingerprint) {
                false
            } else {
                stateFingerprint = fingerprint
                cachedTools = emptyList()
                cachedBrowseStatuses = emptyList()
                lastBrowseDiscoveryMs = 0L
                true
            }
        }
        val shouldDiscover = forceRefresh || changed ||
            System.currentTimeMillis() - lastBrowseDiscoveryMs >= BROWSE_TOOL_REFRESH_INTERVAL_MS
        if (!shouldDiscover) return cachedBrowseStatuses

        val readiness = snapshot.catalog.map { connector -> connectorReadiness(connector, snapshot) }
        val directTools = readiness.flatMap { it.directTools }
            .map { it.copy(connectorStateFingerprint = fingerprint) }
        val remoteConnectors = readiness.mapNotNull { it.remoteConnector }
        val remoteResults = coroutineScope {
            remoteConnectors.map { connector ->
                async(Dispatchers.IO) {
                    connector to discoverConnectorTools(
                        userId = session.userId,
                        accessToken = session.accessToken,
                        connector = connector,
                        fingerprint = fingerprint,
                        forceRefresh = forceRefresh,
                    )
                }
            }.map { it.await() }
        }
        val statuses = buildList {
            readiness.mapNotNullTo(this) { it.status }
            remoteResults.forEach { (_, result) -> add(result.status) }
            if (catalogRefreshFailed) {
                add(
                    McpConnectorRuntimeStatus(
                        source = "Browse",
                        slug = "browse-connectors",
                        displayName = "Browse Connectors",
                        state = "catalog refresh failed",
                        note = if (snapshot.catalog.isEmpty()) "No cached catalog is available." else "Using cached connector settings.",
                    ),
                )
            }
        }
        val discoveredTools = (directTools + remoteResults.flatMap { it.second.tools })
            .distinctBy { it.definition.name }
        synchronized(cacheLock) {
            // A user switch or setting change during list_tools must not publish
            // schemas from the earlier snapshot into this request.
            if (activeUserId == session.userId &&
                connectorStateFingerprint(session.userId, connectors.state.value) == fingerprint
            ) {
                cachedTools = discoveredTools
                cachedBrowseStatuses = statuses
                lastBrowseDiscoveryMs = System.currentTimeMillis()
            }
        }
        return synchronized(cacheLock) { cachedBrowseStatuses }
    }

    private fun connectorReadiness(
        connector: ConnectorCatalogEntry,
        state: ConnectorsUiState,
    ): ConnectorReadiness {
        fun blocked(stateText: String, note: String? = null) = ConnectorReadiness(
            remoteConnector = null,
            directTools = emptyList(),
            status = McpConnectorRuntimeStatus(
                source = "Browse",
                slug = connector.slug,
                displayName = connector.name,
                state = stateText,
                note = note,
            ),
        )
        if (!connector.enabled) return blocked("disabled in catalog")
        if (!state.isEnabled(connector.id)) return blocked("disabled in Browse Connectors")
        val minimum = connector.minAppVersion?.takeIf(String::isNotBlank)
        if (minimum != null && NumericSemVer.isBelowMinimum(BuildConfig.VERSION_NAME, minimum)) {
            return blocked("requires a newer app", "Minimum version: ${minimum.take(32)}")
        }
        return when (connector.kind) {
            "builtin_google" -> {
                if (!ConnectorOAuthProvider.GOOGLE.matches(connector)) return blocked("unsupported connector contract")
                if (!state.connection(ConnectorOAuthProvider.GOOGLE).connected) {
                    blocked("not connected", "Complete Google OAuth in Browse Connectors.")
                } else ConnectorReadiness(connector, emptyList(), null)
            }
            "builtin_microsoft" -> {
                if (!ConnectorOAuthProvider.MICROSOFT.matches(connector)) return blocked("unsupported connector contract")
                if (!state.connection(ConnectorOAuthProvider.MICROSOFT).connected) {
                    blocked("not connected", "Complete Microsoft OAuth in Browse Connectors.")
                } else ConnectorReadiness(connector, emptyList(), null)
            }
            "mcp_remote" -> {
                if (connector.authType !in SUPPORTED_REMOTE_AUTH_TYPES) return blocked("unsupported authentication type")
                if (!hasCompleteHeaderCredentials(connector)) return blocked("credentials missing", "Configure the required headers in Browse Connectors.")
                ConnectorReadiness(connector, emptyList(), null)
            }
            "builtin_local" -> {
                if (connector.slug != LOCAL_OFFICE_SLUG || connector.authType != "none") {
                    return blocked("unsupported connector contract")
                }
                val tools = localOfficeTools(connector)
                ConnectorReadiness(
                    remoteConnector = null,
                    directTools = tools,
                    status = McpConnectorRuntimeStatus(
                        source = "Browse",
                        slug = connector.slug,
                        displayName = connector.name,
                        state = McpConnectorRuntimeStatus.STATE_READY,
                        toolCount = tools.size,
                        note = "Routes directly to Trio's local file tools; no broker request is made.",
                    ),
                )
            }
            else -> blocked("unsupported connector kind")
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

    /** Execute a discovered MCP tool. Write-like calls pause on the existing inline approval card. */
    internal suspend fun execute(
        toolName: String,
        arguments: JSONObject,
        toolCallId: String,
        sessionId: String,
        localToolExecutor: suspend (McpRuntimeToolSource, String, String, JSONObject) -> ToolExecutionResult,
        localToolLister: suspend (String) -> LocalMcpCliBridge.ProcessResult,
    ): ToolExecutionResult {
        val binding = synchronized(cacheLock) {
            (cachedLocalTools + cachedTools).firstOrNull { it.definition.name == toolName }
        } ?: return ToolExecutionResult("MCP tool unavailable. Refresh connector status and try again.", false)
        val initialSession = if (binding.source == McpRuntimeToolSource.MANUAL_LOCAL) null else currentSession()
        if (binding.source != McpRuntimeToolSource.MANUAL_LOCAL && initialSession == null) {
            return ToolExecutionResult("A signed-in Trio Cloud session is required for Browse Connectors.", false)
        }
        if (initialSession != null && initialSession.userId != activeUserId) {
            return ToolExecutionResult("The signed-in account changed. Refresh connector status and try again.", false)
        }
        if (!connectorIsCurrentlyUsable(binding, sessionId)) {
            return ToolExecutionResult("This connector is no longer enabled or connected.", false, toolTitle = binding.displayTitle)
        }

        var approvalGranted = false
        if (binding.requiresApproval) {
            when (awaitApproval(binding, arguments, toolCallId)) {
                McpApprovalDecision.CANCELLED -> return ToolExecutionResult(
                    output = "Cancelled by the user. No connector request was made.",
                    success = false,
                    toolTitle = binding.displayTitle,
                )
                McpApprovalDecision.TIMED_OUT -> return ToolExecutionResult(
                    output = "Approval was not received in time. No connector request was made.",
                    success = false,
                    toolTitle = binding.displayTitle,
                )
                McpApprovalDecision.APPROVED -> approvalGranted = true
            }
        }

        val session = if (initialSession == null) null else currentSession()
        if ((initialSession != null && (session == null || session.userId != initialSession.userId)) ||
            !connectorIsCurrentlyUsable(binding, sessionId)
        ) {
            return ToolExecutionResult(
                output = "The account or connector changed before the request was sent. No connector request was made.",
                success = false,
                toolTitle = binding.displayTitle,
            )
        }

        if (binding.source != McpRuntimeToolSource.BROWSE_BROKER) {
            val sourceId = binding.localServerName ?: binding.connector?.slug.orEmpty()
            if (binding.source == McpRuntimeToolSource.MANUAL_LOCAL) {
                val liveList = listCurrentManualTools(sourceId, localToolLister)
                val currentTool = findTool(liveList.tools, binding.remoteToolName)
                    ?: return ToolExecutionResult(
                        "The local MCP tool is no longer available or its tools/list could not be verified " +
                            "(${liveList.errorCode ?: "TOOL_NOT_FOUND"}). No call was made.",
                        false,
                        toolTitle = binding.displayTitle,
                    )
                val liveToolRequiresApproval = requiresApprovalDescription(
                    "mcp_remote", currentTool, binding.remoteToolName,
                )
                if (liveToolRequiresApproval && !approvalGranted) {
                    when (awaitApproval(binding, arguments, toolCallId)) {
                        McpApprovalDecision.CANCELLED -> return ToolExecutionResult(
                            "Cancelled by the user. No connector request was made.", false, toolTitle = binding.displayTitle,
                        )
                        McpApprovalDecision.TIMED_OUT -> return ToolExecutionResult(
                            "Approval was not received in time. No connector request was made.", false, toolTitle = binding.displayTitle,
                        )
                        McpApprovalDecision.APPROVED -> approvalGranted = true
                    }
                    if (!connectorIsCurrentlyUsable(binding, sessionId)) {
                        return ToolExecutionResult(
                            "The local MCP server changed before the request was sent. No call was made.",
                            false,
                            toolTitle = binding.displayTitle,
                        )
                    }
                    val afterApproval = listCurrentManualTools(sourceId, localToolLister)
                    if (findTool(afterApproval.tools, binding.remoteToolName) == null) {
                        return ToolExecutionResult(
                            "The local MCP tool is no longer available or its tools/list could not be verified " +
                                "(${afterApproval.errorCode ?: "TOOL_NOT_FOUND"}). No call was made.",
                            false,
                            toolTitle = binding.displayTitle,
                        )
                    }
                }
                if (!connectorIsCurrentlyUsable(binding, sessionId)) {
                    return ToolExecutionResult(
                        "The local MCP server changed before the request was sent. No call was made.",
                        false,
                        toolTitle = binding.displayTitle,
                    )
                }
            }
            return try {
                localToolExecutor(
                    binding.source,
                    sourceId,
                    binding.remoteToolName,
                    JSONObject(arguments.toString()),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ToolExecutionResult(
                    "${binding.displayTitle} could not complete the local tool call.",
                    false,
                    toolTitle = binding.displayTitle,
                )
            }
        }

        val connectorBinding = binding.connector
            ?: return ToolExecutionResult("This connector is no longer available.", false, toolTitle = binding.displayTitle)
        val brokerSession = session
            ?: return ToolExecutionResult("A signed-in Trio Cloud session is required for Browse Connectors.", false, toolTitle = binding.displayTitle)
        val connector = connectors.state.value.catalog.firstOrNull { it.id == connectorBinding.id }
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
            callBrokerTool(brokerSession, connector, binding, requestArguments, customHeaders, binding.requiresApproval)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: BrokerRequestFailure) {
            if (binding.source == McpRuntimeToolSource.BROWSE_BROKER && connector.kind == "mcp_remote" &&
                !binding.requiresApproval && failure.statusCode == 409 && failure.errorCode == "approval_required"
            ) {
                when (awaitApproval(binding, arguments, toolCallId)) {
                    McpApprovalDecision.CANCELLED -> return ToolExecutionResult(
                        "Cancelled by the user. No connector request was made.", false, toolTitle = binding.displayTitle,
                    )
                    McpApprovalDecision.TIMED_OUT -> return ToolExecutionResult(
                        "Approval was not received in time. No connector request was made.", false, toolTitle = binding.displayTitle,
                    )
                    McpApprovalDecision.APPROVED -> Unit
                }
                val approvedSession = currentSession()
                if (approvedSession == null || approvedSession.userId != brokerSession.userId ||
                    !connectorIsCurrentlyUsable(binding, sessionId)
                ) {
                    return ToolExecutionResult(
                        "The account or connector changed before the request was sent. No connector request was made.",
                        false,
                        toolTitle = binding.displayTitle,
                    )
                }
                val approvedConnector = connectors.state.value.catalog.firstOrNull { it.id == connector.id }
                    ?: return ToolExecutionResult("This connector is no longer available.", false, toolTitle = binding.displayTitle)
                val approvedHeaders = try {
                    headersFor(approvedConnector)
                } catch (_: Exception) {
                    return ToolExecutionResult(
                        "Connector credentials are unavailable in secure storage. No network request was made.",
                        false,
                        toolTitle = binding.displayTitle,
                    )
                }
                return try {
                    callBrokerTool(approvedSession, approvedConnector, binding, requestArguments, approvedHeaders, confirmed = true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (retryFailure: BrokerRequestFailure) {
                    reportBrokerError(
                        approvedConnector.slug,
                        "MCP broker call failed${retryFailure.statusCode?.let { " with HTTP $it" } ?: ""} after approval.",
                    )
                    ToolExecutionResult(
                        "MCP broker request failed after approval${retryFailure.statusCode?.let { " (HTTP $it)" } ?: ""}.",
                        false,
                        toolTitle = binding.displayTitle,
                    )
                } catch (_: Exception) {
                    reportBrokerError(approvedConnector.slug, "MCP broker call failed after approval.")
                    ToolExecutionResult("MCP broker request failed after approval.", false, toolTitle = binding.displayTitle)
                }
            }
            reportBrokerError(connector.slug, "MCP broker call failed${failure.statusCode?.let { " with HTTP $it" } ?: ""}.")
            ToolExecutionResult(
                output = "MCP broker request failed${failure.statusCode?.let { " (HTTP $it)" } ?: ""}.",
                success = false,
                toolTitle = binding.displayTitle,
            )
        } catch (_: Exception) {
            reportBrokerError(connector.slug, "MCP broker call failed before a connector response was received.")
            ToolExecutionResult("MCP broker request failed. No connector response was received.", false, toolTitle = binding.displayTitle)
        }
    }

    private suspend fun listCurrentManualTools(
        serverName: String,
        localToolLister: suspend (String) -> LocalMcpCliBridge.ProcessResult,
    ): LocalMcpCliBridge.ToolListResult = try {
        LocalMcpCliBridge.parseToolList(localToolLister(serverName))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        LocalMcpCliBridge.ToolListResult(null, "CLI_ERROR")
    }

    private fun findTool(tools: JSONArray?, remoteName: String): JSONObject? {
        tools ?: return null
        for (index in 0 until minOf(tools.length(), MAX_TOOLS_PER_CONNECTOR)) {
            val tool = tools.optJSONObject(index) ?: continue
            if (tool.optString("name").trim() == remoteName) return tool
        }
        return null
    }

    private suspend fun callBrokerTool(
        session: BrokerSession,
        connector: ConnectorCatalogEntry,
        binding: McpBrokerTool,
        arguments: JSONObject,
        customHeaders: Map<String, String>,
        confirmed: Boolean,
    ): ToolExecutionResult {
        val response = brokerRequest(
            session = session,
            connector = connector,
            action = "call_tool",
            toolName = binding.remoteToolName,
            arguments = arguments,
            customHeaders = customHeaders,
            confirmed = confirmed,
        )
        val result = response.optJSONObject("result") ?: response
        val encoded = result.toString()
        val output = if (encoded.length > MAX_TOOL_RESULT_CHARS) {
            encoded.take(MAX_TOOL_RESULT_CHARS) + "\n[Result truncated by Trio.]"
        } else encoded
        return ToolExecutionResult(output, !result.optBoolean("isError", false), toolTitle = binding.displayTitle)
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
                connectorName = binding.displayName,
                connectorSlug = binding.slug,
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

    private fun connectorIsCurrentlyUsable(binding: McpBrokerTool, sessionId: String): Boolean =
        runCatching { connectorIsCurrentlyUsableUnsafe(binding, sessionId) }.getOrDefault(false)

    private fun connectorIsCurrentlyUsableUnsafe(binding: McpBrokerTool, sessionId: String): Boolean {
        return when (binding.source) {
            McpRuntimeToolSource.MANUAL_LOCAL -> {
                val serverName = binding.localServerName ?: return false
                val expectedFingerprint = binding.localFingerprint ?: return false
                val repository = localMcpRepository ?: return false
                runCatching { repository.reloadFromDisk() }
                val server = repository.servers.value.firstOrNull { it.id == serverName } ?: return false
                LocalMcpCliBridge.configFingerprint(server) == expectedFingerprint &&
                    runCatching { repository.isEnabledForSession(serverName, sessionId) }.getOrDefault(false)
            }
            McpRuntimeToolSource.BROWSE_BROKER, McpRuntimeToolSource.BUILTIN_LOCAL -> {
                val cachedConnector = binding.connector ?: return false
                val session = currentSession() ?: return false
                val current = connectors.state.value
                val expectedFingerprint = binding.connectorStateFingerprint ?: return false
                if (connectorStateFingerprint(session.userId, current) != expectedFingerprint) return false
                val connector = current.catalog.firstOrNull { it.id == cachedConnector.id } ?: return false
                if (!connector.enabled || !current.isEnabled(connector.id)) return false
                val minimum = connector.minAppVersion?.takeIf(String::isNotBlank)
                if (minimum != null && NumericSemVer.isBelowMinimum(BuildConfig.VERSION_NAME, minimum)) return false
                when (binding.source) {
                    McpRuntimeToolSource.BROWSE_BROKER -> when (connector.kind) {
                        "builtin_google" -> ConnectorOAuthProvider.GOOGLE.matches(connector) &&
                            current.connection(ConnectorOAuthProvider.GOOGLE).connected
                        "builtin_microsoft" -> ConnectorOAuthProvider.MICROSOFT.matches(connector) &&
                            current.connection(ConnectorOAuthProvider.MICROSOFT).connected
                        "mcp_remote" -> connector.authType in SUPPORTED_REMOTE_AUTH_TYPES && hasCompleteHeaderCredentials(connector)
                        else -> false
                    }
                    McpRuntimeToolSource.BUILTIN_LOCAL -> connector.kind == "builtin_local" &&
                        connector.slug == LOCAL_OFFICE_SLUG && connector.authType == "none"
                    else -> false
                }
            }
        }
    }

    private fun hasCompleteHeaderCredentials(connector: ConnectorCatalogEntry): Boolean {
        if (connector.authType !in setOf("header", "bearer")) return connector.authType == "none"
        val fields = runCatching { connector.headerFields }.getOrElse { return false }
        if (fields.isEmpty()) return false
        val configured = runCatching {
            connectors.configuredHeaderNames(connector.slug, fields.map { it.name })
        }.getOrElse { return false }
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
        forceRefresh: Boolean,
    ): ConnectorDiscoveryResult {
        val cached = readSchemaCache(userId, connector, fingerprint)
        if (!forceRefresh && cached != null && System.currentTimeMillis() - cached.first < SCHEMA_CACHE_TTL_MS) {
            val tools = runCatching {
                parseBrowseTools(connector, cached.second, fingerprint)
            }.getOrDefault(emptyList())
            return ConnectorDiscoveryResult(
                tools,
                McpConnectorRuntimeStatus(
                    "Browse", connector.slug, connector.name, McpConnectorRuntimeStatus.STATE_READY, tools.size,
                    "Using the encrypted local schema cache.",
                ),
            )
        }
        val token = accessToken.takeIf(String::isNotBlank)
        if (token == null) {
            val cachedTools = cached?.let {
                runCatching { parseBrowseTools(connector, it.second, fingerprint) }.getOrDefault(emptyList())
            }.orEmpty()
            return ConnectorDiscoveryResult(
                cachedTools,
                McpConnectorRuntimeStatus(
                    "Browse", connector.slug, connector.name, "sign-in required", cachedTools.size,
                    if (cachedTools.isEmpty()) "No tools registered." else "Using cached schemas; sign in before calling tools.",
                ),
            )
        }

        return try {
            val response = brokerRequest(
                session = BrokerSession(userId, token),
                connector = connector,
                action = "list_tools",
                customHeaders = headersFor(connector),
            )
            if (response.has("connected") && !response.optBoolean("connected", false)) {
                return ConnectorDiscoveryResult(
                    emptyList(),
                    McpConnectorRuntimeStatus(
                        "Browse", connector.slug, connector.name, "not connected", 0,
                        "Complete the account connection in Browse Connectors.",
                    ),
                )
            }
            val toolsJson = response.optJSONArray("tools")
                ?: throw InvalidToolsResponse()
            val tools = parseBrowseTools(connector, toolsJson, fingerprint)
            writeSchemaCache(userId, connector, fingerprint, toolsJson)
            ConnectorDiscoveryResult(
                tools,
                McpConnectorRuntimeStatus("Browse", connector.slug, connector.name, McpConnectorRuntimeStatus.STATE_READY, tools.size),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: BrokerRequestFailure) {
            val fallback = cached?.let {
                runCatching { parseBrowseTools(connector, it.second, fingerprint) }.getOrDefault(emptyList())
            }.orEmpty()
            val safeFailure = "list-tools failed${failure.statusCode?.let { " (HTTP $it)" } ?: ""}"
            reportBrokerError(connector.slug, "MCP $safeFailure for ${safeStatusName(connector.name)}.")
            ConnectorDiscoveryResult(
                fallback,
                McpConnectorRuntimeStatus(
                    "Browse", connector.slug, connector.name, safeFailure, fallback.size,
                    if (fallback.isEmpty()) "No tools registered." else "Using ${fallback.size} cached tool schema(s).",
                ),
            )
        } catch (_: InvalidToolsResponse) {
            val fallback = cached?.let {
                runCatching { parseBrowseTools(connector, it.second, fingerprint) }.getOrDefault(emptyList())
            }.orEmpty()
            reportBrokerError(connector.slug, "MCP list-tools returned an invalid tools list for ${safeStatusName(connector.name)}.")
            ConnectorDiscoveryResult(
                fallback,
                McpConnectorRuntimeStatus(
                    "Browse", connector.slug, connector.name, "invalid list-tools response", fallback.size,
                    if (fallback.isEmpty()) "No tools registered." else "Using ${fallback.size} cached tool schema(s).",
                ),
            )
        } catch (cancelled: Throwable) {
            if (cancelled is CancellationException) throw cancelled
            val fallback = cached?.let {
                runCatching { parseBrowseTools(connector, it.second, fingerprint) }.getOrDefault(emptyList())
            }.orEmpty()
            reportBrokerError(connector.slug, "MCP list-tools failed for ${safeStatusName(connector.name)}.")
            ConnectorDiscoveryResult(
                fallback,
                McpConnectorRuntimeStatus(
                    "Browse", connector.slug, connector.name, "list-tools failed", fallback.size,
                    if (fallback.isEmpty()) "No tools registered." else "Using ${fallback.size} cached tool schema(s).",
                ),
            )
        }
    }

    private fun parseBrowseTools(
        connector: ConnectorCatalogEntry,
        tools: JSONArray,
        fingerprint: String,
    ): List<McpBrokerTool> = parseTools(
        connector = connector,
        localServerName = null,
        source = McpRuntimeToolSource.BROWSE_BROKER,
        tools = tools,
    ).map { it.copy(connectorStateFingerprint = fingerprint) }

    private fun parseTools(
        connector: ConnectorCatalogEntry?,
        localServerName: String?,
        source: McpRuntimeToolSource,
        tools: JSONArray,
        localFingerprint: String? = null,
    ): List<McpBrokerTool> = buildList {
        val displayName = connector?.name ?: localServerName ?: return@buildList
        val slug = connector?.slug ?: "local-$localServerName"
        val kind = connector?.kind ?: "mcp_remote"
        for (index in 0 until minOf(tools.length(), MAX_TOOLS_PER_CONNECTOR)) {
            val raw = tools.optJSONObject(index) ?: continue
            val remoteName = raw.optString("name").trim()
                .takeIf { TOOL_NAME_PATTERN.matches(it) } ?: continue
            val schema = raw.optJSONObject("inputSchema")
                ?: raw.optJSONObject("input_schema")
                ?: JSONObject().put("type", "object")
            val definition = toolDefinition(slug, displayName, kind, remoteName, raw, schema)
            val explicitlyRequiresApproval = raw.optBoolean("requires_approval", false)
            val approval = requiresApprovalDescription(kind, raw, remoteName)
            add(
                McpBrokerTool(
                    definition = definition,
                    connector = connector,
                    localServerName = localServerName,
                    source = source,
                    localFingerprint = localFingerprint,
                    remoteToolName = remoteName,
                    requiresApproval = approval,
                    injectConfirmed = kind in BUILTIN_KINDS && explicitlyRequiresApproval &&
                        schema.optJSONObject("properties")?.has("confirmed") == true,
                ),
            )
        }
    }

    private fun localOfficeTools(connector: ConnectorCatalogEntry): List<McpBrokerTool> {
        val localTools = listOf(
            FileReadTool.definition() to false,
            FileWriteTool.definition() to true,
            FileEditTool.definition() to true,
        )
        return localTools.map { (base, approval) ->
            val title = safeStatusName(connector.name)
            val approvalHint = if (approval) " Local file changes require your approval in chat." else ""
            McpBrokerTool(
                definition = base.copy(
                    name = modelToolName(connector.slug, base.name),
                    description = "${title}: ${base.description}$approvalHint".take(MAX_SCHEMA_DESCRIPTION_CHARS),
                ),
                connector = connector,
                localServerName = null,
                source = McpRuntimeToolSource.BUILTIN_LOCAL,
                remoteToolName = base.name,
                requiresApproval = approval,
                injectConfirmed = false,
            )
        }
    }

    private fun toolDefinition(
        slug: String,
        displayName: String,
        kind: String,
        remoteName: String,
        raw: JSONObject,
        inputSchema: JSONObject,
    ): AgentToolDefinition {
        val safeName = modelToolName(slug, remoteName)
        val properties = inputSchema.optJSONObject("properties") ?: JSONObject()
        val parameters = linkedMapOf<String, AgentToolParam>()
        val keys = properties.keys()
        while (keys.hasNext() && parameters.size < MAX_SCHEMA_PROPERTIES) {
            val name = keys.next().takeIf(String::isNotBlank) ?: continue
            val property = properties.optJSONObject(name) ?: continue
            val description = property.optString("description").takeIf(String::isNotBlank).orEmpty()
            val node = schemaNode(property, description)
            parameters[name] = AgentToolParam(type = schemaType(node), description = description, schema = node)
        }
        val requiredJson = inputSchema.optJSONArray("required") ?: JSONArray()
        val required = (0 until requiredJson.length())
            .mapNotNull { requiredJson.optString(it).takeIf(parameters::containsKey) }
        val safeDisplayName = safeStatusName(displayName)
        val description = raw.optString("description")
            .take(MAX_SCHEMA_DESCRIPTION_CHARS)
            .ifBlank { "Tool provided by $safeDisplayName." }
        val approvalNote = " Changes to external data require your approval in the chat."
        val annotatedDescription = if (requiresApprovalDescription(kind, raw, remoteName)) {
            "$description$approvalNote"
        } else {
            description
        }
        return AgentToolDefinition(
            name = safeName,
            description = "$safeDisplayName: $annotatedDescription".take(MAX_SCHEMA_DESCRIPTION_CHARS),
            parameters = parameters,
            required = required,
        )
    }

    private fun requiresApprovalDescription(kind: String, raw: JSONObject, remoteName: String): Boolean =
        McpApprovalPolicy.requiresApproval(kind, raw, remoteName)

    private fun reportBrokerError(connectorSlug: String, sanitizedSummary: String) {
        RemoteErrorLogReporter.report(
            context = appContext,
            mode = "mcp",
            connectorUsed = connectorSlug,
            errorSummary = sanitizedSummary,
        )
    }

    private fun safeStatusName(value: String): String =
        value.filter { it.code >= 0x20 && it.code != 0x7f }.replace('\n', ' ').replace('\r', ' ').take(72).ifBlank { "Connector" }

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
                val parsed = runCatching { JSONObject(body) }.getOrNull()
                if (!response.isSuccessful) {
                    val errorCode = parsed?.optJSONObject("error")?.optString("code")
                        ?.takeIf { SAFE_BROKER_ERROR_CODE.matches(it) }
                    throw BrokerRequestFailure(response.code, errorCode)
                }
                parsed ?: throw BrokerRequestFailure(response.code)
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
                append(connector.id).append(':').append(connector.slug).append(':').append(connector.name).append(':')
                    .append(connector.kind).append(':').append(connector.authType).append(':')
                    .append(connector.mcpUrl.orEmpty()).append(':').append(connector.enabled).append(':')
                    .append(connector.minAppVersion.orEmpty()).append(':').append(state.isEnabled(connector.id)).append(':')
                    .append(connector.headerSchema.toString()).append(':')
                    .append(runCatching { connectors.headerCredentialRevision(connector.slug) }.getOrDefault(0L)).append('|')
            }
            state.oauthStatus.toSortedMap(compareBy<ConnectorOAuthProvider> { it.id }).forEach { (provider, status) ->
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
                cachedBrowseStatuses = emptyList()
                lastBrowseDiscoveryMs = 0L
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

    private fun clearBrowseDiscoveredTools() {
        synchronized(cacheLock) {
            activeUserId = null
            stateFingerprint = null
            cachedTools = emptyList()
            cachedBrowseStatuses = emptyList()
            lastConnectorRefreshMs = 0L
            lastBrowseDiscoveryMs = 0L
        }
        val signInStatus = if (isConfigured() && currentSession() == null) {
            listOf(
                McpConnectorRuntimeStatus(
                    "Browse", "browse-connectors", "Browse Connectors", "sign-in required",
                    note = "Sign in to discover cloud connector tools.",
                ),
            )
        } else emptyList()
        mutableRuntimeStatuses.value = cachedLocalStatuses + signInStatus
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

    private data class LocalDiscoveryCache(
        val fingerprint: String,
        val lastAttemptMs: Long,
        val tools: List<McpBrokerTool>,
        val status: McpConnectorRuntimeStatus,
    )

    private data class ConnectorReadiness(
        val remoteConnector: ConnectorCatalogEntry?,
        val directTools: List<McpBrokerTool>,
        val status: McpConnectorRuntimeStatus?,
    )

    private data class ConnectorDiscoveryResult(
        val tools: List<McpBrokerTool>,
        val status: McpConnectorRuntimeStatus,
    )

    private data class McpBrokerTool(
        val definition: AgentToolDefinition,
        val connector: ConnectorCatalogEntry?,
        val localServerName: String?,
        val source: McpRuntimeToolSource,
        val localFingerprint: String? = null,
        val connectorStateFingerprint: String? = null,
        val remoteToolName: String,
        val requiresApproval: Boolean,
        val injectConfirmed: Boolean,
    ) {
        val displayName: String get() = connector?.name ?: localServerName ?: "Local Office"
        val slug: String get() = connector?.slug ?: localServerName.orEmpty()
        val displayTitle: String get() = "${displayName} · $remoteToolName"
    }

    private class InvalidToolsResponse : IOException("MCP tools/list response was invalid")

    private class BrokerRequestFailure(
        val statusCode: Int?,
        val errorCode: String? = null,
    ) : IOException("MCP broker request failed")

    companion object {
        const val TOOL_NAME_PREFIX = "mcp_"
        const val STATUS_TOOL_NAME = "mcp_status"
        private const val LOCAL_OFFICE_SLUG = "local-office"
        private const val PREFS_FILE = "trio_mcp_schema_cache"
        private const val SCHEMA_CACHE_PREFIX = "tools_cache:"
        private const val CONNECTOR_REFRESH_INTERVAL_MS = 90_000L
        private const val CONNECTOR_REFRESH_TIMEOUT_MS = 24_000L
        private const val LOCAL_TOOL_REFRESH_INTERVAL_MS = 90_000L
        private const val BROWSE_TOOL_REFRESH_INTERVAL_MS = 15 * 60 * 1_000L
        private const val MAX_STATUS_LINES = 50
        private const val MAX_STATUS_REPORT_CHARS = 8_000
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
        private val SAFE_BROKER_ERROR_CODE = Regex("^[a-z0-9_]{1,64}$")
        private val BUILTIN_KINDS = setOf("builtin_google", "builtin_microsoft")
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
