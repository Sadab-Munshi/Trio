package com.sadabmunshi.trio.auth

import android.content.Context
import com.sadabmunshi.trio.ProductionSources
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
class ProfileAndConfigRepositoryTest {

    @Test
    fun `cached completed profile and valid launch checks can be read before network work`() {
        val context = RuntimeEnvironment.getApplication()
        val preferences = context.getSharedPreferences("profile-launch-cache-test", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        val userId = "cached-user"
        val profile = UserProfileRecord(
            userId = userId,
            displayName = "Trio User",
            termsAcceptedAt = "2026-12-15T00:00:00Z",
            privacyAcceptedAt = "2026-12-15T00:00:00Z",
        )
        val config = AppConfigRecord(minAppVersion = "1.2.3", chatModel = "server-chat")
        preferences.edit()
            .putBoolean("onboarding_complete:$userId", true)
            .putString(
                "profile_snapshot:$userId",
                ProfileAndConfigRepository.json.encodeToString(UserProfileRecord.serializer(), profile),
            )
            .putString(
                ProfileAndConfigRepository.KEY_APP_CONFIG_CACHE,
                ProfileAndConfigRepository.json.encodeToString(AppConfigRecord.serializer(), config),
            )
            .putString("quota_status:$userId", "active")
            .commit()

        val repository = ProfileAndConfigRepository(
            projectUrl = "https://project.supabase.co",
            publishableKey = "test-publishable-key",
            httpClient = OkHttpClient(),
            preferences = preferences,
        )

        val cachedProfile = repository.cachedProfile(userId)
        assertTrue(cachedProfile is ProfileFetchResult.Cached)
        assertEquals(profile, (cachedProfile as ProfileFetchResult.Cached).profile)
        val cachedChecks = repository.cachedLaunchChecks(userId)
        assertNotNull(cachedChecks)
        assertEquals("1.2.3", cachedChecks?.config?.minAppVersion)
        assertEquals("active", cachedChecks?.quotaStatus)
        assertFalse(cachedChecks?.minimumVersionReportedRemotely ?: true)
        assertFalse(cachedChecks?.quotaStatusReportedRemotely ?: true)

        assertNull(repository.cachedProfile("different-user"))
        assertNull(repository.cachedLaunchChecks("different-user"))
        preferences.edit().clear().commit()
    }

    @Test
    fun `invalid or incomplete launch cache never counts as a valid startup snapshot`() {
        val context = RuntimeEnvironment.getApplication()
        val preferences = context.getSharedPreferences("profile-launch-cache-invalid-test", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        val userId = "cached-user"
        val repository = ProfileAndConfigRepository(
            projectUrl = "https://project.supabase.co",
            publishableKey = "test-publishable-key",
            httpClient = OkHttpClient(),
            preferences = preferences,
        )

        preferences.edit()
            .putString(
                ProfileAndConfigRepository.KEY_APP_CONFIG_CACHE,
                ProfileAndConfigRepository.json.encodeToString(
                    AppConfigRecord.serializer(),
                    AppConfigRecord(minAppVersion = "not-a-version"),
                ),
            )
            .putString("quota_status:$userId", "active")
            .commit()
        assertNull(repository.cachedLaunchChecks(userId))

        preferences.edit()
            .putString(
                ProfileAndConfigRepository.KEY_APP_CONFIG_CACHE,
                ProfileAndConfigRepository.json.encodeToString(
                    AppConfigRecord.serializer(),
                    AppConfigRecord(minAppVersion = "1.2.3"),
                ),
            )
            .putString("quota_status:$userId", "unknown")
            .commit()
        assertNull(repository.cachedLaunchChecks(userId))
        preferences.edit().clear().commit()
    }

    @Test
    fun `startup policy only honors minimum version and status when reported remotely`() {
        val gate = ProductionSources.read("ui/auth/TrioAuthGate.kt")
        assertTrue(gate.contains("checks.minimumVersionReportedRemotely &&"))
        assertTrue(gate.contains("checks.quotaStatusReportedRemotely &&"))
        assertTrue(gate.contains("if (allowWorkspaceWhileChecking) content()"))
    }

    @Test
    fun `onboarding requires both consent timestamps and a nonblank display name`() {
        val completed = UserProfileRecord(
            userId = "user-1",
            displayName = "Trio User",
            termsAcceptedAt = "2026-12-15T00:00:00Z",
            privacyAcceptedAt = "2026-12-15T00:00:00Z",
        )
        assertTrue(completed.hasRecordedConsents())
        assertTrue(completed.hasCompletedOnboarding())

        assertFalse(completed.copy(termsAcceptedAt = null).hasCompletedOnboarding())
        assertFalse(completed.copy(privacyAcceptedAt = " ").hasCompletedOnboarding())
        assertFalse(completed.copy(displayName = "  ").hasCompletedOnboarding())
    }

    @Test
    fun `onboarding profile upsert does not overwrite dedicated chat sync consent`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val preferences = context.getSharedPreferences("profile-upsert-consent-test", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        val requestJson = AtomicReference<String?>()
        val preferHeader = AtomicReference<String?>()
        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val body = Buffer()
                request.body?.writeTo(body)
                requestJson.set(body.readUtf8())
                preferHeader.set(request.header("Prefer"))
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(201)
                    .message("Created")
                    .body(
                        """[{"user_id":"profile-user","chat_sync_enabled":true}]"""
                            .toResponseBody(ProfileAndConfigRepository.JSON_MEDIA_TYPE),
                    )
                    .build()
            }
            .build()
        val repository = ProfileAndConfigRepository(
            projectUrl = "https://project.supabase.co",
            publishableKey = "test-publishable-key",
            httpClient = httpClient,
            preferences = preferences,
        )

        val profile = repository.upsertProfile(
            userId = "profile-user",
            email = "user@example.test",
            displayName = "Trio User",
            termsAcceptedAt = "2026-12-15T00:00:00Z",
            privacyAcceptedAt = "2026-12-15T00:00:00Z",
            marketingOptIn = false,
            cloudSyncEnabled = false,
            accessToken = "test-user-token",
        )

        assertFalse(JSONObject(checkNotNull(requestJson.get())).has("chat_sync_enabled"))
        assertEquals("resolution=merge-duplicates,return=representation", preferHeader.get())
        assertTrue(profile.chatSyncEnabled)
        preferences.edit().clear().commit()
    }

    @Test
    fun `profile rows without dedicated consent default chat sync to off`() {
        val profiles = ProfileAndConfigRepository.json.decodeFromString<List<UserProfileRecord>>(
            """[{"user_id":"older-schema-user"}]""",
        )

        assertFalse(profiles.single().chatSyncEnabled)
    }

    @Test
    fun `default app config matches the database minimum version`() {
        assertEquals(1, AppConfigRecord.DEFAULT.id)
        assertEquals("0.1.0", AppConfigRecord.DEFAULT.minAppVersion)
    }

    @Test
    fun `minimum version uses numeric semantic version ordering`() {
        assertTrue(NumericSemVer.isBelowMinimum("1.2.9", "1.2.10"))
        assertTrue(NumericSemVer.isBelowMinimum("1.9.99", "1.10.0"))
        assertFalse(NumericSemVer.isBelowMinimum("1.10.0", "1.9.99"))
        assertFalse(NumericSemVer.isBelowMinimum("1.2.3", "1.2.3"))
    }

    @Test
    fun `release versions sort after their prereleases`() {
        assertTrue(NumericSemVer.isBelowMinimum("1.2.3-rc.9", "1.2.3"))
        assertTrue(NumericSemVer.isBelowMinimum("1.2.3-alpha.9", "1.2.3-alpha.10"))
        assertFalse(NumericSemVer.isBelowMinimum("1.2.3-alpha.10", "1.2.3-alpha.9"))
        assertFalse(NumericSemVer.isBelowMinimum("1.2.3--1", "1.2.3-1"))
    }

    @Test
    fun `invalid semver is not silently treated as a numeric version`() {
        assertFalse(NumericSemVer.isValid("1.2"))
        assertFalse(NumericSemVer.isValid("1.02.3"))
        assertFalse(NumericSemVer.isValid("1.2.3-alpha.01"))
    }
}
