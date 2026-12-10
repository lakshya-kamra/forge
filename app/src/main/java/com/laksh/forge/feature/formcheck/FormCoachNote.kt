package com.laksh.forge.feature.formcheck

import com.laksh.forge.data.ai.AiPart
import com.laksh.forge.data.ai.ForgeAi
import com.laksh.forge.data.remote.Task
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Optional short coaching note written from the measured numbers only. No frame, Uri or file
 * name is in the request - the person's video never reaches an AI provider, which is the
 * privacy promise of this screen.
 */
object FormCoachNote {

    internal const val SYSTEM = """You are a strength coach reading numbers that Forge measured on-device from a side-on phone video of one set.
Write a short, plain note (3-5 sentences) for the lifter. Rules:
- Use only the numbers given. Never invent measurements, injuries, or causes.
- Video bar velocity carries about +/-0.05 m/s error, bar position about +/-5 cm, and pose joint angles 5-15 degrees. Say "about" and respect those bands; never treat a difference smaller than the band as real.
- Depth inside the borderline band is "can't tell from video", not a pass or a fail.
- Checks marked heuristic have no validated threshold: mention them as rep-to-rep consistency only.
- Where a line says "can't tell from video" or gives no fatigue band, treat that number as unknown and don't interpret it.
- Never state a precise RIR or 1RM, never claim injury risk, and never give medical advice.
- Never recommend adding weight, reps or sets, and never encourage going closer to failure or to a max: video speed can't tell how close to failure a set was.
- If anything hurt, the advice is to stop and get it checked by a qualified professional.
- Bench bar paths that drift toward the shoulders are normal; don't correct them.
- End with at most one concrete cue to try on the next set, about technique or set-up only (for example bracing, bar path, tempo), never about load, reps or effort."""

    private val SCHEMA: JsonObject = buildJsonObject {
        put("type", "object")
        put("additionalProperties", false)
        putJsonObject("properties") {
            putJsonObject("note") { put("type", "string") }
            putJsonObject("cue") { put("type", "string") }
        }
        putJsonArray("required") { add(JsonPrimitive("note")); add(JsonPrimitive("cue")) }
    }

    data class Note(val text: String, val cue: String)

    suspend fun write(ai: ForgeAi, report: FormReport): Note {
        val obj = ai.structured(
            task = Task.COACH,
            system = SYSTEM,
            parts = listOf(AiPart.Text(numbersOnly(report).toString())),
            schemaName = "form_coach_note",
            schema = SCHEMA,
            maxTokens = 1200
        )
        val text = obj["note"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val cue = obj["cue"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (text.isBlank()) throw IllegalStateException("The coach note came back empty. Try again.")
        return Note(text, cue)
    }

    /**
     * The exact payload sent. Internal so a test can pin that no field outside the numbers
     * (and the check wording Forge itself wrote) ever leaks in.
     */
    internal fun numbersOnly(r: FormReport): JsonObject = buildJsonObject {
        put("lift", r.lift.label)
        put("fps", Math.round(r.fps * 10) / 10.0)
        put("score_out_of_100", r.score?.let { JsonPrimitive(it) } ?: JsonPrimitive("not scored: ${r.notScoredReason.orEmpty()}"))
        put("velocity_measured", r.plateDiameterM != null)
        // The same line the screen shows, verdict included ("can't tell from video", or why no
        // fatigue band applies), never the bare percentage.
        r.velocityLossPct?.let { put("velocity_loss", FormCheckText.velocityLossLine(it, r.lift.family, r.firstMeanUp(), r.bandsWithheld)) }
        put("checks", JsonArray(r.checks.map { c ->
            buildJsonObject {
                put("title", c.title)
                put("detail", c.detail)
                put("status", c.status.name.lowercase())
                put("heuristic", c.heuristic)
            }
        }))
        put("reps", buildJsonArray {
            r.reps.forEach { rep ->
                add(buildJsonObject {
                    put("rep", rep.index + 1)
                    rep.descentS?.let { put("descent_s", round2(it)) }
                    rep.ascentS?.let { put("ascent_s", round2(it)) }
                    rep.meanUpMs?.let { put("mean_up_m_s", round2(it)) }
                    rep.peakUpMs?.let { put("peak_up_m_s", round2(it)) }
                    rep.depthDegAboveFlat?.let { put("thigh_deg_above_flat", Math.round(it).toInt()) }
                    rep.barDriftCm?.let { put("bar_drift_cm", Math.round(it).toInt()) }
                    rep.hipAboveKneeCm?.let { put("hip_joint_above_knee_joint_cm", Math.round(it).toInt()) }
                    rep.torsoChangeDeg?.let { put("torso_angle_change_first_third_up_deg", Math.round(it).toInt()) }
                })
            }
        })
        if (r.warnings.isNotEmpty()) put("quality_warnings", JsonArray(r.warnings.map(::JsonPrimitive)))
    }

    private fun round2(v: Double) = Math.round(v * 100) / 100.0
}
