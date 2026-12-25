package moe.shizuku.manager.cache

import org.junit.Assert.*
import org.junit.Test

class CacheRulesTest {
    private val h = 3_600_000L
    private val now = 1_000_000 * h
    private fun due(plan: CachePlan, agoHours: Long?, free: Long = 50_000_000_000, freed: Long = 100_000_000, screen: Boolean = false) =
        dueReason(plan, now, agoHours?.let { now - it * h } ?: 0, freed, free, screen)

    @Test fun offNeverRuns() = assertNull(due(CachePlan(), null, free = 0))

    @Test fun scheduleRunsOnlyWhenDue() {
        assertNull(due(CachePlan(24), 23))
        assertEquals(Reason.SCHEDULE, due(CachePlan(24), 24))
        assertEquals(Reason.SCHEDULE, due(CachePlan(24), null))
    }

    @Test fun scheduleWaitsForScreenOffButNotForever() {
        assertNull(due(CachePlan(24), 24, screen = true))
        assertNull(due(CachePlan(24), null, screen = true))
        assertEquals(Reason.SCHEDULE, due(CachePlan(24), 30, screen = true))
    }

    @Test fun lowSpaceRunsWithScreenOnButNotRepeatedly() {
        val p = CachePlan(lowSpaceGb = 2)
        assertEquals(Reason.LOW_SPACE, due(p, 1, free = 1_000_000_000, screen = true))
        assertNull(due(p, 0, free = 1_000_000_000))
        assertNull(due(p, 5, free = 1_000_000_000, freed = 1_000_000))
        assertEquals(Reason.LOW_SPACE, due(p, 6, free = 1_000_000_000, freed = 1_000_000))
        assertNull(due(p, 100, free = 2_000_000_000))
    }

    @Test fun clockSetBackDoesNotBlock() = assertEquals(Reason.SCHEDULE, due(CachePlan(24), -500))
}
