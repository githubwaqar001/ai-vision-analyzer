package com.aivision.core.detect

import com.aivision.core.model.Box
import com.aivision.core.model.Detection
import kotlin.math.max
import kotlin.math.min

object Nms {
    /**
     * Greedy non-maximum suppression. Same-category boxes are suppressed above [sameIou]; boxes of
     * different categories in one match group (for example car and truck on one object) above [crossIou].
     * A box lying almost wholly inside a stronger one of the same category (a half-body duplicate of a
     * person, say) is also dropped when it covers a good part of it.
     */
    fun apply(detections: List<Detection>, sameIou: Float = 0.5f, crossIou: Float = 0.7f, limit: Int = 200): List<Detection> {
        val sorted = detections.sortedByDescending { it.score }
        val kept = ArrayList<Detection>()
        for (d in sorted) {
            val duplicate = kept.any { k ->
                if (k.category.matchGroup != d.category.matchGroup) return@any false
                val iou = k.box.iou(d.box)
                if (k.category != d.category) iou > crossIou
                else iou > sameIou || (iou > 0.35f && contained(k.box, d.box) > 0.9f)
            }
            if (!duplicate) kept.add(d)
            if (kept.size >= limit) break
        }
        return kept
    }

    /** Share of the smaller box that lies inside the other. */
    private fun contained(a: Box, b: Box): Float {
        val w = min(a.x2, b.x2) - max(a.x1, b.x1)
        val h = min(a.y2, b.y2) - max(a.y1, b.y1)
        if (w <= 0f || h <= 0f) return 0f
        return w * h / min(a.area, b.area).coerceAtLeast(1f)
    }
}
