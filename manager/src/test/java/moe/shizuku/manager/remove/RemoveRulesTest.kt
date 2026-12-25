package moe.shizuku.manager.remove

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class RemoveRulesTest {
    private fun app(pkg: String, system: Boolean = true, updated: Boolean = false, neededBy: List<String> = emptyList(), installed: Boolean = true) =
        RemovableApp(pkg, pkg, system, installed, updated, Rating(Level.ADVANCED, neededBy, ""), null)

    @Test fun readsRatings() {
        val r = parseRatings(sequenceOf("a.b\tExpert\tc.d e.f\tOne\\ntwo", "x.y\tUnsafe\t\t", "bad line", "q.r\tWhatever\t\t"), { true })
        assertEquals(setOf("a.b", "x.y"), r.keys)
        assertEquals(Rating(Level.EXPERT, listOf("c.d", "e.f"), "One\ntwo"), r["a.b"])
        assertEquals(emptyList<String>(), r["x.y"]!!.neededBy)
    }

    @Test fun bundledListIsComplete() {
        val lines = File("src/main/assets/removal.tsv").readLines()
        val r = parseRatings(lines.asSequence(), { true })
        assertEquals(lines.size, r.size)
        assertTrue(r.size > 5000)
        assertEquals(Level.UNSAFE, r["com.android.systemui"]!!.level)
    }

    @Test fun phoneListsAreValid() {
        for (file in File("src/main/assets/phones").listFiles().orEmpty()) {
            val lines = file.readLines().filter { !it.startsWith("#") }
            val advice = parseAdvice(lines.asSequence())
            assertEquals(file.name, lines.size, advice.size)
            assertTrue(advice.values.all { it.why.isNotBlank() })
        }
    }

    @Test fun systemAppsAreOnlyRemovedForThisUser() {
        assertEquals(listOf(listOf("uninstall", "--user", "0", "a")), removeCommands(app("a"), "0", false, true, true))
        assertEquals(listOf(listOf("uninstall-system-updates", "a"), listOf("uninstall", "-k", "--user", "0", "a")), removeCommands(app("a", updated = true), "0", true, true, true))
        for (keep in listOf(true, false)) for (drop in listOf(true, false)) for (single in listOf(true, false))
            assertTrue(removeCommands(app("a", updated = true), "0", keep, drop, single).last().containsAll(listOf("--user", "0")))
    }

    @Test fun ownAppsNeverKeepLeftovers() = assertEquals(listOf(listOf("uninstall", "--user", "0", "a")), removeCommands(app("a", system = false), "0", true, true, true))

    @Test fun oldAndroidNeverDropsTheUpdatesOfEverything() {
        assertTrue(dropsUpdatesOneByOne("  uninstall-system-updates [<PACKAGE>]\n    Removes updates"))
        assertFalse(dropsUpdatesOneByOne("  uninstall-system-updates\n    Remove updates to all system applications"))
        for (keep in listOf(true, false)) assertTrue(removeCommands(app("a", updated = true), "0", keep, true, false).none { "uninstall-system-updates" in it })
        assertEquals(listOf("uninstall", "a"), removeCommands(app("a", updated = true), "0", false, true, false).first())
    }

    @Test fun warnsAboutAppsLeftBehind() {
        val a = app("a", neededBy = listOf("b", "c", "gone", "removed"))
        val b = app("b"); val c = app("c"); val removed = app("removed", installed = false)
        assertEquals(mapOf(a to listOf(c)), leftBehind(listOf(a, b), listOf(a, b, c, removed)))
        assertTrue(leftBehind(listOf(a, b, c), listOf(a, b, c)).isEmpty())
    }
}
