package moe.shizuku.manager.patch

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.util.Log
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Date
import java.util.Locale
import java.util.zip.ZipFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import moe.shizuku.manager.sd.Platform
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.lsposed.patch.ApkPatcher
import org.lsposed.patch.KeystoreSpec
import org.lsposed.patch.PatchSpec
import org.lsposed.patch.util.Logger

data class PatchApp(val pkg: String, val label: String, val patched: Boolean, val restorable: Boolean, val missing: Boolean = false)
/** [asset] = made by Tribrid. [added] = picked by the user as a file. [scope] = the apps it says it is for. */
data class Module(
    val pkg: String, val label: String, val file: File? = null, val asset: String? = null, val added: Boolean = false,
    val version: String = "", val about: String = "", val scope: List<String> = emptyList(),
)

/** One patch, from start to finish. [replaces] = the installed app has to go first, with its data. */
data class PatchJob(
    val pkg: String, val label: String, val step: String? = null, val ready: Boolean = false, val replaces: Boolean = true,
    val done: String? = null, val error: String? = null,
)

/**
 * Adds modules to a copy of an app, using LSPatch's engine with two changes: apps with sandboxed processes
 * (all Chromium browsers) are recognised and patched so those processes work, and the starter in
 * patcher/starter keeps the framework apart from the app's own code. The key is made on this phone, because
 * LSPatch's built-in one is public and would let anyone sign an update.
 */
@SuppressLint("StaticFieldLeak") // application context
object Patch {
    private const val TAG = "Patch"
    const val BUILT_IN = "app.tribrid.screens"
    const val GAMES = "app.tribrid.games"
    private const val PASSWORD = "tribrid" // the file is in private storage; this only satisfies the format

    private lateinit var c: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val job = MutableStateFlow<PatchJob?>(null)

    fun init(context: Context) { c = context }

    private fun originals(pkg: String) = File(c.getExternalFilesDir("originals"), pkg)
    private fun output(pkg: String) = File(c.getExternalFilesDir("patched"), pkg)
    private fun apks(dir: File) = dir.listFiles { f -> f.name.endsWith(".apk") }.orEmpty().sortedBy { it.name }
    private fun isPatched(i: ApplicationInfo) = i.metaData?.containsKey("lspatch") == true

    @Suppress("DEPRECATION")
    private fun versionOf(i: PackageInfo) = (if (Build.VERSION.SDK_INT >= 28) i.longVersionCode else i.versionCode.toLong()).toString()

