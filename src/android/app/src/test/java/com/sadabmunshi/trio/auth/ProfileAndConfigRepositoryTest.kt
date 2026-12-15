package com.sadabmunshi.trio.auth

import org.junit.Assert.assertEquals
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
