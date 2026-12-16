package com.sadabmunshi.trio.deeplink

import android.net.Uri
import com.sadabmunshi.trio.ui.navigation.Routes
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConnectorsDeepLinkTest {
    @Test
    fun `connector settings aliases open the browse screen`() {
        for (path in listOf("connectors", "browse-connectors", "browse_connectors")) {
            val action = DeepLinkHandler.parse(Uri.parse("trio://settings/$path"))
            assertEquals(DeepLinkAction.OpenSettingsScreen(Routes.CONNECTORS), action)
        }
    }
}
