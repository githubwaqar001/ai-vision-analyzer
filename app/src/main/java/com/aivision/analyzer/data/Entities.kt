package com.aivision.analyzer.data

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "videos")
data class VideoEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "video_id") val videoId: Long = 0,
    val filename: String,
    @ColumnInfo(name = "file_path") val filePath: String,
    /** milliseconds */
    val duration: Long,
    val resolution: String,
    @ColumnInfo(name = "upload_date") val uploadDate: Long,
    /** Upright dimensions, after applying the rotation stored in the file. */
    val width: Int,
    val height: Int,
    @ColumnInfo(name = "frame_rate") val frameRate: Float
)

object Status {
    const val PENDING = "PENDING"
    const val RUNNING = "RUNNING"
    const val PAUSED = "PAUSED"
    const val COMPLETED = "COMPLETED"
    const val CANCELLED = "CANCELLED"
    const val FAILED = "FAILED"
    const val INTERRUPTED = "INTERRUPTED"
    val resumable = setOf(PENDING, CANCELLED, FAILED, INTERRUPTED)
}

@Entity(
    tableName = "analysis",
    foreignKeys = [ForeignKey(
        entity = VideoEntity::class, parentColumns = ["video_id"], childColumns = ["video_id"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("video_id")]
)
data class AnalysisEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "analysis_id") val analysisId: Long = 0,
    @ColumnInfo(name = "video_id") val videoId: Long,
    @ColumnInfo(name = "model_version") val modelVersion: String,
    @ColumnInfo(name = "processing_status") val status: String = Status.PENDING,
    @ColumnInfo(name = "frames_processed") val framesProcessed: Int = 0,
    /** Active processing time in milliseconds (pauses excluded). */
    @ColumnInfo(name = "processing_time") val processingTime: Long = 0,
    @ColumnInfo(name = "analysis_date") val analysisDate: Long,
    @ColumnInfo(name = "model_id") val modelId: String,
    @ColumnInfo(name = "input_size") val inputSize: Int,
    val confidence: Float,
    @ColumnInfo(name = "frame_stride") val frameStride: Int,
    @ColumnInfo(name = "start_ms") val startMs: Long,
    @ColumnInfo(name = "end_ms") val endMs: Long,
    val pose: Boolean,
    @ColumnInfo(name = "camera_compensation") val cameraCompensation: Boolean,
    val acceleration: String,
    @ColumnInfo(name = "frames_decoded") val framesDecoded: Int = 0,
    @ColumnInfo(name = "frames_skipped") val framesSkipped: Int = 0,
    @ColumnInfo(name = "frames_failed") val framesFailed: Int = 0,
    @ColumnInfo(name = "frame_width") val frameWidth: Int = 0,
    @ColumnInfo(name = "frame_height") val frameHeight: Int = 0,
    @ColumnInfo(name = "last_error") val lastError: String? = null
)

data class BoundingBox(val x1: Float, val y1: Float, val x2: Float, val y2: Float)

@Entity(
    tableName = "detected_objects",
    foreignKeys = [ForeignKey(
        entity = AnalysisEntity::class, parentColumns = ["analysis_id"], childColumns = ["analysis_id"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("analysis_id", "frame_index"), Index("analysis_id", "track_group", "tracking_id")]
)
data class DetectedObjectEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "detection_id") val detectionId: Long = 0,
    @ColumnInfo(name = "analysis_id") val analysisId: Long,
    @ColumnInfo(name = "tracking_id") val trackingId: Int,
    @ColumnInfo(name = "object_class") val objectClass: String,
    val confidence: Float,
    @Embedded(prefix = "bbox_") val boundingBox: BoundingBox,
    val timestamp: Long,
    @ColumnInfo(name = "movement_status") val movementStatus: String,
    @ColumnInfo(name = "track_group") val trackGroup: String,
    @ColumnInfo(name = "frame_index") val frameIndex: Int,
    val direction: String,
    val speed: Float,
    val activity: String,
    @ColumnInfo(name = "upper_visible") val upperVisible: Boolean?,
    @ColumnInfo(name = "lower_visible") val lowerVisible: Boolean?,
    val skeleton: ByteArray?
)

/** Every analysed frame, including frames with nothing in them. */
@Entity(
    tableName = "frames",
    primaryKeys = ["analysis_id", "frame_index"],
    foreignKeys = [ForeignKey(
        entity = AnalysisEntity::class, parentColumns = ["analysis_id"], childColumns = ["analysis_id"],
        onDelete = ForeignKey.CASCADE
    )]
)
data class FrameEntity(
    @ColumnInfo(name = "analysis_id") val analysisId: Long,
    @ColumnInfo(name = "frame_index") val frameIndex: Int,
    val timestamp: Long,
    @ColumnInfo(name = "camera_reliable") val cameraReliable: Boolean,
    val a: Float,
    val b: Float,
    val tx: Float,
    val c: Float,
    val d: Float,
    val ty: Float,
    /** Active pairs as "first,second,proximity,type" joined by ';'. */
    val pairs: String
)

@Entity(
    tableName = "interactions",
    foreignKeys = [ForeignKey(
        entity = AnalysisEntity::class, parentColumns = ["analysis_id"], childColumns = ["analysis_id"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("analysis_id")]
)
data class InteractionEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "interaction_id") val interactionId: Long = 0,
    @ColumnInfo(name = "analysis_id") val analysisId: Long,
    @ColumnInfo(name = "person_track_id_1") val personTrackId1: Int,
    @ColumnInfo(name = "person_track_id_2") val personTrackId2: Int,
    @ColumnInfo(name = "interaction_type") val interactionType: String,
    val confidence: Float,
    @ColumnInfo(name = "start_timestamp") val startTimestamp: Long,
    @ColumnInfo(name = "end_timestamp") val endTimestamp: Long,
    @ColumnInfo(name = "user_confirmed") val userConfirmed: Boolean = false,
    val note: String = "",
    /** Decorative heart; only ever drawn when the user has confirmed the pair. */
    val heart: Boolean = false
)

@Entity(
    tableName = "reports",
    foreignKeys = [ForeignKey(
        entity = AnalysisEntity::class, parentColumns = ["analysis_id"], childColumns = ["analysis_id"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("analysis_id")]
)
data class ReportEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "report_id") val reportId: Long = 0,
    @ColumnInfo(name = "analysis_id") val analysisId: Long,
    @ColumnInfo(name = "report_path") val reportPath: String,
    @ColumnInfo(name = "export_format") val exportFormat: String,
    @ColumnInfo(name = "creation_date") val creationDate: Long
)

data class AnalysisWithVideo(
    @Embedded val analysis: AnalysisEntity,
    val filename: String,
    val duration: Long,
    val resolution: String
)

data class ReportWithName(@Embedded val report: ReportEntity, val filename: String)
