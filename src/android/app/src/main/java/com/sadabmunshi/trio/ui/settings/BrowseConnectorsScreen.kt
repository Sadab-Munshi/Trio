package com.sadabmunshi.trio.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.sadabmunshi.trio.BuildConfig
import com.sadabmunshi.trio.R
import com.sadabmunshi.trio.auth.OAuthCallbackHolder
import com.sadabmunshi.trio.auth.TrioAuthRepository
import io.github.jan.supabase.auth.status.SessionStatus
import com.sadabmunshi.trio.connectors.ConnectorsRepository
import com.sadabmunshi.trio.connectors.ConnectorsUiState
import com.sadabmunshi.trio.connectors.ConnectorCatalogEntry
import com.sadabmunshi.trio.connectors.ConnectorHeaderField
import com.sadabmunshi.trio.connectors.ConnectorOAuthCallbackResult
import com.sadabmunshi.trio.connectors.ConnectorOAuthProvider
import com.sadabmunshi.trio.connectors.ConnectorsRepository.Companion.isPendingOAuthCallback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Cloud connector catalog, account connection controls and device-local MCP header credentials. */
@Composable
fun BrowseConnectorsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val repository = remember(context) { ConnectorsRepository.get(context.applicationContext) }
    val uiState by repository.state.collectAsState()
    val authRepository = remember(context) {
        runCatching { TrioAuthRepository.get(context.applicationContext) }.getOrNull()
    }
    var authStatus by remember(authRepository) { mutableStateOf<SessionStatus?>(null) }
    LaunchedEffect(authRepository) {
        val auth = authRepository
        if (auth == null) {
            authStatus = null
        } else {
            auth.sessionStatus.collect { status -> authStatus = status }
        }
    }

    val session = (authStatus as? SessionStatus.Authenticated)?.session
    val userId = session?.user?.id?.takeIf(String::isNotBlank)
    val accessToken = session?.accessToken?.takeIf(String::isNotBlank)
    val signedIn = userId != null && accessToken != null
    val scope = rememberCoroutineScope()
    var credentialConnector by remember { mutableStateOf<ConnectorCatalogEntry?>(null) }
    val notify: (Int) -> Unit = remember(context) {
        { message -> Toast.makeText(context, context.getString(message), Toast.LENGTH_SHORT).show() }
    }

    LaunchedEffect(repository, userId, accessToken) {
        repository.refresh(userId, accessToken)
    }

    // MainActivity publishes this process-local event for both warm and cold
    // deep links. Only an unexpired state started by this repository is consumed.
    LaunchedEffect(repository, userId, accessToken) {
        val currentUser = userId ?: return@LaunchedEffect
        val token = accessToken ?: return@LaunchedEffect
        OAuthCallbackHolder.callbacks.filterNotNull().collect { callback ->
            val belongsToConnectorFlow = withContext(Dispatchers.IO) {
                isPendingOAuthCallback(context.applicationContext, callback.state)
            }
            if (!belongsToConnectorFlow) {
                OAuthCallbackHolder.consumeIfCurrent(callback)
                return@collect
            }
            if (!OAuthCallbackHolder.consumeIfCurrent(callback)) return@collect
            when (repository.handleOAuthCallback(callback, currentUser, token)) {
                ConnectorOAuthCallbackResult.Connected -> notify(R.string.connectors_oauth_connected)
                ConnectorOAuthCallbackResult.ConnectedDisabled -> notify(R.string.connectors_oauth_connected_disabled)
                ConnectorOAuthCallbackResult.Failed -> notify(R.string.connectors_oauth_error)
                ConnectorOAuthCallbackResult.Ignored -> Unit
            }
        }
    }

    val refresh: () -> Unit = {
        scope.launch { repository.refresh(userId, accessToken) }
    }
    val toggleConnector: (ConnectorCatalogEntry, Boolean) -> Unit = { connector, checked ->
        val id = userId
        val token = accessToken
        if (id != null && token != null) {
            scope.launch {
                runCatching { repository.setConnectorEnabled(connector.id, checked, id, token) }
                    .onFailure { notify(R.string.connectors_toggle_error) }
            }
        }
    }
    val startOAuth: (ConnectorOAuthProvider) -> Unit = { provider ->
        val id = userId
        val token = accessToken
        if (id != null && token != null) {
            startProviderAuthorization(provider, repository, id, token, context, notify, scope)
        }
    }
    val disconnectOAuth: (ConnectorOAuthProvider) -> Unit = { provider ->
        val id = userId
        val token = accessToken
        if (id != null && token != null) {
            scope.launch {
                runCatching { repository.disconnectOAuth(provider, id, token) }
                    .onSuccess { notify(R.string.connectors_oauth_disconnected) }
                    .onFailure { notify(R.string.connectors_oauth_error) }
            }
        }
    }

    SettingsScaffold(
        title = stringResource(R.string.connectors_title),
        onBack = onBack,
        actions = {
            IconButton(onClick = refresh, enabled = !uiState.loading) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = stringResource(R.string.connectors_refresh),
                )
            }
        },
    ) {
        when {
            repository.isUnconfiguredLocalMode -> ConnectorNotice(
                text = stringResource(R.string.connectors_local_mode),
                icon = Icons.Outlined.Info,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            !repository.isConfigured -> ConnectorNotice(
                text = stringResource(R.string.connectors_configuration_incomplete),
                icon = Icons.Outlined.Info,
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            )
            !signedIn -> ConnectorNotice(
                text = stringResource(R.string.connectors_sign_in_required),
                icon = Icons.Outlined.Info,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }

        if (uiState.offline) {
            ConnectorNotice(
                text = stringResource(R.string.connectors_offline),
                icon = Icons.Outlined.Info,
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }

        if (uiState.loading && uiState.catalog.isEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.connectors_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        val featured = uiState.catalog.filter { it.featured }
        val allConnectors = uiState.catalog.filterNot { it.featured }
        if (featured.isNotEmpty()) {
            SettingsSection(header = stringResource(R.string.connectors_featured)) {
                featured.forEachIndexed { index, connector ->
                    ConnectorCard(
                        connector = connector,
                        state = uiState,
                        canManage = repository.isConfigured && signedIn,
                        repository = repository,
                        onToggle = { checked -> toggleConnector(connector, checked) },
                        onOAuthStart = startOAuth,
                        onOAuthDisconnect = disconnectOAuth,
                        onConfigureHeaders = { credentialConnector = connector },
                        showDivider = index < featured.lastIndex,
                    )
                }
            }
        }

        if (allConnectors.isNotEmpty() || featured.isEmpty()) {
            SettingsSection(header = stringResource(R.string.connectors_all)) {
                when {
                    allConnectors.isNotEmpty() -> allConnectors.forEachIndexed { index, connector ->
                        ConnectorCard(
                            connector = connector,
                            state = uiState,
                            canManage = repository.isConfigured && signedIn,
                            repository = repository,
                            onToggle = { checked -> toggleConnector(connector, checked) },
                            onOAuthStart = startOAuth,
                            onOAuthDisconnect = disconnectOAuth,
                            onConfigureHeaders = { credentialConnector = connector },
                            showDivider = index < allConnectors.lastIndex,
                        )
                    }
                    !uiState.loading -> ConnectorEmptyState()
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    credentialConnector?.let { connector ->
        HeaderCredentialsDialog(
            connector = connector,
            repository = repository,
            notify = notify,
            onDismiss = { credentialConnector = null },
        )
    }
}

@Composable
private fun ConnectorCard(
    connector: ConnectorCatalogEntry,
    state: ConnectorsUiState,
    canManage: Boolean,
    repository: ConnectorsRepository,
    onToggle: (Boolean) -> Unit,
    onOAuthStart: (ConnectorOAuthProvider) -> Unit,
    onOAuthDisconnect: (ConnectorOAuthProvider) -> Unit,
    onConfigureHeaders: () -> Unit,
    showDivider: Boolean,
) {
    val provider = ConnectorOAuthProvider.forAuthType(connector.authType)
    val connection = provider?.let(state::connection)
    val enabled = state.isEnabled(connector.id)
    val busy = connector.id in state.togglingConnectorIds
    val minimumVersion = connector.minAppVersion?.takeIf(String::isNotBlank)
    val needsNewerApp = minimumVersion != null &&
        com.sadabmunshi.trio.auth.NumericSemVer.isBelowMinimum(BuildConfig.VERSION_NAME, minimumVersion)
    val headerFields = connector.headerFields

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(42.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Cloud,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(9.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(connector.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (connector.category.isNotBlank()) {
                    Text(
                        stringResource(R.string.connectors_category, connector.category.replace('_', ' ')),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Switch(
                    checked = enabled,
                    onCheckedChange = onToggle,
                    enabled = canManage && !busy && (!needsNewerApp || enabled),
                )
                Text(
                    stringResource(if (enabled) R.string.connectors_enabled else R.string.connectors_disabled),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        connector.description?.takeIf(String::isNotBlank)?.let { description ->
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        minimumVersion?.let { minimum ->
            Text(
                text = stringResource(
                    if (needsNewerApp) R.string.connectors_requires_version else R.string.connectors_minimum_version,
                    minimum,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (needsNewerApp) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        if (provider != null) {
            val connectedEmail = connection?.providerEmail?.takeIf(String::isNotBlank)
            val statusText = when {
                connection?.connected == true && connectedEmail != null ->
                    stringResource(R.string.connectors_connected_as, connectedEmail)
                connection?.connected == true -> stringResource(R.string.connectors_connected)
                else -> stringResource(R.string.connectors_not_connected)
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = if (connection?.connected == true) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (connection?.connected == true) {
                    OutlinedButton(
                        onClick = { onOAuthDisconnect(provider) },
                        enabled = canManage && provider !in state.oauthBusyProviders,
                    ) { Text(stringResource(R.string.connectors_disconnect)) }
                } else {
                    Button(
                        onClick = { onOAuthStart(provider) },
                        enabled = canManage && provider !in state.oauthBusyProviders && !needsNewerApp,
                    ) { Text(stringResource(R.string.connectors_connect)) }
                }
                if (provider in state.oauthBusyProviders) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            }
        } else if (connector.kind == "builtin_local") {
            Text(
                stringResource(R.string.connectors_available),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        if (headerFields.isNotEmpty()) {
            OutlinedButton(
                onClick = onConfigureHeaders,
                modifier = Modifier.padding(top = 8.dp),
                enabled = repository.isConfigured,
            ) {
                Text(stringResource(R.string.connectors_configure_headers))
            }
        }
    }

    if (showDivider) {
        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
        )
    }
}

@Composable
private fun ConnectorNotice(
    text: String,
    icon: ImageVector,
    color: Color,
    contentColor: Color,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(16.dp),
        color = color,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(20.dp))
            Text(text, color = contentColor, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ConnectorEmptyState() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            Icons.Outlined.Cloud,
            contentDescription = null,
            modifier = Modifier.size(40.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
        )
        Text(stringResource(R.string.connectors_empty_title), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(R.string.connectors_empty_message),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun HeaderCredentialsDialog(
    connector: ConnectorCatalogEntry,
    repository: ConnectorsRepository,
    notify: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val fields = connector.headerFields
    val dialogScope = rememberCoroutineScope()
    var values by remember(connector.slug, fields) {
        mutableStateOf(fields.associate { field -> field.name to "" })
    }
    var savedFields by remember(connector.slug, fields) { mutableStateOf<Set<String>>(emptySet()) }
    var validationError by remember(connector.slug) { mutableStateOf(false) }
    var storageError by remember(connector.slug) { mutableStateOf(false) }
    var saving by remember(connector.slug) { mutableStateOf(false) }

    LaunchedEffect(connector.slug, fields) {
        try {
            savedFields = withContext(Dispatchers.IO) {
                repository.configuredHeaderNames(connector.slug, fields.map(ConnectorHeaderField::name))
            }
        } catch (_: Exception) {
            storageError = true
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(R.string.connectors_credentials_title, connector.name)) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    stringResource(R.string.connectors_credentials_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                fields.forEach { field ->
                    OutlinedTextField(
                        value = values[field.name].orEmpty(),
                        onValueChange = { value -> values = values + (field.name to value) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(field.label ?: field.name) },
                        placeholder = { Text(field.name) },
                        supportingText = {
                            when {
                                validationError && field.required && values[field.name].isNullOrBlank() && field.name !in savedFields ->
                                    Text(stringResource(R.string.connectors_credentials_required), color = MaterialTheme.colorScheme.error)
                                field.name in savedFields -> Text(stringResource(R.string.connectors_credentials_saved))
                                field.required -> Text(stringResource(R.string.connectors_credentials_required))
                                else -> Text(stringResource(R.string.connectors_credentials_optional))
                            }
                        },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true,
                    )
                    field.description?.takeIf(String::isNotBlank)?.let { description ->
                        Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(
                    stringResource(R.string.connectors_credentials_keep_blank),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (storageError) {
                    Text(stringResource(R.string.connectors_credentials_error), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !saving,
                onClick = {
                    val missingRequired = fields.any { field ->
                        field.required && values[field.name].isNullOrBlank() && field.name !in savedFields
                    }
                    if (missingRequired) {
                        validationError = true
                        return@TextButton
                    }
                    saving = true
                    val enteredValues = values.filterValues(String::isNotBlank)
                    dialogScope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                repository.saveHeaderCredentials(connector.slug, enteredValues)
                            }
                            savedFields = withContext(Dispatchers.IO) {
                                repository.configuredHeaderNames(connector.slug, fields.map(ConnectorHeaderField::name))
                            }
                            values = fields.associate { field -> field.name to "" }
                            notify(R.string.connectors_credentials_saved)
                            saving = false
                            onDismiss()
                        } catch (_: Exception) {
                            storageError = true
                            saving = false
                        }
                    }
                },
            ) { Text(stringResource(R.string.connectors_credentials_save)) }
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (savedFields.isNotEmpty()) {
                    TextButton(
                        enabled = !saving,
                        onClick = {
                            saving = true
                            dialogScope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        repository.clearHeaderCredentials(connector.slug)
                                    }
                                    savedFields = emptySet()
                                    values = fields.associate { field -> field.name to "" }
                                    notify(R.string.connectors_credentials_clear_done)
                                } catch (_: Exception) {
                                    storageError = true
                                } finally {
                                    saving = false
                                }
                            }
                        },
                    ) { Text(stringResource(R.string.connectors_credentials_clear)) }
                }
                TextButton(onClick = onDismiss, enabled = !saving) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

private fun startProviderAuthorization(
    provider: ConnectorOAuthProvider,
    repository: ConnectorsRepository,
    userId: String,
    accessToken: String,
    context: Context,
    notify: (Int) -> Unit,
    scope: CoroutineScope,
) {
    scope.launch {
        try {
            val url = repository.startOAuth(provider, userId, accessToken)
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            notify(R.string.connectors_browser_error)
        } catch (_: Exception) {
            notify(R.string.connectors_oauth_error)
        }
    }
}
