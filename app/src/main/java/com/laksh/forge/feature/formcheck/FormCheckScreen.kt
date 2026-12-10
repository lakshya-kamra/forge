package com.laksh.forge.feature.formcheck

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.laksh.forge.ui.components.ErrorNotice
import com.laksh.forge.ui.components.ForgeCard
import com.laksh.forge.ui.components.ForgeSubScreen
import com.laksh.forge.ui.components.IconBadge
import com.laksh.forge.ui.components.SecureWindow
import com.laksh.forge.ui.components.SectionHeader
import com.laksh.forge.ui.theme.LocalReduceMotion
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Form check: film a set (or pick one from the gallery), tap the plate, and Forge analyses the
 * video on the phone - pose, bar path, bar speed, depth - then plays it back with the analysis
 * drawn on and scores what the evidence supports.
 *
 * Forge does not keep the video. A picked video is only read; a filmed one is saved to the
 * person's own gallery (Movies/Forge Form). Frames are decoded in memory and only the numbers
 * are saved. FLAG_SECURE is on throughout because the footage is of the person's body.
 *
 * [exerciseKey] is a catalog id or free-text name; [setLogId] links the result to a logged set.
 */
@Composable
fun FormCheckScreen(
    exerciseKey: String,
    setLogId: Long?,
    onBack: () -> Unit,
    vm: FormCheckViewModel = viewModel(
        key = "formcheck_${exerciseKey}_${setLogId ?: 0}",
        factory = FormCheckViewModel.factory(exerciseKey, setLogId)
    )
) {
    SecureWindow()
    val state by vm.state.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.useVideo(uri, recordedHere = false)
    }

    val stage = state.stage
    if (stage is Stage.Record) {
        FormRecorder(
            lift = state.lift,
            onRecorded = { uri -> vm.useVideo(uri, recordedHere = true) },
            onClose = vm::backToChoose
        )
        return
    }

    // Inside the flow, back steps out to the start rather than leaving the screen, so a long
    // analysis or a result isn't lost to one stray gesture.
    BackHandler(enabled = stage !is Stage.Choose) {
        if (stage is Stage.Analysing) vm.cancelAnalysis() else vm.backToChoose()
    }

    ForgeSubScreen(
        title = "Form check",
        subtitle = state.exerciseName,
        onBack = { if (stage is Stage.Choose) onBack() else if (stage is Stage.Analysing) vm.cancelAnalysis() else vm.backToChoose() }
    ) { padding ->
        // motionScheme is read here: transitionSpec runs outside composition.
        val enterSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
        val exitSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        AnimatedContent(
            targetState = stage,
            contentKey = { it::class },
            transitionSpec = { fadeIn(enterSpec) togetherWith fadeOut(exitSpec) },
            modifier = Modifier.fillMaxSize(),
            label = "formStage"
        ) { st ->
            when (st) {
                Stage.Choose, Stage.Record -> ChooseStep(
                    state = state,
                    history = history,
                    padding = padding,
                    onLift = {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        vm.chooseLift(it)
                    },
                    onFilm = {
                        haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                        vm.startRecording()
                    },
                    onPick = {
                        haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                    },
                    onDelete = vm::deletePast
                )
                is Stage.Calibrate -> PlateCalibrationStep(
                    st = st,
                    lift = state.lift,
                    onTap = vm::tapPlate,
                    onRadius = vm::setRadius,
                    onDiameterCm = vm::setDiameterCm,
                    onConfirm = vm::confirmPlate,
                    onSkip = vm::skipPlate,
                    modifier = Modifier.padding(padding)
                )
                is Stage.Analysing -> AnalysingStep(st, state.lift, onCancel = vm::cancelAnalysis, modifier = Modifier.padding(padding))
                is Stage.Result -> ResultStep(
                    st = st,
                    aiConfigured = state.aiConfigured,
                    padding = padding,
                    onCoachNote = vm::requestCoachNote,
                    onAnother = vm::backToChoose
                )
                is Stage.Failed -> Column(
                    Modifier.padding(padding).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    ErrorNotice(st.message, onRetry = st.video?.let { v -> { vm.retry(v) } })
                    OutlinedButton(onClick = vm::backToChoose, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
                        Text("Choose another video")
                    }
                }
            }
        }
    }
}

