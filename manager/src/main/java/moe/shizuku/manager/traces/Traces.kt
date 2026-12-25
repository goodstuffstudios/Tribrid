package moe.shizuku.manager.traces

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.util.Log
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import moe.shizuku.manager.files.Conflict
import moe.shizuku.manager.files.Files
import moe.shizuku.manager.files.Op
import moe.shizuku.manager.sd.Platform
import moe.shizuku.manager.utils.ShizukuStateMachine

data class TraceJob(val step: String, val finished: Boolean = false, val failed: List<String> = emptyList())
data class Checked(val pkg: String, val label: String, val text: String, val trace: Trace? = null)

/** Finds and removes records of apps that are gone. Those make Android offer an update, or refuse, when the app is installed again. */
@SuppressLint("StaticFieldLeak") // application context
object Traces {
    private const val PHONE = "/storage/emulated/0"
    private lateinit var c: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val user = (Process.myUid() / 100_000).toString()
    val job = MutableStateFlow<TraceJob?>(null)

    fun init(context: Context) { c = context }

    private fun why(i: ApplicationInfo, present: Boolean) = whyLeft(present, i.flags and ApplicationInfo.FLAG_SYSTEM != 0, i.flags and ApplicationInfo.FLAG_INSTALLED != 0,
        i.sourceDir?.let { File(it).exists() } == true, Build.VERSION.SDK_INT >= 35 && i.isArchived)

    private fun present(pkg: String) = runCatching { c.packageManager.getApplicationInfo(pkg, 0) }.isSuccess

    private fun one(pkg: String): Trace? {
        val i = runCatching { c.packageManager.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES) }.getOrNull() ?: return null
        return why(i, present(pkg))?.let { Trace(pkg, i.nonLocalizedLabel?.toString() ?: pkg, it) }
    }

    /** Their names, without looking for folders. */
    fun packages(): List<Trace> {
        val pm = c.packageManager
        val here = pm.getInstalledApplications(0).mapTo(HashSet()) { it.packageName }
        return pm.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES).mapNotNull { i ->
            why(i, i.packageName in here)?.let { Trace(i.packageName, i.nonLocalizedLabel?.toString() ?: i.packageName, it) }
        }.sortedBy { it.label.lowercase() }
    }

    private suspend fun folders(pkg: String): List<String> {
        val helper = runCatching { Files.helper() }.getOrNull() ?: return emptyList()
        return listOf("data", "obb", "media").map { "$PHONE/Android/$it/$pkg" }.filter { runCatching { helper.isFolder(it) }.getOrDefault(false) }
    }

    suspend fun list() = packages().map { it.copy(folders = folders(it.pkg)) }

    suspend fun size(t: Trace) = t.folders.sumOf { f -> runCatching { Files.scan(f).folders.firstOrNull { it.path == f }?.size ?: 0 }.getOrDefault(0L) }

    fun remove(traces: List<Trace>) {
        if (job.value?.finished == false || traces.isEmpty()) return
        job.value = TraceJob("Removing")
        scope.launch {
            val failed = ArrayList<String>()
            for ((i, t) in traces.withIndex()) {
                job.value = TraceJob("Removing ${t.label}" + if (traces.size > 1) ", ${i + 1} of ${traces.size}" else "")
                val problem = runCatching { remove(t) }.getOrElse { it.message ?: "that didn't work" }
                if (problem != null) { Log.w("Traces", "${t.pkg}: $problem"); failed += "${t.label}: $problem" }
            }
            val good = traces.size - failed.size
            job.value = TraceJob("Removed $good" + if (failed.isEmpty()) "" else ", ${failed.size} failed", true, failed)
        }
    }

    private suspend fun remove(t: Trace): String? {
        if (!ShizukuStateMachine.isRunning()) return "the Tribrid service isn't running"
        // Looked at again right now, because the card may be back
        one(t.pkg) ?: return "it isn't a leftover any more"
        val left = folders(t.pkg)
        var said = ""
        for (command in removeTrace(t.pkg, user)) {
            val out = Platform.shell("pm", *command.toTypedArray()).second.trim()
            Log.i("Traces", "${t.pkg}: ${command.joinToString(" ")}: ${out.lineSequence().first()}")
            if (said.isEmpty()) said = out.lineSequence().first()
            if (one(t.pkg) == null) break
        }
        if (one(t.pkg) != null) return said.take(160).ifEmpty { "the phone refused" }
        val rest = folders(t.pkg).filter { it in left }
        if (rest.isNotEmpty()) Files.run(Op.DELETE, rest, null, Conflict.SKIP).firstError?.let { return "the record is gone, but some files stayed: $it" }
        return null
    }

    @Suppress("DEPRECATION")
    private fun signers(i: PackageInfo?) = i?.signatures?.map { it.toCharsString() }?.toSet()?.takeIf { it.isNotEmpty() }
    @Suppress("DEPRECATION")
    private fun number(i: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) i.longVersionCode else i.versionCode.toLong()

    /** Says what the phone would do with an app file, and why. */
    @Suppress("DEPRECATION")
    fun check(file: Uri): Checked {
        val pm = c.packageManager
        val temp = File(c.cacheDir, "check.apk")
        try {
            checkNotNull(c.contentResolver.openInputStream(file)) { "This file can't be opened" }.use { from ->
                temp.outputStream().use { to ->
                    val b = ByteArray(1 shl 18)
                    while (true) {
                        val n = from.read(b)
                        if (n < 0) break
                        check(c.cacheDir.usableSpace > 200_000_000) { "There isn't enough free space to check this file" }
                        to.write(b, 0, n)
                    }
                }
            }
            val i = checkNotNull(pm.getPackageArchiveInfo(temp.path, PackageManager.GET_SIGNATURES)) { "This isn't a single app file (.apk). For a bundle like .xapk, look for the app's name in the list" }
            val label = i.applicationInfo?.apply { sourceDir = temp.path; publicSourceDir = temp.path }?.loadLabel(pm)?.toString() ?: i.packageName
            val now = runCatching { pm.getPackageInfo(i.packageName, PackageManager.GET_SIGNATURES) }.getOrNull()
            val trace = one(i.packageName)
            val same = signers(now)?.let { a -> signers(i)?.let { b -> a == b } }
            val text = when (verdict(trace != null, now?.let(::number), number(i), same)) {
                Verdict.TRACE -> "The phone shows an update because it still has a record of this app. ${trace!!.why.text}. Remove the record to install it as new."
                Verdict.NEW -> "The phone has no record of this app, so it installs as new."
                Verdict.UPDATE -> "This app really is installed, version ${now!!.versionName}. The file updates it to ${i.versionName}."
                Verdict.OLDER -> "This app is installed with a newer version, ${now!!.versionName}. Android refuses to go back to ${i.versionName} unless you uninstall it first."
                Verdict.OTHER_MAKER -> "This app is installed, but signed by someone else. Android refuses this file unless you uninstall the app first."
            }
            return Checked(i.packageName, label, text, trace)
        } finally {
            temp.delete()
        }
    }
}
