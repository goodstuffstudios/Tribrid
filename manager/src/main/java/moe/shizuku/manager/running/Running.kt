package moe.shizuku.manager.running

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.provider.Settings
import android.provider.Telephony
import android.text.format.Formatter
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.devhide.DevHide
import moe.shizuku.manager.freeze.Freezer
import moe.shizuku.manager.sd.Platform
import moe.shizuku.manager.utils.ShizukuStateMachine

/** [needed] = closing it would take something basic away, such as the keyboard. */
data class RunningApp(val pkg: String, val label: String, val use: Use, val kb: Long, val processes: Int, val needed: Boolean, val opens: Boolean)
data class Memory(val total: Long, val available: Long)

/** Shows what is running and closes it. Closed apps keep their alarms, scheduled work and messages. */
@SuppressLint("StaticFieldLeak") // application context
object Running {
    private lateinit var c: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs get() = ShizukuSettings.getPreferences()

    /** Never closed together with others. */
    @Volatile var kept: Set<String> = emptySet()
        private set
    /** Apps that get the phone to themselves when they are opened. */
    @Volatile var alone: Set<String> = emptySet()
        private set
    private var current: String? = null
    private var sweeping: Job? = null

    /** Also close apps that are playing, downloading or connected. */
    var strict: Boolean
        get() = prefs.getBoolean("running_strict", false)
        set(v) = prefs.edit().putBoolean("running_strict", v).apply()

    fun init(context: Context) {
        c = context
        kept = prefs.getStringSet("running_kept", emptySet()).orEmpty().toSet()
        alone = prefs.getStringSet("running_alone", emptySet()).orEmpty().toSet()
    }

    fun keep(pkg: String, on: Boolean) {
        kept = if (on) kept + pkg else kept - pkg
        prefs.edit().putStringSet("running_kept", kept).apply()
    }

    fun setAlone(pkg: String, on: Boolean) {
        alone = if (on) alone + pkg else alone - pkg
        prefs.edit().putStringSet("running_alone", alone).apply()
        if (on) DevHide.keepWatching()
    }

    fun memory(): Memory = ActivityManager.MemoryInfo().let {
        c.getSystemService(ActivityManager::class.java).getMemoryInfo(it)
        Memory(it.totalMem, it.availMem)
    }

    private fun needed(): Set<String> = Freezer.needed() + buildSet {
        Telephony.Sms.getDefaultSmsPackage(c)?.let(::add)
        for (key in listOf(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "enabled_notification_listeners")) {
            Settings.Secure.getString(c.contentResolver, key).orEmpty().split(':').mapNotNull { ComponentName.unflattenFromString(it) }.forEach { add(it.packageName) }
        }
        WallpaperManager.getInstance(c).wallpaperInfo?.let { add(it.packageName) }
    }

    /** The short form lists the same processes. It takes an old phone under one second instead of seven. */
    private val MEMORY = if (Build.VERSION.SDK_INT < 30) arrayOf("dumpsys", "-t", "20", "meminfo", "--oom", "-c") else arrayOf("dumpsys", "-t", "20", "meminfo", "-c")

    /** Largest first. Throws if the service isn't running. */
    suspend fun list(): List<RunningApp> = withContext(Dispatchers.IO) {
        val (memory, services, ps) = coroutineScope {
            listOf(MEMORY, arrayOf("dumpsys", "activity", "services"), arrayOf("ps", "-A", "-o", "PID,UID"))
                .map { async { Platform.shell(*it).second } }.awaitAll()
        }
        val uids = parseUids(ps)
        val working = parseWorking(services)
        val front = DevHide.foreground()
        val needed = needed()
        val pm = c.packageManager
        val known = pm.getInstalledApplications(0).associateBy { it.packageName }
        val opens = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).mapTo(HashSet()) { it.activityInfo.packageName }
        parseMemory(memory).groupBy { p ->
            // Most processes are named after their app; a few are shared by apps with the same identity
            p.name.substringBefore(':').takeIf { it in known } ?: uids[p.pid]?.let { pm.getPackagesForUid(it)?.firstOrNull() } ?: p.name
        }.map { (pkg, procs) ->
            val info = known[pkg]
            RunningApp(pkg, info?.loadLabel(pm)?.toString() ?: pkg,
                useOf(procs.map { it.state }, pkg == front, pkg in working).let {
                    // Preinstalled helpers without a screen come back at once, so they aren't worth closing
                    if (it != Use.SCREEN && (info == null || info.flags and ApplicationInfo.FLAG_SYSTEM != 0 && pkg !in opens)) Use.ANDROID else it
                },
                procs.sumOf { it.kb }, procs.size, info == null || pkg in needed, pkg in opens)
        }.sortedByDescending { it.kb }
    }

    fun closable(all: List<RunningApp>, except: String? = null) = all.filter {
        !it.needed && it.pkg !in kept && it.pkg != except && it.use != Use.SCREEN && it.use != Use.ANDROID && (strict || it.use != Use.WORKING)
    }

    suspend fun close(pkgs: Collection<String>) = withContext(Dispatchers.IO) {
        for (pkg in pkgs) {
            // Added in Android 13. Older versions can only drop idle apps without also cancelling their alarms
            if (Build.VERSION.SDK_INT < 33) { Platform.shell("am", "kill", pkg); continue }
            val (code, out) = Platform.shell("am", "stop-app", "--user", "current", pkg)
            if (code != 0 || "Unknown command" in out) Platform.shell("am", "kill", pkg)
        }
    }

    /** Closes [pkgs] and says what it brought. */
    suspend fun closeAndMeasure(pkgs: Collection<String>): String {
        val before = memory().available
        close(pkgs)
        delay(1_500)
        val gained = memory().available - before
        val what = if (pkgs.size == 1) "Closed 1 app" else "Closed ${pkgs.size} apps"
        return if (gained > 10_000_000) "$what, ${Formatter.formatShortFileSize(c, gained)} more memory available" else what
    }

    /** Closes what the button in Running apps would, and says what it brought. */
    suspend fun free(): String {
        if (!ShizukuStateMachine.isRunning()) return "The Tribrid service isn't running"
        val apps = closable(runCatching { list() }.getOrElse { return "Couldn't see what is running" })
        return if (apps.isEmpty()) "No background apps to close" else closeAndMeasure(apps.map { it.pkg })
    }

    /** A permission question or other pop-up on top of the app doesn't count. */
    private fun hasLeft(pkg: String): Boolean {
        val now = current ?: return false
        if (now == pkg) return false
        val home = c.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
        // getLaunchIntentForPackage also counts apps that only have an information page, like the one asking for permissions
        val icon = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(now)
        return now == home || c.packageManager.queryIntentActivities(icon, 0).isNotEmpty()
    }

    /** Called for every app that comes to the front. Must return quickly. */
    fun onFront(pkg: String) {
        if (pkg == current) return
        current = pkg
        if (pkg !in alone) return
        sweeping?.cancel()
        sweeping = scope.launch {
            if (!ShizukuStateMachine.isRunning()) return@launch
            // Some apps start others as they close, so look a second time
            for (wait in listOf(0L, 15_000L)) {
                delay(wait)
                if (hasLeft(pkg)) { Log.i("Running", "$pkg was left for $current"); return@launch }
                val others = closable(runCatching { list() }.getOrDefault(emptyList()), pkg)
                runCatching { close(others.map { it.pkg }) }
                Log.i("Running", "closed ${others.size} apps for $pkg")
            }
        }
    }
}
