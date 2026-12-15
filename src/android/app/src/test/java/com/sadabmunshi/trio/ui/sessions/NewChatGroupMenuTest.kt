package com.sadabmunshi.trio.ui.sessions

import com.sadabmunshi.trio.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Android's home-list New Chat button owns both tap and group-menu gestures. */
class NewChatGroupMenuTest {

    private val source = ProductionSources.read("ui/sessions/SessionListScreen.kt")

    /** The new-chat button's block in DualFabRow, up to the search button. */
    private val chatFab: String by lazy {
        val start = source.indexOf("val chatFab: @Composable () -> Unit = {")
        val end = source.indexOf("val searchFab: @Composable () -> Unit = {", start)
        assertTrue("chatFab block not found", start >= 0 && end > start)
        source.substring(start, end)
    }

    @Test
    fun `one clickable owns both tap and long press`() {
        assertFalse(
            "a FloatingActionButton's inner clickable takes the long press before ours",
            Regex("""(?m)^\s*FloatingActionButton\(""").containsMatchIn(chatFab),
        )
        assertEquals("exactly one clickable owns tap and long press", 1, Regex("""\.combinedClickable\(""").findAll(chatFab).count())
        assertFalse("no second click source", Regex("""\.clickable\(""").containsMatchIn(chatFab))
        val clickable = chatFab.substringAfter(".combinedClickable(").substringBefore("),\n            )")
        assertTrue(clickable.contains("onClick = onNewChat"))
        assertTrue(clickable.contains("showGroupMenu = true"))
    }

    @Test
    fun `with no model groups a long press offers nothing`() {
        assertTrue(chatFab.contains("onLongClick = if (topGroups.isNotEmpty())"))
    }

    @Test
    fun `the menu lists at most ten groups and its title is localized`() {
        assertTrue(source.contains("modelGroups.take(10)"))
        assertTrue(chatFab.contains("R.string.sessionlist_new_chat_with_group"))
        assertEquals("New Chat with Group", androidString("values", "sessionlist_new_chat_with_group"))
        assertEquals("选择模型组新建对话", androidString("values-zh", "sessionlist_new_chat_with_group"))
        assertEquals("選擇模型組新建對話", androidString("values-zh-rTW", "sessionlist_new_chat_with_group"))
    }

    private fun androidString(dir: String, name: String): String {
        val res = File(ProductionSources.mainRoot()!!.parentFile.parentFile.parentFile.parentFile, "res/$dir/strings.xml")
        val match = Regex("""<string name="$name">([^<]*)</string>""").find(res.readText())
        return match?.groupValues?.get(1) ?: error("$name missing in $dir")
    }
}
