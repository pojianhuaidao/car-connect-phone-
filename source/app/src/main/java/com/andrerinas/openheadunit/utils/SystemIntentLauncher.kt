package com.andrerinas.openheadunit.utils

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.andrerinas.openheadunit.R

/**
 * 打开系统设置页的统一入口（连接设置页、启动门禁共用）。
 *
 * <p><b>为什么不是裸 `startActivity`</b>：BYD 车机把设置挂在自家 `com.byd.carsettings` 上，
 * 直接从应用内拉起会被它自己的前台任务吞掉，用户看到的还是原来的界面。所以认到它就先把
 * 栈顶退到主屏（`CATEGORY_HOME`），再发目标 intent。
 *
 * <p>随后是三级回退：目标设置页 → 系统设置首页 → Toast 提示用户手动找。任何一级抛异常都
 * 不会向上传播 —— 这里只是「带路」，带不到路也不该让应用崩。
 */
object SystemIntentLauncher {

    private const val BYD_SETTINGS_PACKAGE = "com.byd.carsettings"

    fun open(context: Context, intent: Intent) {
        if (context.packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName == BYD_SETTINGS_PACKAGE) {
            runCatching { context.startActivity(launchable(context, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))) }
        }
        runCatching { context.startActivity(launchable(context, intent)) }.onFailure {
            // 全限定：同包里还有一个 com.andrerinas.openheadunit.utils.Settings，写了 import 会歧义。
            runCatching {
                context.startActivity(launchable(context, Intent(android.provider.Settings.ACTION_SETTINGS)))
            }.onFailure {
                Toast.makeText(context, R.string.setup_open_settings_manually, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Activity 上下文按原样启动；其它上下文（Service 等）必须补 NEW_TASK，否则直接抛异常。 */
    private fun launchable(context: Context, intent: Intent): Intent =
        if (context is Activity) intent else intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
