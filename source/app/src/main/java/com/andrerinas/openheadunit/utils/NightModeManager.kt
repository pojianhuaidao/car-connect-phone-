package com.andrerinas.openheadunit.utils

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings as SystemSettings
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.contract.LocationUpdateIntent
import com.andrerinas.openheadunit.location.LocationHolder
import java.util.Calendar

class NightModeManager(
    private val context: Context,
    private val settings: Settings,
    private val onUpdate: (Boolean) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val lightSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)

    // State
    private var lastEmittedValue: Boolean? = null
    private var currentLux: Float = -1f
    private var currentBrightness: Int = -1
    private var isFirstSensorReading = true
    private var isSensorRegistered = false
    private var isObserverRegistered = false
    private var isCarSignalObserverRegistered = false
    
    private val handler = Handler(Looper.getMainLooper())

    // Debouncing
    private var pendingValue: Boolean? = null
    private val debounceRunnable = Runnable {
        pendingValue?.let { newValue ->
            if (lastEmittedValue != newValue) {
                lastEmittedValue = newValue
                onUpdate(newValue)
            }
        }
    }

    private val brightnessObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            update()
        }
    }

    // Separate observer instance for the car-signal key so unregister doesn't
    // accidentally remove the brightness observer when switching modes.
    // Car ILL+ is a binary signal already debounced by the car hardware, so emit
    // immediately instead of going through the 2s sensor-noise debounce.
    private val carSignalObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            update(debounce = false)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // 定位到了只需重算：坐标每次由 NightSignals.sunriseReference 现读，
            // 不存在"把新定位塞进某个缓存对象"这一步了。
            update()
        }
    }

    fun start() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(LocationUpdateIntent.action)
        }
        
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        // Initial setup of sensors/observers based on current settings
        refreshListeners()

        // Initial update immediately
        // Reset lastEmittedValue to ensure initial state is sent
        lastEmittedValue = null
        update(debounce = false)
    }

    fun stop() {
        try { context.unregisterReceiver(receiver) } catch (e: Exception) {}
        if (isSensorRegistered) {
            sensorManager.unregisterListener(this)
            isSensorRegistered = false
        }
        if (isObserverRegistered) {
            context.contentResolver.unregisterContentObserver(brightnessObserver)
            isObserverRegistered = false
        }
        if (isCarSignalObserverRegistered) {
            context.contentResolver.unregisterContentObserver(carSignalObserver)
            isCarSignalObserverRegistered = false
        }
        handler.removeCallbacks(debounceRunnable)
    }

    fun resendCurrentState() {
        // Force a fresh check and SEND even if value hasn't changed (e.g. new connection)
        refreshListeners()
        lastEmittedValue = null // Invalidate cache to force emission
        update(debounce = false)
    }

    private fun refreshListeners() {
        // 1. Light Sensor
        if (settings.nightMode == Settings.NightMode.LIGHT_SENSOR) {
            if (!isSensorRegistered && lightSensor != null) {
                sensorManager.registerListener(this, lightSensor, SensorManager.SENSOR_DELAY_NORMAL)
                isSensorRegistered = true
            }
        } else {
            if (isSensorRegistered) {
                sensorManager.unregisterListener(this)
                isSensorRegistered = false
            }
        }

        // 2. Brightness Observer
        if (settings.nightMode == Settings.NightMode.SCREEN_BRIGHTNESS) {
            if (!isObserverRegistered) {
                context.contentResolver.registerContentObserver(
                    SystemSettings.System.getUriFor(SystemSettings.System.SCREEN_BRIGHTNESS),
                    false,
                    brightnessObserver
                )
                if (Build.VERSION.SDK_INT >= 28) {
                    context.contentResolver.registerContentObserver(
                        SystemSettings.System.getUriFor("screen_brightness_float"),
                        false,
                        brightnessObserver
                    )
                }
                isObserverRegistered = true
            }
        } else {
            if (isObserverRegistered) {
                context.contentResolver.unregisterContentObserver(brightnessObserver)
                isObserverRegistered = false
            }
        }

        // 3. Car Headlight Signal Observer (Settings.System.car_mode: 0 = day, 1 = night)
        if (settings.nightMode == Settings.NightMode.CAR_SIGNAL) {
            if (!isCarSignalObserverRegistered) {
                context.contentResolver.registerContentObserver(
                    SystemSettings.System.getUriFor("car_mode"),
                    false,
                    carSignalObserver
                )
                isCarSignalObserverRegistered = true
            }
        } else {
            if (isCarSignalObserverRegistered) {
                context.contentResolver.unregisterContentObserver(carSignalObserver)
                isCarSignalObserverRegistered = false
            }
        }
    }

    // Made public so Service can force an update
    fun update(debounce: Boolean = true) {
        val mode = settings.nightMode.value
        val raw = NightSource.Raw()
        raw.lastNight = lastEmittedValue
        raw.thresholdLux = settings.nightModeThresholdLux
        raw.thresholdBrightness = settings.nightModeThresholdBrightness
        raw.manualStart = settings.nightModeManualStart
        raw.manualEnd = settings.nightModeManualEnd
        raw.nowMinutes = NightSignals.nowMinutes()

        when (mode) {
            NightSource.MODE_LIGHT_SENSOR -> raw.lux = currentLux
            NightSource.MODE_SCREEN_BRIGHTNESS -> {
                currentBrightness = NightSignals.readBrightness(context)
                raw.brightness = currentBrightness
            }
            NightSource.MODE_CAR_SIGNAL -> {
                // 后装机把大灯 ILL+ 接成 Settings.System.car_mode（0=白天 1=夜间）。
                raw.carMode = NightSignals.readCarMode(context)
            }
            NightSource.MODE_LOCATION -> raw.locationNight = NightSignals.geofenceNight(context, settings)
            NightSource.MODE_AUTO -> {
                // 坐标只取一次：判定用的点、计算用的点、日志里写的点必须是同一个。
                val ref = NightSignals.sunriseReference(context, settings)
                raw.locationUsable = ref != null
                raw.locationSource = ref?.toString() ?: "无可用坐标"
                raw.sunsetNight = ref != null && NightMode.sunriseNightAt(ref.latitude, ref.longitude)
            }
        }

        val result = NightSource.decide(mode, raw)
        var isNight = result.isNight
        var why = result.why
        if (!result.known) {
            // 取不到值 → 回退深色（与应用主题、CarWith 转发同一口径）。
            isNight = NightSource.fallbackNight()
            why = result.why + " → 按规则回退" + (if (isNight) "深色" else "浅色") +
                    "（框架昼夜位=" + NightSignals.frameworkSourceLabel(context) + "，仅作对照）"
        }
        // INFO 级：这条链的错值在车上表现为"投屏主题不跟"，报告里必须看得到它算的是什么。
        if (!result.known) AppLog.i("NightModeManager: ${NightSource.modeName(mode)} 取不到读数 → $why")

        // Apply
        if (debounce) {
            if (pendingValue != isNight) {
                pendingValue = isNight
                handler.removeCallbacks(debounceRunnable)
                handler.postDelayed(debounceRunnable, 2000)
            }
        } else {
            // Immediate update
            handler.removeCallbacks(debounceRunnable) // Cancel any pending debounce
            if (lastEmittedValue != isNight) {
                lastEmittedValue = isNight
                onUpdate(isNight)
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_LIGHT) {
            val newLux = event.values[0]
            
            // Only update if value changed significantly or it's the first reading
            if (kotlin.math.abs(newLux - currentLux) >= 1.0f || isFirstSensorReading) {
                currentLux = newLux
                
                if (isFirstSensorReading) {
                    isFirstSensorReading = false
                    update(debounce = false)
                } else {
                    update()
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}