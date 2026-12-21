package com.andrerinas.openheadunit.main

import android.content.Context
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.Settings
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.qplay.app.DeviceDisplay
import com.qplay.app.ScreenSizePolicy

/**
 * 屏幕方向设置变更的统一落点 —— 设置页（[com.andrerinas.openheadunit.main.SettingsFragment]）
 * 与快捷设置（[QuickSettingsFragment]）共用，避免两处各写一遍还写不一致。
 *
 * **语义（0.1.14 起）**：方向设置**只作用于互联投屏的画布上报序**，不转 App 自身界面
 * （App 方向跟随系统）。因此这里只做两件事：
 *  1. 写设置并 commit；
 *  2. **按需**弹「需重新连接生效」。
 *
 * <p>第 2 条的两个前提（都与 ICCOA 的 init-once 架构有关，见
 * [com.qplay.app.IccoaManager.start] 的守门注释）：
 * <ul>
 *   <li>SDK 已初始化或链路已启动 —— 协商画布（UCarConfig 的 screen/video 尺寸）在本进程内
 *       已经定死，改方向不会重新协商；</li>
 *   <li>画布<b>上报序</b>真的变了 —— [ScreenSizePolicy.reported] 两相比较。横屏档内互切
 *       （跟随系统↔横屏且当前就是横窗口）不改变上报序，弹窗就是纯打扰。</li>
 * </ul>
 * 生效方式是**会话级**的：确定则立即断开并 deInit SDK，下一次建立连接就按新方向协商；
 * 取消则挂起，下一次断开（手动或异常）时自动补拆，重连同样生效。
 */
fun applyOrientationChange(
    activity: FragmentActivity,
    newOrientation: Settings.ScreenOrientation,
) {
    val settings = Settings(activity)
    val oldOrientation = settings.screenOrientation
    settings.screenOrientation = newOrientation
    settings.commit()

    maybePromptReconnect(activity, oldOrientation, newOrientation)
}

/** 当前设置值的显示名（归一到三档）。 */
internal fun Settings.ScreenOrientation.uiLabel(context: Context): String =
    context.getString(
        when (normalizeForUi()) {
            Settings.ScreenOrientation.SYSTEM -> R.string.orientation_system_default
            Settings.ScreenOrientation.LANDSCAPE -> R.string.orientation_landscape
            else -> R.string.orientation_portrait
        }
    )

private fun maybePromptReconnect(
    activity: FragmentActivity,
    oldOrientation: Settings.ScreenOrientation,
    newOrientation: Settings.ScreenOrientation,
) {
    if (oldOrientation == newOrientation) return
    val bridge = App.provide(activity).icocaBridge
    // 没投过屏：SDK 尚未初始化，下次连接自然按新方向协商，无需打扰。
    if (!bridge.isStarted && !bridge.isSdkInitialized()) return
    // 画布上报序没变（横屏档内互切等）→ 不需要重连，别打扰用户。
    val raw = DeviceDisplay.realSizePx(activity)
    val oldCanvas = ScreenSizePolicy.reported(raw[0], raw[1], oldOrientation.value)
    val newCanvas = ScreenSizePolicy.reported(raw[0], raw[1], newOrientation.value)
    if (oldCanvas.contentEquals(newCanvas)) return

    MaterialAlertDialogBuilder(activity, R.style.DarkAlertDialog)
        .setTitle(R.string.orient_reconnect_title)
        .setMessage(R.string.orient_reconnect_msg)
        .setPositiveButton(R.string.orient_reconnect_now) { _, _ ->
            // 立即断开 + deInit：下一次建立连接即按新画布协商。
            bridge.reinitForOrientation()
            Toast.makeText(
                activity, R.string.orient_reconnect_done, Toast.LENGTH_LONG
            ).show()
        }
        .setNegativeButton(R.string.orient_reconnect_later) { _, _ ->
            // 当前会话继续放；下一次断开时自动补拆 SDK，重连即新方向。
            bridge.markOrientationReinitPending()
        }
        .show()
}
