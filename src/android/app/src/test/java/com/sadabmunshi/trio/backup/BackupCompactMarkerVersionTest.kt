package com.sadabmunshi.trio.backup

import com.sadabmunshi.trio.data.db.CompactMarkerEntity
import com.sadabmunshi.trio.data.db.MessageEntity
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Android backup wire-shape and round-trip checks for messages and compact markers. */
class BackupCompactMarkerVersionTest {

    private val marker = CompactMarkerEntity(
        id = "C-2", sessionId = "S-1", summary = "sum", firstKeptSortOrder = Int.MAX_VALUE,
        compactedCount = 12, createdAt = 1_758_000_000_000, uiBoundarySortOrder = null,
        boundaryMessageId = null, firstKeptMessageId = null, lastCompactedMessageId = "M-12",
        version = 2,
    )

    private val message = MessageEntity(
        id = "M-1", sessionId = "S-1", role = "assistant",
        partsJson = """[{"type":"text","text":"hi"}]""",
        createdAt = 1_758_000_000_000, sortOrder = 3,
    )

    @Test
    fun `marker record includes every Android wire field and its version`() {
        val record = BackupExporter.markerRecord(marker).jsonObject
        assertEquals(
            setOf(
                "id", "sessionId", "summary", "firstKeptSortOrder", "compactedCount", "createdAt",
                "uiBoundarySortOrder", "boundaryMessageId", "firstKeptMessageId", "lastCompactedMessageId", "version",
            ),
            record.keys,
        )
        assertEquals(2, record["version"]!!.jsonPrimitive.int)
    }

    @Test
    fun `a v2 marker keeps its version through Android export and import`() {
        val wire = BackupExporter.markerRecord(marker).jsonObject
        val restored = BackupRecordMapper.compactMarker(wire)
        assertEquals(2, restored?.version)
        assertEquals(marker, restored)
    }

    @Test
    fun `a marker without a version remains compatible with older packages`() {
        val old = BackupExporter.markerRecord(marker.copy(version = 1)).jsonObject.toMutableMap().apply {
            remove("version")
        }
        assertEquals(1, BackupRecordMapper.compactMarker(kotlinx.serialization.json.JsonObject(old))?.version)
    }

    @Test
    fun `message records use stable camelCase wire keys and round trip`() {
        val record = BackupExporter.messageRecord(
            message.copy(
                modelId = "m", modelDisplayName = "M", providerType = "openAI", providerInstanceId = "P",
                sentTime = "2026-10-29 10:42 +08:00",
            ),
        ).jsonObject
        assertTrue(record.keys.containsAll(setOf("id", "sessionId", "role", "parts", "createdAt", "createdAtMs", "sortOrder", "sentTime")))
        assertFalse("wire keys must not contain underscores", record.keys.any { '_' in it })
        val restored = BackupRecordMapper.message(record)
        assertEquals("M-1", restored?.id)
        assertEquals("2026-10-29 10:42 +08:00", restored?.sentTime)
    }
}
