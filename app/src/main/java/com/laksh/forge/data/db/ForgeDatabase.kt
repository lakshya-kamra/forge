package com.laksh.forge.data.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        FoodEntry::class,
        WeightEntry::class,
        Program::class,
        ProgramDay::class,
        ProgramExercise::class,
        WorkoutSession::class,
        SetLog::class,
        ChatMessage::class,
        HealthDaily::class,
        CachedFood::class,
        // v2
        BodyMeasurement::class,
        ProgressPhoto::class,
        PhasePlan::class,
        TrainingMax::class,
        WeeklyCheckin::class,
        // v3
        FormCheckEntry::class
    ],
    version = 3,
    exportSchema = true,
    // v1 -> v2 only adds tables and nullable/defaulted columns, which Room migrates itself.
    // Never add fallbackToDestructiveMigration: it would silently wipe a user's logs.
    // v2 -> v3 only adds the form_check table.
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3)]
)
abstract class ForgeDatabase : RoomDatabase() {
    abstract fun foodDao(): FoodDao
    abstract fun weightDao(): WeightDao
    abstract fun programDao(): ProgramDao
    abstract fun workoutDao(): WorkoutDao
    abstract fun chatDao(): ChatDao
    abstract fun healthDao(): HealthDao
    abstract fun foodCacheDao(): FoodCacheDao

    // v2 - one DAO per feature area so each feature owns its own queries.
    abstract fun bodyDao(): BodyDao
    abstract fun planDao(): PlanDao
    abstract fun trainingDao(): TrainingDao
    abstract fun wearableDao(): WearableDao
    abstract fun insightsDao(): InsightsDao
    abstract fun exerciseDao(): ExerciseDao
    abstract fun backupDao(): BackupDao

    // v3
    abstract fun formCheckDao(): FormCheckDao

    companion object {
        @Volatile private var instance: ForgeDatabase? = null

        fun get(context: Context): ForgeDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    ForgeDatabase::class.java,
                    "forge.db"
                ).build().also { instance = it }
            }
    }
}
