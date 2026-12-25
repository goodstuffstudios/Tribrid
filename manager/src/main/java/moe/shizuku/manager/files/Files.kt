package moe.shizuku.manager.files

import android.Manifest.permission.POST_NOTIFICATIONS
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import java.io.DataInputStream
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.R
import rikka.shizuku.Shizuku

/** Reaches the file helper, and follows the running job so it carries on after leaving the screen. */
@SuppressLint("StaticFieldLeak") // application context
object Files {
    private const val CHANNEL = "files"
    private const val NOTIFICATION = 1470
    private lateinit var c: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    @Volatile private var remote: IFiles? = null
    private val local by lazy { FilesService() }

    val job = MutableStateFlow<Progress?>(null)

    fun init(context: Context) { c = context }

    /** The app's own access. Doesn't reach Android/data. */
    fun allowedAlone() = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else c.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    suspend fun helper(): IFiles? = lock.withLock {
        remote?.takeIf { it.asBinder().pingBinder() }?.let { return it }
        remote = null
        if (Shizuku.pingBinder()) bind()?.let { remote = it; return it }
        return local.takeIf { allowedAlone() }
    }

    private suspend fun bind(): IFiles? {
        val ready = CompletableDeferred<IFiles>()
        val args = Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, FilesService::class.java.name))
            .daemon(false).processNameSuffix("files").version(BuildConfig.VERSION_CODE).tag("files")
        runCatching {
            Shizuku.bindUserService(args, object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) { ready.complete(IFiles.Stub.asInterface(binder)) }
                override fun onServiceDisconnected(name: ComponentName) { remote = null }
            })
        }.onFailure { return null }
        return withTimeoutOrNull(10_000) { ready.await() }
    }

    private suspend fun need() = helper() ?: throw IOException("Start the Tribrid service first")

    suspend fun list(path: String, query: String? = null): List<Entry> = read(need().list(path, query)) { readEntries() }

    suspend fun scan(path: String): Scan =
        read(need().scan(path)) { Scan(List(readInt()) { Folder(readUTF(), readLong(), readInt()) }, readEntries(), readEntries()) }

    private fun DataInputStream.readEntries() = List(readInt()) { Entry(readUTF(), readBoolean(), readLong(), readLong()) }

    private fun <T> read(fd: ParcelFileDescriptor, block: DataInputStream.() -> T): T =
        DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(fd).buffered()).use { input ->
            input.readUTF().let { if (it.isNotEmpty()) throw IOException(it) }
            input.block()
        }

    /** For the provider, which is called on a binder thread. */
    suspend fun open(path: String): ParcelFileDescriptor = need().open(path)

    suspend fun makeFolder(parent: String, name: String) = need().makeFolder(parent, name)

    suspend fun rename(path: String, name: String): String? =
        need().rename(path, name).also { if (it == null) refreshMedia(listOf(path, path.substringBeforeLast('/') + "/" + name.trim())) }

    suspend fun start(op: Op, from: List<String>, to: String?, conflict: Conflict): String? {
        val helper = need()
        helper.start(op.ordinal, from, to, conflict.ordinal)?.let { return it }
        job.value = Progress(op, running = true)
        scope.launch {
            while (true) {
                val now = try {
                    progressOf(helper.status())
                } catch (e: Exception) {
                    (job.value ?: Progress(op)).copy(running = false, failed = 1,
                        firstError = "The service stopped before this finished. Originals that weren't copied yet are still in place.")
                }
                job.value = now
                notify(now)
                if (!now.running) break
                delay(300)
            }
            // Tells Gallery and others what appeared or went away
            refreshMedia(from + from.mapNotNull { f -> to?.let { "$it/${f.substringAfterLast('/')}" } })
        }
        return null
    }

    /** Creates every missing folder on the way to [path]. */
    suspend fun makeFolders(path: String) {
        val root = volumeOf(path) ?: throw IOException("That isn't in shared storage")
        val helper = need()
        if (!helper.isFolder(root)) throw IOException("The card isn't there")
        var at = root
        for (name in path.removePrefix(root).split('/').filter { it.isNotEmpty() }) {
            if (!helper.isFolder("$at/$name")) helper.makeFolder(at, name)?.let { throw IOException(it) }
            at += "/$name"
        }
    }

    /** Like [start], but waits for the end and leaves nothing on screen. */
    suspend fun run(op: Op, from: List<String>, to: String?, conflict: Conflict): Progress {
        start(op, from, to, conflict)?.let { throw IOException(it) }
        val result = job.first { it?.running != true } ?: Progress(op, cancelled = true)
        if (result.failed == 0) { delay(500); if (job.value?.running != true) dismiss() }
        return result
    }

    fun launch(block: suspend () -> Unit) { scope.launch { block() } }

    fun cancel() { scope.launch { runCatching { helper()?.cancel() } } }

    fun dismiss() {
        job.value = null
        c.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
    }

    private fun refreshMedia(paths: List<String>) = MediaScannerConnection.scanFile(c, paths.toTypedArray(), null, null)

    private var last = ""

    private fun notify(p: Progress) {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val percent = p.percent()
        val key = "${p.running}$percent${p.op}"
        if (key == last) return
        last = key
        val nm = c.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "File transfers", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(c, 1, Intent(c, FilesActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_folder_24).setContentTitle(p.title())
            .setContentText(p.detail(c)).setContentIntent(open).setOngoing(p.running).setAutoCancel(!p.running).setOnlyAlertOnce(true)
        if (p.running) n.setProgress(100, percent, p.totalBytes == 0L)
        nm.notify(NOTIFICATION, n.build())
    }
}

fun Progress.percent() = when {
    totalBytes > 0 -> (doneBytes * 100 / totalBytes).toInt().coerceIn(0, 100)
    total > 0 -> done * 100 / total
    else -> 0
}

fun Progress.title() = when {
    running -> when (op) { Op.COPY -> "Copying"; Op.MOVE -> "Moving"; Op.DELETE -> "Deleting" }
    cancelled -> "Stopped"
    failed > 0 -> if (failed == 1) "1 problem" else "$failed problems"
    else -> when (op) { Op.COPY -> "Copied"; Op.MOVE -> "Moved"; Op.DELETE -> "Deleted" }
}

fun Progress.detail(c: Context): String = when {
    running && totalBytes > 0 && op != Op.DELETE ->
        "$current, ${Formatter.formatShortFileSize(c, doneBytes)} of ${Formatter.formatShortFileSize(c, totalBytes)}"
    running -> current
    firstError != null -> firstError
    skipped > 0 -> "$done done, $skipped skipped because they already exist"
    else -> "$done ${if (done == 1) "item" else "items"}"
}
