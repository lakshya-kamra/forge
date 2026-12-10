package com.laksh.forge.domain.formcheck

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** A grayscale image, row-major, values 0..255. Pure, so the tracking maths runs on the JVM. */
class Luma(val width: Int, val height: Int, val px: FloatArray) {
    operator fun get(x: Int, y: Int): Float = px[y * width + x]

    /** Bilinear sample; clamps at the edges. */
    fun sample(x: Float, y: Float): Float {
        val cx = x.coerceIn(0f, (width - 1).toFloat())
        val cy = y.coerceIn(0f, (height - 1).toFloat())
        val x0 = cx.toInt()
        val y0 = cy.toInt()
        val x1 = min(x0 + 1, width - 1)
        val y1 = min(y0 + 1, height - 1)
        val fx = cx - x0
        val fy = cy - y0
        val a = this[x0, y0] + (this[x1, y0] - this[x0, y0]) * fx
        val b = this[x0, y1] + (this[x1, y1] - this[x0, y1]) * fx
        return a + (b - a) * fy
    }

    companion object {
        const val MIN_SCALE = 0.05f

        /**
         * The scale [from] really uses. Callers that turn tracking-image pixels back into frame
         * positions or metres must use this too, or a very large plate (a 4K close-up) gets a
         * tracking image at one scale and positions at another.
         */
        fun clampScale(scale: Float): Float = if (scale.isNaN()) 1f else scale.coerceIn(MIN_SCALE, 1f)

        /**
         * Box-downscales a bitmap to [scale] (<= 1) of its size into luminance. Reads one row
         * at a time so no full-frame int array is held.
         */
        fun from(bitmap: Bitmap, scale: Float): Luma {
            val s = clampScale(scale)
            return box(bitmap, max(1, (bitmap.width * s).toInt()), max(1, (bitmap.height * s).toInt()), s, s)
        }

        /**
         * [from] for big video frames, with the same output size and geometry (a frame pixel x
         * lands at x * scale). The frame is first halved natively - each exact 2x bilinear step
         * averages 2x2 pixels, a box filter - while it stays at least twice the target size, so
         * the per-pixel pass reads a few hundred pixels across instead of a whole 4K frame.
         */
        fun fromLarge(bitmap: Bitmap, scale: Float): Luma {
            val s = clampScale(scale)
            val w = max(1, (bitmap.width * s).toInt())
            val h = max(1, (bitmap.height * s).toInt())
            var img = bitmap
            while (img.width / 2 >= 2 * w && img.height / 2 >= 2 * h) {
                val half = Bitmap.createScaledBitmap(img, img.width / 2, img.height / 2, true)
                if (img !== bitmap) img.recycle()
                img = half
            }
            if (img === bitmap) return box(bitmap, w, h, s, s)
            return try {
                box(img, w, h, s * bitmap.width / img.width, s * bitmap.height / img.height)
            } finally {
                img.recycle()
            }
        }

        /** Luminance box average of [bitmap] into [w] x [h]; source pixel (x, y) goes to (x * sx, y * sy). */
        private fun box(bitmap: Bitmap, w: Int, h: Int, sx: Float, sy: Float): Luma {
            val out = FloatArray(w * h)
            val counts = IntArray(w * h)
            val row = IntArray(bitmap.width)
            for (y in 0 until bitmap.height) {
                val ty = min(h - 1, (y * sy).toInt())
                bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
                val base = ty * w
                for (x in 0 until bitmap.width) {
                    val c = row[x]
                    val l = 0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)
                    val i = base + min(w - 1, (x * sx).toInt())
                    out[i] += l
                    counts[i]++
                }
            }
            for (i in out.indices) if (counts[i] > 0) out[i] /= counts[i]
            return Luma(w, h, out)
        }
    }
}

/**
 * Finds the plate rim around a tap with a radial-gradient vote (tech.md section 3): 64 rays
 * from the tap, every clear edge on each ray, then the LARGEST radius that most rays agree on,
 * and a least-squares circle through those edges.
 *
 * Taking the single strongest edge per ray is not enough: a painted rim, a raised lip, the
 * label ring or the hub is often a stronger edge than the plate's outline, and fitting one of
 * those shrinks the radius - which inflates every distance and speed by the same ratio (an
 * inner rim at 87 % of the outline reads 15 % fast). Those features are concentric with the
 * outline, so they also win the vote; the outline is the largest of them. Background edges
 * (rack, legs, other kit) aren't concentric, so they don't gather support across rays.
 */
