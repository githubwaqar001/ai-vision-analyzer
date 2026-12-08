package com.aivision.analyzer.ui

import android.graphics.RectF
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.media3.ui.PlayerView
import androidx.navigation.NavHostController
import com.aivision.analyzer.app
import com.aivision.analyzer.data.AnalysisEntity
import com.aivision.analyzer.data.InteractionEntity
import com.aivision.analyzer.data.VideoEntity
import com.aivision.analyzer.render.DetectionFilter
import com.aivision.analyzer.render.HeartPair
import com.aivision.analyzer.render.OverlayRenderer
import com.aivision.core.model.Category
import com.aivision.core.model.TrackGroup
import com.aivision.core.motion.TrackKey
import com.aivision.core.pipeline.FrameTimeline
import com.aivision.core.report.ReportTables
import com.aivision.core.stats.Statistics
import com.aivision.core.stats.TrackSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import java.io.File

class LoadedAnalysis(
    val analysis: AnalysisEntity,
    val video: VideoEntity,
    val timeline: FrameTimeline,
    val tracks: List<TrackSummary>
)

fun heartsOf(interactions: List<InteractionEntity>) = interactions
    .filter { it.userConfirmed && it.heart }
    .map { HeartPair(it.personTrackId1, it.personTrackId2, it.startTimestamp, it.endTimestamp) }

private val FILTERS = listOf(
    Category.PERSON, Category.CAR, Category.MOTORCYCLE, Category.BICYCLE, Category.BUS, Category.TRUCK,
    Category.VAN, Category.RICKSHAW, Category.AUTO_RICKSHAW, Category.OTHER_VEHICLE
)

