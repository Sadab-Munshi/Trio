package com.sadabmunshi.trio.backup

import com.sadabmunshi.trio.data.db.ChatSessionEntity
import com.sadabmunshi.trio.data.db.FolderEntity
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Android backup structure, field preservation, and import round trips. */
class BackupWireShapeTest {

    private val session = ChatSessionEntity(
        id = "S-1", title = "Trip plan", modelId = "claude-sonnet-5",
        createdAt = 1_758_000_000_000, updatedAt = 1_758_000_060_000,
        category = "travel", lastMessage = "done", modelBinding = "group:default",
        source = "share", memoryEnabled = 0, pinnedAt = 1_758_000_030_000,
        editCount = 3, thinkingOverride = "high", folderId = "F-1",
        parentSessionId = null, parentToolUseId = null,
    )

    private val folder = FolderEntity(
        id = "F-1", name = "Work", icon = "briefcase", color = "blue",
        origin = FolderEntity.ORIGIN_AI, sortIndex = 2, pinnedAt = 1_758_000_010_000,
        description = "Things for the office", createdAt = 1_757_000_000_000,
        updatedAt = 1_757_000_500_000, autoAssign = true,
    )

    private val sessionRecord get() = BackupExporter.sessionRecord(session).jsonObject
    private val folderRecord get() = BackupExporter.folderRecord(folder).jsonObject

    @Test
    fun `a session has a nested data object and separate Android metadata`() {
        val outer = sessionRecord
        val inner = outer["session"]!!.jsonObject
        assertEquals(setOf("session", "memoryEnabled", "modelBinding", "editCount", "thinkingOverride"), outer.keys)
        assertEquals(
            setOf(
                "id", "title", "category", "modelId", "createdAt", "updatedAt", "lastMessage", "source",
                "pinnedAt", "folderId", "parentSessionId", "parentToolUseId", "folderSource", "categorySource",
            ),
            inner.keys,
        )
        assertEquals("S-1", inner["id"]!!.jsonPrimitive.content)
        assertEquals("F-1", inner["folderId"]!!.jsonPrimitive.content)
        assertEquals(false, outer["memoryEnabled"]!!.jsonPrimitive.booleanOrNull)
        assertEquals("group:default", outer["modelBinding"]!!.jsonPrimitive.content)
        assertEquals(3, outer["editCount"]!!.jsonPrimitive.content.toInt())
        assertEquals("high", outer["thinkingOverride"]!!.jsonPrimitive.content)
    }

    @Test
    fun `the Android importer reads the nested and legacy flat session shapes`() {
        fun decode(record: JsonObject) =
            (BackupRecordMapper.session(record, existing = null) as BackupRecordMapper.Decoded.Apply).entity
        val nested = sessionRecord
        val legacyFlat = JsonObject(nested["session"]!!.jsonObject + nested.filterKeys { it != "session" })
        assertEquals(session, decode(nested))
        assertEquals(session, decode(legacyFlat))
    }

    @Test
    fun `folder fields and timestamps round trip`() {
        val record = folderRecord
        assertEquals(
            setOf("id", "name", "icon", "color", "origin", "sortIndex", "pinnedAt", "desc", "description", "createdAt", "updatedAt", "autoAssign"),
            record.keys,
        )
        assertEquals("Things for the office", record["desc"]!!.jsonPrimitive.content)
        assertEquals("Things for the office", record["description"]!!.jsonPrimitive.content)
        assertEquals(true, record["autoAssign"]!!.jsonPrimitive.booleanOrNull)
        val back = (BackupRecordMapper.folder(record, existing = null) as BackupRecordMapper.Decoded.Apply).entity
        assertEquals(folder, back)
    }

    @Test
    fun `exported dates use UTC whole-second ISO-8601`() {
        val iso = Regex("""\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z""")
        val inner = sessionRecord["session"]!!.jsonObject
        for (key in listOf("createdAt", "updatedAt", "pinnedAt")) assertTrue(key, iso.matches(inner[key]!!.jsonPrimitive.content))
        for (key in listOf("createdAt", "updatedAt", "pinnedAt")) assertTrue("folder $key", iso.matches(folderRecord[key]!!.jsonPrimitive.content))
    }

    @Test
    fun `skill records have a stable Android shape with source URL optional`() {
        assertEquals("SkillV2", BackupRestoreSkills.RECORD_TYPE)
        val row = com.sadabmunshi.trio.data.repository.SkillRepository.Skill(
            id = "notes", name = "My Notes", description = "d", version = "2.0.0", isEnabled = false,
            installedAt = 1_758_000_000_000, updatedAt = 1_758_000_060_000, sourceURL = "https://example.com/s",
        )
        val expected = setOf("id", "name", "description", "version", "isEnabled", "installedAt", "updatedAt", "body", "sourceURL")
        val full = BackupRestoreSkills.exportRecord("notes", row, "just text", 0)
        assertEquals(expected, full.keys)
        val bare = BackupRestoreSkills.exportRecord("notes", null, "just text", 1_758_000_000_000)
        assertEquals(expected - "sourceURL", bare.keys)
        assertFalse(full["isEnabled"]!!.jsonPrimitive.booleanOrNull!!)
    }
}
