package moe.shizuku.manager.files

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.FileNotFoundException
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.BuildConfig

/** Lets another app read one file that the user opened or shared. Not exported: access is granted per file. */
class FilesProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read only")
        return try {
            runBlocking { Files.open(uri.path!!) }
        } catch (e: Exception) {
            throw FileNotFoundException(e.message)
        }
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor {
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            addRow(columns.map {
                when (it) {
                    OpenableColumns.DISPLAY_NAME -> uri.lastPathSegment
                    OpenableColumns.SIZE -> runCatching { openFile(uri, "r").use { fd -> fd.statSize } }.getOrNull()
                    else -> null
                }
            })
        }
    }

    override fun getType(uri: Uri) = mimeOf(uri.path!!)
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0

    companion object {
        fun uri(path: String): Uri = Uri.Builder().scheme("content").authority("${BuildConfig.APPLICATION_ID}.files").path(path).build()
        fun mimeOf(path: String) =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(path.substringAfterLast('/').substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
    }
}
