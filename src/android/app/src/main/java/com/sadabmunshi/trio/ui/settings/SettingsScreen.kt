package com.sadabmunshi.trio.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.VpnLock
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.BatteryFull
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Feedback
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderShared
import androidx.compose.material.icons.outlined.FrontHand
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Handyman
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import com.sadabmunshi.trio.BuildConfig
import com.sadabmunshi.trio.R
import com.sadabmunshi.trio.ui.components.openExternalUrl
import com.sadabmunshi.trio.i18n.uppercaseForDisplay
import com.sadabmunshi.trio.auth.ProfileAndConfigRepository
import com.sadabmunshi.trio.auth.TrioAuthRepository
import com.sadabmunshi.trio.auth.chatSyncEnabledOrFalse
import com.sadabmunshi.trio.data.sync.ChatCloudSyncRepository
import io.github.jan.supabase.auth.status.SessionStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onProvidersClick: () -> Unit,
    onModelGroupsClick: () -> Unit,
    onRootfsClick: () -> Unit = {},
    onBackupClick: () -> Unit = {},
    onEnvVarsClick: () -> Unit = {},
    /** [T-net-android-phase2] Settings › Network › Network Routing. */
    onNetworkClick: () -> Unit = {},
    /** [FEAT-261021-04] The other rows of the Network section. */
    onTailscaleClick: () -> Unit = {},
    onProxiesClick: () -> Unit = {},
    onContainerDnsClick: () -> Unit = {},
    onSkillsClick: () -> Unit = {},
    onTerminalClick: () -> Unit = {},
    onMemoryClick: () -> Unit = {},
    /** [T-p2-agent-settings] Settings › Agents (delegation on/off), below Memory. */
    onAgentsClick: () -> Unit = {},
    onAgentToolsClick: () -> Unit = {},
    // [T-mcp-integration-android] MCP Integrations page, listed directly below
    // Memory. Default no-op for callers that haven't wired the route yet.
    onMcpClick: () -> Unit = {},
    onConnectorsClick: () -> Unit = {},
    // [T-soul-md] Soul settings page lives between Skills and Memory in the
    // Agent Runtime section; default no-op for callers that haven't wired
    // the route yet.
    onSoulClick: () -> Unit = {},
    onPermissionsClick: () -> Unit = {},
    onUsageClick: () -> Unit = {},
    onAppearanceClick: () -> Unit = {},
    onLogsClick: () -> Unit = {},
    // T219-2: Mount External Folders entry. Default no-op for any caller
    // that hasn't wired the route yet.
    onMountedFoldersClick: () -> Unit = {},
    // T235: Shared Folders entry (Shared / Skills / Memory). Default no-op
    // for back-compat with callers wired before T235.
    onSharedFoldersClick: () -> Unit = {},
    // T50: Background & Notifications screen (battery optimisation +
    // OEM autostart guidance). Default no-op so older callers/tests
    // don't need to be retrofitted.
    onBackgroundClick: () -> Unit = {},
    // Hook accepted for forward-compat with AppNavigation's About route. The
    // About row below still has a TODO onClick in HEAD; future settings-bucket
    // work will wire this through.
    onAboutClick: () -> Unit = {},
    /** [UI-261115-24] A registered extension section's row, by section id: opens its page. */
    onExtensionClick: (String) -> Unit = {},
    /**
     * [FEAT-261103-01] On a pad the list stays on the left beside the page it
     * opened; this names that page's row (the callback's name without
     * "on"/"Click", e.g. "Providers") so the row shows as selected.
     */
    selectedRow: String? = null,
) {
    val context = LocalContext.current
    var showFeedbackSheet by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.settings_back),
                        )
                    }
                },
                colors = com.sadabmunshi.trio.ui.components.glassTopBarColors(),
            )
        },
    ) { padding ->
        // [UI-261113-16] The page runs behind the see-through top bar.
        com.sadabmunshi.trio.ui.components.GlassBarScrollColumn(padding = padding) {
            TrioAuthAccountSection()

            // -- LLM Providers --
            SettingsSection(
                title = stringResource(R.string.settings_section_llm_providers),
                footer = stringResource(R.string.settings_section_llm_providers_footer),
            ) {
                SettingsItem(
                    icon = Icons.Outlined.Lock,
                    iconColor = Color(0xFF007AFF),
                    title = stringResource(R.string.settings_manage_providers),
                    subtitle = stringResource(R.string.settings_manage_providers_subtitle),
                    onClick = onProvidersClick,
                    selected = selectedRow == "Providers",
                )
                SettingsItem(
                    icon = Icons.Outlined.Settings,
                    iconColor = Color(0xFF007AFF),
                    title = stringResource(R.string.settings_model_groups),
                    subtitle = stringResource(R.string.settings_model_groups_subtitle),
                    onClick = onModelGroupsClick,
                    selected = selectedRow == "ModelGroups",
                )
                SettingsItem(
                    icon = Icons.Outlined.BarChart,
                    iconColor = Color(0xFF007AFF),
                    title = stringResource(R.string.settings_token_usage),
                    subtitle = stringResource(R.string.settings_token_usage_subtitle),
                    onClick = onUsageClick,
                    selected = selectedRow == "Usage",
                    showDivider = false,
                )
            }

            // -- Appearance --
            SettingsSection(title = stringResource(R.string.settings_section_appearance)) {
                SettingsItem(
                    icon = Icons.Outlined.Palette,
                    iconColor = Color(0xFF5856D6),
                    title = stringResource(R.string.settings_section_appearance),
                    subtitle = stringResource(R.string.settings_appearance_subtitle),
                    onClick = onAppearanceClick,
                    selected = selectedRow == "Appearance",
                    showDivider = false,
                )
            }

            // -- Agent Runtime --
            // [T-android-settings-runtime-order] Row order matches iOS
            // (ContentView.swift, Section "Agent Runtime"): Agent Tools, Sub
            // Agents, Skills, Soul, Memory, MCP, Environment Variables.
            //
            // The order is not alphabetical or historical — it runs from what
            // the agent may DO (tools, and who it may hand work to) to what it
            // is made OF (skills, identity, memory) and finally to what it
            // connects to (MCP, env). Android had grown its own order simply by
            // appending each row as it landed, which put the two capability
            // switches in the middle of the identity rows.
            // [FIX-261030-09] Say so when the sandbox runs in PRoot
            // compatibility mode, instead of leaving ENOSYS to be guessed at.
            // [FIX-261030-12] Held as state so Reset below redraws the section.
            var proot by remember { mutableStateOf(com.sadabmunshi.trio.sandbox.ProotCompatMode.current) }
            var showProotReset by remember { mutableStateOf(false) }
            val compatFooter = when {
                proot.ineffective -> stringResource(R.string.settings_proot_compat_ineffective_footer)
                proot.forced -> stringResource(R.string.settings_proot_compat_footer)
                else -> null
            }
            // [FIX-261030-14] proot's seccomp state when it is not the normal
            // "enabled" (and once anything is known: "unknown" is every
            // install before its first command, not a finding).
            val seccomp = com.sadabmunshi.trio.sandbox.ProotSeccompDiag.current.primary
            val seccompFooter = if (
                seccomp !is com.sadabmunshi.trio.sandbox.ProotSeccompDiag.Status.Enabled &&
                seccomp !is com.sadabmunshi.trio.sandbox.ProotSeccompDiag.Status.Unknown
            ) stringResource(R.string.settings_proot_seccomp_status, seccomp.text) else null
            val prootFooter = listOfNotNull(compatFooter, seccompFooter).joinToString("\n\n").ifEmpty { null }
            SettingsSection(title = stringResource(R.string.settings_section_agent_runtime), footer = prootFooter) {
                // [T-tools-granular-switches] Which optional tools the agent may use.
                SettingsItem(
                    icon = Icons.Outlined.Handyman,
                    iconColor = Color(0xFF5E5CE6),
                    title = stringResource(R.string.settings_agent_tools),
                    subtitle = stringResource(R.string.settings_agent_tools_subtitle),
                    onClick = onAgentToolsClick,
                    selected = selectedRow == "AgentTools",
                )
                SettingsItem(
                    icon = Icons.Outlined.Groups,
                    iconColor = com.sadabmunshi.trio.ui.chat.HelperAccentStatic,
                    title = stringResource(R.string.settings_agents),
                    subtitle = stringResource(R.string.settings_agents_subtitle),
                    onClick = onAgentsClick,
                    selected = selectedRow == "Agents",
                )
                SettingsItem(
                    icon = Icons.Outlined.Extension,
                    iconColor = Color(0xFF007AFF),
                    title = stringResource(R.string.settings_skills),
                    subtitle = stringResource(R.string.settings_skills_subtitle),
                    onClick = onSkillsClick,
                    selected = selectedRow == "Skills",
                )
                // [T-soul-md] Between Skills and Memory, as on iOS.
                SettingsItem(
                    icon = Icons.Outlined.AutoAwesome,
                    iconColor = Color(0xFFFF9500),
                    title = stringResource(R.string.settings_soul),
                    subtitle = stringResource(R.string.settings_soul_subtitle),
                    onClick = onSoulClick,
                    selected = selectedRow == "Soul",
                )
                SettingsItem(
                    icon = Icons.Outlined.Psychology,
                    iconColor = Color(0xFF5856D6),
                    title = stringResource(R.string.settings_memory),
                    subtitle = stringResource(R.string.settings_memory_subtitle),
                    onClick = onMemoryClick,
                    selected = selectedRow == "Memory",
                )
                // [T-mcp-integration-android] MCP Integrations — below Memory.
                // [T-android-mcp-icon-distinct] Dashboard (2x2 block grid) instead of
                // Extension so MCP no longer shares the Skills row's puzzle-piece icon —
                // the grid reads as "multiple composed blocks/servers". teal unchanged.
                SettingsItem(
                    icon = Icons.Outlined.Dashboard,
                    iconColor = Color(0xFF30B0C7),
                    title = stringResource(R.string.settings_mcp),
                    subtitle = stringResource(R.string.settings_mcp_subtitle),
                    onClick = onMcpClick,
                    selected = selectedRow == "Mcp",
                )
                SettingsItem(
                    icon = Icons.Outlined.Cloud,
                    iconColor = Color(0xFF0D9488),
                    title = stringResource(R.string.connectors_title),
                    subtitle = stringResource(R.string.connectors_settings_subtitle),
                    onClick = onConnectorsClick,
                    selected = selectedRow == "Connectors",
                )
                SettingsItem(
                    icon = Icons.Outlined.Terminal,
                    iconColor = Color(0xFF34C759),
                    title = stringResource(R.string.settings_env_vars),
                    subtitle = stringResource(R.string.settings_env_vars_subtitle),
                    onClick = onEnvVarsClick,
                    selected = selectedRow == "EnvVars",
                    showDivider = proot.isNonDefault,
                )
                // [FIX-261030-12] Only once the sandbox left the default: the
                // way back if the automatic switch was wrong for this device.
                if (proot.isNonDefault) {
                    SettingsItem(
                        icon = Icons.Outlined.Terminal,
                        iconColor = Color(0xFFFF9500),
                        title = stringResource(R.string.settings_proot_compat_title),
                        subtitle = stringResource(
                            if (proot.ineffective) R.string.settings_proot_compat_state_ineffective
                            else R.string.settings_proot_compat_state_on,
                        ),
                        onClick = { showProotReset = true },
                        showDivider = false,
                    )
                }
            }
            if (showProotReset) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { showProotReset = false },
                    title = { Text(stringResource(R.string.settings_proot_compat_reset_title)) },
                    text = { Text(stringResource(R.string.settings_proot_compat_reset_message)) },
                    confirmButton = {
                        androidx.compose.material3.TextButton(onClick = {
                            proot = com.sadabmunshi.trio.sandbox.ProotCompatMode.reset()
                            showProotReset = false
                        }) { Text(stringResource(R.string.settings_proot_compat_reset)) }
                    },
                    dismissButton = {
                        androidx.compose.material3.TextButton(onClick = { showProotReset = false }) {
                            Text(stringResource(R.string.cancel))
                        }
                    },
                )
            }

            // -- Storage --
            SettingsSection(title = stringResource(R.string.settings_section_storage)) {
                SettingsItem(
                    icon = Icons.Outlined.Inventory2,
                    iconColor = Color(0xFF007AFF),
                    title = stringResource(R.string.settings_section_storage),
                    subtitle = stringResource(R.string.settings_storage_subtitle),
                    onClick = onRootfsClick,
                    selected = selectedRow == "Rootfs",
                )
                SettingsItem(
                    icon = Icons.Outlined.Folder,
                    iconColor = Color(0xFF34C759),
                    title = stringResource(R.string.settings_shared_folders),
                    subtitle = stringResource(R.string.settings_shared_folders_subtitle),
                    onClick = onSharedFoldersClick,
                    selected = selectedRow == "SharedFolders",
                )
                SettingsItem(
                    icon = Icons.Outlined.FolderShared,
                    iconColor = Color(0xFFFF9500),
                    title = stringResource(R.string.settings_mount_external_folders),
                    subtitle = stringResource(R.string.settings_mount_external_folders_subtitle),
                    onClick = onMountedFoldersClick,
                    selected = selectedRow == "MountedFolders",
                )
                SettingsItem(
                    icon = Icons.Outlined.Backup,
                    iconColor = Color(0xFF34C759),
                    title = stringResource(R.string.settings_backup_restore),
                    subtitle = stringResource(R.string.settings_backup_restore_subtitle),
                    onClick = onBackupClick,
                    selected = selectedRow == "Backup",
                    showDivider = false,
                )
            }

            // -- Network -- [FEAT-261021-04, iOS c77be4fb6] its own section below
            // Storage: Network Routing, Tailscale, Proxies and the Shell
            // Container DNS (until now only on the Rootfs page).
            SettingsSection(title = stringResource(R.string.network_title)) {
                SettingsItem(
                    icon = Icons.Outlined.Lan,
                    iconColor = Color(0xFF007AFF),
                    title = stringResource(R.string.network_routing_title),
                    subtitle = null,
                    onClick = onNetworkClick,
                    selected = selectedRow == "Network",
                )
                SettingsItem(
                    icon = Icons.Outlined.VpnLock,
                    iconColor = Color(0xFF5856D6),
                    title = stringResource(R.string.network_tailscale),
                    subtitle = null,
                    onClick = onTailscaleClick,
                    selected = selectedRow == "Tailscale",
                )
                SettingsItem(
                    icon = Icons.Outlined.Router,
                    iconColor = Color(0xFFFF9500),
                    title = stringResource(R.string.network_proxies),
                    subtitle = null,
                    onClick = onProxiesClick,
                    selected = selectedRow == "Proxies",
                )
                SettingsItem(
                    icon = Icons.Outlined.Dns,
                    iconColor = Color(0xFF8E8E93),
                    title = stringResource(R.string.network_container_dns),
                    subtitle = null,
                    onClick = onContainerDnsClick,
                    selected = selectedRow == "ContainerDns",
                    showDivider = false,
                )
            }

            // -- Permissions --
            SettingsSection(title = stringResource(R.string.settings_section_permissions)) {
                SettingsItem(
                    icon = Icons.Outlined.Shield,
                    iconColor = Color(0xFF007AFF),
                    title = stringResource(R.string.settings_section_permissions),
                    subtitle = stringResource(R.string.settings_permissions_subtitle),
                    onClick = onPermissionsClick,
                    selected = selectedRow == "Permissions",
                    showDivider = false,
                )
            }

            // -- Background & Notifications (T50) --
            SettingsSection(
                title = stringResource(R.string.bg_section_header),
                footer = stringResource(R.string.bg_section_footer),
            ) {
                SettingsItem(
                    icon = Icons.Outlined.BatteryFull,
                    iconColor = Color(0xFFFF9500),
                    title = stringResource(R.string.bg_section_header),
                    subtitle = stringResource(R.string.bg_section_subtitle),
                    onClick = onBackgroundClick,
                    selected = selectedRow == "Background",
                    showDivider = false,
                )
            }

            // -- Logs --
            SettingsSection(title = stringResource(R.string.settings_section_logs)) {
                SettingsItem(
                    icon = Icons.Outlined.Description,
                    iconColor = Color(0xFF007AFF),
                    title = stringResource(R.string.settings_section_logs),
                    subtitle = stringResource(R.string.settings_logs_subtitle),
                    onClick = onLogsClick,
                    selected = selectedRow == "Logs",
                    showDivider = false,
                )
            }

            // -- About --
            SettingsSection(title = stringResource(R.string.settings_section_about)) {
                // [T-update-channels] The update badge's Settings layer.
                val updateBadge by com.sadabmunshi.trio.data.UpdateStateStore.hasUpdateBadge.collectAsState()
                SettingsItem(
                    icon = Icons.Outlined.Info,
                    iconColor = Color(0xFF007AFF),
                    title = stringResource(R.string.settings_about_trio),
                    subtitle = stringResource(R.string.settings_about_subtitle),
                    onClick = onAboutClick,
                    selected = selectedRow == "About",
                    badge = updateBadge,
                )
                // [FEAT-261115-03, UI-261115-24] Sections another module registered
                // through SettingsExtensions: one row each, and the section's
                // own rows live on its page (trio://settings/ext/<id>), never
                // on this list. None in this repository, so nothing is drawn.
                com.sadabmunshi.trio.ui.ext.SettingsExtensionList { section ->
                    SettingsItem(
                        icon = section.icon,
                        iconColor = Color(0xFF007AFF),
                        title = section.title(),
                        subtitle = null,
                        onClick = { onExtensionClick(section.id) },
                        selected = selectedRow == "Extension",
                    )
                }
                SettingsItem(
                    icon = Icons.Outlined.FrontHand,
                    iconColor = Color(0xFF007AFF),
                    title = stringResource(R.string.settings_privacy_policy),
                    subtitle = null,
                    // iOS canonical URL — ContentView.swift / AddProviderView.swift
                    onClick = { openExternalUrl(context, "https://sadab-munshi.github.io/Trio/privacy-policy.html") },
                )
                SettingsItem(
                    icon = Icons.Outlined.Feedback,
                    iconColor = Color(0xFF007AFF),
                    title = stringResource(R.string.settings_feedback),
                    subtitle = null,
                    onClick = { showFeedbackSheet = true },
                    showDivider = false,
                )
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    if (showFeedbackSheet) {
        ModalBottomSheet(onDismissRequest = { showFeedbackSheet = false }) {
            Column(modifier = Modifier.padding(bottom = 24.dp)) {
                FeedbackSheetItem(
                    icon = Icons.Outlined.BugReport,
                    title = stringResource(R.string.settings_submit_github_issues),
                    onClick = {
                        showFeedbackSheet = false
                        openExternalUrl(context, buildBugReportUrl(context))
                    },
                )
                FeedbackSheetItem(
                    icon = Icons.AutoMirrored.Outlined.Send,
                    title = stringResource(R.string.settings_feedback_telegram),
                    onClick = {
                        showFeedbackSheet = false
                        openExternalUrl(context, "https://t.me/+2NzhOJuzRyI1YmM1")
                    },
                )
                FeedbackSheetItem(
                    icon = Icons.Outlined.Email,
                    title = stringResource(R.string.settings_feedback_email),
                    onClick = {
                        showFeedbackSheet = false
                        openExternalUrl(context, buildFeedbackMailto(context))
                    },
                )
            }
        }
    }
}

