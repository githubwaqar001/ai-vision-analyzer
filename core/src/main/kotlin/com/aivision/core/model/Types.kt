package com.aivision.core.model

import kotlin.math.max
import kotlin.math.min

/** Axis-aligned box. Pixel or normalised coordinates depending on context. */
data class Box(val x1: Float, val y1: Float, val x2: Float, val y2: Float) {
    val width get() = x2 - x1
    val height get() = y2 - y1
    val cx get() = (x1 + x2) / 2f
    val cy get() = (y1 + y2) / 2f
    val area get() = max(0f, width) * max(0f, height)

    fun iou(o: Box): Float {
        val iw = min(x2, o.x2) - max(x1, o.x1)
        val ih = min(y2, o.y2) - max(y1, o.y1)
        if (iw <= 0f || ih <= 0f) return 0f
        val inter = iw * ih
        return inter / (area + o.area - inter + 1e-6f)
    }

    /** Grows the box on every side by [ratio] of its width/height. */
    fun expand(ratio: Float): Box =
        if (ratio <= 0f) this else Box(x1 - width * ratio, y1 - height * ratio, x2 + width * ratio, y2 + height * ratio)

    fun scale(sx: Float, sy: Float) = Box(x1 * sx, y1 * sy, x2 * sx, y2 * sy)
    fun contains(x: Float, y: Float) = x in x1..x2 && y in y1..y2
}

enum class TrackGroup { PERSON, VEHICLE }

/** Only categories whose names a loaded model actually reports can ever appear. */
enum class Category(val display: String, val matchGroup: Int) {
    PERSON("Person", 0),
    BICYCLE("Bicycle", 1),
    CAR("Car", 2),
    MOTORCYCLE("Motorcycle", 1),
    BUS("Bus", 2),
    TRUCK("Truck", 2),
    VAN("Van", 2),
    RICKSHAW("Rickshaw", 2),
    AUTO_RICKSHAW("Auto-rickshaw", 2),
    OTHER_VEHICLE("Other vehicle", 2);

    val group get() = if (this == PERSON) TrackGroup.PERSON else TrackGroup.VEHICLE
    val isHeavy get() = this == BUS || this == TRUCK

    companion object {
        /** Maps a model label to a category, or null for labels this app ignores. */
        fun fromLabel(label: String): Category? = when (label.trim().lowercase().replace('_', ' ').replace('-', ' ')) {
            "person", "pedestrian" -> PERSON
            "bicycle", "bike", "cycle" -> BICYCLE
            "car" -> CAR
            "motorcycle", "motorbike" -> MOTORCYCLE
            "bus", "minibus" -> BUS
            "truck", "lorry" -> TRUCK
            "van", "minivan", "pickup" -> VAN
            "rickshaw", "cycle rickshaw" -> RICKSHAW
            "auto rickshaw", "autorickshaw", "three wheeler", "cng", "qingqi" -> AUTO_RICKSHAW
            "train", "boat", "other vehicle", "tractor" -> OTHER_VEHICLE
            else -> null
        }
    }
}

data class Detection(val box: Box, val category: Category, val score: Float)

/** Upright (already rotated) frame in ARGB_8888 order. */
class RgbFrame(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(argb.size >= width * height) { "pixel buffer too small" }
    }
}

enum class MovementState(val display: String) {
    MOVING("Moving"), STATIONARY("Stationary"), STOPPED("Temporarily stopped"), UNCERTAIN("Uncertain")
}

/** Directions are in the image plane; APPROACHING/RECEDING come from the box growing or shrinking. */
enum class Direction(val display: String) {
    NONE("-"), LEFT("Left"), RIGHT("Right"), UP("Up"), DOWN("Down"),
    UP_LEFT("Up-left"), UP_RIGHT("Up-right"), DOWN_LEFT("Down-left"), DOWN_RIGHT("Down-right"),
    APPROACHING("Approaching"), RECEDING("Receding")
}

enum class Activity(val display: String) {
    UNKNOWN("-"), STANDING("Standing"), WALKING("Walking"), RUNNING("Running"), SITTING("Sitting"), RIDING("Riding")
}
