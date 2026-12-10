package com.laksh.forge.feature.formcheck

import android.content.Context
import android.graphics.Bitmap
import com.laksh.forge.domain.formcheck.AnalysisProgress
import com.laksh.forge.domain.formcheck.CheckResult
import com.laksh.forge.domain.formcheck.FormAnalysis
import com.laksh.forge.domain.formcheck.FormCheckEngine
import com.laksh.forge.domain.formcheck.FrameResult
import com.laksh.forge.domain.formcheck.Lift
import com.laksh.forge.domain.formcheck.NPoint
import com.laksh.forge.domain.formcheck.Phase
import com.laksh.forge.domain.formcheck.PlateCalibration
import com.laksh.forge.domain.formcheck.PlateFinder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The one seam between this screen and the analysis engine in domain/formcheck. Keeping every
 * engine name in this file means the engine can evolve (or be swapped) by editing one mapper,
 * and the overlay/score UI keeps drawing its own stable models.
 *
 * Expected engine API: docs/contracts/requests/form-check-ui.md section 6.
 */
object EngineBridge {

    /** Where the person tapped, plus the rim the engine (or they) settled on. Frame pixels. */
    data class Plate(val centerX: Float, val centerY: Float, val radiusPx: Float, val frameWidth: Int, val frameHeight: Int, val diameterM: Double)

    data class RimGuess(val centerX: Float, val centerY: Float, val radiusPx: Float, val looksTilted: Boolean)

    /**
     * Auto-fit the plate rim around a tap. A plate seen at an angle reads as an ellipse; past
     * minor/major 0.9 the scale is off enough that tech.md asks to warn about phone position.
     */
    suspend fun fitRim(frame: Bitmap, tapX: Float, tapY: Float): RimGuess? = withContext(Dispatchers.Default) {
        runCatching { PlateFinder.fitRim(frame, tapX, tapY) }.getOrNull()?.let {
            RimGuess(it.centerX, it.centerY, it.radiusPx, it.ellipseRatio < 0.9f)
        }
    }

    /** [logged] is the effort the person logged for the linked set, if the check was opened from one. */
    suspend fun analyse(
        context: Context,
        video: VideoRef,
        lift: FormLift,
        plate: Plate?,
        logged: LoggedEffort? = null,
        onProgress: (Float, String) -> Unit
    ): FormAnalysisUi = withContext(Dispatchers.Default) {
        val result = FormCheckEngine.analyse(
            context = context.applicationContext,
            video = video.uri,
            lift = lift.toEngine(),
            plate = plate?.let { PlateCalibration(it.centerX, it.centerY, it.radiusPx, it.frameWidth, it.frameHeight, it.diameterM) },
            onProgress = { p: AnalysisProgress -> onProgress(p.fraction.coerceIn(0f, 1f), p.message) }
        )
        map(result, lift, video, plate?.diameterM, logged)
    }

    private fun FormLift.toEngine(): Lift = when (this) {
        FormLift.SQUAT_HIGH_BAR -> Lift.SQUAT_HIGH_BAR
        FormLift.SQUAT_LOW_BAR -> Lift.SQUAT_LOW_BAR
        FormLift.BENCH -> Lift.BENCH_PRESS
        FormLift.DEADLIFT_CONVENTIONAL -> Lift.DEADLIFT_CONVENTIONAL
        FormLift.DEADLIFT_SUMO -> Lift.DEADLIFT_SUMO
        FormLift.OTHER -> Lift.OTHER
    }