object PlateFinder {

    private const val RAYS = 64
    private const val MIN_RADIUS = 6f
    /** Weakest gradient (0-255 luma over 3 px) that counts as an edge at all. */
    private const val MIN_EDGE = 12f
    /** An edge must be at least this share of its ray's strongest edge to be a candidate. */
    private const val EDGE_SHARE = 0.35f
    /** Edges within this share of a radius count as the same circle when picking the outline. */
    private const val OUTLINE_TOL = 0.04f
    /** Outline votes from the centre; the second re-centres on the first's circle. */
    private const val OUTLINE_PASSES = 2
    /** A radius is well supported when it has this share of the best-supported radius's rays. */
    private const val AGREE_SHARE = 0.7f

    fun fitRim(frame: Bitmap, tapX: Float, tapY: Float): PlateFit? {
        // Work at <= 640 px on the long edge; the rim is a large, high-contrast circle.
        val scale = min(1f, 640f / max(frame.width, frame.height))
        val luma = Luma.from(frame, scale)
        val fit = fitRim(luma, tapX * scale, tapY * scale) ?: return null
        return PlateFit(fit.centerX / scale, fit.centerY / scale, fit.radiusPx / scale, fit.ellipseRatio)
    }

    fun fitRim(img: Luma, tapX: Float, tapY: Float): PlateFit? {
        if (tapX !in 0f..(img.width - 1f) || tapY !in 0f..(img.height - 1f)) return null
        // A tap is rarely dead centre, and off centre the rim's distance varies around the
        // circle. Painted rims, lips and the hub are concentric with the outline, so the strongest
        // edge on each ray - whichever ring it lands on - finds the centre. From that centre a
        // tight vote picks the outline itself.
        val centre = strongestRing(img, tapX, tapY) ?: return null
        var cx = centre.first
        var cy = centre.second
        var circle: Triple<Float, Float, Float>? = null
        var edges: Pair<List<Float>, List<Float>>? = null
        repeat(OUTLINE_PASSES) {
            if (cx !in 0f..(img.width - 1f) || cy !in 0f..(img.height - 1f)) return null
            val e = vote(img, cx, cy, OUTLINE_TOL) ?: return circle?.let { c -> edges?.let { finish(c, it) } }
            val c = fitCircle(e.first, e.second) ?: return null
            if (c.third < MIN_RADIUS) return null
            circle = c
            edges = e
            cx = c.first
            cy = c.second
        }
        return finish(circle ?: return null, edges ?: return null)
    }

    /** Circle through the strongest edge on each ray (those agreeing with the median radius). */
    private fun strongestRing(img: Luma, tapX: Float, tapY: Float): Triple<Float, Float, Float>? {
        val rMax = min(img.width, img.height) * 0.35f
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        val rs = ArrayList<Float>()
        for (k in 0 until RAYS) {
            val a = 2.0 * Math.PI * k / RAYS
            val dx = cos(a).toFloat()
            val dy = sin(a).toFloat()
            var bestR = -1f
            var bestG = 0f
            var r = MIN_RADIUS
            while (r < rMax) {
                val g = abs(img.sample(tapX + dx * (r + 1.5f), tapY + dy * (r + 1.5f)) - img.sample(tapX + dx * (r - 1.5f), tapY + dy * (r - 1.5f)))
                if (g > bestG) { bestG = g; bestR = r }
                r += 1f
            }
            if (bestG < MIN_EDGE) continue
            xs += tapX + dx * bestR
            ys += tapY + dy * bestR
            rs += bestR
        }
        if (rs.size < RAYS / 3) return null
        val median = rs.sorted()[rs.size / 2]
        val keep = rs.indices.filter { abs(rs[it] - median) <= 0.2f * median }
        if (keep.size < RAYS / 3) return null
        return fitCircle(keep.map { xs[it] }, keep.map { ys[it] })
    }

