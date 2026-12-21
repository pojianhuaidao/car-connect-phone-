package com.qplay.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [FallbackRescuePolicy] 分支口径：兜底自救只救「SDK 没起来」，不救「门禁主动拦下」。
 *
 * 每条都对应 2026-11-06 18:43 那次现场的一个环节，防止 5 秒计时器再次把
 * 「等用户点连接」误判成「SDK 故障」而发出没有 GATT 承接的传统广播。
 */
class FallbackRescuePolicyTest {

    @Test
    fun `sdk init never came back - rescue with a legacy advertisement`() {
        assertEquals(
            FallbackRescueDecision.RESCUE,
            FallbackRescuePolicy.decide(sdkReady = false, advertiseAttempted = false, fallbackRunning = false)
        )
    }

    @Test
    fun `sdk ready but hotspot gate blocked the advertise - never rescue`() {
        // 本次失败的根因：18:43:05 被拦、18:43:09 热点打开、18:43:10 计时器到点。
        // SDK 好着，只是人在等用户点「连接」，发兜底广播只会引来六轮连上即断。
        assertEquals(
            FallbackRescueDecision.SKIP_GATE_BLOCKED,
            FallbackRescuePolicy.decide(sdkReady = true, advertiseAttempted = false, fallbackRunning = false)
        )
    }

    @Test
    fun `sdk already advertised - the 800ms parallel task owns the fallback`() {
        assertEquals(
            FallbackRescueDecision.SKIP_SDK_ADVERTISING,
            FallbackRescuePolicy.decide(sdkReady = true, advertiseAttempted = true, fallbackRunning = false)
        )
        assertEquals(
            FallbackRescueDecision.SKIP_SDK_ADVERTISING,
            FallbackRescuePolicy.decide(sdkReady = false, advertiseAttempted = true, fallbackRunning = false)
        )
    }

    @Test
    fun `an already running fallback wins over every other branch`() {
        // 重复 start() 会换掉广播序列号，ICCOA 把它当配对会话号 —— 手机会重置握手。
        assertEquals(
            FallbackRescueDecision.SKIP_ALREADY_RUNNING,
            FallbackRescuePolicy.decide(sdkReady = false, advertiseAttempted = false, fallbackRunning = true)
        )
        assertEquals(
            FallbackRescueDecision.SKIP_ALREADY_RUNNING,
            FallbackRescuePolicy.decide(sdkReady = true, advertiseAttempted = true, fallbackRunning = true)
        )
    }

    @Test
    fun `the exact 18-43 timeline - blocked then hotspot opened then user restarted`() {
        // 1) 启动瞬间热点 DISABLED：SDK init 还没回来，计时器也还没到点，不存在自救决定。
        // 2) onInitSuccess 回来、doAdvertise 被拦：sdkReady=true / 未广播 → 不救。
        val afterGateBlocked = FallbackRescuePolicy.decide(
            sdkReady = true, advertiseAttempted = false, fallbackRunning = false
        )
        assertEquals(FallbackRescueDecision.SKIP_GATE_BLOCKED, afterGateBlocked)
        // 3) 用户点「连接」→ reAdvertise → startAdvertise() 成功：SDK 广播已授权。
        val afterUserConnect = FallbackRescuePolicy.decide(
            sdkReady = true, advertiseAttempted = true, fallbackRunning = true
        )
        assertEquals(FallbackRescueDecision.SKIP_ALREADY_RUNNING, afterUserConnect)
    }
}
