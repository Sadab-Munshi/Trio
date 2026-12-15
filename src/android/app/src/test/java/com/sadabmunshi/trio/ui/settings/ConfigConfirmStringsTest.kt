package com.sadabmunshi.trio.ui.settings

import com.sadabmunshi.trio.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Android resource coverage and source guards for the trio-config approval UI. */
class ConfigConfirmStringsTest {

    private val main = ProductionSources.mainRoot()!!
    private val res = File(main.parentFile.parentFile.parentFile.parentFile, "res")

    private val expectedEnglish = mapOf(
        "config_confirm_title_one" to "Confirm change",
        "config_confirm_title_many" to "Confirm %1\$d changes",
        "config_confirm_cancel" to "Cancel",
        "config_confirm_apply" to "Apply",
        "config_confirm_reject_all" to "Reject All",
        "config_confirm_risk_destructive" to "This may affect later tool calls.",
        "config_confirm_risk_sensitive" to "Reversible, but worth a quick look.",
    )

    private fun strings(dir: String): Map<String, String> {
        val f = File(res, "$dir/strings_config_confirm.xml")
        if (!f.exists()) return emptyMap()
        return Regex("""<string name="([^"]+)">(.*?)</string>""").findAll(f.readText())
            .associate { it.groupValues[1] to it.groupValues[2].replace("\\'", "'").replace("\\\"", "\"") }
    }

    @Test
    fun `every Android locale bundles the approval strings and count placeholder`() {
        assertEquals(expectedEnglish, strings("values"))
        val dirs = res.listFiles().orEmpty()
            .filter {
                it.isDirectory && (it.name == "values" || it.name.startsWith("values-")) &&
                    File(it, "strings.xml").isFile
            }
        assertTrue("no Android string resource directories found", dirs.isNotEmpty())
        for (dir in dirs) {
            assertTrue("${dir.name} is missing strings_config_confirm.xml",
                File(dir, "strings_config_confirm.xml").isFile)
            val localized = strings(dir.name)
            assertTrue("${dir.name} is missing ${expectedEnglish.keys - localized.keys}",
                localized.keys.containsAll(expectedEnglish.keys))
            assertTrue("${dir.name}: ${localized["config_confirm_title_many"]}",
                localized.getValue("config_confirm_title_many").contains("%1\$d"))
        }
    }

    @Test
    fun `no English literal is left on the dialog or Config Changes screens`() {
        val literal = Regex("""(?:Text\(|text = |applyText = if \([^)]*\) )"[A-Za-z][^"]*"""")
        for (f in listOf("ConfigConfirmDialog.kt", "ConfigAuditScreen.kt", "ConfigAuditDetailScreen.kt", "ConfigReadableUi.kt")) {
            val src = ProductionSources.read("ui/settings/$f")
            val hits = literal.findAll(src).map { it.value }.toList()
            assertEquals("$f has hardcoded UI text", emptyList<String>(), hits)
        }
    }

    @Test
    fun `approval rows render their verbatim values and fade when switched off`() {
        val dialog = ProductionSources.read("ui/settings/ConfigConfirmDialog.kt")
        assertTrue(dialog.contains("text = verb.uppercase()"))
        assertTrue(dialog.contains("text = item.displayName"))
        assertTrue(dialog.contains("val fade = if (item.isApproved) 1f else 0.45f"))
        assertEquals(2, Regex("""\.alpha\(fade\)""").findAll(dialog).count())
        assertTrue(!Regex("""SettingsSwitch\([^)]*alpha""").containsMatchIn(dialog))
    }
}
