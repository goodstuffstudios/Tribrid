package moe.shizuku.manager.fit

import org.junit.Assert.*
import org.junit.Test

class FitRulesTest {
    private fun block(id: Int, mode: String, type: String, vararg tasks: String) =
        "RootTask id=$id bounds=[0,0][1080,2408] displayId=0 userId=0\n configuration={1.0 winConfig={ mBounds=Rect(0, 0 - 1080, 2408) mWindowingMode=$mode mActivityType=$type mAlwaysOnTop=undefined}}\n" + tasks.joinToString("") { "  $it\n" }
    private val list = block(263, "multi-window", "standard", "taskId=263: com.a/com.a.Main bounds=[0,0][1080,2273] userId=0 visible=true topActivity=ComponentInfo{com.a/com.a.Main}") + "\n" +
        block(1, "fullscreen", "home", "taskId=6: com.home/com.home.L bounds=[0,0][1080,2408] userId=0 visible=true topActivity=ComponentInfo{x}") +
        block(256, "fullscreen", "standard", "taskId=256: com.b/.Main bounds=[0,0][1080,2408] userId=0 visible=false") +
        block(3, "fullscreen", "standard", "taskId=4: com.c/.M bounds=[0,0][1080,1190] userId=0 visible=false", "taskId=5: com.d/.M bounds=[0,1210][1080,2408] userId=0 visible=false")
    private val target = listOf(0, 0, 1080, 2273)

    @Test fun readsTasks() {
        val t = parseTasks(list)
        assertEquals(listOf(263, 6, 256, 4, 5), t.map { it.id })
        assertEquals(TaskLine(263, "com.a", target, true, "multi-window", true, false), t[0])
        assertTrue(parseTasks("nonsense").isEmpty())
    }

    @Test fun onlyTouchesOrdinaryFullScreenApps() {
        val t = parseTasks(list)
        assertEquals(listOf(Can.UNDO, Can.NO, Can.FIT, Can.NO, Can.NO), t.map { canDo(it, target) })
        assertEquals(Can.NO, canDo(null, target))
        assertEquals("another window in the same mode", Can.NO, canDo(t[0].copy(bounds = listOf(0, 0, 1080, 1200)), target))
        assertEquals(Can.NO, canDo(t[0].copy(mode = "freeform"), target))
    }
}
