package com.laksh.forge.domain.formcheck

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FormScoringTest {

    private val goodPose = PoseQuality(BodySide.LEFT, coverage = 0.95, meanConfidence = 0.9, sideOnRatio = 0.08)
    private val goodGate = QualityGate(fps = 59.9, plateTrackedFraction = 0.97, pose = goodPose)

    private fun rep(
        i: Int,
        depth: Double? = -12.0,
        descent: Double = 1.5,
        drift: Double? = 0.04,
        torso: Double? = 4.0,
        touch: Double? = null,
        mean: Double? = 0.45
    ) = RepResult(
        index = i, startMs = i * 3000L, bottomMs = i * 3000L + 1500, endMs = i * 3000L + 2800,
        descentS = descent, ascentS = 1.2, meanConcentricMs = mean, peakConcentricMs = mean?.plus(0.3),
        depthDegAboveFlat = depth, barDriftM = drift, torsoChangeDeg = torso, touchXM = touch
    )

    private fun FormScore.check(id: String) = checks.first { it.id == id }

    @Test
    fun `squat weights are 30, 15, 15, 15 and 25 and a clean set scores 100`() {
        val score = FormScoring.score(Lift.SQUAT_HIGH_BAR, (0 until 3).map { rep(it, descent = 1.5 + it * 0.05) }, goodGate)
        assertThat(score.check("depth").maxPoints).isEqualTo(30)
        assertThat(score.check("tempo").maxPoints).isEqualTo(15)
        assertThat(score.check("bar_path").maxPoints).isEqualTo(15)
        assertThat(score.check("torso").maxPoints).isEqualTo(15)
        assertThat(score.check("quality").maxPoints).isEqualTo(25)
        assertThat(score.checks.sumOf { it.maxPoints ?: 0 }).isEqualTo(100)
        assertThat(score.total).isEqualTo(100)
        assertThat(score.basis).isNull()
        assertThat(score.check("depth").title).isEqualTo("Below parallel on every rep")
        assertThat(score.check("bar_path").title).isEqualTo("Bar stays put")
        assertThat(score.check("tempo").title).isEqualTo("Steady descent, rep to rep")
        assertThat(score.check("torso").title).isEqualTo("Back angle repeats rep to rep")
        assertThat(score.check("torso").detail).contains("hips and bar rose together, within pose error")
    }

    @Test
    fun `borderline depth earns half credit, neither a pass nor a penalty`() {
        // 6-7° above flat: the post's "parallel, just" is inside the ±8° video error.
        val score = FormScoring.score(Lift.SQUAT_HIGH_BAR, (0 until 3).map { rep(it, depth = 6.5) }, goodGate)
        val depth = score.check("depth")
        assertThat(depth.result).isEqualTo(CheckResult.BORDERLINE)
        assertThat(depth.points).isEqualTo(15)
        assertThat(depth.title).isEqualTo("Parallel, can't call it")
        assertThat(depth.detail).contains("7° above flat")
        assertThat(score.total).isEqualTo(85)
    }

    @Test
    fun `a shallow rep fails depth for that rep only`() {
        val reps = listOf(rep(0, depth = -12.0), rep(1, depth = -10.0), rep(2, depth = 15.0))
        val depth = FormScoring.score(Lift.SQUAT_LOW_BAR, reps, goodGate).check("depth")
        assertThat(depth.result).isEqualTo(CheckResult.FAIL)
        assertThat(depth.title).isEqualTo("Above parallel on 1 of 3 reps")
        assertThat(depth.points).isEqualTo(20)
        assertThat(depth.detail).contains("12° below to 15° above flat")
    }

    @Test
    fun `heuristic checks judge rep-to-rep consistency with wide tolerances`() {
        // Torso change spreads 38°: past twice the 15° pose error, so the small weight is lost.
        val torso = listOf(2.0, 20.0, 40.0)
        val score = FormScoring.score(Lift.SQUAT_HIGH_BAR, torso.mapIndexed { i, t -> rep(i, torso = t) }, goodGate)
        assertThat(score.check("torso").result).isEqualTo(CheckResult.FAIL)
        assertThat(score.check("torso").heuristic).isTrue()
        assertThat(score.check("torso").points).isEqualTo(0)
        assertThat(score.total).isEqualTo(85)
        // A 12° spread is inside the pose error: consistent.
        val steady = FormScoring.score(Lift.SQUAT_HIGH_BAR, listOf(0.0, 6.0, 12.0).mapIndexed { i, t -> rep(i, torso = t) }, goodGate)
        assertThat(steady.check("torso").result).isEqualTo(CheckResult.PASS)
        // Bar drift that differs by 15 cm between reps is borderline (half of 15 points).
        val path = FormScoring.score(Lift.SQUAT_HIGH_BAR, listOf(0.05, 0.12, 0.20).mapIndexed { i, d -> rep(i, drift = d) }, goodGate)
        assertThat(path.check("bar_path").result).isEqualTo(CheckResult.BORDERLINE)
        assertThat(path.check("bar_path").points).isEqualTo(8)
    }

    @Test
    fun `a failed quality gate describes the set instead of scoring it`() {
        val sideways = QualityGate(60.0, 0.97, PoseQuality(BodySide.LEFT, 0.95, 0.9, 0.5))
        val score = FormScoring.score(Lift.SQUAT_HIGH_BAR, (0 until 3).map { rep(it) }, sideways)
        assertThat(score.total).isNull()
        assertThat(score.notScoredReason).startsWith("Not enough to score")
        assertThat(score.notScoredReason).contains("camera not side-on")
        assertThat(score.check("quality").result).isEqualTo(CheckResult.FAIL)
        // The measurements are still there to read.
        assertThat(score.check("depth").result).isEqualTo(CheckResult.PASS)
    }

    @Test
    fun `missing pose leaves depth not measured and the set unscored`() {
        val noPose = QualityGate(60.0, 0.97, null)
        val score = FormScoring.score(Lift.SQUAT_HIGH_BAR, (0 until 3).map { rep(it, depth = null, torso = null) }, noPose)
        assertThat(score.total).isNull()
        assertThat(score.check("depth").result).isEqualTo(CheckResult.NOT_MEASURED)
        assertThat(score.check("torso").result).isEqualTo(CheckResult.NOT_MEASURED)
    }

    @Test
    fun `bench is scored on 55 points and deadlift on 70, scaled to 100`() {
        val bench = FormScoring.score(
            Lift.BENCH_PRESS,
            (0 until 3).map { rep(it, depth = null, torso = null, touch = 0.30 + it * 0.02) },
            goodGate
        )
        assertThat(bench.checks.map { it.id }).containsNoneOf("depth", "torso")
        assertThat(bench.check("touch").maxPoints).isEqualTo(15)
        assertThat(bench.checks.sumOf { it.maxPoints ?: 0 }).isEqualTo(55)
        assertThat(FormScoring.maxPoints(LiftKind.BENCH)).isEqualTo(55)
        assertThat(bench.total).isEqualTo(100)
        assertThat(bench.basis).contains("55 points")
        assertThat(bench.check("bar_path").detail).contains("toward the shoulders is normal")

        val deadlift = FormScoring.score(
            Lift.DEADLIFT_SUMO,
            listOf(rep(0, depth = null), rep(1, depth = null), rep(2, depth = null, torso = 40.0)),
            goodGate
        )
        assertThat(deadlift.check("torso").title).isEqualTo("Hip-shoulder rise changes rep to rep")
        // Lost 15 of 70 -> 55/70 = 79 of 100.
        assertThat(deadlift.total).isEqualTo(79)
    }

    @Test
    fun `a bigger J-path toward the shoulders never costs a bench point`() {
        // Sideways travel 6 cm then 18 cm (more drive back toward the shoulders on the hard rep).
        val reps = listOf(0.06, 0.18).mapIndexed { i, d -> rep(i, depth = null, torso = null, drift = d, touch = 0.30) }
        val bench = FormScoring.score(Lift.BENCH_PRESS, reps, goodGate)
        val path = bench.check("bar_path")
        assertThat(path.result).isEqualTo(CheckResult.DESCRIBE)
        assertThat(path.maxPoints).isNull()
        assertThat(path.points).isNull()
        assertThat(path.detail).contains("6-18 cm")
        assertThat(bench.total).isEqualTo(100)
        // Without a plate track the bench path is unmeasured but still never blocks the score.
        assertThat(FormScoring.pathCheck(reps.map { rep(it.index, depth = null, torso = null, drift = null, touch = 0.3) }, LiftKind.BENCH).maxPoints).isNull()
    }

    @Test
    fun `a single rep is described, not scored`() {
        val score = FormScoring.score(Lift.SQUAT_HIGH_BAR, listOf(rep(0)), goodGate)
        assertThat(score.total).isNull()
        assertThat(score.notScoredReason).contains("at least 2 reps")
        assertThat(score.check("depth").title).isEqualTo("Below parallel")
    }

    @Test
    fun `a single heavy rep still shows its bar drift and back angle`() {
        // The post's "true max" single: drift 3 cm, torso +4°.
        val single = FormScoring.score(Lift.SQUAT_HIGH_BAR, listOf(rep(0, drift = 0.03, torso = 4.0)), goodGate)
        assertThat(single.check("bar_path").title).isEqualTo("Bar stays put")
        assertThat(single.check("bar_path").result).isEqualTo(CheckResult.PASS)
        assertThat(single.check("bar_path").detail).contains("sideways travel 3 cm")
        assertThat(single.check("torso").title).isEqualTo("Back angle holds")
        assertThat(single.check("torso").detail).contains("+4°")
        assertThat(single.check("torso").detail).contains("hips and bar rose together")
        // Outside the error bands one rep can't be judged, but its numbers are still shown.
        val wide = FormScoring.score(Lift.SQUAT_HIGH_BAR, listOf(rep(0, drift = 0.14, torso = 22.0)), goodGate)
        assertThat(wide.check("bar_path").result).isEqualTo(CheckResult.DESCRIBE)
        assertThat(wide.check("bar_path").detail).contains("14 cm")
        assertThat(wide.check("torso").result).isEqualTo(CheckResult.DESCRIBE)
        assertThat(wide.check("torso").detail).contains("+22°")
        // A deadlift single says it in deadlift terms.
        val pull = FormScoring.score(Lift.DEADLIFT_CONVENTIONAL, listOf(rep(0, depth = null, torso = 3.0)), goodGate)
        assertThat(pull.check("torso").title).isEqualTo("Hips and shoulders rise together")
    }

    @Test
    fun `two reps with one lowering in the clip say which lowering is missing`() {
        val reps = listOf(rep(0, depth = null), RepResult(1, 3000, 3200, 6000, null, 1.2, 0.4, 0.7, null, 0.03, 4.0))
        val tempo = FormScoring.tempoCheck(reps, LiftKind.DEADLIFT)
        assertThat(tempo.result).isEqualTo(CheckResult.NOT_MEASURED)
        assertThat(tempo.detail).contains("lowering of at least two reps")
    }

    @Test
    fun `other lifts get pose and tempo only`() {
        val score = FormScoring.score(Lift.OTHER, (0 until 3).map { rep(it, depth = null, drift = null, torso = null) }, QualityGate(60.0, null, goodPose))
        assertThat(score.total).isNull()
        assertThat(score.checks.map { it.id }).containsExactly("tempo", "quality")
        assertThat(score.check("tempo").result).isEqualTo(CheckResult.DESCRIBE)
    }

    @Test
    fun `IPF depth is shown separately and never judged`() {
        val reps = listOf(
            RepResult(0, 0, 1500, 2800, 1.5, 1.2, 0.4, 0.7, -9.0, 0.03, 3.0, hipAboveKneeM = -0.031),
            RepResult(1, 3000, 4500, 5800, 1.5, 1.2, 0.4, 0.7, -4.0, 0.03, 3.0, hipAboveKneeM = -0.012)
        )
        val ipf = FormScoring.score(Lift.SQUAT_HIGH_BAR, reps, goodGate).check("ipf_depth")
        assertThat(ipf.result).isEqualTo(CheckResult.DESCRIBE)
        assertThat(ipf.maxPoints).isNull()
        assertThat(ipf.detail).contains("hip joint 3 cm below the knee joint")
    }

    @Test
    fun `every check cites its evidence id`() {
        val score = FormScoring.score(Lift.SQUAT_HIGH_BAR, (0 until 3).map { rep(it) }, goodGate)
        for (c in score.checks) {
            assertThat(c.citations).isNotEmpty()
            c.citations.forEach { assertThat(it).containsMatch("\\[[a-z_]+(\\.[a-z0-9_]+)+]$") }
        }
        assertThat(score.check("depth").citations.joinToString()).contains("tech.squat.depth.parallel_angle")
    }
}
