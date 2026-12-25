package moe.shizuku.manager.authorization

import android.content.Context
import android.content.pm.PackageManager
import moe.shizuku.manager.sd.Platform

data class EarlierApp(val pkg: String, val uid: Int, val label: String)

/** Apps the user approved in an older Shizuku, or before a reinstall. Nothing is approved until they confirm. */
object EarlierApprovals {
    // Written by the server, see ShizukuConfigManager.LOST_FILE
    private const val FILE = "/data/user_de/0/com.android.shell/tribrid-approved-before.txt"

    fun load(c: Context): List<EarlierApp> = try {
        val (exit, text) = Platform.shell("cat", FILE)
        if (exit != 0) emptyList() else text.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            .mapNotNull { pkg ->
                val info = try {
                    c.packageManager.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS)
                } catch (e: PackageManager.NameNotFoundException) {
                    return@mapNotNull null
                }
                if (AuthorizationManager.granted(pkg, info.uid)) null
                else EarlierApp(pkg, info.uid, info.loadLabel(c.packageManager).toString())
            }.sortedBy { it.label.lowercase() }
    } catch (e: Exception) {
        emptyList() // service went away; asked again next time
    }

    fun approve(apps: List<EarlierApp>) {
        apps.forEach { AuthorizationManager.grant(it.pkg, it.uid) }
        forget()
    }

    fun forget() {
        Platform.shell("rm", "-f", FILE)
    }
}
