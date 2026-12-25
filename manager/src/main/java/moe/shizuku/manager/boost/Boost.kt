package moe.shizuku.manager.boost

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.devhide.DevHide
import moe.shizuku.manager.sd.Platform
import moe.shizuku.manager.utils.ShizukuStateMachine
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku

/** What to do while a game is open. Sharpness is per game and kept by the system itself. */
data class BoostOptions(val refresh: Boolean, val memory: Boolean, val saver: Boolean, val quiet: Boolean, val measureOnly: Boolean)

/**
 * Applies a few settings with a known effect while a chosen game is in front, undoes them afterwards,
 * and measures the frame rate. Left out on purpose: overriding thermal limits, forced MSAA, DNS changes.
 */
@SuppressLint("StaticFieldLeak") // application context
object Boost {
    private const val TAG = "Boost"
    private const val LEAVE_DELAY = 10_000L
    private const val MIN_SECONDS = 60

    private lateinit var c: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var leaving: Job? = null
    private var startedAt = 0L
    private var setup = ""
    private var hot = false

    val active = MutableStateFlow<String?>(null)
    val sessions = MutableStateFlow<List<Session>>(emptyList())

    private val prefs get() = ShizukuSettings.getPreferences()

    @Volatile var games: Set<String> = emptySet()
        private set

    var options: BoostOptions
        get() = prefs.run {
            BoostOptions(getBoolean("boost_refresh", true), getBoolean("boost_memory", true), getBoolean("boost_saver", true),
                getBoolean("boost_quiet", false), getBoolean("boost_measure_only", false))
        }
        set(o) = prefs.edit().putBoolean("boost_refresh", o.refresh).putBoolean("boost_memory", o.memory)
            .putBoolean("boost_saver", o.saver).putBoolean("boost_quiet", o.quiet).putBoolean("boost_measure_only", o.measureOnly).apply()

    fun maxHz() = c.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        .supportedModes.maxOf { it.refreshRate }.roundToInt()

    fun init(context: Context) {
        c = context
        games = prefs.getStringSet("boost_games", emptySet()).orEmpty().toSet()
        sessions.value = runCatching {
            val a = JSONArray(prefs.getString("boost_sessions", "[]"))
            List(a.length()) { a.getJSONObject(it).run {
                Session(getString("p"), getLong("t"), getInt("s"), getDouble("f"), getString("u"), getBoolean("h"))
            } }
        }.getOrDefault(emptyList())
        if (Build.VERSION.SDK_INT >= 29) c.getSystemService(PowerManager::class.java).addThermalStatusListener(::onHeat)
        ShizukuStateMachine.addListener { if (it == ShizukuStateMachine.State.RUNNING) scope.launch { resume() } }
    }

    /** The service came (back) up: carry on with a game that is open, or clean up after one that isn't. */
    private suspend fun resume() {
        if (games.isEmpty() && !prefs.contains("boost_saved")) return
        val now = DevHide.foreground()
        if (now != null && now in games) begin(now)
        else if (active.value == null) lock.withLock { restore() }
    }

    fun setGame(pkg: String, on: Boolean) {
        games = if (on) games + pkg else games - pkg
        prefs.edit().putStringSet("boost_games", games).apply()
        if (on) DevHide.keepWatching()
    }

    /** Called for every app that comes to the front. Must return quickly. */
    fun onFront(pkg: String) {
        if (pkg in games) scope.launch { begin(pkg) }
        else if (active.value != null) leaveSoon()
    }

    fun onScreenOff() {
        if (active.value != null) leaveSoon()
    }

    @Synchronized
    private fun leaveSoon() {
        if (leaving?.isActive == true) return
        leaving = scope.launch {
            // Answering a message shouldn't end the session
            delay(LEAVE_DELAY)
            lock.withLock { end() }
        }
    }

    private suspend fun begin(pkg: String) {
        synchronized(this) { leaving?.cancel(); leaving = null }
        lock.withLock {
            if (active.value == pkg) return
            if (active.value != null) end()
            if (DevHide.usbHidden || !Shizuku.pingBinder()) return
            val o = options
            active.value = pkg
            // The phone may be hot already, and only changes are reported
            easing = Build.VERSION.SDK_INT >= 29 &&
                c.getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
            hot = easing
            startedAt = SystemClock.elapsedRealtime()
            val scale = scaleOf(pkg)
            setup = listOfNotNull(if (scale < 100) "$scale% sharpness" else null, if (o.measureOnly) "no boost" else "boost")
                .joinToString(", ").replaceFirstChar { it.uppercase() }
            runCatching {
                if (!o.measureOnly) {
                    if (o.refresh && maxHz() > 60) refresh(if (easing) 60 else maxHz())
                    if (o.saver && get("global", "low_power") == "1") { remember("saver", "1"); Platform.shell("cmd", "power", "set-mode", "0") }
                    if (o.quiet && get("global", "zen_mode") == "0") { remember("quiet", "0"); quiet(true) }
                    // Only cached apps: music, calls and anything visible are left alone
                    if (o.memory) Platform.shell("am", "kill-all")
                }
                Platform.shell("dumpsys", "SurfaceFlinger", "--timestats", "-clear", "-enable")
            }.onFailure { Log.w(TAG, "Boost incomplete", it) }
            Log.i(TAG, "started for $pkg ($setup)")
        }
    }

