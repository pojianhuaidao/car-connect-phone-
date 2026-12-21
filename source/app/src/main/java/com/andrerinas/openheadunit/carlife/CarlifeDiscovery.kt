package com.andrerinas.openheadunit.carlife

import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CarLife+ 发现层（车机侧，2026-12-03）。
 *
 * 协议（来自 OpenXPlay / CarWithin 逆向记录 + 百度老 SDK 行为）：
 *   1. 手机每 2 秒往 UDP 7999 发 1 字节 beacon ——「One byte to UDP 7999 makes a listening
 *      head unit connect back」。车机收到就连回手机的 7240（carone 模式）。
 *   2. 车机可往手机的 UDP 8999 发含 "carlifehost" 的查询 —— 手机回
 *      {"carlifehost":"carlife","status":"ready"}（部分实现还会主动连车机 7240）。
 *   3. 手机也可能自己扫网段连车机的 7240（MD-Lib 模式）——由 acceptAll 覆盖。
 *
 * 之前 1/2 都没做：UDP 7999 监听只有老 SDK 的 WifiConnectManager 在管，而它在这台
 * 车机上 bind 失败（"WifiConnectManager create fail"），手机 beacon 没人收 →
 * 手机端显示「未找到车联设备」。更糟的是它的接收回调走老协议建链，失败后触发
 * stopConnectThread → AOAConnectManager.uninit() → resetUsb() 写 USB_RESET，
 * 把 USB 上的手机直接踢下线（实测 DETACH/ATTACH 循环）。
 *
 * 日志一律 Log.e：这台车机的 logd 只放行 E 级，Log.i 整段消失。
 */
