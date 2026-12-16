package com.sadabmunshi.trio.ui.auth

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.sadabmunshi.trio.BuildConfig
import com.sadabmunshi.trio.R
import com.sadabmunshi.trio.auth.LaunchCheckResult
import com.sadabmunshi.trio.auth.NumericSemVer
import com.sadabmunshi.trio.auth.ProfileAndConfigRepository
import com.sadabmunshi.trio.auth.ProfileFetchResult
import com.sadabmunshi.trio.auth.chatSyncEnabledOrFalse
import com.sadabmunshi.trio.auth.TrioAuthRepository
import com.sadabmunshi.trio.auth.UserProfileRecord
import com.sadabmunshi.trio.data.sync.ChatCloudSyncRepository
import com.sadabmunshi.trio.ui.components.openExternalUrl
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.exceptions.HttpRequestException
import io.github.jan.supabase.exceptions.RestException
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private const val PRIVACY_POLICY_URL = "https://sadab-munshi.github.io/Trio/privacy-policy.html"
private const val RESEND_COOLDOWN_MILLIS = 30_000L

/**
 * Keeps the existing Trio app available in builds without Auth configuration.
 * Configured builds fail closed if encrypted auth storage cannot be opened.
 */
@Composable
internal fun TrioAuthGate(content: @Composable () -> Unit) {
    if (!TrioAuthRepository.isConfigured()) {
        content()
        return
    }

    val context = LocalContext.current.applicationContext
    var repository by remember(context) { mutableStateOf<TrioAuthRepository?>(null) }
    var initializationFinished by remember(context) { mutableStateOf(false) }
    var initializationFailed by remember(context) { mutableStateOf(false) }
    var retryNumber by remember(context) { mutableIntStateOf(0) }

    LaunchedEffect(context, retryNumber) {
        initializationFinished = false
        initializationFailed = false
        try {
            repository = withContext(Dispatchers.IO) { TrioAuthRepository.get(context) }
            initializationFailed = repository == null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            repository = null
            initializationFailed = true
        } finally {
            initializationFinished = true
        }
    }

    when {
        !initializationFinished -> AuthMessageScreen(
            title = stringResource(R.string.trio_auth_loading),
            showProgress = true,
        )
        initializationFailed || repository == null -> AuthStorageUnavailableScreen {
            retryNumber++
        }
        else -> AuthenticatedGate(requireNotNull(repository), content)
    }
}

@Composable
private fun AuthenticatedGate(repository: TrioAuthRepository, content: @Composable () -> Unit) {
    val status by repository.sessionStatus.collectAsState()
    val callbackError by repository.callbackError.collectAsState()

    when (val current = status) {
        SessionStatus.Initializing -> AuthMessageScreen(
            title = stringResource(R.string.trio_auth_loading),
            showProgress = true,
        )
        is SessionStatus.Authenticated -> {
            val user = current.session.user
            val metadata = user?.userMetadata
            AuthenticatedProfileGate(
                authRepository = repository,
                userId = user?.id.orEmpty(),
                email = user?.email,
                accessToken = current.session.accessToken,
                metadataDisplayName = metadata.stringValue("full_name") ?: metadata.stringValue("name"),
                content = content,
            )
        }
        is SessionStatus.NotAuthenticated,
        is SessionStatus.RefreshFailure -> SignInScreen(repository, callbackError)
    }
}

private sealed interface ProfileGateUiState {
    data object Loading : ProfileGateUiState
    data class Loaded(val result: ProfileFetchResult) : ProfileGateUiState
    data object Failed : ProfileGateUiState
}

private sealed interface LaunchGateUiState {
    data object Loading : LaunchGateUiState
    data class Loaded(val result: LaunchCheckResult) : LaunchGateUiState
    data object Failed : LaunchGateUiState
}

