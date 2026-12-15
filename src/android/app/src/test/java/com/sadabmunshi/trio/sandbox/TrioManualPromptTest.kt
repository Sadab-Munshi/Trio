package com.sadabmunshi.trio.sandbox

import com.sadabmunshi.trio.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ensures Android's system prompt points the agent at its bundled manual. */
class TrioManualPromptTest {

    private val expectedLine =
        "Trio manual: /var/trio/docs/ (read-only). For anything about Trio itself — config, providers, models, " +
            "image/voice, env vars, mounts, network, scheduled tasks, deeplinks, Trio CLI commands, or an " +
            "unclear tool error — search it before guessing: rg -il '<keyword>' /var/trio/docs ; " +
            "errors: rg -F '<text>' /var/trio/docs/errors"

    @Test
    fun `android carries the manual line`() {
        assertEquals(expectedLine, TrioManual.PROMPT_LINE)
    }

    @Test
    fun `android places it immediately after the var-trio directory list`() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val mounts = vm.indexOf("  /var/trio/mounts/<name>/      — User-mounted external folders")
        assertTrue("mounts line not found", mounts >= 0)
        val next = vm.substring(vm.indexOf('\n', mounts) + 1).substringBefore('\n')
        assertEquals("\${com.sadabmunshi.trio.sandbox.TrioManual.PROMPT_LINE}", next)
    }
}