internal class CarlifeDiscovery(
    private val onPhone: (ip: String, via: String) -> Unit,
) {
    private val running = AtomicBoolean(false)
    private var beaconThread: Thread? = null
    private var queryThread: Thread? = null

    @Volatile
    private var beaconSocket: DatagramSocket? = null

    @Volatile
    private var querySocket: DatagramSocket? = null

    private val lastReported = HashMap<String, Long>()

    fun start() {
        if (!running.compareAndSet(false, true)) {
            return
        }
        startBeaconListener()
        startQuerySender()
    }

    fun stop() {
        running.set(false)
        runCatching { beaconSocket?.close() }
        runCatching { querySocket?.close() }
        beaconSocket = null
        querySocket = null
    }

    /** 手机每 2 秒往 7999 发 1 字节 beacon —— 收到任意 UDP 包即拿到手机 IP。 */
    private fun startBeaconListener() {
        beaconThread = Thread({
            var attempt = 0
            while (running.get()) {
                try {
                    val s = DatagramSocket(null).apply {
                        reuseAddress = true
                        bind(InetSocketAddress("0.0.0.0", BEACON_PORT))
                        soTimeout = 1000
                    }
                    beaconSocket = s
                    attempt = 0
                    Log.e(TAG, "UDP $BEACON_PORT beacon listener bound")
                    val buf = ByteArray(2048)
                    while (running.get()) {
                        try {
                            val p = DatagramPacket(buf, buf.size)
                            s.receive(p)
                            val ip = p.address?.hostAddress ?: continue
                            Log.e(TAG, "beacon from $ip (${p.length}B)")
                            report(ip, "beacon$BEACON_PORT")
                        } catch (_: SocketTimeoutException) {
                            // 轮询窗口到点，继续守。
                        }
                    }
                } catch (t: Throwable) {
                    attempt++
                    // bind 可能被瞬时占用（车机 OEM 服务偶发占 7999），退避重试不放弃。
                    Log.e(TAG, "UDP $BEACON_PORT listener failed (attempt $attempt): $t")
                    try {
                        Thread.sleep(2000L)
                    } catch (_: InterruptedException) {
                        break
                    }
                } finally {
                    runCatching { beaconSocket?.close() }
                    beaconSocket = null
                }
            }
        }, "carlife-discovery-7999").also {
            it.isDaemon = true
            it.start()
        }
    }

    /** 车机反查：往 UDP 8999 发 "carlifehost" 查询，手机回 ready 或主动连过来。 */
    private fun startQuerySender() {
        queryThread = Thread({
            try {
                val s = DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress("0.0.0.0", 0))
                    broadcast = true
                    soTimeout = 400
                }
                querySocket = s
                Log.e(TAG, "UDP $QUERY_PORT query sender ready")
                val payload = QUERY.toByteArray(Charsets.UTF_8)
                val rx = ByteArray(2048)
                while (running.get()) {
                    for (t in queryTargets()) {
                        try {
                            s.send(
                                DatagramPacket(
                                    payload, payload.size,
                                    java.net.InetAddress.getByName(t), QUERY_PORT,
                                ),
                            )
                        } catch (_: Throwable) {
                            // 单个目标发不出去不影响其余。
                        }
                    }
                    // 每轮发完查询后收 2 秒回包。
                    val deadline = System.currentTimeMillis() + 2000L
                    while (running.get() && System.currentTimeMillis() < deadline) {
                        try {
                            val p = DatagramPacket(rx, rx.size)
                            s.receive(p)
                            val ip = p.address?.hostAddress ?: continue
                            val text = String(p.data, 0, p.length, Charsets.UTF_8)
                            if (text.contains("carlifehost")) {
                                Log.e(TAG, "query reply from $ip: $text")
                                report(ip, "query$QUERY_PORT")
                            }
                        } catch (_: SocketTimeoutException) {
                            // 窗口到点，发下一轮。
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "UDP $QUERY_PORT query loop failed: $t")
            } finally {
                runCatching { querySocket?.close() }
                querySocket = null
            }
        }, "carlife-discovery-8999").also {
            it.isDaemon = true
            it.start()
        }
    }

    /**
     * 查询目标：全局广播 + 各网段定向广播 + 各 /24 全单播。
     * 手机端同款实现（CarWithin）就是逐地址单播扫的 —— 热点 AP 对广播的转发不确定，
     * 单播到手机（热点网关 / USB 网关）是最稳的一发。
     */
    private fun queryTargets(): List<String> {
        val out = LinkedHashSet<String>()
        out.add("255.255.255.255")
        try {
            val ifs = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (nif in ifs) {
                if (!nif.isUp || nif.isLoopback) {
                    continue
                }
                for (addr in nif.inetAddresses) {
                    if (addr !is Inet4Address || addr.isLoopbackAddress) {
                        continue
                    }
                    val b = addr.address
                    val a = b[0].toInt() and 0xff
                    val bb = b[1].toInt() and 0xff
                    val c = b[2].toInt() and 0xff
                    out.add("$a.$bb.$c.255")
                    for (i in 1..254) {
                        out.add("$a.$bb.$c.$i")
                    }
                }
            }
        } catch (_: Throwable) {
            // 网卡枚举失败就只用全局广播。
        }
        return out.toList()
    }

    /** 3 秒内同一 IP 只回调一次，避免 beacon 每 2 秒刷屏。 */
    private fun report(ip: String, via: String) {
        synchronized(lastReported) {
            val now = System.currentTimeMillis()
            val last = lastReported[ip] ?: 0L
            if (now - last < 3000L) {
                return
            }
            lastReported[ip] = now
        }
        Log.e(TAG, "phone discovered: $ip via $via")
        try {
            onPhone(ip, via)
        } catch (t: Throwable) {
            Log.e(TAG, "onPhone callback threw: $t")
        }
    }

    companion object {
        private const val TAG = "CarLifeDiscovery"
        private const val BEACON_PORT = 7999
        private const val QUERY_PORT = 8999

        /** 查询体：含 "carlifehost" 过手机的 guard；status≠ready 避免对端 relay 回弹。 */
        private const val QUERY = "{\"carlifehost\":\"carlife\",\"status\":\"query\"}"
    }
}
