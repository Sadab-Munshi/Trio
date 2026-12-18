package com.sadabmunshi.trio.mcp

import com.sadabmunshi.trio.data.repository.MCPRepository
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMcpCliBridgeTest {
    @Test
    fun commandsQuoteUntrustedNamesAndArgumentsForTheGuestShell() {
        assertEquals(
            "trio-mcp-cli tools 'mcp'\"'\"'server' --refresh --pretty",
            LocalMcpCliBridge.listToolsCommand("mcp'server"),
        )
        val command = LocalMcpCliBridge.callToolCommand(
            serverName = "server name",
            toolName = "search tool",
            arguments = JSONObject().put("query", "O'Reilly"),
        )
        assertTrue(command.startsWith("trio-mcp-cli call 'server name' 'search tool' --input '"))
        assertTrue(command.contains("'\"'\"'"))
        assertTrue(command.endsWith("' --pretty"))
    }

    @Test
    fun parsesSuccessfulAndEmptyToolsListsWithoutTreatingEmptyAsFailure() {
        val result = LocalMcpCliBridge.parseToolList(
            LocalMcpCliBridge.ProcessResult(
                """{"server":"notion","tools":[{"name":"search"}],"count":1}""",
                exitCode = 0,
            ),
        )
        assertEquals("search", result.tools?.optJSONObject(0)?.optString("name"))
        assertNull(result.errorCode)

        val empty = LocalMcpCliBridge.parseToolList(
            LocalMcpCliBridge.ProcessResult("""{"result":{"tools":[]}}""", exitCode = 0),
        )
        assertNotNull(empty.tools)
        assertEquals(0, empty.tools?.length())
    }

    @Test
    fun parseFailuresNeverReturnRawCliOrServerErrorText() {
        val result = LocalMcpCliBridge.parseToolList(
            LocalMcpCliBridge.ProcessResult(
                """{"error":"Authorization: Bearer private-token","code":"bad remote response!"}""",
                exitCode = 1,
            ),
        )
        assertNull(result.tools)
        assertEquals("CLI_ERROR", result.errorCode)

        val call = LocalMcpCliBridge.parseToolCall(
            LocalMcpCliBridge.ProcessResult(
                """{"error":"private response body","code":"AUTH_FAILED"}""",
                exitCode = 1,
            ),
        )
        assertFalse(call.success)
        assertEquals("AUTH_FAILED", call.errorCode)
        assertFalse(call.output.contains("private response body"))
    }

    @Test
    fun parsesNestedToolResultAndHonorsIsError() {
        val success = LocalMcpCliBridge.parseToolCall(
            LocalMcpCliBridge.ProcessResult(
                """{"server":"notion","tool":"search","result":{"content":[{"type":"text","text":"ok"}]}}""",
                exitCode = 0,
            ),
        )
        assertTrue(success.success)
        assertTrue(success.output.contains("\"text\":\"ok\""))
        assertFalse(success.output.contains("\"server\""))

        val failed = LocalMcpCliBridge.parseToolCall(
            LocalMcpCliBridge.ProcessResult(
                """{"server":"notion","tool":"write","result":{"isError":true,"content":[]}}""",
                exitCode = 0,
            ),
        )
        assertFalse(failed.success)
    }

    @Test
    fun configFingerprintIsStableAndDoesNotRevealCredentials() {
        val config = MCPRepository.MCPServerConfig(
            id = "server",
            headers = linkedMapOf("X-Second" to "two", "Authorization" to "secret-token"),
            env = mapOf("ACCESS_TOKEN" to "secret-env"),
        )
        val sameConfig = config.copy(
            headers = linkedMapOf("Authorization" to "secret-token", "X-Second" to "two"),
        )
        val fingerprint = LocalMcpCliBridge.configFingerprint(config)
        assertEquals(fingerprint, LocalMcpCliBridge.configFingerprint(sameConfig))
        assertFalse(fingerprint.contains("secret-token"))
        assertFalse(fingerprint.contains("secret-env"))
        assertTrue(fingerprint.matches(Regex("^[0-9a-f]{64}$")))
        assertTrue(fingerprint != LocalMcpCliBridge.configFingerprint(config.copy(env = mapOf("ACCESS_TOKEN" to "rotated"))))
    }
}
