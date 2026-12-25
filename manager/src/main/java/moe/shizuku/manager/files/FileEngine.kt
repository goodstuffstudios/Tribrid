package moe.shizuku.manager.files

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicBoolean

data class Entry(val path: String, val folder: Boolean, val size: Long, val time: Long) {
    val name get() = path.substringAfterLast('/')
}

/** A folder with everything below it. */
data class Folder(val path: String, val size: Long, val files: Int)

/** The largest files, and every app installer whatever its size. */
data class Scan(val folders: List<Folder>, val big: List<Entry>, val installers: List<Entry>)

private val INSTALLER = setOf("apk", "apks", "apkm", "xapk")

enum class Op { COPY, MOVE, DELETE }
enum class Conflict { KEEP_BOTH, REPLACE, SKIP }

data class Progress(
    val op: Op = Op.COPY, val running: Boolean = false, val current: String = "",
    val doneBytes: Long = 0, val totalBytes: Long = 0, val done: Int = 0, val total: Int = 0,
    val skipped: Int = 0, val failed: Int = 0, val firstError: String? = null, val cancelled: Boolean = false,
)

private const val PART = ".tribrid-part-"

/** "/storage/emulated/0" or "/storage/1234-ABCD" for a path inside it, else null. */
fun volumeOf(path: String): String? =
    Regex("^/storage/(emulated/\\d+|[^/]+)(?=/|$)").find(path)?.value?.takeIf { it != "/storage/emulated" && it != "/storage/self" }

/** Why this path must not be deleted, moved or renamed. Copying it is fine. */
fun protection(path: String, volume: String): String? {
    val inside = path.removePrefix(volume).trim('/').lowercase().split('/').filter { it.isNotEmpty() }
    return when {
        inside.isEmpty() -> "This is a whole storage, not a folder"
        inside[0] == ".android_secure" -> "This holds the apps you moved to the card. Without it they stop working"
        inside[0] == "android" && (inside.size == 1 || inside.size == 2 && inside[1] in setOf("data", "obb", "media")) -> "Apps keep their files here"
        else -> null
    }
}

/** "photo.jpg" -> "photo (1).jpg", skipping names already taken. */
fun freeName(name: String, folder: Boolean, taken: (String) -> Boolean): String {
    if (!taken(name)) return name
    val dot = if (folder) -1 else name.lastIndexOf('.').takeIf { it > 0 } ?: -1
    val (base, ext) = if (dot < 0) name to "" else name.substring(0, dot) to name.substring(dot)
    return generateSequence(1) { it + 1 }.map { "$base ($it)$ext" }.first { !taken(it) }
}

/**
 * File work, independent of who runs it: the Shizuku service's identity, or this app itself.
 * An original is only removed after its copy is complete, on disk and the right size.
 */
class FileEngine(private val volume: (String) -> String? = ::volumeOf) {
    @Volatile var progress = Progress()
        private set
    private val busy = AtomicBoolean()
    @Volatile private var stop = false

    private class Cancelled : IOException()

    fun list(path: String): List<Entry> =
        (File(path).listFiles() ?: throw IOException(if (File(path).exists()) "This folder can't be opened" else "This folder is gone"))
            .filter { !it.name.startsWith(PART) }.map(::entry)

    /** Names containing [query], in this folder and below. */
    fun search(path: String, query: String, limit: Int = 500): List<Entry> {
        val found = ArrayList<Entry>()
        val queue = ArrayDeque(listOf(File(path)))
        while (queue.isNotEmpty() && found.size < limit) {
            for (f in queue.removeFirst().listFiles().orEmpty()) {
                if (f.name.contains(query, true) && found.size < limit) found += entry(f)
                if (f.isDirectory && !isLink(f)) queue += f
            }
        }
        return found
    }

    /** Adds up every file below [path]. Returns folders of [worth] bytes or more, and the largest files. */
    fun scan(path: String, worth: Long = 1_000_000, most: Int = 200): Scan {
        val folders = ArrayList<Folder>()
        val big = PriorityQueue<Entry>(compareBy { it.size })
        val installers = ArrayList<Entry>()
        fun walk(f: File): Folder {
            var size = 0L
            var files = 0
            val at = f.path.replace('\\', '/')
            for (child in f.listFiles().orEmpty()) {
                if (child.isDirectory) {
                    if (!isLink(child)) walk(child).let { size += it.size; files += it.files }
                } else {
                    val e = Entry("$at/${child.name}", false, child.length(), 0)
                    size += e.size
                    files++
                    if (e.name.substringAfterLast('.', "").lowercase() in INSTALLER) installers += e
                    if (e.size >= worth) { big += e; if (big.size > most) big.poll() }
                }
            }
            return Folder(at, size, files).also { if (size >= worth || f.path == path) folders += it }
        }
        if (File(path).listFiles() == null) throw IOException("This storage can't be read")
        walk(File(path))
        // Dates are only looked up for what is shown
        fun List<Entry>.dated() = sortedByDescending { it.size }.map { it.copy(time = File(it.path).lastModified()) }
        return Scan(folders, big.toList().dated(), installers.dated())
    }

