package com.laksh.forge.domain.formcheck

import kotlin.math.abs
import kotlin.math.roundToInt

/** One frame of plate tracking, in tracking-image pixels. */
internal class BarObservation(val x: Float, val y: Float, val tracked: Boolean)

/** Plate tracking for a clip: one observation per analysed frame, plus the plate scale. */
internal class BarTrack(
    val observations: List<BarObservation>,
    val imageWidth: Int,
    val imageHeight: Int,
    val metresPerPx: Double
)

/**
 * Joins what the decode loop measured - the plate per frame and the pose per (pose) frame -
 * into reps, per-frame overlay values and the score. Pure, so whole synthetic sets run
 * through it in unit tests.
 *
 * Reps come from the bar's vertical turning points when a plate was tracked, confirmed by
 * the body's own motion (a bar "rep" the hips or wrists didn't make is a tracker jump);
 * without a plate they come from the pose (hip for squats, wrist for bench and deadlift).
 */
internal object FormAssembly {

    /** Pose rep signals are in torso lengths; ~0.2 is about the 10 cm the bar needs. */
    private const val POSE_MIN_SWING = 0.2

    /** A bar rep is kept only if the body's signal moved at least this share of its set range. */
    private const val GHOST_FRACTION = 0.3

    /** How far from a rep event to look for a frame with the joints an angle needs. */
    private const val LEAN_SEARCH_MS = 100L

    private const val BOTTOM_PHASE_MS = 80L

    /** A smoothed vertical signal on a subset of frames. [x] and [v] exist for the bar only. */
    private class Series(
        val frameIdx: List<Int>,
        val times: List<Long>,
        val h: List<Double>,
        val v: List<Double>?,
        val x: List<Double>?
    )

    private class RepSpan(
        val startMs: Long,
        /** Squat and bench: the bar arrives at the bottom. Deadlift: lift-off. */
        val bottomMs: Long,
        /** The bar starts up (after any pause at the bottom). */
        val ascentStartMs: Long,
        val topMs: Long,
        val endMs: Long,
        val descentS: Double?,
        val ascentS: Double?,
        val meanUp: Double?,
        val peakUp: Double?,
        val driftM: Double?,
        val touchXM: Double?,
        /** When the rise first reached a third of its height (the "hips shoot up" window). */
        val thirdUpMs: Long,
        /** Deadlift: when the bar left lockout on the way down (the hold before it is lockout). */
        val lowerStartMs: Long? = null,
        /** Deadlift: when the bar was back on the floor. */
        val lowerEndMs: Long? = null
    )

