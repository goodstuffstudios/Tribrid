package moe.shizuku.manager.reliability

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.sd.Platform
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsHelper
import rikka.shizuku.Shizuku

/** ok = null means Tribrid can't find out. open leads straight to the page where the user can change it. */
data class Check(val title: String, val detail: String, val ok: Boolean?, val open: ((Context) -> Unit)? = null)

/** Everything that decides whether the service survives and comes back by itself. */
object Reliability {

    fun checks(c: Context): List<Check> {
        val running = Shizuku.pingBinder()
        val root = running && runCatching { Shizuku.getUid() == 0 }.getOrDefault(false)
        val secure = c.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
        val restricted = Build.VERSION.SDK_INT >= 28 && c.getSystemService(ActivityManager::class.java).isBackgroundRestricted
        val keepAuth = Settings.Global.getLong(c.contentResolver, "adb_allowed_connection_time", -1L) == 0L
        return listOfNotNull(
            Check("Service running", if (running) (if (root) "With root" else "With adb access") else "Start it from the home screen", running),
            if (runCatching { c.packageManager.getApplicationInfo("moe.shizuku.privileged.api", 0).enabled }.getOrDefault(false)) Check(
                "Shizuku is installed too", "Apps made for Shizuku use that one. Uninstall it if Tribrid should serve them", null) else null,
            Check("Starts after a reboot", if (root) "Starts by itself" else "Starts once the phone joins any Wi-Fi", ShizukuSettings.getStartOnBoot(c)),
            Check("Restarts if it stops", "Watches the service and checks again every 15 minutes", ShizukuSettings.getWatchdog()),
            Check("Not slowed by battery saving", "Lets the restart work with the screen off", SettingsHelper.isIgnoringBatteryOptimizations(c), Shortcuts::battery),
            if (root || Build.VERSION.SDK_INT < 37) null else Check(
                "Can find the debugging port", "Android 17 needs local network access for this",
                c.checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") == PackageManager.PERMISSION_GRANTED, Shortcuts::appInfo,
            ),
            Check("Allowed in the background", "The phone hasn't put Tribrid to sleep", !restricted, Shortcuts::appInfo),
            // Samsung leaves apps with this exemption out of its picker, so there would be nothing to add
            if (!Build.MANUFACTURER.equals("samsung", true)) null
            else if (SettingsHelper.isIgnoringBatteryOptimizations(c)) Check(
                "Never put to sleep by Samsung", "Already exempt, so Tribrid isn't offered in the Never sleeping apps list", true,
            ) else Check(
                "Never sleeping apps", "Tap Open, then + and add Tribrid. Samsung doesn't let apps check this.", null, Shortcuts::neverSleeping,
            ),
            Check("Can show notifications", "Progress, and a warning if the service can't start",
                NotificationManagerCompat.from(c).areNotificationsEnabled(), Shortcuts::notifications),
            if (root) null else Check("Can switch on debugging itself", "Granted the first time the service starts", secure, Shortcuts::wirelessDebugging),
            if (root) null else Check("Pairing never expires", "Android normally forgets it after 7 idle days", keepAuth),
            if (root) null else Check("Restarts without Wi-Fi", "Until the next reboot. Turns on when you start with Wireless debugging, or run \"adb tcpip 5555\" from a PC and allow the prompt", EnvironmentUtils.getAdbTcpPort() > 0 && ShizukuSettings.getTcpMode(), Shortcuts::wirelessDebugging),
        )
    }

    /** Fixes what can be fixed without the user. Battery and background limits need the service. */
    fun fixAll(c: Context) {
        ShizukuSettings.setStartOnBoot(c, true)
        if (Shizuku.pingBinder()) {
            val p = c.packageName
            Platform.shell("cmd", "deviceidle", "whitelist", "+$p")
            Platform.shell("cmd", "appops", "set", p, "RUN_ANY_IN_BACKGROUND", "allow")
            Platform.shell("cmd", "appops", "set", p, "AUTO_REVOKE_PERMISSIONS_IF_UNUSED", "ignore")
            Platform.shell("cmd", "appops", "set", p, "GET_USAGE_STATS", "allow") // sizes on the cache screen
            Platform.shell("am", "set-standby-bucket", p, "active")
            // Finding the adb port after a reboot needs these; missing ones on older Android just fail
            for (perm in listOf("ACCESS_LOCAL_NETWORK", "NEARBY_WIFI_DEVICES", "POST_NOTIFICATIONS"))
                Platform.shell("pm", "grant", p, "android.permission.$perm")
        }
        if (c.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED &&
            Settings.Global.getLong(c.contentResolver, "adb_allowed_connection_time", -1L) != 0L
        ) Settings.Global.putLong(c.contentResolver, "adb_allowed_connection_time", 0L)
        // After the exemption: Android only lets exempt apps start this from the background
        ShizukuSettings.setWatchdog(c, true)
    }
}