    private fun entry(f: File): Entry {
        val folder = f.isDirectory
        return Entry(f.path.replace('\\', '/'), folder, if (folder) 0 else f.length(), f.lastModified())
    }

    fun makeFolder(parent: String, name: String): String? {
        val f = File(parent, name.trim())
        return badName(name) ?: blockedTarget(parent) ?: when {
            f.exists() -> "That name is already used here"
            f.mkdir() -> null
            else -> "Couldn't create it. The card may not allow that name"
        }
    }

    fun rename(path: String, name: String): String? {
        val from = File(path)
        val to = File(from.parentFile, name.trim())
        return badName(name) ?: blocked(path) ?: when {
            to.name == from.name -> null
            // Cards ignore case, so "a" and "A" are the same file there
            to.exists() && !to.name.equals(from.name, true) -> "That name is already used here"
            from.renameTo(to) -> null
            else -> "Couldn't rename it. The card may not allow that name"
        }
    }

    private fun badName(name: String) = name.trim().let {
        if (it.isEmpty() || it == "." || it == ".." || '/' in it || '\u0000' in it) "That name can't be used" else null
    }

    private fun blocked(path: String): String? {
        val p = File(path).canonicalPath.replace('\\', '/')
        val v = volume(p) ?: return "Tribrid only changes files in shared storage"
        return protection(p, v)
    }

    private fun blockedTarget(folder: String): String? {
        val p = File(folder).canonicalPath.replace('\\', '/')
        val v = volume(p) ?: return "Tribrid only changes files in shared storage"
        return if (p.removePrefix(v).trim('/').substringBefore('/').equals(".android_secure", true)) protection(p, v) else null
    }

    /** Null if a file may be made or changed at [path]. */
    fun whyNotWrite(path: String): String? {
        val f = File(path)
        return badName(f.name) ?: blocked(path) ?: blockedTarget(f.parent ?: return "That name can't be used") ?: if (f.isDirectory) "A folder has that name" else null
    }

    /** One file or an empty folder. */
    fun remove(path: String): String? {
        val f = File(path)
        return blocked(path) ?: when {
            f.delete() -> null
            !f.exists() -> "Not found"
            f.isDirectory && !f.list().isNullOrEmpty() -> "The folder isn't empty"
            else -> "It couldn't be deleted"
        }
    }

    /** Within one storage. Never replaces anything. */
    fun moveTo(from: String, to: String): String? {
        val f = File(from)
        val t = File(to)
        if (f.parent == t.parent) return rename(from, t.name)
        return blocked(from) ?: badName(t.name) ?: blocked(to) ?: blockedTarget(t.parent!!) ?: when {
            t.exists() -> "That name is already used there"
            t.parentFile?.isDirectory != true -> "That folder isn't there"
            f.renameTo(t) -> null
            else -> "It couldn't be moved. Between the phone and a card, copy it instead"
        }
    }

    fun cancel() { stop = true }

    /** Starts in the background. Returns null if it started, otherwise why not. */
    fun start(op: Op, from: List<String>, to: String?, conflict: Conflict): String? {
        if (op != Op.COPY) from.forEach { p -> blocked(p)?.let { return "${File(p).name}: $it" } }
        if (op != Op.DELETE) {
            blockedTarget(to!!)?.let { return it }
            if (!File(to).isDirectory) return "The destination is gone"
            val dest = File(to).canonicalPath + File.separator
            from.forEach { p -> if (File(p).isDirectory && dest.startsWith(File(p).canonicalPath + File.separator)) return "A folder can't go inside itself" }
        }
        if (!busy.compareAndSet(false, true)) return "Wait for the current job to finish"
        stop = false
        progress = Progress(op, running = true)
        Thread({ work(op, from.map(::File), to?.let(::File), conflict) }, "files").start()
        return null
    }

