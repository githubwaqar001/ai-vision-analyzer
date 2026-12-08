package com.aivision.core

import com.aivision.core.model.Box
import com.aivision.core.model.Category
import com.aivision.core.model.Detection
import com.aivision.core.model.TrackGroup
import com.aivision.core.track.Assignment
import com.aivision.core.track.ByteTracker
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class TrackingTest {
    private fun person(x: Float, score: Float = 0.9f) = Detection(Box(x, 100f, x + 40, 200f), Category.PERSON, score)
    private fun car(x: Float, category: Category = Category.CAR) = Detection(Box(x, 300f, x + 120, 370f), category, 0.8f)

    @Test
    fun assignmentIsOptimal() {
        val random = Random(1)
        repeat(300) {
            val n = random.nextInt(1, 6)
            val m = random.nextInt(1, 6)
            val c = Array(n) { FloatArray(m) { random.nextFloat() } }
            val got = Assignment.solve(n, m, 10f) { i, j -> c[i][j] }
            assertEquals(minOf(n, m), got.size)
            val total = got.sumOf { (i, j) -> c[i][j].toDouble() }
            fun best(i: Int, used: Int, left: Int): Double {
                if (left == 0) return 0.0
                if (i == n) return 1e9
                var result = if (n - i > left) best(i + 1, used, left) else 1e9
                for (j in 0 until m) if (used and (1 shl j) == 0) {
                    result = minOf(result, c[i][j] + best(i + 1, used or (1 shl j), left - 1))
                }
                return result
            }
            assertEquals(best(0, 0, minOf(n, m)), total, 1e-5)
        }
    }

    @Test
    fun keepsIdsWhileMovingAndThroughOcclusion() {
        val tracker = ByteTracker()
        var time = 0L
        for (i in 0 until 30) {
            val out = tracker.update(listOf(person(10f + i * 4), person(500f - i * 4)), time)
            assertEquals(listOf(1, 2), out.map { it.number })
            time += 33
        }
        // person 1 hidden for 15 frames, then back where the motion model expects it
        for (i in 30 until 45) {
            assertEquals(listOf(2), tracker.update(listOf(person(500f - i * 4)), time).map { it.number })
            time += 33
        }
        for (i in 45 until 60) {
            val out = tracker.update(listOf(person(10f + i * 4), person(500f - i * 4)), time)
            assertEquals(listOf(1, 2), out.map { it.number })
            time += 33
        }
    }

    @Test
    fun weakDetectionsExtendButDoNotCreateTracks() {
        val tracker = ByteTracker()
        tracker.update(listOf(person(10f)), 0)
        assertEquals(1, tracker.update(listOf(person(12f, 0.2f)), 33).size)
        val out = tracker.update(listOf(person(14f, 0.2f), person(400f, 0.2f)), 66)
        assertEquals(listOf(1), out.map { it.number })
    }

    @Test
    fun peopleAndVehiclesAreNumberedSeparatelyAndClassFlickerKeepsTheId() {
        val tracker = ByteTracker()
        tracker.update(listOf(person(10f), car(200f)), 0)
        tracker.update(listOf(person(11f), car(205f)), 33)
        val out = tracker.update(listOf(person(12f), car(210f, Category.TRUCK)), 66)
        assertEquals(listOf(TrackGroup.PERSON to 1, TrackGroup.VEHICLE to 1), out.map { it.group to it.number })
        assertEquals(Category.CAR, out[1].category)
    }

    @Test
    fun skippedFramesKeepTheId() {
        val tracker = ByteTracker()
        for (i in 0 until 20) {
            val out = tracker.update(listOf(person(10f + i * 20f)), i * 166L)
            if (i > 0) assertEquals("frame $i", listOf(1), out.map { it.number })
        }
    }

    @Test
    fun restoreContinuesNumbering() {
        val first = ByteTracker()
        val history = (0 until 10).map { i -> i * 33L to first.update(listOf(person(10f + i * 4)), i * 33L) }
        val resumed = ByteTracker()
        resumed.restore(history, highestPerson = 3, highestVehicle = 0)
        assertEquals(listOf(1), resumed.update(listOf(person(50f)), 330).map { it.number })
        resumed.update(listOf(person(54f), person(400f)), 363)
        assertEquals(listOf(1, 4), resumed.update(listOf(person(58f), person(400f)), 396).map { it.number })
    }
}
