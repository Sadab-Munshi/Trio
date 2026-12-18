package com.sadabmunshi.trio.mcp

import org.json.JSONObject

/** Conservative approval policy shared by discovery and the pre-call schema recheck. */
internal object McpApprovalPolicy {
    private val mutationHint = Regex(
        "(^|[^a-z])(write|create|update|delete|remove|send|submit|post|put|patch|modify|edit|move|rename|upload|insert|execute|run|share|publish|forward|invite|archive|restore|cancel)([^a-z]|$)",
        RegexOption.IGNORE_CASE,
    )
    private val builtinReadOnlyTools = setOf(
        "drive_search", "sheets_read_range", "gmail_search", "calendar_list_events",
        "onedrive_search", "excel_read_range", "outlook_search",
    )

    fun requiresApproval(kind: String, raw: JSONObject, remoteName: String): Boolean {
        val annotations = raw.optJSONObject("annotations")
        return raw.optBoolean("requires_approval", false) ||
            annotations?.optBoolean("destructiveHint", false) == true ||
            mutationHint.containsMatchIn("$remoteName ${raw.optString("description")}") ||
            when (kind) {
                "mcp_remote" -> annotations?.opt("readOnlyHint") != true
                "builtin_google", "builtin_microsoft" -> remoteName !in builtinReadOnlyTools
                else -> false
            }
    }
}
