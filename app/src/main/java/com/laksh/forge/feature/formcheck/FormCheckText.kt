package com.laksh.forge.feature.formcheck

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Every sentence the overlay and the score sheet say about numbers. Pure, so the wording -
 * which carries the evidence's caveats - is unit-tested rather than eyeballed.
 *
 * The thresholds here are the only ones docs/research/form_check/evidence.json supports.
 * Nothing in this file grades form on its own: it describes, and labels heuristics as such.
 */
object FormCheckText {

    /**
     * Pose landmarks are joint centres, not the hip crease or the top of the knee, and 2D pose
     * misreads squat angles by roughly 5-15 deg (MediaPipe under-read knee flexion by ~14 deg).
     * The evidence asks for a +/-5-8 deg "can't tell from video" band; the wide end is used so
     * Forge never calls a rep it can't see.
     */
    const val DEPTH_BORDERLINE_DEG = 8.0

    /** Smallest honest error band on video bar velocity (evidence scoringGuidance 3). */
    const val VELOCITY_BAND_MS = 0.05

    /** Below this the bar is effectively still; printing "0.01 m/s up" would be noise. */
    private const val STILL_MS = 0.03

    /** Mean concentric velocity at 1RM seen in studies (evidence thresholds, section 1). */
    fun mvtRange(family: LiftFamily): ClosedFloatingPointRange<Double>? = when (family) {
        LiftFamily.SQUAT -> 0.23..0.32
        LiftFamily.BENCH -> 0.10..0.17
        LiftFamily.DEADLIFT -> 0.14..0.16
        LiftFamily.OTHER -> null
    }

    /** The studies behind [mvtRange], ending with their evidence.json ids. */
    fun mvtCitation(family: LiftFamily): String? = when (family) {
        LiftFamily.SQUAT -> "Helms 2017, doi:10.1519/JSC.0000000000001517; Sánchez-Medina 2017, doi:10.1055/s-0043-102933; " +
            "Banyard 2017, doi:10.1519/JSC.0000000000001657 [vbt.squat.mvt.general, vbt.squat.mvt.powerlifters, vbt.squat.mvt.banyard]"
        LiftFamily.BENCH -> "González-Badillo & Sánchez-Medina 2010, doi:10.1055/s-0030-1248333; Helms 2017 [vbt.bench.mvt.general, vbt.bench.mvt.powerlifters]"
        LiftFamily.DEADLIFT -> "Helms 2017; Lake 2017, doi:10.3390/sports5030070 [vbt.deadlift.mvt]"
        LiftFamily.OTHER -> null
    }

    private fun f2(v: Double) = String.format(Locale.US, "%.2f", v)

    /** "0.28 m/s down" - the pill that rides on the bar. Null velocity means no plate scale. */
    fun velocityPill(velocityMs: Float?): String? {
        if (velocityMs == null) return null
        val v = velocityMs.toDouble()
        if (abs(v) < STILL_MS) return "still"
        return "${f2(abs(v))} m/s ${if (v > 0) "up" else "down"}"
    }

    fun phaseLabel(family: LiftFamily, phase: RepPhase): String = when (family) {
        LiftFamily.BENCH -> when (phase) {
            RepPhase.SETUP -> "set-up"
            RepPhase.DESCENT -> "lowering"
            RepPhase.BOTTOM -> "on the chest"
            RepPhase.ASCENT -> "press"
            RepPhase.LOCKOUT -> "lockout"
        }
        LiftFamily.DEADLIFT -> when (phase) {
            RepPhase.SETUP -> "set-up"
            // A deadlift starts on the floor, so its "descent" is the lowering after lockout.
            RepPhase.DESCENT -> "lowering"
            RepPhase.BOTTOM -> "on the floor"
            RepPhase.ASCENT -> "pull"
            RepPhase.LOCKOUT -> "lockout"
        }
        else -> when (phase) {
            RepPhase.SETUP -> "set-up"
            RepPhase.DESCENT -> "descent"
            RepPhase.BOTTOM -> "the hole"
            RepPhase.ASCENT -> "ascent"
            RepPhase.LOCKOUT -> "lockout"
        }
    }

    enum class Depth { ABOVE, BORDERLINE, BELOW }

    fun depth(thighDegAboveFlat: Double): Depth = when {
        thighDegAboveFlat > DEPTH_BORDERLINE_DEG -> Depth.ABOVE
        thighDegAboveFlat < -DEPTH_BORDERLINE_DEG -> Depth.BELOW
        else -> Depth.BORDERLINE
    }

    /**
     * The live depth card. Inside the borderline band Forge says "around parallel" rather
     * than "parallel, just": a few degrees is smaller than the pose error.
     */
    fun depthHeadline(thighDegAboveFlat: Double): String = when (depth(thighDegAboveFlat)) {
        Depth.ABOVE -> "Above parallel"
        Depth.BELOW -> "Below parallel"
        Depth.BORDERLINE -> "Around parallel"
    }

