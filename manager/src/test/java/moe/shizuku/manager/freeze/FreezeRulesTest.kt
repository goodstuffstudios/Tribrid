package moe.shizuku.manager.freeze

import org.junit.Assert.*
import org.junit.Test

class FreezeRulesTest {
    @Test fun skipsFrozenFrontAndBusyApps() {
        val again = toRefreeze(setOf("a", "b", "c", "d"), setOf("a"), "b") { it == "c" }
        assertEquals(listOf("d"), again)
    }

    @Test fun worksWithoutKnowingWhatIsInFront() = assertEquals(listOf("a"), toRefreeze(setOf("a"), emptySet(), null) { false })

    @Test fun sortsWithFavouritesFirst() {
        val apps = listOf("c", "a", "b", "d").map { FreezeApp(it, it.uppercase(), true, true, false) }
        val opens = mapOf("a" to Opens(1, 50), "b" to Opens(9, 10))
        fun order(by: FreezeSort, front: Set<String> = emptySet()) = sortFrozen(apps, by, front, opens).joinToString("") { it.pkg }
        assertEquals("abcd", order(FreezeSort.NAME))
        assertEquals("abcd", order(FreezeSort.RECENT))
        assertEquals("bacd", order(FreezeSort.MOST))
        assertEquals("dbac", order(FreezeSort.MOST, setOf("d")))
    }

    @Test fun remembersOpens() {
        assertEquals(Opens(3, 99), Opens.of(Opens(3, 99).toString()))
        for (bad in listOf(null, "", "x,1", "1", "1,2,3")) assertEquals(Opens(0, 0), Opens.of(bad))
    }

    @Test fun readsForegroundServices() {
        assertTrue(hasForegroundService("  isForeground=true foregroundId=1"))
        assertFalse(hasForegroundService("  isForeground=false foregroundId=0"))
        assertFalse(hasForegroundService("(nothing)"))
    }
}
