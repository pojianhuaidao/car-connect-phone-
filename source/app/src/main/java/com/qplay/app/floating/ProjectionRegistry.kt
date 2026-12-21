package com.qplay.app.floating

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.andrerinas.openheadunit.utils.AppLog

/**
 * 记住「最近一个投屏页」，供悬浮球长按直接拉回投屏。
 *
 * 内存值表示当前在前台的投屏页；SharedPreferences 是兜底：悬浮球服务被 ROM 杀掉重启后，
 * 内存没了，仍能按上次投屏页把用户送回去。Activity 销毁时只清内存、不清持久化值——
 * 用户从投屏下滑回桌面后，长按悬浮球要能回到刚才那块画面。
 */
object ProjectionRegistry {

    private const val TAG = "QPlay/ProjectionRegistry"
    private const val PREFS = "qplay_projection_registry"
    private const val KEY_LAST = "last_activity"

    @Volatile
    private var active: String? = null

    fun enter(activity: Activity) {
        val name = activity.javaClass.name
        active = name
        prefs(activity).edit().putString(KEY_LAST, name).apply()
    }

    fun leave(activity: Activity) {
        if (active == activity.javaClass.name) active = null
    }

    /** 把最近的投屏页拉回前台。@return true 表示真的拉起了一个页面。 */
    fun reopen(context: Context): Boolean {
        val name = active ?: prefs(context).getString(KEY_LAST, null)
        if (name.isNullOrBlank()) return false
        return try {
            val clazz = Class.forName(name)
            val intent = Intent(context, clazz).addFlags(
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NEW_TASK
            )
            context.startActivity(intent)
            AppLog.i("$TAG: reopen $name")
            true
        } catch (e: Throwable) {
            AppLog.w("$TAG: reopen failed ($name): ${e.message}")
            false
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
