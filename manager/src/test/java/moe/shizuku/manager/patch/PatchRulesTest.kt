package moe.shizuku.manager.patch

import org.junit.Assert.*
import org.junit.Test

class PatchRulesTest {
    @Test fun keepsTheInstallerSoUpdatesContinue() = assertTrue("-i com.android.vending" in installScript("/x", "com.android.vending"))

    @Test fun leavesOutAnInstallerThatIsNotAPackageName() {
        assertFalse("-i" in installScript("/x", "a; rm -rf /").substringBefore("for f"))
        assertFalse(" -i " in installScript("/x", null))
    }

    @Test fun quotesTheFolder() = assertTrue(installScript("/a'b c", null).startsWith("cd '/a'\\''b c' "))
}