    fun apps(): List<PatchApp> {
        val pm = c.packageManager
        // Something stopped between removing an app and installing the other one
        val missing = c.getExternalFilesDir("originals")?.listFiles().orEmpty()
            .filter { apks(it).isNotEmpty() && runCatching { pm.getApplicationInfo(it.name, 0) }.isFailure }
            .map { PatchApp(it.name, File(it, "label").takeIf { f -> f.exists() }?.readText() ?: it.name, false, true, true) }
        return missing + pm.getInstalledApplications(PackageManager.GET_META_DATA)
            // Preinstalled apps can't be replaced by one with another signature
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName != c.packageName && !isModule(it) }
            .map { PatchApp(it.packageName, it.loadLabel(pm).toString(), isPatched(it), apks(originals(it.packageName)).isNotEmpty()) }
            .sortedWith(compareBy({ !it.patched }, { it.label.lowercase() }))
    }

    private fun isModule(i: ApplicationInfo) = i.metaData?.containsKey("xposedmodule") == true ||
        runCatching { ZipFile(i.sourceDir).use { it.getEntry("META-INF/xposed/java_init.list") != null } }.getOrDefault(false)

    fun modules(): List<Module> {
        val pm = c.packageManager
        val added = addedDir().listFiles { f -> f.name.endsWith(".apk") }.orEmpty().mapNotNull { f -> runCatching { read(f) }.getOrNull() }
        val installed = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && isModule(it) && added.none { a -> a.pkg == it.packageName } }
            .map { describe(it, runCatching { pm.getPackageInfo(it.packageName, 0).versionName }.getOrNull(), false) }
        return listOf(
            Module(BUILT_IN, "Allow screenshots", asset = "screens.apk", about = "Also allows screen recording"),
            Module(GAMES, "Game tools", asset = "games.apk", about = "For offline games. Adds a ± button to change numbers like gold, and saves"),
        ) + (added + installed).sortedBy { it.label.lowercase() }
    }

    private fun addedDir() = File(c.filesDir, "modules")

    @Suppress("DEPRECATION")
    private fun read(file: File): Module? {
        val info = c.packageManager.getPackageArchiveInfo(file.path, PackageManager.GET_META_DATA) ?: return null
        // Without these its name and lists can't be read
        val ai = info.applicationInfo?.apply { sourceDir = file.path; publicSourceDir = file.path } ?: return null
        return if (isModule(ai)) describe(ai, info.versionName, true) else null
    }

    private fun describe(i: ApplicationInfo, version: String?, added: Boolean): Module {
        val res = runCatching { c.packageManager.getResourcesForApplication(i) }.getOrNull()
        fun line(name: String) = runCatching { ZipFile(i.sourceDir).use { z -> z.getEntry(name)?.let { z.getInputStream(it).bufferedReader().readLines() } } }.getOrNull()
        val about = when (val a = i.metaData?.get("xposeddescription")) {
            is Int -> runCatching { res?.getString(a) }.getOrNull()
            else -> a?.toString()
        } ?: runCatching { i.loadDescription(c.packageManager)?.toString() }.getOrNull()
        val scope = when (val s = i.metaData?.get("xposedscope")) {
            is Int -> runCatching { res?.getStringArray(s)?.toList() }.getOrNull()
            is String -> s.split(";", ",")
            else -> null
        } ?: line("META-INF/xposed/scope.list")
        return Module(i.packageName, i.loadLabel(c.packageManager).toString(), File(i.sourceDir), null, added, version.orEmpty(),
            about.orEmpty().trim().lineSequence().first().take(160), scope.orEmpty().map { it.trim() }.filter { it.isNotEmpty() })
    }

    /** Keeps a copy of a module the user picked. Returns the module, or throws what is wrong with it. */
    fun add(from: Uri): Module {
        val temp = File(c.cacheDir, "module.apk")
        try {
            c.contentResolver.openInputStream(from).use { input ->
                checkNotNull(input) { "This file can't be opened" }
                temp.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 16)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        check(total <= 200_000_000) { "This file is too big to be a module" }
                        out.write(buffer, 0, n)
                    }
                }
            }
            @Suppress("DEPRECATION")
            checkNotNull(c.packageManager.getPackageArchiveInfo(temp.path, 0)) { "This isn't an Android app file (.apk). If the module came as a ZIP, unpack it first" }
            val module = checkNotNull(read(temp)) { "This app isn't an LSPosed or Xposed module" }
            check(safePackage(module.pkg)) { "This module has an unusable name" }
            check(module.pkg != BUILT_IN && module.pkg != GAMES) { "Tribrid already has this module" }
            val kept = File(addedDir().apply { mkdirs() }, module.pkg + ".apk")
            temp.copyTo(kept, true)
            return checkNotNull(read(kept)) { "The module couldn't be kept" }
        } finally {
            temp.delete()
        }
    }

    /** Apps already patched with it keep it. */
    fun remove(m: Module) { if (m.added && safePackage(m.pkg)) File(addedDir(), m.pkg + ".apk").delete() }

    fun onlineGame(pkg: String): Boolean = runCatching {
        val i = c.packageManager.getApplicationInfo(pkg, 0)
        // Of a patched app the original is inside, so its own files are looked at instead
        val files = apks(originals(pkg)).ifEmpty { (listOf(i.sourceDir) + i.splitSourceDirs.orEmpty()).map(::File) }
        isOnlineGame(pkg, files.asSequence().flatMap { f -> ZipFile(f).use { z -> z.entries().asSequence().map { it.name }.toList() } })
    }.getOrDefault(false)

    /** The modules put in last time. */
    fun lastUsed(pkg: String): Set<String>? = File(originals(pkg), "modules").takeIf { it.exists() }?.readLines()?.toSet()

    private fun step(text: String) { job.value = job.value?.copy(step = text) }
    private fun fail(text: String) { job.value = job.value?.copy(step = null, ready = false, error = text) }

    private fun work(block: () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: Throwable) { // an app too big for the memory is an Error, and should be a message too
                Log.w(TAG, "failed", e)
                fail(if (e is OutOfMemoryError) "This app is too big to patch on this phone" else e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun make(app: PatchApp, modules: List<Module>) {
        if (job.value?.step != null) return
        job.value = PatchJob(app.pkg, app.label, "Copying the original")
        work {
            if (modules.any { it.pkg == GAMES } && onlineGame(app.pkg)) return@work fail("This is an online game. Game tools only works on offline games.")
            val info = c.packageManager.getPackageInfo(app.pkg, PackageManager.GET_SERVICES or PackageManager.GET_META_DATA)
            val ai = info.applicationInfo!!
            val dir = originals(app.pkg)
            if (isPatched(ai)) {
                if (apks(dir).isEmpty() || File(dir, "version").takeIf { it.exists() }?.readText() != versionOf(info))
                    return@work fail("This app is already patched, and Tribrid doesn't have its original. Reinstall the original first.")
            } else {
                val sources = (listOf(ai.sourceDir) + ai.splitSourceDirs.orEmpty()).map(::File)
                if (dir.parentFile!!.usableSpace < spaceNeeded(sources.sumOf { it.length() })) return@work fail("There isn't enough free space on the phone")
                dir.deleteRecursively()
                dir.mkdirs()
                sources.forEach { it.copyTo(File(dir, it.name)) }
                File(dir, "version").writeText(versionOf(info))
                File(dir, "label").writeText(app.label)
                @Suppress("DEPRECATION")
                File(dir, "installer").writeText(runCatching { c.packageManager.getInstallerPackageName(app.pkg) }.getOrNull().orEmpty())
            }
            val sandboxed = info.services.orEmpty().any { it.flags and ServiceInfo.FLAG_ISOLATED_PROCESS != 0 }
            val out = output(app.pkg)
            out.deleteRecursively()
            val spec = PatchSpec.builder().apks(apks(dir)).outputDir(out).forceOverwrite(true).sigBypassLevel(2).injectDex(sandboxed)
                .modules(modules.map { it.file ?: builtIn(it.asset!!) }).keystore(KeystoreSpec.of(key(), PASSWORD, "tribrid", PASSWORD)).build()
            ApkPatcher(Steps, spec).patch()
            File(dir, "modules").writeText(modules.joinToString("\n") { it.pkg })
            job.value = job.value?.copy(step = null, ready = true, replaces = !signedByUs(app.pkg))
        }
    }

    private object Steps : Logger() {
        override fun d(msg: String) {}
        override fun i(msg: String) { Log.i(TAG, msg) }
        override fun e(msg: String) { Log.w(TAG, msg) }
        override fun stage(stage: Stage, index: Int, total: Int) {
            val part = if (total > 1) ", part $index of $total" else ""
            step(when (stage) {
                Stage.READING, Stage.SIGNING -> "Reading the app$part"
                Stage.WRITING -> "Writing the patched app$part"
                else -> "Patching$part"
            })
        }
    }

    private fun builtIn(name: String) = File(c.cacheDir, name).also { f -> c.assets.open("lspatch/$name").use { from -> f.outputStream().use(from::copyTo) } }

    private fun key(): File {
        val file = File(c.filesDir, "patch.keystore")
        if (file.exists()) return file
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val name = X500Name("CN=Patched on this phone")
        val cert = JcaX509CertificateConverter().getCertificate(X509v3CertificateBuilder(name, BigInteger.valueOf(System.currentTimeMillis()), Date(0),
            Date(4_102_444_800_000), Locale.ROOT, name, SubjectPublicKeyInfo.getInstance(pair.public.encoded))
            .build(JcaContentSignerBuilder("SHA256withRSA").build(pair.private)))
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        store.setKeyEntry("tribrid", pair.private, PASSWORD.toCharArray(), arrayOf(cert))
        val temp = File(c.filesDir, "patch.keystore.new")
        temp.outputStream().use { store.store(it, PASSWORD.toCharArray()) }
        check(temp.renameTo(file)) { "Couldn't save the key" }
        return file
    }

    private fun signedByUs(pkg: String): Boolean = runCatching {
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { key().inputStream().use { load(it, PASSWORD.toCharArray()) } }
        val ours = (store.getCertificate("tribrid") as X509Certificate).encoded
        @Suppress("DEPRECATION")
        c.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures!!.any { it.toByteArray().contentEquals(ours) }
    }.getOrDefault(false)

    private fun installAll(dir: File, from: String?): String? {
        val (_, out) = Platform.shell("sh", "-c", installScript(dir.path, from))
        return if ("Success" in out) null else out.trim().ifEmpty { "The phone didn't install it" }
    }

    /** Swaps the installed app for the patched one. If that fails, the original comes back. */
    fun install() {
        val now = job.value?.takeIf { it.ready } ?: return
        job.value = now.copy(ready = false, step = "Installing")
        work {
            if (now.replaces) {
                val gone = Platform.shell("pm", "uninstall", now.pkg).second
                if ("Success" !in gone) return@work fail("The original couldn't be removed: ${gone.trim()}")
            }
            val problem = installAll(output(now.pkg), null)
            if (problem != null) {
                val back = if (now.replaces) installAll(originals(now.pkg), installer(now.pkg)) else null
                return@work fail(problem + if (!now.replaces) "" else if (back == null) "\n\nThe original app is back, without its data." else "\n\nThe original didn't go back either: $back")
            }
            output(now.pkg).deleteRecursively()
            job.value = now.copy(ready = false, step = null, done = "${now.label} is patched")
        }
    }

    private fun installer(pkg: String) = File(originals(pkg), "installer").takeIf { it.exists() }?.readText()?.ifEmpty { null }

    fun restore(app: PatchApp) {
        if (job.value?.step != null) return
        job.value = PatchJob(app.pkg, app.label, "Putting the original back")
        work {
            val gone = if (app.missing) "Success" else Platform.shell("pm", "uninstall", app.pkg).second
            if ("Success" !in gone) return@work fail("The patched app couldn't be removed: ${gone.trim()}")
            installAll(originals(app.pkg), installer(app.pkg))?.let { return@work fail(it) }
            originals(app.pkg).deleteRecursively()
            job.value = PatchJob(app.pkg, app.label, done = "The original ${app.label} is back")
        }
    }

    /** Called when the user backs out. Originals are kept only while the patched app is installed. */
    fun forget() {
        val now = job.value ?: return
        if (now.step != null) return
        output(now.pkg).deleteRecursively()
        val installed = runCatching { c.packageManager.getApplicationInfo(now.pkg, PackageManager.GET_META_DATA) }.getOrNull()
        if (installed != null && !isPatched(installed)) originals(now.pkg).deleteRecursively()
        job.value = null
    }
}
