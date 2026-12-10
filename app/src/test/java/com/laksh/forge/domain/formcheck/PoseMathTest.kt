package com.laksh.forge.domain.formcheck

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/** Synthetic landmark helpers shared by the pose tests. */
internal object SyntheticPose {
    /** Portrait 1080x1920 phone video. */
    const val PORTRAIT = 1080.0 / 1920.0

    /**
     * A pose with [joints] on the left side (seen, [leftVis]) and the right side hidden just
     * behind it ([rightVis], [rightOffset] apart in x): what a side-on camera sees.
     */
    fun sample(
        t: Long,
        joints: Map<BodyJoint, NPoint>,
        leftVis: Float = 0.95f,
        rightVis: Float = 0.4f,
        rightOffset: Float = 0.005f,
        presence: Float = 0.99f
    ): PoseSample {
        val n = PoseSample.LANDMARKS
        val x = FloatArray(n)
        val y = FloatArray(n)
        val v = FloatArray(n)
        val p = FloatArray(n)
        for ((j, pt) in joints) {
            x[j.left] = pt.x; y[j.left] = pt.y; v[j.left] = leftVis; p[j.left] = presence
            x[j.right] = pt.x + rightOffset; y[j.right] = pt.y; v[j.right] = rightVis; p[j.right] = presence
        }
        return PoseSample(t, x, y, v, p)
    }

    /**
     * Side-on squatter at depth phase [s] (0 standing, 1 bottom): knee fixed, the thigh swings
     * from vertical (90° above flat) to [bottomThighDeg]; the torso leans from 10° to
     * [bottomLeanDeg]. Lengths in frame-height units.
     */
    fun squatter(s: Double, aspect: Double = PORTRAIT, bottomThighDeg: Double = -10.0, bottomLeanDeg: Double = 45.0): Map<BodyJoint, NPoint> {
        val thigh = 0.2
        val torso = 0.25
        val knee = NPoint(0.5f, 0.7f)
        val th = Math.toRadians(90 + s * (bottomThighDeg - 90))
        val hip = NPoint((knee.x - thigh * cos(th) / aspect).toFloat(), (knee.y - thigh * sin(th)).toFloat())
        val lean = Math.toRadians(10 + s * (bottomLeanDeg - 10))
        val shoulder = NPoint((hip.x + torso * sin(lean) / aspect).toFloat(), (hip.y - torso * cos(lean)).toFloat())
        return mapOf(
            BodyJoint.SHOULDER to shoulder,
            BodyJoint.ELBOW to NPoint(shoulder.x + 0.02f, shoulder.y + 0.05f),
            BodyJoint.WRIST to NPoint(shoulder.x + 0.01f, shoulder.y + 0.02f),
            BodyJoint.HIP to hip,
            BodyJoint.KNEE to knee,
            BodyJoint.ANKLE to NPoint(0.5f, 0.9f)
        )
    }
}

class PoseMathTest {

    private val aspect = SyntheticPose.PORTRAIT

    @Test
    fun `thigh angle reads parallel, above and below in picture space`() {
        val hip = NPoint(0.3f, 0.5f)
        // 30° above flat in pixels: the x step is divided by the aspect to become normalised.
        val dx = (0.2 * cos(Math.toRadians(30.0)) / aspect).toFloat()
        val dy = (0.2 * sin(Math.toRadians(30.0))).toFloat()
        assertThat(PoseMath.thighDegAboveFlat(hip, NPoint(hip.x + dx, hip.y + dy), aspect)).isWithin(0.01).of(30.0)
        assertThat(PoseMath.thighDegAboveFlat(hip, NPoint(hip.x + dx, hip.y - dy), aspect)).isWithin(0.01).of(-30.0)
        assertThat(PoseMath.thighDegAboveFlat(hip, NPoint(hip.x + 0.2f, hip.y), aspect)).isWithin(1e-6).of(0.0)
        // Facing the other way reads the same.
        assertThat(PoseMath.thighDegAboveFlat(hip, NPoint(hip.x - dx, hip.y + dy), aspect)).isWithin(0.01).of(30.0)
    }

