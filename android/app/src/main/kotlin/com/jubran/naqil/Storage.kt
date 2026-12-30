package com.jubran.naqil

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.jubran.naqil.core.Failure
import com.jubran.naqil.core.FileInfo
import com.jubran.naqil.core.FileSink
import com.jubran.naqil.core.NaqilException
import com.jubran.naqil.core.OutgoingFile
import java.io.IOException
import java.io.OutputStream

data class SavedFile(val uri: Uri, val name: String, val size: Long, val mime: String) {
    val isApp get() = mime == "application/vnd.android.package-archive"
}

private val collection: Uri get() = MediaStore.Downloads.EXTERNAL_CONTENT_URI
private val folder = Environment.DIRECTORY_DOWNLOADS + "/Naqil"

/** Saves received files in Download/Naqil. Other apps see a file only once it is complete. */
class DownloadsSink(private val resolver: ContentResolver) : FileSink {
    /** The finished files, in order. */
    val saved = mutableListOf<SavedFile>()
    private var uri: Uri? = null
    private var info: FileInfo? = null
    private var stream: OutputStream? = null

    override fun begin(file: FileInfo) = saving {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mimeOf(file.name))
            put(MediaStore.Downloads.RELATIVE_PATH, folder)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val target = resolver.insert(collection, values) ?: throw IOException("insert")
        uri = target
        info = file
        stream = resolver.openOutputStream(target) ?: throw IOException("open")
    }

    override fun write(bytes: ByteArray, offset: Int, count: Int) = saving { stream!!.write(bytes, offset, count) }

    override fun finish() = saving {
        stream?.close()
        stream = null
        resolver.update(uri!!, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        // The system renames a file whose name is taken.
        val name = runCatching {
            resolver.query(uri!!, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: info!!.name
        saved += SavedFile(uri!!, name, info!!.size, mimeOf(name))
        uri = null
    }

    override fun abort() {
        runCatching { stream?.close() }
        uri?.let { runCatching { resolver.delete(it, null, null) } }
        stream = null
        uri = null
    }

    private fun saving(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            throw NaqilException(Failure.NO_SPACE, e)
        }
    }
}

object Storage {
    fun freeSpace(): Long = runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(Long.MAX_VALUE)

    /** The files this app received, newest first. */
    fun received(context: Context): List<SavedFile> = runCatching {
        val columns = arrayOf(
            MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME,
            MediaStore.Downloads.SIZE, MediaStore.Downloads.MIME_TYPE,
        )
        context.contentResolver.query(
            collection, columns, "${MediaStore.Downloads.RELATIVE_PATH} = ?", arrayOf("$folder/"),
            "${MediaStore.Downloads._ID} DESC",
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1) ?: continue
                    add(SavedFile(ContentUris.withAppendedId(collection, cursor.getLong(0)), name, cursor.getLong(2), cursor.getString(3) ?: mimeOf(name)))
                }
            }
        }
    }.getOrNull().orEmpty()

    fun delete(context: Context, file: SavedFile) {
        runCatching { context.contentResolver.delete(file.uri, null, null) }
    }

    /** Null when the file cannot be read. Slow: call it off the main thread. */
    fun outgoing(context: Context, uri: Uri): OutgoingFile? = runCatching {
        val resolver = context.contentResolver
        var name: String? = null
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) {
                name = it.getString(0)
                if (!it.isNull(1)) size = it.getLong(1)
            }
        }
        // The file itself knows better than the provider's table.
        runCatching { resolver.openAssetFileDescriptor(uri, "r")?.use { if (it.length >= 0) size = it.length } }
        if (size < 0) {
            size = resolver.openInputStream(uri)!!.use { stream ->
                val buffer = ByteArray(1 shl 16)
                var total = 0L
                while (true) { val count = stream.read(buffer); if (count < 0) break; total += count }
                total
            }
        }
        var label = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        if ('.' !in label) {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(resolver.getType(uri))?.let { label = "$label.$it" }
        }
        OutgoingFile(label, size) { resolver.openInputStream(uri) ?: throw IOException("open") }
    }.getOrNull()

    private fun mimeOfExtension(extension: String) = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.lowercase())
    fun mimeOf(name: String): String = mimeOfExtension(name.substringAfterLast('.', "")) ?: "application/octet-stream"
}

private fun mimeOf(name: String) = Storage.mimeOf(name)
