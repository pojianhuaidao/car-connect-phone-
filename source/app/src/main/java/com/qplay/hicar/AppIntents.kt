package com.qplay.hicar

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.andrerinas.openheadunit.main.MainActivity

internal object AppIntents {
    /** 打开首页（通知、系统 VPN 设置里点本连接时用）。 */
    fun openApp(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        return PendingIntent.getActivity(context, 0, intent, flags)
    }
}
