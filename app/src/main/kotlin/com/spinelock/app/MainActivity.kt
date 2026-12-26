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

    // Listen to the device accelerometer
    DisposableEffect(Unit) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                event ?: return
                val x = event.values[0]
                val y = event.values[1]
                val z = event.values[2]

                // Calculate pitch angle in degrees
                val pitch = Math.toDegrees(
                    atan2(y.toDouble(), sqrt((x * x + z * z).toDouble()))
                ).toFloat()

                // Low-pass filter to smooth out hand jitter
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
        delta < sensitivityDeg -> PostureState.ALIGNED
        driftSeconds < 4 -> PostureState.DRIFTING
        else -> PostureState.SLOUCHING
    }

    // Timer & haptic alert loop
    LaunchedEffect(isMonitoring, delta, sensitivityDeg) {
        while (isMonitoring && baselinePitch != null) {
            if (delta >= sensitivityDeg) {
                driftSeconds += 1
                if (driftSeconds == 2 || driftSeconds >= 4) {
                    triggerHaptic(context)
                }
            } else {
                driftSeconds = 0
            }
            delay(1000L)
        }
    }

    val borderColor by animateColorAsState(
        targetValue = when (postureState) {
            PostureState.CALIBRATE -> Color(0xFF334155)
            PostureState.ALIGNED -> Color(0xFF22C55E)
            PostureState.DRIFTING -> Color(0xFFF59E0B)
            PostureState.SLOUCHING -> Color(0xFFEF4444)
        },
        label = "borderColor"
    )

    val overlayAlpha by animateFloatAsState(
        targetValue = if (postureState == PostureState.SLOUCHING) 0.72f else 0f,
        label = "overlayAlpha"
    )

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
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Header
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(24.dp))
                Text(
                    text = "SpineLock",
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = when (postureState) {
                        PostureState.CALIBRATE -> "Sit upright & tap Calibrate"
                        PostureState.ALIGNED -> "Good Posture"
                        PostureState.DRIFTING -> "Drifting... straighten up"
                        PostureState.SLOUCHING -> "Slouch Detected!"
                    },
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = borderColor
                )
            }

            // Live Angle Card
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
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
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = "Current: ${"%.1f".format(currentPitch)}°  |  Baseline: ${
                            baselinePitch?.let { "${"%.1f".format(it)}°" } ?: "--"
                        }",
                        fontSize = 13.sp,
                        color = Color(0xFFCBD5E1)
                    )
                    Spacer(Modifier.height(16.dp))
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

            // Action Buttons
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Button(
                    onClick = {
                        baselinePitch = currentPitch
                        driftSeconds = 0
                        isMonitoring = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        text = if (baselinePitch == null) "Calibrate & Start" else "Recalibrate Upright",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = {
                        isMonitoring = false
                        driftSeconds = 0
                    },
                    enabled = isMonitoring,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Pause Monitoring")
                }
                Spacer(Modifier.height(16.dp))
            }
        }

        // Frosted-style alert overlay when slouching persists
        if (overlayAlpha > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(overlayAlpha)
                    .background(Color(0xFF020617)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "Sit Up Straight",
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Return to your calibrated angle to clear",
                        fontSize = 15.sp,
                        color = Color(0xFFCBD5E1)
                    )
                }
            }
        }
    }
}

private fun triggerHaptic(context: Context) {
    val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
        manager.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        vibrator.vibrate(VibrationEffect.createOneShot(150, VibrationEffect.DEFAULT_AMPLITUDE))
    } else {
        @Suppress("DEPRECATION")
        vibrator.vibrate(150)
    }
}