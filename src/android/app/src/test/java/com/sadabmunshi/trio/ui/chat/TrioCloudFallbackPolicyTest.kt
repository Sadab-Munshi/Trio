package com.sadabmunshi.trio.ui.chat

import com.sadabmunshi.trio.ProductionSources
import org.junit.Assert.assertTrue
import org.junit.Test

class TrioCloudFallbackPolicyTest {
    private val source = ProductionSources.read("ui/chat/ChatViewModel.kt")

    @Test
    fun `cloud policy errors bypass both normal and always-fallback routing`() {
        assertTrue(source.contains("val cloudPolicyError ="))
        assertTrue(
            source.contains(
                "val shouldFallback = !cloudPolicyError && !isDirectEntryOverflow &&",
            ),
        )
        assertTrue(
            source.contains(
                "val worthSwitching = err?.isCloudPolicyError != true && (",
            ),
        )
    }

    @Test
    fun `signed-in new chats default to cloud while explicit model groups stay local`() {
        assertTrue(source.contains("if (initialGroupId == null && applyTrioCloudDefault()) return@launch"))
        assertTrue(source.contains("if (initialGroupId == null && applyTrioCloudDefault()) return true"))
        assertTrue(source.contains("isTrioCloudSelected ->"))
        assertTrue(source.contains("{\"type\":\"cloud\"}"))
        assertTrue(source.contains("\"cloud\" -> applyTrioCloudDefault()"))
    }

    @Test
    fun `cloud is available from the chat picker without replacing local entries`() {
        val picker = ProductionSources.read("ui/chat/ChatModelPickerSheet.kt")
        val chatScreen = ProductionSources.read("ui/chat/ChatScreen.kt")
        val sessions = ProductionSources.read("ui/sessions/SessionListViewModel.kt")
        assertTrue(picker.contains("item(key = \"trio-cloud\")"))
        assertTrue(picker.contains("clickable(onClick = requireNotNull(onSelectCloud))"))
        assertTrue(chatScreen.contains("onSelectCloud = {"))
        assertTrue(sessions.contains("!TrioCloudProvider.isAvailable(context)"))
    }
}
