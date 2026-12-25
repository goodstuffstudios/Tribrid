package moe.shizuku.manager.sd

import org.junit.Assert.*
import org.junit.Test

class RulesTest {
    private fun c(on: Boolean = false, loc: Int = -1, sys: Boolean = false, self: Boolean = false, admin: Boolean = false,
                  force: Boolean = false, accepts: Boolean? = null) = classify(on, loc, sys, self, admin, force, accepts)

    @Test fun genericRulesWhenPhoneCannotBeAsked() {
        assertEquals(Verdict.NEEDS_FORCE, c(loc = -1).verdict)
        assertEquals(Verdict.NEEDS_FORCE, c(loc = 1).verdict)
        assertEquals(Verdict.READY, c(loc = 0).verdict)
        assertEquals(Verdict.READY, c(loc = 2).verdict)
        assertEquals(Verdict.READY, c(loc = 1, force = true).verdict)
    }

    @Test fun phoneAnswerOutranksRules() {
        assertEquals(Verdict.READY, c(loc = 1, accepts = true).verdict)
        assertEquals(LockReason.PHONE_REFUSES, c(loc = 0, accepts = false).lock)
        assertEquals(LockReason.PHONE_REFUSES, c(loc = 1, force = true, accepts = false).lock)
        assertEquals(Verdict.NEEDS_FORCE, c(loc = 1, accepts = false).verdict)
    }

    @Test fun locks() {
        assertEquals(LockReason.SYSTEM, c(sys = true, force = true, accepts = true).lock)
        assertEquals(LockReason.SELF, c(self = true, accepts = true).lock)
        assertEquals(LockReason.DEVICE_ADMIN, c(admin = true, force = true, accepts = false).lock)
        assertEquals(Verdict.ON_SD, c(on = true, admin = true).verdict)
    }

    @Test fun recognisesCardLocations() {
        assertTrue(isOnCard("/mnt/expand/b44db183/app/x/base.apk", false))
        assertTrue(isOnCard("/mnt/asec/com.a-1/base.apk", false))
        assertTrue(isOnCard("/anything", true))
        assertFalse(isOnCard("/data/app/x/base.apk", false))
    }

    @Test fun refusesTheTargetThatCrashesAndroid() {
        assertFalse(isSafeTarget(true, 37, "Google"))
        assertTrue(isSafeTarget(true, 34, "samsung"))
        assertTrue(isSafeTarget(true, 29, "Google"))
        assertTrue(isSafeTarget(false, 37, "Google"))
    }

    @Test fun moveCodes() {
        assertNull(moveError(-100))
        assertNotNull(moveError(-6))
        assertNotNull(moveError(-55))
    }
}
