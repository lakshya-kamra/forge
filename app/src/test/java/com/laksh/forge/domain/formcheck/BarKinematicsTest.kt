package com.laksh.forge.domain.formcheck

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp

class BarKinematicsTest {

    /** Three squat reps: 0.5 m range, 2 s per rep, on uneven (variable-rate) frame times. */
    private fun squatSet(): List<BarKinematics.Sample> {
        val out = mutableListOf<BarKinematics.Sample>()
        var t = 0L
        var k = 0
        while (t <= 7000) {
            val h = if (t < 500 || t > 6500) 0.5 else 0.25 + 0.25 * cos(2 * PI * (t - 500) / 2000.0)
            out += BarKinematics.Sample(t, 0.0, h)
            t += if (k++ % 2 == 0) 16 else 17
        }
        return out
    }

    @Test
    fun `quadratic smoothing recovers velocity on real frame times`() {
        val s = (0 until 100).map { BarKinematics.Sample(it * 16L + (it % 3), 0.0, 0.3 * (it * 16L + (it % 3)) / 1000.0) }
        val v = BarKinematics.smooth(s)
        assertThat(v[50]!!.second).isWithin(1e-6).of(0.3)
    }

    @Test
    fun `three squat reps are segmented, not ghosted`() {
        val s = squatSet()
        val reps = BarKinematics.segment(s.map { it.tMs }, s.map { it.hM }, startsAtBottom = false)
        assertThat(reps).hasSize(3)
        // Bottom of the first rep is at t = 1.5 s.
        assertThat(s[reps[0].bottom].tMs).isIn(com.google.common.collect.Range.closed(1480L, 1520L))
    }

    @Test
    fun `a pause in the hole is neither descent nor ascent, wherever the lowest sample falls`() {
        // 0.5 m: 1.3 s down, 1.0 s pause (with a 1 mm dip late in it), 0.83 s up.
        val times = (0..4000 step 16).map { it.toLong() }
        val h = times.map { t ->
            val u = (t - 500) / 1000.0
            when {
                u < 0 -> 0.5
                u < 1.3 -> 0.25 + 0.25 * cos(PI * u / 1.3)
                u < 2.3 -> if (u in 2.1..2.15) -0.001 else 0.0
                u < 3.13 -> 0.25 - 0.25 * cos(PI * (u - 2.3) / 0.83)
                else -> 0.5
            }
        }
        val v = BarKinematics.smooth(times.indices.map { BarKinematics.Sample(times[it], 0.0, h[it]) }).map { it?.second ?: 0.0 }
        val rep = BarKinematics.segment(times, h, startsAtBottom = false, v = v).single()
        // The lowest sample is late in the pause, but the phases end and start at its edges.
        assertThat(times[rep.bottom]).isIn(com.google.common.collect.Range.closed(2600L, 2650L))
        assertThat(times[rep.descentEnd!!] - times[rep.start]).isIn(com.google.common.collect.Range.closed(1200L, 1340L))
        assertThat(times[rep.top] - times[rep.ascentStart]).isIn(com.google.common.collect.Range.closed(760L, 860L))
    }

    @Test
    fun `a deadlift clip that ends at lockout leaves the last lowering unmeasured`() {
        // Two 0.5 m pulls (1.2 s up, 1 s hold, 1.2 s down); the clip stops during the second hold.
        val times = (0..6500 step 16).map { it.toLong() }
        val h = times.map { t ->
            var out = 0.0
            for (start in listOf(500L, 4900L)) {
                val u = (t - start) / 1000.0
                if (u < 0) continue
                out = when {
                    u < 1.2 -> 0.25 - 0.25 * cos(PI * u / 1.2)
                    u < 2.2 -> 0.5
                    u < 3.4 -> 0.25 + 0.25 * cos(PI * (u - 2.2) / 1.2)
                    else -> 0.0
                }
            }
            out
        }
        val reps = BarKinematics.segment(times, h, startsAtBottom = true)
        assertThat(reps).hasSize(2)
        assertThat(reps[0].lowerStart).isNotNull()
        assertThat(reps[0].descentEnd).isNotNull()
        assertThat(reps[1].lowerStart).isNull()
        assertThat(reps[1].descentEnd).isNull()
        assertThat(reps[1].end).isEqualTo(times.lastIndex)
    }

