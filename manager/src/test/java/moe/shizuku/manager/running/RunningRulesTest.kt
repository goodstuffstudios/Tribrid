package moe.shizuku.manager.running

import org.junit.Assert.*
import org.junit.Test

class RunningRulesTest {
    @Test fun countsEachProcessOnceByItsFairShare() {
        val all = parseMemory("proc,native,init,1,3884,N/A,e\nproc,cached,com.a,10,900,N/A,e\nproc,vis,com.b:x,11,50,N/A,a\nram,1,2,3\nproc,cached,com.a,10,400,N/A,e\n")
        assertEquals(listOf(Proc(10, "com.a", "cached", 400), Proc(11, "com.b:x", "vis", 50)), all)
    }

    @Test fun ignoresTheHeadingOfPs() = assertEquals(mapOf(12 to 10100), parseUids("  PID   UID\n   12 10100\n"))

    @Test fun findsOnlyServicesInTheForeground() {
        val dump = """
            * ServiceRecord{1a2 u0 com.music/.Player c:com.music}
              isForeground=true foregroundId=7
            * ServiceRecord{1a3 u0 com.quiet/.Sync c:com.quiet}
              isForeground=false foregroundId=0
        """.trimIndent()
        assertEquals(setOf("com.music"), parseWorking(dump))
    }

    @Test fun oneBusyProcessMakesTheAppBusy() {
        assertEquals(Use.IDLE, useOf(listOf("cached", "prev"), false, false))
        assertEquals(Use.READY, useOf(listOf("cached", "vis"), false, false))
        assertEquals(Use.WORKING, useOf(listOf("cached"), false, true))
        assertEquals(Use.ANDROID, useOf(listOf("persvc"), false, false))
        assertEquals(Use.SCREEN, useOf(listOf("fore"), true, true))
    }
}