@Composable
private fun AuthenticatedProfileGate(
    authRepository: TrioAuthRepository,
    userId: String,
    email: String?,
    accessToken: String,
    metadataDisplayName: String?,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    var profileRepository by remember(context, userId) { mutableStateOf<ProfileAndConfigRepository?>(null) }
    var initializationFinished by remember(context, userId) { mutableStateOf(false) }
    var initializationFailed by remember(context, userId) { mutableStateOf(false) }
    var hasCachedProfile by remember(userId) { mutableStateOf(false) }
    var retryNumber by remember(userId) { mutableIntStateOf(0) }
    var profileState by remember(userId) { mutableStateOf<ProfileGateUiState>(ProfileGateUiState.Loading) }
    var launchState by remember(userId) { mutableStateOf<LaunchGateUiState>(LaunchGateUiState.Loading) }
    val chatSyncRepository = remember(context) {
        runCatching { ChatCloudSyncRepository.get(context) }.getOrNull()
    }
    val chatSyncEnabled = (profileState as? ProfileGateUiState.Loaded)
        ?.result
        ?.chatSyncEnabledOrFalse() == true

    LaunchedEffect(userId, accessToken, chatSyncEnabled, chatSyncRepository) {
        val syncRepository = chatSyncRepository ?: return@LaunchedEffect
        if (chatSyncEnabled) syncRepository.startAutoSync(userId, accessToken)
        else syncRepository.stopAutoSync(userId)
    }
    DisposableEffect(chatSyncRepository, userId) {
        onDispose { chatSyncRepository?.stopAutoSync(userId) }
    }

    LaunchedEffect(context, userId, retryNumber) {
        profileRepository = null
        initializationFinished = false
        initializationFailed = false
        hasCachedProfile = false
        profileState = ProfileGateUiState.Loading
        launchState = LaunchGateUiState.Loading
        try {
            val dataRepository = withContext(Dispatchers.IO) { ProfileAndConfigRepository(context) }
            val cachedProfile = withContext(Dispatchers.IO) { dataRepository.cachedProfile(userId) }
            val cachedLaunchChecks = withContext(Dispatchers.IO) { dataRepository.cachedLaunchChecks(userId) }
            hasCachedProfile = cachedProfile != null
            if (cachedProfile != null) profileState = ProfileGateUiState.Loaded(cachedProfile)
            if (cachedLaunchChecks != null) launchState = LaunchGateUiState.Loaded(cachedLaunchChecks)
            profileRepository = dataRepository
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            initializationFailed = true
        } finally {
            initializationFinished = true
        }
    }

    LaunchedEffect(profileRepository, userId, accessToken) {
        val dataRepository = profileRepository ?: return@LaunchedEffect
        launch {
            try {
                profileState = ProfileGateUiState.Loaded(dataRepository.fetchProfile(userId, accessToken))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Existing encrypted profile data is sufficient to keep the
                // workspace/onboarding visible while this refresh fails.
                if (!hasCachedProfile) profileState = ProfileGateUiState.Failed
            }
        }
        launch {
            try {
                launchState = LaunchGateUiState.Loaded(dataRepository.fetchLaunchChecks(userId, accessToken))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Launch policy is refreshed silently once the user has a local profile.
                if (!hasCachedProfile) launchState = LaunchGateUiState.Failed
            }
        }
    }

    val retry: () -> Unit = { retryNumber++ }
    when {
        !initializationFinished -> AuthCacheLookupScreen()
        initializationFailed || profileRepository == null -> AuthMessageScreen(
            title = stringResource(R.string.trio_profile_check_failed_title),
            body = stringResource(R.string.trio_profile_check_failed_body),
            action = retry,
            actionLabel = stringResource(R.string.trio_auth_retry),
        )
        profileState is ProfileGateUiState.Loading -> AuthMessageScreen(
            title = stringResource(R.string.trio_profile_checking),
            showProgress = true,
        )
        profileState is ProfileGateUiState.Failed -> AuthMessageScreen(
            title = stringResource(R.string.trio_profile_check_failed_title),
            body = stringResource(R.string.trio_profile_check_failed_body),
            action = retry,
            actionLabel = stringResource(R.string.trio_auth_retry),
        )
        else -> {
            val dataRepository = requireNotNull(profileRepository)
            when (val profileResult = (profileState as ProfileGateUiState.Loaded).result) {
                is ProfileFetchResult.Remote,
                is ProfileFetchResult.Cached -> {
                    val profile = when (profileResult) {
                        is ProfileFetchResult.Remote -> profileResult.profile
                        is ProfileFetchResult.Cached -> profileResult.profile
                        else -> null
                    }
                    when {
                        profile?.hasCompletedOnboarding() == true -> LaunchChecksGate(
                            authRepository = authRepository,
                            state = launchState,
                            allowWorkspaceWhileChecking = hasCachedProfile,
                            onRetry = retry,
                            content = content,
                        )
                        profile?.hasRecordedConsents() != true -> PrivacyConsentScreen(
                            authRepository = authRepository,
                            profileRepository = dataRepository,
                            profile = profile,
                            userId = userId,
                            email = email,
                            accessToken = accessToken,
                            metadataDisplayName = metadataDisplayName,
                            onProfileSynced = { synced ->
                                profileState = ProfileGateUiState.Loaded(ProfileFetchResult.Remote(synced))
                            },
                        )
                        else -> DisplayNameScreen(
                            authRepository = authRepository,
                            profileRepository = dataRepository,
                            profile = requireNotNull(profile),
                            userId = userId,
                            email = email,
                            accessToken = accessToken,
                            metadataDisplayName = metadataDisplayName,
                            onProfileSynced = { synced ->
                                profileState = ProfileGateUiState.Loaded(ProfileFetchResult.Remote(synced))
                            },
                        )
                    }
                }
                ProfileFetchResult.CachedComplete -> LaunchChecksGate(
                    authRepository = authRepository,
                    state = launchState,
                    allowWorkspaceWhileChecking = hasCachedProfile,
                    onRetry = retry,
                    content = content,
                )
                ProfileFetchResult.Offline -> AuthMessageScreen(
                    title = stringResource(R.string.trio_profile_offline_title),
                    body = stringResource(R.string.trio_profile_offline_body),
                    action = retry,
                    actionLabel = stringResource(R.string.trio_auth_retry),
                )
            }
        }
    }
}

