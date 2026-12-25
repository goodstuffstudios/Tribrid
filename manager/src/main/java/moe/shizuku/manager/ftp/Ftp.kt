package moe.shizuku.manager.ftp

import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaScannerConnection
import android.net.wifi.WifiManager
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.util.Log
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.BindException
import java.security.SecureRandom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.files.Entry
import moe.shizuku.manager.files.Files
import moe.shizuku.manager.files.IFiles
import moe.shizuku.manager.service.WatchdogService

data class FtpOptions(val on: Boolean, val port: Int, val name: String, val user: String, val password: String, val shares: List<Share>)
/** [host] = the name others can use, empty if that doesn't work here. */
data class FtpStatus(val running: Boolean = false, val problem: String? = null, val host: String = "", val addresses: List<String> = emptyList(), val clients: Int = 0)

fun goodName(s: String) = s.matches(Regex("[a-z0-9]([a-z0-9-]{0,28}[a-z0-9])?"))
fun writeShares(l: List<Share>) = l.joinToString("\n") { "${if (it.readOnly) "r" else "w"}\t${it.name}\t${it.path}" }
fun readShares(s: String) = s.lines().mapNotNull { l -> l.split('\t', limit = 3).takeIf { it.size == 3 }?.let { Share(it[1], it[2], it[0] == "r") } }

/** Shares folders with other devices on the same network. The Watchdog keeps it alive. */
@SuppressLint("StaticFieldLeak") // application context
object Ftp {
    private lateinit var c: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs get() = ShizukuSettings.getPreferences()
    val status = MutableStateFlow(FtpStatus())
    private var server: FtpServer? = null
    private var announcer: Announcer? = null
    private var used: FtpOptions? = null
    private val awake by lazy { c.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tribrid:ftp").apply { setReferenceCounted(false) } }
    @Suppress("DEPRECATION")
    private val wifi by lazy { c.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "tribrid ftp").apply { setReferenceCounted(false) } }

    fun init(context: Context) { c = context }

    private fun newPassword(): String {
        val letters = "abcdefghjkmnpqrstuvwxyz23456789" // none that look alike
        val r = SecureRandom()
        return String(CharArray(8) { letters[r.nextInt(letters.length)] })
    }

    val options: FtpOptions
        get() = prefs.run {
            val password = getString("ftp_password", null) ?: newPassword().also { edit().putString("ftp_password", it).apply() }
            FtpOptions(getBoolean("ftp_on", false), getInt("ftp_port", 2121), getString("ftp_name", null) ?: "tribrid", getString("ftp_user", null) ?: "tribrid", password,
                getString("ftp_shares", null)?.let(::readShares) ?: listOf(Share("Phone", Environment.getExternalStorageDirectory().path)))
        }

    fun set(o: FtpOptions) {
        prefs.edit().putBoolean("ftp_on", o.on).putInt("ftp_port", o.port).putString("ftp_name", o.name).putString("ftp_user", o.user)
            .putString("ftp_password", o.password).putString("ftp_shares", writeShares(o.shares)).apply()
        if (o.on && !ShizukuSettings.getWatchdog()) ShizukuSettings.setWatchdog(c, true)
        else if (ShizukuSettings.getWatchdog()) WatchdogService.start(c)
    }

    /** For the notification. */
    val notice: String? get() = status.value.run { if (!running) null else "FTP server on" + if (clients == 0) "" else if (clients == 1) ", 1 connection" else ", $clients connections" }

    /** Starts, restarts or stops, whatever the options ask for. [changed] = the notification may be different now. */
    fun run(changed: () -> Unit) {
        val o = options
        scope.launch { synchronized(this@Ftp) { apply(o, changed) } }
    }

    private fun apply(o: FtpOptions, changed: () -> Unit) {
        if (o == used && server != null) return
        halt()
        if (!o.on) { status.value = FtpStatus(); return changed() }
        val s = FtpServer(FtpConfig(o.port, o.user, o.password, o.shares), PhoneStore(c), ::isHome) { n ->
            // Only while someone is connected, so it costs nothing otherwise
            if (n > 0) runCatching { awake.acquire(6 * 3_600_000L); wifi.acquire() } else runCatching { awake.release(); wifi.release() }
            status.update { it.copy(clients = n) }
            changed()
        }
        try {
            s.start()
        } catch (e: Exception) {
            Log.w("Ftp", "start", e)
            s.stop()
            status.value = FtpStatus(problem = if (e is BindException) "Another app already uses port ${o.port}. Close it, or choose another port" else "The server didn't start: ${e.message}")
            return changed()
        }
        server = s
        used = o
        status.value = FtpStatus(true)
        announcer = Announcer(c, o.name, o.port) { host, all -> status.update { if (it.running) it.copy(host = host, addresses = all) else it } }.also { it.isDaemon = true; it.start() }
        changed()
    }

    private fun halt() {
        announcer?.end()
        server?.stop()
        announcer = null; server = null; used = null
        runCatching { awake.release() }
        runCatching { wifi.release() }
    }

    fun stop() { scope.launch { synchronized(this@Ftp) { halt(); status.value = FtpStatus() } } }
}

/** The phone's files through Tribrid's helper, which also reaches Android/data. */
private class PhoneStore(private val c: Context) : Store {
    private fun helper(): IFiles = runBlocking { Files.helper() } ?: throw IOException("The Tribrid service isn't running")
    private fun check(problem: String?) { if (problem != null) throw IOException(problem) }

    override fun list(path: String) = runBlocking { Files.list(path) }
    override fun stat(path: String) = helper().stat(path)?.let { Entry(path, it[0] == 1L, it[1], it[2]) }
    override fun read(path: String, from: Long): InputStream = ParcelFileDescriptor.AutoCloseInputStream(helper().open(path)).also { if (from > 0) (it as FileInputStream).channel.position(from) }

    override fun write(path: String, from: Long): OutputStream {
        val h = helper()
        check(h.whyNotWrite(path))
        return ParcelFileDescriptor.AutoCloseOutputStream(h.write(path, from) ?: throw IOException("This file can't be written"))
    }

    override fun remove(path: String) = check(helper().remove(path))
    override fun makeFolder(path: String) = check(helper().makeFolder(path.substringBeforeLast('/'), path.substringAfterLast('/')))
    override fun move(from: String, to: String) = check(helper().moveTo(from, to))
    override fun setTime(path: String, time: Long) { if (!helper().setTime(path, time)) throw IOException("The time can't be changed here") }
    // So Gallery and other apps notice
    override fun changed(path: String) = MediaScannerConnection.scanFile(c, arrayOf(path), null, null)
}
