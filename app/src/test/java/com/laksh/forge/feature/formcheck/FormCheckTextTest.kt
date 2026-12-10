package com.laksh.forge.feature.formcheck

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FormCheckTextTest {

    private fun frame(t: Long, rep: Int? = 0, thigh: Float? = null) = OverlayFrame(
        tMs = t, joints = emptyMap(), bar = null, barTracked = true, barHeightM = null,
        velocityMs = null, phase = RepPhase.DESCENT, repIndex = rep, thighDegAboveFlat = thigh
    )

    @Test
    fun `velocity pill reads like the post, with direction`() {
        assertThat(FormCheckText.velocityPill(-0.28f)).isEqualTo("0.28 m/s down")
        assertThat(FormCheckText.velocityPill(0.171f)).isEqualTo("0.17 m/s up")
    }

    @Test
    fun `near-zero speed is still, and no plate means no velocity`() {
        assertThat(FormCheckText.velocityPill(0.01f)).isEqualTo("still")
        assertThat(FormCheckText.velocityPill(null)).isNull()
    }

    @Test
    fun `a few degrees from flat is too close to call on video`() {
        // 6-7 degrees above flat is inside the pose error band, so it is not "parallel, just".
        assertThat(FormCheckText.depth(6.5)).isEqualTo(FormCheckText.Depth.BORDERLINE)
        assertThat(FormCheckText.depthHeadline(6.5)).isEqualTo("Around parallel")
        assertThat(FormCheckText.depthDetail(6.5)).isEqualTo("thigh 7° above flat · too close to call on video")
        assertThat(FormCheckText.depth(-8.0)).isEqualTo(FormCheckText.Depth.BORDERLINE)
    }

    @Test
    fun `clear depth outside the band is called`() {
        assertThat(FormCheckText.depth(12.0)).isEqualTo(FormCheckText.Depth.ABOVE)
        assertThat(FormCheckText.depth(-15.0)).isEqualTo(FormCheckText.Depth.BELOW)
        assertThat(FormCheckText.depthDetail(-15.0)).isEqualTo("thigh 15° below flat")
    }

    @Test
    fun `velocity loss bands follow the evidence`() {
        assertThat(FormCheckText.velocityLossBand(12.0, LiftFamily.SQUAT)).isEqualTo("likely well short of failure")
        assertThat(FormCheckText.velocityLossBand(20.0, LiftFamily.SQUAT)).isEqualTo("likely moderate to hard")
        assertThat(FormCheckText.velocityLossBand(40.0, LiftFamily.SQUAT)).isEqualTo("likely moderate to hard")
        assertThat(FormCheckText.velocityLossBand(41.0, LiftFamily.SQUAT)).isEqualTo("likely close to failure")
        // Squat cut-offs are not reused for bench or deadlift.
        assertThat(FormCheckText.velocityLossBand(38.0, LiftFamily.BENCH)).isNull()
        assertThat(FormCheckText.velocityLossBand(45.0, LiftFamily.DEADLIFT)).isNull()
        assertThat(FormCheckText.velocityLossLine(38.0, LiftFamily.BENCH, 0.80)).contains("no validated cut-offs for bench")
    }

    @Test
    fun `velocity loss inside the per-rep error is a can't-tell`() {
        // 0.50 first rep: ±0.05 on each end spreads the loss by up to 20 points.
        assertThat(FormCheckText.velocityLossLine(16.0, LiftFamily.SQUAT, 0.50)).contains("can't tell from video")
        assertThat(FormCheckText.velocityLossLine(16.0, LiftFamily.SQUAT, null)).contains("can't tell from video")
        assertThat(FormCheckText.velocityLossLine(45.0, LiftFamily.SQUAT, 0.60)).endsWith("likely close to failure")
    }

    @Test
    fun `near-limit only inside the population range and always as a range`() {
        val line = FormCheckText.nearLimitLine(LiftFamily.SQUAT, 0.24)
        assertThat(line).contains("0.23-0.32 m/s")
        assertThat(line).contains("± 0.05")
        assertThat(FormCheckText.nearLimitLine(LiftFamily.SQUAT, 0.60)).isNull()
        assertThat(FormCheckText.nearLimitLine(LiftFamily.OTHER, 0.10)).isNull()
        assertThat(FormCheckText.nearLimitLine(LiftFamily.BENCH, null)).isNull()
    }

    @Test
    fun `frame lookup returns the newest frame at or before the time`() {
        val frames = listOf(frame(0), frame(16), frame(33), frame(50))
        assertThat(frames.frameAt(-1)).isNull()
        assertThat(frames.frameAt(0)?.tMs).isEqualTo(0)
        assertThat(frames.frameAt(32)?.tMs).isEqualTo(16)
        assertThat(frames.frameAt(33)?.tMs).isEqualTo(33)
        assertThat(frames.frameAt(10_000)?.tMs).isEqualTo(50)
        assertThat(emptyList<OverlayFrame>().indexAt(5)).isEqualTo(-1)
    }

    @Test
    fun `phase names change with the lift`() {
        assertThat(FormCheckText.phaseLabel(LiftFamily.SQUAT, RepPhase.BOTTOM)).isEqualTo("the hole")
        assertThat(FormCheckText.phaseLabel(LiftFamily.BENCH, RepPhase.BOTTOM)).isEqualTo("on the chest")
        assertThat(FormCheckText.phaseLabel(LiftFamily.DEADLIFT, RepPhase.ASCENT)).isEqualTo("pull")
    }

    @Test
    fun `lift guesses from exercise ids and names`() {
        assertThat(FormLift.guess("barbell_back_squat")).isEqualTo(FormLift.SQUAT_HIGH_BAR)
        assertThat(FormLift.guess("Low-bar squat")).isEqualTo(FormLift.SQUAT_LOW_BAR)
        assertThat(FormLift.guess("Barbell Bench Press")).isEqualTo(FormLift.BENCH)
        assertThat(FormLift.guess("Sumo Deadlift")).isEqualTo(FormLift.DEADLIFT_SUMO)
        assertThat(FormLift.guess("deadlift")).isEqualTo(FormLift.DEADLIFT_CONVENTIONAL)
        assertThat(FormLift.guess("Romanian deadlift")).isEqualTo(FormLift.OTHER)
        assertThat(FormLift.guess("Dumbbell bench press")).isEqualTo(FormLift.OTHER)
        assertThat(FormLift.guess("Front squat")).isEqualTo(FormLift.OTHER)
        assertThat(FormLift.guess("Pull-up")).isEqualTo(FormLift.OTHER)
    }

    @Test
    fun `a true max is an estimate from the lift's own 1RM speed range`() {
        val near = FormCheckText.effortCheck(LiftFamily.SQUAT, 0.27)!!
        assertThat(near.title).isEqualTo("Near your limit (estimate)")
        assertThat(near.detail).contains("0.27 ± 0.05 m/s")
        assertThat(near.detail).contains("0.23-0.32 m/s")
        assertThat(near.status).isEqualTo(CheckStatus.DESCRIBE)
        assertThat(near.citations.single()).contains("vbt.squat.mvt.banyard")
        // Bench uses its own (slower) range, not the squat's.
        assertThat(FormCheckText.effortCheck(LiftFamily.BENCH, 0.20)!!.detail).contains("0.10-0.17 m/s")
        assertThat(FormCheckText.effortCheck(LiftFamily.SQUAT, null)).isNull()
        assertThat(FormCheckText.effortCheck(LiftFamily.OTHER, 0.2)).isNull()
    }

    @Test
    fun `a fast set is never called short of the limit`() {
        // A heavy double where rep 2 was missed: Forge only sees rep 1 at 0.40 m/s. No evidence
        // supports "short of your limit", so nothing is said either way.
        assertThat(FormCheckText.effortCheck(LiftFamily.SQUAT, 0.40)).isNull()
        assertThat(FormCheckText.effortCheck(LiftFamily.BENCH, 0.45)).isNull()
        assertThat(FormCheckText.effortCheck(LiftFamily.DEADLIFT, 0.22)).isNull()
    }

    @Test
    fun `no effort read from a video that failed the quality gate`() {
        assertThat(FormCheckText.effortCheck(LiftFamily.SQUAT, 0.27, gatePassed = false)).isNull()
    }

    @Test
    fun `the RIR the person logged outranks the population range`() {
        // Logged RIR 3, slowest rep 0.30 m/s: not "near your limit" (scoringGuidance 4).
        val rir3 = FormCheckText.effortCheck(LiftFamily.SQUAT, 0.30, logged = LoggedEffort(rir = 3.0, rpe = null))!!
        assertThat(rir3.title).isEqualTo("Effort: going by your log")
        assertThat(rir3.detail).contains("you logged RIR 3")
        assertThat(rir3.title).doesNotContain("Near your limit")
        assertThat(FormCheckText.effortCheck(LiftFamily.SQUAT, 0.30, logged = LoggedEffort(null, 8.0))!!.detail).contains("RPE 8")
        // RIR 0-1 agrees with "near your limit".
        assertThat(FormCheckText.effortCheck(LiftFamily.SQUAT, 0.30, logged = LoggedEffort(1.0, null))!!.title).isEqualTo("Near your limit (estimate)")
        assertThat(LoggedEffort(0.0, null).atLimit).isTrue()
        assertThat(LoggedEffort(null, 9.5).atLimit).isTrue()
        assertThat(LoggedEffort(2.5, null).label).isEqualTo("RIR 2.5")
    }

    @Test
    fun `sumo is told the deadlift range isn't sumo-specific`() {
        assertThat(FormCheckText.effortCheck(LiftFamily.DEADLIFT, 0.15, sumo = true)!!.detail).contains("no study separates sumo from conventional")
        assertThat(FormCheckText.effortCheck(LiftFamily.DEADLIFT, 0.15)!!.detail).doesNotContain("sumo")
    }

    @Test
    fun `fatigue bands are withheld on a failed gate or a set logged at the limit`() {
        assertThat(FormCheckText.bandsWithheld(gatePassed = true, logged = null)).isNull()
        assertThat(FormCheckText.bandsWithheld(gatePassed = true, logged = LoggedEffort(3.0, null))).isNull()
        val gate = FormCheckText.bandsWithheld(gatePassed = false, logged = null)!!
        val limit = FormCheckText.bandsWithheld(gatePassed = true, logged = LoggedEffort(0.0, null))!!
        // A 0.80 m/s first rep gives ±12.5 % of per-rep error; 15 % and 30 % are outside it.
        assertThat(FormCheckText.velocityLossLine(30.0, LiftFamily.SQUAT, 0.80)).endsWith("likely moderate to hard")
        assertThat(FormCheckText.velocityLossLine(15.0, LiftFamily.SQUAT, 0.80, limit)).doesNotContain("well short of failure")
        assertThat(FormCheckText.velocityLossLine(15.0, LiftFamily.SQUAT, 0.80, limit)).contains("logged this set at your limit")
        assertThat(FormCheckText.velocityLossLine(30.0, LiftFamily.BENCH, 0.80, gate)).doesNotContain("under half the reps")
        // Inside the per-rep error it is still a can't-tell, whatever else applies.
        assertThat(FormCheckText.velocityLossLine(8.0, LiftFamily.SQUAT, 0.50, gate)).contains("can't tell from video")
    }

    @Test
    fun `rep rows show drift and torso change`() {
        assertThat(FormCheckText.repDrift(3.4)).isEqualTo("3 cm")
        assertThat(FormCheckText.repTorso(4.2)).isEqualTo("+4°")
        assertThat(FormCheckText.repTorso(-6.0)).isEqualTo("-6°")
    }

    @Test
    fun `hip and knee are named as joint centres`() {
        assertThat(FormCheckText.hipKneeLine(-3.4)).isEqualTo("hip joint 3 cm below knee joint")
        assertThat(FormCheckText.hipKneeLine(2.0)).isEqualTo("hip joint 2 cm above knee joint")
        assertThat(FormCheckText.hipKneeLine(0.2)).isEqualTo("hip joint level with knee joint")
    }

    @Test
    fun `privacy line says frames stay on the phone and names Google's statistics`() {
        assertThat(FormCheckText.PRIVACY_LINE).contains("Video frames never leave your phone")
        assertThat(FormCheckText.PRIVACY_LINE).contains("only the numbers")
        assertThat(FormCheckText.PRIVACY_LINE).contains("anonymous performance statistics")
    }
}