@Composable
fun PlayerScreen(nav: NavHostController, analysisId: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    var loaded by remember { mutableStateOf<LoadedAnalysis?>(null) }
    var missing by remember { mutableStateOf(false) }

    LaunchedEffect(analysisId) {
        loaded = withContext(Dispatchers.IO) {
            val analysis = app.repository.dao.analysis(analysisId) ?: return@withContext null
            val video = app.repository.dao.video(analysis.videoId) ?: return@withContext null
            val frames = app.repository.frames(analysisId)
            LoadedAnalysis(analysis, video, FrameTimeline(frames), Statistics.tracks(frames))
        }
        missing = loaded == null
    }

    val data = loaded
    if (data == null) {
        Screen("Results", onBack) { padding ->
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                if (missing) Text("This analysis no longer exists.") else CircularProgressIndicator()
            }
        }
    } else {
        Player(nav, data, onBack)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun Player(nav: NavHostController, data: LoadedAnalysis, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val analysisId = data.analysis.analysisId
    val timeline = data.timeline
    val settings by app.settings.settings.collectAsStateWithLifecycle()
    val interactions by remember { app.repository.dao.interactions(analysisId) }
        .collectAsStateWithLifecycle(emptyList())
    val renderer = remember { OverlayRenderer() }

    /** Timestamp of the picture currently on screen. */
    var frameMs by remember { mutableLongStateOf(0L) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(1f) }
    var error by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf(DetectionFilter()) }
    var selected by remember { mutableStateOf<TrackKey?>(null) }
    var showExport by remember { mutableStateOf(false) }
    var showStyle by remember { mutableStateOf(false) }

    val player = remember {
        val main = Handler(Looper.getMainLooper())
        ExoPlayer.Builder(context).build().apply {
            setSeekParameters(SeekParameters.EXACT)
            // Reports the timestamp of each picture as it is shown, which keeps boxes in step with the video.
            setVideoFrameMetadataListener(VideoFrameMetadataListener { presentationTimeUs, _, _, _ ->
                main.post { frameMs = presentationTimeUs / 1000 }
            })
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    playing = isPlaying
                }

                override fun onPlayerError(e: PlaybackException) {
                    error = "This video cannot be played: ${e.errorCodeName}"
                }
            })
            setMediaItem(MediaItem.fromUri(Uri.fromFile(File(data.video.filePath))))
            prepare()
            seekTo(timeline.frames.firstOrNull()?.timeMs ?: 0)
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.pause() }
    LaunchedEffect(player) {
        while (true) {
            positionMs = player.currentPosition
            delay(100)
        }
    }

    fun seek(ms: Long) {
        player.seekTo(ms.coerceIn(0, data.video.duration.coerceAtLeast(0)))
        frameMs = ms
        positionMs = ms
    }

    fun step(delta: Int) {
        if (timeline.frames.isEmpty()) return
        player.pause()
        val current = timeline.indexAt(frameMs)
        val next = (current + delta).coerceIn(0, timeline.frames.size - 1)
        seek(timeline.frames[next].timeMs)
    }

    val frame = timeline.at(frameMs)?.let { it.copy(timeMs = frameMs) }

    Screen(
        data.video.filename, onBack,
        actions = {
            IconButton(onClick = { showStyle = true }) { Icon(Icons.Default.Tune, "Box appearance") }
            IconButton(onClick = { nav.navigate(Routes.dashboard(analysisId)) }) { Icon(Icons.Default.BarChart, "Dashboard") }
            IconButton(onClick = { player.pause(); showExport = true }) { Icon(Icons.Default.FileDownload, "Export video") }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().background(Color.Black), contentAlignment = Alignment.Center) {
                // The player and the overlay get exactly the video's aspect ratio, so their pixels coincide.
                val ratio = data.video.width.toFloat() / data.video.height
                val density = LocalDensity.current
                val widthPx = with(density) { maxWidth.toPx() }
                val heightPx = with(density) { maxHeight.toPx() }
                val w = minOf(widthPx, heightPx * ratio)
                val size = with(density) { Modifier.size(w.toDp(), (w / ratio).toDp()) }
                Box(size) {
                    AndroidView(
                        factory = { PlayerView(it).apply { useController = false; this.player = player } },
                        modifier = Modifier.fillMaxSize()
                    )
                    Canvas(
                        Modifier.fillMaxSize().pointerInput(filter, settings.style.minConfidence) {
                            detectTapGestures { tap ->
                                val x = tap.x / this.size.width
                                val y = tap.y / this.size.height
                                selected = timeline.at(frameMs)?.objects
                                    ?.filter { filter.accepts(it, settings.style.minConfidence) && it.box.contains(x, y) }
                                    ?.minByOrNull { it.box.area }?.key
                                if (selected != null) player.pause()
                            }
                        }
                    ) {
                        if (frame != null) drawIntoCanvas {
                            renderer.draw(
                                it.nativeCanvas, RectF(0f, 0f, this.size.width, this.size.height), frame,
                                settings.style, filter, timeline, selected, heartsOf(interactions)
                            )
                        }
                    }
                }
                error?.let { Text(it, color = Color.White, modifier = Modifier.padding(16.dp)) }
            }

            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val present = remember { data.tracks.map { it.category }.toSet() }
                FILTERS.filter { it in present }.forEach { category ->
                    FilterChip(
                        selected = category !in filter.hidden,
                        onClick = {
                            filter = filter.copy(
                                hidden = if (category in filter.hidden) filter.hidden - category else filter.hidden + category
                            )
                        },
                        label = { Text(category.display) }
                    )
                }
                FilterChip(filter.movingOnly, { filter = filter.copy(movingOnly = !filter.movingOnly) }, { Text("Moving only") })
            }
            Slider(
                value = positionMs.toFloat().coerceIn(0f, data.video.duration.toFloat().coerceAtLeast(1f)),
                onValueChange = { seek(it.toLong()) },
                valueRange = 0f..data.video.duration.toFloat().coerceAtLeast(1f),
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${ReportTables.clock(frameMs)} / ${ReportTables.clock(data.video.duration)}", Modifier.weight(1f))
                IconButton(onClick = { step(-1) }) { Icon(Icons.Default.SkipPrevious, "Previous analysed frame") }
                IconButton(onClick = {
                    if (playing) player.pause() else {
                        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                        player.play()
                    }
                }) { Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Pause" else "Play") }
                IconButton(onClick = { step(1) }) { Icon(Icons.Default.SkipNext, "Next analysed frame") }
                TextButton(onClick = {
                    val speeds = listOf(0.25f, 0.5f, 1f, 1.5f, 2f)
                    speed = speeds[(speeds.indexOf(speed) + 1) % speeds.size]
                    player.setPlaybackSpeed(speed)
                }) { Text("${speed}x") }
            }
            val people = frame?.objects?.count { it.group == TrackGroup.PERSON } ?: 0
            val vehicles = frame?.objects?.count { it.group == TrackGroup.VEHICLE } ?: 0
            Text(
                "In this frame: $people people, $vehicles vehicles. Tap a box for details.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }
    }

    selected?.let { key ->
        data.tracks.firstOrNull { it.key == key }?.let { track ->
            InspectorSheet(
                data, track, interactions,
                current = frame?.objects?.firstOrNull { it.key == key },
                onSeek = { player.pause(); seek(it) },
                onDismiss = { selected = null }
            )
        }
    }
    if (showExport) ExportDialog(data, filter, heartsOf(interactions)) { showExport = false }
    if (showStyle) StyleSheet { showStyle = false }
}
