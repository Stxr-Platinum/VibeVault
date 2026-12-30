// Adapted from Obsidian Music (https://github.com/Varun7009/Obsidian-Music), GPL-3.0.
package com.vibevault.app.ui.screens.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 3D Shatter Wave: both covers are cut into triangles that tumble along depth curves while a wave
 * crosses the artwork. Ported from Obsidian-Music.
 */
internal object ShatterWave {
    const val DURATION_MS = 2850
    const val RAPID_DURATION_MS = 1750

    /** Every shard has landed here; the remainder dissolves onto the real cover. */
    const val SETTLE_FRACTION = 0.96f

    private const val MIN_SHARD_DURATION = 0.8f
    private const val MAX_SHARD_DURATION = 1.2f
    private const val MAX_WAVE_DELAY = 0.9f
    private const val MAX_CROSS_DELAY = 0.125f
    private const val STRETCH = 0.145f

    /** Long enough for the last vertex of the slowest shard to land. */
    const val TOTAL_TIME = MAX_SHARD_DURATION + MAX_WAVE_DELAY + MAX_CROSS_DELAY + STRETCH * MAX_SHARD_DURATION

    fun shardDuration(random: Float): Float =
        MIN_SHARD_DURATION + (MAX_SHARD_DURATION - MIN_SHARD_DURATION) * random

    /** The wave enters from the right when moving forward and from the left when moving back. */
    fun shardDelay(cx: Float, cy: Float, halfW: Float, halfH: Float, direction: Int, incoming: Boolean): Float {
        val along = (0.5f - direction * cx / (2f * halfW)).coerceIn(0f, 1f)
        val across = (abs(cy) / halfH).coerceIn(0f, 1f)
        return along * MAX_WAVE_DELAY + (if (incoming) across else 1f - across) * MAX_CROSS_DELAY
    }

    fun vertexStretch(random: Float, shardDuration: Float): Float = random * STRETCH * shardDuration

    fun easeInOutCubic(t: Float): Float =
        if (t < 0.5f) {
            4f * t * t * t
        } else {
            val f = 2f - 2f * t
            1f - f * f * f * 0.5f
        }

    /** Cubic Bezier that starts and ends at 0, with control offsets [c0] and [c1]. */
    fun loopOffset(c0: Float, c1: Float, t: Float): Float {
        val u = 1f - t
        return 3f * u * u * t * c0 + 3f * u * t * t * c1
    }
}

/** Mulberry32, so one transition always tumbles the same way without allocating. */
private class ShardRandom(private var state: Int) {
    fun next(): Float {
        state += 0x6D2B79F5
        var t = state
        t = (t xor (t ushr 15)) * (t or 1)
        t = t xor (t + (t xor (t ushr 7)) * (t or 61))
        return ((t xor (t ushr 14)).toLong() and 0xFFFFFFFFL).toFloat() / 4294967296f
    }

    fun range(from: Float, to: Float): Float = from + (to - from) * next()
}

/** The triangle grid shared by both covers, in pixels with the origin at the top left. */
internal class ShatterMesh(val width: Float, val height: Float, direction: Int, cornerRadius: Float) {
    var triangleCount = 0
        private set
    val corners: FloatArray
    val outgoing: ShatterSlide
    val incoming: ShatterSlide

    init {
        val longest = max(width, height)
        val cols = max(12, (GRID * width / longest).toInt())
        val rows = max(12, (GRID * height / longest).toInt())
        corners = FloatArray(cols * rows * 2 * 6)
        val cellW = width / cols
        val cellH = height / rows
        for (row in 0 until rows) {
            for (col in 0 until cols) {
                val x0 = col * cellW
                val x1 = x0 + cellW
                val y0 = row * cellH
                val y1 = y0 + cellH
                addTriangle(x0, y0, x0, y1, x1, y0, cornerRadius)
                addTriangle(x0, y1, x1, y1, x1, y0, cornerRadius)
            }
        }
        outgoing = ShatterSlide(this, incoming = false, direction, seed = 0x51A77E11)
        incoming = ShatterSlide(this, incoming = true, direction, seed = 0x3B9ACA07)
    }

    private fun addTriangle(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float, radius: Float) {
        // Shards cut off by the rounded corner would otherwise appear out of nowhere when they lift.
        val overX = abs((ax + bx + cx) / 3f - width / 2f) - (width / 2f - radius)
        val overY = abs((ay + by + cy) / 3f - height / 2f) - (height / 2f - radius)
        if (overX > 0f && overY > 0f && hypot(overX, overY) > radius) return
        val base = triangleCount++ * 6
        corners[base] = ax
        corners[base + 1] = ay
        corners[base + 2] = bx
        corners[base + 3] = by
        corners[base + 4] = cx
        corners[base + 5] = cy
    }

    private companion object {
        const val GRID = 48
    }
}

