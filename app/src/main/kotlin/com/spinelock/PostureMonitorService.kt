package com.spinelock

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

data class PostureSnapshot(
val isRunning: Boolean = false,
val currentPitch: Float = 0f,
val baselinePitch: Float? = null,
val delta: Float = 0f,
val driftSeconds: Int = 0,
val snoozeRemainingSeconds: Int = 0,
val sessionSeconds: Int = 0,
val alignedSeconds: Int = 0,
val slouchEvents: Int = 0,
val isSlouching: Boolean = false
)

class PostureMonitorService : Service(), SensorEventListener {
private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
private var tickerJob: Job? = null
private var sensorManager: SensorManager? = null
private var smoothedPitch = 0f
private var thresholdDeg = 12f
private var countedCurrentSlouch = false

override fun onBind(intent: Intent?): IBinder? = null

override fun onCreate() {
    super.onCreate()
    createChannel()
    sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
    val accel = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    accel?.let {
        sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
    }
}

override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
        ACTION_STOP -> {
            stopMonitoring()
            return START_NOT_STICKY
        }
        ACTION_SNOOZE -> {
            _state.value = _state.value.copy(
                snoozeRemainingSeconds = 300,
                driftSeconds = 0,
                isSlouching = false
            )
            countedCurrentSlouch = false
        }
        ACTION_CALIBRATE -> {
            val base = _state.value.currentPitch
            _state.value = _state.value.copy(
                isRunning = true,
                baselinePitch = base,
                delta = 0f,
                driftSeconds = 0,
                snoozeRemainingSeconds = 0,
                isSlouching = false
            )
            countedCurrentSlouch = false
        }
        else -> {
            thresholdDeg = intent?.getFloatExtra(EXTRA_THRESHOLD, thresholdDeg) ?: thresholdDeg
            if (_state.value.baselinePitch == null) {
                _state.value = _state.value.copy(baselinePitch = _state.value.currentPitch)
            }
            _state.value = _state.value.copy(isRunning = true)
        }
    }

    val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
    } else {
        0
    }
    ServiceCompat.startForeground(this, NOTIF_ID, buildNotification("Tracking posture"), type)
    startTickerIfNeeded()
    return START_STICKY
}

private fun startTickerIfNeeded() {
    if (tickerJob?.isActive == true) return
    tickerJob = scope.launch {
        while (true) {
            delay(1000L)
            val cur = _state.value
            if (!cur.isRunning || cur.baselinePitch == null) continue

            val nextSession = cur.sessionSeconds + 1
            if (cur.snoozeRemainingSeconds > 0) {
                countedCurrentSlouch = false
                _state.value = cur.copy(
                    sessionSeconds = nextSession,
                    snoozeRemainingSeconds = cur.snoozeRemainingSeconds - 1,
                    driftSeconds = 0,
                    isSlouching = false
                )
                continue
            }

            val delta = abs(cur.currentPitch - cur.baselinePitch)
            if (delta >= thresholdDeg) {
                val nextDrift = cur.driftSeconds + 1
                var nextSlouches = cur.slouchEvents
                val slouching = nextDrift >= 4

                if (nextDrift == 2) {
                    vibrate(120, 140)
                } else if (slouching) {
                    if (!countedCurrentSlouch) {
                        nextSlouches += 1
                        countedCurrentSlouch = true
                    }
                    if (nextDrift % 3 == 1) {
                        vibrate(280, 255)
                    }
                }

                _state.value = cur.copy(
                    sessionSeconds = nextSession,
                    delta = delta,
                    driftSeconds = nextDrift,
                    slouchEvents = nextSlouches,
                    isSlouching = slouching
                )
                if (slouching && nextDrift == 4) {
                    updateNotification("Slouch detected - sit up straight")
                }
            } else {
                countedCurrentSlouch = false
                _state.value = cur.copy(
                    sessionSeconds = nextSession,
                    alignedSeconds = cur.alignedSeconds + 1,
                    delta = delta,
                    driftSeconds = 0,
                    isSlouching = false
                )
            }
        }
    }
}

override fun onSensorChanged(event: SensorEvent?) {
    event ?: return
    val x = event.values[0]
    val y = event.values[1]
    val z = event.values[2]
    val pitch = Math.toDegrees(atan2(y.toDouble(), sqrt((x * x + z * z).toDouble()))).toFloat()
    smoothedPitch = smoothedPitch * 0.85f + pitch * 0.15f
    val base = _state.value.baselinePitch
    val delta = base?.let { abs(smoothedPitch - it) } ?: 0f
    _state.value = _state.value.copy(currentPitch = smoothedPitch, delta = delta)
}

override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

private fun stopMonitoring() {
    tickerJob?.cancel()
    _state.value = _state.value.copy(isRunning = false, driftSeconds = 0, isSlouching = false)
    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    stopSelf()
}

override fun onDestroy() {
    sensorManager?.unregisterListener(this)
    scope.cancel()
    super.onDestroy()
}

private fun createChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "SpineLock Monitoring",
            NotificationManager.IMPORTANCE_LOW
        )
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)
    }
}

private fun updateNotification(text: String) {
    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    nm.notify(NOTIF_ID, buildNotification(text))
}

private fun buildNotification(text: String) =
    NotificationCompat.Builder(this, CHANNEL_ID)
        .setContentTitle("SpineLock")
        .setContentText(text)
        .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
        .setOngoing(true)
        .setContentIntent(
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE
            )
        )
        .build()

private fun vibrate(durationMs: Long, amplitude: Int) {
    val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        vibrator.vibrate(VibrationEffect.createOneShot(durationMs, amplitude))
    } else {
        @Suppress("DEPRECATION")
        vibrator.vibrate(durationMs)
    }
}

companion object {
    const val CHANNEL_ID = "spinelock_fgs"
    const val NOTIF_ID = 1001
    const val ACTION_START = "action_start"
    const val ACTION_CALIBRATE = "action_calibrate"
    const val ACTION_SNOOZE = "action_snooze"
    const val ACTION_STOP = "action_stop"
    const val EXTRA_THRESHOLD = "extra_threshold"

    private val _state = MutableStateFlow(PostureSnapshot())
    val state: StateFlow<PostureSnapshot> = _state.asStateFlow()
}
}
