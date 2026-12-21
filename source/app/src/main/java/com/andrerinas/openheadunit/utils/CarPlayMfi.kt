package com.andrerinas.openheadunit.utils

import android.content.Context
import com.shilapi.xcertplay.mfi.LocalMfiAuthenticationClient
import com.shilapi.xcertplay.mfi.MfiAuthenticator
import java.io.File

/**
 * MFi 软件认证器（2026-12-03）。
 *
 * ## 为什么需要它
 *
 * CarPlay 会话在 iAP2 / AirPlay 握手阶段会要求「配件」出示 Apple 签发的设备证书，并对
 * 手机下发的 32 字节 challenge 做 ECDSA-P256 签名。传统上这一步由 MFi 认证协处理器
 * （一颗只存了私钥的签名芯片）完成 —— 但芯片做的运算只是 `sign(privkey, digest)`，
 * **私钥一旦被提取出来，纯软件完全等价**。
 *
 * 这正是 CarMore / CarUp / CarMade 那些 9 MB 纯 APK 能做无线 CarPlay 的全部秘密：
 * APK 里塞一套从 Carlinkit 硬件盒子恢复出来的配件身份（certificate.p7b + identity.pk8），
 * 然后用 `NONEwithECDSA` 自己签名。这套实现来自 DiPlay / xcertplay（GPL-3.0）。
 *
 * ## 凭据从哪来
 *
 * `assets/offline-mfi/`：
 *   - `certificate.p7b`  607 B  PKCS#7 SignedData，内含一张 Apple 配件证书
 *                                （subject: O=Apple Inc., OU=Apple Accessories,
 *                                 CN=IPA_24ACBB48…, 有效期至 2049-12-31）
 *   - `identity.pk8`      67 B  PKCS#8 P-256 私钥（与上面证书配对）
 *
 * 首次使用时复制到 `noBackupFilesDir/offline-mfi/`（不进云备份），加载时自检
 * 「私钥与证书必须匹配、曲线必须是 secp256r1」，任何一项不符宁可失败也不硬跑。
 *
 * ## 注意
 *
 * 这是「借用的身份」，不是 QPlay 自己的 MFi 授权。自用没问题；对外分发或商用有风险，
 * 且 iOS 大版本改握手流程时可能失效，届时需要跟随上游更新协议栈。
 */
object CarPlayMfi {

    private const val ASSET_DIR = "offline-mfi"
    private const val FILE_CERT = "certificate.p7b"
    private const val FILE_KEY = "identity.pk8"

    data class Result(
        val ready: Boolean,
        val detail: String,
        val protocolMajor: Int = 0,
        val certificateBytes: Int = 0,
        val lastSignatureBytes: Int = 0,
    )

    @Volatile
    private var cached: Result? = null

    @Volatile
    private var authenticator: MfiAuthenticator? = null

    /** 已就绪的认证器；[prepare] 成功后可取。 */
    fun authenticatorOrNull(): MfiAuthenticator? = authenticator

    /**
     * 把 assets 里的凭据铺到私有目录并加载认证器。可重复调用（结果缓存）。
     *
     * @param force true = 丢掉缓存重新加载（换证书或排查时用）。
     */
    fun prepare(context: Context, force: Boolean = false): Result {
        cached?.let { if (!force) return it }
        val dir = File(context.noBackupFilesDir, ASSET_DIR)
        val result = try {
            if (!dir.isDirectory && !dir.mkdirs()) {
                return fail("无法创建 ${dir.absolutePath}")
            }
            copyAssetIfChanged(context, FILE_CERT, File(dir, FILE_CERT))
            copyAssetIfChanged(context, FILE_KEY, File(dir, FILE_KEY))

            var lastSig = 0
            val client = LocalMfiAuthenticationClient.load(dir) { size -> lastSig = size }
            authenticator = client
            Result(
                ready = true,
                // load() 内部已经用随机 challenge 自签过一次（私钥与证书配对 + P-256 曲线校验），
                // 走到这里就意味着「签名链路可用」。lastSig 只在真正给 iPhone 签名时才更新，
                // 不要在文案里展示它，否则永远显示 0 让人误以为没跑。
                detail = "软件认证器就绪（协议 v${client.protocolMajor()}，" +
                    "Apple 配件证书 ${client.readCertificate().size} B，自签校验通过）",
                protocolMajor = client.protocolMajor(),
                certificateBytes = client.readCertificate().size,
                lastSignatureBytes = lastSig,
            )
        } catch (t: Throwable) {
            // load() 内部会做「私钥与证书配对 + P-256 曲线」双重校验，失败必须如实报出来，
            // 不能悄悄降级 —— 认证器不合法时后面每一次握手都会被 iPhone 拒绝，症状是
            // 「连上了但一直停在 CarPlay 启动画面」，极难反查。
            authenticator = null
            fail("加载失败：${t.javaClass.simpleName}: ${t.message}")
        }
        cached = result
        return result
    }

    private fun fail(msg: String) = Result(ready = false, detail = msg)

    private fun copyAssetIfChanged(context: Context, name: String, target: File) {
        val bytes = context.assets.open("$ASSET_DIR/$name").use { it.readBytes() }
        require(bytes.isNotEmpty()) { "asset $name 为空" }
        if (target.exists() && target.length() == bytes.size.toLong()) {
            // 大小一致就认为没变，省掉每次启动的重写（写文件会触发 SELinux 上下文重建）。
            return
        }
        target.outputStream().use { it.write(bytes) }
        // 只有本进程要读，收紧到 600。
        runCatching { target.setReadable(false, false); target.setReadable(true, true) }
    }
}
