package com.andrerinas.openheadunit.utils

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.andrerinas.openheadunit.BuildConfig
import com.andrerinas.openheadunit.IShizuku
import com.topjohnwu.superuser.Shell
import rikka.shizuku.Shizuku

class SUExecutor {

    private val all: Collection<SUImplementation> = buildList {
        // libsu min sdk
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT)
            add(RootImpl())

        // Shizuku min sdk
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            add(ShizukuImpl())
    }

    private var registered: Boolean = false
    private var active: SUImplementation? = null
    private var checkedPermissionOnBoot = false

    fun register() {
        if (registered)
            return

        registered = true
        all.forEach { it.register() }
    }

    fun unregister() {
        if (!registered)
            return

        registered = false
        all.forEach { it.unregister() }
    }

    // don't keep nagging if multiple services request on boot
    fun checkPermissionOnBoot() {
        if (checkedPermissionOnBoot)
            return

        checkPermission()
        checkedPermissionOnBoot = true
    }

    fun checkPermission(): Boolean {
        testRegistered()

        // check if on main thread (otherwise permission request dialog doesn't appear)
        if (Looper.myLooper() != Looper.getMainLooper())
            throw IllegalStateException("#checkPermission must be called on main thread")

        for (impl in all) {
            if (!impl.checkPermission())
                continue

            // permission granted!
            Log.i("SUExecutor", "SU granted by ${impl.name}")
            active = impl
            return true
        }

        // nobody granted
        Log.i("SUExecutor", "SU not granted")

        active = null
        return false
    }

    fun setProp(key: String, value: String): Boolean {
        testRegistered()

        if (active == null) {
            Log.w("SUExecutor", "#setProp failed: Not active")
            return false
        }

        val exitCode = active?.runShell("setprop $key $value") ?: -1
        return exitCode == 0
    }

    /** 是否已有可用的提权通道（root 或 Shizuku 已授权）。 */
    fun hasPrivilegedAccess(): Boolean = registered && active != null

    /** 当前提权通道名（"Root" / "Shizuku"）；无则 null。 */
    fun activeName(): String? = active?.name

    /** 执行命令并拿回退出码与输出（在线更新安装要解析 pm 的 Success/Failure 输出）。 */
    fun execShell(cmd: String): ShellResult {
        testRegistered()
        return active?.execShell(cmd) ?: ShellResult(-1, "SUExecutor not active")
    }

    private fun testRegistered() {
        if (!registered)
            throw IllegalStateException("SUExecutor not registered")
    }

    /** 命令执行结果：退出码 + 合并输出。 */
    data class ShellResult(val exitCode: Int, val output: String) {
        companion object {
            /**
             * 解析 Shizuku 侧约定格式：第一行 `exit=<code>`，其余为合并输出。
             * （AIDL 只有单个 String 返回，退出码与输出打包在一起。）
             */
            fun parse(raw: String): ShellResult {
                if (raw.isEmpty()) return ShellResult(-1, "")
                val nl = raw.indexOf('\n')
                if (nl < 0) return ShellResult(raw.toIntOrNull() ?: -1, "")
                val code = raw.substring(0, nl).removePrefix("exit=").trim().toIntOrNull() ?: -1
                return ShellResult(code, raw.substring(nl + 1))
            }
        }
    }


    private interface SUImplementation {

        val name: String

        fun register()

        fun unregister()

        fun checkPermission(): Boolean

        fun runShell(cmd: String): Int

        /** 执行命令并拿回退出码与输出；默认由 runShell 退化为仅退出码。 */
        fun execShell(cmd: String): ShellResult = ShellResult(runShell(cmd), "")
    }

    private class RootImpl : SUImplementation {

        override val name = "Root"

        override fun register() {
        }

        override fun unregister() {
        }

        override fun checkPermission(): Boolean {
            if (Shell.isAppGrantedRoot() == true)
                return true

            return Shell.cmd("id").exec().isSuccess // prompt for root permission
        }

        override fun runShell(cmd: String): Int {
            return execShell(cmd).exitCode
        }

        override fun execShell(cmd: String): ShellResult {
            return try {
                val result = Shell.getShell()
                    .newJob()
                    .add(cmd)
                    .exec()

                ShellResult(result.code, (result.out + result.err).joinToString("\n"))
            } catch (e: Exception) {
                Log.e("SUExecutor", "#execShell failed", e)
                ShellResult(-1, "")
            }
        }
    }

    private class ShizukuImpl : SUImplementation, Shizuku.OnRequestPermissionResultListener {

        override val name = "Shizuku"

        var hasPermission: Boolean = false
        val connection = ShizukuServiceConnection()

        private fun isShizukuGranted(): Boolean {
            return try {
                Shizuku.pingBinder() &&
                    Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED &&
                    !Shizuku.isPreV11()
            } catch (_: Throwable) {
                false
            }
        }

        override fun register() {
            try {
                Shizuku.addRequestPermissionResultListener(this)
            } catch (e: Throwable) {
                Log.w("SUExecutor", "Failed to add Shizuku permission listener: ${e.message}")
            }
            if (isShizukuGranted()) {
                this.hasPermission = true
                this.connection.bind()
            }
        }

        override fun unregister() {
            try {
                Shizuku.removeRequestPermissionResultListener(this)
            } catch (e: Throwable) { }
        }

        override fun checkPermission(): Boolean {
            if (isShizukuGranted()) {
                if (!this.hasPermission) {
                    this.hasPermission = true
                    this.connection.bind()
                }
            } else {
                this.hasPermission = false
            }
            return this.hasPermission
        }

        override fun runShell(cmd: String): Int {
            return execShell(cmd).exitCode
        }

        override fun execShell(cmd: String): ShellResult {
            return try {
                if (this.connection.service == null) {
                    Log.w("SUExecutor", "#execShell failed: Shizuku service not connected")
                    return ShellResult(-1, "Shizuku service not connected")
                }

                ShellResult.parse(this.connection.service!!.execShell(cmd))
            } catch (e: Exception) {
                Log.e("SUExecutor", "#execShell failed", e)
                ShellResult(-1, "")
            }
        }

        override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
            this.hasPermission = isShizukuGranted()

            if (this.hasPermission)
                this.connection.bind()
            else
                this.connection.unbind()
        }


        private class PrivilegedService : IShizuku.Stub() {

            override fun execShell(command: String): String {
                return try {
                    // redirectErrorStream：先读满 stdout 再读 stderr 会在输出量大时死锁
                    val process = ProcessBuilder("sh", "-c", command)
                        .redirectErrorStream(true)
                        .start()
                    val output = process.inputStream.bufferedReader().use { it.readText() }
                    val code = process.waitFor()
                    buildString {
                        append("exit=").append(code)
                        if (output.isNotEmpty()) {
                            append('\n').append(output)
                        }
                    }
                } catch (e: Exception) {
                    "exit=-1\n${e.javaClass.simpleName}: ${e.message}"
                }
            }
        }

        private inner class ShizukuServiceConnection : ServiceConnection {

            private val args by lazy {
                Shizuku.UserServiceArgs(
                    ComponentName(
                        BuildConfig.APPLICATION_ID,
                        PrivilegedService::class.java.name,
                    ),
                )
                    .daemon(false)
                    .processNameSuffix("privileged_service")
            }

            private var isBound: Boolean = false
            var service: IShizuku? = null

            override fun onServiceConnected(p0: ComponentName?, service: IBinder?) {
                this.service = IShizuku.Stub.asInterface(service)
            }

            override fun onServiceDisconnected(p0: ComponentName?) {
                this.service = null
            }

            fun bind() {
                if (isBound || !hasPermission)
                    return

                isBound = true
                Shizuku.bindUserService(args, this)
            }

            fun unbind() {
                if (!isBound)
                    return

                isBound = false
                service = null
                Shizuku.unbindUserService(args, this, true)
            }
        }
    }
}
