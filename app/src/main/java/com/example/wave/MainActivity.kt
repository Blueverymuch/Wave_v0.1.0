package com.example.wave

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

private fun SoundType.color(): Color = when (this) {
//    SoundType.SILENCE -> Color(0xFF475569)
    SoundType.HUM -> Color(0xFFF59E0B)
    SoundType.VOICE_TONAL -> Color(0xFF38BDF8)
    SoundType.IMPACT -> Color(0xFFF43F5E)
    SoundType.AMBIENT -> Color(0xFF34D399)
}

private data class WindowStats1m(
    val dbSummary: String,
    val hzSummary: String
)

private fun computeOneMinuteStats(
    frames: List<WaveFrame>,
    nowMs: Long
): WindowStats1m {
    val windowMs = 60_000L
    val recent = frames.filter { nowMs - it.timestampMs <= windowMs }
    if (recent.isEmpty()) {
        return WindowStats1m(
            dbSummary = "-- / -- / -- dBFS",
            hzSummary = "-- / -- / -- Hz"
        )
    }

    var minDb = Float.POSITIVE_INFINITY
    var maxDb = Float.NEGATIVE_INFINITY
    var sumDb = 0.0

    var minHz = Float.POSITIVE_INFINITY
    var maxHz = Float.NEGATIVE_INFINITY
    var sumHz = 0.0

    for (f in recent) {
        if (f.dbFs < minDb) minDb = f.dbFs
        if (f.dbFs > maxDb) maxDb = f.dbFs
        sumDb += f.dbFs

        if (f.dominantHz < minHz) minHz = f.dominantHz
        if (f.dominantHz > maxHz) maxHz = f.dominantHz
        sumHz += f.dominantHz
    }

    val avgDb = (sumDb / recent.size).roundToInt()
    val avgHz = (sumHz / recent.size).roundToInt()

    return WindowStats1m(
        dbSummary = "${minDb.roundToInt()} / ${maxDb.roundToInt()} / ${avgDb} dBFS",
        hzSummary = "${minHz.roundToInt()} / ${maxHz.roundToInt()} / ${avgHz} Hz"
    )
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF0B1020)
                ) {
                    WaveScreen()
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WaveScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasMicPermission) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val analyzer = remember { WaveAudioAnalyzer() }
    val history = remember { mutableStateListOf<WaveFrame>() }
    val maxFrames = 3000

    val cumulativeCounts = remember {
        mutableStateMapOf<SoundType, Int>().apply {
            SoundType.entries.forEach { put(it, 0) }
        }
    }

    var latestFrame by remember { mutableStateOf<WaveFrame?>(null) }
    var statusError by remember { mutableStateOf<String?>(null) }
    var isListening by remember { mutableStateOf(false) }

    fun resetCumulativeCounts() {
        SoundType.entries.forEach { cumulativeCounts[it] = 0 }
    }

    var lastConfirmedType by remember { mutableStateOf<SoundType?>(null) }
    var lastConfirmedNote by remember { mutableStateOf<String?>(null) }
    var candidateType by remember { mutableStateOf<SoundType?>(null) }
    var streakCount by remember { mutableStateOf(0) }

    fun startWave() {
        statusError = null
        history.clear()
        resetCumulativeCounts()
        latestFrame = null
        isListening = true

        lastConfirmedType = null
        lastConfirmedNote = null
        candidateType = null
        streakCount = 0

        analyzer.start(
            scope = scope,
            onError = { msg ->
                statusError = msg
                isListening = false
            },
            onFrame = { frame ->
                latestFrame = frame

                val detected = frame.primaryType
                if (detected == candidateType) {
                    streakCount++
                } else {
                    candidateType = detected
                    streakCount = 1
                }

                val requiredStreak = if (detected == SoundType.AMBIENT) 4 else 2
                if (streakCount >= requiredStreak && lastConfirmedType != detected) {
                    cumulativeCounts[detected] = (cumulativeCounts[detected] ?: 0) + 1
                    lastConfirmedType = detected
                    lastConfirmedNote = frame.wittyNote
                }

                if (history.size >= maxFrames) {
                    history.removeAt(0)
                }
                history.add(frame)
            }
        )
    }

    fun stopWave() {
        isListening = false
        analyzer.stop()
    }

    DisposableEffect(Unit) {
        onDispose {
            analyzer.stop()
        }
    }

    val nowMs = latestFrame?.timestampMs ?: System.currentTimeMillis()
    val stats1m = remember(history.size, latestFrame?.timestampMs) {
        computeOneMinuteStats(history, nowMs)
    }



    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "wave",
                    color = Color.White,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold
                )
                Button(
                    onClick = {
                        if (!hasMicPermission) {
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else if (isListening) {
                            stopWave()
                        } else {
                            startWave()
                        }
                    }
                ) {
                    Text(
                        when {
                            !hasMicPermission -> "Accept permission"
                            isListening -> "Stop"
                            else -> "Listen"
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            MetricChip(
                title = "LEVEL \n (1m min / max / avg)",
                value = stats1m.dbSummary,
                accent = Color(0xFFE2E8F0),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(8.dp))

            MetricChip(
                title = "DOMINANT \n (1m min / max / avg)",
                value = stats1m.hzSummary,
                accent = Color(0xFF7DD3FC),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(8.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF131C31), RoundedCornerShape(12.dp))
                    .padding(10.dp)
            ) {
                Text(text = "TYPE (CUMULATIVE)", color = Color(0xFF94A3B8), fontSize = 10.sp)
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SoundType.entries.forEach { type ->
                        val cnt = cumulativeCounts[type] ?: 0
                        Row(
                            modifier = Modifier
                                .background(Color(0xFF0B1020), RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .background(type.color(), CircleShape)
                            )
                            Text(
                                text = "${type.label}: $cnt",
                                color = Color(0xFFE2E8F0),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            val lastTypeDisplay = when {
                statusError != null -> statusError!!
                lastConfirmedType == null -> "LAST TYPE: --"
                lastConfirmedNote != null ->
                    "LAST TYPE: ${lastConfirmedType!!.label}\n${lastConfirmedNote}"
                else -> "LAST TYPE: ${lastConfirmedType!!.label}"
            }

            val lastTypeColor = lastConfirmedType?.color() ?: Color(0xFF94A3B8)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF131C31), RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = lastTypeDisplay,
                    color = if (statusError != null) Color(0xFFF43F5E) else lastTypeColor,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "TIME STREAM (→ NOW)",
                color = Color(0xFF94A3B8),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(6.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(240.dp)
                    .background(Color(0xFF10182B), RoundedCornerShape(16.dp))
                    .padding(8.dp)
            ) {
                WaveStreamCanvas(
                    frames = history,
                    visibleMaxFrames = 600,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            LegendRow()
        }
    }
}

@Composable
private fun MetricChip(
    title: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .background(Color(0xFF131C31), RoundedCornerShape(12.dp))
            .padding(10.dp)
    ) {
        Text(text = title, color = Color(0xFF94A3B8), fontSize = 10.sp)
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            color = accent,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
private fun WaveStreamCanvas(
    frames: List<WaveFrame>,
    visibleMaxFrames: Int,
    modifier: Modifier = Modifier
) {
    val activeTypes = listOf(
        SoundType.HUM,
        SoundType.VOICE_TONAL,
        SoundType.IMPACT,
        SoundType.AMBIENT
    )
    val visibleFrames = if (frames.size > visibleMaxFrames) {
        frames.takeLast(visibleMaxFrames)
    } else {
        frames
    }

    Canvas(modifier = modifier) {
        if (visibleFrames.isEmpty()) return@Canvas

        val w = size.width
        val h = size.height
        val midY = h * 0.52f
        val maxBandHalfHeight = h * 0.38f

        drawLine(
            color = Color(0xFF1E293B),
            start = Offset(0f, midY),
            end = Offset(w, midY),
            strokeWidth = 1.5f
        )

        val count = visibleFrames.size
        val stepX = if (visibleMaxFrames > 1) w / (visibleMaxFrames - 1) else w
        val startX = w - (count - 1) * stepX

        for (type in activeTypes) {
            val upperPoints = ArrayList<Offset>(count)
            val lowerPoints = ArrayList<Offset>(count)

            for (i in 0 until count) {
                val f = visibleFrames[i]
                val score = (f.typeScores[type] ?: 0f).coerceIn(0f, 1f)
                val levelGain = ((f.dbFs + 65f) / 55f).coerceIn(0.15f, 1.25f)
                val thickness = score * levelGain * maxBandHalfHeight
                val x = startX + i * stepX
                upperPoints.add(Offset(x, midY - thickness))
                lowerPoints.add(Offset(x, midY + thickness))
            }

            val bandPath = Path().apply {
                moveTo(upperPoints.first().x, upperPoints.first().y)
                for (i in 1 until upperPoints.size) {
                    lineTo(upperPoints[i].x, upperPoints[i].y)
                }
                for (i in lowerPoints.size - 1 downTo 0) {
                    lineTo(lowerPoints[i].x, lowerPoints[i].y)
                }
                close()
            }

            drawPath(
                path = bandPath,
                color = type.color().copy(alpha = 0.28f)
            )

            val strokePath = Path().apply {
                moveTo(upperPoints.first().x, upperPoints.first().y)
                for (i in 1 until upperPoints.size) {
                    lineTo(upperPoints[i].x, upperPoints[i].y)
                }
            }
            drawPath(
                path = strokePath,
                color = type.color().copy(alpha = 0.9f),
                style = Stroke(width = 2.5f, cap = StrokeCap.Round)
            )
        }
    }
}

@Composable
private fun LegendRow() {
    val items = listOf(
        SoundType.HUM,
        SoundType.VOICE_TONAL,
        SoundType.IMPACT,
        SoundType.AMBIENT
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        items.forEach { type ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .background(type.color(), CircleShape)
                )
                Text(text = type.label, color = Color(0xFFCBD5E1), fontSize = 11.sp)
            }
        }
    }
}