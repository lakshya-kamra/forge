package com.laksh.forge.domain.formcheck

import kotlin.math.abs
import kotlin.math.max

/**
 * Bar maths on real frame times: smoothing and velocity, rep segmentation and velocity loss.
 * Pure, so it is unit-tested on synthetic sets. The checks and score live in [FormScoring].
 */
object BarKinematics {

    /** One tracked sample: time (ms), bar position in metres (x right, h up). */
    data class Sample(val tMs: Long, val xM: Double, val hM: Double)

    /**
     * Savitzky-Golay-style local quadratic fit on the real (possibly variable-rate) PTS:
     * within +/- [halfWindowMs] of each sample, least-squares h = a + b*dt + c*dt^2. Returns
     * the smoothed height (a) and velocity (b, m/s) per sample; null where too few neighbours.
     */
    fun smooth(samples: List<Sample>, halfWindowMs: Long = 50): List<Pair<Double, Double>?> {
        val out = ArrayList<Pair<Double, Double>?>(samples.size)
        var lo = 0
        var hi = 0
        for (i in samples.indices) {
            val t = samples[i].tMs
            while (samples[lo].tMs < t - halfWindowMs) lo++
            while (hi + 1 < samples.size && samples[hi + 1].tMs <= t + halfWindowMs) hi++
            out.add(quadFit(samples, lo, hi, t))
        }
        return out
    }

    private fun quadFit(s: List<Sample>, lo: Int, hi: Int, t0: Long): Pair<Double, Double>? {
        val n = hi - lo + 1
        if (n < 3) return null
        // Normal equations in seconds around t0.
        var s0 = 0.0; var s1 = 0.0; var s2 = 0.0; var s3 = 0.0; var s4 = 0.0
        var y0 = 0.0; var y1 = 0.0; var y2 = 0.0
        for (k in lo..hi) {
            val d = (s[k].tMs - t0) / 1000.0
            val d2 = d * d
            val h = s[k].hM
            s0 += 1; s1 += d; s2 += d2; s3 += d2 * d; s4 += d2 * d2
            y0 += h; y1 += h * d; y2 += h * d2
        }
        val m = arrayOf(doubleArrayOf(s0, s1, s2), doubleArrayOf(s1, s2, s3), doubleArrayOf(s2, s3, s4))
        val r = doubleArrayOf(y0, y1, y2)
        val sol = solve3(m, r) ?: return null
        return sol[0] to sol[1]
    }

    private fun det3(m: Array<DoubleArray>) =
        m[0][0] * (m[1][1] * m[2][2] - m[1][2] * m[2][1]) -
            m[0][1] * (m[1][0] * m[2][2] - m[1][2] * m[2][0]) +
            m[0][2] * (m[1][0] * m[2][1] - m[1][1] * m[2][0])

    private fun solve3(m: Array<DoubleArray>, r: DoubleArray): DoubleArray? {
        val d = det3(m)
        if (abs(d) < 1e-12) return null
        return DoubleArray(3) { c ->
            val mc = Array(3) { row -> DoubleArray(3) { col -> if (col == c) r[row] else m[row][col] } }
            det3(mc) / d
        }
    }

    /** Indices of alternating extremes (zigzag with a minimum swing of [minSwing]). */
    fun turningPoints(h: List<Double>, minSwing: Double): List<Int> {
        if (h.size < 2) return emptyList()
        val out = mutableListOf<Int>()
        var dir = 0 // +1 rising, -1 falling, 0 unknown
        var cand = 0
        var lastConfirmed = 0
        for (i in 1 until h.size) {
            when (dir) {
                0 -> {
                    if (h[i] - h[lastConfirmed] >= minSwing) { out.add(argMin(h, lastConfirmed, i)); dir = 1; cand = i }
                    else if (h[lastConfirmed] - h[i] >= minSwing) { out.add(argMax(h, lastConfirmed, i)); dir = -1; cand = i }
                }
                1 -> if (h[i] > h[cand]) cand = i else if (h[cand] - h[i] >= minSwing) { out.add(cand); dir = -1; cand = i }
                else -> if (h[i] < h[cand]) cand = i else if (h[i] - h[cand] >= minSwing) { out.add(cand); dir = 1; cand = i }
            }
        }
        if (dir != 0) out.add(cand)
        return out
    }

