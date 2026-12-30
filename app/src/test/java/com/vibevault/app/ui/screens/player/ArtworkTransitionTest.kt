package com.vibevault.app.ui.screens.player

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkTransitionTest {

    @Test
    fun `shatter starts as the old cover and lands as the new one`() {
        for (direction in listOf(1, -1)) {
            val mesh = ShatterMesh(1000f, 1000f, direction, cornerRadius = 40f)

            mesh.outgoing.project(0f)
            mesh.incoming.project(0f)
            assertEquals(mesh.triangleCount, mesh.outgoing.activeCount)
            assertArrayEquals(mesh.corners.copyOf(mesh.triangleCount * 6), mesh.outgoing.vertices, 0f)
            assertEquals(0, mesh.incoming.activeCount)

            mesh.outgoing.project(ShatterWave.TOTAL_TIME)
            mesh.incoming.project(ShatterWave.TOTAL_TIME)
            assertEquals(0, mesh.outgoing.activeCount)
            assertEquals(mesh.triangleCount, mesh.incoming.activeCount)
            // Float rounding may leave the slowest shard a hair short of its landing.
            assertArrayEquals(mesh.corners.copyOf(mesh.triangleCount * 6), mesh.incoming.vertices, 0.01f)
        }
    }

    @Test
    fun `every shard in flight lands in exactly one depth slice with finite coordinates`() {
        val mesh = ShatterMesh(1000f, 1400f, direction = 1, cornerRadius = 0f)
        val vertices = FloatArray(mesh.triangleCount * 6)
        val textures = FloatArray(mesh.triangleCount * 6)
        for (step in 1..9) {
            mesh.incoming.project(ShatterWave.TOTAL_TIME * step / 10f)
            val drawn = (0 until ShatterSlide.SLICES).sumOf { mesh.incoming.collect(it, vertices, textures) / 6 }
            assertEquals(mesh.incoming.activeCount, drawn)
            assertTrue(mesh.incoming.vertices.take(drawn * 6).all { it.isFinite() })
        }
    }

    @Test
    fun `the wave enters from the side the track change comes from`() {
        fun delay(x: Float, direction: Int) = ShatterWave.shardDelay(x, 0f, 500f, 500f, direction, incoming = true)
        assertTrue(delay(400f, 1) < delay(-400f, 1))
        assertTrue(delay(-400f, -1) < delay(400f, -1))
    }

    @Test
    fun `sketch passes through its stages and finishes in colour`() {
        val stages = (0..100).map { SketchWave.stageAt(it / 100f) }
        assertEquals(SketchWave.Stage.entries.toList(), stages.distinct())
        assertEquals(0f, SketchWave.stageProgress(0f), 0f)
        assertEquals(1f, SketchWave.stageProgress(1f), 0f)
    }

    @Test
    fun `ink sketch keeps bright paper and darkens edges`() {
        val size = 120
        val pixels = IntArray(size * size) { i ->
            val inside = i % size in 35..85 && i / size in 35..85
            if (inside) 0xFF1E232D.toInt() else 0xFFE6E6E6.toInt()
        }
        val ink = ArtworkContourExtractor.renderInkSketch(pixels, size, size)
        fun red(x: Int, y: Int) = (ink[y * size + x] ushr 16) and 0xFF
        assertEquals(size * size, ink.size)
        assertTrue("paper was ${red(10, 10)}", red(10, 10) > 195)
        assertTrue("edge was ${red(60, 35)}", red(60, 35) < 65)
    }

    @Test
    fun `artwork frame follows expansion and pause`() {
        val slot = Rect(16f, 100f, 376f, 460f)
        assertEquals(slot, artworkFrame(slot, 392f, 500f, progress = 0f, rest = 0f))
        // In the square, pausing never changes the size.
        assertEquals(slot, artworkFrame(slot, 392f, 500f, progress = 0f, rest = 1f))
        assertEquals(Rect(0f, 0f, 392f, 500f), artworkFrame(slot, 392f, 500f, progress = 1f, rest = 0f))
        val paused = artworkFrame(slot, 392f, 500f, progress = 1f, rest = 1f)
        assertEquals(slot.center.x, paused.center.x, 0.01f)
        assertEquals(slot.center.y, paused.center.y, 0.01f)
        assertTrue(paused.width < slot.width)
    }

    @Test
    fun `background velocity eases towards its target`() {
        var speed = 1f
        repeat(10) {
            val next = easeVelocity(speed, 0.1f, 0.033f)
            assertTrue(next < speed && next > 0.1f)
            speed = next
        }
        repeat(200) { speed = easeVelocity(speed, 0.1f, 0.033f) }
        assertEquals(0.1f, speed, 0.001f)
    }
}
