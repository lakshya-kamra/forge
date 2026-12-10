# Form check: requests from the UI + capture + persistence area

> **Status: applied in 2.2.0 (2026-12-09).** Sections 1-6 are in the tree; kept as the record of
> the integration contract.

Owner of this file: Form check UI (`feature/formcheck/**`, `app/src/test/**/feature/formcheck/**`).
Everything in `feature/formcheck` is written against the snippets below. Files that need a
snippet before they compile:

| File | Needs |
|---|---|
| `FormRecorder.kt` | §1 `camera-video` dependency |
| `FormCheckStore.kt`, `FormCheckViewModel.kt` | §2 Room entity + DAO + DB v3 |
| `EngineBridge.kt` | §6 engine API in `domain/formcheck` (only file that touches it) |
| entry points | §3 route, §4 ExerciseDetailScreen button, §5 SessionScreen per-set action |

No new manifest entry is needed: `CAMERA` is already declared, recording has no audio (no
`RECORD_AUDIO`), Android 10+ writes to `Movies/Forge Form` through MediaStore without a storage
permission, and Android 8-9 write to a file the person creates with `ACTION_CREATE_DOCUMENT`.

## 1. Dependency: CameraX video (owner: integrator)

`gradle/libs.versions.toml`, `[libraries]` (same `camera` version.ref = 1.6.2 as the other
CameraX artifacts; verified in docs/research/form_check/tech.json `gradle_additions`):

```toml
androidx-camera-video = { group = "androidx.camera", name = "camera-video", version.ref = "camera" }
```

`app/build.gradle.kts`, next to the other CameraX lines:

```kotlin
implementation(libs.androidx.camera.video)
```

Playback uses the platform `MediaPlayer` on a `TextureView`, so **no Media3 dependency** is
requested. (The engine area requests `mediapipe-tasks-vision` 1.2.3 + the model asset itself.)

## 2. Room: `form_check` table, schema v3 (owner: integrator)

`data/db/Entities.kt`, append:

```kotlin
/**
 * One Form check result. Numbers only: the video stays in the person's gallery and Forge keeps
 * no Uri, frame or thumbnail. [metricsJson] is FormCheckJson (versioned) from feature/formcheck.
 */
@Entity(tableName = "form_check", indices = [Index("exerciseId"), Index("timestamp"), Index("setLogId")])
data class FormCheckEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val exerciseId: String,
    val setLogId: Long? = null,
    /** FormLift.id, e.g. "squat_high_bar". */
    val lift: String,
    /** Null when the quality gate failed ("not enough to score"). */
    val score: Int? = null,
    val metricsJson: String
)
```

New file `data/db/FormCheckDao.kt`:

```kotlin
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
}
```

`data/db/ForgeDatabase.kt`:

```kotlin
entities = [
    ...,
    WeeklyCheckin::class,
    // v3
    FormCheckEntry::class
],
version = 3,
exportSchema = true,
// v2 -> v3 only adds the form_check table, which Room migrates itself.
autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3)]
...
abstract fun formCheckDao(): FormCheckDao
```

Commit the generated `app/schemas/.../3.json`. No foreign key to `set_log` on purpose: deleting
a logged set must not silently delete its form history, and AutoMigration stays additive.

Backup (owner: Tools, widgets, data): if `BackupModels` exports tables by name, `form_check` is
safe to include - it holds no media.

## 3. Navigation (owner: integrator, `ForgeNavHost.kt`)

```kotlin
// in object Routes
const val FORM_CHECK = "formcheck/{exerciseKey}?setLogId={setLogId}"
/** [setLogId] links the result to a logged set; null when started from an exercise page. */
fun formCheck(exerciseKey: String, setLogId: Long? = null) =
    "formcheck/${Uri.encode(exerciseKey)}" + (setLogId?.let { "?setLogId=$it" } ?: "")

// in the NavHost
composable(
    Routes.FORM_CHECK,
    arguments = listOf(
        navArgument("exerciseKey") { type = NavType.StringType },
        navArgument("setLogId") { type = NavType.LongType; defaultValue = -1L }
    )
) { e ->
    FormCheckScreen(
        exerciseKey = Uri.decode(e.arguments?.getString("exerciseKey").orEmpty()),
        setLogId = e.arguments?.getLong("setLogId")?.takeIf { it > 0 },
        onBack = back
    )
}
```

Imports: `com.laksh.forge.feature.formcheck.FormCheckScreen`, `androidx.navigation.NavType`,
`androidx.navigation.navArgument`. Also pass the new callbacks of §4 and §5:

```kotlin
ExerciseDetailScreen(
    exerciseKey = ...,
    onBack = back,
    onCheckForm = { key -> nav.navigate(Routes.formCheck(key)) }
)
SessionScreen(
    sessionId = ...,
    onExit = back,
    onOpenExercise = openExercise,
    onCheckForm = { key, setId -> nav.navigate(Routes.formCheck(key, setId)) }
)
```

The Form check screen is full-bleed while recording/playing; keep the bottom bar hidden for
this route the same way as other pushed (non-top-level) routes.

## 4. Exercise page: "Check my form" (owner: Exercises & 3D, `feature/exercise/ExerciseDetailScreen.kt`)

Add an optional parameter so the current call keeps compiling:

```kotlin
fun ExerciseDetailScreen(
    exerciseKey: String,
    onBack: () -> Unit,
    onCheckForm: ((String) -> Unit)? = null
)
```

