package com.aivision.core

import com.aivision.core.interaction.InteractionAnalyzer
import com.aivision.core.interaction.InteractionType
import com.aivision.core.interaction.PersonSample
import com.aivision.core.model.Box
import com.aivision.core.model.Category
import com.aivision.core.model.Direction
import com.aivision.core.model.MovementState
import com.aivision.core.model.TrackGroup
import com.aivision.core.motion.Affine
import com.aivision.core.motion.CameraMotion
import com.aivision.core.motion.Movement
import com.aivision.core.motion.MovementAnalyzer
import com.aivision.core.motion.TrackKey
import com.aivision.core.pipeline.FrameResult
import com.aivision.core.pipeline.FrameTimeline
import com.aivision.core.pipeline.ObjectObservation
import com.aivision.core.video.YuvConverter
import com.aivision.core.video.YuvPlane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin
import kotlin.random.Random

class AnalyticsTest {
    private val key = TrackKey(TrackGroup.VEHICLE, 1)

    private fun run(frames: Int, box: (Int) -> Box, motion: (Int) -> CameraMotion = { CameraMotion.NONE }): List<Movement> {
        val analyzer = MovementAnalyzer(1280, 720)
        return (0 until frames).map { i ->
            val m = motion(i)
            analyzer.applyCameraMotion(m)
            analyzer.update(key, box(i), i * 33L, m.reliable)
        }
    }

    private fun box(x: Float, y: Float = 300f) = Box(x, y, x + 100, y + 60)

    @Test
    fun jitteryParkedCarIsStationary() {
        val random = Random(3)
        val states = run(90, { box(400f + random.nextFloat() * 4 - 2, 300f + random.nextFloat() * 4 - 2) })
        assertEquals(MovementState.UNCERTAIN, states.first().state)
        assertTrue(states.drop(40).all { it.state == MovementState.STATIONARY })
    }

    @Test
    fun movingThenStopped() {
        val result = run(300, { i -> box(100f + minOf(i, 60) * 5f) })
        assertEquals(MovementState.MOVING, result[40].state)
        assertEquals(Direction.RIGHT, result[40].direction)
        assertEquals(MovementState.STOPPED, result[110].state)
        assertEquals(MovementState.STATIONARY, result[290].state)
    }

    @Test
    fun compensatedCameraPanIsNotMovement() {
        // The camera pans and shakes; the parked car moves on screen by exactly the camera motion.
        fun offset(i: Int) = i * 4f + 8f * sin(i / 2f)
        val states = run(
            120, { i -> box(100f + offset(i)) },
            { i -> if (i == 0) CameraMotion.NONE else CameraMotion(Affine(1f, 0f, offset(i) - offset(i - 1), 0f, 1f, 0f), true) }
        )
        assertTrue(states.drop(40).all { it.state == MovementState.STATIONARY })
        // control: without compensation the same pixels look like movement
        assertEquals(MovementState.MOVING, run(60, { i -> box(100f + offset(i)) }).last().state)
    }

    @Test
    fun unknownCameraMotionNeverClaimsMovement() {
        val states = run(60, { i -> box(100f + i * 5f) }, { CameraMotion(Affine.IDENTITY, false) })
        assertTrue(states.all { it.state == MovementState.UNCERTAIN })
    }

    @Test
    fun approachingObjectIsReported() {
        val result = run(60, { i -> Box(600f - i, 300f - i, 700f + i, 360f + i) })
        assertEquals(MovementState.MOVING, result.last().state)
        assertEquals(Direction.APPROACHING, result.last().direction)
    }

    private fun walker(n: Int, x: Float, vx: Float, state: MovementState = MovementState.MOVING) =
        PersonSample(n, Box(x, 100f, x + 40, 220f), Movement(state, Direction.RIGHT, 0.8f, 0.5f, vx, 0f))

    @Test
    fun walkingTogetherAndRepeatedProximity() {
        val analyzer = InteractionAnalyzer()
        var active = false
        for (i in 0 until 90) {
            val out = analyzer.update(listOf(walker(1, 10f + i * 2, 60f), walker(2, 80f + i * 2, 60f)), i * 33L)
            active = active || out.any { it.type == InteractionType.WALKING_TOGETHER }
        }
        for (i in 90 until 210) analyzer.update(listOf(walker(1, 200f, 0f), walker(2, 800f, 0f)), i * 33L)
        for (i in 210 until 270) analyzer.update(listOf(walker(1, 300f, 60f), walker(2, 360f, 60f)), i * 33L)
        val types = analyzer.finish().map { it.type }
        assertTrue(active)
        assertTrue(types.toString(), InteractionType.WALKING_TOGETHER in types)
        assertTrue(types.toString(), InteractionType.REPEATED_PROXIMITY in types)
        assertTrue(types.toString(), InteractionType.STANDING_TOGETHER !in types)
    }

    @Test
    fun differentDepthsAreNotNear() {
        val analyzer = InteractionAnalyzer()
        for (i in 0 until 90) {
            val small = PersonSample(2, Box(60f, 180f, 80f, 220f), Movement.UNKNOWN)
            assertTrue(analyzer.update(listOf(walker(1, 40f, 0f), small), i * 33L).isEmpty())
        }
        assertTrue(analyzer.finish().isEmpty())
    }

    @Test
    fun timelineInterpolatesButDoesNotBridgeHoles() {
        fun frame(i: Int, time: Long, x: Float) = FrameResult(
            i, time, listOf(
                ObjectObservation(
                    TrackGroup.VEHICLE, 1, Category.CAR, 0.9f, Box(x, 0f, x + 0.1f, 0.1f),
                    MovementState.MOVING, Direction.RIGHT, 1f
                )
            )
        )
        val timeline = FrameTimeline(listOf(frame(0, 0, 0f), frame(1, 100, 0.2f), frame(2, 200, 0.4f), frame(3, 2000, 0.6f)))
        assertEquals(0.1f, timeline.at(50)!!.objects[0].box.x1, 1e-4f)
        assertEquals(0.2f, timeline.at(99)!!.objects[0].box.x1, 1e-4f)
        assertNull(timeline.at(1000))
        assertEquals(3, timeline.trail(TrackKey(TrackGroup.VEHICLE, 1), 200, 500).size)
    }

    @Test
    fun yuvConversionHandlesRotationAndStride() {
        // 4x2 luma with padding: left half black (16), right half white (235)
        val y = byteArrayOf(16, 16, -21, -21, 0, 0, 16, 16, -21, -21, 0, 0)
        val chroma = ByteArray(8) { 128.toByte() }
        val plain = YuvConverter.convert(YuvPlane(y, 6, 1), YuvPlane(chroma, 4, 2), YuvPlane(chroma, 4, 2), 0, 0, 4, 2, 0, 100)
        assertEquals(listOf(4, 2), listOf(plain.width, plain.height))
        assertEquals(0xFF000000.toInt(), plain.argb[0])
        assertEquals(0xFFFFFFFF.toInt(), plain.argb[3])
        val turned = YuvConverter.convert(YuvPlane(y, 6, 1), YuvPlane(chroma, 4, 2), YuvPlane(chroma, 4, 2), 0, 0, 4, 2, 90, 100)
        assertEquals(listOf(2, 4), listOf(turned.width, turned.height))
        assertEquals(0xFF000000.toInt(), turned.argb[0]) // left edge of the source is now the top
        assertEquals(0xFFFFFFFF.toInt(), turned.argb[7])
    }
}
