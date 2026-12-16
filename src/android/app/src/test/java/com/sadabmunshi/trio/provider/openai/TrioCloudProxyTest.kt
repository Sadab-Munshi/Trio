package com.sadabmunshi.trio.provider.openai

import com.sadabmunshi.trio.data.model.AgentToolDefinition
import com.sadabmunshi.trio.data.model.LLMError
import com.sadabmunshi.trio.data.model.LLMMessage
import com.sadabmunshi.trio.data.model.LLMModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrioCloudProxyTest {
    private fun provider(): OpenAIProvider = OpenAIProvider(
        apiKey = "test-token",
        model = LLMModel(
            id = "google:gemini-2.5-flash",
            displayName = "Trio Cloud",
            provider = "Trio Cloud",
            maxOutputTokens = 2_048,
            inputModalities = listOf("text", "image"),
            outputModalities = listOf("text"),
        ),
    ).also { it.isTrioCloudProxy = true }

    @Test
    fun `cloud wire body carries proxy mode and max_tokens`() {
        val messages = listOf(LLMMessage(LLMMessage.Role.USER, "hello"))
        val chat = provider().buildRequestBody(
            messages = messages,
            systemPrompt = null,
            maxTokens = 321,
            stream = true,
            temperature = null,
            imageParts = emptyList(),
        )
        assertEquals("chat", chat.optString("mode"))
        assertEquals(321, chat.optInt("max_tokens"))
        assertFalse(chat.has("max_completion_tokens"))
        assertFalse("the proxy, not the local catalog, chooses the model", chat.has("model"))

        val agent = provider().buildRequestBody(
            messages = messages,
            systemPrompt = null,
            maxTokens = 456,
            stream = true,
            temperature = null,
            imageParts = emptyList(),
            tools = listOf(AgentToolDefinition("search", "Search", emptyMap())),
        )
        assertEquals("agent", agent.optString("mode"))
        assertEquals(456, agent.optInt("max_tokens"))
    }

    @Test
    fun `cloud requests use the authenticated Edge Function endpoint and headers`() = runBlocking {
        val provider = OpenAIProvider.trioCloudProxy(
            oauthTokenProvider = { "fresh-user-access-token" },
            model = LLMModel(
                id = "google:gemini-2.5-flash",
                displayName = "Trio Cloud",
                provider = "Trio Cloud",
            ),
            projectUrl = "https://trio-test.supabase.co/",
            publishableKey = "test-publishable-key",
        )
        val request = provider.buildRequest("""{"messages":[],"mode":"chat"}""")

        assertEquals("Trio Cloud", provider.name)
        assertEquals(
            "https://trio-test.supabase.co/functions/v1/llm-proxy",
            request.url.toString(),
        )
        assertEquals("Bearer fresh-user-access-token", request.header("Authorization"))
        assertEquals("test-publishable-key", request.header("apikey"))
    }

    @Test
    fun `cloud quota suspension and kill-switch errors are never fallbackable`() {
        val responses = listOf(
            401 to "unauthorized",
            429 to "daily_request_limit",
            403 to "account_suspended",
            503 to "proxy_disabled",
        )
        for ((status, code) in responses) {
            val error = provider().mapHttpError(
                status,
                """{"error":{"message":"Cloud policy denied request","code":"$code"}}""",
            )
            assertTrue("HTTP $status must remain a Cloud policy error", error is LLMError.CloudPolicyError)
            val cloudError = error as LLMError.CloudPolicyError
            assertEquals(status, cloudError.httpStatus)
            assertEquals(code, cloudError.code)
            assertTrue(cloudError.isCloudPolicyError)
            assertFalse(cloudError.isFallbackable)
            assertFalse(cloudError.isHttpServerError)
        }
    }

    @Test
    fun `ordinary provider errors keep their existing fallback classification`() {
        val error = OpenAIProvider(apiKey = "test-token").mapHttpError(
            503,
            """{"error":{"message":"upstream unavailable"}}""",
        )
        assertFalse(error.isCloudPolicyError)
        assertTrue(error.isHttpServerError)
    }
}
