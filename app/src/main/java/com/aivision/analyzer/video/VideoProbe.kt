package com.aivision.analyzer.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.MediaExtractorCompat

data class VideoInfo(
    val width: Int,
    val height: Int,
    val rotation: Int,
    val durationMs: Long,
    val frameRate: Float,
    val mime: String
) {
    val uprightWidth get() = if (rotation == 90 || rotation == 270) height else width
    val uprightHeight get() = if (rotation == 90 || rotation == 270) width else height
}

/** Index of the first video track, or -1. */
@androidx.annotation.OptIn(UnstableApi::class)
fun MediaExtractorCompat.videoTrack(): Int =
    (0 until trackCount).firstOrNull { getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true } ?: -1

fun MediaFormat.int(key: String, fallback: Int): Int =
    if (containsKey(key)) runCatching { getInteger(key) }.getOrElse { fallback } else fallback

@androidx.annotation.OptIn(UnstableApi::class)
object VideoProbe {
    fun probe(context: Context, path: String): VideoInfo {
        val extractor = MediaExtractorCompat(context)
        try {
            extractor.setDataSource(path)
            val track = extractor.videoTrack()
            require(track >= 0) { "This file has no video track that can be read." }
            val format = extractor.getTrackFormat(track)
            var width = format.int(MediaFormat.KEY_WIDTH, 0)
            var height = format.int(MediaFormat.KEY_HEIGHT, 0)
            var rotation = format.int("rotation-degrees", -1)
            var duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L
            var rate = runCatching { format.getFloat(MediaFormat.KEY_FRAME_RATE) }
                .getOrElse { format.int(MediaFormat.KEY_FRAME_RATE, 0).toFloat() }

            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(path)
                fun meta(key: Int) = retriever.extractMetadata(key)
                if (rotation < 0) rotation = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                if (duration <= 0) duration = meta(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                if (width <= 0) width = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                if (height <= 0) height = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                if (rate <= 0f) {
                    val count = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ?: 0
                    if (count > 0 && duration > 0) rate = count * 1000f / duration
                }
            } catch (_: RuntimeException) {
                // Some containers (AVI) are readable by the extractor but not by the retriever.
            } finally {
                retriever.release()
            }
            require(width > 0 && height > 0) { "Could not read the video size." }
            return VideoInfo(
                width, height, rotation.coerceAtLeast(0), duration,
                if (rate > 0) rate else 30f, format.getString(MediaFormat.KEY_MIME) ?: ""
            )
        } finally {
            extractor.release()
        }
    }

    fun thumbnail(path: String, timeMs: Long = 0, maxSide: Int = 640): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            retriever.getScaledFrameAtTime(timeMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxSide, maxSide)
        } catch (_: RuntimeException) {
            null
        } finally {
            retriever.release()
        }
    }
}
