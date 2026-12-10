package com.laksh.forge.domain.formcheck

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Follows the plate frame to frame by normalised cross-correlation (tech.md section 3):
 * search around a constant-velocity prediction, coarse (step 2) then fine, sub-pixel peak by
 * a parabola fit. A match counts at NCC >= 0.6; the template only learns (10 % blend) from
 * matches >= 0.85, and the original template is re-tried every 15 frames so slow drift can't
 * walk the tracker off the plate. Pure Kotlin, no OpenCV.
 *
 * Coordinates are in the [Luma] the tracker is fed; the template is a square of side
 * 2 * [half] + 1 centred on the plate.
 */
class BarTracker(first: Luma, cx: Float, cy: Float, private val half: Int) {

    data class Match(val x: Float, val y: Float, val score: Float, val tracked: Boolean)

    private val side = 2 * half + 1
    private val original: FloatArray = crop(first, cx, cy)
    private var template: FloatArray = original.copyOf()
    private var x = cx
    private var y = cy
    private var vx = 0f
    private var vy = 0f
    private var misses = 0
    private var frame = 0

    /** Consecutive frames without an accepted match. */
    val missCount: Int get() = misses

    /**
     * Re-centres the search on a point the pose says the plate should be near (wrist or
     * shoulder plus the offset seen at calibration; tech.md section 3, "Recover"). The
     * template is kept, so the next accepted match still has to look like the plate.
     */
    fun recenter(cx: Float, cy: Float) {
        x = cx
        y = cy
        vx = 0f
        vy = 0f
    }

    fun track(img: Luma): Match {
        frame++
        val px = x + vx
        val py = y + vy
        // Widen the search after misses: the plate may have moved fast or been occluded.
        val radius = (half * (if (misses == 0) 0.8f else 1.6f) + max(kotlin.math.abs(vx), kotlin.math.abs(vy))).toInt().coerceAtLeast(6)
        var best = search(img, template, px, py, radius)
        if (frame % REANCHOR_EVERY == 0) {
            val anchored = search(img, original, px, py, radius)
            if (anchored.score >= ACCEPT) best = anchored
        }
        // Drift correction (Matthews et al. 2004): the learned template finds the plate, the
        // calibration template - which can't drift - pins down where it is. Without this the
        // learned template creeps a fraction of a pixel per update and walks off the plate
        // while still scoring as a confident match.
        if (best.score >= ACCEPT) {
            val pinned = search(img, original, best.x, best.y, PIN_RADIUS)
            if (pinned.score >= ACCEPT && pinned.score >= best.score - PIN_SLACK &&
                kotlin.math.abs(pinned.x - best.x) <= PIN_RADIUS && kotlin.math.abs(pinned.y - best.y) <= PIN_RADIUS
            ) best = pinned.copy(score = max(pinned.score, best.score))
        }
        return if (best.score >= ACCEPT) {
            vx = best.x - x
            vy = best.y - y
            x = best.x
            y = best.y
            misses = 0
            if (best.score >= LEARN) {
                val fresh = crop(img, x, y)
                for (i in template.indices) template[i] = 0.9f * template[i] + 0.1f * fresh[i]
            }
            best.copy(tracked = true)
        } else {
            misses++
            // Coast on the prediction for a few frames, then stop guessing the motion.
            if (misses > 3) { vx = 0f; vy = 0f } else { x = px; y = py }
            Match(x, y, best.score, tracked = false)
        }
    }

    /**
     * The template centred exactly on (cx, cy), sampled bilinearly. Cropping at a truncated
     * integer position instead biases every learned update by up to a pixel, and the 10 %
     * blend compounds that into drift.
     */
    private fun crop(img: Luma, cx: Float, cy: Float): FloatArray {
        val out = FloatArray(side * side)
        for (j in 0 until side) for (i in 0 until side) {
            out[j * side + i] = img.sample(cx - half + i, cy - half + j)
        }
        return out
    }