    private fun work(op: Op, from: List<File>, to: File?, conflict: Conflict) {
        try {
            val instant = op == Op.MOVE && from.all { volume(it.canonicalPath.replace('\\', '/')) == volume(to!!.canonicalPath.replace('\\', '/')) }
            if (!instant) from.forEach(::measure)
            else progress = progress.copy(total = from.size)
            if (op != Op.DELETE && !instant && progress.totalBytes > to!!.usableSpace) throw IOException("Not enough space at the destination")
            for (f in from) {
                if (op == Op.DELETE) delete(f) else transfer(f, to!!, op == Op.MOVE, conflict)
                if (instant) progress = progress.copy(done = progress.done + 1)
            }
        } catch (e: Cancelled) {
            progress = progress.copy(cancelled = true)
        } catch (e: Exception) {
            fail(null, e)
        } finally {
            progress = progress.copy(running = false)
            busy.set(false)
        }
    }

    private fun checkStop() { if (stop) throw Cancelled() }

    private fun fail(f: File?, e: Exception) {
        val why = e.message ?: e.javaClass.simpleName
        progress = progress.copy(failed = progress.failed + 1, firstError = progress.firstError ?: if (f == null) why else "${f.name}: $why")
    }

    private fun measure(f: File) {
        checkStop()
        if (f.isDirectory && !isLink(f)) f.listFiles().orEmpty().forEach(::measure)
        else progress = progress.copy(total = progress.total + 1, totalBytes = progress.totalBytes + f.length())
    }

    private fun isLink(f: File): Boolean = runCatching {
        !File(f.absoluteFile.parentFile!!.canonicalFile, f.name).path.equals(f.canonicalPath, true)
    }.getOrDefault(true)

    private fun delete(f: File) {
        checkStop()
        progress = progress.copy(current = f.name)
        val folder = f.isDirectory && !isLink(f)
        if (folder) f.listFiles().orEmpty().forEach(::delete)
        val size = if (folder) 0 else f.length()
        if (!f.delete() && f.exists()) {
            // A folder that kept something was already counted for what is inside it
            if (!folder || f.list().isNullOrEmpty()) fail(f, IOException("couldn't be deleted"))
        } else if (!folder) progress = progress.copy(done = progress.done + 1, doneBytes = progress.doneBytes + size)
    }

    private fun transfer(src: File, parent: File, move: Boolean, conflict: Conflict) {
        checkStop()
        progress = progress.copy(current = src.name)
        if (isLink(src)) return fail(src, IOException("is a link, so it was left alone"))
        val folder = src.isDirectory
        var target = File(parent, src.name)
        if (target.exists()) {
            val same = target.canonicalPath == src.canonicalPath
            if (same && move) return
            if (same || conflict == Conflict.KEEP_BOTH) target = File(parent, freeName(src.name, folder) { File(parent, it).exists() })
            else if (conflict == Conflict.SKIP && !folder) { progress = progress.copy(skipped = progress.skipped + 1); return }
            else if (folder != target.isDirectory) return fail(src, IOException("a ${if (folder) "file" else "folder"} with this name is in the way"))
        }
        // Within one storage a move is just a rename
        if (move && (!folder || !target.exists()) && src.renameTo(target)) return
        if (folder) {
            if (!target.isDirectory && !target.mkdir()) return fail(src, IOException("the folder couldn't be created"))
            val inside = src.listFiles() ?: return fail(src, IOException("can't be opened"))
            inside.forEach { transfer(it, target, move, conflict) }
            if (move) src.delete() // only succeeds once it is empty
            return
        }
        try {
            copy(src, target)
            if (move && !src.delete()) throw IOException("was copied, but the original couldn't be removed")
            progress = progress.copy(done = progress.done + 1)
        } catch (e: Cancelled) {
            throw e
        } catch (e: IOException) {
            fail(src, e)
        }
    }

    private fun copy(src: File, target: File) {
        val part = File(target.parentFile, PART + System.nanoTime())
        try {
            val size = src.length()
            FileInputStream(src).use { input ->
                FileOutputStream(part).use { out ->
                    val buffer = ByteArray(1 shl 18)
                    while (true) {
                        checkStop()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        progress = progress.copy(doneBytes = progress.doneBytes + n)
                    }
                    out.fd.sync()
                }
            }
            if (part.length() != size || src.length() != size) throw IOException("changed while it was being copied")
            part.setLastModified(src.lastModified())
            if (!part.renameTo(target)) {
                if (!target.exists() || !target.delete() || !part.renameTo(target)) throw IOException("couldn't be saved under that name")
            }
        } finally {
            part.delete() // gone already if all went well
        }
    }
}
