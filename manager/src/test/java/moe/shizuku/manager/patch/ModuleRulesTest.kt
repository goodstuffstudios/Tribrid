package moe.shizuku.manager.patch

import org.junit.Assert.*
import org.junit.Test

class ModuleRulesTest {
    @Test fun leavesOnlineGamesAlone() {
        assertTrue(isOnlineGame("com.supercell.clashofclans", emptySequence()))
        assertTrue(isOnlineGame("com.some.shooter", sequenceOf("classes.dex", "lib/arm64-v8a/libtersafe2.so")))
        assertTrue(isOnlineGame("com.some.shooter", sequenceOf("lib/arm64-v8a/libanogs.so")))
        assertFalse(isOnlineGame("com.some.offline", sequenceOf("lib/arm64-v8a/libil2cpp.so", "lib/arm64-v8a/libunity.so", "lib/arm64-v8a/libmain.so", "assets/libtersafe.txt")))
    }

    @Test fun scopes() {
        assertTrue(madeFor(emptyList(), "a.b"))
        assertTrue(madeFor(listOf("x.y", "a.b"), "a.b"))
        assertFalse(madeFor(listOf("x.y"), "a.b"))
    }

    @Test fun packageNamesAreSafeFileNames() {
        assertTrue(safePackage("com.example.module_2"))
        for (bad in listOf("", "module", "../../x.y", "a.b/c", "a..b", "a.b\u0000")) assertFalse(bad, safePackage(bad))
    }
}
