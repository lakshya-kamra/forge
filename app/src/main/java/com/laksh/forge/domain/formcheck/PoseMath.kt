package com.laksh.forge.domain.formcheck

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/** BlazePose landmark indices for the joints Form check reads (ML Kit and MediaPipe share them). */
enum class BodyJoint(val left: Int, val right: Int) {
    SHOULDER(11, 12), ELBOW(13, 14), WRIST(15, 16), HIP(23, 24), KNEE(25, 26), ANKLE(27, 28);

    fun index(side: BodySide): Int = if (side == BodySide.LEFT) left else right
}

enum class BodySide { LEFT, RIGHT }

/** The lift families the checks are written for. */
enum class LiftKind { SQUAT, BENCH, DEADLIFT, OTHER }

val Lift.kind: LiftKind
    get() = when (this) {
        Lift.SQUAT_HIGH_BAR, Lift.SQUAT_LOW_BAR -> LiftKind.SQUAT
        Lift.BENCH_PRESS -> LiftKind.BENCH
        Lift.DEADLIFT_CONVENTIONAL, Lift.DEADLIFT_SUMO -> LiftKind.DEADLIFT
        Lift.OTHER -> LiftKind.OTHER
    }

/**
 * One pose estimate for one frame, normalised to the upright frame (0..1, y grows down).
 * [visibility] is the model's "not occluded" likelihood, [presence] its "in the frame"
 * likelihood; both 0 when no person was found.
 */
class PoseSample(
    val tMs: Long,
    val x: FloatArray,
    val y: FloatArray,
    val visibility: FloatArray,
    val presence: FloatArray
) {
    fun point(j: BodyJoint, s: BodySide) = NPoint(x[j.index(s)], y[j.index(s)])

    /** How much to trust a landmark: seen (not occluded) and in the frame. */
    fun confidence(j: BodyJoint, s: BodySide): Float = minOf(visibility[j.index(s)], presence[j.index(s)])

    /** A landmark that is confidently seen and lies inside the picture. */
    fun usable(j: BodyJoint, s: BodySide): Boolean {
        val i = j.index(s)
        return confidence(j, s) >= PoseMath.MIN_CONFIDENCE && x[i] in 0f..1f && y[i] in 0f..1f
    }

    /**
     * A landmark that is in the picture, whether or not something in front of it (the near
     * plate, in the prescribed side-on view) hides it.
     */
    fun inFrame(j: BodyJoint, s: BodySide): Boolean {
        val i = j.index(s)
        return presence[i] >= PoseMath.MIN_CONFIDENCE && x[i] in 0f..1f && y[i] in 0f..1f
    }

    companion object {
        const val LANDMARKS = 33

        /** A frame where the model found nobody. Counts against coverage. */
        fun empty(tMs: Long) = PoseSample(tMs, FloatArray(LANDMARKS), FloatArray(LANDMARKS), FloatArray(LANDMARKS), FloatArray(LANDMARKS))
    }
}

/**
 * Smoothed joints of the side facing the camera, one slot per analysed frame. A slot is null
 * when no confident landmark was close enough in time: gaps stay gaps.
 */
class PoseTrack(val side: BodySide, val times: List<Long>, private val joints: Map<BodyJoint, Array<NPoint?>>) {
    fun at(j: BodyJoint, i: Int): NPoint? = joints[j]?.getOrNull(i)
    val size: Int get() = times.size
}

/** What the pose pass says about the video itself; drives the quality gate. */
class PoseQuality(
    val side: BodySide,
    /** Share of pose frames where the person was found with every joint this lift needs in the picture. */
    val coverage: Double,
    /** Mean min(visibility, presence) of those joints over the pose frames. */
    val meanConfidence: Double,
    /** Median left-right spread / torso length; small when the camera is side-on. Null if never seen. */
    val sideOnRatio: Double?
)

/**
 * Pose geometry on plain numbers, so it is unit-tested on synthetic landmark sequences.
 *
 * Angles are measured in the picture, so x is scaled by the frame's aspect (width / height)
 * before any angle is taken: normalised x and y are fractions of different lengths.
 */
object PoseMath {

    /** Landmarks below this are ignored, never guessed (product choice). */
    const val MIN_CONFIDENCE = 0.5f

    /** Half-width of the smoothing kernel on real frame times. Joints move slowly in a lift. */
    const val SMOOTH_HALF_MS = 80L

