package com.aivision.analyzer.data

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.aivision.analyzer.video.VideoProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/** Keeps its own copy of each original in private storage; the user's file is never modified. */
class VideoImporter(private val context: Context, private val repository: Repository, private val directory: File) {
    private fun safeName(name: String): String =
        name.replace(Regex("[^\\p{L}\\p{N} ._()-]"), "_").trimStart('.').takeLast(80).ifBlank { "video.mp4" }

    fun newFile(name: String): File = File(directory, "${System.currentTimeMillis()}-${safeName(name)}")

    suspend fun import(uri: Uri, progress: (Float) -> Unit): Long = withContext(Dispatchers.IO) {
        var name = "video.mp4"
        var size = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val n = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val s = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (n >= 0) name = cursor.getString(n) ?: name
                if (s >= 0 && !cursor.isNull(s)) size = cursor.getLong(s)
            }
        }
        val free = StatFs(directory.path).availableBytes
        check(size < 0 || size < free - 100_000_000) { "Not enough free storage to copy this video." }

        val target = newFile(name)
        try {
            val input = requireNotNull(context.contentResolver.openInputStream(uri)) { "The file could not be opened." }
            input.use { source ->
                target.outputStream().use { out ->
                    val buffer = ByteArray(256 * 1024)
                    var copied = 0L
                    while (true) {
                        ensureActive()
                        val n = source.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        copied += n
                        if (size > 0) progress((copied.toFloat() / size).coerceAtMost(1f))
                    }
                }
            }
            register(target, name)
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }

    /** Adds a file that is already inside the app's video folder (for example a new recording). */
    suspend fun register(file: File, name: String): Long = withContext(Dispatchers.IO) {
        val info = VideoProbe.probe(context, file.path)
        repository.dao.insertVideo(
            VideoEntity(
                filename = name,
                filePath = file.path,
                duration = info.durationMs,
                resolution = "${info.uprightWidth}x${info.uprightHeight}",
                uploadDate = System.currentTimeMillis(),
                width = info.uprightWidth,
                height = info.uprightHeight,
                frameRate = info.frameRate
            )
        )
    }
}