@Composable
private fun LaunchChecksGate(
    authRepository: TrioAuthRepository,
    state: LaunchGateUiState,
    allowWorkspaceWhileChecking: Boolean,
    onRetry: () -> Unit,
    content: @Composable () -> Unit,
) {
    when (state) {
        LaunchGateUiState.Loading -> if (allowWorkspaceWhileChecking) content() else AuthMessageScreen(
            title = stringResource(R.string.trio_launch_checks_loading),
            showProgress = true,
        )
        LaunchGateUiState.Failed -> if (allowWorkspaceWhileChecking) content() else AuthMessageScreen(
            title = stringResource(R.string.trio_launch_checks_failed_title),
            body = stringResource(R.string.trio_launch_checks_failed_body),
            action = onRetry,
            actionLabel = stringResource(R.string.trio_auth_retry),
        )
        is LaunchGateUiState.Loaded -> {
            val checks = state.result
            when {
                checks.minimumVersionReportedRemotely &&
                    NumericSemVer.isBelowMinimum(BuildConfig.VERSION_NAME, checks.config.minAppVersion) ->
                    UpdateRequiredScreen(checks.config.minAppVersion)
                checks.quotaStatusReportedRemotely &&
                    checks.quotaStatus.equals("suspended", ignoreCase = true) ->
                    SuspendedAccountScreen(authRepository, checks.suspensionReason)
                !allowWorkspaceWhileChecking &&
                    (!checks.minimumVersionReportedRemotely || !checks.quotaStatusReportedRemotely) -> AuthMessageScreen(
                        title = stringResource(R.string.trio_launch_checks_failed_title),
                        body = stringResource(R.string.trio_launch_checks_failed_body),
                        action = onRetry,
                        actionLabel = stringResource(R.string.trio_auth_retry),
                    )
                else -> content()
            }
        }
    }
}

