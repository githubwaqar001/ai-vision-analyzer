package com.aivision.analyzer.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface AppDao {
    @Insert
    suspend fun insertVideo(video: VideoEntity): Long

    @Query("SELECT * FROM videos WHERE video_id = :id")
    suspend fun video(id: Long): VideoEntity?

    @Query("SELECT * FROM videos")
    suspend fun videos(): List<VideoEntity>

    /** Imported or recorded videos that have no results, so they can still be analysed or deleted. */
    @Query("SELECT * FROM videos WHERE video_id NOT IN (SELECT video_id FROM analysis)")
    fun unanalysedVideos(): Flow<List<VideoEntity>>

    @Query("DELETE FROM videos WHERE video_id = :id")
    suspend fun deleteVideo(id: Long)

    @Insert
    suspend fun insertAnalysis(analysis: AnalysisEntity): Long

    @Update
    suspend fun updateAnalysis(analysis: AnalysisEntity)

    @Query("SELECT * FROM analysis WHERE analysis_id = :id")
    suspend fun analysis(id: Long): AnalysisEntity?

    @Query("SELECT * FROM analysis WHERE video_id = :videoId")
    suspend fun analysesOfVideo(videoId: Long): List<AnalysisEntity>

    @Query(
        "SELECT a.*, v.filename, v.duration, v.resolution FROM analysis a " +
            "JOIN videos v ON v.video_id = a.video_id ORDER BY a.analysis_date DESC"
    )
    fun analyses(): Flow<List<AnalysisWithVideo>>

    @Query("UPDATE analysis SET processing_status = 'INTERRUPTED' WHERE processing_status IN ('RUNNING', 'PAUSED')")
    suspend fun markInterrupted()

    @Query("DELETE FROM analysis WHERE analysis_id = :id")
    suspend fun deleteAnalysis(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFrames(frames: List<FrameEntity>)

    @Insert
    suspend fun insertObjects(objects: List<DetectedObjectEntity>)

    @Query("SELECT * FROM frames WHERE analysis_id = :id ORDER BY frame_index")
    suspend fun frames(id: Long): List<FrameEntity>

    /** Paged so that very long videos do not overflow a database cursor window. */
    @Query("SELECT * FROM detected_objects WHERE analysis_id = :id AND detection_id > :after ORDER BY detection_id LIMIT :limit")
    suspend fun objects(id: Long, after: Long, limit: Int): List<DetectedObjectEntity>

    @Query("DELETE FROM frames WHERE analysis_id = :id")
    suspend fun clearFrames(id: Long)

    @Query("DELETE FROM detected_objects WHERE analysis_id = :id")
    suspend fun clearObjects(id: Long)

    @Query(
        "UPDATE detected_objects SET object_class = :objectClass " +
            "WHERE analysis_id = :id AND track_group = :group AND tracking_id = :trackingId"
    )
    suspend fun setTrackClass(id: Long, group: String, trackingId: Int, objectClass: String)

    @Insert
    suspend fun insertInteractions(items: List<InteractionEntity>)

    @Insert
    suspend fun insertInteraction(item: InteractionEntity): Long

    @Update
    suspend fun updateInteraction(item: InteractionEntity)

    @Query("DELETE FROM interactions WHERE interaction_id = :id")
    suspend fun deleteInteraction(id: Long)

    /** Automatic results are regenerated after a resume; anything the user touched is kept. */
    @Query("DELETE FROM interactions WHERE analysis_id = :id AND user_confirmed = 0 AND note = ''")
    suspend fun clearAutomaticInteractions(id: Long)

    @Query("SELECT * FROM interactions WHERE analysis_id = :id ORDER BY start_timestamp")
    fun interactions(id: Long): Flow<List<InteractionEntity>>

    @Query("SELECT * FROM interactions WHERE analysis_id = :id ORDER BY start_timestamp")
    suspend fun interactionList(id: Long): List<InteractionEntity>

    @Insert
    suspend fun insertReport(report: ReportEntity): Long

    @Query(
        "SELECT r.*, v.filename FROM reports r JOIN analysis a ON a.analysis_id = r.analysis_id " +
            "JOIN videos v ON v.video_id = a.video_id ORDER BY r.creation_date DESC"
    )
    fun reports(): Flow<List<ReportWithName>>

    @Query("SELECT * FROM reports WHERE analysis_id = :analysisId")
    suspend fun reportsOf(analysisId: Long): List<ReportEntity>

    @Query("DELETE FROM reports WHERE report_id = :id")
    suspend fun deleteReport(id: Long)
}

@Database(
    entities = [
        VideoEntity::class, AnalysisEntity::class, DetectedObjectEntity::class, FrameEntity::class,
        InteractionEntity::class, ReportEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): AppDao
}
