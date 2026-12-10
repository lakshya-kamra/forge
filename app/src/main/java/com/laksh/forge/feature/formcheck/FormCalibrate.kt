package com.laksh.forge.feature.formcheck

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.laksh.forge.ui.components.ExpressiveLoading
import com.laksh.forge.ui.components.ForgeCard
import com.laksh.forge.ui.theme.LocalReduceMotion

/**
 * "Tap the centre of the plate" on the first frame. The plate's known diameter is the only
 * honest way to turn pixels into metres from one phone camera; without it Forge refuses to
 * show velocity rather than guess (evidence scoringGuidance 3).
 */
@Composable
fun PlateCalibrationStep(
    st: Stage.Calibrate,
    lift: FormLift,
    onTap: (Float, Float) -> Unit,
    onRadius: (Float) -> Unit,
    onDiameterCm: (Int) -> Unit,
    onConfirm: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val frame = st.frame
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            if (st.tap == null) "Tap the centre of the plate" else "Is the circle on the plate's rim?",
            style = MaterialTheme.typography.headlineSmallEmphasized
        )
        Text(
            if (st.tap == null) "Forge measures the bar from the plate on the end nearest the camera. " +
                "Its size turns the picture into real distances."
            else "Drag the size slider if the circle doesn't sit on the rim. Tap again to move it.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (frame == null) {
            Box(Modifier.fillMaxWidth().heightIn(min = 280.dp), contentAlignment = Alignment.Center) {
                ExpressiveLoading(message = "Reading the first frame")
            }
        } else {
            val image = remember(frame) { frame.asImageBitmap() }
            val aspect = frame.width.toFloat() / frame.height
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .aspectRatio(aspect, matchHeightConstraintsFirst = aspect < 1f)
                    .align(Alignment.CenterHorizontally)
                    .clip(MaterialTheme.shapes.extraLarge)
                    .semantics { contentDescription = "First frame of the video. Tap the plate centre." }
                    .pointerInput(frame) {
                        detectTapGestures { p ->
                            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                            onTap(p.x / size.width * frame.width, p.y / size.height * frame.height)
                        }
                    }
            ) {
                Image(image, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                PlateMarker(st, frame.width, frame.height)
                if (st.fitting) {
                    LoadingIndicator(Modifier.align(Alignment.Center).size(56.dp))
                }
            }
        }

        AnimatedVisibility(st.looksTilted) {
            Text(
                "The plate looks oval, so the phone isn't square to the bar. Move it level with the bar's end for accurate speeds.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
        }
        AnimatedVisibility(st.manualRadius && st.tap != null && !st.fitting) {
            Text(
                "Forge couldn't find the rim by itself. Set the circle's size with the slider.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (frame != null && st.tap != null && st.radiusPx != null) {
            ForgeCard {
                Text("Circle size", style = MaterialTheme.typography.labelLarge)
                Slider(
                    value = st.radiusPx,
                    onValueChange = onRadius,
                    valueRange = (minOf(frame.width, frame.height) * 0.02f)..(minOf(frame.width, frame.height) * 0.4f)
                )
            }
        }

        ForgeCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Plate diameter", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "20 kg bumpers and 20/25 kg competition plates are 45 cm. Change it for smaller plates.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                FilledTonalIconButton(
                    onClick = { onDiameterCm(st.diameterCm - 1) },
                    enabled = st.diameterCm > FormCheckViewModel.MIN_PLATE_CM,
                    shapes = IconButtonDefaults.shapes()
                ) { Icon(Icons.Outlined.Remove, "Smaller plate") }
                Text(
                    "${st.diameterCm} cm",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )
                FilledTonalIconButton(
                    onClick = { onDiameterCm(st.diameterCm + 1) },
                    enabled = st.diameterCm < FormCheckViewModel.MAX_PLATE_CM,
                    shapes = IconButtonDefaults.shapes()
                ) { Icon(Icons.Outlined.Add, "Larger plate") }
            }
        }

        st.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }

        Button(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                onConfirm()
            },
            enabled = st.tap != null && st.radiusPx != null && !st.fitting,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.fillMaxWidth().height(56.dp)
        ) {
            Icon(Icons.Outlined.TouchApp, null)
            Spacer(Modifier.width(8.dp))
            Text("Analyse ${FormCheckText.familyNoun(lift.family)}")
        }
        TextButton(onClick = onSkip, modifier = Modifier.fillMaxWidth()) {
            Text("No plate in view · pose and tempo only")
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** The fitted rim and a crosshair, drawn in frame pixels scaled to the box. */
@Composable
private fun PlateMarker(st: Stage.Calibrate, frameW: Int, frameH: Int) {
    val tap = st.tap ?: return
    val reduce = LocalReduceMotion.current
    val r by animateFloatAsState(
        targetValue = st.radiusPx ?: 0f,
        animationSpec = if (reduce) androidx.compose.animation.core.snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "plateRadius"
    )
    val ring = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxSize()) {
        val sx = size.width / frameW
        val sy = size.height / frameH
        val c = Offset(tap.first * sx, tap.second * sy)
        val cross = 10.dp.toPx()
        drawLine(Color.White, c.copy(x = c.x - cross), c.copy(x = c.x + cross), strokeWidth = 2.dp.toPx())
        drawLine(Color.White, c.copy(y = c.y - cross), c.copy(y = c.y + cross), strokeWidth = 2.dp.toPx())
        if (r > 0f) {
            drawCircle(Color.Black.copy(alpha = 0.35f), radius = r * sx, center = c, style = Stroke(5.dp.toPx()))
            drawCircle(ring, radius = r * sx, center = c, style = Stroke(2.5.dp.toPx()))
        }
    }
}
