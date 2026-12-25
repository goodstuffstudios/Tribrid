package moe.shizuku.manager.sd

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.util.Log
import java.io.File

data class AppEntry(
    val pkg: String,
    val label: String,
    val apkBytes: Long,
    val verdict: Verdict,
    val lock: LockReason?,
    val cautions: List<Caution>,
)

data class Space(val total: Long, val free: Long) {
    val usedFraction get() = if (total > 0) (total - free).toFloat() / total else 0f
}

enum class CardKind { NONE, PORTABLE, ADOPTED }

data class Snapshot(
    val forceAllow: Boolean,
    val phone: Space,
    /** Every partition, the one that takes apps first. */
    val cards: List<Card>,
    /** Android now uses another partition for apps than the one that holds them. */
    val appsOnOther: Card?,
    val cardKind: CardKind,
    /** True if the phone itself says at least one app may go on this card. Null if it wasn't asked. */
    val cardAccepted: Boolean?,
    val apps: List<AppEntry>,
)

class Device(private val app: Application) {
    private val pm = app.packageManager
    val platform = Platform(app)

    private fun cardVolumes(): List<Volume> = runCatching { platform.volumes() }
        .onFailure { Log.w(TAG, "getVolumes", it) }.getOrDefault(emptyList())
        .filter { it.writable && (it.isAdopted || it.isPortable) }.sortedBy { it.id }

    private fun appPartitionNow(): String? =
        runCatching { appPartition(Platform.shell("cat", "/proc/self/mountinfo").second) }.getOrNull()

    /** Where apps go: an adopted card, else the partition Android mounted for them. */
    fun card(): Volume? {
        val all = cardVolumes()
        return all.firstOrNull { it.isAdopted } ?: if (all.size < 2) all.firstOrNull() else {
            val uuid = appPartitionNow() ?: CardNames.lastAppPartition
            all.firstOrNull { it.uuid == uuid } ?: all.first()
        }
    }

    fun cards(target: Volume? = card()): List<Card> {
        val all = cardVolumes().filter { it.uuid != null && it.path != null }
        return all.mapIndexed { i, v ->
            Card(v.uuid!!, CardNames.of(v.uuid, i, all.size), v.path!!, space(v.path), v.uuid == target?.uuid)
        }
    }

    fun space(path: String?): Space? =
        path?.let { p -> runCatching { StatFs(p).let { Space(it.totalBytes, it.availableBytes) } }.getOrNull() }

    fun phoneSpace() = space(Environment.getDataDirectory().path) ?: Space(0, 0)

    private fun onCard(info: ApplicationInfo) =
        isOnCard(info.sourceDir.orEmpty(), info.flags and ApplicationInfo.FLAG_EXTERNAL_STORAGE != 0)

