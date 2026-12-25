package moe.shizuku.manager.backup

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import moe.shizuku.manager.files.Conflict
import moe.shizuku.manager.files.Files
import moe.shizuku.manager.files.Op
import moe.shizuku.manager.patch.installScript
import moe.shizuku.manager.running.Running
import moe.shizuku.manager.sd.Platform

/** [failed] = names and reasons. */
data class BackupJob(val step: String, val finished: Boolean = false, val failed: List<String> = emptyList())

/**
 * Saves an app's program files and everything it keeps in shared storage (Android/data, obb and media).
 * Its private storage is out of reach without root. Android's own backup service could copy it, but only by
 * leaving that service on for every app, and it drops an earlier copy when an app is over 25 MB.
 */
@SuppressLint("StaticFieldLeak") // application context
object Backups {
    private const val PHONE = "/storage/emulated/0"
    private const val HOME = "Tribrid/Backups"
    private lateinit var c: Context
    val job = MutableStateFlow<BackupJob?>(null)

    fun init(context: Context) { c = context }

    suspend fun list(roots: List<String>): List<AppBackup> = roots.flatMap { root ->
        runCatching { Files.list("$root/$HOME") }.getOrDefault(emptyList()).filter { it.folder }.flatMap { app ->
            val (label, pkg) = readFolder(app.name) ?: return@flatMap emptyList()
            Files.list(app.path).filter { it.folder && !it.name.endsWith(UNFINISHED) }.map { b ->
                AppBackup(b.path, pkg, label, b.name, Files.list(b.path).filter { it.folder }.mapTo(HashSet()) { it.name })
            }
        }
    }.sortedWith(compareBy<AppBackup> { it.label.lowercase() }.thenByDescending { it.name })

    private suspend fun copy(from: List<String>, to: String) {
        if (from.isEmpty()) return
        Files.makeFolders(to)
        val r = Files.run(Op.COPY, from, to, Conflict.REPLACE)
        if (r.cancelled) throw IOException("stopped")
        if (r.failed > 0) throw IOException(r.firstError ?: "some files couldn't be copied")
    }

    private fun work(items: List<String>, what: String, block: suspend (Int) -> Unit) {
        if (job.value?.finished == false) return
        job.value = BackupJob(what)
        Files.launch {
            val failed = ArrayList<String>()
            for ((i, name) in items.withIndex()) {
                job.value = BackupJob("$what $name" + if (items.size > 1) ", ${i + 1} of ${items.size}" else "")
                runCatching { block(i) }.onFailure { Log.w("Backups", "failed", it); failed += "$name: ${it.message ?: it.javaClass.simpleName}" }
            }
            job.value = BackupJob(if (failed.isEmpty()) "Finished" else if (failed.size == items.size) "That didn't work" else "Finished, with problems", true, failed)
        }
    }

    /** [apps] = package and label. */
    fun make(apps: List<Pair<String, String>>, root: String) = work(apps.map { it.second }, "Backing up") { i ->
        val (pkg, label) = apps[i]
        val info = c.packageManager.getPackageInfo(pkg, 0)
        val app = info.applicationInfo!!
        val home = "$root/$HOME/${folderFor(label, pkg)}"
        val name = "${SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.ROOT).format(Date())}, ${safeName(info.versionName.orEmpty()).ifEmpty { "app" }}"
        val dir = "$home/$name$UNFINISHED"
        try {
            copy(listOf(app.sourceDir) + app.splitSourceDirs.orEmpty(), "$dir/$APP")
            for (part in FILE_PARTS) {
                val from = "$PHONE/Android/$part/$pkg"
                if (Files.helper()?.isFolder(from) != true) continue
                copy(Files.list(from).filter { !(it.folder && it.name == "cache") }.map { it.path }, "$dir/$part")
            }
            Files.rename(dir, name)?.let { throw IOException(it) }
        } catch (e: Exception) {
            runCatching { Files.run(Op.DELETE, listOf(dir), null, Conflict.SKIP) }
            throw e
        }
    }

    fun restore(b: AppBackup, app: Boolean, files: Boolean) = work(listOf(b.label), "Restoring") {
        if (app) {
            val out = Platform.shell("sh", "-c", installScript("${b.path}/$APP", "com.android.vending")).second
            if ("Success" !in out) throw IOException(out.trim().ifEmpty { "the phone didn't install it" })
        }
        if (!files) return@work
        if (runCatching { c.packageManager.getApplicationInfo(b.pkg, 0) }.isFailure) throw IOException("install the app first")
        Running.close(listOf(b.pkg)) // it could overwrite the files with what it has in memory
        for (part in FILE_PARTS.filter { it in b.parts }) {
            val to = "$PHONE/Android/$part/${b.pkg}"
            copy(Files.list("${b.path}/$part").map { it.path }, to)
            // The copies belong to the service. Only this app can reach into its folder, and it has to be able to change them
            Platform.shell("chmod", "-R", "a+rwX", to)
        }
    }

    fun delete(b: AppBackup) = work(listOf(b.label), "Deleting the backup of") {
        val r = Files.run(Op.DELETE, listOf(b.path), null, Conflict.SKIP)
        if (r.failed > 0) throw IOException(r.firstError ?: "it couldn't be deleted")
        val home = b.path.substringBeforeLast('/')
        if (Files.list(home).isEmpty()) Files.run(Op.DELETE, listOf(home), null, Conflict.SKIP)
    }
}
