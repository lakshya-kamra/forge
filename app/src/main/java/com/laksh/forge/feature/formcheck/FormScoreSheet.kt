package com.laksh.forge.feature.formcheck

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.laksh.forge.ui.components.ForgeCard
import com.laksh.forge.ui.components.SectionHeader
import com.laksh.forge.ui.theme.LocalReduceMotion

/**
 * The after-the-set sheet: score ring, every check with its measured value and status, per-rep
 * velocity, quality warnings and the sources. Descriptions (velocity, tempo, velocity loss)
 * are shown but never scored, as evidence.json scoringGuidance 1 and 5 require.
 */
@Composable
fun FormScoreSheet(
    result: Stage.Result,
    aiConfigured: Boolean,
    onCoachNote: () -> Unit,
    modifier: Modifier = Modifier
) {
    val report = result.analysis.report
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ScoreHeader(report, result.saved, result.saveError)

        if (report.checks.isNotEmpty()) {
            SectionHeader("Checks")
            ForgeCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 6.dp)) {
                report.checks.forEachIndexed { i, c ->
                    CheckRow(c)
                    if (i < report.checks.lastIndex) {
                        Box(
                            Modifier
                                .padding(start = 56.dp, end = 16.dp)
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        )
                    }
                }
            }
        }

        if (report.reps.isNotEmpty()) {
            SectionHeader("Rep by rep")
            RepVelocityCard(report)
        }

        if (report.warnings.isNotEmpty()) {
            SectionHeader("Video quality")
            ForgeCard {
                report.warnings.forEach { w ->
                    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.Top) {
                        Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(w, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        if (aiConfigured) CoachNoteCard(result.coach, onCoachNote)

        SourcesCard(report)

        Text(
            FormCheckText.PRIVACY_LINE,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}

@Composable
private fun ScoreHeader(report: FormReport, saved: Boolean, saveError: String?) {
    ForgeCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ScoreRing(report.score, Modifier.size(112.dp))
            Spacer(Modifier.width(18.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        report.score != null -> FormCheckText.scoreBand(report.score)
                        else -> "Not enough to score"
                    },
                    style = MaterialTheme.typography.titleLargeEmphasized
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    report.notScoredReason?.takeIf { report.score == null }
                        ?: "${report.lift.label} · ${report.reps.size} rep${if (report.reps.size == 1) "" else "s"} · ${Math.round(report.fps)} fps",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (report.score != null && report.scoreBasis != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        report.scoreBasis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!report.lift.scored) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Pose and tempo only: bar checks exist for squat, bench and deadlift.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    when {
                        saveError != null -> "Not saved: $saveError"
                        saved -> "Saved to your history · numbers only"
                        else -> "Saving…"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (saveError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

/** Sweeps up once with the theme's slow spatial spring; a dashed-out ring when not scored. */
@Composable
private fun ScoreRing(score: Int?, modifier: Modifier) {
    val reduce = LocalReduceMotion.current
    val sweep = remember { Animatable(if (reduce) (score ?: 0) / 100f else 0f) }
    val spec = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    LaunchedEffect(score) { sweep.animateTo((score ?: 0) / 100f, spec) }
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val fill = MaterialTheme.colorScheme.primary
    Box(modifier.semantics { contentDescription = score?.let { "Form score $it out of 100" } ?: "Not scored" }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxWidth().height(112.dp)) {
            val stroke = 12.dp.toPx()
            val d = minOf(size.width, size.height) - stroke
            val tl = Offset((size.width - d) / 2, (size.height - d) / 2)
            drawArc(track, 0f, 360f, false, tl, Size(d, d), style = Stroke(stroke))
            if (score != null) drawArc(fill, -90f, 360f * sweep.value, false, tl, Size(d, d), style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(score?.toString() ?: "—", style = MaterialTheme.typography.headlineMediumEmphasized, fontWeight = FontWeight.Bold)
            Text("/ 100", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CheckRow(c: CheckLine) {
    val (icon, tint) = statusIcon(c.status)
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, FormCheckText.statusLabel(c.status), tint = tint, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(c.title, style = MaterialTheme.typography.titleSmall)
            Text(c.detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (c.heuristic) {
                Text(
                    "Heuristic · no validated threshold, compared within this set",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (c.maxPoints != null && c.points != null) {
            Spacer(Modifier.width(8.dp))
            Text("${c.points}/${c.maxPoints}", style = MaterialTheme.typography.labelLarge, color = tint)
        }
    }
}

@Composable
private fun statusIcon(s: CheckStatus): Pair<ImageVector, androidx.compose.ui.graphics.Color> = when (s) {
    CheckStatus.PASS -> Icons.Outlined.CheckCircle to MaterialTheme.colorScheme.primary
    CheckStatus.BORDERLINE -> Icons.Outlined.RadioButtonUnchecked to MaterialTheme.colorScheme.tertiary
    CheckStatus.MISS -> Icons.Outlined.RemoveCircleOutline to MaterialTheme.colorScheme.error
    CheckStatus.NOT_MEASURED -> Icons.Outlined.RadioButtonUnchecked to MaterialTheme.colorScheme.outline
    CheckStatus.DESCRIBE -> Icons.Outlined.Info to MaterialTheme.colorScheme.secondary
}

/** Mean concentric velocity per rep as bars, with the set's velocity loss and limit line. */
@Composable
private fun RepVelocityCard(report: FormReport) {
    val family = report.lift.family
    val speeds = report.reps.map { it.meanUpMs }
    val top = (speeds.filterNotNull().maxOrNull() ?: 0.0).coerceAtLeast(0.1)
    val bar = MaterialTheme.colorScheme.primary
    val slow = MaterialTheme.colorScheme.tertiary
    val mvt = FormCheckText.mvtRange(family)
    val band = MaterialTheme.colorScheme.tertiaryContainer
    val reduce = LocalReduceMotion.current
    val grow = remember { Animatable(if (reduce) 1f else 0f) }
    val spec = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    LaunchedEffect(Unit) { grow.animateTo(1f, spec) }

    ForgeCard {
        if (speeds.any { it != null }) {
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(120.dp)
                    .semantics { contentDescription = "Mean speed up per rep: " + speeds.mapIndexed { i, v -> "rep ${i + 1} ${FormCheckText.repVelocity(v)}" }.joinToString() }
            ) {
                val n = speeds.size
                val slot = size.width / n
                val w = (slot * 0.56f).coerceAtMost(40.dp.toPx())
                fun y(v: Double) = size.height - (v / top).toFloat() * size.height
                // The population 1RM-velocity range, shown as context - not a target.
                if (mvt != null && mvt.start < top) {
                    val y1 = y(minOf(mvt.endInclusive, top))
                    val y0 = y(mvt.start)
                    drawRect(band.copy(alpha = 0.6f), Offset(0f, y1), Size(size.width, y0 - y1))
                }
                val slowest = speeds.filterNotNull().minOrNull()
                speeds.forEachIndexed { i, v ->
                    if (v == null) return@forEachIndexed
                    val h = (v / top).toFloat() * size.height * grow.value
                    val x = slot * i + (slot - w) / 2
                    drawRoundRect(
                        if (v == slowest && n > 1) slow else bar,
                        Offset(x, size.height - h),
                        Size(w, h),
                        androidx.compose.ui.geometry.CornerRadius(w / 3, w / 3)
                    )
                }
            }
            Row(Modifier.fillMaxWidth()) {
                report.reps.forEach { r ->
                    Text(
                        FormCheckText.repVelocity(r.meanUpMs).removeSuffix(" m/s"),
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "Mean speed up, m/s (±${FormCheckText.VELOCITY_BAND_MS} on video)" +
                    if (mvt != null) " · shaded: where ${FormCheckText.familyNoun(family)} maxes land in studies" else "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Text(
                if (report.plateDiameterM == null) "Speeds need the plate: no plate was calibrated, so Forge shows tempo only."
                else "The bar wasn't tracked well enough to measure speed.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(10.dp))
        // Tempo is described, never graded: no study says a given descent time is "good".
        report.reps.forEach { r ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Text("Rep ${r.index + 1}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(56.dp))
                Text(
                    "${FormCheckText.seconds(r.descentS)} down · ${FormCheckText.seconds(r.ascentS)} up" +
                        (r.meanUpMs?.let { " · ${FormCheckText.repVelocity(it)}" } ?: "") +
                        (r.depthDegAboveFlat?.takeIf { family == LiftFamily.SQUAT }?.let { " · ${FormCheckText.depthDetail(it).substringBefore(" ·")}" } ?: "") +
                        // Bar drift is always shown (scoringGuidance 1), even for a single rep.
                        (r.barDriftCm?.let { " · bar ${FormCheckText.repDrift(it)} sideways" } ?: "") +
                        (r.torsoChangeDeg?.let { " · torso ${FormCheckText.repTorso(it)}" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        report.velocityLossPct?.let { loss ->
            Spacer(Modifier.height(10.dp))
            Text("Velocity loss", style = MaterialTheme.typography.titleSmall)
            Text(FormCheckText.velocityLossLine(loss, family, report.firstMeanUp(), report.bandsWithheld), style = MaterialTheme.typography.bodyMedium)
            Text(
                "Tracks fatigue across a set, but in free-weight squats it didn't reliably predict reps left (Jukic 2023). Not a reps-in-reserve estimate, and not part of the score.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (report.checks.any { it.id == "effort" }) {
            Spacer(Modifier.height(6.dp))
            Text(
                "The limit estimate above uses a population range, not your number: 1RM speed varies a lot between people and day to day. Forge never reads an exact max or RIR from one video.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun CoachNoteCard(coach: CoachState, onRequest: () -> Unit) {
    ForgeCard {
        AnimatedContent(coach, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "coach") { c ->
            Column {
                when (c) {
                    CoachState.Idle -> {
                        FilledTonalButton(onClick = onRequest, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Outlined.AutoAwesome, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Coach note from these numbers")
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Sends only the numbers above to your AI provider - never the video or any frame.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    CoachState.Loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                        LoadingIndicator(Modifier.size(36.dp))
                        Spacer(Modifier.width(12.dp))
                        Text("Writing a note from the numbers…", style = MaterialTheme.typography.bodyMedium)
                    }
                    is CoachState.Ready -> {
                        Text("Coach note", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(4.dp))
                        Text(c.note.text, style = MaterialTheme.typography.bodyMedium)
                        if (c.note.cue.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Next set: ${c.note.cue}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(MaterialTheme.shapes.medium)
                                    .background(MaterialTheme.colorScheme.secondaryContainer)
                                    .padding(10.dp)
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Written by AI from Forge's measurements; it carries the same error bands.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    is CoachState.Error -> {
                        Text(c.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.height(8.dp))
                        FilledTonalButton(onClick = onRequest, shapes = ButtonDefaults.shapes()) { Text("Try again") }
                    }
                }
            }
        }
    }
}

/** Every citation the checks used, plus the ones behind the velocity lines shown above. */
@Composable
private fun SourcesCard(report: FormReport) {
    var open by remember { mutableStateOf(false) }
    val sources = remember(report) {
        buildList {
            report.checks.flatMap { it.citations }.forEach { add(it) }
            if (report.reps.any { it.meanUpMs != null }) {
                FormCheckText.mvtCitation(report.lift.family)?.let { add(it) }
                add("Renner 2024 (phone video vs Vicon), doi:10.1371/journal.pone.0313919")
            }
            if (report.velocityLossPct != null) {
                add("Weakley 2021, doi:10.1519/SSC.0000000000000560")
                add("Jukic 2023, doi:10.1007/s00421-023-05155-x")
            }
        }.distinct()
    }
    if (sources.isEmpty()) return
    ForgeCard(onClick = { open = !open }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Sources (${sources.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(if (open) "Hide" else "Show", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        if (open) {
            Spacer(Modifier.height(8.dp))
            sources.forEach { s ->
                Row(Modifier.padding(vertical = 3.dp)) {
                    Box(Modifier.padding(top = 7.dp).size(5.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurfaceVariant))
                    Spacer(Modifier.width(10.dp))
                    Text(s, style = MaterialTheme.typography.bodySmall)
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "No check here predicts injury; none of these studies link these measures to injury.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