and, near the top of the content (below the 3D demo), a tonal button:

```kotlin
if (onCheckForm != null) {
    FilledTonalButton(
        onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
            onCheckForm(state.info?.id ?: exerciseKey)
        },
        shapes = ButtonDefaults.shapes(),
        modifier = Modifier.fillMaxWidth()
    ) {
        Icon(Icons.Outlined.Videocam, null)
        Spacer(Modifier.width(8.dp))
        Text("Check my form")
    }
}
```

Form check accepts any exercise; squat, bench and deadlift variants get the full analysis, the
rest get pose and tempo only, and the screen says so itself.

## 5. Session: per logged set "Check form" (owner: Programs, `feature/train/**`)

`SessionScreen(..., onCheckForm: ((exerciseKey: String, setLogId: Long) -> Unit)? = null)`,
threaded to the logged-set row in `SessionComponents.kt`. On a logged (non-warm-up) set row,
add a small icon button or overflow item:

```kotlin
if (onCheckForm != null) {
    IconButton(onClick = { onCheckForm(set.exerciseId ?: set.exerciseName, set.id) }) {
        Icon(Icons.Outlined.Videocam, contentDescription = "Check form for this set")
    }
}
```

Linking the set lets the result sit next to its weight/reps/RIR later; Form check never edits
the set itself.

## 6. Engine API this area consumes (owner: Form check engine, `domain/formcheck`)

`feature/formcheck/EngineBridge.kt` is the only file that imports `domain/formcheck`; if the
engine's final names differ, only that file needs adjusting. What it calls:

```kotlin
package com.laksh.forge.domain.formcheck

enum class Lift { SQUAT_HIGH_BAR, SQUAT_LOW_BAR, BENCH_PRESS, DEADLIFT_CONVENTIONAL, DEADLIFT_SUMO, OTHER }

/** First-frame plate calibration, in upright pixel coordinates of [frameWidth] x [frameHeight]. */
data class PlateCalibration(
    val centerX: Float, val centerY: Float, val radiusPx: Float,
    val frameWidth: Int, val frameHeight: Int,
    val diameterM: Double = 0.45
)

object PlateFinder {
    /** Fit the rim around a tap (radial-gradient vote). Null when no rim is found. */
    fun fitRim(frame: android.graphics.Bitmap, tapX: Float, tapY: Float): PlateFit?
}
data class PlateFit(val centerX: Float, val centerY: Float, val radiusPx: Float, val ellipseRatio: Float)

data class AnalysisProgress(val fraction: Float, val message: String)

object FormCheckEngine {
    /**
     * Decodes [video] in memory (frames downscaled and recycled), runs pose + bar tracking and
     * scoring. Must be cancellable (ensureActive between batches) and must not run on Main.
     * [plate] null -> pose + tempo only, velocity not measured.
     */
    suspend fun analyse(
        context: android.content.Context,
        video: android.net.Uri,
        lift: Lift,
        plate: PlateCalibration?,
        onProgress: (AnalysisProgress) -> Unit
    ): FormAnalysis
}

class FormAnalysis(
    val fps: Double,
    val durationMs: Long,
    val frames: List<FrameResult>,
    val reps: List<RepResult>,
    val score: FormScore,
    val velocityLossPct: Double?,
    val warnings: List<String>
)

enum class Phase { SETUP, DESCENT, BOTTOM, ASCENT, LOCKOUT }

/** Positions normalised 0..1 in the upright frame; null when not confident. */
class FrameResult(
    val tMs: Long,
    val shoulder: NPoint?, val elbow: NPoint?, val wrist: NPoint?,
    val hip: NPoint?, val knee: NPoint?, val ankle: NPoint?,
    val bar: NPoint?, val barTracked: Boolean,
    val barHeightM: Double?, val velocityMs: Double?,   // + up
    val phase: Phase?, val repIndex: Int?,
    val thighDegAboveFlat: Double?                       // + above parallel
)
data class NPoint(val x: Float, val y: Float)

class RepResult(
    val index: Int, val startMs: Long, val bottomMs: Long, val endMs: Long,
    val descentS: Double?, val ascentS: Double?,
    val meanConcentricMs: Double?, val peakConcentricMs: Double?,
    val depthDegAboveFlat: Double?, val barDriftM: Double?
)

class FormScore(val total: Int?, val notScoredReason: String?, val checks: List<FormCheckItem>)

enum class CheckResult { PASS, BORDERLINE, FAIL, NOT_MEASURED, DESCRIBE }

class FormCheckItem(
    val id: String, val title: String, val detail: String, val result: CheckResult,
    val points: Int?, val maxPoints: Int?, val heuristic: Boolean, val citations: List<String>
)
```

Notes for the engine, from how the UI uses it:

- `frames` should be one entry per analysed frame, sorted by `tMs` (real PTS, not index/fps).
  The UI binary-searches them during playback.
- The UI draws the bar trail only from `barTracked == true` frames and marks the others.
- `title`/`detail` are shown verbatim on the score sheet (e.g. "Parallel, can't call it" /
  "thigh 6° above flat · within the ±8° video error"), so put the measured value and its
  error band in `detail` as evidence.json scoringGuidance asks.

## 7. Optional coach note (no request)

`FormCoachNote.kt` calls the existing `repo.ai.structured(Task.COACH, ...)` with a JSON of the
numbers only (no frames, no Uri, no file name). It is only offered when `repo.ai.isConfigured`.
