package com.sadabmunshi.trio.mcp

/** Execution route for a discovered MCP tool. */
internal enum class McpRuntimeToolSource {
    MANUAL_LOCAL,
    BROWSE_BROKER,
    BUILTIN_LOCAL,
}

/** Secret-free snapshot of one manual MCP entry used for discovery. */
internal data class LocalMcpServerDescriptor(
    val name: String,
    val enabled: Boolean,
    /** Digest of the local config; never the config or credentials themselves. */
    val fingerprint: String,
    val timeoutMs: Long,
)

/** Sanitized per-connector result surfaced in the request context and `mcp_status`. */
data class McpConnectorRuntimeStatus(
    val source: String,
    val slug: String,
    val displayName: String,
    val state: String,
    val toolCount: Int = 0,
    val note: String? = null,
) {
    fun promptLine(): String {
        val safeName = displayName.filter { it == '\t' || it.code >= 0x20 && it.code != 0x7f }
            .replace('\n', ' ').replace('\r', ' ').take(MAX_LABEL_CHARS).ifBlank { "Connector" }
        val safeSlug = slug.filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }
            .take(MAX_SLUG_CHARS).ifBlank { "unknown" }
        val safeState = state.filter { it == '\t' || it.code >= 0x20 && it.code != 0x7f }
            .replace('\n', ' ').replace('\r', ' ').take(MAX_STATE_CHARS)
        val safeNote = note?.filter { it == '\t' || it.code >= 0x20 && it.code != 0x7f }
            ?.replace('\n', ' ')?.replace('\r', ' ')?.take(MAX_STATE_CHARS)
        return buildString {
            append("- ").append(source).append(" ").append(safeName).append(" [").append(safeSlug).append("]: ")
            append(safeState)
            if (state == STATE_READY) append(" (").append(toolCount.coerceAtLeast(0)).append(" tools)")
            if (!safeNote.isNullOrBlank()) append(" — ").append(safeNote)
        }
    }

    companion object {
        const val STATE_READY = "ready"
        private const val MAX_LABEL_CHARS = 72
        private const val MAX_SLUG_CHARS = 64
        private const val MAX_STATE_CHARS = 160
    }
}
