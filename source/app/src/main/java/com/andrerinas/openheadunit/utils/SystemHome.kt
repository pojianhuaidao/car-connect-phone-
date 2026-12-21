package com.andrerinas.openheadunit.utils

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * 「返回车机」—— 真的回到车机（车厂）的桌面，而不是停在 QPlay 自己的页面上。
 *
 * <p>原来这个按钮用的是 `Activity.moveTaskToBack(true)`：它只是把 QPlay 的任务挪到后台，
 * 露出「上一个是谁就显示谁」—— 如果 QPlay 是被自己的服务/开机广播拉起来的（开机自启、
 * 蓝牙/ WiFi 自启都很常见），任务栈里只有 QPlay，退到后台后用户看到的还是 QPlay 的
 * 上一个内部页面，或者干脆一片空白。用户的原话就是「返回车机按钮没真正返回系统主页面」。
 *
 * <p>正确做法是显式发一个 `ACTION_MAIN` + `CATEGORY_HOME` 的意图，让系统去找**默认桌面**。
 * 一个必须处理的边界：有些车机把第三方 App（甚至 QPlay 自己）设成了默认桌面 —— 这时
 * HOME 意图会解析回 QPlay，点了等于没动。所以先看解析结果，若指向自己就退回
 * `moveTaskToBack`，至少保证按钮不会「点了没反应」。
 */
object SystemHome {

    /**
     * Sends the user to the system launcher.
     *
     * @param context any context; an Activity is used for the fallback path.
     */
    fun go(context: Context) {
        val home = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val resolved = try {
            context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
        } catch (e: Exception) {
            AppLog.w("SystemHome: resolveActivity failed: ${e.message}")
            null
        }

        val target = resolved?.activityInfo?.packageName
        if (target == context.packageName) {
            // QPlay *is* the launcher here, so firing HOME would resolve right back into ourselves
            // and the button would look dead. Falling back instead.
            AppLog.i("SystemHome: HOME resolves to ourselves ($target) — falling back to moveTaskToBack")
            (context as? Activity)?.moveTaskToBack(true)
            return
        }
        if (target == null) {
            // 注意不要在这里直接 fallback：targetsdk 30+ 的包可见性会过滤未声明的包，解析为 null
            // 只说明「看不见」，不等于「没有桌面」。仍然发一次 HOME，让系统自己去找
            // （清单里已声明 HOME 意图的 <queries>，正常情况下这里不会为 null）。
            AppLog.i("SystemHome: resolveActivity(HOME) = null（可能被包可见性过滤）— sending it anyway")
        }

        try {
            AppLog.i("SystemHome: leaving to ${target ?: "the resolved home"}")
            context.startActivity(home)
        } catch (e: Exception) {
            AppLog.w("SystemHome: startActivity(HOME) failed: ${e.message}")
            (context as? Activity)?.moveTaskToBack(true)
        }
    }
}
