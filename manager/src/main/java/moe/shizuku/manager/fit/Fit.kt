package moe.shizuku.manager.fit

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
import androidx.annotation.RequiresApi
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.devhide.DevHide
import moe.shizuku.manager.sd.Platform
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

/**
 * Since Android 15 newer apps draw behind the back, home and recents buttons, and some forget to leave room for them.
 * This turns such an app into a window that covers everything but the buttons. It lasts until the app is closed.
 */
@SuppressLint("StaticFieldLeak") // application context
object Fit {
    private const val TAG = "Fit"
    private const val FULLSCREEN = 1
    private const val MULTI_WINDOW = 6
    private lateinit var c: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    /** Tasks made smaller here, to follow when the phone is turned. */
    private val fitted: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    /** Tasks the user put back to full height, so "always" leaves them alone. */
    private val released: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    private val prefs get() = ShizukuSettings.getPreferences()

    val supported = Build.VERSION.SDK_INT >= 31

    @Volatile var always: Set<String> = emptySet()
        private set

    fun init(context: Context) {
        c = context
        if (!supported) return
        always = prefs.getStringSet("fit_always", emptySet()).orEmpty().toSet()
        context.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(config: Configuration) { if (fitted.isNotEmpty()) scope.launch { delay(400); follow() } }
            @Deprecated("Deprecated in Java") override fun onLowMemory() {}
        })
    }

    fun setAlways(pkg: String, on: Boolean) {
        always = if (on) always + pkg else always - pkg
        prefs.edit().putStringSet("fit_always", always).apply()
        if (on) DevHide.keepWatching()
    }

    /** The screen without the buttons, or null if there are none. */
    @RequiresApi(31)
    private fun target(): List<Int>? {
        val display = c.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val m = c.createWindowContext(display, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null).getSystemService(WindowManager::class.java).maximumWindowMetrics
        val bars = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())
        if (bars.left + bars.right + bars.bottom == 0) return null
        return m.bounds.run { listOf(left + bars.left, top, right - bars.right, bottom - bars.bottom) }
    }

    private fun tasks() = parseTasks(Platform.shell("am", "stack", "list").second)

    /** Brings a running task to the front in another mode, without restarting it. */
    private fun setMode(task: Int, mode: Int) {
        val options = ActivityOptions.makeBasic()
        ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType).invoke(options, mode)
        val binder = ShizukuBinderWrapper(SystemServiceHelper.getSystemService("activity_task"))
        val manager = Class.forName("android.app.IActivityTaskManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        Class.forName("android.app.IActivityTaskManager").getMethod("startActivityFromRecents", Int::class.javaPrimitiveType, Bundle::class.java)
            .invoke(manager, task, options.toBundle())
    }

    private fun resize(task: Int, to: List<Int>) { Platform.shell("am", "task", "resize", "$task", *to.map { "$it" }.toTypedArray()) }

    private suspend fun fit(t: TaskLine, to: List<Int>): Boolean {
        setMode(t.id, MULTI_WINDOW)
        // Big apps need a moment to change, and may end up at another size first
        var ok = false
        for (i in 1..8) {
            val now = tasks().firstOrNull { it.id == t.id } ?: break
            ok = canDo(now, to) == Can.UNDO
            if (ok) break
            resize(t.id, to)
            delay(250)
        }
        Log.i(TAG, "${t.pkg} above the buttons: $ok")
        if (ok) { fitted += t.id; released -= t.id } else setMode(t.id, FULLSCREEN)
        return ok
    }

    private fun top(all: List<TaskLine>) = all.firstOrNull { it.visible }

    /** Whether the app on screen was made smaller. Null = nothing can be done with it. */
    fun state(): Boolean? = runCatching {
        if (!supported || !ShizukuStateMachine.isRunning()) return null
        when (canDo(top(tasks()), target() ?: return null)) { Can.FIT -> false; Can.UNDO -> true; Can.NO -> null }
    }.getOrNull()

    /** Switches the app on screen. Returns what went wrong, if anything. */
    suspend fun toggle(): String? = lock.withLock {
        if (!supported) return "This needs Android 12 or newer"
        if (!ShizukuStateMachine.isRunning()) return "Start the Tribrid service first"
        runCatching {
            val to = target() ?: return "There are no buttons at the bottom to stay clear of"
            val t = top(tasks())
            when (canDo(t, to)) {
                Can.FIT -> if (fit(t!!, to)) null else "This app doesn't allow it"
                Can.UNDO -> { setMode(t!!.id, FULLSCREEN); fitted -= t.id; released += t.id; Log.i(TAG, "${t.pkg} full height"); null }
                Can.NO -> "Open an app first. It doesn't work in split screen or pop-up view"
            }
        }.getOrElse { Log.w(TAG, "toggle", it); "That didn't work" }
    }

    /** Opens an app and makes it smaller as soon as it shows. */
    suspend fun open(pkg: String): String? {
        val intent = c.packageManager.getLaunchIntentForPackage(pkg) ?: return "This app has no screen to open"
        if (!ShizukuStateMachine.isRunning()) return "Start the Tribrid service first"
        c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return if (fitWhenShown(pkg)) null else "This app doesn't allow it"
    }

    private suspend fun fitWhenShown(pkg: String, unlessReleased: Boolean = false): Boolean = lock.withLock {
        runCatching {
            if (!supported) return false
            val to = target() ?: return false
            repeat(12) {
                val t = top(tasks())
                if (t?.pkg == pkg) {
                    if (unlessReleased && t.id in released) return true
                    return when (canDo(t, to)) { Can.FIT -> fit(t, to); Can.UNDO -> true; Can.NO -> false }
                }
                delay(400)
            }
            false
        }.getOrElse { Log.w(TAG, "open", it); false }
    }

    /** Called for every app that comes to the front. Must return quickly. */
    fun onFront(pkg: String) {
        if (supported && pkg in always && ShizukuStateMachine.isRunning()) scope.launch { fitWhenShown(pkg, true) }
    }

    /** The phone was turned, or the buttons changed. */
    private suspend fun follow() = lock.withLock {
        runCatching {
            if (!supported || !ShizukuStateMachine.isRunning()) return@runCatching
            val to = target()
            val now = tasks().associateBy { it.id }
            for (id in fitted.toList()) {
                val t = now[id]
                if (t == null || t.mode != "multi-window") fitted -= id
                else if (to != null && t.bounds != to) resize(id, to)
            }
            released.retainAll(now.keys)
        }.onFailure { Log.w(TAG, "follow", it) }
    }
}
