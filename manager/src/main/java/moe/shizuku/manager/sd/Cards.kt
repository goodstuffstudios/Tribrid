package moe.shizuku.manager.sd

import moe.shizuku.manager.ShizukuSettings

/** One usable part of an SD card. A partitioned card has several. */
data class Card(val uuid: String, val name: String, val path: String, val space: Space?, val holdsApps: Boolean)

/**
 * Finds the card partition whose hidden folder Android has mounted for apps, from /proc/self/mountinfo.
 * Android uses only one, whatever partition is asked for.
 */
fun appPartition(mountInfo: String): String? {
    val mounts = mountInfo.lineSequence().map { it.trim().split(' ') }.filter { it.size > 4 }.map { it[2] to it[4] }.toList()
    val device = mounts.firstOrNull { it.second == "/mnt/secure/asec" }?.first ?: return null
    return mounts.firstOrNull { it.first == device && it.second.startsWith("/mnt/media_rw/") }?.second?.substringAfterLast('/')
}

object CardNames {
    private val prefs get() = ShizukuSettings.getPreferences()

    fun of(uuid: String, index: Int, count: Int) =
        prefs.getString("card_name_$uuid", null) ?: if (count == 1) "SD card" else "SD card ${index + 1}"

    fun set(uuid: String, name: String) =
        prefs.edit().apply { if (name.isBlank()) remove("card_name_$uuid") else putString("card_name_$uuid", name.trim().take(30)) }.apply()

    /** The partition that held apps when it was last seen with some on it. */
    var lastAppPartition: String?
        get() = prefs.getString("app_partition", null)
        set(v) = prefs.edit().putString("app_partition", v).apply()
}