    private fun search(img: Luma, tpl: FloatArray, px: Float, py: Float, radius: Int): Match {
        val mean = tpl.average().toFloat()
        val t = FloatArray(tpl.size) { tpl[it] - mean }
        var tNorm = 0.0
        for (v in t) tNorm += v * v
        if (tNorm < 1e-6) return Match(px, py, 0f, false)
        tNorm = sqrt(tNorm)

        val minX = half
        val minY = half
        val maxX = img.width - 1 - half
        val maxY = img.height - 1 - half
        if (maxX < minX || maxY < minY) return Match(px, py, 0f, false)
        val x0 = (px.toInt() - radius).coerceIn(minX, maxX)
        val x1 = (px.toInt() + radius).coerceIn(minX, maxX)
        val y0 = (py.toInt() - radius).coerceIn(minY, maxY)
        val y1 = (py.toInt() + radius).coerceIn(minY, maxY)

        fun ncc(cx: Int, cy: Int): Float {
            var sI = 0.0
            var sII = 0.0
            var sTI = 0.0
            var k = 0
            for (j in -half..half) {
                val row = (cy + j) * img.width
                for (i in -half..half) {
                    val v = img.px[row + cx + i]
                    sI += v; sII += v * v; sTI += t[k] * v
                    k++
                }
            }
            val n = tpl.size
            val varI = sII - sI * sI / n
            if (varI < 1e-6) return 0f
            return (sTI / (tNorm * sqrt(varI))).toFloat()
        }

        var bx = x0; var by = y0; var bs = -2f
        var yy = y0
        while (yy <= y1) {
            var xx = x0
            while (xx <= x1) {
                val s = ncc(xx, yy)
                if (s > bs) { bs = s; bx = xx; by = yy }
                xx += 2
            }
            yy += 2
        }
        val cx0 = bx; val cy0 = by
        for (yy2 in max(minY, cy0 - 1)..min(maxY, cy0 + 1)) for (xx2 in max(minX, cx0 - 1)..min(maxX, cx0 + 1)) {
            val s = ncc(xx2, yy2)
            if (s > bs) { bs = s; bx = xx2; by = yy2 }
        }
        // Sub-pixel: a parabola through the peak and its neighbours on each axis.
        fun parabola(m: Float, c: Float, p: Float): Float {
            val d = m - 2 * c + p
            return if (d < 0f) (0.5f * (m - p) / d).coerceIn(-0.5f, 0.5f) else 0f
        }
        val sx = if (bx in (minX + 1) until maxX) parabola(ncc(bx - 1, by), bs, ncc(bx + 1, by)) else 0f
        val sy = if (by in (minY + 1) until maxY) parabola(ncc(bx, by - 1), bs, ncc(bx, by + 1)) else 0f
        return Match(bx + sx, by + sy, bs, false)
    }

    companion object {
        const val ACCEPT = 0.6f
        const val LEARN = 0.85f
        const val REANCHOR_EVERY = 15
        /** Pixels around the learned match where the calibration template may pin the plate. */
        private const val PIN_RADIUS = 3
        /** How much lower than the learned match the pinned match may score and still win. */
        private const val PIN_SLACK = 0.15f
    }
}

/**
 * Where the calibrated plate lands in the tracking image of a decoded frame [frameWidth] wide,
 * and the metres per tracking pixel. The scale is the one [Luma] really builds the image at
 * (clamped the same way), so positions, radius and metres-per-pixel all match the image.
 */
internal class TrackSetup(val scale: Float, val cx: Float, val cy: Float, val radius: Float, val metresPerPx: Double) {
    companion object {
        fun of(plate: PlateCalibration, frameWidth: Int, trackRadius: Float): TrackSetup {
            // The decoded frame is upright at full size; the calibration frame was a downscaled
            // copy of the same picture.
            val k = frameWidth.toFloat() / plate.frameWidth
            val rFull = plate.radiusPx * k
            val scale = Luma.clampScale(trackRadius / rFull)
            val r = rFull * scale
            return TrackSetup(scale, plate.centerX * k * scale, plate.centerY * k * scale, r, plate.diameterM / (2 * r))
        }
    }
}

/**
 * Where the plate sits relative to the pose joint that carries it (wrist on bench and deadlift,
 * shoulder on a squat), so a lost plate can be looked for near the body. Learned per side only
 * from frames where the tracker matched the plate confidently and the joint was seen, as a
 * running median of the last [window] such frames: the clip may open before the lifter holds
 * the bar (standing behind a deadlift bar, walking to the rack), so no single frame is trusted.
 */
internal class PlateProxy(private val window: Int = 15, private val minFrames: Int = 5) {
    private val dx = HashMap<BodySide, ArrayDeque<Float>>()
    private val dy = HashMap<BodySide, ArrayDeque<Float>>()

    fun learn(side: BodySide, jointX: Float, jointY: Float, plateX: Float, plateY: Float) {
        val xs = dx.getOrPut(side) { ArrayDeque() }
        val ys = dy.getOrPut(side) { ArrayDeque() }
        xs.addLast(plateX - jointX)
        ys.addLast(plateY - jointY)
        while (xs.size > window) xs.removeFirst()
        while (ys.size > window) ys.removeFirst()
    }

    /** Where the plate should be, given the joint on [side]; null until enough frames were learned. */
    fun predict(side: BodySide, jointX: Float, jointY: Float): Pair<Float, Float>? {
        val xs = dx[side] ?: return null
        val ys = dy[side] ?: return null
        if (xs.size < minFrames) return null
        return (jointX + median(xs)) to (jointY + median(ys))
    }

    private fun median(v: Collection<Float>): Float {
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }
}
