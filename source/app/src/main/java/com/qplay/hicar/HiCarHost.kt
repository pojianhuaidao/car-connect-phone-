package com.qplay.hicar

import android.content.Context

/**
 * 进程内唯一的 HiCar 连接调度器（对应 OpenHC 的 `OpenHcApp.connection`）。
 *
 * 真正的实例挂在 [HiCarApp] 上，这里只做取用；万一进程里没有用到自定义 Application（单元测试等），
 * 退化成懒加载的单例。
 */
object HiCarHost {
    @Volatile
    private var fallback: ConnectionController? = null

    fun controller(context: Context): ConnectionController {
        val app = context.applicationContext
        if (app is HiCarApp) return app.connection
        return fallback ?: synchronized(this) {
            fallback ?: ConnectionController(app).also { fallback = it }
        }
    }

    fun peek(): ConnectionController? = fallback
}
