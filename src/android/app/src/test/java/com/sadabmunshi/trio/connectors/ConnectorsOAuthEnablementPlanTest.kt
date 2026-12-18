package com.sadabmunshi.trio.connectors

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectorsOAuthEnablementPlanTest {
    @Test
    fun successfulProviderMatchEnablesItsDisabledUserConnector() {
        val connector = googleConnector()
        val state = ConnectorsUiState(
            catalog = listOf(connector),
            enabledByConnectorId = mapOf(connector.id to false),
        )

        assertEquals(
            OAuthConnectorEnablementPlan.Enable(connector.id),
            oauthConnectorEnablementPlan(ConnectorOAuthProvider.GOOGLE, state),
        )
    }

    @Test
    fun alreadyEnabledConnectorNeedsNoSecondEnablementWrite() {
        assertEquals(
            OAuthConnectorEnablementPlan.AlreadyEnabled,
            oauthConnectorEnablementPlan(ConnectorOAuthProvider.GOOGLE, ConnectorsUiState(catalog = listOf(googleConnector()))),
        )
    }

    @Test
    fun unavailableOrMismatchedProviderContractFailsClosed() {
        val mismatched = googleConnector().copy(authType = "none")
        val disabledByAdmin = googleConnector().copy(enabled = false)

        assertEquals(
            OAuthConnectorEnablementPlan.Unavailable,
            oauthConnectorEnablementPlan(ConnectorOAuthProvider.GOOGLE, ConnectorsUiState(catalog = listOf(mismatched))),
        )
        assertEquals(
            OAuthConnectorEnablementPlan.Unavailable,
            oauthConnectorEnablementPlan(ConnectorOAuthProvider.GOOGLE, ConnectorsUiState(catalog = listOf(disabledByAdmin))),
        )
    }

    @Test
    fun microsoftContractIsNotMatchedByGoogleOrAnArbitraryConnector() {
        val microsoft = ConnectorCatalogEntry(
            id = "microsoft-id",
            slug = ConnectorOAuthProvider.MICROSOFT.connectorSlug,
            name = "Microsoft 365",
            kind = ConnectorOAuthProvider.MICROSOFT.connectorKind,
            authType = ConnectorOAuthProvider.MICROSOFT.authType,
        )

        assertEquals(
            OAuthConnectorEnablementPlan.AlreadyEnabled,
            oauthConnectorEnablementPlan(ConnectorOAuthProvider.MICROSOFT, ConnectorsUiState(catalog = listOf(microsoft))),
        )
        assertEquals(
            OAuthConnectorEnablementPlan.Unavailable,
            oauthConnectorEnablementPlan(ConnectorOAuthProvider.GOOGLE, ConnectorsUiState(catalog = listOf(microsoft))),
        )
    }

    private fun googleConnector() = ConnectorCatalogEntry(
        id = "google-id",
        slug = ConnectorOAuthProvider.GOOGLE.connectorSlug,
        name = "Google Workspace",
        kind = ConnectorOAuthProvider.GOOGLE.connectorKind,
        authType = ConnectorOAuthProvider.GOOGLE.authType,
    )
}
