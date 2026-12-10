package com.laksh.forge.domain.formcheck

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Short references for the evidence.json entries the checks rely on. Each citation shown to
 * the person ends with its evidence id in brackets, so a claim can be traced to
 * docs/research/form_check/evidence.json.
 */
internal object FormEvidence {
    private val refs = mapOf(
        "tech.squat.depth.parallel_angle" to "Rojas-Jaramillo 2024, doi:10.3389/fspor.2024.1477796",
        "tech.squat.depth.ipf" to "IPF Technical Rules 2026 (hip crease below the top of the knee)",
        "validity.pose.mediapipe_knee_bias" to "Cosoli 2026: MediaPipe under-read squat knee flexion by ~14°",
        "validity.pose.blazepose_squat" to "Yue 2026, doi:10.2196/102399",
        "validity.pose.openpose_sagittal_gait" to "Stenum 2021, doi:10.1371/journal.pcbi.1008935",
        "validity.pose.camera_angle" to "Baldinger 2025, doi:10.3390/s25030799",
        "tech.descent.tempo" to "Sánchez-Medina 2017, doi:10.1055/s-0043-102933: no descent-time norm exists",
        "tech.barpath.drift.squat" to "No validated squat bar-drift limit",
        "tech.barpath.drift.deadlift" to "No validated deadlift bar-drift limit",
        "tech.barpath.drift.bench" to "Bench J-path, strongerbyscience.com (practitioner source)",
        "validity.metric.rom" to "Trowell 2024, doi:10.7717/peerj.17789: video bar position ±4-6 cm",
        "tech.back_angle.consistency" to "No validated torso-angle threshold",
        "tech.deadlift.sumo_vs_conv" to "Escamilla 2000, doi:10.1097/00005768-200007000-00013",
        "validity.app.powerlifting_2024" to "Renner 2024, doi:10.1371/journal.pone.0313919"
    )

    fun cite(id: String): String = "${refs[id] ?: "evidence.json"} [$id]"
}

/**
 * What the video itself allows: the pose/scene quality gate of evidence.json scoringGuidance
 * 7 (side-on view, full body visible, plate detected, fps >= 30) plus pose confidence.
 */
class QualityGate(
    val fps: Double,
    /** Share of frames the plate tracker followed; null when no plate was calibrated. */
    val plateTrackedFraction: Double?,
    /** Null when pose tracking couldn't run. */
    val pose: PoseQuality?
) {
    fun failures(kind: LiftKind): List<String> = buildList {
        val p = pose
        if (p == null) {
            add("no pose tracking")
        } else if (p.coverage <= 0.0) {
            add("no person found in frame")
        } else {
            if (p.coverage < MIN_COVERAGE) add("body out of frame or not found in ${pct(1 - p.coverage)}% of frames")
            if (p.meanConfidence < MIN_CONFIDENCE) add("low pose confidence (${pct(p.meanConfidence)}%)")
            val ratio = p.sideOnRatio
            if (ratio == null) add("camera angle couldn't be checked") else if (ratio > MAX_SIDE_ON_RATIO) add("camera not side-on")
        }
        val plate = plateTrackedFraction
        if (kind != LiftKind.OTHER) {
            if (plate == null) add("no plate marked") else if (plate < MIN_PLATE_TRACKED) add("plate tracked in only ${pct(plate)}% of frames")
        }
        if (fps < MIN_FPS) add("${fps.roundToInt()} fps (needs 30)")
    }

    companion object {
        /** evidence scoringGuidance 7: fps >= 30. 29 lets nominal 30 fps (29.97) video through. */
        const val MIN_FPS = 29.0
        /** Product choices: "full body visible" and "plate detected" in most of the set. */
        const val MIN_COVERAGE = 0.8
        const val MIN_CONFIDENCE = 0.6
        const val MIN_PLATE_TRACKED = 0.7
        /**
         * Left-right spread over torso length. About 0.6 face-on, near 0 side-on; 0.30 is
         * roughly a 30° turn. Oblique views wreck 2D joint angles (validity.pose.camera_angle).
         */
        const val MAX_SIDE_ON_RATIO = 0.30

        private fun pct(v: Double) = (v * 100).roundToInt()
    }
}

