package com.xodog.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Tactile studio rotary knob mimicking the physical DIM and CCT knobs on the Godox FH50Bi.
 * Supports both circular rotation around the dial and vertical drag, plus crisp -/+ step buttons.
 */
@Composable
fun RotaryKnob(
    label: String,
    valueText: String,
    value: Int,
    minValue: Int,
    maxValue: Int,
    step: Int,
    accentColor: Color,
    enabled: Boolean,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    knobSize: Dp = 148.dp,
) {
    val currentValue by rememberUpdatedState(value)
    val currentOnChange by rememberUpdatedState(onValueChange)
    val range = (maxValue - minValue).coerceAtLeast(1)
    val fraction = ((value - minValue).toFloat() / range.toFloat()).coerceIn(0f, 1f)

    // Sweep 270 degrees: from 135° (bottom-left) clockwise to 405° (bottom-right)
    val startAngleDeg = 135f
    val sweepTotalDeg = 270f

    var dragAccum by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = Color(0xFF9AA4B2),
            letterSpacing = 1.6.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(8.dp))

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(knobSize)
                .pointerInput(enabled, minValue, maxValue, step) {
                    if (!enabled) return@pointerInput
                    detectDragGestures(
                        onDragStart = { offset ->
                            dragAccum = 0f
                            val cx = size.width / 2f
                            val cy = size.height / 2f
                            val angle = ((atan2(offset.y - cy, offset.x - cx) * 180.0 / PI) + 360.0) % 360.0
                            val normalized = ((angle - startAngleDeg + 360.0) % 360.0)
                            if (normalized <= sweepTotalDeg) {
                                val f = (normalized / sweepTotalDeg).toFloat().coerceIn(0f, 1f)
                                val raw = minValue + (f * range)
                                val snapped = ((raw / step).roundToInt() * step).coerceIn(minValue, maxValue)
                                if (snapped != currentValue) currentOnChange(snapped)
                            }
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val cx = size.width / 2f
                            val cy = size.height / 2f
                            val pos = change.position
                            val distFromCenter = kotlin.math.hypot(pos.x - cx, pos.y - cy)

                            // If dragging near the outer ring, track angle directly; otherwise vertical drag
                            if (distFromCenter > size.width * 0.22f) {
                                val angle = ((atan2(pos.y - cy, pos.x - cx) * 180.0 / PI) + 360.0) % 360.0
                                val rel = ((angle - startAngleDeg + 360.0) % 360.0)
                                val clamped = when {
                                    rel <= sweepTotalDeg -> rel
                                    rel > sweepTotalDeg + 45.0 -> 0.0
                                    else -> sweepTotalDeg.toDouble()
                                }
                                val f = (clamped / sweepTotalDeg).toFloat().coerceIn(0f, 1f)
                                val raw = minValue + (f * range)
                                val snapped = ((raw / step).roundToInt() * step).coerceIn(minValue, maxValue)
                                if (snapped != currentValue) currentOnChange(snapped)
                            } else {
                                dragAccum -= dragAmount.y
                                val pixelsPerStep = 14f
                                val steps = (dragAccum / pixelsPerStep).toInt()
                                if (steps != 0) {
                                    dragAccum -= steps * pixelsPerStep
                                    val next = (currentValue + steps * step).coerceIn(minValue, maxValue)
                                    if (next != currentValue) currentOnChange(next)
                                }
                            }
                        },
                    )
                },
        ) {
            Canvas(modifier = Modifier.size(knobSize)) {
                val strokeWidth = 10.dp.toPx()
                val arcInset = strokeWidth / 2f + 4.dp.toPx()
                val arcSize = Size(size.width - arcInset * 2, size.height - arcInset * 2)
                val topLeft = Offset(arcInset, arcInset)

                // Track arc
                drawArc(
                    color = Color(0xFF252B36),
                    startAngle = startAngleDeg,
                    sweepAngle = sweepTotalDeg,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
                )

                // Active value arc
                drawArc(
                    color = if (enabled) accentColor else accentColor.copy(alpha = 0.35f),
                    startAngle = startAngleDeg,
                    sweepAngle = sweepTotalDeg * fraction,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
                )

                // Metallic knob body
                val center = Offset(size.width / 2f, size.height / 2f)
                val bodyRadius = size.minDimension * 0.34f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFF2E3542), Color(0xFF191D25)),
                        center = Offset(center.x - bodyRadius * 0.25f, center.y - bodyRadius * 0.25f),
                        radius = bodyRadius * 1.4f,
                    ),
                    radius = bodyRadius,
                    center = center,
                )
                drawCircle(
                    color = Color(0xFF3A4354),
                    radius = bodyRadius,
                    center = center,
                    style = Stroke(width = 1.5.dp.toPx()),
                )

                // Indicator notch on knob face
                val angleRad = Math.toRadians((startAngleDeg + sweepTotalDeg * fraction).toDouble())
                val notchStart = Offset(
                    x = center.x + (bodyRadius * 0.45f * cos(angleRad)).toFloat(),
                    y = center.y + (bodyRadius * 0.45f * sin(angleRad)).toFloat(),
                )
                val notchEnd = Offset(
                    x = center.x + (bodyRadius * 0.84f * cos(angleRad)).toFloat(),
                    y = center.y + (bodyRadius * 0.84f * sin(angleRad)).toFloat(),
                )
                drawLine(
                    color = if (enabled) accentColor else Color(0xFF5A6577),
                    start = notchStart,
                    end = notchEnd,
                    strokeWidth = 3.5.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            // Center digital readout
            Text(
                text = valueText,
                color = if (enabled) Color(0xFFF3F6FA) else Color(0xFF6E7785),
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Fine +/- step buttons
        Row(
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalIconButton(
                onClick = { onValueChange((value - step).coerceIn(minValue, maxValue)) },
                enabled = enabled && value > minValue,
                shape = CircleShape,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = Color(0xFF1E2430),
                    contentColor = Color(0xFFE2E8F0),
                ),
                modifier = Modifier.size(36.dp),
            ) {
                Text("−", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(modifier = Modifier.width(16.dp))
            FilledTonalIconButton(
                onClick = { onValueChange((value + step).coerceIn(minValue, maxValue)) },
                enabled = enabled && value < maxValue,
                shape = CircleShape,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = Color(0xFF1E2430),
                    contentColor = Color(0xFFE2E8F0),
                ),
                modifier = Modifier.size(36.dp),
            ) {
                Text("+", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