    fun depthDetail(thighDegAboveFlat: Double): String {
        val d = thighDegAboveFlat.roundToInt()
        val where = when {
            d > 0 -> "thigh $d° above flat"
            d < 0 -> "thigh ${-d}° below flat"
            else -> "thigh flat"
        }
        return if (depth(thighDegAboveFlat) == Depth.BORDERLINE) "$where · too close to call on video" else where
    }

    /**
     * Coarse velocity-loss bands. Only squat has cited cut-offs (Pareja-Blanco 2019: ~20 % is
     * about half the possible reps, 40-50 % at or near failure; Weakley 2021). Bench sheds
     * velocity differently (~30 % is about half the reps, González-Badillo 2017) and the
     * evidence says not to reuse squat cut-offs there; deadlift has none. Worded as "likely",
     * because these are group-level and Jukic 2023 found them unreliable for one lifter.
     */
    fun velocityLossBand(lossPct: Double, family: LiftFamily): String? = when (family) {
        LiftFamily.SQUAT -> when {
            lossPct < 20 -> "likely well short of failure"
            lossPct <= 40 -> "likely moderate to hard"
            else -> "likely close to failure"
        }
        LiftFamily.BENCH -> if (lossPct < 30) "likely under half the reps you had" else null
        else -> null
    }

    /**
     * Worst-case spread of a first-vs-last loss when each rep's speed can be off by
     * [VELOCITY_BAND_MS]: both ends wrong in opposite directions, relative to the first rep.
     */
    fun velocityLossErrorPct(firstMeanUpMs: Double): Double = 100 * 2 * VELOCITY_BAND_MS / firstMeanUpMs

    /**
     * [lossPct] is first rep vs last rep (the evidence's definition). When the loss is inside
     * what the per-rep error alone could produce, Forge says it can't tell. [withheld] (from
     * [FormReport.bandsWithheld]) replaces the fatigue band when one must not be shown.
     */
    fun velocityLossLine(lossPct: Double, family: LiftFamily, firstMeanUpMs: Double?, withheld: String? = null): String {
        val base = "About ${lossPct.roundToInt()}% slower on the last rep than the first"
        val err = firstMeanUpMs?.takeIf { it > 0 }?.let { velocityLossErrorPct(it) }
        if (err == null || abs(lossPct) <= err) return "$base · can't tell from video (±${err?.roundToInt() ?: "?"}%)"
        if (withheld != null) return "$base · $withheld"
        val band = velocityLossBand(lossPct, family)
            ?: return "$base · no validated cut-offs for ${familyNoun(family)}"
        return "$base · $band"
    }

    /** The fatigue bands come from completed reps on a trustworthy video; say when they don't apply. */
    fun bandsWithheld(gatePassed: Boolean, logged: LoggedEffort?): String? = when {
        !gatePassed -> "no fatigue band: the video didn't pass the quality check"
        logged?.atLimit == true -> "no fatigue band: you logged this set at your limit, and a missed rep isn't measured"
        else -> null
    }

    /**
     * "Near your limit" only when the slowest rep sits inside the population 1RM range - and
     * always as a range, because 1RM velocity varies ~22% day to day in one person.
     */
    fun nearLimitLine(family: LiftFamily, slowestMeanUpMs: Double?): String? {
        val range = mvtRange(family) ?: return null
        val v = slowestMeanUpMs ?: return null
        if (v > range.endInclusive + VELOCITY_BAND_MS) return null
        return "Near your limit · slowest rep ${f2(v)} ± ${f2(VELOCITY_BAND_MS)} m/s, where ${familyNoun(family)} maxes land in studies (${f2(range.start)}-${f2(range.endInclusive)} m/s)"
    }

    /**
     * The post's "a true max?" check, as an estimate shown with the checks (never scored), only
     * where evidence.json scoringGuidance 4 allows it: "Near your limit" when the slowest rep,
     * with its +/-0.05 m/s band, reaches the range where this lift's 1RMs land in studies, the
     * video passed the quality gate, and the person didn't log more reps in reserve (then their
     * own number stands). A faster set gets no line at all: nothing supports "short of your
     * limit" - a missed last rep isn't counted, novices max out faster than the studied
     * lifters, and phone video tends to read fast. Never a precise RIR or 1RM.
     */
    fun effortCheck(
        family: LiftFamily,
        slowestMeanUpMs: Double?,
        gatePassed: Boolean = true,
        logged: LoggedEffort? = null,
        sumo: Boolean = false
    ): CheckLine? {
        val range = mvtRange(family) ?: return null
        val v = slowestMeanUpMs ?: return null
        if (!gatePassed) return null
        if (v > range.endInclusive + VELOCITY_BAND_MS) return null
        val cite = listOfNotNull(mvtCitation(family))
        val speed = "slowest rep ${f2(v)} ± ${f2(VELOCITY_BAND_MS)} m/s"
        val where = "${familyNoun(family)} maxes land at ${f2(range.start)}-${f2(range.endInclusive)} m/s in studies" +
            if (sumo) " (no study separates sumo from conventional)" else ""
        if (logged?.moreInReserve == true) {
            return CheckLine(
                "effort", "Effort: going by your log",
                "$speed, in the range where $where, but you logged ${logged.label} for this set; max speed varies a lot between lifters and from day to day, so your number stands",
                CheckStatus.DESCRIBE, citations = cite
            )
        }
        val vary = if (family == LiftFamily.SQUAT) "one lifter's max speed varies about 22% day to day" else "max speed differs between lifters"
        return CheckLine("effort", "Near your limit (estimate)", "$speed; $where, and $vary", CheckStatus.DESCRIBE, citations = cite)
    }

