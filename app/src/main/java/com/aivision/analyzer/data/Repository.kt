package com.aivision.analyzer.data

import androidx.room.withTransaction
import com.aivision.core.interaction.InteractionEpisode
import com.aivision.core.interaction.InteractionType
import com.aivision.core.interaction.PairState
import com.aivision.core.interaction.Proximity
import com.aivision.core.model.Activity
import com.aivision.core.model.Box
import com.aivision.core.model.Category
import com.aivision.core.model.Direction
import com.aivision.core.model.MovementState
import com.aivision.core.model.TrackGroup
import com.aivision.core.motion.Affine
import com.aivision.core.motion.CameraMotion
import com.aivision.core.pipeline.FrameResult
import com.aivision.core.pipeline.ObjectObservation
import com.aivision.core.stats.Statistics
import java.io.File

class Repository(private val db: AppDatabase, private val reportsDir: File, private val videosDir: File) {
    val dao = db.dao()

    suspend fun saveBatch(analysis: AnalysisEntity, frames: List<FrameResult>) = db.withTransaction {
        dao.insertFrames(frames.map { toEntity(analysis.analysisId, it) })
        dao.insertObjects(frames.flatMap { f -> f.objects.map { toEntity(analysis.analysisId, f, it) } })
        dao.updateAnalysis(analysis)
    }

    /** Gives every frame of a track its majority class and stores the interaction episodes. */
    suspend fun finalise(analysis: AnalysisEntity, episodes: List<InteractionEpisode>) {
        val tracks = Statistics.tracks(frames(analysis.analysisId))
        db.withTransaction {
            tracks.forEach {
                dao.setTrackClass(analysis.analysisId, it.key.group.name, it.key.number, it.category.name)
            }
            dao.clearAutomaticInteractions(analysis.analysisId)
            val kept = dao.interactionList(analysis.analysisId)
            dao.insertInteractions(
                episodes.filterNot { e ->
                    kept.any {
                        it.personTrackId1 == e.first && it.personTrackId2 == e.second &&
                            it.interactionType == e.type.name && it.startTimestamp == e.startMs
                    }
                }.map {
                    InteractionEntity(
                        analysisId = analysis.analysisId, personTrackId1 = it.first, personTrackId2 = it.second,
                        interactionType = it.type.name, confidence = it.confidence,
                        startTimestamp = it.startMs, endTimestamp = it.endMs
                    )
                }
            )
            dao.updateAnalysis(analysis)
        }
    }

    suspend fun frames(analysisId: Long): List<FrameResult> {
        val objects = HashMap<Int, ArrayList<ObjectObservation>>()
        var after = 0L
        while (true) {
            val page = dao.objects(analysisId, after, 2000)
            if (page.isEmpty()) break
            for (row in page) objects.getOrPut(row.frameIndex) { ArrayList() }.add(fromEntity(row))
            after = page.last().detectionId
        }
        return dao.frames(analysisId).map { f ->
            FrameResult(
                frameIndex = f.frameIndex,
                timeMs = f.timestamp,
                objects = objects[f.frameIndex].orEmpty(),
                pairs = decodePairs(f.pairs),
                motion = CameraMotion(Affine(f.a, f.b, f.tx, f.c, f.d, f.ty), f.cameraReliable)
            )
        }
    }

    suspend fun clearResults(analysisId: Long) = db.withTransaction {
        dao.clearFrames(analysisId)
        dao.clearObjects(analysisId)
        dao.clearAutomaticInteractions(analysisId)
    }

    suspend fun deleteAnalysis(analysisId: Long) {
        dao.reportsOf(analysisId).forEach { File(it.reportPath).delete() }
        dao.deleteAnalysis(analysisId)
    }

    /** Removes the stored copy of a video with all its analyses and reports. */
    suspend fun deleteVideo(videoId: Long) {
        val video = dao.video(videoId) ?: return
        dao.analysesOfVideo(videoId).forEach { deleteAnalysis(it.analysisId) }
        File(video.filePath).delete()
        dao.deleteVideo(videoId)
    }

    suspend fun deleteReport(report: ReportEntity) {
        File(report.reportPath).delete()
        dao.deleteReport(report.reportId)
    }

    suspend fun deleteEverything() {
        dao.videos().forEach { deleteVideo(it.videoId) }
        reportsDir.listFiles()?.forEach { it.delete() }
        videosDir.listFiles()?.forEach { it.delete() }
    }

    private fun toEntity(analysisId: Long, f: FrameResult): FrameEntity {
        val t = f.motion.transform
        return FrameEntity(
            analysisId, f.frameIndex, f.timeMs, f.motion.reliable, t.a, t.b, t.tx, t.c, t.d, t.ty,
            f.pairs.joinToString(";") { "${it.first},${it.second},${it.proximity.name},${it.type.name}" }
        )
    }

    private fun decodePairs(text: String): List<PairState> = if (text.isEmpty()) emptyList() else text.split(';').map {
        val p = it.split(',')
        PairState(p[0].toInt(), p[1].toInt(), Proximity.valueOf(p[2]), InteractionType.valueOf(p[3]))
    }

    private fun toEntity(analysisId: Long, f: FrameResult, o: ObjectObservation) = DetectedObjectEntity(
        analysisId = analysisId,
        trackingId = o.number,
        objectClass = o.category.name,
        confidence = o.score,
        boundingBox = BoundingBox(o.box.x1, o.box.y1, o.box.x2, o.box.y2),
        timestamp = f.timeMs,
        movementStatus = o.state.name,
        trackGroup = o.group.name,
        frameIndex = f.frameIndex,
        direction = o.direction.name,
        speed = o.speed,
        activity = o.activity.name,
        upperVisible = o.upperBodyVisible,
        lowerVisible = o.lowerBodyVisible,
        skeleton = o.pose
    )

    private fun fromEntity(e: DetectedObjectEntity) = ObjectObservation(
        group = TrackGroup.valueOf(e.trackGroup),
        number = e.trackingId,
        category = Category.valueOf(e.objectClass),
        score = e.confidence,
        box = Box(e.boundingBox.x1, e.boundingBox.y1, e.boundingBox.x2, e.boundingBox.y2),
        state = MovementState.valueOf(e.movementStatus),
        direction = Direction.valueOf(e.direction),
        speed = e.speed,
        activity = Activity.valueOf(e.activity),
        upperBodyVisible = e.upperVisible,
        lowerBodyVisible = e.lowerVisible,
        pose = e.skeleton
    )
}