    private fun argMin(h: List<Double>, a: Int, b: Int) = (a..b).minBy { h[it] }
    private fun argMax(h: List<Double>, a: Int, b: Int) = (a..b).maxBy { h[it] }

    /** A phase edge is first found where the bar is 5 % of the swing away from a stop (top, bottom, floor). */
    private const val BAND = 0.05

    /** Then it moves out to where the bar is slower than this share of the phase's top speed: the stop itself. */
    private const val STILL_FRACTION = 0.05

    /** A deadlift lowering is timed only when the clip shows the bar come back most of the way down. */
    private const val LANDED_FRACTION = 0.8

    /**
     * A segmented rep, as sample indices.
     *
     * Squat and bench: [start] leaves the top, [descentEnd] arrives at the bottom, [bottom] is the
     * lowest sample, [ascentStart] leaves the bottom, [top] is back at the top and [end] == [top].
     * A pause sits between [descentEnd] and [ascentStart], so it is never counted as descent or
     * ascent time.
     *
     * Deadlift: [start] == [ascentStart] == [bottom] is lift-off, [top] reaches lockout,
     * [lowerStart] leaves lockout and [descentEnd] is back on the floor; both are null when the
     * clip ends before the bar is back down. [end] is the landing (or the last sample).
     *
     * The concentric runs from [ascentStart] to [top]: the whole of it, from where the bar starts
     * up to where it stops, as the full-concentric 1RM speeds in the evidence are measured.
     */
    data class RepIdx(
        val start: Int,
        val bottom: Int,
        val top: Int,
        val end: Int,
        val descentEnd: Int? = bottom,
        val ascentStart: Int = bottom,
        val lowerStart: Int? = null
    )