@Composable
private fun ChooseStep(
    state: FormCheckState,
    history: List<PastCheck>,
    padding: PaddingValues,
    onLift: (FormLift) -> Unit,
    onFilm: () -> Unit,
    onPick: () -> Unit,
    onDelete: (Long) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = padding.calculateTopPadding() + 4.dp,
            bottom = padding.calculateBottomPadding() + 24.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "lift", contentType = "lift") {
            Column {
                SectionHeader("Lift")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FormLift.entries.forEach { l ->
                        FilterChip(selected = state.lift == l, onClick = { onLift(l) }, label = { Text(l.label) })
                    }
                }
                if (!state.lift.scored) {
                    Text(
                        "For this lift Forge shows pose and tempo only. Bar speed, depth and the score are for squat, bench and deadlift.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp, start = 4.dp)
                    )
                }
            }
        }
        item(key = "actions", contentType = "actions") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SourceCard(Icons.Outlined.Videocam, "Film a set", "Saved to ${FormVideo.albumLabel}", onFilm, Modifier.weight(1f))
                SourceCard(Icons.Outlined.VideoLibrary, "Pick a video", "Read from your gallery", onPick, Modifier.weight(1f))
            }
        }
        item(key = "setup", contentType = "setup") {
            ForgeCard {
                Text("Set up for a good read", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                listOf(
                    "Phone on the floor 2-3 m away, side on, level with the end of the bar.",
                    "Whole body and the near plate in frame for the whole set, head included.",
                    "60 fps if your camera offers it; Forge asks for it when filming.",
                    "One lifter in view. Good light helps the pose and the plate tracker."
                ).forEach {
                    Text("· $it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item(key = "privacy", contentType = "privacy") {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.Top) {
                Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(FormCheckText.PRIVACY_LINE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (history.isNotEmpty()) {
            item(key = "historyHeader", contentType = "header") { SectionHeader("Earlier checks") }
            items(history, key = { it.id }, contentType = { "past" }) { p ->
                PastCheckRow(p, onDelete = { onDelete(p.id) }, modifier = Modifier.animateItem())
            }
        }
    }
}

@Composable
private fun SourceCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String, onClick: () -> Unit, modifier: Modifier) {
    ForgeCard(modifier = modifier, onClick = onClick, color = MaterialTheme.colorScheme.primaryContainer) {
        IconBadge(icon = icon)
        Spacer(Modifier.height(14.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
        Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f))
    }
}

private val pastFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM, HH:mm")

@Composable
private fun PastCheckRow(p: PastCheck, onDelete: () -> Unit, modifier: Modifier) {
    ForgeCard(modifier = modifier, contentPadding = PaddingValues(start = 18.dp, end = 4.dp, top = 12.dp, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                p.score?.toString() ?: "—",
                style = MaterialTheme.typography.headlineSmallEmphasized,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(52.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(p.lift.label, style = MaterialTheme.typography.titleSmall)
                val r = p.report
                val reps = r?.reps?.size
                val fastest = r?.reps?.mapNotNull { it.meanUpMs }?.maxOrNull()
                Text(
                    listOfNotNull(
                        Instant.ofEpochMilli(p.timestamp).atZone(ZoneId.systemDefault()).format(pastFormat),
                        reps?.let { "$it rep${if (it == 1) "" else "s"}" },
                        fastest?.let { "best ${FormCheckText.repVelocity(it)}" },
                        r?.velocityLossPct?.let { "${Math.round(it)}% loss" }
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, "Delete this result") }
        }
    }
}

@Composable
private fun AnalysingStep(st: Stage.Analysing, lift: FormLift, onCancel: () -> Unit, modifier: Modifier) {
    val reduce = LocalReduceMotion.current
    val progress by animateFloatAsState(
        targetValue = st.progress,
        animationSpec = if (reduce) androidx.compose.animation.core.snap() else MaterialTheme.motionScheme.slowEffectsSpec(),
        label = "analysisProgress"
    )
    Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            LoadingIndicator(Modifier.size(96.dp))
            Text(
                "Analysing your ${FormCheckText.familyNoun(lift.family)}",
                style = MaterialTheme.typography.headlineSmallEmphasized,
                textAlign = TextAlign.Center
            )
            AnimatedContent(st.message, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "analysisMessage") { m ->
                Text(m, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
            LinearWavyProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            Text("${Math.round(st.progress * 100)}%", style = MaterialTheme.typography.labelLarge)
            Text(
                "On your phone, frame by frame. Nothing is uploaded.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            OutlinedButton(onClick = onCancel, shapes = ButtonDefaults.shapes()) { Text("Cancel") }
        }
    }
}

@Composable
private fun ResultStep(
    st: Stage.Result,
    aiConfigured: Boolean,
    padding: PaddingValues,
    onCoachNote: () -> Unit,
    onAnother: () -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = padding.calculateTopPadding() + 4.dp,
            bottom = padding.calculateBottomPadding() + 24.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "player", contentType = "player") { FormResultPlayer(st.video, st.analysis) }
        item(key = "score", contentType = "score") {
            FormScoreSheet(st, aiConfigured = aiConfigured, onCoachNote = onCoachNote)
        }
        item(key = "another", contentType = "another") {
            Button(onClick = onAnother, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Text("Check another set")
            }
        }
    }
}
