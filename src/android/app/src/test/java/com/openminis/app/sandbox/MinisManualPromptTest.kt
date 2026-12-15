package com.openminis.app.sandbox

import com.openminis.app.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ensures Android's system prompt points the agent at its bundled manual. */
class MinisManualPromptTest {

    private val expectedLine =
        "Minis manual: /var/minis/docs/ (read-only). For anything about Minis itself — config, providers, models, " +
            "image/voice, env vars, mounts, network, scheduled tasks, deeplinks, Minis CLI commands, or an " +
            "unclear tool error — search it before guessing: rg -il '<keyword>' /var/minis/docs ; " +
            "errors: rg -F '<text>' /var/minis/docs/errors"

    @Test
    fun `android carries the manual line`() {
        assertEquals(expectedLine, MinisManual.PROMPT_LINE)
    }

    @Test
    fun `android places it immediately after the var-minis directory list`() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val mounts = vm.indexOf("  /var/minis/mounts/<name>/      — User-mounted external folders")
        assertTrue("mounts line not found", mounts >= 0)
        val next = vm.substring(vm.indexOf('\n', mounts) + 1).substringBefore('\n')
        assertEquals("\${com.openminis.app.sandbox.MinisManual.PROMPT_LINE}", next)
    }
}
