package moe.shizuku.manager.traces

import org.junit.Assert.*
import org.junit.Test

class TraceRulesTest {
    @Test fun tellsLeftoversFromRealApps() {
        assertNull("in use", whyLeft(true, false, true, true, false))
        assertNull("came with the phone", whyLeft(false, true, false, true, false))
        assertNull("only hidden", whyLeft(false, false, true, true, false))
        assertEquals(Why.CARD, whyLeft(false, false, true, false, false))
        assertEquals(Why.KEPT, whyLeft(false, false, false, false, false))
        assertEquals(Why.PROFILE, whyLeft(false, false, false, true, false))
        assertEquals(Why.ARCHIVED, whyLeft(false, false, false, false, true))
    }

    @Test fun removesForTheWholePhoneFirst() = assertEquals(listOf(listOf("uninstall", "a.b"), listOf("uninstall", "--user", "0", "a.b")), removeTrace("a.b", "0"))

    @Test fun saysWhatAFileWouldDo() {
        assertEquals(Verdict.TRACE, verdict(true, null, 5, null))
        assertEquals(Verdict.NEW, verdict(false, null, 5, null))
        assertEquals(Verdict.UPDATE, verdict(false, 5, 5, true))
        assertEquals(Verdict.OLDER, verdict(false, 6, 5, true))
        assertEquals(Verdict.OTHER_MAKER, verdict(false, 1, 5, false))
    }
}
