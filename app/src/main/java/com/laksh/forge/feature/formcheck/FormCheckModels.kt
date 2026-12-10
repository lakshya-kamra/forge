package com.laksh.forge.feature.formcheck

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

/**
 * The screen-side picture of one analysed set. These types are deliberately separate from the
 * engine's (domain/formcheck): the engine is free to change how it measures, and only
 * [EngineBridge] has to follow. Everything here is plain numbers and strings, so it can be
 * drawn every frame without allocation-heavy lookups and saved without any video in it.
 */

/** Lifts Form check knows. Only the v1 lifts get bar-based checks; the rest get pose + tempo. */
enum class FormLift(val id: String, val label: String, val family: LiftFamily) {
    SQUAT_HIGH_BAR("squat_high_bar", "Back squat · high bar", LiftFamily.SQUAT),
    SQUAT_LOW_BAR("squat_low_bar", "Back squat · low bar", LiftFamily.SQUAT),
    BENCH("bench", "Bench press", LiftFamily.BENCH),
    DEADLIFT_CONVENTIONAL("deadlift_conventional", "Deadlift · conventional", LiftFamily.DEADLIFT),
    DEADLIFT_SUMO("deadlift_sumo", "Deadlift · sumo", LiftFamily.DEADLIFT),
    OTHER("other", "Another lift", LiftFamily.OTHER);

    val scored: Boolean get() = family != LiftFamily.OTHER

    companion object {
        fun fromId(id: String?): FormLift? = entries.firstOrNull { it.id == id }

        /**
         * Best guess from an exercise id or a free-text name, so "Check my form" from the
         * squat page opens on the squat. Romanian / stiff-leg variants are not v1 deadlifts:
         * the bar never leaves the hands' hang, so the deadlift checks would mislead.
         */
        fun guess(key: String): FormLift {
            val k = key.lowercase().replace('_', ' ').replace('-', ' ')
            return when {
                "romanian" in k || "rdl" in k || "stiff" in k || "good morning" in k -> OTHER
                "front squat" in k || "goblet" in k || "split squat" in k || "hack" in k -> OTHER
                "low bar" in k && "squat" in k -> SQUAT_LOW_BAR
                "squat" in k -> SQUAT_HIGH_BAR
                "incline" in k || "decline" in k || "dumbbell" in k -> OTHER
                "bench" in k -> BENCH
                "sumo" in k && "deadlift" in k -> DEADLIFT_SUMO
                "deadlift" in k -> DEADLIFT_CONVENTIONAL
                else -> OTHER
            }
        }
    }
}

enum class LiftFamily { SQUAT, BENCH, DEADLIFT, OTHER }

/** The side of the body facing the camera, reduced to the joints the overlay draws. */
enum class Joint { SHOULDER, ELBOW, WRIST, HIP, KNEE, ANKLE }

enum class RepPhase { SETUP, DESCENT, BOTTOM, ASCENT, LOCKOUT }

/** A point in the upright video frame, 0..1 on both axes (y grows downward). */
@Immutable
data class PointN(val x: Float, val y: Float)

/**
 * One analysed video frame. [velocityMs] is signed, positive = bar moving up. [barHeightM] is
 * height above the lowest bar position in the set, so the timeline reads as "depth".
 * [thighDegAboveFlat] is positive above parallel, negative below.
 */
@Immutable
class OverlayFrame(
    val tMs: Long,
    val joints: Map<Joint, PointN>,
    val bar: PointN?,
    /** False when the plate tracker lost the plate and the bar point came from the pose. */
    val barTracked: Boolean,
    val barHeightM: Float?,
    val velocityMs: Float?,
    val phase: RepPhase?,
    val repIndex: Int?,
    val thighDegAboveFlat: Float?
)

enum class CheckStatus { PASS, BORDERLINE, MISS, NOT_MEASURED, DESCRIBE }

@Immutable
@Serializable
data class CheckLine(
    val id: String,
    val title: String,
    val detail: String,
    val status: CheckStatus,
    val points: Int? = null,
    val maxPoints: Int? = null,
    /** True when no validated threshold exists, so the line must say it is a heuristic. */
    val heuristic: Boolean = false,
    val citations: List<String> = emptyList()
)

@Immutable
@Serializable
data class RepLine(
    val index: Int,
    val startMs: Long,
    val bottomMs: Long,
    val endMs: Long,
    val descentS: Double?,
    val ascentS: Double?,
    val meanUpMs: Double?,
    val peakUpMs: Double?,
    val depthDegAboveFlat: Double?,
    val barDriftCm: Double?,
    /** Hip joint centre above the knee joint centre at the deepest frame (squat, plate scale). */
    val hipAboveKneeCm: Double? = null,
    /** Torso lean change in the first third of the way up; + = hips rising faster. */
    val torsoChangeDeg: Double? = null
)

/** The numbers Forge shows (and saves) for a set. Never holds a frame or a video reference. */
@Immutable
@Serializable
data class FormReport(
    val lift: FormLift,
    val fps: Double,
    val durationMs: Long,
    val score: Int?,
    val notScoredReason: String?,
    val checks: List<CheckLine>,
    val reps: List<RepLine>,
    /** Mean concentric velocity loss, first rep vs last rep (evidence definition), in %. */
    val velocityLossPct: Double?,
    val warnings: List<String>,
    /** Null when no plate was calibrated: velocity is then refused, not guessed. */
    val plateDiameterM: Double?,
    /** Set when the score isn't on the plain 100 points (bench and deadlift have no depth check). */
    val scoreBasis: String? = null,
    /**
     * Why the velocity-loss fatigue bands are left out (the video failed the quality gate, or
     * the person logged this set at their limit); null when they may be shown.
     */
    val bandsWithheld: String? = null
)

/**
 * The effort the person logged for the set a check is linked to. evidence.json scoringGuidance 4
 * says "near your limit" only when they didn't report more reps in reserve.
 */
data class LoggedEffort(val rir: Double?, val rpe: Double?) {
    /** At (or within half a rep of) failure: RIR 0, or RPE 9.5 and up. */
    val atLimit: Boolean get() = (rir != null && rir <= 0.0) || (rpe != null && rpe >= 9.5)

    /** More in reserve than "near your limit": RIR above 1 (or, with no RIR, RPE below 9). */
    val moreInReserve: Boolean get() = !atLimit && (if (rir != null) rir > 1.0 else rpe != null && rpe < 9.0)

    /** "RIR 3", "RPE 8.5". */
    val label: String
        get() = when {
            rir != null -> "RIR ${num(rir)}"
            rpe != null -> "RPE ${num(rpe)}"
            else -> "no effort"
        }

    private fun num(v: Double) = if (v % 1.0 == 0.0) v.toInt().toString() else v.toString()
}

/** Everything the result screen needs. The frames live only as long as the screen. */
@Immutable
class FormAnalysisUi(
    val report: FormReport,
    val frames: List<OverlayFrame>,
    /** Upright video width / height, so the overlay box matches the picture exactly. */
    val aspect: Float
)