    /**
     * Joints each lift's checks read, and so must be in the picture for the quality gate. Joints
     * the near plate covers in the prescribed side-on view (filmed from the bar's end) are left
     * out unless a check needs them: the hands on the bar (bench, deadlift), the shoulders under
     * a squat bar (the bar on the back stands in for them) and the bench shoulders at the chest.
     * Squat: hip and knee (depth; torso from hip to bar). Bench: no check reads pose, the hip
     * shows the lifter is there. Deadlift: shoulder and hip (hip-shoulder rise).
     */
    fun neededJoints(kind: LiftKind): List<BodyJoint> = when (kind) {
        LiftKind.SQUAT -> listOf(BodyJoint.HIP, BodyJoint.KNEE)
        LiftKind.BENCH -> listOf(BodyJoint.HIP)
        LiftKind.DEADLIFT -> listOf(BodyJoint.SHOULDER, BodyJoint.HIP)
        LiftKind.OTHER -> listOf(BodyJoint.SHOULDER, BodyJoint.HIP)
    }

    /** The side facing the camera: the higher mean visibility of hip, knee and ankle (tech.md). */
    fun chooseSide(samples: List<PoseSample>): BodySide {
        fun mean(s: BodySide): Double {
            if (samples.isEmpty()) return 0.0
            var sum = 0.0
            for (p in samples) for (j in LEG) sum += p.visibility[j.index(s)]
            return sum / (samples.size * LEG.size)
        }
        return if (mean(BodySide.RIGHT) > mean(BodySide.LEFT)) BodySide.RIGHT else BodySide.LEFT
    }

    private val LEG = listOf(BodyJoint.HIP, BodyJoint.KNEE, BodyJoint.ANKLE)

    /**
     * Smooths each joint of [side] over time and samples it at every frame time: a tricube-
     * weighted mean of the confident landmarks within +/- [SMOOTH_HALF_MS], each weighted by
     * its confidence. Works on the real (variable-rate) PTS and on a pose pass that ran on
     * every other frame. Low-confidence or out-of-picture landmarks never contribute.
     */
    fun track(samples: List<PoseSample>, side: BodySide, frameTimes: List<Long>, halfMs: Long = SMOOTH_HALF_MS): PoseTrack {
        val sorted = samples.sortedBy { it.tMs }
        val out = HashMap<BodyJoint, Array<NPoint?>>()
        for (j in BodyJoint.entries) {
            val ts = ArrayList<Long>()
            val xs = ArrayList<Double>()
            val ys = ArrayList<Double>()
            val ws = ArrayList<Double>()
            for (p in sorted) {
                if (!p.usable(j, side)) continue
                ts += p.tMs
                xs += p.x[j.index(side)].toDouble()
                ys += p.y[j.index(side)].toDouble()
                ws += p.confidence(j, side).toDouble()
            }
            val slots = arrayOfNulls<NPoint>(frameTimes.size)
            var lo = 0
            for ((fi, t) in frameTimes.withIndex()) {
                while (lo < ts.size && ts[lo] < t - halfMs) lo++
                var k = lo
                var sw = 0.0
                var sx = 0.0
                var sy = 0.0
                while (k < ts.size && ts[k] <= t + halfMs) {
                    val u = abs(ts[k] - t).toDouble() / (halfMs + 1)
                    val c = 1 - u * u * u
                    val w = ws[k] * c * c * c
                    sw += w
                    sx += w * xs[k]
                    sy += w * ys[k]
                    k++
                }
                if (sw > 1e-6) slots[fi] = NPoint((sx / sw).toFloat(), (sy / sw).toFloat())
            }
            out[j] = slots
        }
        return PoseTrack(side, frameTimes, out)
    }

    /**
     * Thigh (hip joint centre -> knee joint centre) against horizontal, in degrees. Positive
     * when the hip is above the knee, 0 at "parallel", negative below. This is the evidence's
     * pose proxy for parallel, not the IPF crease rule (tech.squat.depth.parallel_angle).
     */
    fun thighDegAboveFlat(hip: NPoint, knee: NPoint, aspect: Double): Double {
        val dx = (knee.x - hip.x) * aspect
        val dy = (knee.y - hip.y).toDouble()
        return Math.toDegrees(atan2(dy, abs(dx)))
    }

    /** Torso (hip -> shoulder) lean from vertical: 0 upright, 90 flat, more when the shoulder dips below the hip. */
    fun torsoLeanDeg(shoulder: NPoint, hip: NPoint, aspect: Double): Double {
        val dx = (shoulder.x - hip.x) * aspect
        val dy = (hip.y - shoulder.y).toDouble()
        return Math.toDegrees(atan2(abs(dx), dy))
    }

