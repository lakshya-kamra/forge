package com.laksh.forge.domain.formcheck

/**
 * The engine API that feature/formcheck/EngineBridge.kt consumes
 * (docs/contracts/requests/form-check-ui.md section 6). Plain values only: no frames or Uris
 * survive an analysis.
 */

enum class Lift { SQUAT_HIGH_BAR, SQUAT_LOW_BAR, BENCH_PRESS, DEADLIFT_CONVENTIONAL, DEADLIFT_SUMO, OTHER }

internal val Lift.startsAtBottom: Boolean get() = kind == LiftKind.DEADLIFT

/** First-frame plate calibration, in upright pixel coordinates of [frameWidth] x [frameHeight]. */
data class PlateCalibration(
    val centerX: Float,
    val centerY: Float,
    val radiusPx: Float,
    val frameWidth: Int,
    val frameHeight: Int,
    val diameterM: Double = 0.45
)

data class PlateFit(val centerX: Float, val centerY: Float, val radiusPx: Float, val ellipseRatio: Float)

data class AnalysisProgress(val fraction: Float, val message: String)

class FormAnalysis(
    val fps: Double,
    val durationMs: Long,
    val frames: List<FrameResult>,
    val reps: List<RepResult>,
    val score: FormScore,
    /** First rep vs last rep mean concentric velocity loss, %. Null without a plate scale. */
    val velocityLossPct: Double?,
    val warnings: List<String>
)

enum class Phase { SETUP, DESCENT, BOTTOM, ASCENT, LOCKOUT }

/** Positions normalised 0..1 in the upright frame; null when not confident. */
class FrameResult(
    val tMs: Long,
    val shoulder: NPoint?,
    val elbow: NPoint?,
    val wrist: NPoint?,
    val hip: NPoint?,
    val knee: NPoint?,
    val ankle: NPoint?,
    val bar: NPoint?,
    val barTracked: Boolean,
    /** Height above the lowest bar position in the set, metres. */
    val barHeightM: Double?,
    /** Signed, positive = up, m/s. */
    val velocityMs: Double?,
    val phase: Phase?,
    val repIndex: Int?,
    /** Positive above parallel. */
    val thighDegAboveFlat: Double?
)

data class NPoint(val x: Float, val y: Float)

class RepResult(
    val index: Int,
    val startMs: Long,
    val bottomMs: Long,
    val endMs: Long,
    val descentS: Double?,
    val ascentS: Double?,
    val meanConcentricMs: Double?,
    val peakConcentricMs: Double?,
    val depthDegAboveFlat: Double?,
    val barDriftM: Double?,
    /**
     * Torso lean change from the bottom (deadlift: lift-off) to a third of the way up, degrees.
     * Positive = the chest dropped, i.e. the hips rose faster than the bar / shoulders.
     */
    val torsoChangeDeg: Double? = null,
    /** Hip joint centre above the knee joint centre at the deepest frame, metres (squat, plate scale). */
    val hipAboveKneeM: Double? = null,
    /** Bench: the bar's horizontal position at the bottom, metres (relative; only spreads matter). */
    val touchXM: Double? = null
)

/**
 * [total] is null when the set is described rather than scored ([notScoredReason] says why).
 * [basis] explains a score that isn't on the plain 100 points (bench and deadlift: 70, scaled).
 */
class FormScore(val total: Int?, val notScoredReason: String?, val checks: List<FormCheckItem>, val basis: String? = null)

enum class CheckResult { PASS, BORDERLINE, FAIL, NOT_MEASURED, DESCRIBE }

class FormCheckItem(
    val id: String,
    val title: String,
    val detail: String,
    val result: CheckResult,
    val points: Int?,
    val maxPoints: Int?,
    val heuristic: Boolean,
    val citations: List<String>
)