/**
 * The checks and the 100-point score, exactly as evidence.json scoringGuidance describes:
 *
 * - Weights (product choice, not evidence): depth 30, descent-tempo consistency 15, bar-path
 *   consistency 15, torso-angle consistency 15, pose/scene quality gate 25. Depth exists only
 *   for squats; bench uses touch-point consistency and deadlift hip-shoulder rise in the
 *   torso slot. Deadlift is scored on 70 points scaled to 100. Bench bar path is described,
 *   never scored (tech.barpath.drift.bench: a J-path toward the shoulders is not a fault), so
 *   bench is scored on 55 points scaled to 100.
 * - A failed quality gate shows "Not enough to score", never a low score.
 * - Depth within +/-8° of flat is borderline: half credit, neither a pass nor a penalty.
 * - Tempo, bar path and torso have no validated thresholds, so they compare reps within the
 *   set (consistency) with wide tolerances and are labelled heuristics.
 * - Velocity is described, never scored.
 */
object FormScoring {

    const val DEPTH_POINTS = 30
    const val TEMPO_POINTS = 15
    const val PATH_POINTS = 15
    const val TORSO_POINTS = 15
    const val QUALITY_POINTS = 25

    /** scoringGuidance 2: +/-5-8° is "can't tell"; the wide end, so Forge never calls a rep it can't see. */
    const val DEPTH_BORDERLINE_DEG = 8.0

    /**
     * Rep-to-rep tolerances. None has a validated threshold (evidence section 3); each is set
     * at the measurement error so only differences the video can actually see count.
     * Bar: two positions each +/-5 cm can differ by 10 cm (validity.metric.rom; drift under
     * ~8-10 cm is not to be penalised). Torso: 2D trunk-angle error reaches ~15° (validity.pose.*).
     * Tempo: product heuristic, a spread under 30 % of the typical descent.
     */
    const val PATH_TOLERANCE_M = 0.10
    const val TORSO_TOLERANCE_DEG = 15.0
    const val TEMPO_TOLERANCE = 0.30

    fun maxPoints(kind: LiftKind): Int = when (kind) {
        LiftKind.SQUAT -> DEPTH_POINTS + TEMPO_POINTS + PATH_POINTS + TORSO_POINTS + QUALITY_POINTS
        LiftKind.DEADLIFT -> TEMPO_POINTS + PATH_POINTS + TORSO_POINTS + QUALITY_POINTS
        LiftKind.BENCH -> TEMPO_POINTS + TORSO_POINTS + QUALITY_POINTS
        LiftKind.OTHER -> 0
    }

    fun score(lift: Lift, reps: List<RepResult>, gate: QualityGate): FormScore {
        val kind = lift.kind
        val items = mutableListOf<FormCheckItem>()
        if (kind == LiftKind.SQUAT) {
            items += depthCheck(reps)
            items += ipfNote(reps)
        }
        items += tempoCheck(reps, kind)
        if (kind != LiftKind.OTHER) items += pathCheck(reps, kind)
        when (kind) {
            LiftKind.SQUAT, LiftKind.DEADLIFT -> items += torsoCheck(reps, kind)
            LiftKind.BENCH -> items += touchCheck(reps)
            LiftKind.OTHER -> Unit
        }
        val failures = gate.failures(kind)
        items += qualityCheck(gate, failures, kind)

        if (kind == LiftKind.OTHER) {
            return FormScore(null, "Pose and tempo only: the score is for squat, bench and deadlift.", items)
        }
        if (failures.isNotEmpty()) {
            return FormScore(null, "Not enough to score: ${failures.joinToString(", ")}.", items)
        }
        if (reps.size < 2) {
            return FormScore(null, "Not enough to score: the rep-to-rep checks need at least 2 reps. The checks below still describe this set.", items)
        }
        val scored = items.filter { it.maxPoints != null }
        val missing = scored.filter { it.points == null }
        if (missing.isNotEmpty()) {
            return FormScore(
                null,
                "Not enough to score: ${missing.joinToString(", ") { it.title.lowercase(Locale.US) }} couldn't be measured.",
                items
            )
        }
        val earned = scored.sumOf { it.points ?: 0 }
        val max = scored.sumOf { it.maxPoints ?: 0 }
        val total = if (max > 0) (100.0 * earned / max).roundToInt().coerceIn(0, 100) else null
        val basis = if (max != 100 && total != null) {
            val why = if (kind == LiftKind.BENCH) "depth applies to squats only, and bench bar path is described, not scored" else "depth applies to squats only"
            "${noun(kind).replaceFirstChar { it.uppercase() }} is scored on $max points ($why), shown out of 100."
        } else null
        return FormScore(total, null, items, basis)
    }