/** One cover's shards: their flight paths, and their projected position at the current time. */
internal class ShatterSlide(
    private val mesh: ShatterMesh,
    private val incoming: Boolean,
    direction: Int,
    seed: Int,
) {
    private val durations = FloatArray(mesh.triangleCount)
    private val delays = FloatArray(mesh.triangleCount * 3)
    private val controls = FloatArray(mesh.triangleCount * 6)
    private val sliceHead = IntArray(SLICES)
    private val nextInSlice = IntArray(mesh.triangleCount)

    val vertices = FloatArray(mesh.triangleCount * 6)
    val textures = FloatArray(mesh.triangleCount * 6)
    var activeCount = 0
        private set

    init {
        val random = ShardRandom(seed)
        val halfW = mesh.width / 2f
        val halfH = mesh.height / 2f
        val shortest = min(mesh.width, mesh.height)
        val depth = DEPTH_FRACTION * max(mesh.width, mesh.height)
        val sign = if (incoming) -1f else 1f
        for (i in 0 until mesh.triangleCount) {
            val cx = centerX(i) - halfW
            val cy = centerY(i) - halfH
            val duration = ShatterWave.shardDuration(random.next())
            durations[i] = duration
            val delay = ShatterWave.shardDelay(cx, cy, halfW, halfH, direction, incoming)
            for (v in 0..2) delays[i * 3 + v] = delay + ShatterWave.vertexStretch(random.next(), duration)

            val sx = -direction * sign
            val sy = if (cy >= 0f) sign else -sign
            val c = i * 6
            controls[c] = sx * random.range(0.1f, 0.3f) * 0.5f * mesh.width
            controls[c + 1] = sy * random.range(0.1f, 0.3f) * 1.167f * shortest
            controls[c + 2] = random.range(-0.5f, 0.5f) * depth
            controls[c + 3] = sx * random.range(0.3f, 0.6f) * 0.5f * mesh.width
            controls[c + 4] = -sy * random.range(0.3f, 0.6f) * 1.167f * shortest
            controls[c + 5] = random.range(-0.5f, 0.5f) * depth
        }
    }

    private fun centerX(i: Int) = (mesh.corners[i * 6] + mesh.corners[i * 6 + 2] + mesh.corners[i * 6 + 4]) / 3f
    private fun centerY(i: Int) = (mesh.corners[i * 6 + 1] + mesh.corners[i * 6 + 3] + mesh.corners[i * 6 + 5]) / 3f

    /** Computes every visible shard at [time] and sorts it into a depth slice. */
    fun project(time: Float) {
        sliceHead.fill(-1)
        activeCount = 0
        val halfW = mesh.width / 2f
        val halfH = mesh.height / 2f
        val cameraZ = max(mesh.width, mesh.height) * CAMERA_Z_FACTOR
        for (i in 0 until mesh.triangleCount) {
            val duration = durations[i]
            val d = i * 3
            val start = min(delays[d], min(delays[d + 1], delays[d + 2]))
            val end = max(delays[d], max(delays[d + 1], delays[d + 2])) + duration
            if (if (incoming) time <= start else time >= end) continue

            val source = i * 6
            val target = activeCount * 6
            System.arraycopy(mesh.corners, source, textures, target, 6)
            if (time <= start || time >= end) {
                System.arraycopy(mesh.corners, source, vertices, target, 6)
                push(FLAT_SLICE)
                continue
            }

            val cx = centerX(i)
            val cy = centerY(i)
            var depth = 0f
            for (v in 0..2) {
                val t = ShatterWave.easeInOutCubic(((time - delays[d + v]) / duration).coerceIn(0f, 1f))
                val scale = if (incoming) t else 1f - t
                val z = ShatterWave.loopOffset(controls[source + 2], controls[source + 5], t)
                val perspective = cameraZ / (cameraZ - z).coerceAtLeast(cameraZ * 0.25f)
                val x = cx - halfW + ShatterWave.loopOffset(controls[source], controls[source + 3], t) +
                    (mesh.corners[source + v * 2] - cx) * scale
                val y = cy - halfH + ShatterWave.loopOffset(controls[source + 1], controls[source + 4], t) +
                    (mesh.corners[source + v * 2 + 1] - cy) * scale
                vertices[target + v * 2] = halfW + x * perspective
                vertices[target + v * 2 + 1] = halfH + y * perspective
                depth += z / 3f
            }
            push(sliceOf(depth))
        }
    }

    private fun push(slice: Int) {
        nextInSlice[activeCount] = sliceHead[slice]
        sliceHead[slice] = activeCount++
    }

    private fun sliceOf(depth: Float): Int {
        val range = DEPTH_FRACTION * max(mesh.width, mesh.height)
        val offset = (abs(depth) / range * FLAT_SLICE).toInt().coerceAtMost(FLAT_SLICE - 1) + 1
        return if (depth < 0f) FLAT_SLICE - offset else FLAT_SLICE + offset
    }

    /** Copies the shards of [slice] into the two buffers and returns how many floats each holds. */
    fun collect(slice: Int, outVertices: FloatArray, outTextures: FloatArray): Int {
        var count = 0
        var shard = sliceHead[slice]
        while (shard != -1) {
            System.arraycopy(vertices, shard * 6, outVertices, count, 6)
            System.arraycopy(textures, shard * 6, outTextures, count, 6)
            count += 6
            shard = nextInSlice[shard]
        }
        return count
    }

    companion object {
        const val FLAT_SLICE = 16
        const val SLICES = FLAT_SLICE * 2 + 1
        private const val DEPTH_FRACTION = 0.22f
        private const val CAMERA_Z_FACTOR = 0.65f
    }
}

