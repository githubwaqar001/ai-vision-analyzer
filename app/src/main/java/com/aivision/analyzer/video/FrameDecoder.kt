package com.aivision.analyzer.video

import android.content.Context
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.MediaExtractorCompat
import com.aivision.core.model.RgbFrame
import com.aivision.core.video.YuvConverter
import com.aivision.core.video.YuvPlane
import java.nio.ByteBuffer

/** A decoded picture that is only converted to RGB if somebody asks for it. */
fun interface LazyFrame {
    fun toRgb(): RgbFrame
}

/**
 * Streams a video through the hardware decoder one frame at a time; the video is never held in memory.
 * Every decoded frame in the requested range is handed to the caller, in presentation order.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class FrameDecoder(private val context: Context, private val path: String, private val maxLongSide: Int) {
    private var yBuffer = ByteArray(0)
    private var uBuffer = ByteArray(0)
    private var vBuffer = ByteArray(0)
    private var pixels: IntArray? = null

    /**
     * @param onFrame returns false to stop. The frame is only valid during the call.
     */
    fun decode(startMs: Long, endMs: Long, onFrame: (timeMs: Long, frame: LazyFrame) -> Boolean) {
        val info = VideoProbe.probe(context, path)
        val extractor = MediaExtractorCompat(context)
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(path)
            val track = extractor.videoTrack()
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            if (startMs > 0) extractor.seekTo(startMs * 1000, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)

            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            codec = try {
                MediaCodec.createDecoderByType(mime)
            } catch (e: Exception) {
                throw IllegalStateException("This phone has no decoder for $mime video.", e)
            }
            codec.configure(format, null, null, 0)
            codec.start()

            val buffer = MediaCodec.BufferInfo()
            var inputDone = false
            var outputFormat: MediaFormat = codec.outputFormat
            var idle = 0
            while (true) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(5_000)
                    if (index >= 0) {
                        val input = codec.getInputBuffer(index)!!
                        val size = extractor.readSampleData(input, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(buffer, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    outputFormat = codec.outputFormat
                    continue
                }
                if (index < 0) {
                    // A broken file can leave the decoder silent for ever.
                    if (inputDone && ++idle > 300) break
                    continue
                }
                idle = 0
                val timeMs = buffer.presentationTimeUs / 1000
                val last = buffer.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                var keepGoing = true
                try {
                    if (buffer.size > 0 && timeMs >= startMs && timeMs <= endMs) {
                        keepGoing = onFrame(timeMs, LazyFrame {
                            val image = codec.getOutputImage(index)
                                ?: throw IllegalStateException("The decoder did not provide a readable picture.")
                            image.use { convert(it, outputFormat, info.rotation) }
                        })
                    }
                } finally {
                    codec.releaseOutputBuffer(index, false)
                }
                if (!keepGoing || last || timeMs > endMs) break
            }
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
        }
    }

    private fun convert(image: Image, format: MediaFormat, rotation: Int): RgbFrame {
        // 10-bit HDR output stores each sample in two bytes; keep the high one.
        val tenBit = image.format == ImageFormat.YCBCR_P010
        require(image.format == ImageFormat.YUV_420_888 || tenBit) { "Unsupported picture format ${image.format}" }
        val (y, u, v) = image.planes
        yBuffer = copy(y.buffer, yBuffer)
        uBuffer = copy(u.buffer, uBuffer)
        vBuffer = copy(v.buffer, vBuffer)
        val high = if (tenBit) 1 else 0
        fun plane(data: ByteArray, p: Image.Plane): YuvPlane {
            if (high == 1) System.arraycopy(data, 1, data, 0, p.buffer.limit() - 1)
            return YuvPlane(data, p.rowStride, p.pixelStride)
        }
        val crop = image.cropRect
        val standard = format.int(MediaFormat.KEY_COLOR_STANDARD, if (crop.height() >= 720) MediaFormat.COLOR_STANDARD_BT709 else 0)
        val range = format.int(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
        val frame = YuvConverter.convert(
            plane(yBuffer, y), plane(uBuffer, u), plane(vBuffer, v),
            crop.left, crop.top, crop.width(), crop.height(), rotation, maxLongSide,
            bt709 = standard == MediaFormat.COLOR_STANDARD_BT709,
            fullRange = range == MediaFormat.COLOR_RANGE_FULL,
            reuse = pixels
        )
        pixels = frame.argb
        return frame
    }

    private fun copy(source: ByteBuffer, target: ByteArray): ByteArray {
        val size = source.limit()
        val out = if (target.size >= size) target else ByteArray(size)
        source.position(0)
        source.get(out, 0, size)
        return out
    }
}