@Composable
private fun AuthCacheLookupScreen() {
    // Read the per-user encrypted cache before deciding whether this is a
    // first-login check. Keep this brief local lookup free of the remote-check
    // message so returning users never see a false "Checking" screen.
    androidx.compose.foundation.layout.Box(modifier = Modifier.fillMaxSize()) {}
}

@Composable
private fun UpdateRequiredScreen(minimumVersion: String) {
    val context = LocalContext.current
    AuthMessageScreen(
        title = stringResource(R.string.trio_update_required_title),
        body = stringResource(R.string.trio_update_required_body, minimumVersion),
        action = { openExternalUrl(context, RELEASES_URL) },
        actionLabel = stringResource(R.string.trio_update_required_action),
    )
}

@Composable
private fun SuspendedAccountScreen(repository: TrioAuthRepository, reason: String?) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var signOutFailed by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.trio_user_suspended_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.trio_user_suspended_body), color = MaterialTheme.colorScheme.onSurfaceVariant)
        reason?.takeIf(String::isNotBlank)?.let {
            Spacer(Modifier.height(12.dp))
            Text(it.take(MAX_SUSPENSION_REASON_LENGTH), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (signOutFailed) {
            Spacer(Modifier.height(8.dp))
            AuthErrorText(stringResource(R.string.trio_auth_sign_out_error))
        }
        Spacer(Modifier.height(20.dp))
        Button(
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
    }
}

private const val RELEASES_URL = "https://github.com/Sadab-Munshi/Trio/releases"
private const val MAX_SUSPENSION_REASON_LENGTH = 500

@Composable
private fun SignInScreen(repository: TrioAuthRepository, callbackError: String?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var codeSent by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var resendDeadline by remember { mutableLongStateOf(0L) }
    var resendSeconds by remember { mutableIntStateOf(0) }

    LaunchedEffect(resendDeadline) {
        while (resendDeadline > 0L) {
            val remaining = (resendDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            resendSeconds = ((remaining + 999L) / 1_000L).toInt()
            if (remaining == 0L) break
            delay(250L)
        }
    }

    fun startResendCooldown() {
        resendDeadline = SystemClock.elapsedRealtime() + RESEND_COOLDOWN_MILLIS
        resendSeconds = 30
    }

    val validEmail = remember(email) {
        runCatching { TrioAuthRepository.requireEmail(email) }.isSuccess
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 36.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.trio_auth_title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = stringResource(R.string.trio_auth_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(28.dp))

        if (codeSent) {
            Text(
                text = stringResource(R.string.trio_auth_code_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.trio_auth_code_sent, email.trim()),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = code,
                onValueChange = { input ->
                    if (input.length <= 6 && input.all { it in '0'..'9' }) {
                        code = input
                        errorMessage = null
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.trio_auth_code_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    if (!TrioAuthRepository.isSixDigitCode(code)) {
                        errorMessage = context.getString(R.string.trio_auth_invalid_code)
                    } else {
                        scope.launch {
                            busy = true
                            errorMessage = null
                            try {
                                repository.verifyEmailCode(email, code)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                errorMessage = authErrorMessage(context, failure)
                            } finally {
                                busy = false
                            }
                        }
                    }
                },
                enabled = !busy && code.length == 6,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Text(stringResource(R.string.trio_auth_verify_code))
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        startResendCooldown()
                        scope.launch {
                            busy = true
                            errorMessage = null
                            try {
                                repository.resendEmailCode(email)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                errorMessage = authErrorMessage(context, failure)
                            } finally {
                                busy = false
                            }
                        }
                    },
                    enabled = !busy && resendSeconds == 0,
                ) {
                    Text(
                        if (resendSeconds > 0) stringResource(R.string.trio_auth_resend_countdown, resendSeconds)
                        else stringResource(R.string.trio_auth_resend_code),
                    )
                }
                TextButton(
                    onClick = {
                        codeSent = false
                        code = ""
                        errorMessage = null
                    },
                    enabled = !busy,
                ) {
                    Text(stringResource(R.string.trio_auth_change_email))
                }
            }
        } else {
            Text(
                text = stringResource(R.string.trio_auth_email_prompt),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = email,
                onValueChange = {
                    email = it
                    errorMessage = null
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.trio_auth_email_label)) },
                singleLine = true,
                enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
            )
            if (email.isNotBlank() && !validEmail) {
                Spacer(Modifier.height(4.dp))
                AuthErrorText(stringResource(R.string.trio_auth_invalid_email))
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    if (!validEmail) {
                        errorMessage = context.getString(R.string.trio_auth_invalid_email)
                    } else if (resendSeconds == 0) {
                        startResendCooldown()
                        scope.launch {
                            busy = true
                            errorMessage = null
                            try {
                                repository.sendEmailCode(email)
                                codeSent = true
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                errorMessage = authErrorMessage(context, failure)
                            } finally {
                                busy = false
                            }
                        }
                    }
                },
                enabled = !busy && validEmail && resendSeconds == 0,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else if (resendSeconds > 0) Text(stringResource(R.string.trio_auth_resend_countdown, resendSeconds))
                else Text(stringResource(R.string.trio_auth_send_code))
            }
            Spacer(Modifier.height(16.dp))
            OutlinedButton(
                onClick = {
                    scope.launch {
                        busy = true
                        errorMessage = null
                        try {
                            repository.startGoogleSignIn()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            errorMessage = authErrorMessage(context, failure)
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.trio_auth_google))
            }
        }

        if (!callbackError.isNullOrBlank()) {
            Spacer(Modifier.height(12.dp))
            AuthErrorText(stringResource(R.string.trio_auth_google_error))
        }
        if (!errorMessage.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            AuthErrorText(errorMessage.orEmpty())
        }

        Spacer(Modifier.height(24.dp))
        Text(
            text = stringResource(R.string.trio_auth_privacy_intro),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = { openExternalUrl(context, PRIVACY_POLICY_URL) }) {
            Text(stringResource(R.string.trio_auth_privacy_policy))
        }
    }
}

