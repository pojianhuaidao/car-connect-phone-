package com.qplay.hicar

import android.Manifest
import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.R
import io.github.gcbond.openhc.platform.log.Log

/**
 * HiCar 有线投屏的前台服务：用户要求连接期间留在前台，切后台也不断。
 * 连接由 [ConnectionController] 调度，这里只管前台状态与通知。
 */
class ConnectionService : Service() {

    private lateinit var controller: ConnectionController
    private var inForeground = false
    private var lastStartId = 0
    private var leaving = false
    private var lastNotification: NotificationContent? = null

    private val listener = ConnectionController.HostListener { onControllerChanged() }

    override fun onCreate() {
        super.onCreate()
        controller = HiCarHost.controller(this)
        controller.addHostListener(listener)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        leaving = false
        if (!enterForeground()) return START_NOT_STICKY
        if (!controller.wantsForeground) leave()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (::controller.isInitialized) {
            controller.removeHostListener(listener)
            if (inForeground) controller.serviceInForeground = false
            if (!leaving) controller.onServiceDestroyed()
        }
        super.onDestroy()
    }

    private fun enterForeground(): Boolean {
        val content = NotificationContent.of(controller.state.value)
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, build(content), foregroundType())
            inForeground = true
            controller.serviceInForeground = true
            lastNotification = content
            true
        } catch (e: RuntimeException) {
            Log.e(TAG, "进不了前台", e)
            controller.onServiceStartFailed("${e.javaClass.simpleName}：${e.message}")
            leaving = true
            stopSelf(lastStartId)
            false
        }
    }

    private fun onControllerChanged() {
        if (!controller.wantsForeground) {
            leave()
            return
        }
        if (!inForeground) return
        val content = NotificationContent.of(controller.state.value)
        if (content == lastNotification) return
        lastNotification = content
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
            try {
                NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, build(content))
            } catch (e: SecurityException) {
                Log.w(TAG, "更新通知失败：${e.message}")
            }
        }
    }

    private fun leave() {
        if (leaving) return
        leaving = true
        if (inForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            inForeground = false
            controller.serviceInForeground = false
        }
        stopSelf(lastStartId)
    }

    private fun createChannel() {
        val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName("HiCar 连接")
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(this).createNotificationChannel(channel)
    }

    private fun build(content: NotificationContent): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_aa)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setContentIntent(AppIntents.openApp(this))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    private fun foregroundType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0

    private data class NotificationContent(val title: String, val text: String) {
        companion object {
            fun of(state: ConnectionUiState): NotificationContent = when (state.phase) {
                Phase.PROJECTING -> NotificationContent("HiCar 投屏中", "手机画面正在投到车机")
                Phase.PAIRING -> NotificationContent("HiCar 连接", "请在手机上输入连接码")
                Phase.CONFIRM_ON_PHONE, Phase.CONNECTING, Phase.WAITING_USB_PERMISSION, Phase.USB_DEBUGGING_ON ->
                    NotificationContent("HiCar 连接", "正在与手机建立连接")
                Phase.REPLUG_REQUIRED -> NotificationContent("HiCar 等待", "请拔线等 5 秒再插")
                Phase.STOPPING -> NotificationContent("HiCar 等待", "正在断开")
                Phase.IDLE, Phase.PREPARING, Phase.WAITING_FOR_PHONE ->
                    NotificationContent("HiCar 等待", "请用 USB 线连接手机")
            }
        }
    }

    private companion object {
        const val TAG = "QPlay-HiCar"
        const val CHANNEL_ID = "hicar_connection"
        const val NOTIFICATION_ID = 71
    }
}
