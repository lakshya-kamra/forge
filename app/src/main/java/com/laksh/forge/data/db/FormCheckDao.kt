package com.laksh.forge.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface FormCheckDao {
    @Insert
    suspend fun insert(entry: FormCheckEntry): Long

    @Query("SELECT * FROM form_check WHERE exerciseId = :exerciseId ORDER BY timestamp DESC LIMIT 50")
    fun observeForExercise(exerciseId: String): Flow<List<FormCheckEntry>>

    @Query("SELECT * FROM form_check WHERE setLogId = :setLogId ORDER BY timestamp DESC")
    fun observeForSet(setLogId: Long): Flow<List<FormCheckEntry>>

    @Query("DELETE FROM form_check WHERE id = :id")
    suspend fun delete(id: Long)

    /** The logged set a check was opened from, for the RIR/RPE the person reported. */
    @Query("SELECT * FROM set_log WHERE id = :id")
    suspend fun setLog(id: Long): SetLog?
}
