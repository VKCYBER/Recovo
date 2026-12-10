package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.ScanMode
import com.example.engine.LiveScanProgress
import com.example.ui.theme.RecovoMonoMedium
import com.example.ui.theme.RecovoMonoSmall
import com.example.ui.theme.RecovoThemeExtras
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun SectorScanVisualizer(
    progress: LiveScanProgress,
    selectedMode: ScanMode,
    modifier: Modifier = Modifier
) {
    val extColors = RecovoThemeExtras.colors
    val primaryColor = when (selectedMode) {
        ScanMode.QUICK -> MaterialTheme.colorScheme.primary
        ScanMode.DEEP -> extColors.ultraCyan
        ScanMode.ULTRA -> extColors.intactGreen
        ScanMode.DEEPEST -> extColors.repairAmber
    }
    val secondaryColor = when (selectedMode) {
        ScanMode.ULTRA -> extColors.ultraCyan
        ScanMode.DEEPEST -> extColors.intactGreen
        else -> MaterialTheme.colorScheme.primary
    }

    val infiniteTransition = rememberInfiniteTransition(label = "radar_sweep")
    val sweepAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (progress.isScanning) 1800 else 6500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "radar_angle"
    )

    val animatedProgress by animateFloatAsState(
        targetValue = progress.progressFraction.coerceIn(0f, 1f),
        animationSpec = spring(stiffness = 220f),
        label = "scan_progress"
    )

    val ringBorderColor = MaterialTheme.colorScheme.outlineVariant
    val surfaceBg = MaterialTheme.colorScheme.surfaceContainer

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(surfaceBg)
            .border(1.dp, extColors.subtleBorder, RoundedCornerShape(24.dp))
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(210.dp)
                .aspectRatio(1f),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val maxRadius = size.minDimension / 2f - 8.dp.toPx()

                // Ambient radial glow behind disk
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            primaryColor.copy(alpha = if (progress.isScanning) 0.22f else 0.10f),
                            Color.Transparent
                        ),
                        center = center,
                        radius = maxRadius
                    ),
                    radius = maxRadius,
                    center = center
                )

                // Concentric forensic platter tracks
                listOf(0.42f, 0.62f, 0.80f, 0.96f).forEach { ratio ->
                    drawCircle(
                        color = ringBorderColor.copy(alpha = 0.55f),
                        radius = maxRadius * ratio,
                        center = center,
                        style = Stroke(width = 1.dp.toPx())
                    )
                }

                // 64 Live Sector Arcs around outer ring
                val sectorRadius = maxRadius * 0.88f
                val sectorCount = progress.sectorStates.size.coerceAtLeast(1)
                val sliceDeg = 360f / sectorCount
                progress.sectorStates.forEachIndexed { idx, state ->
                    val sectorColor = when (state) {
                        1 -> secondaryColor
                        2 -> extColors.intactGreen
                        3 -> extColors.ultraCyan
                        4 -> extColors.fragmentedCoral
                        else -> ringBorderColor.copy(alpha = 0.35f)
                    }
                    val startAngle = idx * sliceDeg - 90f
                    drawArc(
                        color = sectorColor,
                        startAngle = startAngle,
                        sweepAngle = sliceDeg * 0.68f,
                        useCenter = false,
                        topLeft = Offset(center.x - sectorRadius, center.y - sectorRadius),
                        size = Size(sectorRadius * 2f, sectorRadius * 2f),
                        style = Stroke(width = 5.5.dp.toPx(), cap = StrokeCap.Round)
                    )
                }

                // Progress ring
                val progressRadius = maxRadius * 0.68f
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(primaryColor, secondaryColor, primaryColor)
                    ),
                    startAngle = -90f,
                    sweepAngle = animatedProgress * 360f,
                    useCenter = false,
                    topLeft = Offset(center.x - progressRadius, center.y - progressRadius),
                    size = Size(progressRadius * 2f, progressRadius * 2f),
                    style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
                )

                // Rotating Radar Sweep Cone
                rotate(degrees = sweepAngle, pivot = center) {
                    drawArc(
                        brush = Brush.sweepGradient(
                            0.0f to Color.Transparent,
                            0.75f to Color.Transparent,
                            0.94f to primaryColor.copy(alpha = if (progress.isScanning) 0.28f else 0.10f),
                            1.0f to secondaryColor.copy(alpha = if (progress.isScanning) 0.55f else 0.18f),
                            center = center
                        ),
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = true,
                        topLeft = Offset(center.x - maxRadius * 0.94f, center.y - maxRadius * 0.94f),
                        size = Size(maxRadius * 1.88f, maxRadius * 1.88f)
                    )
                }

                // Neural nodes on inner ring
                for (i in 0 until 6) {
                    val rad = ((i * 60f + sweepAngle * 0.25f) * PI / 180.0)
                    val nx = center.x + (maxRadius * 0.42f * cos(rad)).toFloat()
                    val ny = center.y + (maxRadius * 0.42f * sin(rad)).toFloat()
                    drawCircle(
                        color = if (i % 2 == 0) primaryColor else secondaryColor,
                        radius = 2.5.dp.toPx(),
                        center = Offset(nx, ny)
                    )
                }
            }

            // Center digital readout
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "${(animatedProgress * 100).toInt()}%",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (progress.isScanning) selectedMode.badge else "STANDBY",
                    style = MaterialTheme.typography.labelSmall,
                    color = primaryColor
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = progress.currentStage,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        if (progress.currentPath.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = progress.currentPath,
                style = RecovoMonoSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Live telemetry strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TelemetryMiniBox(
                label = "INSPECTED",
                value = "${progress.filesInspected}",
                accent = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            TelemetryMiniBox(
                label = "SCANNED",
                value = formatByteSize(progress.bytesScanned),
                accent = extColors.ultraCyan,
                modifier = Modifier.weight(1f)
            )
            TelemetryMiniBox(
                label = "FOUND",
                value = "${progress.recoverableFound}",
                accent = extColors.intactGreen,
                modifier = Modifier.weight(1f)
            )
            TelemetryMiniBox(
                label = "CARVED",
                value = "${progress.carvedStreamsFound}",
                accent = extColors.repairAmber,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Sector legend
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            LegendDot(color = extColors.intactGreen, label = "Intact")
            Spacer(modifier = Modifier.size(14.dp))
            LegendDot(color = extColors.ultraCyan, label = "Carved / Repair")
            Spacer(modifier = Modifier.size(14.dp))
            LegendDot(color = extColors.fragmentedCoral, label = "Fragmented")
        }
    }
}

@Composable
private fun TelemetryMiniBox(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f))
            .padding(vertical = 8.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            style = RecovoMonoMedium.copy(fontWeight = FontWeight.Bold),
            color = accent,
            maxLines = 1
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.size(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