    /**
     * Reps from the bar's vertical turning points. Squat and bench: top -> bottom -> top.
     * Deadlift: floor -> lockout -> floor. A swing must be at least 35 % of the set's range and
     * [minSwing] (10 cm for the bar in metres), so walking the bar out or a re-grip doesn't
     * count as a rep. Pose signals pass their own unit (torso lengths).
     *
     * Phase edges are found where the bar is 5 % of the swing from a stop, which is robust to a
     * pause or a lockout hold of any length; with [v] (smoothed velocity, same samples) each edge
     * then moves out to where the bar actually stops, so phase times and mean speeds cover the
     * whole movement rather than its middle 90 %.
     */
    fun segment(
        times: List<Long>,
        h: List<Double>,
        startsAtBottom: Boolean,
        minSwing: Double = 0.10,
        v: List<Double>? = null
    ): List<RepIdx> {
        if (h.size < 5) return emptyList()
        val range = h.max() - h.min()
        val tp = turningPoints(h, max(0.35 * range, minSwing))
        if (tp.size < 2) return emptyList()
        val reps = mutableListOf<RepIdx>()
        for (k in tp.indices) {
            val i = tp[k]
            val isLow = (k == 0 && h[tp[0]] < h[tp[1]]) || (k > 0 && h[i] < h[tp[k - 1]])
            if (!startsAtBottom && isLow && k > 0 && k + 1 < tp.size) {
                val p1 = tp[k - 1]; val p2 = tp[k + 1]
                val down = h[p1] - h[i]
                val up = h[p2] - h[i]
                var start = lastWhile(p1, i) { h[it] >= h[p1] - BAND * down }
                var reach = firstWhere(start, i) { h[it] <= h[i] + BAND * down } ?: i
                var leave = lastWhile(i, p2) { h[it] <= h[i] + BAND * up }
                var top = firstWhere(leave, p2) { h[it] >= h[p2] - BAND * up } ?: p2
                if (v != null) {
                    val downStill = STILL_FRACTION * peak(v, start, reach, -1)
                    val upStill = STILL_FRACTION * peak(v, leave, top, 1)
                    start = widen(v, start, -1, p1, -1, downStill)
                    reach = widen(v, reach, 1, leave, -1, downStill)
                    leave = widen(v, leave, -1, reach, 1, upStill)
                    top = widen(v, top, 1, p2, 1, upStill)
                }
                reps.add(RepIdx(start, i, top, top, descentEnd = reach, ascentStart = leave))
            } else if (startsAtBottom && isLow && k + 1 < tp.size) {
                val peakIdx = tp[k + 1]
                val next = tp.getOrNull(k + 2)
                val rise = h[peakIdx] - h[i]
                var lift = lastWhile(i, peakIdx) { h[it] <= h[i] + BAND * rise }
                var top = firstWhere(lift, peakIdx) { h[it] >= h[peakIdx] - BAND * rise } ?: peakIdx
                if (v != null) {
                    val upStill = STILL_FRACTION * peak(v, lift, top, 1)
                    lift = widen(v, lift, -1, i, 1, upStill)
                    top = widen(v, top, 1, peakIdx, 1, upStill)
                }
                // When the clip ends at lockout (or partway down) the lowering isn't in it: leave
                // it unmeasured rather than timing the hold.
                var lowerStart: Int? = null
                var land: Int? = null
                if (next != null && h[peakIdx] - h[next] >= LANDED_FRACTION * rise) {
                    val drop = h[peakIdx] - h[next]
                    var ls = firstWhere(peakIdx, next) { h[it] < h[peakIdx] - BAND * drop } ?: peakIdx
                    var ld = firstWhere(ls, next) { h[it] <= h[next] + BAND * drop } ?: next
                    if (v != null) {
                        val downStill = STILL_FRACTION * peak(v, ls, ld, -1)
                        ls = widen(v, ls, -1, top, -1, downStill)
                        ld = widen(v, ld, 1, next, -1, downStill)
                    }
                    lowerStart = ls
                    land = ld
                }
                val end = land ?: next ?: (h.size - 1)
                reps.add(RepIdx(lift, lift, top, end, descentEnd = land, ascentStart = lift, lowerStart = lowerStart))
            }
        }
        return reps.filter { times[it.end] > times[it.start] }
    }

    /** Last index in [a, b] reached from [a] while [ok] holds (at least [a]). */
    private inline fun lastWhile(a: Int, b: Int, ok: (Int) -> Boolean): Int {
        var idx = a
        for (j in a..b) if (ok(j)) idx = j else break
        return idx
    }

    private inline fun firstWhere(a: Int, b: Int, ok: (Int) -> Boolean): Int? = (a..b).firstOrNull(ok)

    /** Top speed in direction [sign] (+1 up, -1 down) over [a, b]. */
    private fun peak(v: List<Double>, a: Int, b: Int, sign: Int): Double =
        (minOf(a, b)..maxOf(a, b)).maxOfOrNull { sign * v[it] }?.coerceAtLeast(0.0) ?: 0.0

    /**
     * From [from], steps by [step] (never past [limit]) while the next sample still moves in
     * direction [sign] faster than [still]: the edge of the movement around [from].
     */
    private fun widen(v: List<Double>, from: Int, step: Int, limit: Int, sign: Int, still: Double): Int {
        var k = from
        while (true) {
            val n = k + step
            if (if (step > 0) n > limit else n < limit) break
            if (sign * v[n] <= still) break
            k = n
        }
        return k
    }

    /** First rep vs last rep, % (the definition the velocity-loss evidence uses). */
    fun velocityLossPct(meanConcentric: List<Double?>): Double? {
        val v = meanConcentric.filterNotNull()
        if (v.size < 2 || v.first() <= 0.0) return null
        return (v.first() - v.last()) / v.first() * 100
    }
}