    private fun map(a: FormAnalysis, lift: FormLift, video: VideoRef, plateM: Double?, logged: LoggedEffort?): FormAnalysisUi {
        val frames = a.frames.sortedBy { it.tMs }.map { it.toUi(scaled = plateM != null) }
        val engineChecks = a.score.checks.map {
            CheckLine(
                id = it.id,
                title = it.title,
                detail = it.detail,
                status = when (it.result) {
                    CheckResult.PASS -> CheckStatus.PASS
                    CheckResult.BORDERLINE -> CheckStatus.BORDERLINE
                    CheckResult.FAIL -> CheckStatus.MISS
                    CheckResult.NOT_MEASURED -> CheckStatus.NOT_MEASURED
                    CheckResult.DESCRIBE -> CheckStatus.DESCRIBE
                },
                points = it.points,
                maxPoints = it.maxPoints,
                heuristic = it.heuristic,
                citations = it.citations
            )
        }
        // "A true max?" is a velocity estimate: described next to the checks, never scored, and
        // only on a video that passed the quality gate and where the person's log doesn't
        // already say otherwise.
        val gatePassed = a.score.checks.firstOrNull { it.id == "quality" }?.result == CheckResult.PASS
        val slowest = a.reps.mapNotNull { it.meanConcentricMs }.minOrNull().takeIf { plateM != null }
        val effort = FormCheckText.effortCheck(lift.family, slowest, gatePassed, logged, sumo = lift == FormLift.DEADLIFT_SUMO)
        val checks = if (effort == null) engineChecks else {
            val q = engineChecks.indexOfFirst { it.id == "quality" }.let { if (it < 0) engineChecks.size else it }
            engineChecks.subList(0, q) + effort + engineChecks.subList(q, engineChecks.size)
        }
        val report = FormReport(
            lift = lift,
            fps = a.fps,
            durationMs = a.durationMs,
            score = a.score.total?.coerceIn(0, 100),
            notScoredReason = a.score.notScoredReason,
            checks = checks,
            reps = a.reps.map {
                RepLine(
                    index = it.index,
                    startMs = it.startMs,
                    bottomMs = it.bottomMs,
                    endMs = it.endMs,
                    descentS = it.descentS,
                    ascentS = it.ascentS,
                    // No plate scale means no honest velocity: drop it rather than show pixels.
                    meanUpMs = it.meanConcentricMs.takeIf { plateM != null },
                    peakUpMs = it.peakConcentricMs.takeIf { plateM != null },
                    depthDegAboveFlat = it.depthDegAboveFlat,
                    barDriftCm = it.barDriftM?.let { m -> m * 100 },
                    hipAboveKneeCm = it.hipAboveKneeM?.let { m -> m * 100 }.takeIf { plateM != null },
                    torsoChangeDeg = it.torsoChangeDeg
                )
            },
            velocityLossPct = a.velocityLossPct.takeIf { plateM != null },
            warnings = a.warnings,
            plateDiameterM = plateM,
            scoreBasis = a.score.basis,
            bandsWithheld = FormCheckText.bandsWithheld(gatePassed, logged).takeIf { a.velocityLossPct != null && plateM != null }
        )
        return FormAnalysisUi(report, frames, video.aspect)
    }

    private fun FrameResult.toUi(scaled: Boolean): OverlayFrame {
        val joints = buildMap {
            shoulder?.let { put(Joint.SHOULDER, it.n()) }
            elbow?.let { put(Joint.ELBOW, it.n()) }
            wrist?.let { put(Joint.WRIST, it.n()) }
            hip?.let { put(Joint.HIP, it.n()) }
            knee?.let { put(Joint.KNEE, it.n()) }
            ankle?.let { put(Joint.ANKLE, it.n()) }
        }
        return OverlayFrame(
            tMs = tMs,
            joints = joints,
            bar = bar?.n(),
            barTracked = barTracked,
            barHeightM = barHeightM?.toFloat().takeIf { scaled },
            velocityMs = velocityMs?.toFloat().takeIf { scaled },
            phase = phase?.let {
                when (it) {
                    Phase.SETUP -> RepPhase.SETUP
                    Phase.DESCENT -> RepPhase.DESCENT
                    Phase.BOTTOM -> RepPhase.BOTTOM
                    Phase.ASCENT -> RepPhase.ASCENT
                    Phase.LOCKOUT -> RepPhase.LOCKOUT
                }
            },
            repIndex = repIndex,
            thighDegAboveFlat = thighDegAboveFlat?.toFloat()
        )
    }

    private fun NPoint.n() = PointN(x, y)
}
