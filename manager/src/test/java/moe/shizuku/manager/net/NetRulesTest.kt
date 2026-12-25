package moe.shizuku.manager.net

import java.util.TimeZone
import org.junit.Assert.*
import org.junit.Test

class NetRulesTest {
    private val port = TimeZone.getTimeZone("Indian/Mauritius")
    private val day = 86_400_000L
    private val start = 1_766_655_000_000L // some afternoon

    @Test fun cycleStartsAtTheMinuteOfActivation() {
        val p = Plan(start, 30, 1000)
        assertEquals(start, cycleAt(p, start, port).first)
        assertEquals(start, cycleAt(p, start + 30 * day - 1, port).first)
        assertEquals(start + 30 * day, cycleAt(p, start + 30 * day, port).first)
        assertEquals(start + 90 * day, cycleAt(p, start + 100 * day, port).first)
        assertEquals(start - 30 * day, cycleAt(p, start - 1, port).first)
        assertEquals(start + 30 * day - 1, cycleAt(p, start + day, port).last)
    }

    @Test fun clockChangesDontMoveTheRenewal() {
        val ny = TimeZone.getTimeZone("America/New_York")
        val p = Plan(1_772_300_000_000L, 30, 1000) // late February, before the clocks change
        val c = cycleAt(p, p.start + 40 * day, ny)
        assertEquals(30 * day - 3_600_000, c.first - p.start)
        assertTrue(p.start + 40 * day in c)
    }

    @Test fun warnsOnceAndPausesUntilResumed() {
        assertEquals(Step.NONE, stepFor(10_999_999_999, 11.0, 13.0, false, false))
        assertEquals(Step.WARN, stepFor(11 * GB, 11.0, 13.0, false, false))
        assertEquals(Step.NONE, stepFor(12 * GB, 11.0, 13.0, true, false))
        assertEquals(Step.CUT, stepFor(13 * GB, 11.0, 13.0, true, false))
        assertEquals(Step.CUT, stepFor(13 * GB, 11.0, 13.0, false, false))
        assertEquals(Step.NONE, stepFor(20 * GB, 11.0, 13.0, true, true))
        assertEquals(Step.NONE, stepFor(20 * GB, 11.0, null, true, false))
    }

    @Test fun networkTypes() {
        val types = "GPRS|EDGE|UMTS|HSDPA|HSUPA|HSPA|LTE|HSPA+|GSM|LTE_CA|NR"
        assertEquals("11001101001110000111", typesToMask(types))
        assertEquals("11000001000000000000", fastOnly(typesToMask(types)!!))
        assertEquals("11000001000000000000", typesToMask("LTE|LTE_CA|NR"))
        assertNull(typesToMask("LTE|Something new"))
        assertNull(typesToMask(""))
        assertNull(fastOnly(typesToMask("GSM|NR")!!))
        assertNull(fastOnly(typesToMask("GSM|LTE")!!))
    }

    @Test fun texts() {
        java.util.Locale.setDefault(java.util.Locale.US)
        assertEquals("0 KB/s", speedText(999)); assertEquals("1 KB/s", speedText(1_000)); assertEquals("1.0 MB/s", speedText(999_900))
        assertEquals("120 MB/s", speedText(120_000_000))
        assertEquals("6.4 GB", gbText(6_400_000_000)); assertEquals("212 GB", gbText(212 * GB)); assertEquals("1.02 TB", gbText(1_020 * GB))
        assertEquals("42.6 of 11 GB", ofText(42_600_000_000, 11.0)); assertEquals("0.0 of 1.5 GB", ofText(0, 1.5)); assertEquals("47.2/1000 GB", ofText(47_200_000_000, 1000.0, "/")); assertEquals("212 of 1000 GB", ofText(212 * GB, 1000.0))
        assertEquals("1 TB", planText(1000)); assertEquals("11 GB", planText(11.0)); assertEquals("1.5 GB", planText(1.5))
    }

    @Test fun pings() {
        val p = listOf(20, 30, null, 20).fold(Pings()) { a, b -> a + b }
        assertEquals(20, p.now); assertEquals(1, p.lost); assertEquals(20, p.typical); assertEquals(10, p.jitter)
        assertNull(Pings().typical); assertNull(Pings().jitter)
        assertEquals(20, (1..50).fold(Pings()) { a, b -> a + b }.last.size)
    }

    @Test fun sharesWhatIsLeft() {
        val now = midnight(start, port) + 1
        TimeZone.setDefault(port)
        assertEquals(100 * GB, perDay(Plan(start, 30, 1000), 0, now, midnight(start, port) + 10 * day))
        assertEquals(0, perDay(Plan(start, 30, 1000), 2000 * GB, now, now + day))
    }
}
