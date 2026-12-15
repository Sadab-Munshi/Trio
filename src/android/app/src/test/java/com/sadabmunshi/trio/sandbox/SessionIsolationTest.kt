package com.sadabmunshi.trio.sandbox

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-android-session-private-mounts] Per-session `/var/trio` directories go
 * only into the owning shell's argv; the global mount table never holds them.
 *
 * The regression this guards: every shell build wrote its session's dirs into
 * the process-global PRootKernel.bindMounts, so the last session to run a
 * command decided what `/var/trio/workspace` meant for the terminal and for
 * every path lookup without a session.
 */
class SessionIsolationTest {

    private val filesDir: File = Files.createTempDirectory("trio-files").toFile()

    @After
    fun cleanUp() {
        filesDir.deleteRecursively()
        for (sub in SessionMounts.SESSION_SUBDIRS) PRootKernel.bindMounts.remove("/var/trio/$sub")
    }

    // ── SessionMounts ─────────────────────────────────────────────────────

    @Test
    fun `a session gets its own four dirs plus the four global ones, all created`() {
        val built = SessionMounts.build(filesDir, "A")
        assertEquals(emptyList<String>(), built.skipped)
        for (sub in SessionMounts.SESSION_SUBDIRS) {
            val host = File(built.mounts.getValue("/var/trio/$sub"))
            assertEquals(File(filesDir, "trio-sessions/A/$sub").absolutePath, host.absolutePath)
            assertTrue("$sub must exist before it is bound", host.isDirectory)
        }
        for (sub in SessionMounts.GLOBAL_SUBDIRS) {
            assertEquals(File(filesDir, "trio-global/$sub").absolutePath, built.mounts["/var/trio/$sub"])
        }
    }

    @Test
    fun `two sessions never share a per-session dir, and do share the global ones`() {
        val a = SessionMounts.build(filesDir, "A").mounts
        val b = SessionMounts.build(filesDir, "B").mounts
        for (sub in SessionMounts.SESSION_SUBDIRS) {
            assertNotEquals("/var/trio/$sub", a["/var/trio/$sub"], b["/var/trio/$sub"])
        }
        for (sub in SessionMounts.GLOBAL_SUBDIRS) {
            assertEquals(a["/var/trio/$sub"], b["/var/trio/$sub"])
        }
    }

    @Test
    fun `building mounts leaves the global table without per-session entries`() {
        SessionMounts.build(filesDir, "A")
        SessionMounts.build(filesDir, "B")
        assertTrue(PRootKernel.bindMounts.keys.none { PRootKernel.isPerSessionPath(it) })
    }

    @Test
    fun `a shell with no session gets the global dirs only`() {
        val built = SessionMounts.build(filesDir, null)
        assertTrue(built.mounts.keys.none { PRootKernel.isPerSessionPath(it) })
        assertEquals(SessionMounts.GLOBAL_SUBDIRS.map { "/var/trio/$it" }, built.mounts.keys.toList())
    }

    @Test
    fun `a dir that cannot be created is skipped and reported, not bound`() {
        // A regular file where the directory should be makes mkdirs fail.
        File(filesDir, "trio-sessions/A").mkdirs()
        File(filesDir, "trio-sessions/A/workspace").writeText("not a directory")
        val built = SessionMounts.build(filesDir, "A")
        assertEquals(listOf("/var/trio/workspace"), built.skipped)
        assertFalse(built.mounts.containsKey("/var/trio/workspace"))
        assertTrue("the others are still bound", built.mounts.containsKey("/var/trio/attachments"))
    }

    @Test
    fun `external mounts pass through unchanged`() {
        val ext = File(filesDir, "sd/photos").apply { mkdirs() }
        val built = SessionMounts.build(filesDir, "A", listOf("/var/trio/mounts/photos" to ext.absolutePath))
        assertEquals(ext.absolutePath, built.mounts["/var/trio/mounts/photos"])
    }

    @Test
    fun `argv pairs are -b host colon guest in bind order`() {
        val args = SessionMounts.toProotArgs(linkedMapOf("/var/trio/workspace" to "/h/ws", "/var/trio/shared" to "/h/sh"))
        assertEquals(listOf("-b", "/h/ws:/var/trio/workspace", "-b", "/h/sh:/var/trio/shared"), args)
    }

    // ── PRootKernel global table ──────────────────────────────────────────

    @Test
    fun `the global table refuses per-session mounts and accepts global ones`() {
        PRootKernel.addBindMount("/var/trio/workspace", "/h/ws")
        PRootKernel.addBindMount("/var/trio/attachments/sub", "/h/at")
        assertNull(PRootKernel.bindMounts["/var/trio/workspace"])
        assertNull(PRootKernel.bindMounts["/var/trio/attachments/sub"])
        PRootKernel.addBindMount("/var/trio/test-global-probe", "/h/g")
        assertEquals("/h/g", PRootKernel.bindMounts.remove("/var/trio/test-global-probe"))
    }

    @Test
    fun `per-session path classification`() {
        for (p in listOf("/var/trio/workspace", "/var/trio/attachments/a.png", "/var/trio/offloads/x", "/var/trio/browser/s.jpg")) {
            assertTrue(p, PRootKernel.isPerSessionPath(p))
        }
        for (p in listOf("/var/trio/shared/a", "/var/trio/memory", "/var/trio/mounts/x", "/var/trio/workspace2", "/root/workspace")) {
            assertFalse(p, PRootKernel.isPerSessionPath(p))
        }
    }

    @Test
    fun `a lookup with no session gets the legacy most-recent-session answer, explicitly`() {
        PRootKernel.noteLegacySession(filesDir, "B")
        val before = PRootKernel.legacyResolveCount
        val f = PRootKernel.resolveHostPath("/var/trio/attachments/cat.png")
        assertEquals(File(filesDir, "trio-sessions/B/attachments/cat.png").absolutePath, f?.absolutePath)
        assertEquals(before + 1, PRootKernel.legacyResolveCount)
        // A session-aware lookup is unaffected by the hint.
        val scoped = SessionMounts.sessionDir(filesDir, "A", "attachments")
        assertEquals(File(filesDir, "trio-sessions/A/attachments").absolutePath, scoped.absolutePath)
    }

    // ── Wiring ────────────────────────────────────────────────────────────

    private fun src(path: String) = File("src/main/java/com/sadabmunshi/trio/$path").readText()

    @Test
    fun `the coordinator builds private mounts and no longer writes the global table`() {
        val coord = src("sandbox/ExecutionCoordinator.kt")
        assertFalse(coord.contains("PRootKernel.addBindMount("))
        assertTrue(coord.contains("SessionMounts.forContext(appContext, sessionId)"))
        // Both shell types take their -b argv from the private map only.
        assertTrue(src("sandbox/PersistentShell.kt").contains("for ((linuxPath, hostPath) in sessionBindMounts)"))
        assertTrue(src("sandbox/FreshProcessShell.kt").contains("for ((linuxPath, hostPath) in sessionBindMounts)"))
    }

    @Test
    fun `the terminal mounts its chat's dirs and says which files it sees`() {
        val term = src("sandbox/TerminalSession.kt")
        assertTrue(term.contains("buildInteractiveCommand(sessionId)"))
        assertTrue(term.contains("_outputBytes.emit(banner(sessionId).toByteArray())"))
        assertTrue(term.contains("Global terminal — not tied to any chat"))
    }
}
