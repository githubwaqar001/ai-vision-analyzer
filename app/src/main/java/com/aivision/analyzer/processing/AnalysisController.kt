package com.aivision.analyzer.processing

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.aivision.analyzer.ai.Acceleration
import com.aivision.analyzer.ai.InferenceFactory
import com.aivision.analyzer.ai.ModelRegistry
import com.aivision.analyzer.data.AnalysisEntity
import com.aivision.analyzer.data.Repository
import com.aivision.analyzer.data.Status
import com.aivision.analyzer.video.FrameDecoder
import com.aivision.core.model.RgbFrame
import com.aivision.core.pipeline.AnalysisPipeline
import com.aivision.core.pipeline.FrameResult
import com.aivision.core.pipeline.PipelineConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

data class ProcessingState(
    val analysisId: Long = 0,
    val status: String = Status.PENDING,
    val progress: Float = 0f,
    val analysed: Int = 0,
    val decoded: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    val framesPerSecond: Float = 0f,
    val remainingMs: Long = -1,
    val message: String = "Preparing…",
    val thermal: String? = null,
    val preview: Bitmap? = null,
    val previewFrame: FrameResult? = null
) {
    val active get() = status == Status.RUNNING || status == Status.PAUSED || status == Status.PENDING
}

/** Runs one analysis at a time. Results are written to the database as they are produced. */
class AnalysisController(
    private val context: Context,
    private val repository: Repository,
    private val registry: ModelRegistry,
    private val inference: InferenceFactory
) {
    private val mutable = MutableStateFlow<ProcessingState?>(null)
    val state: StateFlow<ProcessingState?> = mutable.asStateFlow()

    @Volatile private var pauseRequested = false
    @Volatile private var cancelRequested = false
    @Volatile private var interruptRequested = false

    val busy: Boolean get() = mutable.value?.active == true

    /** Reserves the controller before the service starts so that a second request is rejected. */
    @Synchronized
    fun claim(analysisId: Long): Boolean {
        if (busy) return false
        pauseRequested = false
        cancelRequested = false
        interruptRequested = false
        mutable.value = ProcessingState(analysisId = analysisId)
        return true
    }

    fun pause() {
        pauseRequested = true
    }

    fun resume() {
        pauseRequested = false
    }

    fun cancel() {
        cancelRequested = true
    }

    /** The system is stopping the service; the analysis can be resumed later. */
    fun interrupt() {
        interruptRequested = true
    }

    suspend fun run(analysisId: Long) = withContext(Dispatchers.Default) {
        var analysis = repository.dao.analysis(analysisId)
        if (analysis == null) {
            mutable.value = null
            return@withContext
        }
        try {
            analysis = process(analysis)
        } catch (e: Throwable) {
            Log.e(TAG, "Analysis failed", e)
            val reason = if (e is OutOfMemoryError) "The phone ran out of memory. Try the fast model." else
                e.message ?: e.javaClass.simpleName
            val latest = repository.dao.analysis(analysisId) ?: analysis!!
            repository.dao.updateAnalysis(latest.copy(status = Status.FAILED, lastError = reason))
            mutable.update { it?.copy(status = Status.FAILED, message = reason) }
        }
    }

    private suspend fun process(initial: AnalysisEntity): AnalysisEntity {
        val video = requireNotNull(repository.dao.video(initial.videoId)) { "The video was deleted." }
        val model = requireNotNull(registry.find(initial.modelId)) { "The model used for this analysis is no longer installed." }

        var analysis = initial.copy(status = Status.RUNNING, lastError = null)
        repository.dao.updateAnalysis(analysis)
        mutable.update { it?.copy(status = Status.RUNNING, message = "Loading AI model…") }

        val loaded = inference.detector(model, analysis.inputSize, Acceleration.valueOf(analysis.acceleration))
        val pose = if (analysis.pose) inference.pose() else null
        val motion = if (analysis.cameraCompensation) inference.motion() else null
        try {
            analysis = analysis.copy(inputSize = loaded.inputSize)
            val pipeline = AnalysisPipeline(loaded.detector, motion, pose, PipelineConfig(confidence = analysis.confidence))

            // Continue from what an earlier, interrupted run already saved.
            val saved = repository.frames(analysis.analysisId)
            if (saved.isNotEmpty() && analysis.frameWidth > 0) {
                pipeline.restore(saved, analysis.frameWidth, analysis.frameHeight)
            }
            val resumeAfter = saved.lastOrNull()?.timeMs ?: -1L
            var index = saved.lastOrNull()?.let { it.frameIndex + 1 } ?: 0
            var analysed = saved.size
            // Frames up to the last saved one were all either analysed or skipped on purpose or failed.
            var skipped = (index - analysed - analysis.framesFailed).coerceAtLeast(0)
            var failed = analysis.framesFailed

            val end = if (analysis.endMs > 0) analysis.endMs else Long.MAX_VALUE
            val span = ((if (analysis.endMs > 0) analysis.endMs else video.duration) - analysis.startMs).coerceAtLeast(1)
            val batch = ArrayList<FrameResult>()
            var consecutiveFailures = 0
            var firstError: String? = null
            var activeMs = analysis.processingTime
            var tick = SystemClock.elapsedRealtime()
            var lastFlush = tick
            var lastPreview = 0L
            var sessionFrames = 0
            var sessionMs = 0L
            val thermal = ThermalMonitor(context)

            fun snapshot() = analysis.copy(
                framesProcessed = analysed, framesDecoded = index, framesSkipped = skipped,
                framesFailed = failed, processingTime = activeMs
            )

            fun flush() {
                runBlocking { repository.saveBatch(snapshot(), batch) }
                batch.clear()
                lastFlush = SystemClock.elapsedRealtime()
            }

            val decoder = FrameDecoder(context, video.filePath, maxOf(960, loaded.inputSize))
            mutable.update { it?.copy(message = "Analysing…") }
            decoder.decode(analysis.startMs, end) { timeMs, lazy ->
                if (timeMs <= resumeAfter) return@decode true

                if (pauseRequested && !cancelRequested && !interruptRequested) {
                    activeMs += SystemClock.elapsedRealtime() - tick
                    analysis = analysis.copy(status = Status.PAUSED)
                    flush()
                    mutable.update { it?.copy(status = Status.PAUSED, message = "Paused") }
                    while (pauseRequested && !cancelRequested && !interruptRequested) Thread.sleep(150)
                    analysis = analysis.copy(status = Status.RUNNING)
                    runBlocking { repository.dao.updateAnalysis(snapshot()) }
                    mutable.update { it?.copy(status = Status.RUNNING, message = "Analysing…") }
                    tick = SystemClock.elapsedRealtime()
                }
                if (cancelRequested || interruptRequested) return@decode false

                val advice = thermal.advice()
                if (advice.pauseMs > 0) Thread.sleep(advice.pauseMs)

                val current = index++
                if (current % analysis.frameStride != 0) {
                    skipped++
                    return@decode true
                }
                var frame: RgbFrame? = null
                var result: FrameResult? = null
                try {
                    frame = lazy.toRgb()
                    if (analysis.frameWidth == 0) analysis = analysis.copy(frameWidth = frame.width, frameHeight = frame.height)
                    result = pipeline.process(frame, current, timeMs)
                    batch.add(result)
                    analysed++
                    sessionFrames++
                    consecutiveFailures = 0
                } catch (e: Exception) {
                    // One bad frame is reported, not hidden; a run of them stops the analysis.
                    Log.w(TAG, "Frame $current failed", e)
                    failed++
                    if (firstError == null) firstError = e.message
                    if (++consecutiveFailures >= 15) throw IllegalStateException("Processing failed repeatedly: ${e.message}", e)
                }

                val now = SystemClock.elapsedRealtime()
                activeMs += now - tick
                sessionMs += now - tick
                tick = now
                if (batch.size >= 30 || now - lastFlush > 2000) flush()

                var preview: Bitmap? = null
                if (frame != null && now - lastPreview > 400) {
                    preview = Bitmap.createBitmap(frame.argb, 0, frame.width, frame.width, frame.height, Bitmap.Config.ARGB_8888)
                    lastPreview = now
                }
                val progress = ((timeMs - analysis.startMs).toFloat() / span).coerceIn(0f, 1f)
                val speed = if (sessionMs > 0) sessionFrames * 1000f / sessionMs else 0f
                val done = (timeMs - maxOf(resumeAfter, analysis.startMs)).coerceAtLeast(1)
                mutable.update {
                    it?.copy(
                        progress = progress, analysed = analysed, decoded = index, skipped = skipped, failed = failed,
                        framesPerSecond = speed,
                        remainingMs = if (sessionMs > 3000) (sessionMs.toDouble() * (span + analysis.startMs - timeMs) / done).toLong() else -1,
                        thermal = advice.message,
                        preview = preview ?: it.preview,
                        previewFrame = if (preview != null) result else it.previewFrame
                    )
                }
                true
            }

            activeMs += SystemClock.elapsedRealtime() - tick
            flush()
            if (analysed == 0 && !cancelRequested && !interruptRequested) {
                error(firstError ?: "No frames could be decoded from the selected section.")
            }
            val status = when {
                interruptRequested -> Status.INTERRUPTED
                cancelRequested -> Status.CANCELLED
                else -> Status.COMPLETED
            }
            analysis = snapshot().copy(
                status = status,
                lastError = if (failed > 0) "$failed frame(s) could not be processed: ${firstError ?: "unknown error"}" else null
            )
            mutable.update { it?.copy(message = "Saving results…") }
            repository.finalise(analysis, pipeline.finish())
            mutable.update {
                it?.copy(
                    status = status,
                    progress = if (status == Status.COMPLETED) 1f else it.progress,
                    message = when (status) {
                        Status.COMPLETED -> "Finished"
                        Status.CANCELLED -> "Cancelled. Results up to this point are saved."
                        else -> "Interrupted. You can resume from Previous Analyses."
                    }
                )
            }
            return analysis
        } finally {
            loaded.detector.close()
            pose?.close()
            motion?.close()
        }
    }

    private companion object {
        const val TAG = "AnalysisController"
    }
}
