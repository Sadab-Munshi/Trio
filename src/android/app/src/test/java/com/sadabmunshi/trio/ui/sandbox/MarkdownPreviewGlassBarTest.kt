package com.sadabmunshi.trio.ui.sandbox

import com.sadabmunshi.trio.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [UI-261115-19] The Markdown preview's top bar is the chat's: the document
 * scrolls behind a see-through bar, blurred there, with a hairline at the
 * bar's edge once something is behind it. It was a solid bar the same colour
 * as the page, with nothing between the title and the text.
 */
class MarkdownPreviewGlassBarTest {

    private val src = ProductionSources.read("ui/sandbox/FilePreviewScreen.kt")
    private val markdownBranch = src.substringAfter("if (item.isMarkdownFile) {\n            // [UI-261115-19]").substringBefore("} else Box(")

    @Test
    fun `the document is the body of the shared glass bar`() {
        assertTrue(markdownBranch.contains("com.sadabmunshi.trio.ui.components.GlassBarBody("))
        // The list reaches up behind the bar and is what the bar blurs.
        assertTrue(markdownBranch.contains("with(bar) { Modifier.fillMaxSize().behindTopBar() }"))
        // Its first block still starts under the bar.
        assertTrue(markdownBranch.contains("barHeight = bar.top"))
        assertTrue(src.contains("start = 16.dp, top = barHeight + 12.dp, end = 16.dp, bottom = 12.dp,"))
    }

    @Test
    fun `the bar is clear at the top of the document and marked once text is behind it`() {
        // The chat's rule, from the document's own list: unknown while the
        // blocks are still being parsed, false at the top, true when scrolled.
        assertTrue(markdownBranch.contains("com.sadabmunshi.trio.ui.chat.chatTopBarContentBehind("))
        assertTrue(markdownBranch.contains("listState.layoutInfo.totalItemsCount, listState.canScrollBackward,"))
        assertEquals(null, com.sadabmunshi.trio.ui.chat.chatTopBarContentBehind(0, false))
        assertEquals(false, com.sadabmunshi.trio.ui.chat.chatTopBarContentBehind(12, false))
        assertEquals(true, com.sadabmunshi.trio.ui.chat.chatTopBarContentBehind(12, true))
    }

    @Test
    fun `one list state - the floating window still restores the document's position`() {
        val body = src.substringAfter("private fun MarkdownPreview(").substringBefore("// ==================== HTML Preview")
        assertFalse("the preview no longer makes a second state", body.contains("rememberDocLazyListState()"))
        assertTrue(markdownBranch.contains("val listState = com.sadabmunshi.trio.ui.floating.rememberDocLazyListState()"))
        assertTrue(src.contains("            state = state,\n        ) }"))
    }

    @Test
    fun `only the Markdown bar is see-through - other file types end at a solid bar`() {
        assertTrue(
            src.contains(
                "colors = if (item.isMarkdownFile) {\n" +
                    "                    com.sadabmunshi.trio.ui.components.glassTopBarColors()\n" +
                    "                } else {\n" +
                    "                    androidx.compose.material3.TopAppBarDefaults.topAppBarColors()",
            ),
        )
        val others = src.substringAfter("} else Box(").substringBefore("// ==================== Image Preview")
        assertTrue(others.contains(".padding(padding),"))
        assertFalse(others.contains("MarkdownPreview("))
    }
}
