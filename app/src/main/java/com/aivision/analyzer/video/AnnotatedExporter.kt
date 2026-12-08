package com.aivision.analyzer.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.aivision.analyzer.data.OverlayStyle
import com.aivision.analyzer.render.DetectionFilter
import com.aivision.analyzer.render.HeartPair
import com.aivision.analyzer.render.OverlayRenderer
import com.aivision.core.pipeline.FrameTimeline
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

enum class ExportResolution(val display: String, val shortSide: Int) {
    ORIGINAL("Original", 0), FULL_HD("1080p", 1080), HD("720p", 720)
}

data class ExportRequest(
    val source: File,
    val output: File,
    val width: Int,
    val height: Int,
    val resolution: ExportResolution,
    /** Section to export; endMs 0 means to the end. */
    val startMs: Long,
    val endMs: Long,
    val timeline: FrameTimeline,
    val style: OverlayStyle,
    val filter: DetectionFilter,
    val hearts: List<HeartPair>
)

/**
 * Writes a new MP4 with the annotations burnt in. The source file is only read. Frame timestamps and audio are
 * carried over by Media3 Transformer, so the original frame rate is kept where the phone's encoder allows.
 */
@androidx.annotation.OptIn(UnstableApi::class)
object AnnotatedExporter {
    private class AnnotationOverlay(private val request: ExportRequest) : BitmapOverlay() {
        private val renderer = OverlayRenderer()
        private var bitmap: Bitmap? = null
        private var origin = Long.MIN_VALUE

        /** Media time of the first frame in the exported section. */
        private val firstFrameMs = request.timeline.frames.firstOrNull()?.timeMs?.coerceAtLeast(request.startMs)
            ?: request.startMs

        override fun configure(videoSize: Size) {
            super.configure(videoSize)
            bitmap = Bitmap.createBitmap(videoSize.width, videoSize.height, Bitmap.Config.ARGB_8888)
        }

        override fun getBitmap(presentationTimeUs: Long): Bitmap {
            // Effects may see timestamps with an offset, so measure from the first frame delivered.
            if (origin == Long.MIN_VALUE) origin = presentationTimeUs
            val timeMs = firstFrameMs + (presentationTimeUs - origin + 500) / 1000
            val target = bitmap!!
            target.eraseColor(Color.TRANSPARENT)
            request.timeline.at(timeMs)?.let { frame ->
                val canvas = Canvas(target)
                renderer.draw(
                    canvas, RectF(0f, 0f, target.width.toFloat(), target.height.toFloat()),
                    // draw at the true time so trails and hearts move smoothly
                    frame.copy(timeMs = timeMs), request.style, request.filter, request.timeline, hearts = request.hearts
                )
            }
            return target
        }
    }

    /** Output size with the requested short side, preserving the aspect ratio, never enlarging past the source. */
    fun outputSize(width: Int, height: Int, resolution: ExportResolution): Pair<Int, Int> {
        val scale = if (resolution.shortSide == 0) 1f else resolution.shortSide.toFloat() / min(width, height)
        fun even(v: Float) = (v / 2).roundToInt() * 2
        return even(width * scale) to even(height * scale)
    }

    suspend fun export(context: Context, request: ExportRequest, progress: (Float) -> Unit) = withContext(Dispatchers.Main) {
        request.output.delete()
        val effects = ArrayList<Effect>()
        if (request.resolution != ExportResolution.ORIGINAL) {
            val (w, h) = outputSize(request.width, request.height, request.resolution)
            effects.add(Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_SCALE_TO_FIT))
        }
        effects.add(OverlayEffect(listOf(AnnotationOverlay(request))))

        val clipping = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(request.startMs)
        if (request.endMs > 0) clipping.setEndPositionMs(request.endMs + 1)
        val item = EditedMediaItem.Builder(
            MediaItem.Builder()
                .setUri(android.net.Uri.fromFile(request.source))
                .setClippingConfiguration(clipping.build())
                .build()
        ).setEffects(Effects(emptyList(), effects)).build()
        val composition = Composition.Builder(EditedMediaItemSequence(listOf(item)))
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()

        val finished = CompletableDeferred<Unit>()
        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    finished.complete(Unit)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    finished.completeExceptionally(
                        IllegalStateException(
                            "Export failed (${exportException.errorCodeName}). Try 720p if this phone cannot encode the original size.",
                            exportException
                        )
                    )
                }
            })
            .build()
        var done = false
        try {
            transformer.start(composition, request.output.path)
            val holder = ProgressHolder()
            while (!finished.isCompleted) {
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) progress(holder.progress / 100f)
                delay(300)
            }
            finished.await()
            done = true
            progress(1f)
        } finally {
            if (!done) {
                runCatching { transformer.cancel() }
                request.output.delete()
            }
        }
    }
}