@Composable
private fun PrivacyConsentScreen(
    authRepository: TrioAuthRepository,
    profileRepository: ProfileAndConfigRepository,
    profile: UserProfileRecord?,
    userId: String,
    email: String?,
    accessToken: String,
    metadataDisplayName: String?,
    onProfileSynced: (UserProfileRecord) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var agreed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    AuthFormColumn {
        Text(
            stringResource(R.string.trio_auth_consent_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.trio_auth_consent_body), color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { openExternalUrl(context, PRIVACY_POLICY_URL) }) {
            Text(stringResource(R.string.trio_auth_privacy_policy))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = agreed, onCheckedChange = { agreed = it }, enabled = !busy)
            Text(stringResource(R.string.trio_auth_consent_checkbox))
        }
        if (!errorMessage.isNullOrBlank()) AuthErrorText(errorMessage.orEmpty())
        Button(
            onClick = {
                scope.launch {
                    busy = true
                    errorMessage = null
                    try {
                        val acceptedAt = authRepository.acceptPrivacyAndTerms()
                        val existingName = profile?.displayName?.takeIf(String::isNotBlank)
                            ?: metadataDisplayName?.takeIf { candidate ->
                                runCatching { TrioAuthRepository.normalizeDisplayName(candidate) }.isSuccess
                            }
                        val synced = profileRepository.upsertProfile(
                            userId = userId,
                            email = email ?: profile?.email,
                            displayName = existingName,
                            termsAcceptedAt = acceptedAt,
                            privacyAcceptedAt = acceptedAt,
                            marketingOptIn = profile?.marketingOptIn ?: false,
                            cloudSyncEnabled = profile?.cloudSyncEnabled ?: false,
                            accessToken = accessToken,
                        )
                        onProfileSynced(synced)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        errorMessage = authErrorMessage(context, failure)
                    } finally {
                        busy = false
                    }
                }
            },
            enabled = agreed && !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Text(stringResource(R.string.trio_auth_consent_continue))
        }
    }
}

