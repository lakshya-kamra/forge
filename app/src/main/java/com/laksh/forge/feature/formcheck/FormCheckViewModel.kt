package com.laksh.forge.feature.formcheck

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.laksh.forge.ForgeApp
import com.laksh.forge.data.ForgeRepository
import com.laksh.forge.data.db.ForgeDatabase
import com.laksh.forge.domain.exercise.ExerciseCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The steps of one form check, in order. Each carries only what its screen draws. */
sealed interface Stage {
    data object Choose : Stage
    data object Record : Stage

    @Immutable
    data class Calibrate(
        val video: VideoRef,
        /** Upright, downscaled first frame, held only while this step is on screen. */
        val frame: Bitmap?,
        val tap: Pair<Float, Float>? = null,
        val radiusPx: Float? = null,
        val fitting: Boolean = false,
        /** The rim fit failed: the person sets the size with the slider instead. */
        val manualRadius: Boolean = false,
        val looksTilted: Boolean = false,
        val diameterCm: Int = DEFAULT_PLATE_CM,
        val error: String? = null
    ) : Stage

    @Immutable
    data class Analysing(val video: VideoRef, val progress: Float, val message: String) : Stage

    @Immutable
    data class Result(
        val video: VideoRef,
        val analysis: FormAnalysisUi,
        val saved: Boolean = false,
        val saveError: String? = null,
        val coach: CoachState = CoachState.Idle
    ) : Stage

    @Immutable
    data class Failed(val message: String, val video: VideoRef?) : Stage

    companion object {
        /** 20 kg bumpers and 20/25 kg powerlifting plates are 450 mm (IWF; tech.md section 3). */
        const val DEFAULT_PLATE_CM = 45
    }
}

sealed interface CoachState {
    data object Idle : CoachState
    data object Loading : CoachState
    data class Ready(val note: FormCoachNote.Note) : CoachState
    data class Error(val message: String) : CoachState
}

@Immutable
data class FormCheckState(
    val exerciseKey: String,
    val exerciseName: String,
    val lift: FormLift,
    val stage: Stage = Stage.Choose,
    val aiConfigured: Boolean = false
)

