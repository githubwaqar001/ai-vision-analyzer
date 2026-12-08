package com.aivision.analyzer.data

import android.content.Context
import com.aivision.core.model.Category
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LabelPosition(val display: String) { TOP("Above box"), BOTTOM("Below box"), INSIDE("Inside box") }
enum class ColorScheme(val display: String) { STANDARD("Standard"), HIGH_CONTRAST("High contrast"), SINGLE("Single colour") }
enum class ThemeMode(val display: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark") }

data class OverlayStyle(
    val thickness: Float = 3f,
    val fontScale: Float = 1f,
    val labelPosition: LabelPosition = LabelPosition.TOP,
    val scheme: ColorScheme = ColorScheme.STANDARD,
    /** Per-category ARGB overrides chosen by the user. */
    val colours: Map<Category, Int> = emptyMap(),
    val minConfidence: Float = 0f,
    val showIds: Boolean = true,
    val showConfidence: Boolean = true,
    val showMovement: Boolean = true,
    val showTrails: Boolean = false,
    val trailSeconds: Float = 2f,
    val greyStationary: Boolean = true,
    val showSkeleton: Boolean = false,
    val showInteractions: Boolean = true
) {
    fun colourOf(category: Category): Int = colours[category] ?: when (scheme) {
        ColorScheme.SINGLE -> 0xFF00E5FF.toInt()
        ColorScheme.HIGH_CONTRAST -> when (category) {
            Category.PERSON -> 0xFF00E5FF.toInt()
            Category.CAR -> 0xFF76FF03.toInt()
            Category.MOTORCYCLE -> 0xFFFFFF00.toInt()
            Category.BUS -> 0xFFFF6D00.toInt()
            Category.TRUCK -> 0xFFFF00E5.toInt()
            else -> 0xFFFFFFFF.toInt()
        }
        ColorScheme.STANDARD -> when (category) {
            Category.PERSON -> 0xFF2196F3.toInt()
            Category.CAR -> 0xFF43A047.toInt()
            Category.MOTORCYCLE -> 0xFFFDD835.toInt()
            Category.BUS -> 0xFFFB8C00.toInt()
            Category.TRUCK -> 0xFF8E24AA.toInt()
            Category.BICYCLE -> 0xFF00ACC1.toInt()
            Category.VAN -> 0xFF7CB342.toInt()
            Category.RICKSHAW, Category.AUTO_RICKSHAW -> 0xFFE91E63.toInt()
            Category.OTHER_VEHICLE -> 0xFF8D6E63.toInt()
        }
    }
}

data class AnalysisDefaults(
    val modelId: String = "yolox_tiny_int8",
    val inputSize: Int = 416,
    val confidence: Float = 0.4f,
    val frameStride: Int = 1,
    val pose: Boolean = true,
    val cameraCompensation: Boolean = true,
    val acceleration: String = "AUTO"
)

data class AppSettings(
    val style: OverlayStyle = OverlayStyle(),
    val defaults: AnalysisDefaults = AnalysisDefaults(),
    val theme: ThemeMode = ThemeMode.SYSTEM
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = state.asStateFlow()

    fun update(change: (AppSettings) -> AppSettings) {
        val next = change(state.value)
        state.value = next
        save(next)
    }

    private fun load(): AppSettings {
        val d = AppSettings()
        val s = d.style
        val a = d.defaults
        fun <T : Enum<T>> enum(key: String, values: List<T>, fallback: T) =
            values.firstOrNull { it.name == prefs.getString(key, null) } ?: fallback
        return AppSettings(
            style = OverlayStyle(
                thickness = prefs.getFloat("thickness", s.thickness),
                fontScale = prefs.getFloat("fontScale", s.fontScale),
                labelPosition = enum("labelPosition", LabelPosition.entries, s.labelPosition),
                scheme = enum("scheme", ColorScheme.entries, s.scheme),
                colours = Category.entries.filter { prefs.contains("colour_${it.name}") }
                    .associateWith { prefs.getInt("colour_${it.name}", 0) },
                minConfidence = prefs.getFloat("minConfidence", s.minConfidence),
                showIds = prefs.getBoolean("showIds", s.showIds),
                showConfidence = prefs.getBoolean("showConfidence", s.showConfidence),
                showMovement = prefs.getBoolean("showMovement", s.showMovement),
                showTrails = prefs.getBoolean("showTrails", s.showTrails),
                trailSeconds = prefs.getFloat("trailSeconds", s.trailSeconds),
                greyStationary = prefs.getBoolean("greyStationary", s.greyStationary),
                showSkeleton = prefs.getBoolean("showSkeleton", s.showSkeleton),
                showInteractions = prefs.getBoolean("showInteractions", s.showInteractions)
            ),
            defaults = AnalysisDefaults(
                modelId = prefs.getString("modelId", null) ?: a.modelId,
                inputSize = prefs.getInt("inputSize", a.inputSize),
                confidence = prefs.getFloat("confidence", a.confidence),
                frameStride = prefs.getInt("frameStride", a.frameStride),
                pose = prefs.getBoolean("pose", a.pose),
                cameraCompensation = prefs.getBoolean("cameraCompensation", a.cameraCompensation),
                acceleration = prefs.getString("acceleration", null) ?: a.acceleration
            ),
            theme = enum("theme", ThemeMode.entries, d.theme)
        )
    }

    private fun save(v: AppSettings) {
        val s = v.style
        val a = v.defaults
        prefs.edit().apply {
            putFloat("thickness", s.thickness)
            putFloat("fontScale", s.fontScale)
            putString("labelPosition", s.labelPosition.name)
            putString("scheme", s.scheme.name)
            Category.entries.forEach { c -> s.colours[c]?.let { putInt("colour_${c.name}", it) } ?: remove("colour_${c.name}") }
            putFloat("minConfidence", s.minConfidence)
            putBoolean("showIds", s.showIds)
            putBoolean("showConfidence", s.showConfidence)
            putBoolean("showMovement", s.showMovement)
            putBoolean("showTrails", s.showTrails)
            putFloat("trailSeconds", s.trailSeconds)
            putBoolean("greyStationary", s.greyStationary)
            putBoolean("showSkeleton", s.showSkeleton)
            putBoolean("showInteractions", s.showInteractions)
            putString("modelId", a.modelId)
            putInt("inputSize", a.inputSize)
            putFloat("confidence", a.confidence)
            putInt("frameStride", a.frameStride)
            putBoolean("pose", a.pose)
            putBoolean("cameraCompensation", a.cameraCompensation)
            putString("acceleration", a.acceleration)
            putString("theme", v.theme.name)
        }.apply()
    }
}
