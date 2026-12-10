package com.laksh.forge.domain.formcheck

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end over the pure pipeline (tracker -> kinematics -> assembly) on a rendered clip:
 * three IDENTICAL squat reps, so every rep must measure the same and velocity loss must be ~0.
 * Mirrors the emulator smoke clip: 1080x1920 at 30 fps, 45 cm plate of radius 120 px,
 * 0.5 s top, 1.2 s descent of 0.60 m, 0.2 s pause, 0.8 s ascent (cosine ease).
 */
class SyntheticClipTest {

    private val videoW = 1080
    private val videoH = 1920
    private val plateR = 120.0
    private val topY = 620.0
    private val travelPx = 320.0 // 0.60 m at 0.45 m / 240 px
    private val cx = 560.0
    private val phases = listOf("top" to 0.5, "down" to 1.2, "hold" to 0.2, "up" to 0.8)
    private val repLen = phases.sumOf { it.second }

    private fun barY(t: Double): Double {
        if (t >= repLen * 3) return topY
        var r = t % repLen
        for ((name, d) in phases) {
            if (r < d) {
                val ease = (1 - cos(PI * r / d)) / 2
                return when (name) {
                    "top" -> topY
                    "down" -> topY + travelPx * ease
                    "hold" -> topY + travelPx
                    else -> topY + travelPx * (1 - ease)
                }
            }
            r -= d
        }
        return topY
    }

    /** Video-space brightness of the scene with the plate centred at (cx, py). */
    private fun scene(x: Double, y: Double, py: Double): Float {
        val dx = x - cx
        val dy = y - py
        val rr = hypot(dx, dy)
        if (rr <= plateR) {
            val ang = atan2(dy, dx)
            return when {
                rr > plateR - 14 -> 210f
                rr > plateR * 0.55 && rr < plateR * 0.62 -> 120f
                rr < 22 -> 180f
                rr > plateR * 0.66 && rr < plateR * 0.82 && cos(3 * ang) > 0.85 -> 240f
                rr > 30 && rr < 60 && abs(ang - 0.7) < 0.35 -> 160f
                else -> 35f
            }
        }
        if (x in 180.0..220.0) return 150f
        if (y >= 1650) return 80f
        return (60 + 40 * y / videoH).toFloat()
    }

    /** What Luma.fromLarge hands the tracker: the frame box-filtered down to [scale]. */
    private fun render(scale: Float, py: Double): Luma {
        val w = (videoW * scale).toInt()
        val h = (videoH * scale).toInt()
        val px = FloatArray(w * h)
        val ss = 4
        val step = 1.0 / scale / ss
        for (j in 0 until h) for (i in 0 until w) {
            var acc = 0f
            for (a in 0 until ss) for (b in 0 until ss) {
                acc += scene(i / scale + (b + 0.5) * step, j / scale + (a + 0.5) * step, py)
            }
            px[j * w + i] = acc / (ss * ss)
        }
        return Luma(w, h, px)
    }

    @Test
    fun `identical reps measure identically through tracker and assembly`() {
        val fps = 30.0
        val n = (fps * (repLen * 3 + 0.8)).toInt()
        val times = (0 until n).map { (it * 1_000_000L / 30) / 1000 }
        // Calibrate the way the app does: a tap near the centre, then the rim fit at <= 640 px.
        val calScale = 640f / videoH
        val fit = PlateFinder.fitRim(render(calScale, barY(0.0)), (cx * calScale).toFloat() + 3f, (topY * calScale).toFloat() - 2f)!!
        val plate = PlateCalibration(fit.centerX / calScale, fit.centerY / calScale, fit.radiusPx / calScale, videoW, videoH)
        val setup = TrackSetup.of(plate, videoW, 20f)
        val first = render(setup.scale, barY(0.0))
        val tracker = BarTracker(first, setup.cx, setup.cy, (setup.radius * 0.9f).toInt().coerceAtLeast(4))
        val obs = ArrayList<BarObservation>()
        obs += BarObservation(setup.cx, setup.cy, true)
        val truthErrPx = ArrayList<Double>()
        for (k in 1 until n) {
            val py = barY(k / fps)
            val m = tracker.track(render(setup.scale, py))
            obs += BarObservation(m.x, m.y, m.tracked)
            truthErrPx += abs(m.y / setup.scale - py)
        }
        val a = FormAssembly.assemble(
            Lift.SQUAT_HIGH_BAR, fps, times.last(), times,
            BarTrack(obs, first.width, first.height, setup.metresPerPx), null, 9.0 / 16.0, emptyList()
        )
        val report = buildString {
            appendLine("fit r=${plate.radiusPx} c=(${plate.centerX}, ${plate.centerY})")
            appendLine("scale=${setup.scale} r=${setup.radius} mPerPx=${setup.metresPerPx} tracked=${obs.count { it.tracked }}/${obs.size} maxErrVideoPx=${truthErrPx.max()}")
            a.reps.forEach { appendLine("rep ${it.index}: start=${it.startMs} bottom=${it.bottomMs} end=${it.endMs} down=${it.descentS} up=${it.ascentS} mcv=${it.meanConcentricMs} peak=${it.peakConcentricMs}") }
            appendLine("velocityLoss=${a.velocityLossPct}")
        }
        println(report)
        assertEquals(report, 3, a.reps.size)
        // Regression: integer-truncated template crops let the learned template drift ~14 cm
        // off the plate on this clip while still scoring as a confident match.
        assertTrue(report, truthErrPx.max() < 3.0)
        a.reps.forEach { assertEquals(report, 1.18, it.peakConcentricMs!!, 0.1) }
        val mcv = a.reps.map { it.meanConcentricMs!! }
        assertTrue(report, mcv.max() - mcv.min() < 0.05)
        assertTrue(report, abs(a.velocityLossPct ?: 99.0) < 3.0)
        // True mean speed over the whole 0.8 s rise is 0.75 m/s; the rise is timed from where
        // the bar visibly moves, which trims the slow cosine ends a little.
        a.reps.forEach { assertEquals(report, 0.78, it.meanConcentricMs!!, 0.05) }
        a.reps.forEach {
            assertEquals(report, 1.2, it.descentS!!, 0.2)
            assertEquals(report, 0.8, it.ascentS!!, 0.15)
        }
    }

    @Test
    fun `the rim fit finds the plate outline, not the brighter inner rim edge`() {
        // The bright rim band's inner edge (35 -> 210) is a stronger edge than the outline
        // (210 -> background); the old strongest-edge vote fitted it at ~88 % of the radius,
        // which read every distance and speed ~15 % high.
        val scale = 640f / videoH
        val img = render(scale, topY)
        val trueR = plateR * scale
        for ((ox, oy) in listOf(0.0 to 0.0, 0.12 to 0.0, -0.08 to 0.1, 0.0 to -0.15)) {
            val tapX = ((cx + ox * plateR) * scale).toFloat()
            val tapY = ((topY + oy * plateR) * scale).toFloat()
            val fit = PlateFinder.fitRim(img, tapX, tapY)!!
            val msg = "tap offset ($ox, $oy) R: fit r=${fit.radiusPx} c=(${fit.centerX}, ${fit.centerY}) true r=$trueR"
            assertEquals(msg, trueR, fit.radiusPx.toDouble(), 0.03 * trueR)
            assertEquals(msg, cx * scale, fit.centerX.toDouble(), 1.5)
            assertEquals(msg, topY * scale, fit.centerY.toDouble(), 1.5)
        }
    }
}
