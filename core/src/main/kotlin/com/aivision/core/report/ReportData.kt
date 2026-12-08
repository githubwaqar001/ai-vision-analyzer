package com.aivision.core.report

import com.aivision.core.interaction.InteractionType
import com.aivision.core.model.Category
import com.aivision.core.model.TrackGroup
import com.aivision.core.stats.Summary
import com.aivision.core.stats.TrackSummary

data class ReportInteraction(
    val first: Int,
    val second: Int,
    val type: InteractionType,
    val confidence: Float,
    val startMs: Long,
    val endMs: Long,
    val userConfirmed: Boolean,
    val note: String
)

data class ReportData(
    val videoName: String,
    val resolution: String,
    val videoDurationMs: Long,
    val analysisDate: String,
    val processingTimeMs: Long,
    val status: String,
    val model: String,
    val settings: String,
    val framesDecoded: Int,
    val framesAnalysed: Int,
    val framesSkippedBySetting: Int,
    val framesFailed: Int,
    val summary: Summary,
    val tracks: List<TrackSummary>,
    val interactions: List<ReportInteraction>
)

data class Table(val title: String, val header: List<String>, val rows: List<List<Any>>)

/** One definition of the report content, shared by CSV, XLSX and PDF. */
object ReportTables {
    fun clock(ms: Long): String = "%02d:%02d.%01d".format(ms / 60000, ms / 1000 % 60, ms % 1000 / 100)
    private fun percent(v: Float) = "%.1f%%".format(v * 100)

    fun build(d: ReportData): List<Table> {
        val s = d.summary
        val overview = Table(
            "Summary", listOf("Item", "Value"), listOf(
                listOf("Video filename", d.videoName),
                listOf("Resolution", d.resolution),
                listOf("Video duration", clock(d.videoDurationMs)),
                listOf("Analysis date", d.analysisDate),
                listOf("Status", d.status),
                listOf("Processing duration", clock(d.processingTimeMs)),
                listOf("Model", d.model),
                listOf("Settings", d.settings),
                listOf("Frames decoded", d.framesDecoded),
                listOf("Frames analysed", d.framesAnalysed),
                listOf("Frames skipped by speed setting", d.framesSkippedBySetting),
                listOf("Frames that failed", d.framesFailed),
                listOf("Average detection confidence", percent(s.averageConfidence))
            )
        )
        val counts = Table(
            "Object counts", listOf("Measure", "Count"), listOf(
                listOf("Unique people tracks", s.people),
                listOf("Unique vehicle tracks", s.vehicles),
                listOf("Heavy vehicles (bus + truck)", s.heavyVehicles),
                listOf("Most people in one frame", s.maxPeopleAtOnce),
                listOf("Most vehicles in one frame", s.maxVehiclesAtOnce),
                listOf("Short tracks not counted", s.shortTracksIgnored)
            )
        )
        val classes = Table(
            "Classification", listOf("Category", "Tracks", "Average confidence"),
            Category.entries.filter { (s.byCategory[it] ?: 0) > 0 }
                .map { listOf(it.display, s.byCategory[it] ?: 0, percent(s.confidenceByCategory[it] ?: 0f)) }
        )
        val movement = Table(
            "Movement", listOf("Measure", "Count"), listOf(
                listOf("Tracks that moved", s.moved),
                listOf("Tracks that stayed stationary", s.stationary),
                listOf("Tracks with uncertain movement", s.uncertain),
                listOf("Frames where camera motion was unknown", s.unreliableCameraFrames)
            )
        )
        val header = listOf(
            "Group", "ID", "Category", "First frame", "Last frame", "First seen", "Last seen", "Observations",
            "Avg confidence", "Max confidence", "Movement", "Main direction", "Activities", "Relative path (frame widths)"
        )
        fun row(t: TrackSummary): List<Any> = listOf(
            t.key.group.name, t.key.number, t.category.display, t.firstFrame, t.lastFrame, clock(t.firstMs), clock(t.lastMs),
            t.observations, percent(t.averageConfidence), percent(t.maxConfidence), t.mobility.display,
            t.mainDirection.display, t.activities.keys.joinToString("/") { it.display },
            Math.round(t.relativePath * 100) / 100.0
        )
        val people = Table("People tracks", header, d.tracks.filter { it.key.group == TrackGroup.PERSON }.map(::row))
        val vehicles = Table("Vehicle tracks", header, d.tracks.filter { it.key.group == TrackGroup.VEHICLE }.map(::row))
        val interactions = Table(
            "Interactions",
            listOf("Person A", "Person B", "Type", "Confidence", "Start", "End", "Confirmed by user", "Note"),
            d.interactions.map {
                listOf(
                    it.first, it.second, it.type.display,
                    if (it.type == InteractionType.MANUAL) "-" else percent(it.confidence),
                    clock(it.startMs), clock(it.endMs), if (it.userConfirmed) "yes" else "no", it.note
                )
            }
        )
        return listOf(overview, counts, classes, movement, people, vehicles, interactions)
    }
}
