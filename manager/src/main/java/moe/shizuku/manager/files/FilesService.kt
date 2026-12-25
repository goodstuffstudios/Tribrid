package moe.shizuku.manager.files

import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import java.io.DataOutputStream
import java.io.File
import kotlin.system.exitProcess

/** Runs [FileEngine] either in its own process as the Shizuku service's identity, or inside the app. */
@Keep
class FilesService @Keep constructor() : IFiles.Stub() {
    private val engine = FileEngine()

    override fun destroy() = exitProcess(0)

    override fun list(path: String, query: String?) = stream({ if (query.isNullOrBlank()) engine.list(path) else engine.search(path, query) }) { it.writeEntries(this) }

    override fun scan(path: String) = stream({ engine.scan(path) }) { (folders, big, installers) ->
        writeInt(folders.size)
        for (f in folders) { writeUTF(f.path); writeLong(f.size); writeInt(f.files) }
        big.writeEntries(this)
        installers.writeEntries(this)
    }

    private fun List<Entry>.writeEntries(out: DataOutputStream) {
        out.writeInt(size)
        for (e in this) { out.writeUTF(e.path); out.writeBoolean(e.folder); out.writeLong(e.size); out.writeLong(e.time) }
    }

    /** An error message, empty if all is well, then the result. */
    private fun <T> stream(work: () -> T, send: DataOutputStream.(T) -> Unit): ParcelFileDescriptor {
        val (read, write) = ParcelFileDescriptor.createPipe()
        Thread {
            runCatching {
                DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(write).buffered()).use { out ->
                    val result = runCatching(work)
                    out.writeUTF(result.exceptionOrNull()?.let { it.message ?: "Couldn't read this folder" } ?: "")
                    result.onSuccess { out.send(it) }
                }
            }
        }.start()
        return read
    }

    override fun open(path: String): ParcelFileDescriptor = ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
    override fun makeFolder(parent: String, name: String) = engine.makeFolder(parent, name)
    override fun rename(path: String, name: String) = engine.rename(path, name)
    override fun start(op: Int, from: List<String>, to: String?, conflict: Int) = engine.start(Op.entries[op], from, to, Conflict.entries[conflict])
    override fun cancel() = engine.cancel()
    override fun stat(path: String) = File(path).takeIf { it.exists() }?.let { longArrayOf(if (it.isDirectory) 1 else 0, if (it.isDirectory) 0 else it.length(), it.lastModified()) }
    override fun whyNotWrite(path: String) = engine.whyNotWrite(path)
    override fun remove(path: String) = engine.remove(path)
    override fun moveTo(from: String, to: String) = engine.moveTo(from, to)
    override fun setTime(path: String, time: Long) = engine.whyNotWrite(path) == null && File(path).setLastModified(time)

    override fun write(path: String, from: Long): ParcelFileDescriptor? {
        if (engine.whyNotWrite(path) != null) return null
        val fd = ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or if (from == 0L) ParcelFileDescriptor.MODE_TRUNCATE else 0)
        try {
            if (from > 0) {
                check(from <= fd.statSize) { "The file is shorter than that" }
                // What was after this point belonged to the attempt that failed
                android.system.Os.ftruncate(fd.fileDescriptor, from)
            }
            if (from != 0L) android.system.Os.lseek(fd.fileDescriptor, 0, android.system.OsConstants.SEEK_END)
        } catch (e: Exception) {
            fd.close()
            throw IllegalStateException(e.message)
        }
        return fd
    }
    override fun isFolder(path: String) = File(path).isDirectory

    override fun status() = engine.progress.run {
        Bundle().also {
            it.putInt("op", op.ordinal); it.putBoolean("running", running); it.putString("current", current)
            it.putLong("doneBytes", doneBytes); it.putLong("totalBytes", totalBytes); it.putInt("done", done); it.putInt("total", total)
            it.putInt("skipped", skipped); it.putInt("failed", failed); it.putString("error", firstError); it.putBoolean("cancelled", cancelled)
        }
    }
}

fun progressOf(b: Bundle) = Progress(
    Op.entries[b.getInt("op")], b.getBoolean("running"), b.getString("current").orEmpty(), b.getLong("doneBytes"), b.getLong("totalBytes"),
    b.getInt("done"), b.getInt("total"), b.getInt("skipped"), b.getInt("failed"), b.getString("error"), b.getBoolean("cancelled"),
)
