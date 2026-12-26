package com.example.spinelock // <-- KEEP your existing package line!

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

enum class PostureState {
    CALIBRATE,
    SNOOZED,
    ALIGNED,
    DRIFTING,
    SLOUCHING
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                SpineLockScreen()
            }
        }
    }
}

@Composable
fun SpineLockScreen() {
    val context = LocalContext.current

    var isMonitoring by remember { mutableStateOf(false) }
    var currentPitch by remember { mutableFloatStateOf(0f) }
    var baselinePitch by remember { mutableStateOf<Float?>(null) }
    var smoothedPitch by remember { mutableFloatStateOf(0f) }
    var driftSeconds by remember { mutableIntStateOf(0) }
    var sensitivityDeg by remember { mutableFloatStateOf(12f) }

    // Session metrics & snooze state
    var sessionSeconds by remember { mutableIntStateOf(0) }
    var alignedSeconds by remember { mutableIntStateOf(0) }
    var slouchEvents by remember { mutableIntStateOf(0) }
    var snoozeRemainingSeconds by remember { mutableIntStateOf(0) }
    var countedCurrentSlouch by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                event ?: return
                val x = event.values[0]
                val y = event.values[1]
                val z = event.values[2]

                val pitch = Math.toDegrees(
                    atan2(y.toDouble(), sqrt((x * x + z * z).toDouble()))
                ).toFloat()

                smoothedPitch = smoothedPitch * 0.85f + pitch * 0.15f
                currentPitch = smoothedPitch
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }

        accelerometer?.let {
            sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI)
        }

        onDispose {
            sensorManager.unregisterListener(listener)
        }
    }

    val delta = baselinePitch?.let { abs(currentPitch - it) } ?: 0f

    val postureState = when {
        !isMonitoring || baselinePitch == null -> PostureState.CALIBRATE
        snoozeRemainingSeconds > 0 -> PostureState.SNOOZED
        delta < sensitivityDeg -> PostureState.ALIGNED
        driftSeconds < 4 -> PostureState.DRIFTING
        else -> PostureState.SLOUCHING
    }

    // Core 1-second session, snooze, and escalating alert loop
    LaunchedEffect(isMonitoring, baselinePitch, sensitivityDeg) {
        while (isMonitoring && baselinePitch != null) {
            sessionSeconds += 1

            if (snoozeRemainingSeconds > 0) {
                snoozeRemainingSeconds -= 1
                driftSeconds = 0
                countedCurrentSlouch = false
            } else if (delta >= sensitivityDeg) {
                driftSeconds += 1
                if (driftSeconds == 2) {
                    triggerHaptic(context, durationMs = 120, amplitude = 140)
                } else if (driftSeconds >= 4) {
                    if (!countedCurrentSlouch) {
                        slouchEvents += 1
                        countedCurrentSlouch = true
                    }
                    if (driftSeconds % 3 == 1) {
                        triggerHaptic(context, durationMs = 280, amplitude = 255)
                    }
                }
            } else {
                alignedSeconds += 1
                driftSeconds = 0
                countedCurrentSlouch = false
            }

            delay(1000L)
        }
    }

    val borderColor by animateColorAsState(
        targetValue = when (postureState) {
            PostureState.CALIBRATE -> Color(0xFF334155)
            PostureState.SNOOZED -> Color(0xFF38BDF8)
            PostureState.ALIGNED -> Color(0xFF22C55E)
            PostureState.DRIFTING -> Color(0xFFF59E0B)
            PostureState.SLOUCHING -> Color(0xFFEF4444)
        },
        label = "borderColor"
    )

    val overlayAlpha by animateFloatAsState(
        targetValue = if (postureState == PostureState.SLOUCHING) 0.80f else 0f,
        label = "overlayAlpha"
    )

    val alignmentScore = if (sessionSeconds > 0) {
        ((alignedSeconds.toFloat() / sessionSeconds.toFloat()) * 100f).toInt()
    } else {
        100
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0F172A))
            .border(
                width = if (postureState == PostureState.DRIFTING || postureState == PostureState.SLOUCHING) 8.dp else 2.dp,
                color = borderColor
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "SpineLock",
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = when (postureState) {
                        PostureState.CALIBRATE -> "Sit upright & tap Calibrate"
                        PostureState.SNOOZED -> "Snoozed (${formatDuration(snoozeRemainingSeconds)})"
                        PostureState.ALIGNED -> "Good Posture"
                        PostureState.DRIFTING -> "Drifting... straighten up"
                        PostureState.SLOUCHING -> "Slouch Detected!"
                    },
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = borderColor
                )
            }

            // Live Angle & Threshold Card
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "${"%.1f".format(delta)}°",
                        fontSize = 48.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Text(
                        text = "Tilt drift from baseline",
                        fontSize = 14.sp,
                        color = Color(0xFF94A3B8)
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Current: ${"%.1f".format(currentPitch)}°  |  Baseline: ${
                            baselinePitch?.let { "${"%.1f".format(it)}°" } ?: "--"
                        }",
                        fontSize = 13.sp,
                        color = Color(0xFFCBD5E1)
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = "Threshold: ${sensitivityDeg.toInt()}°",
                        fontSize = 13.sp,
                        color = Color(0xFFCBD5E1)
                    )
                    Slider(
                        value = sensitivityDeg,
                        onValueChange = { sensitivityDeg = it },
                        valueRange = 5f..30f
                    )
                }
            }

            // Session Metrics Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricTile(
                    label = "Session",
                    value = formatDuration(sessionSeconds),
                    modifier = Modifier.weight(1f)
                )
                MetricTile(
                    label = "Aligned",
                    value = "$alignmentScore%",
                    modifier = Modifier.weight(1f)
                )
                MetricTile(
                    label = "Slouches",
                    value = slouchEvents.toString(),
                    modifier = Modifier.weight(1f)
                )
            }

            // Controls
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        baselinePitch = currentPitch
                        driftSeconds = 0
                        snoozeRemainingSeconds = 0
                        countedCurrentSlouch = false
                        isMonitoring = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        text = if (baselinePitch == null) "Calibrate & Start" else "Recalibrate Upright",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            snoozeRemainingSeconds = 300
                            driftSeconds = 0
                            countedCurrentSlouch = false
                        },
                        enabled = isMonitoring,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Snooze 5m")
                    }

                    OutlinedButton(
                        onClick = {
                            isMonitoring = false
                            driftSeconds = 0
                            snoozeRemainingSeconds = 0
                        },
                        enabled = isMonitoring,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Pause")
                    }
                }

                TextButton(
                    onClick = {
                        sessionSeconds = 0
                        alignedSeconds = 0
                        slouchEvents = 0
                        driftSeconds = 0
                        snoozeRemainingSeconds = 0
                        countedCurrentSlouch = false
                    },
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Text("Reset Stats", color = Color(0xFF94A3B8))
                }
            }
        }

        // Frosted-style alert overlay with quick recalibrate & snooze actions
        if (overlayAlpha > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(overlayAlpha)
                    .background(Color(0xFF020617))
                    .padding(28.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "Sit Up Straight",
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Drift is ${"%.1f".format(delta)}° (limit ${sensitivityDeg.toInt()}°)",
                        fontSize = 15.sp,
                        color = Color(0xFFCBD5E1)
                    )
                    Spacer(Modifier.height(24.dp))
                    Button(
                        onClick = {
                            baselinePitch = currentPitch
                            driftSeconds = 0
                            countedCurrentSlouch = false
                        }
                    ) {
                        Text("Recalibrate Here")
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            snoozeRemainingSeconds = 300
                            driftSeconds = 0
                            countedCurrentSlouch = false
                        }
                    ) {
                        Text("Snooze 5 Min")
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricTile(label: String, value: String, modifier: Modifier = Modifier) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Text(
                text = label,
                fontSize = 12.sp,
                color = Color(0xFF94A3B8)
            )
        }
    }
}

private fun formatDuration(totalSeconds: Int): String {
    val mins = totalSeconds / 60
    val secs = totalSeconds % 60
    return "%02d:%02d".format(mins, secs)
}

private fun triggerHaptic(context: Context, durationMs: Long, amplitude: Int) {
    val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
        manager.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        vibrator.vibrate(VibrationEffect.createOneShot(durationMs, amplitude))
    } else {
        @Suppress("DEPRECATION")
        vibrator.vibrate(durationMs)
    }
}