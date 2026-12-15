package com.sadabmunshi.trio.backup

import com.sadabmunshi.trio.data.model.ModelGroup
import com.sadabmunshi.trio.data.model.ProviderConfig
import com.sadabmunshi.trio.data.model.ThinkingLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-android-restore-thinking-level] A group restored from a backup kept its
 * members but lost its thinking level, and so did per-model ceilings and sub
 * agent overrides.
 *
 * Root cause: lower-case backup values must be accepted, while Android writes levels
 * as its `String` raw values (`"high"`) while Android's enum is serialized by
 * NAME (`"HIGH"`). `BackupFormat.json` runs with `coerceInputValues = true`,
 * which turns an enum string it does not recognize on a nullable property into
 * `null` — silently, with no exception and no log. Every iOS-written level
 * therefore restored as "no level".
 */
class BackupThinkingLevelRestoreTest {

    /** provider_config.json as iOS writes it: lowercase raw values. */
    private val lowercaseProviderConfig = """
        {
          "instances": [],
          "modelEntries": [{
            "providerInstanceId": "p1",
            "model": {"id": "gemini-3-pro", "displayName": "Gemini 3 Pro", "provider": "antigravity"},
            "overrides": {"maxThinkingLevel": "max"},
            "uuid": "e1"
          }],
          "modelGroups": [{
            "id": "g1", "name": "Group", "memberEntryIds": ["e1"],
            "strategy": "fallback", "fallbackStrategy": "default",
            "defaultThinkingLevel": "high"
          }],
          "subAgents": [{
            "id": "a1", "name": "researcher", "description": "d",
            "thinkingLevelOverride": "low"
          }]
        }
    """.trimIndent()

    @Test
    fun lowercaseLevels_surviveProviderConfigRestore() {
        val config = BackupImporter.parseProviderConfigLeniently(lowercaseProviderConfig).config
        assertEquals(ThinkingLevel.HIGH, config.modelGroups.single().defaultThinkingLevel)
        assertEquals(ThinkingLevel.MAX, config.modelEntries.single().overrides.maxThinkingLevel)
        assertEquals(ThinkingLevel.LOW, config.subAgents.single().thinkingLevelOverride)
    }

    @Test
    fun androidBackup_roundTripsItsOwnLevels() {
        val group = ModelGroup(id = "g1", name = "G", defaultThinkingLevel = ThinkingLevel.ULTRA)
        val text = BackupFormat.json.encodeToString(
            ProviderConfig.serializer(), ProviderConfig(modelGroups = mutableListOf(group)),
        )
        val back = BackupImporter.parseProviderConfigLeniently(text).config
        assertEquals(ThinkingLevel.ULTRA, back.modelGroups.single().defaultThinkingLevel)
    }

    @Test
    fun androidEncoding_isUnchanged() {
        // The level is also persisted in Room blobs (ModelOverrides,
        // SubAgentDefinition) and the ProviderConfig JSON mirror. Changing what
        // is WRITTEN would make an older build (a downgrade) misread them, so
        // the fix is read-side only: the written form stays the enum name.
        val text = BackupFormat.json.encodeToString(
            ModelGroup.serializer(),
            ModelGroup(id = "g1", name = "G", defaultThinkingLevel = ThinkingLevel.HIGH),
        )
        assertTrue(text, text.contains("\"defaultThinkingLevel\":\"HIGH\""))
    }

    @Test
    fun absentLevel_staysNull() {
        val wire = """{"id":"g1","name":"G","memberEntryIds":[]}"""
        assertNull(BackupFormat.json.decodeFromString(ModelGroup.serializer(), wire).defaultThinkingLevel)
    }

    /** Every supported level's lower-case backup spelling decodes to itself. */
    @Test
    fun everySupportedLowercaseValue_decodesToTheSameLevel() {
        val rawValues = ThinkingLevel.entries.map { it.name.lowercase() }
        for (raw in rawValues) {
            val group = BackupFormat.json.decodeFromString(
                ModelGroup.serializer(),
                """{"id":"g","name":"G","memberEntryIds":[],"defaultThinkingLevel":"$raw"}""",
            )
            assertEquals(raw, group.defaultThinkingLevel?.name?.lowercase())
            assertEquals(raw, group.defaultThinkingLevel, ThinkingLevel.parseOrNull(raw))
        }
    }
}