    fun assemble(
        lift: Lift,
        fps: Double,
        durationMs: Long,
        frameTimes: List<Long>,
        bar: BarTrack?,
        pose: List<PoseSample>?,
        aspect: Double,
        warnings: List<String>
    ): FormAnalysis {
        val kind = lift.kind
        val notes = warnings.toMutableList()

        // ---- bar
        var plateFraction: Double? = null
        var barSeries: Series? = null
        if (bar != null && bar.observations.isNotEmpty()) {
            val obs = bar.observations
            val trackedIdx = obs.indices.filter { obs[it].tracked && it < frameTimes.size }
            val fraction = trackedIdx.size.toDouble() / obs.size
            plateFraction = fraction
            if (fraction < QualityGate.MIN_PLATE_TRACKED) {
                notes += "The plate was lost in ${pct(1 - fraction)}% of frames; those frames are left out."
            }
            val m = bar.metresPerPx
            val samples = trackedIdx.map { BarKinematics.Sample(frameTimes[it], obs[it].x * m, -obs[it].y * m) }
            val smooth = BarKinematics.smooth(samples)
            val good = samples.indices.filter { smooth[it] != null }
            barSeries = Series(
                frameIdx = good.map { trackedIdx[it] },
                times = good.map { samples[it].tMs },
                h = good.map { smooth[it]!!.first },
                v = good.map { smooth[it]!!.second },
                x = good.map { samples[it].xM }
            )
        }

        // ---- pose
        var track: PoseTrack? = null
        var quality: PoseQuality? = null
        if (pose != null) {
            val found = pose.filter { s -> s.presence.any { it > 0f } }
            if (found.isEmpty()) {
                quality = PoseQuality(BodySide.LEFT, 0.0, 0.0, null)
                notes += "No person was found in the video, so joints, depth and torso angle weren't measured."
            } else {
                val side = PoseMath.chooseSide(found)
                track = PoseMath.track(found, side, frameTimes)
                val q = PoseMath.quality(pose, side, kind, aspect)
                quality = q
                if (q.coverage < QualityGate.MIN_COVERAGE) {
                    notes += "The body was out of frame or not found in ${pct(1 - q.coverage)}% of frames."
                }
                val ratio = q.sideOnRatio
                if (ratio != null && ratio > QualityGate.MAX_SIDE_ON_RATIO) {
                    notes += "The body looks turned toward the camera. Film side-on: from an angle, joint angles can be off by 15-30°."
                }
            }
        }

        // ---- reps
        val poseSeries = track?.let { t -> PoseMath.repSignal(t, kind, aspect) }?.let { (_, values) ->
            val idx = values.indices.filter { values[it] != null }
            val times = idx.map { frameTimes[it] }
            val h = idx.map { values[it]!! }
            // Velocity (torso lengths/s) only to find where the movement stops; never shown.
            val v = BarKinematics.smooth(times.indices.map { BarKinematics.Sample(times[it], 0.0, h[it]) }).map { it?.second ?: 0.0 }
            Series(idx, times, h, v, null)
        }
        var spans: List<RepSpan> = emptyList()
        if (barSeries != null) {
            spans = spansFrom(barSeries, BarKinematics.segment(barSeries.times, barSeries.h, lift.startsAtBottom, v = barSeries.v), kind, lift.startsAtBottom, metres = true)
            if (spans.isNotEmpty() && poseSeries != null && poseSeries.h.size >= 5) {
                val range = poseSeries.h.max() - poseSeries.h.min()
                val kept = spans.filter { sp ->
                    val inRep = poseSeries.times.indices.filter { poseSeries.times[it] in sp.startMs..sp.endMs }.map { poseSeries.h[it] }
                    inRep.size < 5 || inRep.max() - inRep.min() >= GHOST_FRACTION * range
                }
                val dropped = spans.size - kept.size
                if (dropped > 0) {
                    notes += "Left out $dropped bar movement${if (dropped == 1) "" else "s"} the body didn't make (the plate tracker likely jumped)."
                    spans = kept
                }
            }
        }
        if (spans.isEmpty() && poseSeries != null) {
            spans = spansFrom(
                poseSeries,
                BarKinematics.segment(poseSeries.times, poseSeries.h, lift.startsAtBottom, minSwing = POSE_MIN_SWING, v = poseSeries.v),
                kind, lift.startsAtBottom, metres = false
            )
        }
        if (spans.isEmpty() && (barSeries != null || poseSeries != null)) notes += "No full reps were found in the video."
        if (lift.startsAtBottom && spans.isNotEmpty() && spans.last().lowerStartMs == null) {
            notes += "The video ends before the last rep was lowered, so that lowering wasn't timed."
        }

        // The plate centre, normalised like the pose. On a squat the bar sits on the upper back,
        // so it stands in for the shoulder joint the near plate hides in a side-on view.
        val barPoint: ((Int) -> NPoint?)? = if (kind == LiftKind.SQUAT && bar != null) { i ->
            bar.observations.getOrNull(i)?.takeIf { it.tracked }?.let { NPoint(it.x / bar.imageWidth, it.y / bar.imageHeight) }
        } else null

        // ---- per-rep pose metrics
        val reps = spans.mapIndexed { n, sp ->
            var depth: Double? = null
            var hipAboveKnee: Double? = null
            var torsoChange: Double? = null
            if (track != null) {
                if (kind == LiftKind.SQUAT) {
                    var best = Double.MAX_VALUE
                    var bestIdx = -1
                    var count = 0
                    for (i in frameRange(frameTimes, (sp.startMs + sp.bottomMs) / 2, (sp.ascentStartMs + sp.topMs) / 2)) {
                        val hip = track.at(BodyJoint.HIP, i) ?: continue
                        val knee = track.at(BodyJoint.KNEE, i) ?: continue
                        val a = PoseMath.thighDegAboveFlat(hip, knee, aspect)
                        count++
                        if (a < best) { best = a; bestIdx = i }
                    }
                    if (count >= 3) {
                        depth = best
                        if (bar != null) {
                            val hip = track.at(BodyJoint.HIP, bestIdx)!!
                            val knee = track.at(BodyJoint.KNEE, bestIdx)!!
                            hipAboveKnee = (knee.y - hip.y) * bar.imageHeight * bar.metresPerPx
                        }
                    }
                }
                if ((kind == LiftKind.SQUAT || kind == LiftKind.DEADLIFT) && sp.thirdUpMs > sp.ascentStartMs) {
                    // The same upper point at both moments: the shoulder joint, or on a squat the
                    // bar on the upper back when the plate hides the shoulder.
                    fun change(upper: (Int) -> NPoint?): Double? {
                        val atBottom = leanAt(track, frameTimes, sp.ascentStartMs, aspect, upper) ?: return null
                        val atThird = leanAt(track, frameTimes, sp.thirdUpMs, aspect, upper) ?: return null
                        return atThird - atBottom
                    }
                    torsoChange = change { track.at(BodyJoint.SHOULDER, it) } ?: barPoint?.let { change(it) }
                }
            }
            RepResult(
                index = n,
                startMs = sp.startMs,
                // Squat and bench: when the bar arrives at the bottom; deadlift: lift-off.
                bottomMs = sp.bottomMs,
                endMs = sp.endMs,
                descentS = sp.descentS,
                ascentS = sp.ascentS,
                meanConcentricMs = sp.meanUp,
                peakConcentricMs = sp.peakUp,
                depthDegAboveFlat = depth,
                barDriftM = sp.driftM,
                torsoChangeDeg = torsoChange,
                hipAboveKneeM = hipAboveKnee,
                touchXM = sp.touchXM
            )
        }

        // ---- per-frame overlay values
        val barAt = HashMap<Int, Int>()
        barSeries?.frameIdx?.forEachIndexed { g, fi -> barAt[fi] = g }
        val floor = barSeries?.h?.minOrNull() ?: 0.0
        val frames = frameTimes.indices.map { i ->
            val t = frameTimes[i]
            val ob = bar?.observations?.getOrNull(i)
            val g = barAt[i]
            val repIdx = spans.indexOfFirst { t in it.startMs..it.endMs }.takeIf { it >= 0 }
            val hip = track?.at(BodyJoint.HIP, i)
            val knee = track?.at(BodyJoint.KNEE, i)
            FrameResult(
                tMs = t,
                shoulder = track?.at(BodyJoint.SHOULDER, i),
                elbow = track?.at(BodyJoint.ELBOW, i),
                wrist = track?.at(BodyJoint.WRIST, i),
                hip = hip,
                knee = knee,
                ankle = track?.at(BodyJoint.ANKLE, i),
                bar = if (ob != null && bar != null) NPoint(ob.x / bar.imageWidth, ob.y / bar.imageHeight) else null,
                barTracked = ob?.tracked == true,
                barHeightM = g?.let { barSeries!!.h[it] - floor },
                velocityMs = g?.let { barSeries!!.v!![it] },
                phase = phaseAt(t, repIdx, spans, lift.startsAtBottom),
                repIndex = repIdx,
                thighDegAboveFlat = if (kind == LiftKind.SQUAT && hip != null && knee != null) PoseMath.thighDegAboveFlat(hip, knee, aspect) else null
            )
        }

        val score = FormScoring.score(lift, reps, QualityGate(fps, plateFraction, quality))
        return FormAnalysis(
            fps = fps,
            durationMs = durationMs,
            frames = frames,
            reps = reps,
            score = score,
            velocityLossPct = BarKinematics.velocityLossPct(reps.map { it.meanConcentricMs }),
            warnings = notes
        )
    }

