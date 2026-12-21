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
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.lifecycle.MutableLiveData
import com.andrerinas.openheadunit.contract.LocationUpdateIntent
import java.util.Calendar

class AppThemeManager(
    private val context: Context,
    private val settings: Settings
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val lightSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)

    private var lastEmittedNight: Boolean? = null
    private var currentLux: Float = -1f
    private var currentBrightness: Int = -1
    private var isFirstSensorReading = true
    private var isSensorRegistered = false
    private var isObserverRegistered = false
    private var isCarSignalObserverRegistered = false

    private val handler = Handler(Looper.getMainLooper())

    private var pendingValue: Boolean? = null
    private var pendingWhy: String = ""
    /** 「光照传感器」首帧读数等待次数（见 [update]）。 */
    private var sensorWaits = 0
    private val sensorRetryRunnable = Runnable { update(debounce = false) }
    private val debounceRunnable = Runnable {
        pendingValue?.let { isNight ->
            if (lastEmittedNight != isNight) {
                lastEmittedNight = isNight
                applyNightMode(isNight, pendingWhy)
            }
        }
    }

    private val brightnessObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            update()
        }
    }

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
            // 不再缓存进一个构造期快照的 calculator（那正是"判定用的点和计算用的点不是同一个"的来源）。
            update()
        }
    }

    fun start() {
        AppLog.d("AppThemeManager: Starting with mode=${settings.appTheme}, luxThreshold=${settings.appThemeThresholdLux}, brightnessThreshold=${settings.appThemeThresholdBrightness}")
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(LocationUpdateIntent.action)
        }

        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        refreshListeners()

        lastEmittedNight = null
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
        handler.removeCallbacks(sensorRetryRunnable)
    }

    private fun refreshListeners() {
        val theme = settings.appTheme

        if (theme == Settings.AppTheme.LIGHT_SENSOR) {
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

        if (theme == Settings.AppTheme.SCREEN_BRIGHTNESS) {
            if (!isObserverRegistered) {
                context.contentResolver.registerContentObserver(
                    SystemSettings.System.getUriFor(SystemSettings.System.SCREEN_BRIGHTNESS),
                    false, brightnessObserver
                )
                if (Build.VERSION.SDK_INT >= 28) {
                    context.contentResolver.registerContentObserver(
                        SystemSettings.System.getUriFor("screen_brightness_float"),
                        false, brightnessObserver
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

        if (theme == Settings.AppTheme.CAR_SIGNAL) {
            if (!isCarSignalObserverRegistered) {
                context.contentResolver.registerContentObserver(
                    SystemSettings.System.getUriFor("car_mode"),
                    false, carSignalObserver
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

    /**
     * Re-evaluates the theme on the EXISTING manager. Unlike [reapply] it does not build
     * a new manager, so it only recreates activities when the day/night value actually
     * changes (avoiding a recreate loop when called repeatedly).
     */
    fun forceRefresh() = update(debounce = false)

    /**
     * 重算一次应用主题。
     *
     * <p>判定全部交给 [NightSource]（与 CarWith 转发、Android Auto 共用同一份），本方法只负责
     * 「取读数 → 拿结果 → 算不出来时退回框架昼夜位 → 应用」。原点名在
     * 各分支里各写一遍的做法已被删掉：那三处（光照/亮度/大灯）都有一条
     * `if (读数 >= 0) … else 保持 false` 的分支，等于**没有读数就安静地报白天**，
     * 用户看到的就是"深色模式设了不生效"。
     */
    private fun update(debounce: Boolean = true) {
        val mode = NightSource.modeForAppTheme(settings.appTheme.value)
        // 静态主题（AUTOMATIC/CLEAR/DARK/EXTREME_DARK）由 applyStaticTheme 负责。
        if (mode == NightSource.APP_THEME_STATIC) return

        // 光照路径的首帧：SensorManager 没有同步读接口，start() 里注册完监听就到不了读数。
        // 不等这一下，界面会先按"回退深色"落一次、100ms 后再变浅 —— 用户看到的是开机闪黑。
        if (mode == NightSource.MODE_LIGHT_SENSOR && currentLux < 0f && sensorWaits < LIGHT_WAIT_ATTEMPTS) {
            sensorWaits++
            handler.removeCallbacks(sensorRetryRunnable)
            handler.postDelayed(sensorRetryRunnable, LIGHT_WAIT_MS)
            return
        }
        sensorWaits = 0

        val raw = NightSource.Raw()
        raw.lastNight = lastEmittedNight
        raw.thresholdLux = settings.appThemeThresholdLux
        raw.thresholdBrightness = settings.appThemeThresholdBrightness
        raw.manualStart = settings.appThemeManualStart
        raw.manualEnd = settings.appThemeManualEnd
        raw.nowMinutes = NightSignals.nowMinutes()

        when (mode) {
            NightSource.MODE_LIGHT_SENSOR -> raw.lux = currentLux
            NightSource.MODE_SCREEN_BRIGHTNESS -> {
                currentBrightness = NightSignals.readBrightness(context)
                raw.brightness = currentBrightness
            }
            NightSource.MODE_CAR_SIGNAL -> raw.carMode = NightSignals.readCarMode(context)
            NightSource.MODE_LOCATION -> raw.locationNight = NightSignals.geofenceNight(context, settings)
            NightSource.MODE_AUTO -> {
                // 坐标只取一次：判定用的点与计算用的点必须是同一个，否则日志会与结果对不上
                // （原来这里分三次独立取坐标：usable / label / 一个构造期快照的 calculator，
                //   取到哪个点全凭运气，日志还会写着另一个）。也省掉每轮 new 一套 calculator。
                val ref = NightSignals.sunriseReference(context, settings)
                raw.locationUsable = ref != null
                raw.locationSource = ref?.toString() ?: "无可用坐标"
                // Decoupled from settings.nightMode so the app theme can use sunrise/sunset
                // even when the Android Auto night-mode is set to DAY/NIGHT/CAR_SIGNAL/etc.
                raw.sunsetNight = ref != null && NightMode.sunriseNightAt(ref.latitude, ref.longitude)
            }
        }

        val result = NightSource.decide(mode, raw)
        var isNight = result.isNight
        var why = result.why
        if (!result.known) {
            // 取不到值 → 按规则回退深色（用户口径：车载数据源没读数就默认深色）。
            // 不再退回框架昼夜位：那个位只是本机系统设置的回声，与用户选的来源无关，
            // 拿它兜底会让「深色模式」这个设置项看起来生效、实际一直跟着系统走。
            // 框架位仍写进日志做对照，便于判断"是不是真没有这个传感器"。
            isNight = NightSource.fallbackNight()
            why = result.why + " → 按规则回退" + (if (isNight) "深色" else "浅色") +
                    "（框架昼夜位=" + NightSignals.frameworkSourceLabel(context) + "，仅作对照）"
        }

        if (debounce) {
            if (pendingValue != isNight) {
                pendingValue = isNight
                pendingWhy = why
                handler.removeCallbacks(debounceRunnable)
                handler.postDelayed(debounceRunnable, 2000)
            }
        } else {
            handler.removeCallbacks(debounceRunnable)
            if (lastEmittedNight != isNight) {
                lastEmittedNight = isNight
                applyNightMode(isNight, why)
            }
        }
    }

    private fun applyNightMode(isNight: Boolean, why: String = "") {
        val mode = if (isNight) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        // INFO 级：DiAuto 报告只收 INFO 以上，应用主题这条链以前一行都不进报告，
        // 于是"深色模式没生效"在报告里完全看不到它到底算出了什么。
        AppLog.i("AppThemeManager: 应用主题=${if (isNight) "夜间" else "白天"}（$why）")
        AppCompatDelegate.setDefaultNightMode(mode)
        signalThemeChange()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_LIGHT) {
            val newLux = event.values[0]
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

    fun getCurrentLux(): Float = currentLux
    fun getCurrentBrightness(): Int = currentBrightness

    companion object {
        /** 光照首帧最多等几次（×{@link #LIGHT_WAIT_MS} ≈ 1.5 秒）；等满照常走回退深色。 */
        private const val LIGHT_WAIT_ATTEMPTS = 6
        private const val LIGHT_WAIT_MS = 250L

        val themeVersion = MutableLiveData<Int>()
        private var versionCounter = 0

        private fun signalThemeChange() {
            versionCounter++
            if (Looper.myLooper() == Looper.getMainLooper()) {
                themeVersion.value = versionCounter
            } else {
                themeVersion.postValue(versionCounter)
            }
        }

        fun signalVisualChange() {
            signalThemeChange()
        }

        fun applyStaticTheme(settings: Settings) {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                Handler(Looper.getMainLooper()).post {
                    applyStaticTheme(settings)
                }
                return
            }
            val mode = when (settings.appTheme) {
                Settings.AppTheme.AUTOMATIC -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                Settings.AppTheme.CLEAR -> AppCompatDelegate.MODE_NIGHT_NO
                Settings.AppTheme.DARK, Settings.AppTheme.EXTREME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
                else -> return
            }
            AppCompatDelegate.setDefaultNightMode(mode)
            signalThemeChange()
        }

        fun isStaticMode(theme: Settings.AppTheme): Boolean {
            return theme == Settings.AppTheme.AUTOMATIC ||
                    theme == Settings.AppTheme.CLEAR ||
                    theme == Settings.AppTheme.DARK ||
                    theme == Settings.AppTheme.EXTREME_DARK
        }

        /**
         * (Re)applies the app theme engine: runs the live manager for dynamic themes
         * (including Location by area), otherwise applies the static theme directly.
         * Call after any change to the app theme, the sunrise source, or the places.
         */
        fun reapply(context: Context, settings: Settings) {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                Handler(Looper.getMainLooper()).post {
                    reapply(context, settings)
                }
                return
            }
            com.andrerinas.openheadunit.App.appThemeManager?.stop()
            com.andrerinas.openheadunit.App.appThemeManager = null
            if (!isStaticMode(settings.appTheme)) {
                val manager = AppThemeManager(context.applicationContext, settings)
                com.andrerinas.openheadunit.App.appThemeManager = manager
                manager.start()
            } else {
                applyStaticTheme(settings)
            }
        }
    }
}
