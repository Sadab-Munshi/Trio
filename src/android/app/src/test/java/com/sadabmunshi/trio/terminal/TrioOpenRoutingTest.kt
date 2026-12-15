package com.sadabmunshi.trio.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [FEAT-261111-08] trio-open session ownership and the --float marker. */
class TrioOpenRoutingTest {
    private fun req(url: String, float: Boolean, at: Long = 0L) = TrioOpenRouting.Request(url, "A", float, at)

    @Test fun ownerlessOrOnScreenPresents() {
        assertEquals(TrioOpenRouting.Route.PRESENT, TrioOpenRouting.route(null, "B"))
        assertEquals(TrioOpenRouting.Route.PRESENT, TrioOpenRouting.route("A", "A"))
        assertEquals(TrioOpenRouting.Route.DEFER_TO_OWNER, TrioOpenRouting.route("A", "B"))
        assertEquals(TrioOpenRouting.Route.DEFER_TO_OWNER, TrioOpenRouting.route("A", null))
    }

    @Test fun plainReplacesPlainFloatsCappedAtThree() {
        var q = emptyList<TrioOpenRouting.Request>()
        q = TrioOpenRouting.enqueue(req("p1", false), q)
        q = TrioOpenRouting.enqueue(req("p2", false), q)
        assertEquals(listOf("p2"), q.map { it.url })
        for (i in 1..4) q = TrioOpenRouting.enqueue(req("f$i", true), q)
        assertEquals(listOf("p2", "f2", "f3", "f4"), q.map { it.url })
    }

    @Test fun oldPlainExpiresFloatsDoNot() {
        val q = listOf(req("p", false, 0L), req("f", true, 0L))
        val later = TrioOpenRouting.DEFERRED_LIFETIME_MS + 1
        assertEquals(listOf("f"), TrioOpenRouting.live(q, later).map { it.url })
        assertEquals(2, TrioOpenRouting.live(q, 1000L).size)
    }

    @Test fun markerKeepsFloatFlagAndStripsBoth() {
        val esc = "\u001B"
        val bel = "\u0007"
        val text = "a${esc}]1337;TrioOpenURL=https://x.test/1${bel}b${esc}]1337;TrioOpenFloat=trio://attachments/v.mp4${bel}c"
        val (cleaned, captures) = TrioUrlMarker.extractCaptures(text)
        assertEquals("abc", cleaned)
        assertEquals(
            listOf(TrioUrlMarker.Capture("https://x.test/1", false), TrioUrlMarker.Capture("trio://attachments/v.mp4", true)),
            captures,
        )
        assertEquals(listOf("https://x.test/1", "trio://attachments/v.mp4"), TrioUrlMarker.extract(text).second)
        assertEquals("abc", TrioUrlMarker.stripMarkers(text))
        assertEquals("trio://attachments/v.mp4", TrioUrlMarker.extractUrl("${esc}]1337;TrioOpenFloat=trio://attachments/v.mp4$bel"))
    }

    @Test fun plainMarkerBytesUnchanged() {
        val (cleaned, captures) = TrioUrlMarker.extractCaptures("no marker here")
        assertEquals("no marker here", cleaned)
        assertTrue(captures.isEmpty())
    }
}