    @Test
    fun `synthetic squatter bottoms out at the thigh angle it was built with`() {
        val j = SyntheticPose.squatter(1.0, bottomThighDeg = -6.5)
        assertThat(PoseMath.thighDegAboveFlat(j[BodyJoint.HIP]!!, j[BodyJoint.KNEE]!!, aspect)).isWithin(0.01).of(-6.5)
        val standing = SyntheticPose.squatter(0.0)
        assertThat(PoseMath.thighDegAboveFlat(standing[BodyJoint.HIP]!!, standing[BodyJoint.KNEE]!!, aspect)).isWithin(0.01).of(90.0)
    }

    @Test
    fun `torso lean is measured from vertical`() {
        val hip = NPoint(0.5f, 0.6f)
        assertThat(PoseMath.torsoLeanDeg(NPoint(0.5f, 0.35f), hip, aspect)).isWithin(1e-6).of(0.0)
        val j = SyntheticPose.squatter(1.0, bottomLeanDeg = 45.0)
        assertThat(PoseMath.torsoLeanDeg(j[BodyJoint.SHOULDER]!!, j[BodyJoint.HIP]!!, aspect)).isWithin(0.01).of(45.0)
        val half = SyntheticPose.squatter(0.5, bottomLeanDeg = 45.0)
        assertThat(PoseMath.torsoLeanDeg(half[BodyJoint.SHOULDER]!!, half[BodyJoint.HIP]!!, aspect)).isWithin(0.01).of(27.5)
    }

    @Test
    fun `the side facing the camera is the one the model sees best`() {
        val joints = SyntheticPose.squatter(0.3)
        val leftSeen = (0 until 10).map { SyntheticPose.sample(it * 33L, joints, leftVis = 0.95f, rightVis = 0.3f) }
        assertThat(PoseMath.chooseSide(leftSeen)).isEqualTo(BodySide.LEFT)
        val rightSeen = (0 until 10).map { SyntheticPose.sample(it * 33L, joints, leftVis = 0.2f, rightVis = 0.9f) }
        assertThat(PoseMath.chooseSide(rightSeen)).isEqualTo(BodySide.RIGHT)
    }

    @Test
    fun `smoothing ignores low-confidence landmarks and leaves long gaps empty`() {
        val steady = SyntheticPose.squatter(0.0)
        val samples = (0..30).filter { it * 33L !in 600L..900L }.map { k ->
            val t = k * 33L
            if (t == 495L) {
                // One wild, low-confidence knee: must not drag the track.
                SyntheticPose.sample(t, steady + (BodyJoint.KNEE to NPoint(0.9f, 0.1f)), leftVis = 0.2f)
            } else SyntheticPose.sample(t, steady)
        }
        val frameTimes = (0..30).map { it * 33L }
        val track = PoseMath.track(samples, BodySide.LEFT, frameTimes)
        val atOutlier = track.at(BodyJoint.KNEE, 15)!!
        assertThat(atOutlier.x.toDouble()).isWithin(1e-4).of(0.5)
        assertThat(atOutlier.y.toDouble()).isWithin(1e-4).of(0.7)
        // 627-891 ms had no pose at all: the middle of the gap stays a gap.
        assertThat(track.at(BodyJoint.KNEE, 23)).isNull()
    }

    @Test
    fun `side-on and face-on views are told apart`() {
        val side = SyntheticPose.sample(0, SyntheticPose.squatter(0.0))
        assertThat(PoseMath.sideOnRatio(side, aspect)!!).isLessThan(QualityGate.MAX_SIDE_ON_RATIO)
        // Face-on: shoulders a quarter of the frame width apart, hips a sixth.
        val n = PoseSample.LANDMARKS
        val x = FloatArray(n); val y = FloatArray(n); val v = FloatArray(n) { 0.9f }; val p = FloatArray(n) { 0.99f }
        x[11] = 0.375f; x[12] = 0.625f; y[11] = 0.45f; y[12] = 0.45f
        x[23] = 0.42f; x[24] = 0.58f; y[23] = 0.70f; y[24] = 0.70f
        val front = PoseSample(0, x, y, v, p)
        assertThat(PoseMath.sideOnRatio(front, aspect)!!).isGreaterThan(QualityGate.MAX_SIDE_ON_RATIO)
    }

