package moe.shizuku.manager.cache

import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.storage.StorageManager
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.sd.Platform
import org.json.JSONArray
import org.json.JSONObject

data class CacheApp(val pkg: String, val label: String, val bytes: Long)
data class CacheRun(val time: Long, val freed: Long, val reason: Reason)

object CacheCleaner {
    /** True while clearing, whoever started it. */
    val running = MutableStateFlow(false)
    /** Newest first. */
    val history = MutableStateFlow<List<CacheRun>>(emptyList())
    private val lock = Mutex()
    private var loaded = false

    var plan: CachePlan
        get() = ShizukuSettings.getPreferences().let { CachePlan(it.getInt("cache_every_hours", 0), it.getInt("cache_low_gb", 0)) }
        set(p) = ShizukuSettings.getPreferences().edit()
            .putInt("cache_every_hours", p.everyHours).putInt("cache_low_gb", p.lowSpaceGb).apply()

    val totalFreed get() = ShizukuSettings.getPreferences().getLong("cache_total_freed", 0)

    @Synchronized
    fun loadHistory() {
        if (loaded) return
        loaded = true
        history.value = runCatching {
            val a = JSONArray(ShizukuSettings.getPreferences().getString("cache_history", "[]"))
            List(a.length()) { i -> a.getJSONObject(i).let { CacheRun(it.getLong("t"), it.getLong("f"), Reason.valueOf(it.getString("r"))) } }
        }.getOrDefault(emptyList())
    }

    fun freeBytes() = StatFs(Environment.getDataDirectory().path).availableBytes

    fun canMeasure(c: Context): Boolean {
        val ops = c.getSystemService(AppOpsManager::class.java)
        @Suppress("DEPRECATION")
        return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName) == AppOpsManager.MODE_ALLOWED
    }

    /** The service can grant this silently, so the user isn't sent to Settings for it. */
    fun allowMeasuring(c: Context): Boolean {
        if (!canMeasure(c)) runCatching { Platform.shell("cmd", "appops", "set", c.packageName, "GET_USAGE_STATS", "allow") }
        return canMeasure(c)
    }

    fun totalCache(c: Context): Long? = runCatching {
        if (android.os.Build.VERSION.SDK_INT < 26 || !canMeasure(c)) null else total26(c)
    }.getOrNull()

    @RequiresApi(26)
    private fun total26(c: Context): Long {
        val stats = c.getSystemService(StorageStatsManager::class.java)
        return stats.queryStatsForUser(StorageManager.UUID_DEFAULT, Process.myUserHandle()).cacheBytes
    }

    /** Apps with a cache worth showing, largest first. */
    fun apps(c: Context): List<CacheApp> {
        if (android.os.Build.VERSION.SDK_INT < 26 || !canMeasure(c)) return emptyList()
        val stats = c.getSystemService(StorageStatsManager::class.java)
        val pm = c.packageManager
        return pm.getInstalledApplications(0).mapNotNull { info ->
            val bytes = runCatching {
                stats.queryStatsForPackage(info.storageUuid, info.packageName, Process.myUserHandle()).cacheBytes
            }.getOrDefault(0)
            if (bytes < 1_000_000) null else CacheApp(info.packageName, info.loadLabel(pm).toString(), bytes)
        }.sortedByDescending { it.bytes }
    }

    /**
     * Clears the cache of every app and returns the bytes freed, or null if a run is already going.
     * `pm clear --cache-only` looks like the per-app way, but the system ignores it for the shell
     * identity and it never returns, so there is no way to leave single apps out.
     */
    fun clear(c: Context, reason: Reason): Long? {
        if (!lock.tryLock()) return null
        running.value = true
        try {
            loadHistory()
            allowMeasuring(c)
            val cacheBefore = totalCache(c)
            val freeBefore = freeBytes()
            val cards = Platform.shell("sm", "list-volumes", "private").second.lines()
                .map { it.trim().split(" ") }.filter { it.size == 3 && it[1] == "mounted" && it[2] != "null" }.map { it[2] }
            for (volume in listOf("internal") + cards) {
                // An unreachable target makes the system drop every cache it can
                val (exit, out) = Platform.shell("timeout", "180", "pm", "trim-caches", "99999G", volume)
                if (exit != 0) throw IllegalStateException(out.lineSequence().firstOrNull { it.isNotBlank() } ?: "Error $exit")
            }
            val cacheAfter = totalCache(c)
            val freed = (if (cacheBefore != null && cacheAfter != null) cacheBefore - cacheAfter else freeBytes() - freeBefore).coerceAtLeast(0)
            record(CacheRun(System.currentTimeMillis(), freed, reason))
            return freed
        } finally {
            running.value = false
            lock.unlock()
        }
    }

    private fun record(run: CacheRun) {
        history.value = (listOf(run) + history.value).take(20)
        val a = JSONArray()
        history.value.forEach { a.put(JSONObject().put("t", it.time).put("f", it.freed).put("r", it.reason.name)) }
        ShizukuSettings.getPreferences().edit()
            .putString("cache_history", a.toString()).putLong("cache_total_freed", totalFreed + run.freed).apply()
    }
}
