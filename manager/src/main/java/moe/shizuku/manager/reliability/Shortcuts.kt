package moe.shizuku.manager.reliability

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import moe.shizuku.manager.utils.SettingsHelper

/** Opens the exact system page for a setting. Later intents are fallbacks for phones without the first. */
object Shortcuts {
    private const val SAMSUNG_CARE = "com.samsung.android.lool"

    private fun open(c: Context, vararg intents: Intent) {
        for (i in intents) if (runCatching { c.startActivity(i) }.isSuccess) return
        Toast.makeText(c, "This phone doesn't have that settings page", Toast.LENGTH_LONG).show()
    }

    private fun packageUri(c: Context) = Uri.fromParts("package", c.packageName, null)

    fun appInfo(c: Context) = open(c, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(c)))

    fun battery(c: Context) = runCatching { SettingsHelper.requestIgnoreBatteryOptimizations(c) }.getOrElse { appInfo(c) }

    /** Samsung only lets its own apps read or change this list, so opening it is the most we can do. */
    fun neverSleeping(c: Context) = open(
        c,
        Intent("com.samsung.android.sm.ACTION_OPEN_CHECKABLE_LISTACTIVITY").setPackage(SAMSUNG_CARE).putExtra("activity_type", 2),
        Intent("com.samsung.android.sm.ACTION_BATTERY").setPackage(SAMSUNG_CARE),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(c)),
    )

    fun wirelessDebugging(c: Context) = SettingsHelper.launchOrHighlightWirelessDebugging(c)

    fun notifications(c: Context) = open(
        c, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(c)),
    )

    fun usageAccess(c: Context) = open(
        c, Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, packageUri(c)), Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS),
    )

    fun forceAllow(c: Context) = open(
        c, Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).putExtra(":settings:fragment_args_key", "force_allow_on_external"),
    )
}