    /** Joint centres, not the IPF crease rule: "hip joint 3 cm above knee joint". */
    fun hipKneeLine(hipAboveKneeCm: Double): String {
        val cm = hipAboveKneeCm.roundToInt()
        return when {
            cm > 0 -> "hip joint $cm cm above knee joint"
            cm < 0 -> "hip joint ${-cm} cm below knee joint"
            else -> "hip joint level with knee joint"
        }
    }

    fun familyNoun(family: LiftFamily): String = when (family) {
        LiftFamily.SQUAT -> "squat"
        LiftFamily.BENCH -> "bench"
        LiftFamily.DEADLIFT -> "deadlift"
        LiftFamily.OTHER -> "lift"
    }

    fun repVelocity(meanUpMs: Double?): String = meanUpMs?.let { "${f2(it)} m/s" } ?: "—"

    /** "4 cm" of sideways bar travel in one rep. */
    fun repDrift(cm: Double): String = "${cm.roundToInt()} cm"

    /** "+4°" torso-angle change in the first third up (+ = hips rising faster). */
    fun repTorso(deg: Double): String = deg.roundToInt().let { if (it > 0) "+$it°" else "$it°" }

    fun seconds(s: Double?): String = s?.let { String.format(Locale.US, "%.1f s", it) } ?: "—"

    fun clock(ms: Long): String {
        val total = (ms / 100).coerceAtLeast(0)
        return String.format(Locale.US, "%d.%d s", total / 10, total % 10)
    }

    fun cm(m: Float?): String = m?.let { "${(it * 100).roundToInt()} cm" } ?: "—"

    fun scoreBand(score: Int): String = when {
        score >= 85 -> "Solid set"
        score >= 70 -> "Mostly solid"
        score >= 50 -> "Some things to tidy"
        else -> "Worth a closer look"
    }

    fun statusLabel(status: CheckStatus): String = when (status) {
        CheckStatus.PASS -> "Pass"
        CheckStatus.BORDERLINE -> "Borderline"
        CheckStatus.MISS -> "Not yet"
        CheckStatus.NOT_MEASURED -> "Not measured"
        CheckStatus.DESCRIBE -> "For info"
    }

    /** Plate diameter shown and edited in whole centimetres. */
    fun plateLabel(diameterM: Double): String = "${(diameterM * 100).roundToInt()} cm plate"

    /**
     * The privacy promise, limited to what Forge controls: frames are analysed in memory and
     * never leave the phone, and the video is never uploaded or kept. A clip filmed here lands
     * in the person's gallery, which their own backup may sync. Google's on-device ML libraries
     * (MediaPipe, ML Kit) report usage statistics but never input data (tech.md section 1).
     */
    const val PRIVACY_LINE =
        "Video frames never leave your phone: Forge analyses them in memory, never uploads or keeps " +
            "the video, and saves only the numbers. A clip filmed here is saved to your gallery " +
            "(Movies/Forge Form), which your own backup app may sync. Google's on-device ML libraries " +
            "may send anonymous performance statistics, never your video."
}

/**
 * The newest frame at or before [tMs]. Frames are sorted by time; binary search keeps the
 * per-frame overlay lookup O(log n) at 60 fps playback.
 */
fun List<OverlayFrame>.frameAt(tMs: Long): OverlayFrame? = getOrNull(indexAt(tMs))

/** Index form of [frameAt], for drawing the trail up to "now". -1 when before the first frame. */
fun List<OverlayFrame>.indexAt(tMs: Long): Int {
    if (isEmpty() || tMs < this[0].tMs) return -1
    var lo = 0
    var hi = size - 1
    while (lo < hi) {
        val mid = (lo + hi + 1) ushr 1
        if (this[mid].tMs <= tMs) lo = mid else hi = mid - 1
    }
    return lo
}

/** First rep's mean concentric velocity, the reference for velocity loss. */
fun FormReport.firstMeanUp(): Double? = reps.sortedBy { it.index }.firstOrNull()?.meanUpMs

/** Slowest mean concentric velocity of the set, for the near-limit line. */
fun FormReport.slowestMeanUp(): Double? = reps.mapNotNull { it.meanUpMs }.minOrNull()
