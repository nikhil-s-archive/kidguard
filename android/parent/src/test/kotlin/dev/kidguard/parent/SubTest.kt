package dev.kidguard.parent

import org.junit.Assert.*
import org.junit.Test

class SubTest {
    @Test fun codeGenerationAndValidation() {
        val code = SubLogic.makeCode(ByteArray(12) { it.toByte() })
        assertTrue(code, Regex("^KG-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}$").matches(code))
        assertEquals(code, SubLogic.cleanCode("  ${code.lowercase()}  "))
        assertEquals("", SubLogic.cleanCode("KG-0000-1111-OOOO"))   // ambiguous chars rejected
        assertEquals("", SubLogic.cleanCode("../etc/passwd"))
        assertEquals(
            "https://raw.githubusercontent.com/nikhil-s-archive/kidguard/subscriptions/subs/$code",
            SubLogic.verifyUrl(code),
        )
        assertTrue(SubLogic.verifyUrl(code, 42L).endsWith("/subs/$code?t=42"))
    }

    @Test fun activeBodyAcceptsEmptyAndNotesOnlyRejectsExplicitRevoke() {
        assertTrue(SubLogic.isActiveBody(""))
        assertTrue(SubLogic.isActiveBody("   "))
        assertTrue(SubLogic.isActiveBody("active"))
        assertTrue(SubLogic.isActiveBody("Rahul - paid 2026-12-28"))
        assertFalse(SubLogic.isActiveBody("revoked"))
        assertFalse(SubLogic.isActiveBody("  FALSE "))
        assertFalse(SubLogic.isActiveBody("0"))
        assertFalse(SubLogic.isActiveBody("off"))
    }

    @Test fun twoHourTrialAndClockRollbackGuard() {
        val t0 = 1_700_000_000_000L
        val hour = SubLogic.HOUR_MS
        // Free flavor is never locked
        assertFalse(SubLogic.isLocked(subRequired = false, subscribed = false, firstLaunchAt = t0, maxSeenAt = t0, now = t0 + 10 * hour))
        // Subscribed user is never locked
        assertFalse(SubLogic.isLocked(subRequired = true, subscribed = true, firstLaunchAt = t0, maxSeenAt = t0, now = t0 + 10 * hour))
        // First 2 hours unlocked
        assertFalse(SubLogic.isLocked(true, false, t0, t0, t0))
        assertEquals(2, SubLogic.hoursLeft(t0, t0, t0))
        assertFalse(SubLogic.isLocked(true, false, t0, t0, t0 + hour + 1_000L))
        assertEquals(1, SubLogic.hoursLeft(t0, t0, t0 + hour + 1_000L))
        assertFalse(SubLogic.isLocked(true, false, t0, t0, t0 + 2 * hour - 1L))
        // After 2 hours: locked
        assertTrue(SubLogic.isLocked(true, false, t0, t0, t0 + 2 * hour))
        assertEquals(0, SubLogic.hoursLeft(t0, t0, t0 + 2 * hour))
        // Clock set backward does not unlock an already-expired trial
        assertTrue(SubLogic.isLocked(true, false, t0, t0 + 2 * hour, t0 + 30 * 60_000L))
    }

    @Test fun parseGrantSupportsDurationDateAndLifetime() {
        val now = 1_767_000_000_000L
        val day = SubLogic.DAY_MS
        assertTrue(SubLogic.parseGrant("", now).isLifetime)
        assertTrue(SubLogic.parseGrant("lifetime", now).isLifetime)
        assertTrue(SubLogic.parseGrant("paid user note", now).isLifetime)
        assertFalse(SubLogic.parseGrant("revoked", now).active)

        val d30 = SubLogic.parseGrant("30d", now)
        assertTrue(d30.active)
        assertEquals(30, d30.days)
        assertEquals(now + 30 * day, d30.untilMs)
        assertEquals(now + 90 * day, SubLogic.parseGrant("days=90 Rahul", now).untilMs)
        assertEquals(now + 7 * day, SubLogic.parseGrant("7", now).untilMs)

        val dated = SubLogic.parseGrant("until=2027-01-31", now)
        assertTrue(dated.active)
        assertEquals(0, dated.days)
        assertEquals("2027-01-31", SubLogic.formatDateUtc(dated.untilMs))
        val iso = SubLogic.parseGrant("2027-02-01T12:00:00Z", now)
        assertEquals("2027-02-01", SubLogic.formatDateUtc(iso.untilMs))

        // Timed subscription locks on expiry and resists clock rollback
        assertFalse(SubLogic.isLocked(true, true, now, now, now + 29 * day, d30.untilMs))
        assertTrue(SubLogic.isLocked(true, true, now, now, now + 30 * day, d30.untilMs))
        assertTrue(SubLogic.isLocked(true, true, now, now + 30 * day, now + 10 * day, d30.untilMs))
        // Re-activating same expired `30d` body is blocked until owner changes the file
        assertTrue(SubLogic.canActivate(d30, "", now))
        assertFalse(SubLogic.canActivate(d30, d30.sig, now + 31 * day))
        val renewed = SubLogic.parseGrant("30d renew-2", now + 31 * day)
        assertTrue(SubLogic.canActivate(renewed, d30.sig, now + 31 * day))
        // Expired explicit date cannot reactivate
        assertFalse(SubLogic.canActivate(SubLogic.parseGrant("2025-01-01", now), "", now))
    }

    @Test fun plansAndCouponHashing() {
        assertEquals(listOf("yearly" to 365, "monthly" to 30, "daily" to 1), SubLogic.PLANS.map { it.id to it.days })
        assertEquals(listOf("₹2,500", "₹300", "₹50"), SubLogic.PLANS.map { it.price })
        assertEquals(15, SubLogic.COUPON_HASHES.size)
        assertEquals("KG-ABCD-1234", SubLogic.normalizeCoupon("  kg-abcd-1234  "))
        assertEquals("", SubLogic.normalizeCoupon("../bad"))
        assertEquals(SubLogic.couponHash("kg-abcd-1234"), SubLogic.couponHash(" KG-ABCD-1234 "))
        assertNull(SubLogic.couponDays("INVALID-CODE"))
        assertEquals(
            "https://raw.githubusercontent.com/nikhil-s-archive/kidguard/subscriptions/coupons/KG-TEST-1234",
            SubLogic.couponUrl("kg-test-1234"),
        )
    }

    @Test fun proxyBlocksActionsAndStreamsWhenLocked() {
        assertTrue(SubLogic.allowProxyPath("GET", "/api/state"))
        assertTrue(SubLogic.allowProxyPath("GET", "/c/0123456789abcdef/state"))
        assertFalse(SubLogic.allowProxyPath("POST", "/api/cmd"))
        assertFalse(SubLogic.allowProxyPath("PUT", "/api/rules"))
        assertFalse(SubLogic.allowProxyPath("DELETE", "/api/files/1"))
        assertFalse(SubLogic.allowProxyPath("GET", "/api/listen?k=abc"))
        assertFalse(SubLogic.allowProxyPath("GET", "/api/screen?max=720"))
        assertFalse(SubLogic.allowProxyPath("GET", "/api/mjpeg"))
        assertFalse(SubLogic.allowProxyPath("GET", "/c/0123456789abcdef/frame?after=1"))
        assertFalse(SubLogic.allowProxyPath("GET", "/c/0123456789abcdef/file?to=parent"))
    }
}