    /**
     * Edge points of the largest circle around (cx, cy) that most rays agree on. Edges within
     * [tolShare] of a radius count as the same circle.
     */
    private fun vote(img: Luma, cx: Float, cy: Float, tolShare: Float): Pair<List<Float>, List<Float>>? {
        val rMax = min(img.width, img.height) * 0.35f
        val steps = max(0, (rMax - MIN_RADIUS).toInt())
        if (steps < 3) return null
        // Every local gradient peak on each ray that is a clear edge in its own right.
        val candidates = Array(RAYS) { FloatArray(0) }
        for (k in 0 until RAYS) {
            val a = 2.0 * Math.PI * k / RAYS
            val dx = cos(a).toFloat()
            val dy = sin(a).toFloat()
            val g = FloatArray(steps) { i ->
                val r = MIN_RADIUS + i
                abs(img.sample(cx + dx * (r + 1.5f), cy + dy * (r + 1.5f)) - img.sample(cx + dx * (r - 1.5f), cy + dy * (r - 1.5f)))
            }
            val rayMax = g.maxOrNull() ?: 0f
            if (rayMax < MIN_EDGE) continue
            val floor = max(MIN_EDGE, EDGE_SHARE * rayMax)
            val peaks = ArrayList<Float>()
            for (i in g.indices) {
                val left = if (i > 0) g[i - 1] else -1f
                val right = if (i < g.size - 1) g[i + 1] else -1f
                if (g[i] >= floor && g[i] >= left && g[i] > right) peaks += MIN_RADIUS + i
            }
            candidates[k] = peaks.toFloatArray()
        }
        fun tol(r: Float) = max(2f, tolShare * r)
        val radii = (0 until steps).map { MIN_RADIUS + it }
        val supports = radii.map { r -> candidates.count { c -> c.any { abs(it - r) <= tol(r) } } }
        val best = supports.maxOrNull() ?: 0
        if (best < RAYS / 3) return null
        val need = max(RAYS / 3, (AGREE_SHARE * best).toInt())
        // The largest well-supported radius, then the best-supported radius near it.
        val outer = radii.indices.last { supports[it] >= need }
        val pick = radii.indices.filter { abs(radii[it] - radii[outer]) <= tol(radii[outer]) }.maxBy { supports[it] }
        val r0 = radii[pick]
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        for (k in 0 until RAYS) {
            // The outermost edge near r0, so a ring just inside the outline can't be chosen.
            val r = candidates[k].filter { abs(it - r0) <= tol(r0) }.maxOrNull() ?: continue
            val a = 2.0 * Math.PI * k / RAYS
            xs += cx + cos(a).toFloat() * r
            ys += cy + sin(a).toFloat() * r
        }
        return if (xs.size < RAYS / 3) null else xs to ys
    }

    private fun finish(circle: Triple<Float, Float, Float>, edges: Pair<List<Float>, List<Float>>): PlateFit {
        val (xs, ys) = edges
        // Rim distances along the near-horizontal and near-vertical directions give the ellipse ratio.
        var hSum = 0.0; var hN = 0; var vSum = 0.0; var vN = 0
        for (k in xs.indices) {
            val ex = xs[k] - circle.first
            val ey = ys[k] - circle.second
            val d = hypot(ex.toDouble(), ey.toDouble())
            if (d < 1e-6) continue
            if (abs(ex / d) > 0.8) { hSum += d; hN++ } else if (abs(ey / d) > 0.8) { vSum += d; vN++ }
        }
        val ratio = if (hN > 0 && vN > 0) (min(hSum / hN, vSum / vN) / max(hSum / hN, vSum / vN)).toFloat() else 1f
        return PlateFit(circle.first, circle.second, circle.third, ratio)
    }

    /** Algebraic (Kasa) circle fit. Returns centre x, centre y, radius. */
    internal fun fitCircle(xs: List<Float>, ys: List<Float>): Triple<Float, Float, Float>? {
        val n = xs.size
        if (n < 3) return null
        val mx = xs.average()
        val my = ys.average()
        var suu = 0.0; var svv = 0.0; var suv = 0.0; var suuu = 0.0; var svvv = 0.0; var suvv = 0.0; var svuu = 0.0
        for (i in 0 until n) {
            val u = xs[i] - mx
            val v = ys[i] - my
            suu += u * u; svv += v * v; suv += u * v
            suuu += u * u * u; svvv += v * v * v; suvv += u * v * v; svuu += v * u * u
        }
        val det = suu * svv - suv * suv
        if (abs(det) < 1e-9) return null
        val b1 = 0.5 * (suuu + suvv)
        val b2 = 0.5 * (svvv + svuu)
        val uc = (b1 * svv - b2 * suv) / det
        val vc = (suu * b2 - suv * b1) / det
        val r = sqrt(uc * uc + vc * vc + (suu + svv) / n)
        return Triple((uc + mx).toFloat(), (vc + my).toFloat(), r.toFloat())
    }
}
