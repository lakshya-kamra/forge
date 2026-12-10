package com.laksh.forge.domain.formcheck

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos

/**
 * Whole synthetic sets through the same assembly the engine uses: a side-on squatter on
 * variable-rate 60 fps frame times, the plate on a portrait tracking image.
 */
class FormAssemblyTest {

    private val aspect = SyntheticPose.PORTRAIT
    private val imageW = 200
    private val imageH = 356
    private val mPerPx = 0.005

    /** 0 standing, 1 at the bottom: three 2 s reps between 0.5 s and 6.5 s. */
    private fun depthPhase(t: Long): Double =
        if (t < 500 || t > 6500) 0.0 else (1 - cos(2 * PI * (t - 500) / 2000.0)) / 2

    private val frameTimes: List<Long> = buildList {
        var t = 0L
        var k = 0
        while (t <= 7000) {
            add(t)
            t += if (k++ % 2 == 0) 16 else 17
        }
    }

    /** Bar 0.5 m of travel per rep, a little sideways sway, all frames tracked. */
    private fun bar(): BarTrack = BarTrack(
        frameTimes.map { t ->
            val s = depthPhase(t)
            val hM = 0.5 - 0.5 * s
            BarObservation(x = (100 + 4 * s).toFloat(), y = (300 - hM / mPerPx).toFloat(), tracked = true)
        },
        imageW, imageH, mPerPx
    )

    private fun pose(posePhase: (Long) -> Double = ::depthPhase): List<PoseSample> =
        frameTimes.map { t -> SyntheticPose.sample(t, SyntheticPose.squatter(posePhase(t), aspect, bottomThighDeg = -10.0, bottomLeanDeg = 45.0)) }

    private fun assemble(bar: BarTrack?, pose: List<PoseSample>?, lift: Lift = Lift.SQUAT_HIGH_BAR) =
        FormAssembly.assemble(lift, 59.9, 7000, frameTimes, bar, pose, aspect, emptyList())

    @Test
    fun `a clean side-on squat set is measured and scored`() {
        val a = assemble(bar(), pose())
        assertThat(a.reps).hasSize(3)
        for (r in a.reps) {
            // Built to bottom out 10° below flat; smoothing may shave a fraction of a degree.
            assertThat(r.depthDegAboveFlat!!).isWithin(1.0).of(-10.0)
            // Hip joint below the knee joint at the bottom: 0.2 * sin 10° of the frame height.
            assertThat(r.hipAboveKneeM!!).isWithin(0.005).of(-0.2 * Math.sin(Math.toRadians(10.0)) * imageH * mPerPx)
            // The chest rises on the way up here (lean 45° -> ~33° a third of the way up).
            assertThat(r.torsoChangeDeg!!).isWithin(2.0).of(-11.7)
            assertThat(r.meanConcentricMs!!).isGreaterThan(0.3)
        }
        assertThat(a.score.total).isEqualTo(100)
        assertThat(a.score.checks.first { it.id == "depth" }.result).isEqualTo(CheckResult.PASS)
        assertThat(a.warnings).isEmpty()
    }

    @Test
    fun `frames carry the real pose, thigh angle and phases for the overlay`() {
        val a = assemble(bar(), pose())
        val bottom = a.frames.minBy { kotlin.math.abs(it.tMs - 1500) }
        assertThat(bottom.hip).isNotNull()
        assertThat(bottom.knee).isNotNull()
        assertThat(bottom.shoulder).isNotNull()
        assertThat(bottom.phase).isEqualTo(Phase.BOTTOM)
        assertThat(bottom.thighDegAboveFlat!!).isWithin(1.0).of(-10.0)
        val descending = a.frames.minBy { kotlin.math.abs(it.tMs - 1000) }
        assertThat(descending.phase).isEqualTo(Phase.DESCENT)
        assertThat(descending.velocityMs!!).isLessThan(0.0)
        assertThat(a.frames.first().phase).isEqualTo(Phase.SETUP)
        assertThat(a.frames.map { it.tMs }).isInOrder()
    }

    @Test
    fun `without a plate, reps come from the hips and the set is described, not scored`() {
        val a = assemble(bar = null, pose = pose())
        assertThat(a.reps).hasSize(3)
        assertThat(a.reps.all { it.meanConcentricMs == null && it.barDriftM == null }).isTrue()
        assertThat(a.reps.first().depthDegAboveFlat!!).isWithin(1.0).of(-10.0)
        assertThat(a.score.total).isNull()
        assertThat(a.score.notScoredReason).contains("no plate marked")
        assertThat(a.velocityLossPct).isNull()
    }

