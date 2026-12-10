package com.laksh.forge.feature.formcheck

import com.laksh.forge.data.db.FormCheckDao
import com.laksh.forge.data.db.FormCheckEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Saves what a form check measured - numbers only. The video, its Uri and every frame stay
 * out of the database on purpose: the person's gallery is the only place the footage lives.
 *
 * [FormCheckEntry] / [FormCheckDao] are requested in docs/contracts/requests/form-check-ui.md
 * (table form_check, schema v3).
 */
class FormCheckStore(private val dao: FormCheckDao) {

    suspend fun save(exerciseId: String, setLogId: Long?, report: FormReport, now: Long = System.currentTimeMillis()): Long =
        dao.insert(
            FormCheckEntry(
                timestamp = now,
                exerciseId = exerciseId,
                setLogId = setLogId,
                lift = report.lift.id,
                score = report.score,
                metricsJson = FormCheckJson.encode(report)
            )
        )

    fun history(exerciseId: String): Flow<List<PastCheck>> = dao.observeForExercise(exerciseId).map { rows ->
        rows.map { PastCheck(it.id, it.timestamp, FormLift.fromId(it.lift) ?: FormLift.OTHER, it.score, FormCheckJson.decode(it.metricsJson)) }
    }

    suspend fun delete(id: Long) = dao.delete(id)

    /** RIR / RPE logged for the linked set; null when neither was logged or the set is gone. */
    suspend fun loggedEffort(setLogId: Long): LoggedEffort? =
        dao.setLog(setLogId)?.takeIf { it.rir != null || it.rpe != null }?.let { LoggedEffort(it.rir, it.rpe) }
}

/** A saved check as the history list shows it. [report] is null if the JSON is from a newer app. */
data class PastCheck(val id: Long, val timestamp: Long, val lift: FormLift, val score: Int?, val report: FormReport?)

/**
 * Versioned wrapper so a later engine can change what it saves without breaking old rows:
 * unknown keys are ignored and a row that can't be read just shows its score.
 */
@Serializable
internal data class SavedFormCheck(val v: Int = 1, val report: FormReport)

object FormCheckJson {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    fun encode(report: FormReport): String = json.encodeToString(SavedFormCheck.serializer(), SavedFormCheck(report = report))

    fun decode(raw: String): FormReport? = runCatching { json.decodeFromString(SavedFormCheck.serializer(), raw).report }.getOrNull()
}