@Composable
private fun FeedbackSheetItem(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    iconColor: Color,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    showDivider: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iconColor.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = iconColor, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        androidx.compose.material3.Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    }
    if (showDivider) {
        androidx.compose.material3.HorizontalDivider(
            modifier = Modifier.padding(start = 66.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        )
    }
}

@Composable
private fun TrioAuthAccountSection() {
    if (!TrioAuthRepository.isConfigured()) return
    val context = LocalContext.current
    val repository = remember(context) {
        runCatching { TrioAuthRepository.get(context.applicationContext) }.getOrNull()
    } ?: return
    val status by repository.sessionStatus.collectAsState()
    val session = (status as? SessionStatus.Authenticated)?.session ?: return
    val userId = session.user?.id?.takeIf(String::isNotBlank) ?: return
    val accessToken = session.accessToken
    val email = session.user?.email.orEmpty()
    val profileRepository = remember(context, userId) {
        runCatching { ProfileAndConfigRepository(context.applicationContext) }.getOrNull()
    }
    val chatSyncRepository = remember(context) {
        runCatching { ChatCloudSyncRepository.get(context.applicationContext) }.getOrNull()
    }
    val syncStateHolder = chatSyncRepository?.state?.collectAsState()
    val syncState = syncStateHolder?.value ?: com.sadabmunshi.trio.data.sync.ChatCloudSyncState()
    var chatSyncEnabled by remember(userId) { mutableStateOf(false) }
    var chatSyncLoading by remember(userId) { mutableStateOf(true) }
    var chatSyncBusy by remember(userId) { mutableStateOf(false) }
    var chatSyncError by remember(userId) { mutableStateOf(false) }
    var showSignOut by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var signOutFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(userId, accessToken, profileRepository) {
        chatSyncLoading = true
        val profileStore = profileRepository
        if (profileStore == null || chatSyncRepository == null) {
            chatSyncLoading = false
            chatSyncError = true
            return@LaunchedEffect
        }
        val cached = withContext(Dispatchers.IO) { profileStore.cachedProfile(userId) }
        chatSyncEnabled = cached?.chatSyncEnabledOrFalse() == true
        try {
            val result = withContext(Dispatchers.IO) { profileStore.fetchProfile(userId, accessToken) }
            chatSyncEnabled = result.chatSyncEnabledOrFalse()
            chatSyncRepository?.setConsentState(userId, chatSyncEnabled)
            chatSyncError = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            chatSyncError = true
        } finally {
            chatSyncLoading = false
        }
    }

    SettingsSection(
        title = stringResource(R.string.trio_auth_account_section),
        footer = stringResource(R.string.trio_chat_sync_footer),
    ) {
        SettingsItem(
            icon = Icons.Outlined.Lock,
            iconColor = Color(0xFF4F46E5),
            title = stringResource(R.string.trio_auth_account_section),
            subtitle = if (email.isBlank()) null else stringResource(R.string.trio_auth_signed_in_as, email),
            onClick = {
                signOutFailed = false
                showSignOut = true
            },
            showDivider = true,
        )
        SettingsSwitchRow(
            icon = Icons.Outlined.Cloud,
            iconColor = Color(0xFF0B7A75),
            title = stringResource(R.string.trio_chat_sync_title),
            subtitle = stringResource(R.string.trio_chat_sync_subtitle),
            checked = chatSyncEnabled,
            enabled = !chatSyncLoading && !chatSyncBusy && !chatSyncError &&
                profileRepository != null && chatSyncRepository != null,
            onCheckedChange = { enabled ->
                val profileStore = profileRepository ?: return@SettingsSwitchRow
                val syncStore = chatSyncRepository ?: return@SettingsSwitchRow
                scope.launch {
                    chatSyncBusy = true
                    chatSyncError = false
                    try {
                        val updated = withContext(Dispatchers.IO) {
                            profileStore.setChatSyncEnabled(userId, enabled, accessToken)
                        }
                        chatSyncEnabled = updated.chatSyncEnabled
                        syncStore.setConsentState(userId, updated.chatSyncEnabled)
                        if (updated.chatSyncEnabled) syncStore.startAutoSync(userId, accessToken)
                        else syncStore.stopAutoSync(userId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        chatSyncError = true
                    } finally {
                        chatSyncBusy = false
                    }
                }
            },
            showDivider = true,
        )
        SettingsItem(
            icon = Icons.Outlined.Cloud,
            iconColor = Color(0xFF0B7A75),
            title = stringResource(R.string.trio_chat_sync_now),
            subtitle = when {
                chatSyncError || (syncState.userId == userId && syncState.failed) ->
                    stringResource(R.string.trio_chat_sync_error)
                chatSyncBusy -> stringResource(R.string.trio_chat_sync_saving)
                syncState.userId == userId && syncState.syncing -> stringResource(R.string.trio_chat_sync_running)
                syncState.userId == userId && syncState.lastSyncedAt != null ->
                    stringResource(
                        R.string.trio_chat_sync_last_at,
                        java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
                            .format(java.util.Date(syncState.lastSyncedAt)),
                    )
                chatSyncEnabled -> stringResource(R.string.trio_chat_sync_ready)
                else -> stringResource(R.string.trio_chat_sync_disabled)
            },
            onClick = if (chatSyncEnabled && !chatSyncBusy && chatSyncRepository != null) ({
                scope.launch {
                    chatSyncBusy = true
                    chatSyncError = false
                    try {
                        withContext(Dispatchers.IO) { chatSyncRepository.syncNow(userId, accessToken) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        chatSyncError = true
                    } finally {
                        chatSyncBusy = false
                    }
                }
            }) else null,
            showDivider = false,
        )
    }

    if (showSignOut) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { if (!busy) showSignOut = false },
            title = { Text(stringResource(R.string.trio_auth_sign_out_confirm_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.trio_auth_sign_out_confirm_body))
                    if (signOutFailed) {
                        Text(
                            stringResource(R.string.trio_auth_sign_out_error),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            signOutFailed = false
                            try {
                                repository.signOut()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                signOutFailed = true
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text(stringResource(R.string.trio_auth_sign_out))
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { showSignOut = false },
                    enabled = !busy,
                ) {
                    Text(stringResource(R.string.trio_auth_cancel))
                }
            },
        )
    }
}

/**
 * Build the GitHub Issues "new bug report" URL with the body pre-filled
 * from the existing bug-report template. Platform / OS version / app
 * version / device model are injected so the report arrives ready to
 * triage instead of asking the user to fill in environment details.
 *
 * URL shape:
 *   https://github.com/Sadab-Munshi/Trio/issues/new
 *     ?template=bug_report.md
 *     &title=[Bug]
 *     &body=<percent-encoded markdown>
 *
 * The body is a Markdown template with sections for Problem Summary,
 * Basic Information (table — auto-filled), Steps to Reproduce, Error
 * Details (fenced code block), Expected Behavior, and Additional
 * Information.
 */
private fun buildBugReportUrl(context: android.content.Context): String {
    // [FIX-261030-14] Body built by FeedbackEnvironment so it can be tested;
    // it carries HarmonyOS, the sandbox mode and PRoot's seccomp state.
    val body = FeedbackEnvironment.current(context).issueBody()

    val encodedBody = java.net.URLEncoder.encode(body, "UTF-8")
    // Title carries a "[Bug] " prefix with a trailing space so the cursor
    // lands after it on GitHub's page; encode the space as %20 explicitly
    // since URLEncoder turns spaces into '+' which GitHub also accepts but
    // the spec calls for the literal "[Bug] " form.
    val title = java.net.URLEncoder.encode("[Bug] ", "UTF-8")
    return "https://github.com/Sadab-Munshi/Trio/issues/new" +
        "?template=bug_report.md" +
        "&title=$title" +
        "&body=$encodedBody"
}

/**
 * Compose a `mailto:` URL with a prefilled subject and body that include
 * app version, Android version, and device model. Mirrors iOS
 * `ContentView.makeFeedbackEmailURL()`.
 */
private fun buildFeedbackMailto(context: android.content.Context): String {
    val body = FeedbackEnvironment.current(context).mailBody()
    val subject = java.net.URLEncoder.encode("Trio Feedback", "UTF-8")
    val encodedBody = java.net.URLEncoder.encode(body, "UTF-8")
    return "mailto:dev@trio.app?subject=$subject&body=$encodedBody"
}

/**
 * A grouped settings section with header and optional footer, matching iOS grouped List sections.
 */
@Composable
private fun SettingsSection(
    title: String,
    footer: String? = null,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 20.dp),
    ) {
        // Section header
        Text(
            text = title.uppercaseForDisplay(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.5.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )

        // Section card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(color = MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            content()
        }

        // Section footer
        if (footer != null) {
            Text(
                text = footer,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                lineHeight = 16.sp,
            )
        }
    }
}

/**
 * A single settings row item with colored icon, title, optional subtitle, and chevron.
 * Styled to match iOS settings rows with SF Symbol-like colored circle icons.
 */
@Composable
private fun SettingsItem(
    icon: ImageVector,
    iconColor: Color,
    title: String,
    subtitle: String?,
    onClick: (() -> Unit)?,
    showDivider: Boolean = true,
    // [T-update-channels] A small dot before the chevron.
    badge: Boolean = false,
    /** [FEAT-261103-01] The page beside the list on a pad is this row's. */
    selected: Boolean = false,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent)
                .clickable(enabled = onClick != null) { onClick?.invoke() }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Colored circle icon (matching iOS settings style)
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .background(
                        color = iconColor,
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
            }

            Spacer(Modifier.width(14.dp))

            // Title + subtitle
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (badge) {
                UpdateBadgeDot()
                Spacer(Modifier.width(8.dp))
            }

            // Chevron only when the row is actionable.
            if (onClick != null) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        // Divider between items (inset to match icon alignment)
        if (showDivider) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 58.dp, end = 14.dp)
                    .height(0.5.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            )
        }
    }
}

