package moe.shizuku.manager.remove

import android.annotation.SuppressLint
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import moe.shizuku.manager.sd.Platform
import moe.shizuku.manager.traces.Traces
import moe.shizuku.manager.utils.ShizukuStateMachine

/** [failed] = names and reasons. */
data class RemoveJob(val step: String, val finished: Boolean = false, val failed: List<String> = emptyList())

/** Removes apps, including ones that came with the phone, and puts those back. The idea comes from Canta. */
@SuppressLint("StaticFieldLeak") // application context
object Remover {
    private lateinit var c: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val user = (Process.myUid() / 100_000).toString()
    val job = MutableStateFlow<RemoveJob?>(null)
    const val RESCUE = "/storage/emulated/0/Tribrid/Removed apps.txt"

    fun init(context: Context) { c = context }

    private fun info(pkg: String) = runCatching { c.packageManager.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES) }.getOrNull()
    private val ApplicationInfo.here get() = flags and ApplicationInfo.FLAG_INSTALLED != 0
    private val ApplicationInfo.system get() = flags and ApplicationInfo.FLAG_SYSTEM != 0

    /**
     * Installed apps, and preinstalled ones that were removed. Other apps that aren't installed are left out:
     * they are data waiting for their app, for example after a card was changed, not something to put back.
     */
    fun apps(): List<RemovableApp> {
        val pm = c.packageManager
        // Uninstalling can't work without the program. These have their own screen
        val gone = Traces.packages().mapTo(HashSet()) { it.pkg }
        val all = pm.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS).filter { (it.here || it.system) && it.packageName !in gone }
        val names = all.mapTo(HashSet()) { it.packageName }
        val ratings = c.assets.open("removal.tsv").bufferedReader().useLines { parseRatings(it) { pkg -> pkg in names } }
        val advice = advice()
        val blocked = blocked()
        return all.map { i ->
            RemovableApp(i.packageName, i.loadLabel(pm).toString(), i.system, i.here, i.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0,
                if (i.system) ratings[i.packageName] else null, blocked[i.packageName], if (i.system) advice[i.packageName] else null)
        }.sortedWith(compareBy<RemovableApp> { if (it.system) it.level else Level.RECOMMENDED }.thenBy { it.label.lowercase() })
    }

    /** Advice for this model, such as SM-A146P. The letter after the number is the region, so a list for another one still fits. */
    private fun advice(): Map<String, Advice> {
        val lists = c.assets.list("phones").orEmpty()
        val file = lists.firstOrNull { it == "${Build.MODEL}.tsv" }
            ?: lists.firstOrNull { Build.MODEL.startsWith("SM-") && it.removeSuffix(".tsv").dropLast(1) == Build.MODEL.dropLast(1) } ?: return emptyMap()
        return c.assets.open("phones/$file").bufferedReader().useLines(::parseAdvice)
    }

    /** Without these there would be no way to use the phone or undo the removal, so they are refused whatever the user allows. */
    private fun blocked(): Map<String, String> = buildMap {
        val pm = c.packageManager
        for (action in listOf("android.content.pm.action.INSTALL_PACKAGE" to "Installs apps", "android.content.pm.action.REQUEST_PERMISSIONS" to "Handles permissions"))
            pm.resolveActivity(Intent(action.first).setDataAndType(android.net.Uri.parse("content://x/y"), "application/vnd.android.package-archive"), 0)?.let { put(it.activityInfo.packageName, action.second) }
        pm.permissionControllerPackageNameOrNull()?.let { put(it, "Handles permissions") }
        val inUse = "In use now. Choose another one in Android's settings first"
        pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.let { put(it.activityInfo.packageName, "Your home screen. $inUse") }
        pm.resolveActivity(Intent(Intent.ACTION_DIAL), PackageManager.MATCH_DEFAULT_ONLY)?.let { put(it.activityInfo.packageName, "Your phone app. $inUse") }
        Settings.Secure.getString(c.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.let(ComponentName::unflattenFromString)?.let { put(it.packageName, "Your keyboard. $inUse") }
        c.getSystemService(DevicePolicyManager::class.java).activeAdmins?.forEach { put(it.packageName, "Is a device admin app. Switch that off in Android's settings first") }
        // Last, so that these reasons win over the ones above
        for (p in listOf("android", "com.android.systemui", "com.android.settings", "com.android.providers.settings", "com.android.shell", "com.android.phone"))
            put(p, "Android can't run without it, or couldn't undo this")
        put("com.samsung.android.kgclient", "Without it, Samsung locks the phone until a factory reset")
        put(c.packageName, "This is Tribrid")
    }

    private fun PackageManager.permissionControllerPackageNameOrNull() =
        runCatching { PackageManager::class.java.getMethod("getPermissionControllerPackageName").invoke(this) as String? }.getOrNull()

    private fun work(apps: List<RemovableApp>, what: String, done: String, block: (RemovableApp) -> String?) {
        if (job.value?.finished == false || apps.isEmpty()) return
        job.value = RemoveJob(what)
        scope.launch {
            val failed = ArrayList<String>()
            for ((i, app) in apps.withIndex()) {
                job.value = RemoveJob("$what ${app.label}" + if (apps.size > 1) ", ${i + 1} of ${apps.size}" else "")
                val problem = if (!ShizukuStateMachine.isRunning()) "the Tribrid service isn't running" else runCatching { block(app) }.getOrElse { it.message ?: "that didn't work" }
                if (problem != null) { Log.w("Remover", "${app.pkg}: $problem"); failed += "${app.label}: $problem" }
            }
            val good = apps.size - failed.size
            job.value = RemoveJob("$done $good " + (if (good == 1) "app" else "apps") + if (failed.isEmpty()) "" else ", ${failed.size} failed", true, failed)
        }
    }

    private fun pm(args: List<String>) = Platform.shell("pm", *args.toTypedArray()).second.trim()
    private fun reason(out: String) = out.lineSequence().firstOrNull { it.isNotBlank() }?.take(160) ?: "the phone refused"

    fun remove(apps: List<RemovableApp>, keepData: Boolean, dropUpdates: Boolean) {
        val refused = blocked()
        val oneByOne by lazy { dropsUpdatesOneByOne(Platform.shell("pm", "help").second) }
        work(apps, "Removing", "Removed") { app ->
            refused[app.pkg]?.let { return@work it }
            // Written first: it is for when the phone doesn't get as far as opening Tribrid again
            if (app.system) note(app)
            var out = ""
            for (command in removeCommands(app, user, keepData, dropUpdates, oneByOne)) out = pm(command)
            if (info(app.pkg)?.here == true) reason(out) else null
        }
    }

    fun restore(apps: List<RemovableApp>) = work(apps, "Putting back", "Put back") { app ->
        val out = pm(restoreCommand(app.pkg, user))
        if (info(app.pkg)?.here == true) null else reason(out)
    }

    /** $0 = file, $1 = its first lines, $2 = what to add */
    private val NOTE = """mkdir -p "${'$'}{0%/*}"; [ -f "${'$'}0" ] || printf %s "${'$'}1" > "${'$'}0"; printf '%s\n' "${'$'}2" >> "${'$'}0""""

    private fun note(app: RemovableApp) {
        val line = "${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date())}  ${app.label}\n${rescueLine(app.pkg, user)}\n"
        val head = "Apps removed with Tribrid. If the phone doesn't work properly, connect it to a computer with adb and run the line under an app to put it back.\n\n"
        runCatching { Platform.shell("sh", "-c", NOTE, RESCUE, head, line) }
    }
}
