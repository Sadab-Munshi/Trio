package com.sadabmunshi.trio.backup

import com.sadabmunshi.trio.ProductionSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `secrets.json` writes its version and every section, including empty ones. */
class BackupSecretsDefaultsTest {

    private val requiredSections = setOf("v", "providers", "envVars", "mcpOAuth")

    private fun parse(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `an env-only package writes v and every empty section`() {
        val text = BackupFormat.encodeSecrets(
            BackupSecrets(envVars = listOf(BackupSecrets.EnvVarSecret("ZZ_ON", "dmFsdWU="))),
        )
        val obj = parse(text)
        assertTrue("missing sections in $text", obj.keys.containsAll(requiredSections))
        assertEquals(1, obj["v"]!!.jsonPrimitive.int)
        assertEquals(JsonArray(emptyList()), obj["providers"])
        assertEquals(JsonArray(emptyList()), obj["mcpOAuth"])
        assertEquals(1, obj["envVars"]!!.jsonArray.size)
        assertEquals(setOf("name", "value"), obj["envVars"]!!.jsonArray.single().jsonObject.keys)
    }

    @Test
    fun `a provider package writes all sections and omits absent credentials`() {
        val text = BackupFormat.encodeSecrets(
            BackupSecrets(
                providers = listOf(
                    BackupSecrets.ProviderSecret(instanceId = "i1", label = "OpenAI", providerType = "openai", apiKey = "c2s="),
                ),
                mcpOAuth = listOf(BackupSecrets.MCPOAuthSecret(serverId = "s1", token = "dA==")),
            ),
        )
        val obj = parse(text)
        assertTrue("missing sections in $text", obj.keys.containsAll(requiredSections))
        assertEquals(1, obj["v"]!!.jsonPrimitive.int)
        assertFalse("absent optional credentials must not serialize as null", text.contains("null"))
        val provider = obj["providers"]!!.jsonArray.single().jsonObject
        assertEquals(setOf("instanceId", "label", "providerType", "apiKey"), provider.keys)
        val mcp = obj["mcpOAuth"]!!.jsonArray.single().jsonObject
        assertEquals(setOf("serverId", "token"), mcp.keys)
    }

    @Test
    fun `secrets round trip through the Android importer`() {
        val secrets = BackupSecrets(
            providers = listOf(
                BackupSecrets.ProviderSecret(instanceId = "i1", apiKey = "a2V5", oauthEmail = "bUBleA=="),
            ),
            envVars = listOf(BackupSecrets.EnvVarSecret("A", "MQ=="), BackupSecrets.EnvVarSecret("B", "Mg==")),
            mcpOAuth = listOf(BackupSecrets.MCPOAuthSecret(serverId = "s", token = "dA==", clientSecret = "Yw==")),
        )
        val back = BackupFormat.json.decodeFromString(BackupSecrets.serializer(), BackupFormat.encodeSecrets(secrets))
        assertEquals(secrets, back)

        val empty = BackupSecrets()
        val emptyText = BackupFormat.encodeSecrets(empty)
        assertEquals("""{"v":1,"providers":[],"envVars":[],"mcpOAuth":[]}""", emptyText)
        assertEquals(empty, BackupFormat.json.decodeFromString(BackupSecrets.serializer(), emptyText))
    }

    @Test
    fun `the shared backup encoder is unchanged - only secrets json writes defaults`() {
        assertEquals("""{"envVars":[{"name":"K","value":"dg=="}]}""",
            BackupFormat.json.encodeToString(BackupSecrets.serializer(),
                BackupSecrets(envVars = listOf(BackupSecrets.EnvVarSecret("K", "dg==")))))
    }

    @Test
    fun `the exporter writes secrets json through encodeSecrets`() {
        val exporter = ProductionSources.read("backup/BackupExporter.kt")
        assertTrue(exporter.contains("""File(staging, "secrets.json").writeText(BackupFormat.encodeSecrets(secrets))"""))
        assertFalse(exporter.contains("encodeToString(BackupSecrets.serializer()"))
    }
}