    @Test
    fun `a bar rep the body never made is dropped as a tracker jump`() {
        // The hips stop after two reps; the "third rep" exists only in the plate track.
        val a = assemble(bar(), pose { t -> if (t > 4500) 0.0 else depthPhase(t) })
        assertThat(a.reps).hasSize(2)
        assertThat(a.warnings.joinToString()).contains("Left out 1 bar movement")
    }

    @Test
    fun `pose turned toward the camera fails the gate`() {
        val turned = frameTimes.map { t ->
            SyntheticPose.sample(t, SyntheticPose.squatter(depthPhase(t), aspect), rightOffset = 0.3f, rightVis = 0.9f)
        }
        val a = assemble(bar(), turned)
        assertThat(a.score.total).isNull()
        assertThat(a.score.notScoredReason).contains("camera not side-on")
        assertThat(a.warnings.joinToString()).contains("turned toward the camera")
    }

    @Test
    fun `nobody in the video is reported, not guessed`() {
        val a = assemble(bar(), frameTimes.map { PoseSample.empty(it) })
        assertThat(a.reps).hasSize(3)
        assertThat(a.reps.all { it.depthDegAboveFlat == null }).isTrue()
        assertThat(a.score.total).isNull()
        assertThat(a.score.notScoredReason).contains("no person found")
    }

    @Test
    fun `deadlift pull and lowering exclude the lockout hold`() {
        // Two pulls: 1 s up, a 1 s lockout that creeps 3 mm higher (leaning back), 1 s down.
        fun h(t: Long): Double {
            for (start in listOf(500L, 4000L)) {
                val u = (t - start) / 1000.0
                when {
                    u < 0 -> continue
                    u < 1 -> return 0.25 - 0.25 * cos(PI * u)
                    u < 2 -> return 0.5 + 0.003 * (u - 1)
                    u < 3 -> return 0.253 + 0.25 * cos(PI * (u - 2))
                }
            }
            return 0.0
        }
        val times = (0..8000 step 16).map { it.toLong() }
        val bar = BarTrack(times.map { BarObservation(100f, (300 - h(it) / mPerPx).toFloat(), true) }, imageW, imageH, mPerPx)
        val a = FormAssembly.assemble(Lift.DEADLIFT_CONVENTIONAL, 62.5, 8000, times, bar, null, aspect, emptyList())
        assertThat(a.reps).hasSize(2)
        for (r in a.reps) {
            // The whole 1 s pull and 1 s lowering, not the ~2 s up to the hold's peak, and not
            // only the 5-95 % middle (~0.71 s) either.
            assertThat(r.ascentS!!).isWithin(0.05).of(1.0)
            assertThat(r.descentS!!).isWithin(0.05).of(1.0)
            // Full-concentric mean speed, as the 1RM speeds it is compared with: 0.5 m in 1 s.
            assertThat(r.meanConcentricMs!!).isWithin(0.03).of(0.50)
        }
        fun phaseNear(t: Long) = a.frames.minBy { kotlin.math.abs(it.tMs - t) }.phase
        assertThat(phaseNear(2000)).isEqualTo(Phase.LOCKOUT)
        assertThat(phaseNear(3000)).isEqualTo(Phase.DESCENT)
        // Resting on the floor between pulls.
        assertThat(phaseNear(3800)).isEqualTo(Phase.BOTTOM)
    }

    /** Three identical paused squats: 0.5 m, 1.3 s down, 1.0 s in the hole, 0.83 s up (true 0.60 m/s). */
    private fun pausedSquatH(t: Long): Double {
        for (k in 0 until 3) {
            val u = (t - (500 + k * 3630L)) / 1000.0
            when {
                u < 0 -> return 0.5
                u < 1.3 -> return 0.25 + 0.25 * cos(PI * u / 1.3)
                u < 2.3 -> return 0.0
                u < 3.13 -> return 0.25 - 0.25 * cos(PI * (u - 2.3) / 0.83)
            }
        }
        return 0.5
    }

    private fun noisyBar(times: List<Long>, seed: Long, h: (Long) -> Double): BarTrack {
        val rnd = java.util.Random(seed)
        // 2 mm of tracker noise (0.4 tracking px here).
        return BarTrack(
            times.map { BarObservation(100f, (300 - (h(it) + 0.002 * rnd.nextGaussian()) / mPerPx).toFloat(), true) },
            imageW, imageH, mPerPx
        )
    }

