package com.aivision.analyzer

import android.app.Application
import android.content.Context
import androidx.room.Room
import com.aivision.analyzer.ai.InferenceFactory
import com.aivision.analyzer.ai.ModelRegistry
import com.aivision.analyzer.data.AppDatabase
import com.aivision.analyzer.data.Repository
import com.aivision.analyzer.data.SettingsStore
import com.aivision.analyzer.data.VideoImporter
import com.aivision.analyzer.processing.AnalysisController
import com.aivision.analyzer.report.ReportExporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val videosDir by lazy { File(filesDir, "videos").apply { mkdirs() } }
    val reportsDir by lazy { File(filesDir, "reports").apply { mkdirs() } }
    val settings by lazy { SettingsStore(this) }
    private val database by lazy { Room.databaseBuilder(this, AppDatabase::class.java, "vision.db").build() }
    val repository by lazy { Repository(database, reportsDir, videosDir) }
    val models by lazy { ModelRegistry(this) }
    val inference by lazy { InferenceFactory(this, models) }
    val controller by lazy { AnalysisController(this, repository, models, inference) }
    val reports by lazy { ReportExporter(repository, reportsDir) }
    val importer by lazy { VideoImporter(this, repository, videosDir) }

    override fun onCreate() {
        super.onCreate()
        // Anything still marked as running belongs to a process that no longer exists.
        scope.launch { repository.dao.markInterrupted() }
    }
}

val Context.app: App get() = applicationContext as App