    // ------------------------------------------------------------------ depth

    enum class Depth { ABOVE, BORDERLINE, BELOW }

    fun depthOf(thighDegAboveFlat: Double): Depth = when {
        thighDegAboveFlat > DEPTH_BORDERLINE_DEG -> Depth.ABOVE
        thighDegAboveFlat < -DEPTH_BORDERLINE_DEG -> Depth.BELOW
        else -> Depth.BORDERLINE
    }

    private fun credit(d: Depth) = when (d) {
        Depth.BELOW -> 1.0
        Depth.BORDERLINE -> 0.5
        Depth.ABOVE -> 0.0
    }

    internal fun depthCheck(reps: List<RepResult>): FormCheckItem {
        val cites = listOf(
            FormEvidence.cite("tech.squat.depth.parallel_angle"),
            FormEvidence.cite("validity.pose.mediapipe_knee_bias"),
            FormEvidence.cite("validity.pose.blazepose_squat")
        )
        val measured = reps.mapNotNull { r -> r.depthDegAboveFlat?.let { r to it } }
        if (measured.isEmpty()) {
            return FormCheckItem(
                "depth", "Depth", "Needs the hip and knee in view at the bottom of a rep",
                CheckResult.NOT_MEASURED, null, DEPTH_POINTS, false, cites
            )
        }
        val classes = measured.map { depthOf(it.second) }
        val n = measured.size
        val above = classes.count { it == Depth.ABOVE }
        val borderline = classes.count { it == Depth.BORDERLINE }
        val points = (DEPTH_POINTS * classes.sumOf { credit(it) } / n).roundToInt()
        val result = when {
            above > 0 -> CheckResult.FAIL
            borderline > 0 -> CheckResult.BORDERLINE
            else -> CheckResult.PASS
        }
        val title = when {
            above > 0 -> if (n == 1) "Above parallel" else "Above parallel on $above of $n reps"
            borderline == n -> "Parallel, can't call it"
            borderline > 0 -> "Parallel, can't call it on $borderline of $n reps"
            else -> if (n == 1) "Below parallel" else "Below parallel on every rep"
        }
        val degs = measured.map { it.second }
        val shown = if (n == 1) "thigh ${thigh(degs[0])} at the bottom"
        else "thigh at the bottom: ${thighRange(degs.min(), degs.max())}"
        val unmeasured = reps.size - n
        val detail = buildString {
            append(shown)
            append(" · within ±${DEPTH_BORDERLINE_DEG.roundToInt()}° of flat is inside the video error")
            if (unmeasured > 0) append(" · $unmeasured rep${if (unmeasured == 1) "" else "s"} not measured")
        }
        return FormCheckItem("depth", title, detail, result, points, DEPTH_POINTS, false, cites)
    }

    /**
     * The IPF rule compares the hip crease with the top of the knee. Pose finds joint centres,
     * which sit elsewhere, and no calibrated offset exists (tech.squat.depth.ipf), so the rule is
     * shown separately and never judged.
     */
    internal fun ipfNote(reps: List<RepResult>): FormCheckItem {
        val deepest = reps.filter { it.depthDegAboveFlat != null && it.hipAboveKneeM != null }
            .minByOrNull { it.depthDegAboveFlat!! }
        val measured = deepest?.hipAboveKneeM?.let { m ->
            val cm = (m * 100).roundToInt()
            when {
                cm > 0 -> " Deepest rep: hip joint $cm cm above the knee joint."
                cm < 0 -> " Deepest rep: hip joint ${-cm} cm below the knee joint."
                else -> " Deepest rep: hip joint level with the knee joint."
            }
        }.orEmpty()
        return FormCheckItem(
            "ipf_depth", "Competition depth (IPF): not judged",
            "The rule compares the hip crease with the top of the knee; pose sees joint centres, which sit elsewhere.$measured",
            CheckResult.DESCRIBE, null, null, false,
            listOf(FormEvidence.cite("tech.squat.depth.ipf"))
        )
    }

