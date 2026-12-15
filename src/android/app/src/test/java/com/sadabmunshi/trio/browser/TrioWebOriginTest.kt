package com.sadabmunshi.trio.browser

import com.sadabmunshi.trio.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [FIX-261122-ANDROID-FETCH] trio:// pages load from a synthetic https origin
 * (https://<host>.trio.localhost) so fetch()/XHR work; everything the agent
 * sees is mapped back to trio://.
 */
class TrioWebOriginTest {

    @Test fun `trio url maps to its host origin and back`() {
        val m = "trio://workspace/game/index.html?v=3#top"
        val w = TrioWebOrigin.toWeb(m)
        assertEquals("https://workspace.trio.localhost/game/index.html?v=3#top", w)
        assertEquals(m, TrioWebOrigin.toTrio(w!!))
    }

    @Test fun `each trio host gets its own origin`() {
        assertEquals("https://shared.trio.localhost/bct/a.json", TrioWebOrigin.toWeb("trio://shared/bct/a.json"))
        assertEquals("https://attachments.trio.localhost/x.png", TrioWebOrigin.toWeb("trio://attachments/x.png"))
    }

    @Test fun `host is lowercased and an empty path becomes slash`() {
        assertEquals("https://workspace.trio.localhost/", TrioWebOrigin.toWeb("TRIO://Workspace"))
        assertEquals("https://workspace.trio.localhost/?a=1", TrioWebOrigin.toWeb("trio://workspace?a=1"))
        assertEquals("trio://workspace/", TrioWebOrigin.toTrio("https://workspace.trio.localhost"))
    }

    @Test fun `percent encoding in the path is kept as is`() {
        val m = "trio://workspace/%E4%B8%AD%20a.html"
        assertEquals("https://workspace.trio.localhost/%E4%B8%AD%20a.html", TrioWebOrigin.toWeb(m))
        assertEquals(m, TrioWebOrigin.toTrio(TrioWebOrigin.toWeb(m)!!))
    }

    @Test fun `hosts that cannot be a dns label keep trio scheme`() {
        assertNull(TrioWebOrigin.toWeb("trio:///var/trio/workspace/a.html"))
        assertNull(TrioWebOrigin.toWeb("trio://bad_host/a.html"))
        assertNull(TrioWebOrigin.toWeb("trio://-x/a.html"))
        assertNull(TrioWebOrigin.toWeb("https://example.com/"))
    }

    @Test fun `only the synthetic domain maps back`() {
        assertNull(TrioWebOrigin.toTrio("https://example.com/a"))
        assertNull(TrioWebOrigin.toTrio("https://workspace.trio.localhost.evil.com/a"))
        assertNull(TrioWebOrigin.toTrio("https://a.b.trio.localhost/a"))
        assertNull(TrioWebOrigin.toTrio("https://evilminis.localhost/a"))
    }

    @Test fun `any host on the domain is intercepted even if it does not map`() {
        assertTrue(TrioWebOrigin.isWebHost("workspace.trio.localhost"))
        assertTrue(TrioWebOrigin.isWebHost("a.b.trio.localhost"))
        assertTrue(TrioWebOrigin.isWebHost("TRIO.LOCALHOST"))
        assertFalse(TrioWebOrigin.isWebHost("evilminis.localhost"))
        assertFalse(TrioWebOrigin.isWebHost("example.com"))
        assertFalse(TrioWebOrigin.isWebHost(null))
    }

    @Test fun `display maps synthetic urls and leaves others`() {
        assertEquals("trio://workspace/a.html", TrioWebOrigin.display("https://workspace.trio.localhost/a.html"))
        assertEquals("https://example.com/", TrioWebOrigin.display("https://example.com/"))
        assertNull(TrioWebOrigin.display(null))
    }

    @Test fun `display text rewrites every synthetic origin in free text`() {
        val t = "Navigated to https://workspace.trio.localhost/i.html\n[URL Changed] about:blank -> https://Shared.trio.localhost/x"
        assertEquals("Navigated to trio://workspace/i.html\n[URL Changed] about:blank -> trio://shared/x", TrioWebOrigin.displayText(t))
        assertEquals("plain https://example.com text", TrioWebOrigin.displayText("plain https://example.com text"))
        val evil = "see https://workspace.trio.localhost.evil.com/x"
        assertEquals(evil, TrioWebOrigin.displayText(evil))
        assertEquals("trio://workspace/?q=1", TrioWebOrigin.toTrio("https://workspace.trio.localhost?q=1"))
    }

    @Test fun `cors is granted only to another synthetic origin`() {
        assertEquals("https://workspace.trio.localhost", TrioWebOrigin.corsOrigin("https://workspace.trio.localhost"))
        assertNull(TrioWebOrigin.corsOrigin("https://evil.com"))
        assertNull(TrioWebOrigin.corsOrigin("null"))
        assertNull(TrioWebOrigin.corsOrigin(null))
        assertNull(TrioWebOrigin.corsOrigin("https://workspace.trio.localhost/path"))
    }

    @Test fun `decoded paths that climb out are refused`() {
        assertTrue(TrioWebOrigin.isSafePath("/game/models/cube.glb"))
        assertTrue(TrioWebOrigin.isSafePath("/a..b/c..txt"))
        assertFalse(TrioWebOrigin.isSafePath("/a/../../../data/x"))
        assertFalse(TrioWebOrigin.isSafePath("/.."))
        assertFalse(TrioWebOrigin.isSafePath("/a\\..\\b"))
        assertFalse(TrioWebOrigin.isSafePath("/a\u0000b"))
    }

    @Test fun `shim rewrites absolute trio urls to the same origin form`() {
        val s = TrioWebOrigin.FETCH_SHIM
        assertTrue(s.contains("'.trio.localhost'"))
        assertTrue(s.contains("window.fetch = function"))
        assertTrue(s.contains("XMLHttpRequest.prototype.open = function"))
        assertEquals(setOf("https://*.trio.localhost"), TrioWebOrigin.SHIM_ORIGIN_RULES)
    }

    @Test fun `manager is wired to the synthetic origin`() {
        val src = ProductionSources.read("browser/BrowserUseManager.kt")
        val intercept = src.substringAfter("override fun shouldInterceptRequest(").substringBefore("private var mainFrameIsTrioWeb")
        assertTrue(intercept.contains("TrioWebOrigin.isWebHost(url.host)"))
        assertTrue(intercept.contains("return interceptTrioWebRequest(request, url)"))
        val web = src.substringAfter("private fun interceptTrioWebRequest(").substringBefore("private fun interceptTrioURL(")
        // A website's page or iframe is refused; only GET/HEAD; never null.
        assertTrue(web.contains("plain(403, \"Forbidden\")"))
        assertTrue(web.contains("plain(405, \"Method Not Allowed\")"))
        assertTrue(web.contains("?: plain(500, \"Internal Error\")"))
        val resolve = src.substringAfter("private fun resolveTrioFile(").substringBefore("private fun ensureMetaViewport")
        assertTrue(resolve.contains("TrioWebOrigin.isSafePath(path)"))
        val nav = src.substringAfter("private suspend fun navigate(").substringBefore("private suspend fun navigationMetadata")
        assertTrue(nav.contains("TrioWebOrigin.toWeb(normalized) ?: normalized"))
        assertTrue(src.contains("webView.loadUrl(TrioWebOrigin.toWeb(normalized) ?: normalized)"))
        // Page-initiated trio:// navigations load instead of being dropped.
        val override = src.substringAfter("override fun shouldOverrideUrlLoading(").substringBefore("BrowserExternalSchemeHandler")
        assertTrue(override.contains("TrioWebOrigin.toWeb(urlStr ?: \"\")"))
        // Results and the address bar show trio://.
        assertTrue(src.contains("TrioWebOrigin.displayText(result.text)"))
        assertTrue(src.contains("val shownUrl = TrioWebOrigin.display(url)"))
    }
}
