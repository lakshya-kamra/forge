package com.laksh.forge.feature.formcheck

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class FormCheckJsonTest {

    private val report = FormReport(
        lift = FormLift.SQUAT_HIGH_BAR,
        fps = 59.94,
        durationMs = 14_200,
        score = 82,
        notScoredReason = null,
        checks = listOf(
            CheckLine("depth", "Depth", "thigh 7° above flat · too close to call on video", CheckStatus.BORDERLINE, 15, 30, citations = listOf("Rojas-Jaramillo 2024")),
            CheckLine("bar_path", "Bar path", "drift similar rep to rep", CheckStatus.PASS, 15, 15, heuristic = true)
        ),
        reps = listOf(
            RepLine(0, 1000, 2600, 3900, 1.6, 1.3, 0.41, 0.70, 7.0, 3.0),
            RepLine(1, 4400, 6000, 7800, 1.6, 1.8, 0.31, 0.55, 5.0, 4.0)
        ),
        velocityLossPct = 24.4,
        warnings = listOf("Plate partly hidden in rep 2"),
        plateDiameterM = 0.45
    )

    @Test
    fun `saved metrics round-trip`() {
        val raw = FormCheckJson.encode(report)
        assertThat(FormCheckJson.decode(raw)).isEqualTo(report)
    }

    @Test
    fun `saved metrics hold numbers only, never a video reference`() {
        val raw = FormCheckJson.encode(report).lowercase()
        // "uri" as a key, not a substring: "heuristic" contains it.
        listOf("content://", "file://", "\"uri\"", "videouri", ".mp4", "bitmap").forEach { assertThat(raw).doesNotContain(it) }
    }

    @Test
    fun `rows the app can't read decode to null instead of crashing`() {
        assertThat(FormCheckJson.decode("not json")).isNull()
        assertThat(FormCheckJson.decode("{\"v\":9}")).isNull()
    }

    @Test
    fun `newer rows with extra fields still decode`() {
        val raw = FormCheckJson.encode(report).replaceFirst("{", "{\"futureField\":1,")
        assertThat(FormCheckJson.decode(raw)?.score).isEqualTo(82)
    }

    @Test
    fun `coach payload is the numbers, rounded, with nothing else`() {
        val payload = FormCoachNote.numbersOnly(report)
        assertThat(payload.keys).containsExactly("lift", "fps", "score_out_of_100", "velocity_measured", "velocity_loss", "checks", "reps", "quality_warnings")
        assertThat(payload["reps"]!!.jsonArray).hasSize(2)
        assertThat(payload["reps"]!!.jsonArray[0].jsonObject["mean_up_m_s"].toString()).isEqualTo("0.41")
        assertThat(payload.toString().lowercase()).doesNotContain("content://")
    }

    @Test
    fun `coach gets the velocity-loss verdict the screen shows, not a bare number`() {
        // 12 % loss on a 0.50 m/s first rep is inside the ±20 % video error.
        val inside = report.copy(velocityLossPct = 12.0, reps = listOf(report.reps[0].copy(meanUpMs = 0.50), report.reps[1]))
        val line = FormCoachNote.numbersOnly(inside)["velocity_loss"]!!.jsonPrimitive.content
        assertThat(line).contains("can't tell from video")
        assertThat(FormCoachNote.numbersOnly(inside).keys).doesNotContain("velocity_loss_pct")
        // A withheld band travels with it too.
        val withheld = report.copy(bandsWithheld = "no fatigue band: you logged this set at your limit, and a missed rep isn't measured")
        assertThat(FormCoachNote.numbersOnly(withheld)["velocity_loss"]!!.jsonPrimitive.content).contains("logged this set at your limit")
    }

    @Test
    fun `coach prompt forbids pushing load, reps or failure`() {
        assertThat(FormCoachNote.SYSTEM).contains("Never recommend adding weight, reps or sets")
        assertThat(FormCoachNote.SYSTEM).contains("never encourage going closer to failure")
        assertThat(FormCoachNote.SYSTEM).contains("stop and get it checked")
        assertThat(FormCoachNote.SYSTEM).contains("never about load, reps or effort")
    }
}