@Composable
private fun DisplayNameScreen(
    authRepository: TrioAuthRepository,
    profileRepository: ProfileAndConfigRepository,
    profile: UserProfileRecord,
    userId: String,
    email: String?,
    accessToken: String,
    metadataDisplayName: String?,
    onProfileSynced: (UserProfileRecord) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember(profile.userId, profile.displayName, metadataDisplayName) {
        mutableStateOf(profile.displayName?.takeIf(String::isNotBlank) ?: metadataDisplayName.orEmpty())
    }
    var busy by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    AuthFormColumn {
        Text(
            stringResource(R.string.trio_auth_name_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.trio_auth_name_body), color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it.take(80)
                errorMessage = null
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.trio_auth_name_label)) },
            singleLine = true,
            enabled = !busy,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        if (!errorMessage.isNullOrBlank()) AuthErrorText(errorMessage.orEmpty())
        Button(
            onClick = {
                val validName = runCatching { TrioAuthRepository.normalizeDisplayName(name) }.isSuccess
                if (!validName) {
                    errorMessage = context.getString(R.string.trio_auth_name_invalid)
                } else {
                    scope.launch {
                        busy = true
                        errorMessage = null
                        try {
                            val savedName = authRepository.saveDisplayName(name)
                            val synced = profileRepository.upsertProfile(
                                userId = userId,
                                email = email ?: profile.email,
                                displayName = savedName,
                                termsAcceptedAt = profile.termsAcceptedAt,
                                privacyAcceptedAt = profile.privacyAcceptedAt,
                                marketingOptIn = profile.marketingOptIn,
                                cloudSyncEnabled = profile.cloudSyncEnabled,
                                accessToken = accessToken,
                            )
                            onProfileSynced(synced)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            errorMessage = authErrorMessage(context, failure)
                        } finally {
                            busy = false
                        }
                    }
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Text(stringResource(R.string.trio_auth_name_continue))
        }
    }
}

@Composable
private fun AuthStorageUnavailableScreen(onRetry: () -> Unit) {
    AuthMessageScreen(
        title = stringResource(R.string.trio_auth_storage_error_title),
        body = stringResource(R.string.trio_auth_storage_error_body),
        action = onRetry,
        actionLabel = stringResource(R.string.trio_auth_retry),
    )
}

@Composable
private fun AuthMessageScreen(
    title: String,
    body: String? = null,
    showProgress: Boolean = false,
    action: (() -> Unit)? = null,
    actionLabel: String? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (showProgress) {
            CircularProgressIndicator()
            Spacer(Modifier.height(20.dp))
        }
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        body?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (action != null && actionLabel != null) {
            Spacer(Modifier.height(20.dp))
            Button(onClick = action) { Text(actionLabel) }
        }
    }
}

@Composable
private fun AuthFormColumn(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 36.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        content()
    }
}

@Composable
private fun AuthErrorText(text: String) {
    Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
}

private fun JsonObject?.stringValue(key: String): String? =
    (this?.get(key) as? JsonPrimitive)?.contentOrNull

private fun authErrorMessage(context: Context, failure: Exception): String = when {
    failure is RestException && failure.statusCode == 429 ->
        context.getString(R.string.trio_auth_rate_limited)
    failure is java.io.IOException || failure is HttpRequestException || failure is HttpRequestTimeoutException ->
        context.getString(R.string.trio_auth_network_error)
    else -> context.getString(R.string.trio_auth_generic_error)
}