    @Test
    fun `small wobbles are not reps`() {
        val h = (0 until 300).map { 0.5 + 0.02 * cos(it / 5.0) }
        assertThat(BarKinematics.segment(h.indices.map { it * 16L }, h, startsAtBottom = false)).isEmpty()
    }

    @Test
    fun `velocity loss is first rep against last rep`() {
        // A noisy slow middle rep must not move the number.
        assertThat(BarKinematics.velocityLossPct(listOf(0.50, 0.40, 0.48))!!).isWithin(1e-9).of(4.0)
        assertThat(BarKinematics.velocityLossPct(listOf(0.50))).isNull()
    }

    @Test
    fun `circle fit finds a plate rim`() {
        val w = 200
        val px = FloatArray(w * w) { i ->
            val x = i % w - 90.0
            val y = i / w - 110.0
            if (x * x + y * y < 40.0 * 40.0) 40f else 200f
        }
        val fit = PlateFinder.fitRim(Luma(w, w, px), 95f, 105f)!!
        assertThat(fit.centerX.toDouble()).isWithin(1.5).of(90.0)
        assertThat(fit.centerY.toDouble()).isWithin(1.5).of(110.0)
        assertThat(fit.radiusPx.toDouble()).isWithin(2.0).of(40.0)
    }

    @Test
    fun `tracking scale is the one the luma image is really built at`() {
        // A 4K close-up: 288 px plate radius on the 1280-wide calibration frame, 864 px at 4K.
        // 20 / 864 is below the luma floor, so positions and metres must use the floor too.
        val plate = PlateCalibration(centerX = 640f, centerY = 360f, radiusPx = 288f, frameWidth = 1280, frameHeight = 720, diameterM = 0.45)
        val s = TrackSetup.of(plate, frameWidth = 3840, trackRadius = 20f)
        assertThat(s.scale).isEqualTo(Luma.clampScale(20f / 864f))
        assertThat(s.scale).isEqualTo(Luma.MIN_SCALE)
        assertThat(s.cx.toDouble()).isWithin(1e-3).of(1920.0 * Luma.MIN_SCALE)
        assertThat(s.radius.toDouble()).isWithin(1e-3).of(864.0 * Luma.MIN_SCALE)
        assertThat(s.metresPerPx).isWithin(1e-6).of(0.45 / (2 * 864.0 * Luma.MIN_SCALE))
        // An ordinary 1080p plate is scaled to the 20 px tracking radius.
        val normal = TrackSetup.of(plate.copy(radiusPx = 50f), frameWidth = 1920, trackRadius = 20f)
        assertThat(normal.radius.toDouble()).isWithin(1e-3).of(20.0)
        assertThat(normal.metresPerPx).isWithin(1e-6).of(0.45 / 40)
    }

    @Test
    fun `a lost plate is looked for at the offset learned while tracking, not at frame 0`() {
        val proxy = PlateProxy()
        assertThat(proxy.predict(BodySide.LEFT, 100f, 100f)).isNull()
        // Standing behind a deadlift bar: wrists 50 px above the plate.
        repeat(30) { proxy.learn(BodySide.LEFT, 100f, 50f, 100f, 100f) }
        // Gripping the bar: the wrist sits 2 px from the plate centre.
        repeat(15) { proxy.learn(BodySide.LEFT, 100f, 98f, 100f, 100f) }
        val p = proxy.predict(BodySide.LEFT, 120f, 158f)!!
        assertThat(p.first.toDouble()).isWithin(1e-3).of(120.0)
        assertThat(p.second.toDouble()).isWithin(1e-3).of(160.0)
        // A side never learned predicts nothing.
        assertThat(proxy.predict(BodySide.RIGHT, 120f, 158f)).isNull()
    }

    @Test
    fun `tracker follows a moving blob`() {
        fun frame(cy: Double): Luma {
            val w = 120
            return Luma(w, w, FloatArray(w * w) { i ->
                val x = i % w - 60.0
                val y = i / w - cy
                (30 + 200 * exp(-(x * x + y * y) / 120.0) + 20 * ((i % 7) / 7.0)).toFloat()
            })
        }
        val tracker = BarTracker(frame(40.0), 60f, 40f, 12)
        var m: BarTracker.Match? = null
        for (k in 1..20) m = tracker.track(frame(40.0 + k * 2))
        assertThat(m!!.tracked).isTrue()
        assertThat(m.y.toDouble()).isWithin(1.0).of(80.0)
    }
}
