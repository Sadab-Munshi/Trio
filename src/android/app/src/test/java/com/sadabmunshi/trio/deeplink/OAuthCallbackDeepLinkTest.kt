package com.sadabmunshi.trio.deeplink

import android.net.Uri
import com.sadabmunshi.trio.auth.OAuthCallbackHolder
import com.sadabmunshi.trio.auth.OAuthCallbackPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OAuthCallbackDeepLinkTest {

    @Test
    fun `callback route parses code and state`() {
        val action = DeepLinkHandler.parse(Uri.parse("trio://oauth/callback?code=auth%2Bcode&state=s%2F1"))

        assertEquals(
            DeepLinkAction.OAuthCallback(OAuthCallbackPayload(code = "auth+code", state = "s/1", error = null)),
            action,
        )
    }

    @Test
    fun `callback route parses error and state without a code`() {
        val action = DeepLinkHandler.parse(Uri.parse("trio://oauth/callback?error=access_denied&state=opaque"))

        assertEquals(
            DeepLinkAction.OAuthCallback(OAuthCallbackPayload(code = null, state = "opaque", error = "access_denied")),
            action,
        )
    }

    @Test
    fun `only the trio oauth callback path is recognized`() {
        assertEquals(DeepLinkAction.Unknown, DeepLinkHandler.parse(Uri.parse("https://oauth/callback?code=x")))
        assertEquals(DeepLinkAction.Unknown, DeepLinkHandler.parse(Uri.parse("trio://oauth/return?code=x")))
        assertEquals(DeepLinkAction.Unknown, DeepLinkHandler.parse(Uri.parse("trio://oauth/other?code=x")))
    }

    @Test
    fun `callback holder publishes and consumes an in-memory result once`() {
        OAuthCallbackHolder.consume()
        val callback = OAuthCallbackPayload(code = "abc", state = "nonce", error = null)

        OAuthCallbackHolder.publish(callback)

        assertEquals(callback, OAuthCallbackHolder.peek())
        assertEquals(callback, OAuthCallbackHolder.consume())
        assertNull(OAuthCallbackHolder.consume())
    }
}
