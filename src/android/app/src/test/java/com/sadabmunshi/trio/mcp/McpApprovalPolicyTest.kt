package com.sadabmunshi.trio.mcp

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpApprovalPolicyTest {
    @Test
    fun remoteToolsWithoutReadOnlyAnnotationsFailClosed() {
        assertTrue(McpApprovalPolicy.requiresApproval("mcp_remote", JSONObject().put("name", "lookup"), "lookup"))
    }

    @Test
    fun readOnlyAnnotationAllowsOnlyNonMutationNamedRemoteTools() {
        val readOnly = JSONObject().put("annotations", JSONObject().put("readOnlyHint", true))
        assertFalse(McpApprovalPolicy.requiresApproval("mcp_remote", readOnly, "lookup"))
        assertTrue(McpApprovalPolicy.requiresApproval("mcp_remote", readOnly, "write_document"))
        val stringFlag = JSONObject().put("annotations", JSONObject().put("readOnlyHint", "true"))
        assertTrue(McpApprovalPolicy.requiresApproval("mcp_remote", stringFlag, "lookup"))
    }

    @Test
    fun explicitMutationHintsOverrideReadOnlyDefaults() {
        val destructive = JSONObject().put("annotations", JSONObject().put("destructiveHint", true))
        val explicit = JSONObject().put("requires_approval", true)
        assertTrue(McpApprovalPolicy.requiresApproval("mcp_remote", destructive, "lookup"))
        assertTrue(McpApprovalPolicy.requiresApproval("mcp_remote", explicit, "lookup"))
    }

    @Test
    fun builtinReadOnlyAllowlistIsNarrowAndOtherToolsRequireApproval() {
        assertFalse(McpApprovalPolicy.requiresApproval("builtin_google", JSONObject(), "drive_search"))
        assertTrue(McpApprovalPolicy.requiresApproval("builtin_google", JSONObject(), "drive_upload"))
        assertTrue(McpApprovalPolicy.requiresApproval("builtin_microsoft", JSONObject(), "outlook_send"))
    }
}
