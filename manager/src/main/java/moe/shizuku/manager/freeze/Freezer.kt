package moe.shizuku.manager.freeze

import android.annotation.SuppressLint
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.devhide.DevHide
import moe.shizuku.manager.sd.Platform
import moe.shizuku.manager.service.KeepAlive
import moe.shizuku.manager.utils.ShizukuStateMachine

/** [asleep] = switched off by the phone itself because it wasn't used, see [Freezer.isAsleep]. Never true together with [frozen]. */
data class FreezeApp(val pkg: String, val label: String, val frozen: Boolean, val opens: Boolean, val preinstalled: Boolean, val asleep: Boolean = false)

/**
 * Freezing is Android's own "disabled" state, set for this user. It doesn't care where the program files
 * are, so apps on an SD card work too, and apps frozen by other tools show up here as well.
 */
@SuppressLint("StaticFieldLeak") // application context
object Freezer {
    private lateinit var c: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs get() = ShizukuSettings.getPreferences()
    private val user = (Process.myUid() / 100_000).toString()

    /** Apps the user keeps frozen, including ones that are awake right now. */
    @Volatile var listed: Set<String> = emptySet()
        private set

    var auto: Boolean
        get() = prefs.getBoolean("freeze_auto", true)
        set(v) = prefs.edit().putBoolean("freeze_auto", v).apply()

    var sort: FreezeSort
        get() = FreezeSort.entries.firstOrNull { it.name == prefs.getString("freeze_sort", null) } ?: FreezeSort.NAME
        set(v) = prefs.edit().putString("freeze_sort", v.name).apply()

    /** Apps the user wants first in the list. */
    var front: Set<String>
        get() = prefs.getStringSet("freeze_front", emptySet()).orEmpty().toSet()
        set(v) = prefs.edit().putStringSet("freeze_front", v).apply()

    private val openPrefs get() = c.getSharedPreferences("frozen_opens", Context.MODE_PRIVATE)
    fun opens(): Map<String, Opens> = openPrefs.all.mapValues { Opens.of(it.value as? String) }
    private fun countOpen(pkg: String) =
        openPrefs.edit().putString(pkg, Opens(Opens.of(openPrefs.getString(pkg, null)).times + 1, System.currentTimeMillis()).toString()).apply()

    fun init(context: Context) {
        c = context
        listed = prefs.getStringSet("freeze_apps", emptySet()).orEmpty().toSet()
    }

    private fun list(pkgs: Collection<String>, on: Boolean) {
        listed = if (on) listed + pkgs else listed - pkgs.toSet()
        prefs.edit().putStringSet("freeze_apps", listed).apply()
        if (on) DevHide.keepWatching() // the screen going off is only noticed while this process lives
    }

    private fun isFrozen(i: ApplicationInfo) = !i.enabled && !isAsleep(i)

    /**
     * Samsung phones mark unused apps "disabled until used". Android doesn't let the shell change that state,
     * in either direction, but starting the app ends it.
     */
    private fun isAsleep(i: ApplicationInfo) = !i.enabled && runCatching {
        c.packageManager.getApplicationEnabledSetting(i.packageName) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
    }.getOrDefault(false)

    fun isAsleep(pkg: String) = runCatching { isAsleep(c.packageManager.getApplicationInfo(pkg, 0)) }.getOrDefault(false)

    /** Closing an app before its process is up does nothing, so wait for that, then make sure it is gone. $0 = user, $1 = app */
    private val CLOSE = "for i in 1 2 3 4 5 6 7 8 9 10; do pidof \"${"$"}1\" >/dev/null && break; sleep 0.3; done; " +
        "n=0; for i in 1 2 3 4 5 6 7 8 9 10 11 12; do if pidof \"${"$"}1\" >/dev/null; then n=0; am stop-app --user \"${"$"}0\" \"${"$"}1\"; else n=${"$"}((n+1)); [ ${"$"}n -ge 3 ] && break; fi; sleep 0.3; done"

    /** Starts a sleeping app to wake it, and closes it again unless it is to stay [open]. */
    private suspend fun rouse(pkg: String, open: Boolean): Boolean {
        val icon = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
        val screen = c.packageManager.queryIntentActivities(icon, PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS)
            .firstOrNull()?.activityInfo ?: return false
        runCatching { Platform.shell("am", "start", "--user", user, "-n", ComponentName(pkg, screen.name).flattenToString()) }
        for (i in 1..50) { if (!isAsleep(pkg)) break; delay(100) }
        if (!open) runCatching { Platform.shell("sh", "-c", CLOSE, user, pkg) }
        return !isAsleep(pkg)
    }

    fun isFrozen(pkg: String) = runCatching { isFrozen(c.packageManager.getApplicationInfo(pkg, 0)) }.getOrDefault(false)