    /** Call with [lock] held. */
    private fun end() {
        val pkg = active.value ?: return
        active.value = null
        val seconds = ((SystemClock.elapsedRealtime() - startedAt - LEAVE_DELAY) / 1000).toInt()
        runCatching {
            val dump = Platform.shell("dumpsys", "SurfaceFlinger", "--timestats", "-dump").second
            Platform.shell("dumpsys", "SurfaceFlinger", "--timestats", "-disable", "-clear")
            val frames = parseFrames(dump, pkg)
            Log.i(TAG, "ended for $pkg after ${seconds}s, $frames")
            if (frames != null && seconds >= MIN_SECONDS) record(Session(pkg, System.currentTimeMillis(), seconds, frames.fps, setup, hot))
        }
        restore()
    }

    private fun record(s: Session) {
        sessions.value = (listOf(s) + sessions.value).take(200)
        val a = JSONArray()
        sessions.value.forEach {
            a.put(JSONObject().put("p", it.pkg).put("t", it.time).put("s", it.seconds).put("f", it.fps).put("u", it.setup).put("h", it.hot))
        }
        prefs.edit().putString("boost_sessions", a.toString()).apply()
    }

    fun forgetSessions(pkg: String) {
        sessions.value = sessions.value.filter { it.pkg != pkg }
        prefs.edit().remove("boost_sessions").apply()
        sessions.value.firstOrNull()?.let { sessions.value = sessions.value.drop(1); record(it) }
    }

    // Originals are written to disk before anything changes, so a crash or reboot can't make a boost permanent

    private fun saved() = JSONObject(prefs.getString("boost_saved", "{}")!!)

    private fun remember(key: String, original: String) {
        val s = saved()
        if (!s.has(key)) prefs.edit().putString("boost_saved", s.put(key, original).toString()).commit()
    }

    private fun get(ns: String, key: String) = Platform.shell("settings", "get", ns, key).second.trim()

    private fun quiet(on: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) { Platform.shell("cmd", "notification", "set_dnd", if (on) "priority" else "off"); return }
        // Older versions have no command for it, but one that lets this app do it
        Platform.shell("cmd", "notification", "allow_dnd", c.packageName)
        c.getSystemService(NotificationManager::class.java)
            .setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
    }

    private fun refresh(hz: Int) {
        for (key in listOf("min_refresh_rate", "peak_refresh_rate")) {
            remember(key, get("system", key))
            Platform.shell("settings", "put", "system", key, hz.toString())
        }
    }

    /** Call with [lock] held. Keeps what it couldn't undo for the next time the service is up. */
    private fun restore() {
        if (!prefs.contains("boost_saved")) return
        runCatching {
            val s = saved()
            for (key in s.keys()) {
                val old = s.getString(key)
                when (key) {
                    "saver" -> Platform.shell("cmd", "power", "set-mode", old)
                    "quiet" -> quiet(false)
                    else -> if (old == "null") Platform.shell("settings", "delete", "system", key)
                    else Platform.shell("settings", "put", "system", key, old)
                }
            }
            prefs.edit().remove("boost_saved").commit()
            Log.i(TAG, "restored")
        }.onFailure { Log.w(TAG, "Can't restore yet", it) }
    }

    /** A hot phone slows itself down anyway. A steady 60 beats a stuttering 90. */
    private fun onHeat(status: Int) {
        if (active.value == null || options.measureOnly || !options.refresh || maxHz() <= 60) return
        val now = when {
            status >= PowerManager.THERMAL_STATUS_SEVERE -> true
            status <= PowerManager.THERMAL_STATUS_LIGHT -> false
            else -> return
        }
        scope.launch {
            lock.withLock {
                if (active.value == null || easing == now) return@withLock
                easing = now
                if (now) hot = true
                runCatching { refresh(if (now) 60 else maxHz()) }
                Log.i(TAG, if (now) "phone is hot, easing off" else "cooled down")
            }
        }
    }

    private var easing = false

    // Render resolution

    fun scaleOf(pkg: String) = prefs.getInt("boost_scale_$pkg", 100)

    /** Android only offers this for apps it knows as games. */
    fun canScale(pkg: String) = Build.VERSION.SDK_INT >= 33 &&
        runCatching { "custom" in Platform.shell("cmd", "game", "list-modes", pkg).second.substringAfter("available") }.getOrDefault(false)

    /** Takes effect the next time the game starts. Returns whether the system accepted it. */
    fun setScale(pkg: String, percent: Int): Boolean = runCatching {
        if (percent >= 100) {
            Platform.shell("cmd", "game", "mode", "standard", pkg)
            Platform.shell("cmd", "game", "reset", pkg)
        } else {
            // The mode has to come first, or some phones keep the old ratio
            val ratio = (percent / 100.0).toString()
            Platform.shell("cmd", "game", "mode", "custom", pkg)
            Platform.shell("cmd", "game", "set", "--downscale", ratio, pkg)
            if ("Scaling:$ratio" !in Platform.shell("cmd", "game", "list-configs", pkg).second) return false
        }
        prefs.edit().putInt("boost_scale_$pkg", percent).apply()
        true
    }.getOrDefault(false)
}