    // ------------------------------------------------------------------ consistency checks

    private fun consistency(spread: Double, tolerance: Double): CheckResult = when {
        spread <= tolerance -> CheckResult.PASS
        spread <= 2 * tolerance -> CheckResult.BORDERLINE
        else -> CheckResult.FAIL
    }

    private fun pointsFor(result: CheckResult, max: Int): Int = when (result) {
        CheckResult.PASS -> max
        CheckResult.BORDERLINE -> (max / 2.0).roundToInt()
        else -> 0
    }

    internal fun tempoCheck(reps: List<RepResult>, kind: LiftKind): FormCheckItem {
        val cites = listOf(FormEvidence.cite("tech.descent.tempo"))
        val lowering = if (kind == LiftKind.DEADLIFT) "lowering" else "descent"
        val scored = kind != LiftKind.OTHER
        val descents = reps.mapNotNull { it.descentS }
        if (descents.size < 2) {
            val why = if (reps.size >= 2) "Needs the $lowering of at least two reps in the video to compare" else "Needs at least two reps to compare"
            return FormCheckItem(
                "tempo", "${lowering.replaceFirstChar { it.uppercase() }} tempo", why,
                CheckResult.NOT_MEASURED, null, if (scored) TEMPO_POINTS else null, true, cites
            )
        }
        val typical = PoseMath.median(descents)!!
        val spread = PoseMath.spread(descents)
        val rel = if (typical > 0) spread / typical else 1.0
        val detail = "${lowering}s ${f1(descents.min())}-${f1(descents.max())} s · spread ${f1(spread)} s (${(rel * 100).roundToInt()}% of typical)"
        if (!scored) {
            return FormCheckItem("tempo", "${lowering.replaceFirstChar { it.uppercase() }} tempo", detail, CheckResult.DESCRIBE, null, null, true, cites)
        }
        val result = consistency(rel, TEMPO_TOLERANCE)
        val title = when (result) {
            // Consistency only: no study says a given descent time is "controlled" (tech.descent.tempo).
            CheckResult.PASS -> "Steady $lowering, rep to rep"
            CheckResult.BORDERLINE -> "${lowering.replaceFirstChar { it.uppercase() }} speed varies a little"
            else -> "${lowering.replaceFirstChar { it.uppercase() }} speed varies rep to rep"
        }
        return FormCheckItem("tempo", title, detail, result, pointsFor(result, TEMPO_POINTS), TEMPO_POINTS, true, cites)
    }