/** Draws one shatter from [outgoing] to [incoming]. Needs API 29 for hardware `drawVertices`. */
internal class ShatterRenderer(private val outgoing: Bitmap, private val incoming: Bitmap) {
    private val outgoingShader = artworkShader(outgoing)
    private val incomingShader = artworkShader(incoming)
    private val matrix = Matrix()
    private val clip = Path()

    // No anti-aliasing: it draws hairline seams between neighbouring shards.
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fadePaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
        shader = LinearGradient(
            0f, 0f, 0f, 1f,
            ARTWORK_FADE_STOPS.map { (it.second * 255f).toInt() shl 24 }.toIntArray(),
            ARTWORK_FADE_STOPS.map { it.first }.toFloatArray(),
            Shader.TileMode.CLAMP,
        )
    }

    private var mesh: ShatterMesh? = null
    private var projectedProgress = -1f
    private var vertexBuffer = FloatArray(0)
    private var textureBuffer = FloatArray(0)

    fun draw(
        canvas: Canvas,
        width: Float,
        height: Float,
        progress: Float,
        direction: Int,
        cornerRadius: Float,
        bottomFade: Float,
    ) {
        // Built once: resizing mid-wave scales the canvas, so every shard keeps its path.
        val grid = mesh ?: ShatterMesh(width, height, direction, cornerRadius).also {
            mesh = it
            vertexBuffer = FloatArray(it.triangleCount * 6)
            textureBuffer = FloatArray(it.triangleCount * 6)
        }
        if (progress != projectedProgress) {
            projectedProgress = progress
            val time = (progress / ShatterWave.SETTLE_FRACTION).coerceIn(0f, 1f) * ShatterWave.TOTAL_TIME
            grid.outgoing.project(time)
            grid.incoming.project(time)
        }
        val scaleX = width / grid.width
        val scaleY = height / grid.height
        outgoingShader.setLocalMatrix(matrix.apply { cropTo(outgoing, width, height); postScale(1f / scaleX, 1f / scaleY) })
        incomingShader.setLocalMatrix(matrix.apply { cropTo(incoming, width, height); postScale(1f / scaleX, 1f / scaleY) })
        clip.rewind()
        clip.addRoundRect(0f, 0f, grid.width, grid.height, cornerRadius / scaleX, cornerRadius / scaleY, Path.Direction.CW)

        val overflow = max(width, height) * 0.45f
        val save = if (bottomFade > 0f) {
            canvas.saveLayer(-overflow, -overflow, width + overflow, height + overflow, null)
        } else {
            canvas.save()
        }
        canvas.save()
        canvas.scale(scaleX, scaleY)
        for (slice in 0 until ShatterSlide.SLICES) {
            val flat = slice == ShatterSlide.FLAT_SLICE
            if (flat) {
                canvas.save()
                canvas.clipPath(clip)
            }
            // Alternating the order stops one cover from blanketing the other at equal depth.
            if (flat || slice % 2 == 0) {
                drawSlice(canvas, grid.outgoing, slice, outgoingShader)
                drawSlice(canvas, grid.incoming, slice, incomingShader)
            } else {
                drawSlice(canvas, grid.incoming, slice, incomingShader)
                drawSlice(canvas, grid.outgoing, slice, outgoingShader)
            }
            if (flat) canvas.restore()
        }
        canvas.restore()
        if (bottomFade > 0f) {
            fadePaint.alpha = (bottomFade.coerceAtMost(1f) * 255f).toInt()
            canvas.scale(1f, height)
            canvas.drawRect(-overflow, 0f, width + overflow, 1f + overflow / height, fadePaint)
        }
        canvas.restoreToCount(save)
    }

    private fun drawSlice(canvas: Canvas, slide: ShatterSlide, slice: Int, shader: Shader) {
        val count = slide.collect(slice, vertexBuffer, textureBuffer)
        if (count == 0) return
        paint.shader = shader
        canvas.drawVertices(
            Canvas.VertexMode.TRIANGLES, count, vertexBuffer, 0, textureBuffer, 0, null, 0, null, 0, 0, paint
        )
    }
}
