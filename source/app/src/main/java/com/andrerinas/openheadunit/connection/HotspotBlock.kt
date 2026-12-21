package com.andrerinas.openheadunit.connection

import com.qplay.app.HotspotState

/**
 * 车载热点模式下广播被拦下的原因。
 *
 * <p>为什么不用 [HotspotState]：拦截原因已经不止「热点开没开」——2026-12-05 起还要区分
 * 「热点凭据没配置」。凭据缺失时若硬报「热点未开启」，用户会去系统设置里反复开关热点，
 * 永远修不好；界面必须能按原因给出不同的引导。
 */
sealed interface HotspotBlock {
    /** 热点开关处于关闭（或探测不可信）。 */
    data object Off : HotspotBlock

    /** 读不到热点状态（ROM 反射 / 粘性广播都失败）。 */
    data object Unknown : HotspotBlock

    /** 车载热点模式，但连接设置里的热点名称/密码没填或格式不合法。 */
    data object Credentials : HotspotBlock
}