    internal fun pathCheck(reps: List<RepResult>, kind: LiftKind): FormCheckItem {
        val driftId = when (kind) {
            LiftKind.BENCH -> "tech.barpath.drift.bench"
            LiftKind.DEADLIFT -> "tech.barpath.drift.deadlift"
            else -> "tech.barpath.drift.squat"
        }
        val cites = listOf(FormEvidence.cite(driftId), FormEvidence.cite("validity.metric.rom"))
        // Bench: moving the bar toward the shoulders (a J-path) is normal and the evidence says
        // never to fault it, so bench sideways travel is described and never scored.
        val bench = kind == LiftKind.BENCH
        val maxPts = if (bench) null else PATH_POINTS
        val drifts = reps.mapNotNull { it.barDriftM }
        // A single rep is still described (scoringGuidance 1: bar-path drift is always shown).
        val single = reps.size == 1 && drifts.size == 1
        if (drifts.isEmpty() || (drifts.size < 2 && !single)) {
            return FormCheckItem(
                "bar_path", "Bar path",
                if (drifts.isEmpty()) "Needs the plate tracked through the reps" else "Needs the plate tracked through at least two reps to compare",
                CheckResult.NOT_MEASURED, null, maxPts, true, cites
            )
        }
        val cm = drifts.map { (it * 100).roundToInt() }
        val travel = if (single) "sideways travel ${cm[0]} cm" else "sideways travel ${cm.min()}-${cm.max()} cm per rep"
        val noise = "video error about ±5 cm, so under 8-10 cm is noise"
        if (bench) {
            return FormCheckItem(
                "bar_path", "Bar path", "$travel · moving toward the shoulders is normal on bench, so it isn't scored · $noise",
                CheckResult.DESCRIBE, null, null, true, cites
            )
        }
        val inside = drifts.max() <= PATH_TOLERANCE_M
        if (single) {
            // Nothing to compare one rep with, but travel inside the video error is the bar
            // staying put on its own terms.
            return if (inside) {
                FormCheckItem("bar_path", "Bar stays put", "$travel · $noise", CheckResult.PASS, PATH_POINTS, PATH_POINTS, true, cites)
            } else {
                FormCheckItem("bar_path", "Bar path", "$travel · $noise · needs a second rep to compare", CheckResult.DESCRIBE, null, PATH_POINTS, true, cites)
            }
        }
        val spread = PoseMath.spread(drifts)
        // Every rep inside the video error is consistent by definition: nothing to tell apart.
        val result = if (inside) CheckResult.PASS else consistency(spread, PATH_TOLERANCE_M)
        val title = when {
            inside -> "Bar stays put"
            result == CheckResult.PASS -> "Bar path repeats rep to rep"
            else -> "Bar path varies rep to rep"
        }
        return FormCheckItem("bar_path", title, "$travel · $noise", result, pointsFor(result, PATH_POINTS), PATH_POINTS, true, cites)
    }

    /**
     * Squat: torso lean change in the first third of the ascent ("hips shoot up" = the hips
     * rise faster than the bar and the chest drops). Deadlift: the same off the floor, which
     * is whether hips and shoulders rise together. No validated threshold
     * (tech.back_angle.consistency), so only the rep-to-rep spread is judged.
     */
    internal fun torsoCheck(reps: List<RepResult>, kind: LiftKind): FormCheckItem {
        val deadlift = kind == LiftKind.DEADLIFT
        val cites = buildList {
            add(FormEvidence.cite("tech.back_angle.consistency"))
            add(FormEvidence.cite("validity.pose.openpose_sagittal_gait"))
            if (deadlift) add(FormEvidence.cite("tech.deadlift.sumo_vs_conv"))
        }
        val name = if (deadlift) "Hip-shoulder rise" else "Back angle"
        val changes = reps.mapNotNull { it.torsoChangeDeg }
        val single = reps.size == 1 && changes.size == 1
        if (changes.isEmpty() || (changes.size < 2 && !single)) {
            return FormCheckItem(
                "torso", name,
                if (changes.isEmpty()) "Needs the shoulder and hip in view as each rep starts up" else "Needs at least two reps to compare",
                CheckResult.NOT_MEASURED, null, TORSO_POINTS, true, cites
            )
        }
        val where = if (deadlift) "in the first third of the pull" else "in the first third of the way up"
        val togetherText = if (deadlift) "hips and shoulders rose together, within pose error" else "hips and bar rose together, within pose error"
        if (single) {
            // One rep: no spread to judge, but a change inside the pose error is "rose together".
            val c = changes[0]
            val text = "torso angle changed ${signed(c.roundToInt())}° $where (+ = hips rising faster) · pose angle error about 5-15°"
            return if (abs(c) <= TORSO_TOLERANCE_DEG) {
                FormCheckItem(
                    "torso", if (deadlift) "Hips and shoulders rise together" else "Back angle holds",
                    "$text · $togetherText", CheckResult.PASS, TORSO_POINTS, TORSO_POINTS, true, cites
                )
            } else {
                FormCheckItem("torso", name, "$text · needs a second rep to compare", CheckResult.DESCRIBE, null, TORSO_POINTS, true, cites)
            }
        }
        val spread = PoseMath.spread(changes)
        val result = consistency(spread, TORSO_TOLERANCE_DEG)
        val title = if (result == CheckResult.PASS) "$name repeats rep to rep" else "$name changes rep to rep"
        val lo = changes.min().roundToInt()
        val hi = changes.max().roundToInt()
        // Inside the pose error the change can't be told from "rising together", so say that.
        val together = if (changes.all { abs(it) <= TORSO_TOLERANCE_DEG }) " · $togetherText" else ""
        val detail = "torso angle changed ${signed(lo)}° to ${signed(hi)}° $where (+ = hips rising faster)$together · " +
            "rep-to-rep spread ${spread.roundToInt()}° · pose angle error about 5-15°"
        return FormCheckItem("torso", title, detail, result, pointsFor(result, TORSO_POINTS), TORSO_POINTS, true, cites)
    }

