package moe.shizuku.manager.ftp

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import moe.shizuku.manager.files.Entry

/** A folder clients can see, under [name]. */
data class Share(val name: String, val path: String, val readOnly: Boolean = false)

/** Where the files come from. Problems are thrown as IOException, with a text for the client. */
interface Store {
    fun list(path: String): List<Entry>
    /** Null if it isn't there. */
    fun stat(path: String): Entry?
    fun read(path: String, from: Long): InputStream
    /** [from] = 0 starts a new file, -1 adds to the end. */
    fun write(path: String, from: Long): OutputStream
    fun remove(path: String)
    fun makeFolder(path: String)
    fun move(from: String, to: String)
    fun setTime(path: String, time: Long)
    /** Called after something was added, changed or removed. */
    fun changed(path: String) {}
}

data class FtpConfig(val port: Int, val user: String, val password: String, val shares: List<Share>)

/** Resolves what a client typed against where it is. ".." never gets above the top. */
fun resolve(at: List<String>, typed: String): List<String> {
    val out = ArrayList(if (typed.startsWith('/')) emptyList() else at)
    for (part in typed.split('/')) when (part) { "", "." -> {}; ".." -> out.removeLastOrNull(); else -> out += part }
    return out
}

/** "LIST -la photos" means the folder photos. */
fun withoutOptions(arg: String) = arg.replace(Regex("^(-[A-Za-z]+( +|$))+"), "")

fun parsePort(arg: String): InetSocketAddress? {
    val n = arg.split(',').map { it.trim().toIntOrNull()?.takeIf { v -> v in 0..255 } ?: return null }
    return if (n.size == 6) InetSocketAddress(InetAddress.getByAddress(ByteArray(4) { n[it].toByte() }), n[4] * 256 + n[5]) else null
}

/** |1|192.168.1.2|5000| or with 2 for IPv6. */
fun parseLongPort(arg: String): InetSocketAddress? {
    val p = arg.split(arg.firstOrNull() ?: return null)
    if (p.size != 5 || p[1] !in setOf("1", "2") || !p[2].matches(Regex("[0-9a-fA-F.:]+"))) return null
    val port = p[3].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    return runCatching { InetSocketAddress(InetAddress.getByName(p[2]), port) }.getOrNull()
}

private fun utc(pattern: String) = SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC"); isLenient = false }
fun ftpTime(t: Long): String = utc("yyyyMMddHHmmss").format(Date(t))
fun parseFtpTime(s: String): Long? = if (s.matches(Regex("\\d{14}(\\.\\d+)?"))) runCatching { utc("yyyyMMddHHmmss").parse(s.take(14))!!.time }.getOrNull() else null

/** One line like "ls -l" gives. Files older than half a year show the year instead of the time. */
fun listLine(e: Entry, name: String, readOnly: Boolean, now: Long): String {
    val recent = e.time in now - 180L * 86_400_000..now + 86_400_000
    val date = SimpleDateFormat(if (recent) "MMM dd HH:mm" else "MMM dd  yyyy", Locale.US).format(Date(e.time))
    val rights = if (e.folder) if (readOnly) "dr-xr-x---" else "drwxrwx---" else if (readOnly) "-r--r-----" else "-rw-rw----"
    return "$rights 1 ftp ftp ${e.size.toString().padStart(13)} $date $name"
}

fun factLine(e: Entry, name: String, readOnly: Boolean): String {
    val perm = if (e.folder) if (readOnly) "el" else "elcmdfp" else if (readOnly) "r" else "radfw"
    return "type=${if (e.folder) "dir" else "file"};modify=${ftpTime(e.time)};${if (e.folder) "" else "size=${e.size};"}perm=$perm; $name"
}

/**
 * An FTP server without any Android in it. Every client gets its own thread.
 * [accepts] decides by the phone's own address a client came in on, so the internet side can stay closed.
 */
