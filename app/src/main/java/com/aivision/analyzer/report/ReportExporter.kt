package com.aivision.analyzer.report

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.aivision.analyzer.data.ReportEntity
import com.aivision.analyzer.data.Repository
import com.aivision.core.interaction.InteractionType
import com.aivision.core.report.CsvWriter
import com.aivision.core.report.ReportData
import com.aivision.core.report.ReportInteraction
import com.aivision.core.report.ReportTables
import com.aivision.core.report.Table
import com.aivision.core.report.XlsxWriter
import com.aivision.core.stats.Statistics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ReportFormat(val display: String, val extension: String, val mime: String) {
    PDF("PDF", "pdf", "application/pdf"),
    CSV("CSV", "csv", "text/csv"),
    XLSX("Excel (XLSX)", "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    DETECTIONS("Every detection (CSV)", "csv", "text/csv")
}

class ReportExporter(private val repository: Repository, private val directory: File) {
    suspend fun data(analysisId: Long): ReportData {
        val analysis = requireNotNull(repository.dao.analysis(analysisId))
        val video = requireNotNull(repository.dao.video(analysis.videoId))
        val frames = repository.frames(analysisId)
        val tracks = Statistics.tracks(frames)
        return ReportData(
            videoName = video.filename,
            resolution = video.resolution,
            videoDurationMs = video.duration,
            analysisDate = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(analysis.analysisDate)),
            processingTimeMs = analysis.processingTime,
            status = analysis.status.lowercase().replaceFirstChar { it.uppercase() },
            model = analysis.modelVersion,
            settings = "input ${analysis.inputSize}px, confidence ${(analysis.confidence * 100).toInt()}%, " +
                "every ${if (analysis.frameStride == 1) "frame" else "${analysis.frameStride} frames"}, " +
                "camera compensation ${if (analysis.cameraCompensation) "on" else "off"}, pose ${if (analysis.pose) "on" else "off"}",
            framesDecoded = analysis.framesDecoded,
            framesAnalysed = analysis.framesProcessed,
            framesSkippedBySetting = analysis.framesSkipped,
            framesFailed = analysis.framesFailed,
            summary = Statistics.summary(frames, tracks),
            tracks = Statistics.counted(tracks, frames.size),
            interactions = repository.dao.interactionList(analysisId).map {
                ReportInteraction(
                    it.personTrackId1, it.personTrackId2, InteractionType.valueOf(it.interactionType), it.confidence,
                    it.startTimestamp, it.endTimestamp, it.userConfirmed, it.note
                )
            }
        )
    }

    suspend fun create(analysisId: Long, format: ReportFormat): ReportEntity = withContext(Dispatchers.IO) {
        directory.mkdirs()
        val data = data(analysisId)
        val stem = data.videoName.substringBeforeLast('.').replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").take(50).ifBlank { "video" }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val suffix = if (format == ReportFormat.DETECTIONS) "-detections" else ""
        val file = File(directory, "$stem-$stamp$suffix.${format.extension}")
        when (format) {
            ReportFormat.CSV -> file.bufferedWriter().use { CsvWriter.write(ReportTables.build(data), it) }
            ReportFormat.XLSX -> file.outputStream().use { XlsxWriter.write(ReportTables.build(data), it) }
            ReportFormat.PDF -> pdf(data, file)
            ReportFormat.DETECTIONS -> detections(analysisId, file)
        }
        val report = ReportEntity(
            analysisId = analysisId, reportPath = file.path, exportFormat = format.name, creationDate = System.currentTimeMillis()
        )
        report.copy(reportId = repository.dao.insertReport(report))
    }

    private suspend fun detections(analysisId: Long, file: File) {
        val frames = repository.frames(analysisId)
        file.bufferedWriter().use { out ->
            out.append('﻿')
            CsvWriter.line(
                out, listOf(
                    "frame", "time_ms", "group", "id", "category", "confidence", "x1", "y1", "x2", "y2",
                    "movement", "direction", "relative_speed", "activity", "camera_motion_known"
                )
            )
            for (f in frames) for (o in f.objects) {
                CsvWriter.line(
                    out, listOf(
                        f.frameIndex, f.timeMs, o.group.name, o.number, o.category.name, o.score,
                        o.box.x1, o.box.y1, o.box.x2, o.box.y2, o.state.name, o.direction.name, o.speed,
                        o.activity.name, f.motion.reliable
                    )
                )
            }
        }
    }

    private fun pdf(data: ReportData, file: File) {
        val document = PdfDocument()
        try {
            PdfLayout(document).apply {
                heading("AI Vision Analyzer report", 18f)
                note("${data.videoName} · ${data.analysisDate}")
                ReportTables.build(data).forEach { table(compact(it)) }
                note(
                    "Boxes and labels come from an automatic model and contain errors. IDs follow objects while they stay " +
                        "in view; somebody who leaves and returns gets a new ID. Movement and direction are measured in the " +
                        "picture and are not physical speeds. Interactions describe distance and motion only."
                )
                finish()
            }
            file.outputStream().use { document.writeTo(it) }
        } finally {
            document.close()
        }
    }

    /** The track tables are too wide for a page, so the PDF keeps the columns that matter most. */
    private fun compact(table: Table): Table {
        if (!table.title.endsWith("tracks")) return table
        val keep = listOf(1, 2, 5, 6, 8, 10, 11, 12)
        return Table(table.title, keep.map { table.header[it] }, table.rows.map { row -> keep.map { row[it] } })
    }

    private class PdfLayout(private val document: PdfDocument) {
        private val width = 595
        private val height = 842
        private val margin = 36f
        private var page: PdfDocument.Page? = null
        private var number = 0
        private var y = 0f
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9f }
        private val bold = Paint(text).apply { typeface = Typeface.DEFAULT_BOLD }
        private val rule = Paint().apply { color = 0xFFBBBBBB.toInt(); strokeWidth = 0.6f }
        private val canvas: Canvas get() = page!!.canvas

        private fun newPage() {
            closePage()
            number++
            page = document.startPage(PdfDocument.PageInfo.Builder(width, height, number).create())
            y = margin
        }

        private fun closePage() {
            page?.let {
                it.canvas.drawText("Page $number", width - margin - 36, height - 18f, text)
                document.finishPage(it)
            }
            page = null
        }

        private fun need(space: Float): Boolean {
            if (page == null || y + space > height - margin) {
                newPage()
                return true
            }
            return false
        }

        fun heading(value: String, size: Float) {
            need(size * 2 + 30)
            val paint = Paint(bold).apply { textSize = size }
            y += size
            canvas.drawText(value, margin, y, paint)
            y += size * 0.6f
        }

        private fun wrap(value: String, paint: Paint, room: Float): List<String> {
            val lines = ArrayList<String>()
            var rest = value.replace('\n', ' ')
            while (rest.isNotEmpty() && lines.size < 12) {
                var n = paint.breakText(rest, true, room, null).coerceAtLeast(1)
                if (n < rest.length) {
                    val space = rest.lastIndexOf(' ', n - 1)
                    if (space > n / 2) n = space + 1
                }
                lines.add(rest.substring(0, n).trimEnd())
                rest = rest.substring(n)
            }
            return lines.ifEmpty { listOf("") }
        }

        fun note(value: String) {
            for (line in wrap(value, text, width - margin * 2)) {
                need(14f)
                y += 12
                canvas.drawText(line, margin, y, text)
            }
            y += 6
        }

        fun table(table: Table) {
            heading(table.title, 12f)
            if (table.rows.isEmpty()) {
                note("None.")
                return
            }
            val total = width - margin * 2
            // Column widths follow the longest value, then are scaled to the page.
            val natural = table.header.indices.map { c ->
                val longest = (table.rows.take(100).map { it[c].toString() } + table.header[c]).maxOf { bold.measureText(it) }
                longest.coerceIn(24f, 260f) + 8
            }
            val scale = total / natural.sum()
            val widths = natural.map { it * scale }

            fun row(values: List<String>, paint: Paint) {
                val cells = values.mapIndexed { c, v -> wrap(v, paint, widths[c] - 6) }
                val h = cells.maxOf { it.size } * 11f + 4
                var x = margin
                cells.forEachIndexed { c, lines ->
                    lines.forEachIndexed { i, s -> canvas.drawText(s, x + 3, y + 10 + i * 11, paint) }
                    x += widths[c]
                }
                y += h
                canvas.drawLine(margin, y, margin + total, y, rule)
            }
            need(40f)
            row(table.header, bold)
            for (values in table.rows) {
                if (need(40f)) row(table.header, bold)
                row(values.map { it.toString() }, text)
            }
            y += 10
        }

        fun finish() = closePage()
    }
}