    /** Every app that could be frozen, or already is. [keptOnly] = just the frozen and listed ones, which is much quicker. */
    fun apps(keptOnly: Boolean = false): List<FreezeApp> {
        val pm = c.packageManager
        val opens = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS)
            .mapTo(HashSet()) { it.activityInfo.packageName }
        val needed = if (keptOnly) emptySet() else needed()
        val kept = listed
        return pm.getInstalledApplications(0).mapNotNull { i ->
            val own = i.flags and ApplicationInfo.FLAG_SYSTEM == 0
            val frozen = isFrozen(i)
            if (keptOnly && (i.packageName !in opens || !frozen && i.packageName !in kept)) null
            else if (i.packageName !in opens && !(own && frozen)) null
            else if (!frozen && i.packageName in needed) null
            else FreezeApp(i.packageName, i.loadLabel(pm).toString(), frozen, i.packageName in opens, !own, isAsleep(i))
        }.sortedBy { it.label.lowercase() }.also { list -> remember(list.filter { it.opens && (it.frozen || it.pkg in kept) }) }
    }

    private val namePrefs get() = c.getSharedPreferences("frozen_names", Context.MODE_PRIVATE)
    private fun remember(apps: List<FreezeApp>) = namePrefs.edit().clear().also { e -> apps.forEach { e.putString(it.pkg, it.label) } }.apply()

    /**
     * The same as apps(keptOnly = true), but from the names seen last time, because reading names out of apps takes seconds.
     * Misses apps another tool froze since.
     */
    fun remembered(): List<FreezeApp> = namePrefs.all.mapNotNull { (pkg, label) ->
        val i = runCatching { c.packageManager.getApplicationInfo(pkg, 0) }.getOrNull() ?: return@mapNotNull null
        if (isFrozen(i) || pkg in listed) FreezeApp(pkg, label as String, isFrozen(i), true, i.flags and ApplicationInfo.FLAG_SYSTEM != 0, isAsleep(i)) else null
    }

    /** Freezing one of these could leave the phone without a home screen, keyboard, phone calls or this app. */
    internal fun needed(): Set<String> = buildSet {
        val pm = c.packageManager
        add(c.packageName)
        addAll(listOf("com.android.settings", "com.android.systemui", "com.android.vending", "com.google.android.gms"))
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.let { add(it.activityInfo.packageName) }
        Settings.Secure.getString(c.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.let { ComponentName.unflattenFromString(it) }?.let { add(it.packageName) }
        for (action in listOf(Intent.ACTION_DIAL, Settings.ACTION_SETTINGS)) pm.resolveActivity(Intent(action), 0)?.let { add(it.activityInfo.packageName) }
        c.getSystemService(DevicePolicyManager::class.java).activeAdmins?.forEach { add(it.packageName) }
        // Core parts of Android share the lowest identities
        pm.getInstalledApplications(0).filter { it.uid % 100_000 < 10_000 }.forEach { add(it.packageName) }
    }

    /** Returns the names that wouldn't freeze. */
    suspend fun freeze(pkgs: Collection<String>): List<String> = withContext(Dispatchers.IO) {
        pkgs.filter { pkg ->
            if (isAsleep(pkg)) rouse(pkg, false)
            runCatching { Platform.shell("pm", "disable-user", "--user", user, pkg) }
            !isFrozen(pkg)
        }.also { failed -> list(pkgs - failed.toSet(), true) }
    }

    /** Wakes an app. With [forGood] it also leaves the list. [open] = it is about to be opened. */
    suspend fun thaw(pkg: String, forGood: Boolean, open: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        if (isAsleep(pkg) && !rouse(pkg, open)) return@withContext false
        for (how in listOf("default-state", "enable")) {
            if (isFrozen(pkg)) runCatching { Platform.shell("pm", how, "--user", user, pkg) }
        }
        (!isFrozen(pkg)).also { ok -> if (ok) list(listOf(pkg), !forGood) }
    }

    /** Wakes an app and gives what opens it. Null and a reason if that fails. */
    suspend fun wake(pkg: String): Pair<Intent?, String?> {
        val pm = c.packageManager
        val was = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return null to "This app isn't installed any more"
        val asleep = isAsleep(was)
        if (asleep || isFrozen(was)) {
            KeepAlive.ensureRunning(c)
            withTimeoutOrNull(20_000) { ShizukuStateMachine.asFlow().first { it == ShizukuStateMachine.State.RUNNING } }
                ?: return null to "Start the Tribrid service first"
            // An app the phone put to sleep isn't one the user asked to keep frozen
            if (!thaw(pkg, asleep && pkg !in listed, true)) return null to "The phone didn't unfreeze this app"
        }
        repeat(20) {
            pm.getLaunchIntentForPackage(pkg)?.let { countOpen(pkg); return it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) to null }
            delay(100)
        }
        return null to "Unfrozen. This app has no screen to open"
    }

    fun onScreenOff() {
        if (listed.isEmpty() || !auto) return
        scope.launch {
            if (!ShizukuStateMachine.isRunning()) return@launch
            val pkgs = listed.toList()
            val frozen = pkgs.filterTo(HashSet()) { isFrozen(it) || isAsleep(it) } // sleeping apps would have to be started first
            if (frozen.size == pkgs.size) return@launch
            val present = pkgs.filterTo(HashSet()) { runCatching { c.packageManager.getApplicationInfo(it, 0) }.isSuccess }
            val again = toRefreeze(present, frozen, DevHide.foreground()) {
                hasForegroundService(runCatching { Platform.shell("dumpsys", "activity", "services", it).second }.getOrDefault("isForeground=true"))
            }
            if (again.isNotEmpty()) Log.i("Freezer", "freezing ${again.size} again, failed: ${freeze(again)}")
        }
    }
}