class FtpServer(
    private val config: FtpConfig, private val store: Store,
    private val accepts: (InetAddress) -> Boolean = { true }, private val clients: (Int) -> Unit = {},
) {
    private val door = ServerSocket()
    private val sessions = ConcurrentHashMap.newKeySet<Session>()
    private class Fails(val count: Int, val last: Long)
    private val fails = ConcurrentHashMap<InetAddress, Fails>()
    val port get() = door.localPort

    /** Throws if the port is taken. */
    fun start() {
        door.reuseAddress = true
        door.bind(InetSocketAddress(config.port))
        Thread({
            while (!door.isClosed) {
                val s = try { door.accept() } catch (e: IOException) { if (door.isClosed) break; Thread.sleep(200); continue }
                if (!accepts(s.localAddress) || sessions.size >= MOST) { runCatching { s.close() }; continue }
                Session(s).also { sessions += it; clients(sessions.size) }.start()
            }
        }, "ftp").apply { isDaemon = true }.start()
    }

    fun stop() {
        runCatching { door.close() }
        sessions.forEach { it.end() }
    }

    private fun blocked(a: InetAddress) = fails[a]?.let { it.count >= TRIES && System.nanoTime() - it.last < PAUSE } == true
    private fun failed(a: InetAddress) {
        if (fails.size > 1000) fails.clear()
        fails[a] = Fails((fails[a]?.takeIf { System.nanoTime() - it.last < PAUSE }?.count ?: 0) + 1, System.nanoTime())
    }

    /** Says no with this text. */
    private class Refused(val code: Int, message: String) : IOException(message)

    private inner class Session(private val control: Socket) : Thread("ftp client") {
        private val input = BufferedInputStream(control.getInputStream())
        private val out = control.getOutputStream()
        private val peer: InetAddress = control.inetAddress
        private var user = ""
        private var inside = false
        private var at = emptyList<String>()
        private var passive: ServerSocket? = null
        private var active: InetSocketAddress? = null
        @Volatile private var data: Socket? = null
        private var from = 0L
        private var renaming: List<String>? = null

        init { isDaemon = true }

        fun end() { runCatching { control.close() }; runCatching { data?.close() }; runCatching { passive?.close() } }

        private fun say(code: Int, text: String) = send("$code $text\r\n")
        private fun send(s: String) { out.write(s.toByteArray()); out.flush() }

        override fun run() {
            try {
                control.soTimeout = IDLE
                control.keepAlive = true
                control.tcpNoDelay = true
                say(220, "Tribrid")
                while (true) {
                    val line = try { readLine() } catch (e: SocketTimeoutException) { say(421, "Closed after being idle"); break } ?: break
                    val verb = line.substringBefore(' ').uppercase(Locale.US)
                    if (verb == "QUIT") { say(221, "Bye"); break }
                    try {
                        handle(verb, line.substringAfter(' ', ""))
                    } catch (e: Refused) {
                        say(e.code, e.message!!)
                    }
                }
            } catch (_: IOException) {
                // The client went away
            } finally {
                end()
                sessions -= this
                clients(sessions.size)
            }
        }

        private fun readLine(): String? {
            val b = java.io.ByteArrayOutputStream()
            while (true) {
                val c = input.read()
                if (c < 0) return null
                if (c == '\n'.code) return b.toString("UTF-8").trimEnd('\r')
                // Telnet signals some clients send before ABOR
                if (c == 255) { input.read(); continue }
                if (b.size() >= 8192) throw IOException("Line too long")
                b.write(c)
            }
        }

        private fun handle(verb: String, arg: String) {
            when (verb) {
                "USER" -> { user = arg; inside = false; return say(331, "Password?") }
                "PASS" -> return login(arg)
                "FEAT" -> return send("211-Features\r\n UTF8\r\n SIZE\r\n MDTM\r\n MFMT\r\n REST STREAM\r\n EPSV\r\n EPRT\r\n MLST type*;modify*;size*;perm*;\r\n TVFS\r\n211 End\r\n")
                "OPTS" -> return if (arg.uppercase(Locale.US).startsWith("UTF8") || arg.uppercase(Locale.US).startsWith("MLST")) say(200, "OK") else say(501, "Unknown option")
                "SYST" -> return say(215, "UNIX Type: L8")
                "NOOP" -> return say(200, "OK")
                "AUTH", "PBSZ", "PROT" -> return say(502, "No encryption here")
            }
            if (!inside) throw Refused(530, "Log in first")
            val resume = from
            if (verb != "REST" && verb !in LINKS) from = 0
            when (verb) {
                "PWD", "XPWD" -> say(257, "\"/${at.joinToString("/").replace("\"", "\"\"")}\"")
                "CWD", "XCWD" -> go(resolve(at, arg))
                "CDUP", "XCUP" -> go(at.dropLast(1))
                "TYPE", "MODE", "STRU" -> if (arg.take(1).uppercase(Locale.US) in setOf("A", "I", "L", "S", "F")) say(200, "OK") else say(504, "Not supported")
                "ALLO", "ACCT" -> say(202, "Not needed")
                "STAT" -> if (arg.isBlank()) say(211, "All is well") else send("213-Status\r\n" + lines(withoutOptions(arg), false).joinToString("") { " $it\r\n" } + "213 End\r\n")
                "HELP" -> say(214, "This is Tribrid's FTP server")
                "PASV" -> {
                    val a = control.localAddress.address
                    if (a.size != 4) throw Refused(425, "Use EPSV")
                    val p = listen()
                    say(227, "Entering Passive Mode (${a.joinToString(",") { (it.toInt() and 255).toString() }},${p shr 8},${p and 255})")
                }
                "EPSV" -> if (arg.equals("ALL", true)) say(200, "OK") else say(229, "Entering Extended Passive Mode (|||${listen()}|)")
                "PORT" -> connectTo(parsePort(arg))
                "EPRT" -> connectTo(parseLongPort(arg))
                "ABOR" -> { drop(); say(226, "Nothing is running") }
                "REST" -> { from = arg.trim().toLongOrNull()?.takeIf { it >= 0 } ?: throw Refused(501, "Not a position"); say(350, "Next transfer starts at $from") }
                "LIST" -> text { lines(withoutOptions(arg), false) }
                "MLSD" -> text { lines(arg, true) }
                "NLST" -> text { inFolder(resolve(at, withoutOptions(arg))).map { it.second } }
                "MLST" -> {
                    val p = resolve(at, arg)
                    send("250-Facts\r\n ${factLine(need(p), "/" + p.joinToString("/"), !canWrite(p))}\r\n250 End\r\n")
                }
                "SIZE" -> need(resolve(at, arg)).let { if (it.folder) throw Refused(550, "That is a folder"); say(213, it.size.toString()) }
                "MDTM" -> {
                    // Some clients set the time with this one: MDTM 20260101120000 name
                    val t = parseFtpTime(arg.substringBefore(' '))
                    if (t != null && ' ' in arg) time(resolve(at, arg.substringAfter(' ')), t) else say(213, ftpTime(need(resolve(at, arg)).time))
                }
                "MFMT" -> time(resolve(at, arg.substringAfter(' ', "")), parseFtpTime(arg.substringBefore(' ')) ?: throw Refused(501, "Not a time"))
                "RETR" -> {
                    val p = resolve(at, arg)
                    val e = need(p)
                    if (e.folder) throw Refused(550, "That is a folder")
                    if (resume > e.size) throw Refused(554, "The file is shorter than that")
                    val file = tried { store.read(real(p)!!, resume) }
                    file.use { f -> transfer { s -> copy(f, s.getOutputStream()) } }
                }
                "STOR", "APPE" -> {
                    val target = writable(resolve(at, arg))
                    if (tried { store.stat(target) }?.folder == true) throw Refused(550, "A folder has that name")
                    // Before the file is touched, so a failed connection doesn't empty it
                    transfer(open = { tried { store.write(target, if (verb == "APPE") -1 else resume) } }) { s, file -> copy(s.getInputStream(), file) }
                    store.changed(target)
                }
                "DELE" -> remove(resolve(at, arg), false)
                "RMD", "XRMD" -> remove(resolve(at, arg), true)
                "MKD", "XMKD" -> {
                    val p = resolve(at, arg)
                    val target = writable(p)
                    if (tried { store.stat(target) } != null) throw Refused(550, "That name is already used")
                    tried { store.makeFolder(target) }
                    say(257, "\"/${p.joinToString("/").replace("\"", "\"\"")}\" created")
                }
                "RNFR" -> { val p = resolve(at, arg); writable(p); need(p); renaming = p; say(350, "To what?") }
                "RNTO" -> {
                    val old = writable(renaming ?: throw Refused(503, "Send RNFR first"))
                    renaming = null
                    val new = writable(resolve(at, arg))
                    // Cards ignore case, so there "a" and "A" are the same file
                    if (!old.equals(new, true) && tried { store.stat(new) } != null) throw Refused(550, "That name is already used")
                    tried { store.move(old, new) }
                    store.changed(old)
                    store.changed(new)
                    say(250, "Renamed")
                }
                else -> say(502, "Not supported")
            }
        }

        private fun login(password: String) {
            if (blocked(peer)) { say(421, "Too many wrong passwords. Wait 5 minutes"); throw IOException() }
            fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
            if (same(user.lowercase(Locale.US), config.user.lowercase(Locale.US)) and same(password, config.password)) {
                fails.remove(peer)
                inside = true
                return say(230, "Welcome")
            }
            failed(peer)
            sleep(700)
            say(530, "Wrong name or password")
        }

        // Folders and names

        private fun share(p: List<String>) = config.shares.run { firstOrNull { it.name == p[0] } ?: firstOrNull { it.name.equals(p[0], true) } }

        /** The place on the phone, or null for the top, which only lists the shared folders. */
        private fun real(p: List<String>): String? {
            if (p.isEmpty()) return null
            if (p.any { '\u0000' in it }) throw Refused(553, "That name can't be used")
            val s = share(p) ?: throw Refused(550, "Not found")
            return (listOf(s.path) + p.drop(1)).joinToString("/")
        }

        private fun canWrite(p: List<String>) = p.isNotEmpty() && share(p)?.readOnly == false

        private fun writable(p: List<String>): String {
            if (p.size < 2) throw Refused(553, "Shared folders are chosen on the phone")
            val r = real(p)!!
            if (!canWrite(p)) throw Refused(550, "This folder is read only")
            return r
        }

        private fun need(p: List<String>): Entry {
            val r = real(p) ?: return Entry("/", true, 0, 0)
            return tried { store.stat(r) } ?: throw Refused(550, "Not found")
        }

        private fun <T> tried(block: () -> T): T = try { block() } catch (e: Refused) { throw e } catch (e: Exception) { throw Refused(550, (e.message ?: "That didn't work").lineSequence().first()) }

        private fun go(p: List<String>) {
            if (!need(p).folder) throw Refused(550, "That isn't a folder")
            at = p
            say(250, "OK")
        }

        private fun inFolder(p: List<String>): List<Pair<Entry, String>> {
            // A name with a line break would forge other lines
            val r = real(p) ?: return config.shares.mapNotNull { s -> runCatching { store.stat(s.path) }.getOrNull()?.takeIf { it.folder }?.let { it to s.name } }
            return tried { store.list(r) }.sortedBy { it.name.lowercase() }.map { it to it.name }.filter { (_, n) -> n.none { it == '\r' || it == '\n' } }
        }

        private fun lines(arg: String, facts: Boolean): List<String> {
            val p = resolve(at, arg)
            val now = System.currentTimeMillis()
            fun line(e: Entry, name: String, ro: Boolean) = if (facts) factLine(e, name, ro) else listLine(e, name, ro, now)
            val e = need(p)
            if (!e.folder) { if (facts) throw Refused(501, "That isn't a folder"); return listOf(line(e, p.last(), !canWrite(p))) }
            return inFolder(p).map { (f, name) -> line(f, name, !canWrite(p + name)) }
        }

        private fun remove(p: List<String>, folder: Boolean) {
            val target = writable(p)
            if (need(p).folder != folder) throw Refused(550, if (folder) "That isn't a folder" else "That is a folder")
            tried { store.remove(target) }
            store.changed(target)
            say(250, "Deleted")
        }

        private fun time(p: List<String>, t: Long) {
            val target = writable(p)
            need(p)
            tried { store.setTime(target, t) }
            say(213, "Modify=${ftpTime(t)}; /${p.joinToString("/")}")
        }

        // The second connection, for lists and files

        private fun drop() { runCatching { passive?.close() }; passive = null; active = null }

        private fun listen(): Int {
            drop()
            return ServerSocket(0, 1, control.localAddress).also { it.soTimeout = CONNECT; passive = it }.localPort
        }

        private fun connectTo(a: InetSocketAddress?) {
            drop()
            // Only back to the client itself, or this could be used to reach other computers
            if (a == null || a.address != peer || a.port < 1024) throw Refused(501, "That address isn't allowed")
            active = a
            say(200, "OK")
        }

        private fun connect(): Socket {
            try {
                passive?.let { door ->
                    while (true) {
                        val s = door.accept()
                        if (s.inetAddress == peer) return s
                        s.close()
                    }
                }
                active?.let { a -> return Socket().apply { bind(InetSocketAddress(control.localAddress, 0)); connect(a, CONNECT) } }
            } catch (e: IOException) {
                throw Refused(425, "The data connection couldn't be opened")
            } finally {
                drop()
            }
            throw Refused(425, "Send PASV or PORT first")
        }

        private fun transfer(move: (Socket) -> Unit) = transfer({ null }) { s, _ -> move(s) }

        private fun <T : java.io.Closeable?> transfer(open: () -> T, move: (Socket, T) -> Unit) {
            if (passive == null && active == null) throw Refused(425, "Send PASV or PORT first")
            say(150, "Here it comes")
            val s = connect()
            data = s
            try {
                s.soTimeout = STALLED
                val file = open()
                try {
                    move(s, file)
                } finally {
                    file?.close()
                }
                // Tells the client this is the end, and waits until it has everything
                s.close()
            } catch (e: Refused) {
                throw e
            } catch (e: IOException) {
                if (control.isClosed) throw e
                throw Refused(426, "The transfer stopped: ${e.message?.lineSequence()?.first()}")
            } finally {
                runCatching { s.close() }
                data = null
            }
            say(226, "Done")
        }

        private fun text(make: () -> List<String>) {
            val all = try { make() } catch (e: Refused) { drop(); throw e }
            transfer { s -> s.getOutputStream().buffered(1 shl 16).run { all.forEach { write((it + "\r\n").toByteArray()) }; flush() } }
        }

        private fun copy(input: InputStream, to: OutputStream) {
            val b = ByteArray(1 shl 18)
            while (true) { val n = input.read(b); if (n < 0) break; to.write(b, 0, n) }
            to.flush()
        }
    }

    private companion object {
        const val MOST = 20
        const val TRIES = 6
        const val PAUSE = 300_000_000_000L
        const val IDLE = 600_000
        const val CONNECT = 15_000
        const val STALLED = 60_000
        /** These may come between REST and the transfer it is for. */
        val LINKS = setOf("PASV", "EPSV", "PORT", "EPRT", "TYPE", "NOOP")
    }
}
