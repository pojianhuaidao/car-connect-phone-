package com.andrerinas.openheadunit.carlife

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.util.Log
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CarLife 车机端「主动扫描」兜底（2026-12-03）。
 *
 * 背景：百度 Apollo CarLife-Android-Vehicle SDK 的无线发现是**纯被动等 UDP 7999 广播**
 * （[com.baidu.carlifevehicle.connect.WifiConnectManager] 里 mSocket.receive 死等）。
 * 但新版手机端车联 App（OPPO Car+ / 小米 CarWith / vivo Jovi / 荣耀车联，均走百度
 * CarLife+ 通道）的连接模型是**手机端开 7240 端口监听，车机端主动连过去**——压根不发
 * 7999 广播。参考实现 taksssss/carone 完全不等广播，靠扫 /24 网段的 7240 命中对端。
 *
 * 本类补上这条缺失的路：扫描「网关 + 本机各网卡所在 /24」的 7240 端口，命中后回调
 * [onFound] 让 [CarLifeManager] 按 SDK 自己的路径（设 SERVER_WIFI_URL → startAllConnectSocket）
 * 建六条 TCP。与 SDK 原有的广播监听**并存**，哪条先命中走哪条，互不干扰。
 */
class CarLifePeerScanner(
    private val context: Context,
    private val port: Int,
    private val onFound: (String) -> Unit,
) {
    companion object {
        private const val TAG = "CarLifePeerScanner"
        /** 单次 connect 探针超时：够本地链路判活，又不拖慢整轮扫描。 */
        private const val CONNECT_TIMEOUT_MS = 260
        private const val THREADS = 48
        /** 一轮没命中后的重扫间隔：手机端开端口往往比车机慢（用户还要在 App 里点一下）。 */
        private const val RESCAN_INTERVAL_MS = 2_000L
    }

    private val running = AtomicBoolean(false)
    private var worker: Thread? = null

    /**
     * ★ 2026-12-03 修复「命中一次就永久停」：之前 found=true 后 while 直接退出，
     * 手机换个 IP / 断开重连就再也扫不到。现在改成**持续重扫直到 stop()**，
     * 命中去重交给 [CarLifeManager.onPeerFound] 里的 isConnecting/isConnected 幂等检查，
     * 因此同一台手机每轮重复命中也是安全的（会 skip），而手机重开端口后能被立刻抓到。
     */
    fun start() {
        if (!running.compareAndSet(false, true)) return
        worker = Thread(
            {
                try {
                    var round = 0
                    while (running.get()) {
                        round++
                        // 每轮内部对本轮已命中的 IP 去重，避免同一轮 48 线程重复回调。
                        val reportedThisRound = java.util.Collections.newSetFromMap(
                            java.util.concurrent.ConcurrentHashMap<String, Boolean>()
                        )
                        val candidates = buildCandidates()
                        if (round == 1) {
                            Log.i(TAG, "scan start: ${candidates.size} candidate(s), port=$port")
                        }
                        val pool = Executors.newFixedThreadPool(THREADS)
                        try {
                            for (ip in candidates) {
                                if (!running.get()) break
                                pool.submit {
                                    if (!running.get()) return@submit
                                    if (probe(ip) && reportedThisRound.add(ip)) {
                                        Log.i(TAG, "peer found: $ip:$port (round $round)")
                                        onFound(ip)
                                    }
                                }
                            }
                            pool.shutdown()
                            // 最坏情况：candidates/THREADS 批 × CONNECT_TIMEOUT_MS，再留点余量。
                            pool.awaitTermination(10, TimeUnit.SECONDS)
                        } finally {
                            pool.shutdownNow()
                        }
                        if (running.get()) {
                            if (round == 1 || round % 10 == 0) {
                                Log.i(TAG, "scan round $round: ${reportedThisRound.size} peer(s) hit, still watching")
                            }
                            Thread.sleep(RESCAN_INTERVAL_MS)
                        }
                    }
                    Log.i(TAG, "scan stopped after $round round(s)")
                } catch (t: Throwable) {
                    Log.w(TAG, "scan failed: ${t.message}", t)
                } finally {
                    running.set(false)
                }
            },
            "carlife-peer-scan",
        ).also {
            it.isDaemon = true
            it.start()
        }
    }

    /** 停止扫描（不打断已经在跑的 connect 探针，但它们会被 running 标志挡住不再回调）。 */
    fun stop() {
        running.set(false)
    }

    /** 候选 IP：网关优先（车机连手机热点时对端即网关），其次本机各网卡所在 /24 全段。 */
    private fun buildCandidates(): List<String> {
        val out = LinkedHashSet<String>()

        // 1) 当前网络的网关——车机连手机热点时，网关就是那台手机，一击命中。
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.activeNetwork?.let { net ->
                (cm.getLinkProperties(net) as LinkProperties?)?.routes?.forEach { route ->
                    val gw = route.gateway?.hostAddress
                    if (!gw.isNullOrBlank() && gw != "0.0.0.0") out += gw
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "gateway read failed: ${t.message}")
        }

        // 2) 本机所有上行 IPv4 网卡的 /24。P2P 段（192.168.49.x）也会被枚举到。
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val ni = ifaces.nextElement()
                if (!ni.isUp || ni.isLoopback || ni.isVirtual) continue
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr !is Inet4Address || addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                    val ip = addr.hostAddress ?: continue
                    val prefix = ip.substringBeforeLast('.')
                    if (prefix == ip) continue
                    for (i in 1..254) out += "$prefix.$i"
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "iface enum failed: ${t.message}")
        }

        out.remove("0.0.0.0")
        return out.toList()
    }

    /** TCP connect 探针：端口有人 listen 即命中，随即断开，真正握手交给 SDK 的 socket 线程。 */
    private fun probe(ip: String): Boolean {
        var socket: Socket? = null
        return try {
            socket = Socket()
            socket.connect(InetSocketAddress(ip, port), CONNECT_TIMEOUT_MS)
            true
        } catch (t: Throwable) {
            false
        } finally {
            runCatching { socket?.close() }
        }
    }
}