class FormCheckViewModel(
    private val app: Application,
    private val repo: ForgeRepository,
    private val exerciseKey: String,
    private val setLogId: Long?
) : ViewModel() {

    private val store = FormCheckStore(ForgeDatabase.get(app).formCheckDao())

    private val _state = MutableStateFlow(
        FormCheckState(
            exerciseKey = exerciseKey,
            exerciseName = ExerciseCatalog.get(exerciseKey)?.name ?: ExerciseCatalog.resolve(exerciseKey)?.name ?: exerciseKey,
            lift = FormLift.guess(ExerciseCatalog.get(exerciseKey)?.name ?: exerciseKey),
            aiConfigured = repo.ai.isConfigured
        )
    )
    val state: StateFlow<FormCheckState> = _state.asStateFlow()

    /** Past checks for this exercise, newest first. Errors show as an empty history. */
    val history: StateFlow<List<PastCheck>> = store.history(storeKey())
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var analysisJob: Job? = null
    private var calibrationJob: Job? = null

    private fun storeKey() = ExerciseCatalog.get(exerciseKey)?.id ?: ExerciseCatalog.keyFor(exerciseKey)

    fun chooseLift(lift: FormLift) = _state.update { it.copy(lift = lift) }

    fun startRecording() = _state.update { it.copy(stage = Stage.Record) }

    fun backToChoose() {
        releaseCalibration()
        analysisJob?.cancel()
        _state.update { it.copy(stage = Stage.Choose) }
    }

    /** A gallery pick or a fresh in-app recording; both go through the same path from here. */
    fun useVideo(uri: Uri, recordedHere: Boolean) {
        calibrationJob?.cancel()
        calibrationJob = viewModelScope.launch {
            try {
                val video = FormVideo.probe(app, uri, recordedHere)
                if (_state.value.lift.scored) {
                    _state.update { it.copy(stage = Stage.Calibrate(video, frame = null)) }
                    val frame = FormVideo.firstFrame(app, video)
                    val current = _state.value.stage
                    if (current is Stage.Calibrate && current.video == video) {
                        _state.update { it.copy(stage = current.copy(frame = frame)) }
                    } else {
                        frame.recycle()
                    }
                } else {
                    // Pose + tempo only: there's no bar to measure, so skip the plate step.
                    analyse(video, plate = null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(stage = Stage.Failed(e.message ?: "That video couldn't be opened.", null)) }
            }
        }
    }

    /** Tap in first-frame pixels. The rim fit runs off the main thread. */
    fun tapPlate(x: Float, y: Float) {
        val st = _state.value.stage as? Stage.Calibrate ?: return
        val frame = st.frame ?: return
        _state.update { it.copy(stage = st.copy(tap = x to y, fitting = true, error = null)) }
        calibrationJob?.cancel()
        calibrationJob = viewModelScope.launch {
            val guess = runCatching { EngineBridge.fitRim(frame, x, y) }.getOrNull()
            val now = _state.value.stage as? Stage.Calibrate ?: return@launch
            _state.update {
                it.copy(
                    stage = if (guess != null) {
                        now.copy(tap = guess.centerX to guess.centerY, radiusPx = guess.radiusPx, fitting = false, manualRadius = false, looksTilted = guess.looksTilted)
                    } else {
                        // Start the manual circle at a plausible size: a plate 2-3 m away
                        // fills roughly a tenth of the frame height.
                        now.copy(radiusPx = now.radiusPx ?: (frame.height * 0.06f), fitting = false, manualRadius = true, looksTilted = false)
                    }
                )
            }
        }
    }

    fun setRadius(px: Float) = updateCalibrate { it.copy(radiusPx = px, manualRadius = true) }

    fun setDiameterCm(cm: Int) = updateCalibrate { it.copy(diameterCm = cm.coerceIn(MIN_PLATE_CM, MAX_PLATE_CM)) }

    fun confirmPlate() {
        val st = _state.value.stage as? Stage.Calibrate ?: return
        val frame = st.frame ?: return
        val tap = st.tap ?: return
        val r = st.radiusPx ?: return
        analyse(st.video, EngineBridge.Plate(tap.first, tap.second, r, frame.width, frame.height, st.diameterCm / 100.0))
    }

    /** No plate in view: run pose + tempo only. Velocity is then refused, not guessed. */
    fun skipPlate() {
        val st = _state.value.stage as? Stage.Calibrate ?: return
        analyse(st.video, plate = null)
    }

    private fun analyse(video: VideoRef, plate: EngineBridge.Plate?) {
        releaseCalibration()
        analysisJob?.cancel()
        _state.update { it.copy(stage = Stage.Analysing(video, 0f, "Opening the video")) }
        val lift = _state.value.lift
        analysisJob = viewModelScope.launch {
            try {
                // What the person logged for the linked set: "near your limit" defers to it.
                val logged = setLogId?.let { id ->
                    try {
                        store.loggedEffort(id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
                val result = EngineBridge.analyse(app, video, lift, plate, logged) { p, msg ->
                    // Called from the engine's worker; StateFlow updates are thread-safe and
                    // the screen only reads the latest value.
                    _state.update { s ->
                        val cur = s.stage
                        if (cur is Stage.Analysing && cur.video == video) s.copy(stage = cur.copy(progress = p, message = msg)) else s
                    }
                }
                _state.update { it.copy(stage = Stage.Result(video, result)) }
                save(result.report)
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                _state.update { it.copy(stage = Stage.Failed("This video is too large to analyse on this phone. Try a shorter clip, filmed at 1080p.", video)) }
            } catch (e: Exception) {
                _state.update { it.copy(stage = Stage.Failed(e.message ?: "The analysis failed.", video)) }
            }
        }
    }

    fun cancelAnalysis() {
        analysisJob?.cancel()
        analysisJob = null
        _state.update { it.copy(stage = Stage.Choose) }
    }

    /** Re-run with the same video (after an error): back to the plate step for scored lifts. */
    fun retry(video: VideoRef) = useVideo(video.uri, video.recordedHere)

    private fun save(report: FormReport) {
        viewModelScope.launch {
            try {
                store.save(storeKey(), setLogId, report)
                updateResult { it.copy(saved = true, saveError = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateResult { it.copy(saveError = e.message ?: "The result couldn't be saved.") }
            }
        }
    }

    fun deletePast(id: Long) = viewModelScope.launch { runCatching { store.delete(id) } }

    fun requestCoachNote() {
        val st = _state.value.stage as? Stage.Result ?: return
        if (st.coach is CoachState.Loading) return
        updateResult { it.copy(coach = CoachState.Loading) }
        viewModelScope.launch {
            val next = try {
                CoachState.Ready(FormCoachNote.write(repo.ai, st.analysis.report))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CoachState.Error(e.message ?: "The coach note couldn't be written.")
            }
            updateResult { it.copy(coach = next) }
        }
    }

    private inline fun updateCalibrate(crossinline f: (Stage.Calibrate) -> Stage.Calibrate) =
        _state.update { s -> (s.stage as? Stage.Calibrate)?.let { s.copy(stage = f(it)) } ?: s }

    private inline fun updateResult(crossinline f: (Stage.Result) -> Stage.Result) =
        _state.update { s -> (s.stage as? Stage.Result)?.let { s.copy(stage = f(it)) } ?: s }

    /**
     * The calibration frame is dropped, not recycled: the outgoing calibration screen may still
     * be drawing it during the stage transition, and recycling under it would crash. At ~1280 px
     * it is a few MB that the GC reclaims as soon as the transition ends. (The engine's
     * per-frame decode bitmaps are the ones recycled eagerly.)
     */
    private fun releaseCalibration() {
        calibrationJob?.cancel()
        val st = _state.value.stage as? Stage.Calibrate ?: return
        _state.update { it.copy(stage = st.copy(frame = null)) }
    }

    override fun onCleared() {
        analysisJob?.cancel()
    }

    companion object {
        const val MIN_PLATE_CM = 20
        const val MAX_PLATE_CM = 50

        fun factory(exerciseKey: String, setLogId: Long?): ViewModelProvider.Factory = viewModelFactory {
            initializer { FormCheckViewModel(ForgeApp.instance, ForgeApp.instance.repository, exerciseKey, setLogId) }
        }
    }
}