    @Test
    fun `quality measures coverage and confidence of the joints the lift needs`() {
        val joints = SyntheticPose.squatter(0.2)
        val good = (0 until 8).map { SyntheticPose.sample(it * 33L, joints) }
        val lost = (8 until 10).map { PoseSample.empty(it * 33L) }
        val q = PoseMath.quality(good + lost, BodySide.LEFT, LiftKind.SQUAT, aspect)
        assertThat(q.coverage).isWithin(1e-9).of(0.8)
        assertThat(q.meanConfidence).isWithin(1e-6).of(0.95 * 0.8)
        assertThat(q.sideOnRatio!!).isLessThan(0.05)
    }

    @Test
    fun `joints the near plate hides don't fail the gate when no check reads them`() {
        // Side-on from the bar's end: the hands on the bar (and, at the chest or the start of a
        // pull, the shoulder, elbow and knee) sit behind the plate, so the model marks them unseen.
        fun hidden(vararg joints: BodyJoint) = (0 until 20).map { k ->
            SyntheticPose.sample(k * 33L, SyntheticPose.squatter(0.3)).also { s ->
                for (j in joints) { s.visibility[j.left] = 0.15f; s.visibility[j.right] = 0.1f }
            }
        }
        val bench = PoseMath.quality(hidden(BodyJoint.SHOULDER, BodyJoint.ELBOW, BodyJoint.WRIST), BodySide.LEFT, LiftKind.BENCH, aspect)
        assertThat(bench.coverage).isWithin(1e-9).of(1.0)
        assertThat(QualityGate(60.0, 0.95, bench).failures(LiftKind.BENCH)).isEmpty()
        val deadlift = PoseMath.quality(hidden(BodyJoint.WRIST, BodyJoint.KNEE), BodySide.LEFT, LiftKind.DEADLIFT, aspect)
        assertThat(QualityGate(60.0, 0.95, deadlift).failures(LiftKind.DEADLIFT)).isEmpty()
        val squat = PoseMath.quality(hidden(BodyJoint.SHOULDER, BodyJoint.WRIST, BodyJoint.ELBOW), BodySide.LEFT, LiftKind.SQUAT, aspect)
        assertThat(QualityGate(60.0, 0.95, squat).failures(LiftKind.SQUAT)).isEmpty()
        // A joint a check does read still counts against confidence when it's hidden.
        val hipHidden = PoseMath.quality(hidden(BodyJoint.HIP), BodySide.LEFT, LiftKind.SQUAT, aspect)
        assertThat(QualityGate(60.0, 0.95, hipHidden).failures(LiftKind.SQUAT).joinToString()).contains("low pose confidence")
    }

    @Test
    fun `quality gate downgrades to not measured instead of guessing`() {
        val ok = PoseQuality(BodySide.LEFT, coverage = 0.95, meanConfidence = 0.9, sideOnRatio = 0.08)
        assertThat(QualityGate(59.9, 0.95, ok).failures(LiftKind.SQUAT)).isEmpty()
        // Nominal 30 fps phone video (29.97) passes; 24 fps doesn't.
        assertThat(QualityGate(29.97, 0.95, ok).failures(LiftKind.SQUAT)).isEmpty()
        assertThat(QualityGate(24.0, 0.95, ok).failures(LiftKind.SQUAT)).containsExactly("24 fps (needs 30)")
        assertThat(QualityGate(60.0, 0.95, PoseQuality(BodySide.LEFT, 0.95, 0.9, 0.5)).failures(LiftKind.SQUAT))
            .containsExactly("camera not side-on")
        assertThat(QualityGate(60.0, 0.95, PoseQuality(BodySide.LEFT, 0.5, 0.9, 0.1)).failures(LiftKind.SQUAT))
            .containsExactly("body out of frame or not found in 50% of frames")
        assertThat(QualityGate(60.0, 0.95, PoseQuality(BodySide.LEFT, 0.9, 0.4, 0.1)).failures(LiftKind.SQUAT))
            .containsExactly("low pose confidence (40%)")
        assertThat(QualityGate(60.0, null, ok).failures(LiftKind.SQUAT)).containsExactly("no plate marked")
        assertThat(QualityGate(60.0, 0.5, ok).failures(LiftKind.BENCH)).containsExactly("plate tracked in only 50% of frames")
        assertThat(QualityGate(60.0, 0.95, null).failures(LiftKind.DEADLIFT)).containsExactly("no pose tracking")
        // Lifts without bar checks don't need a plate.
        assertThat(QualityGate(60.0, null, ok).failures(LiftKind.OTHER)).isEmpty()
    }
}
