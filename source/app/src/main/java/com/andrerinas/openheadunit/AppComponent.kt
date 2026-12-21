package com.andrerinas.openheadunit

import android.app.NotificationManager
import android.content.Context
import android.net.wifi.WifiManager
import com.andrerinas.openheadunit.connection.CheryCanKeyBridge
import com.andrerinas.openheadunit.connection.CommManager
import com.andrerinas.openheadunit.connection.IcocaBridge
import com.andrerinas.openheadunit.connection.SteeringWheelKeyForwarder
import com.andrerinas.openheadunit.utils.SUExecutor
import com.andrerinas.openheadunit.utils.Settings

class AppComponent(private val app: App) {

    val settings = Settings(app)

    val notificationManager: NotificationManager
        get() = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val wifiManager: WifiManager
        get() = app.getSystemService(Context.WIFI_SERVICE) as WifiManager

    /**
     * ICCOA-only CommManager: key return channel + connection-state shell. The AA
     * transport/decoders it used to own are gone, so it no longer takes decoders.
     */
    val commManager = CommManager(app, settings)

    /**
     * QPlay's ICCOA CarLink (Xiaomi CarWith) link. Process-scoped: the SDK must be initialised
     * once per process, so this bridge outlives any single activity and is the single owner of the
     * [com.qplay.app.IccoaManager] instance.
     */
    val icocaBridge = IcocaBridge(app)

    /**
     * iCAR03 方控：投屏期间接管方向盘媒体键并转发到手机（MediaSession 通道）。
     * 进程级单例——跟随 [icocaBridge] 的连接状态自动起停，设置保存后由 SettingsFragment
     * 调 refresh() 即时生效。
     */
    val steeringWheelKeyForwarder = SteeringWheelKeyForwarder(app, icocaBridge, commManager, settings)

    /**
     * iCAR03 方控（真通道）：WeCar ROM 的方控按键走奇瑞 CAN 服务，不经 Android 媒体键体系。
     * 绑定 `com.chery.virtualcarservice` 订阅属性 551，再转发给手机。与上面那条 MediaSession
     * 通道并存：本机实测 MediaSession 收不到按键，它只作其它 ROM 的兜底。
     */
    val cheryCanKeyBridge = CheryCanKeyBridge(app, icocaBridge, commManager, settings)

    val suExecutor = SUExecutor()
}