    fun isOnCard(pkg: String): Boolean? = try {
        onCard(pm.getApplicationInfo(pkg, 0))
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    /**
     * Android mounts one partition's apps at boot. If it ever picks the other one, moved apps seem to vanish.
     * Remembers where they were, so this can be explained instead of looking like data loss.
     */
    private fun movedPartition(cards: List<Card>, apps: List<AppEntry>): Card? {
        val now = appPartitionNow() ?: return null
        val before = CardNames.lastAppPartition
        when {
            apps.any { it.verdict == Verdict.ON_SD } -> CardNames.lastAppPartition = now
            before == now -> CardNames.lastAppPartition = null
            else -> return cards.firstOrNull { it.uuid == before }
        }
        return null
    }

    fun snapshot(serviceRunning: Boolean): Snapshot {
        val force = Settings.Global.getInt(app.contentResolver, FORCE_ALLOW, 0) != 0
        val card = card()
        val session = if (serviceRunning && card != null)
            runCatching { platform.Session() }.onFailure { Log.w(TAG, "session", it) }.getOrNull() else null
        val admins = app.getSystemService(DevicePolicyManager::class.java)
            .activeAdmins.orEmpty().mapTo(HashSet()) { it.packageName }
        val cautions = cautionMap()
        var accepted = false
        val apps = pm.getInstalledPackages(0).mapNotNull { info ->
            val ai = info.applicationInfo ?: return@mapNotNull null
            val source = ai.sourceDir ?: return@mapNotNull null
            val system = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0
            val on = onCard(ai)
            val accepts = if (session == null || system || on) null
            else runCatching { session.cardFor(ai) != null }.onFailure { Log.w(TAG, info.packageName, it) }.getOrNull()
            if (accepts == true || (on && !system)) accepted = true
            val c = classify(
                onCard = on, installLocation = info.installLocation, isSystem = system,
                isSelf = info.packageName == app.packageName, isDeviceAdmin = info.packageName in admins,
                forceAllow = force, platformAccepts = accepts,
            )
            AppEntry(
                info.packageName, ai.loadLabel(pm).toString(),
                (listOf(source) + ai.splitSourceDirs.orEmpty()).sumOf { File(it).length() },
                c.verdict, c.lock, cautions[info.packageName].orEmpty(),
            )
        }.sortedByDescending { it.apkBytes }
        val cards = cards(card)
        return Snapshot(
            force, phoneSpace(), cards, if (cards.size > 1) movedPartition(cards, apps) else null,
            when {
                card == null -> CardKind.NONE
                card.isAdopted -> CardKind.ADOPTED
                else -> CardKind.PORTABLE
            },
            if (session == null) null else accepted, apps,
        )
    }

    /** Plain-text report for working out what a particular phone supports. Contains no app names or card ids. */
    fun diagnostics(serviceRunning: Boolean): String = buildString {
        fun line(k: String, v: () -> Any?) = appendLine("$k: ${runCatching { v() }.getOrElse { it.toString() }}")
        line("Phone") { "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT})" }
        line("Service") { if (serviceRunning) "running, uid ${rikka.shizuku.Shizuku.getUid()}" else "not running" }
        line("Force allow") { Settings.Global.getInt(app.contentResolver, FORCE_ALLOW, 0) }
        runCatching { platform.volumes() }.getOrDefault(emptyList()).forEach { v ->
            appendLine("Volume: type=${v.type} phone=${v.isPhone} adopted=${v.isAdopted} portable=${v.isPortable} primaryPhysical=${v.primaryPhysical} writable=${v.writable}")
        }
        if (!serviceRunning) return@buildString
        line("Can adopt cards") { Platform.shell("sm", "has-adoptable").second.trim() }
        line("Adoptable disks") { Platform.shell("sm", "list-disks", "adoptable").second.lines().count { it.isNotBlank() } }
        line("Apps by allowed destination") {
            val session = platform.Session()
            pm.getInstalledPackages(0).mapNotNull { it.applicationInfo }
                .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 }
                .groupingBy { ai ->
                    runCatching {
                        session.targets(ai).joinToString("+") { if (it.isPhone) "phone" else if (it.isAdopted) "adopted" else "portable" }
                    }.getOrElse { it.javaClass.simpleName }
                }.eachCount()
        }
    }

    private fun cautionMap(): Map<String, List<Caution>> {
        val map = HashMap<String, MutableList<Caution>>()
        fun add(c: Caution, packages: List<String>) =
            packages.distinct().forEach { map.getOrPut(it) { mutableListOf() }.add(c) }
        fun services(action: String) = pm.queryIntentServices(Intent(action), 0).map { it.serviceInfo.packageName }
        fun receivers(action: String) = pm.queryBroadcastReceivers(Intent(action), 0).map { it.activityInfo.packageName }
        add(Caution.KEYBOARD, services("android.view.InputMethod"))
        add(Caution.WALLPAPER, services("android.service.wallpaper.WallpaperService"))
        add(Caution.ACCESSIBILITY, services("android.accessibilityservice.AccessibilityService"))
        add(Caution.ACCOUNT, services("android.accounts.AccountAuthenticator"))
        add(Caution.SYNC, services("android.content.SyncAdapter"))
        add(Caution.WIDGET, receivers("android.appwidget.action.APPWIDGET_UPDATE"))
        add(Caution.BOOT, receivers(Intent.ACTION_BOOT_COMPLETED))
        return map
    }

    companion object {
        const val FORCE_ALLOW = "force_allow_on_external"
        private const val TAG = "SdDevice"
    }
}
