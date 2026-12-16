package com.sadabmunshi.trio.provider

import android.content.Context
import com.sadabmunshi.trio.BuildConfig
import com.sadabmunshi.trio.auth.AppConfigRecord
import com.sadabmunshi.trio.auth.ProfileAndConfigRepository
import com.sadabmunshi.trio.auth.TrioAuthRepository
import com.sadabmunshi.trio.data.model.LLMError
import com.sadabmunshi.trio.data.model.LLMModel
import com.sadabmunshi.trio.provider.openai.OpenAIProvider

/** Builds the signed-in default provider for Trio's authenticated llm-proxy function. */
object TrioCloudProvider {
    const val DISPLAY_NAME = "Trio Cloud"
    private const val DEFAULT_MODEL_REFERENCE = "google:gemini-2.5-flash"

    /** Cloud is available only in a configured build with an authenticated Supabase session. */
    fun isAvailable(context: Context): Boolean = authenticatedRepository(context) != null

    /**
     * Creates a fresh OpenAI-compatible client for each chat binding. The
     * bearer is looked up for each request so refreshed auth sessions are used
     * without storing tokens in provider config or preferences.
     */
    fun create(context: Context, sessionId: String): OpenAIProvider? {
        val auth = authenticatedRepository(context) ?: return null
        val projectUrl = BuildConfig.SUPABASE_URL.trim()
        val publishableKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim()
        val model = cloudModel(ProfileAndConfigRepository.currentAppConfig())
        return runCatching {
            OpenAIProvider.trioCloudProxy(
                oauthTokenProvider = {
                    auth.currentAccessTokenOrNull()
                        ?: throw LLMError.CloudPolicyError(
                            httpStatus = 401,
                            code = "unauthorized",
                            detail = "Your Trio Cloud session has expired. Please sign in again.",
                        )
                },
                model = model,
                projectUrl = projectUrl,
                publishableKey = publishableKey,
            ).also { it.sessionId = sessionId }
        }.getOrNull()
    }

    private fun authenticatedRepository(context: Context): TrioAuthRepository? {
        val auth = runCatching {
            TrioAuthRepository.get(context.applicationContext)
        }.getOrNull() ?: return null
        return auth.takeIf { it.hasAuthenticatedSession() }
    }

    private fun cloudModel(config: AppConfigRecord): LLMModel {
        // Use the cached configured model only as local metadata (for example,
        // context estimates). The Cloud request omits `model` so the Edge
        // Function chooses its authoritative chat/agent target or server default.
        val modelReference = config.chatModel.trim()
            .takeIf { it.contains(':') && it.substringBefore(':').isNotBlank() && it.substringAfter(':').isNotBlank() }
            ?: DEFAULT_MODEL_REFERENCE
        return LLMModel(
            id = modelReference,
            displayName = DISPLAY_NAME,
            provider = DISPLAY_NAME,
            maxOutputTokens = 2_048,
            supportsReasoning = false,
            inputModalities = listOf("text", "image"),
            outputModalities = listOf("text"),
        )
    }
}
