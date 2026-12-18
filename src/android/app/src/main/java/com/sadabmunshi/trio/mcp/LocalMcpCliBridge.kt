package com.sadabmunshi.trio.mcp

import com.sadabmunshi.trio.data.repository.MCPRepository
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Safe command construction and bounded parsing for Trio's guest-side MCP CLI. */
internal object LocalMcpCliBridge {
    data class ProcessResult(val output: String, val exitCode: Int)

    data class ToolListResult(
        val tools: JSONArray?,
        /** Stable CLI error code only; never includes provider/server response text. */
        val errorCode: String? = null,
    )

    data class ToolCallResult(
        val output: String,
        val success: Boolean,
        val errorCode: String? = null,
    )

    /** A stable, secret-free key for invalidating a discovered local tool schema. */
    fun configFingerprint(server: MCPRepository.MCPServerConfig): String {
        val canonical = buildString {
            fun appendField(value: String?) {
                val text = value.orEmpty()
                append(text.length).append(':').append(text).append('|')
            }
            appendField(server.id)
            appendField(server.note)
            appendField(server.enabled.toString())
            appendField(server.url)
            appendField(server.command)
            appendField(server.startupTimeoutSeconds?.toString())
            server.args.forEach(::appendField)
            server.headers.toSortedMap().forEach { (name, value) -> appendField(name); appendField(value) }
            server.env.toSortedMap().forEach { (name, value) -> appendField(name); appendField(value) }
            appendField(server.oauth?.toJson()?.toString())
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
    }

    fun listToolsCommand(serverName: String, refresh: Boolean = true): String = buildString {
        append("trio-mcp-cli tools ").append(shellQuote(serverName))
        if (refresh) append(" --refresh")
        append(" --pretty")
    }

    fun callToolCommand(serverName: String, toolName: String, arguments: JSONObject): String =
        "trio-mcp-cli call ${shellQuote(serverName)} ${shellQuote(toolName)} " +
            "--input ${shellQuote(arguments.toString())} --pretty"

    fun parseToolList(result: ProcessResult): ToolListResult {
        val response = parseCliJson(result.output)
        if (result.exitCode != 0) {
            return ToolListResult(null, safeCliErrorCode(response))
        }
        val tools = response?.optJSONArray("tools")
            ?: response?.optJSONObject("result")?.optJSONArray("tools")
        return if (tools == null) ToolListResult(null, "INVALID_RESPONSE") else ToolListResult(tools)
    }

    fun parseToolCall(result: ProcessResult): ToolCallResult {
        val response = parseCliJson(result.output)
        if (result.exitCode != 0) {
            return ToolCallResult(
                output = "The local MCP server call failed (${safeCliErrorCode(response)}).",
                success = false,
                errorCode = safeCliErrorCode(response),
            )
        }
        val value = response?.opt("result")
        if (value == null || value == JSONObject.NULL) {
            return ToolCallResult("The local MCP server returned an invalid tool result.", false, "INVALID_RESPONSE")
        }
        val resultObject = value as? JSONObject
        return ToolCallResult(
            output = when (value) {
                is JSONObject -> value.toString()
                is JSONArray -> value.toString()
                else -> value.toString()
            }.take(MAX_RESULT_CHARS),
            success = resultObject?.optBoolean("isError", false) != true,
        )
    }

    private fun parseCliJson(output: String): JSONObject? {
        val start = output.indexOf('{')
        val end = output.lastIndexOf('}')
        if (start < 0 || end < start) return null
        return runCatching { JSONObject(output.substring(start, end + 1)) }.getOrNull()
    }

    private fun safeCliErrorCode(response: JSONObject?): String {
        val candidate = response?.optString("code")?.uppercase()?.takeIf { SAFE_ERROR_CODE.matches(it) }
        return candidate ?: "CLI_ERROR"
    }

    private fun shellQuote(value: String): String = "'${value.replace("'", "'\"'\"'")}'"

    private val SAFE_ERROR_CODE = Regex("^[A-Z0-9_]{1,40}$")
    private const val MAX_RESULT_CHARS = 60_000
}
