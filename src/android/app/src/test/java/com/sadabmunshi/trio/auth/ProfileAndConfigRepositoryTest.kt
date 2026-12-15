package com.sadabmunshi.trio.auth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileAndConfigRepositoryTest {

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
}