    /**
     * Phase times and speeds from the segmented edges ([BarKinematics.RepIdx]): a pause at the
     * bottom or a lockout hold belongs to neither the way down nor the way up, and the mean
     * concentric speed covers the whole rise, as the 1RM speeds it is compared with do.
     */
    private fun spansFrom(s: Series, idx: List<BarKinematics.RepIdx>, kind: LiftKind, startsAtBottom: Boolean, metres: Boolean): List<RepSpan> =
        idx.map { r ->
            val t = s.times
            val h = s.h
            val up0 = r.ascentStart
            val up1 = r.top
            val ascentS = (t[up1] - t[up0]) / 1000.0
            val descentS = if (startsAtBottom) {
                val a = r.lowerStart
                val b = r.descentEnd
                if (a != null && b != null) (t[b] - t[a]) / 1000.0 else null
            } else (t[r.descentEnd ?: r.bottom] - t[r.start]) / 1000.0
            val target = h[up0] + (h[up1] - h[up0]) / 3
            val third = (up0..up1).firstOrNull { h[it] >= target } ?: up1
            RepSpan(
                startMs = t[r.start],
                bottomMs = if (startsAtBottom) t[up0] else t[r.descentEnd ?: r.bottom],
                ascentStartMs = t[up0],
                topMs = t[up1],
                endMs = t[r.end],
                descentS = descentS?.takeIf { it > 0 },
                ascentS = ascentS,
                meanUp = if (metres && ascentS > 0) (h[up1] - h[up0]) / ascentS else null,
                peakUp = if (metres) s.v?.let { v -> (up0..up1).maxOfOrNull { v[it] } } else null,
                driftM = s.x?.let { x -> (r.start..r.end).map { x[it] }.let { it.max() - it.min() } },
                touchXM = if (kind == LiftKind.BENCH) s.x?.get(r.bottom) else null,
                thirdUpMs = t[third],
                lowerStartMs = r.lowerStart?.let { t[it] },
                lowerEndMs = if (startsAtBottom) r.descentEnd?.let { t[it] } else null
            )
        }

