package moe.shizuku.manager.boost

import org.junit.Assert.*
import org.junit.Test

class BoostRulesTest {
    // Shape taken from an Android 15 phone
    private val dump = """
        totalFrames = 134
        displayRefreshRate = 90 fps
        uid = 10111
        layerName = com.launcher/com.launcher.LauncherActivity${'$'}_15869#50783
        packageName =
        totalFrames = 905
        averageFPS = 47.361
        layerName = my.game/my.game.Main${'$'}_1#10
        totalFrames = 3
        averageFPS = 88.0
        layerName = SurfaceView[my.game/my.game.Main]@0(BLAST)#11
        totalFrames = 600
        averageFPS = 41.250
        layerName = my.game.other/x.Main#12
        totalFrames = 9000
        averageFPS = 60.0
    """.trimIndent()

    @Test fun picksTheGamesBusiestLayer() = assertEquals(Frames(41.25, 600), parseFrames(dump, "my.game"))

    @Test fun noLayerMeansNoResult() {
        assertNull(parseFrames(dump, "absent.game"))
        assertNull(parseFrames("", "my.game"))
    }

    @Test fun averagesByTimePlayedWithinTheSameSetup() {
        fun s(sec: Int, fps: Double, setup: String) = Session("g", 0, sec, fps, setup, false)
        assertEquals(listOf("Boost" to 45, "No boost" to 30),
            summarize(listOf(s(100, 30.0, "No boost"), s(300, 50.0, "Boost"), s(100, 30.0, "Boost"))))
    }
}
