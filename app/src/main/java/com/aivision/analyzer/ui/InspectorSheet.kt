package com.aivision.analyzer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.aivision.analyzer.app
import com.aivision.analyzer.data.InteractionEntity
import com.aivision.core.interaction.InteractionType
import com.aivision.core.model.Activity
import com.aivision.core.model.Direction
import com.aivision.core.model.TrackGroup
import com.aivision.core.pipeline.ObjectObservation
import com.aivision.core.report.ReportTables.clock
import com.aivision.core.stats.TrackSummary
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InspectorSheet(
    data: LoadedAnalysis,
    track: TrackSummary,
    interactions: List<InteractionEntity>,
    current: ObjectObservation?,
    onSeek: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val number = track.key.number
    val person = track.key.group == TrackGroup.PERSON
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(track.label(), style = MaterialTheme.typography.headlineSmall)
            InfoRow("Tracking ID", "%03d".format(number))
            InfoRow("Category", track.category.display)
            InfoRow("First detected", "frame ${track.firstFrame} · ${clock(track.firstMs)}")
            InfoRow("Last detected", "frame ${track.lastFrame} · ${clock(track.lastMs)}")
            InfoRow("Frames observed", "${track.observations}")
            current?.let { InfoRow("Confidence now", "${(it.score * 100).toInt()}%") }
            InfoRow("Average / best confidence", "${(track.averageConfidence * 100).toInt()}% / ${(track.maxConfidence * 100).toInt()}%")
            InfoRow("Overall movement", track.mobility.display)
            InfoRow("Main direction", track.mainDirection.display)
            InfoRow("Relative path", "%.2f frame widths".format(track.relativePath))
            if (person) {
                InfoRow("Upper body seen", if (track.upperBodySeen) "Yes" else "Not confirmed")
                InfoRow("Lower body seen", if (track.lowerBodySeen) "Yes" else "Not confirmed")
                val activities = track.activities.entries.sortedByDescending { it.value }.joinToString { it.key.display }
                InfoRow("Activity", activities.ifEmpty { Activity.UNKNOWN.display })
            }
            InfoRow("Entered at picture edge", if (track.enteredAtEdge) "Yes" else "No")
            InfoRow("Left at picture edge", if (track.leftAtEdge) "Yes" else "No")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onSeek(track.firstMs) }) { Text("Go to first") }
                OutlinedButton(onClick = { onSeek(track.lastMs) }) { Text("Go to last") }
            }

            HorizontalDivider()
            Text("Movement history", style = MaterialTheme.typography.titleMedium)
            track.segments.take(40).forEach { s ->
                val direction = if (s.direction == Direction.NONE) "" else " · ${s.direction.display}"
                TextButton(onClick = { onSeek(s.startMs) }) {
                    Text("${clock(s.startMs)} to ${clock(s.endMs)}  ${s.state.display}$direction")
                }
            }
            if (track.segments.size > 40) Text("…and ${track.segments.size - 40} more changes (see the detections CSV).")

            if (person) {
                HorizontalDivider()
                PairSection(data, track, interactions)
            }
        }
    }
}

/** Pairs are only ever marked as confirmed by the user; the app never decides who is related to whom. */
@Composable
private fun PairSection(data: LoadedAnalysis, track: TrackSummary, interactions: List<InteractionEntity>) {
    val app = LocalContext.current.app
    val scope = rememberCoroutineScope()
    val number = track.key.number
    var note by remember { mutableStateOf("") }
    var choosing by remember { mutableStateOf(false) }

    Text("Pairs and annotations", style = MaterialTheme.typography.titleMedium)
    val mine = interactions.filter { it.personTrackId1 == number || it.personTrackId2 == number }
    if (mine.isEmpty()) Text("No interactions recorded for this person.")
    mine.forEach { item -> InteractionCard(item) }

    OutlinedTextField(note, { note = it.take(200) }, label = { Text("Note for a new pair (optional)") }, modifier = Modifier.fillMaxWidth())
    Button(onClick = { choosing = !choosing }) { Text("Mark a pair with another person") }
    if (choosing) {
        val others = data.tracks.filter { it.key.group == TrackGroup.PERSON && it.key.number != number }
        if (others.isEmpty()) Text("No other person was tracked in this video.")
        others.forEach { other ->
            TextButton(onClick = {
                val overlapStart = max(track.firstMs, other.firstMs)
                val overlapEnd = min(track.lastMs, other.lastMs)
                val together = overlapEnd >= overlapStart
                scope.launch {
                    app.repository.dao.insertInteraction(
                        InteractionEntity(
                            analysisId = data.analysis.analysisId,
                            personTrackId1 = min(number, other.key.number),
                            personTrackId2 = max(number, other.key.number),
                            interactionType = InteractionType.MANUAL.name,
                            confidence = 1f,
                            startTimestamp = if (together) overlapStart else min(track.firstMs, other.firstMs),
                            endTimestamp = if (together) overlapEnd else max(track.lastMs, other.lastMs),
                            userConfirmed = true,
                            note = note
                        )
                    )
                    note = ""
                    choosing = false
                }
            }) { Text("${other.label()}  (seen ${clock(other.firstMs)} to ${clock(other.lastMs)})") }
        }
    }
}

@Composable
fun InteractionCard(item: InteractionEntity) {
    val app = LocalContext.current.app
    val scope = rememberCoroutineScope()
    val type = InteractionType.valueOf(item.interactionType)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("PERSON #%03d + PERSON #%03d".format(item.personTrackId1, item.personTrackId2), style = MaterialTheme.typography.titleSmall)
            val score = if (type == InteractionType.MANUAL) "" else " · confidence ${(item.confidence * 100).toInt()}%"
            Text("${type.display} · ${clock(item.startTimestamp)} to ${clock(item.endTimestamp)}$score")
            if (item.note.isNotEmpty()) Text("Note: ${item.note}")
            SwitchRow("Confirmed by me", item.userConfirmed) { on ->
                scope.launch { app.repository.dao.updateInteraction(item.copy(userConfirmed = on, heart = item.heart && on)) }
            }
            if (item.userConfirmed) {
                SwitchRow("Show decorative heart", item.heart) { on ->
                    scope.launch { app.repository.dao.updateInteraction(item.copy(heart = on)) }
                }
            }
            if (type == InteractionType.MANUAL) {
                TextButton(onClick = { scope.launch { app.repository.dao.deleteInteraction(item.interactionId) } }) { Text("Remove") }
            }
        }
    }
}