    private fun phaseAt(t: Long, repIdx: Int?, spans: List<RepSpan>, startsAtBottom: Boolean): Phase? {
        if (spans.isEmpty()) return null
        // Between reps a squat or bench stands at lockout; a deadlift rests on the floor.
        val sp = repIdx?.let { spans[it] } ?: return when {
            t < spans.first().startMs -> Phase.SETUP
            startsAtBottom -> Phase.BOTTOM
            else -> Phase.LOCKOUT
        }
        return if (startsAtBottom) {
            val lowerStart = sp.lowerStartMs
            val lowerEnd = sp.lowerEndMs
            when {
                t <= sp.ascentStartMs + BOTTOM_PHASE_MS -> Phase.BOTTOM
                t <= sp.topMs -> Phase.ASCENT
                // No lowering in the clip: it ends while the bar is still held at lockout.
                lowerStart == null || t < lowerStart -> Phase.LOCKOUT
                lowerEnd == null || t <= lowerEnd -> Phase.DESCENT
                else -> Phase.BOTTOM
            }
        } else when {
            // A pause in the hole is the bottom, however long it lasts.
            t < sp.bottomMs - BOTTOM_PHASE_MS -> Phase.DESCENT
            t <= sp.ascentStartMs + BOTTOM_PHASE_MS -> Phase.BOTTOM
            else -> Phase.ASCENT
        }
    }

    /**
     * Torso lean at the frame nearest [tMs] that has both the [upper] torso point (shoulder, or
     * the bar on a squat) and the hip, within [LEAN_SEARCH_MS].
     */
    private fun leanAt(track: PoseTrack, frameTimes: List<Long>, tMs: Long, aspect: Double, upper: (Int) -> NPoint?): Double? {
        var best: Double? = null
        var bestDt = Long.MAX_VALUE
        for (i in frameRange(frameTimes, tMs - LEAN_SEARCH_MS, tMs + LEAN_SEARCH_MS)) {
            val s = upper(i) ?: continue
            val h = track.at(BodyJoint.HIP, i) ?: continue
            val dt = abs(frameTimes[i] - tMs)
            if (dt < bestDt) {
                bestDt = dt
                best = PoseMath.torsoLeanDeg(s, h, aspect)
            }
        }
        return best
    }

    /** Indices of frames with time in [fromMs, toMs]; frame times are sorted. */
    private fun frameRange(frameTimes: List<Long>, fromMs: Long, toMs: Long): IntRange {
        var lo = frameTimes.binarySearch(fromMs).let { if (it < 0) -it - 1 else it }
        while (lo > 0 && frameTimes[lo - 1] >= fromMs) lo--
        var hi = lo
        while (hi < frameTimes.size && frameTimes[hi] <= toMs) hi++
        return lo until hi
    }

    private fun pct(v: Double) = (v * 100).roundToInt()
}