    /**
     * How far the body is turned toward the camera: the mean picture distance between the left
     * and right shoulders and hips, over the torso length. Side-on, the far joints hide almost
     * behind the near ones (near 0); face-on they spread to roughly 0.6 of the torso. Uses
     * presence (in frame), not visibility: the far side is meant to be hidden.
     */
    fun sideOnRatio(p: PoseSample, aspect: Double): Double? {
        val need = listOf(BodyJoint.SHOULDER, BodyJoint.HIP)
        for (j in need) for (s in BodySide.entries) if (p.presence[j.index(s)] < MIN_CONFIDENCE) return null
        fun d(a: NPoint, b: NPoint) = hypot((a.x - b.x) * aspect, (a.y - b.y).toDouble())
        val ls = p.point(BodyJoint.SHOULDER, BodySide.LEFT)
        val rs = p.point(BodyJoint.SHOULDER, BodySide.RIGHT)
        val lh = p.point(BodyJoint.HIP, BodySide.LEFT)
        val rh = p.point(BodyJoint.HIP, BodySide.RIGHT)
        val midS = NPoint((ls.x + rs.x) / 2, (ls.y + rs.y) / 2)
        val midH = NPoint((lh.x + rh.x) / 2, (lh.y + rh.y) / 2)
        val torso = d(midS, midH)
        if (torso < 1e-3) return null
        return (d(ls, rs) + d(lh, rh)) / 2 / torso
    }

    fun quality(samples: List<PoseSample>, side: BodySide, kind: LiftKind, aspect: Double): PoseQuality {
        val need = neededJoints(kind)
        if (samples.isEmpty()) return PoseQuality(side, 0.0, 0.0, null)
        var covered = 0
        var confSum = 0.0
        val ratios = ArrayList<Double>()
        for (p in samples) {
            // In frame, not "unhidden": a joint briefly behind the plate is still in the video,
            // and the checks themselves skip moments when a joint they read isn't seen.
            if (need.all { p.inFrame(it, side) }) covered++
            for (j in need) confSum += p.confidence(j, side)
            sideOnRatio(p, aspect)?.let { ratios += it }
        }
        return PoseQuality(
            side = side,
            coverage = covered.toDouble() / samples.size,
            meanConfidence = confSum / (samples.size * need.size),
            sideOnRatio = median(ratios)
        )
    }

    /** Torso length in picture units (fractions of the frame height), median over the track. */
    fun torsoLength(track: PoseTrack, aspect: Double): Double? {
        val lengths = ArrayList<Double>()
        for (i in 0 until track.size) {
            val s = track.at(BodyJoint.SHOULDER, i) ?: continue
            val h = track.at(BodyJoint.HIP, i) ?: continue
            lengths += hypot((s.x - h.x) * aspect, (s.y - h.y).toDouble())
        }
        return median(lengths)?.takeIf { it > 1e-3 }
    }

    /**
     * A vertical position signal from one joint, in torso lengths (up positive), for rep
     * segmentation when no plate was tracked. Squat: the hip; bench and deadlift: the wrist,
     * which carries the bar; anything else: whichever of wrist, hip and shoulder moves most.
     */
    fun repSignal(track: PoseTrack, kind: LiftKind, aspect: Double): Pair<BodyJoint, List<Double?>>? {
        val torso = torsoLength(track, aspect) ?: return null
        fun series(j: BodyJoint) = (0 until track.size).map { i -> track.at(j, i)?.let { -it.y / torso } }
        fun range(v: List<Double?>) = v.filterNotNull().let { if (it.size < 2) 0.0 else it.max() - it.min() }
        val joint = when (kind) {
            LiftKind.SQUAT -> BodyJoint.HIP
            LiftKind.BENCH, LiftKind.DEADLIFT -> BodyJoint.WRIST
            LiftKind.OTHER -> listOf(BodyJoint.WRIST, BodyJoint.HIP, BodyJoint.SHOULDER).maxBy { range(series(it)) }
        }
        return joint to series(joint)
    }

    internal fun median(v: List<Double>): Double? {
        if (v.isEmpty()) return null
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    /** Spread (max - min) of a list, 0 for fewer than two values. */
    internal fun spread(v: List<Double>): Double = if (v.size < 2) 0.0 else v.max() - v.min()
}