    @Test
    fun `a pause in the hole is the bottom, not slow ascent or descent`() {
        val times = frameTimesTo(11_500)
        for (seed in 1L..5L) {
            val a = FormAssembly.assemble(Lift.SQUAT_HIGH_BAR, 59.9, 11_500, times, noisyBar(times, seed) { pausedSquatH(it) }, null, aspect, emptyList())
            assertThat(a.reps).hasSize(3)
            for (r in a.reps) {
                assertThat(r.meanConcentricMs!!).isWithin(0.05).of(0.60)
                assertThat(r.descentS!!).isWithin(0.12).of(1.3)
                assertThat(r.ascentS!!).isWithin(0.08).of(0.83)
            }
            // Identical reps: no velocity loss to speak of, and descents that agree.
            assertThat(kotlin.math.abs(a.velocityLossPct!!)).isLessThan(10.0)
            assertThat(FormScoring.tempoCheck(a.reps, LiftKind.SQUAT).result).isEqualTo(CheckResult.PASS)
            // The whole pause reads as the hole.
            for (t in listOf(1850L, 2300L, 2750L, 5900L)) {
                assertThat(a.frames.minBy { kotlin.math.abs(it.tMs - t) }.phase).isEqualTo(Phase.BOTTOM)
            }
        }
    }

    @Test
    fun `a deadlift clip ending at lockout times only the lowerings it shows`() {
        // Three pulls (1.2 s up, 1 s hold, 1.2 s down, 1 s on the floor); the clip ends mid-hold.
        fun h(t: Long): Double {
            var out = 0.0
            for (start in listOf(500L, 4900L, 9300L)) {
                val u = (t - start) / 1000.0
                if (u < 0) continue
                out = when {
                    u < 1.2 -> 0.25 - 0.25 * cos(PI * u / 1.2)
                    u < 2.2 -> 0.5
                    u < 3.4 -> 0.25 + 0.25 * cos(PI * (u - 2.2) / 1.2)
                    else -> 0.0
                }
            }
            return out
        }
        val times = frameTimesTo(10_900)
        val a = FormAssembly.assemble(Lift.DEADLIFT_CONVENTIONAL, 59.9, 10_900, times, noisyBar(times, 7L, ::h), null, aspect, emptyList())
        assertThat(a.reps).hasSize(3)
        assertThat(a.reps[0].descentS!!).isWithin(0.1).of(1.2)
        assertThat(a.reps[1].descentS!!).isWithin(0.1).of(1.2)
        // The hold the clip ends in is not a lowering.
        assertThat(a.reps[2].descentS).isNull()
        assertThat(a.warnings.joinToString()).contains("ends before the last rep was lowered")
        assertThat(FormScoring.tempoCheck(a.reps, LiftKind.DEADLIFT).result).isEqualTo(CheckResult.PASS)
        assertThat(a.frames.last().phase).isEqualTo(Phase.LOCKOUT)
        // Back on the floor after a lowering, not still "lowering".
        assertThat(a.frames.minBy { kotlin.math.abs(it.tMs - 4500) }.phase).isEqualTo(Phase.BOTTOM)
    }

    @Test
    fun `a squat whose shoulder the plate hides is measured from the bar on the back and scored`() {
        // Filmed from the bar's end: the near plate covers the shoulder joint all set long.
        val hidden = pose().map { s ->
            s.visibility[BodyJoint.SHOULDER.left] = 0.2f
            s.visibility[BodyJoint.SHOULDER.right] = 0.1f
            s
        }
        // The plate rides on the upper back, where the shoulder is.
        val onBack = BarTrack(
            frameTimes.map { t ->
                val sh = SyntheticPose.squatter(depthPhase(t), aspect, bottomThighDeg = -10.0, bottomLeanDeg = 45.0)[BodyJoint.SHOULDER]!!
                BarObservation(sh.x * imageW, sh.y * imageH, true)
            },
            imageW, imageH, mPerPx
        )
        val seen = assemble(onBack, pose())
        val a = assemble(onBack, hidden)
        assertThat(a.reps).hasSize(3)
        // The bar on the back gives the same torso change the visible shoulder would.
        for ((r, ref) in a.reps.zip(seen.reps)) {
            assertThat(r.torsoChangeDeg!!).isLessThan(-5.0)
            assertThat(r.torsoChangeDeg!!).isWithin(1.0).of(ref.torsoChangeDeg!!)
        }
        assertThat(a.score.check("quality").result).isEqualTo(CheckResult.PASS)
        assertThat(a.score.total).isEqualTo(100)
    }

    private fun FormScore.check(id: String) = checks.first { it.id == id }

    private fun frameTimesTo(endMs: Long): List<Long> = buildList {
        var t = 0L
        var k = 0
        while (t <= endMs) {
            add(t)
            t += if (k++ % 2 == 0) 16 else 17
        }
    }
}