    /** Bench: where the bar comes down, rep to rep. No validated limit; judged against video error. */
    internal fun touchCheck(reps: List<RepResult>): FormCheckItem {
        val cites = listOf(FormEvidence.cite("validity.metric.rom"))
        val touches = reps.mapNotNull { it.touchXM }
        if (touches.size < 2) {
            return FormCheckItem(
                "touch", "Touch point",
                if (touches.isEmpty()) "Needs the plate tracked at the bottom of at least two reps" else "Needs at least two reps to compare",
                CheckResult.NOT_MEASURED, null, TORSO_POINTS, true, cites
            )
        }
        val spread = PoseMath.spread(touches)
        val result = consistency(spread, PATH_TOLERANCE_M)
        val title = if (result == CheckResult.PASS) "Bar touches the same spot" else "Touch point moves rep to rep"
        val detail = "touch point spread ${(spread * 100).roundToInt()} cm across reps · video error about ±5 cm"
        return FormCheckItem("touch", title, detail, result, pointsFor(result, TORSO_POINTS), TORSO_POINTS, true, cites)
    }

    internal fun qualityCheck(gate: QualityGate, failures: List<String>, kind: LiftKind): FormCheckItem {
        val cites = listOf(FormEvidence.cite("validity.pose.camera_angle"), FormEvidence.cite("validity.app.powerlifting_2024"))
        val fps = gate.fps.roundToInt()
        if (failures.isEmpty()) {
            val conf = gate.pose?.meanConfidence?.let { " · pose confidence ${(it * 100).roundToInt()}%" }.orEmpty()
            val plate = if (kind == LiftKind.OTHER) "" else ", plate tracked"
            return FormCheckItem(
                "quality", "Clear side view", "side-on, body in frame$plate, $fps fps$conf",
                CheckResult.PASS, if (kind == LiftKind.OTHER) null else QUALITY_POINTS,
                if (kind == LiftKind.OTHER) null else QUALITY_POINTS, false, cites
            )
        }
        return FormCheckItem(
            "quality", "Video quality", failures.joinToString(" · "),
            CheckResult.FAIL, if (kind == LiftKind.OTHER) null else 0,
            if (kind == LiftKind.OTHER) null else QUALITY_POINTS, false, cites
        )
    }

    // ------------------------------------------------------------------ wording

    private fun noun(kind: LiftKind) = when (kind) {
        LiftKind.SQUAT -> "squat"
        LiftKind.BENCH -> "bench"
        LiftKind.DEADLIFT -> "deadlift"
        LiftKind.OTHER -> "this lift"
    }

    private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)

    private fun signed(v: Int) = if (v > 0) "+$v" else "$v"

    /** "6° above flat", "4° below flat", "flat". */
    internal fun thigh(deg: Double): String {
        val d = deg.roundToInt()
        return when {
            d > 0 -> "$d° above flat"
            d < 0 -> "${-d}° below flat"
            else -> "flat"
        }
    }

    private fun thighRange(lo: Double, hi: Double): String {
        val a = lo.roundToInt()
        val b = hi.roundToInt()
        return when {
            a == b -> thigh(lo)
            a >= 0 -> "$a-$b° above flat"
            b <= 0 -> "${-b}-${-a}° below flat"
            else -> "${-a}° below to $b° above flat"
        }
    }
}
