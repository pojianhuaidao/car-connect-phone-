package com.andrerinas.openheadunit.main

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.aap.AapService
import com.andrerinas.openheadunit.carlife.CarLifeManager
import com.andrerinas.openheadunit.carlife.CarLifeProjectionActivity
import com.andrerinas.openheadunit.carplay.CarPlayRuntime
import com.andrerinas.openheadunit.connection.IcocaBridge
import com.andrerinas.openheadunit.icoca.IcocaProjectionActivity
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.OwnScreenStart
import com.andrerinas.openheadunit.utils.ProjectionMode
import com.andrerinas.openheadunit.utils.ScreenOrientationLock
import com.andrerinas.openheadunit.utils.Settings
import com.andrerinas.openheadunit.utils.SystemHome
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.button.MaterialButtonToggleGroup
import com.qplay.app.ApReusePrefs
import com.qplay.hicar.AppSettings
import com.qplay.hicar.AudioPreferences
import com.qplay.hicar.BluetoothAddressPolicy
import com.qplay.hicar.ConnectionService
import com.qplay.hicar.ConnectionUiState
import com.qplay.hicar.DeviceInfo
import com.qplay.hicar.HiCarActivity
import com.qplay.hicar.HiCarApp
import com.qplay.hicar.Phase
import com.qplay.hicar.WiredNetworkMode
import com.qplay.hicar.WiredNetworkPreferences
import com.qplay.hicar.WiredRoutePolicy
import com.qplay.hicar.WirelessPreferences
import com.qplay.hicar.wireless.WirelessNotice
import com.qplay.hicar.wireless.WirelessPermissions
import com.qplay.hicar.wireless.WirelessPhase
import com.qplay.hicar.wireless.WirelessService
import com.qplay.hicar.wireless.WirelessUiState
import io.github.gcbond.openhc.platform.net.VpnConsent
import io.github.gcbond.openhc.platform.media.AudioStreamChoice
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.launch

/**
 * The car's standby screen for QPlay.
 *
 * 结构（2026-12-03 重构）：
 *  · **一份布局**（`layout/fragment_home.xml`），横竖屏差异由 [applyResponsiveLayout] 在运行时决定。
 *    此前的 `layout-port/` 副本长期没跟上，竖屏下模式按钮与全部 Tab 在视图层级里根本不存在 ——
 *    那正是「代码里有、界面上没有」的根因。删掉副本后两者不可能再漂移。
 *  · **三种投屏模式各有自己的档位**：[applyModeVisibility] 决定显示哪些 Tab，
 *    [switchMode] 决定切过去时该起哪条链路（CarLink=ICCOA / CarLife=百度 AOA / CarPlay=无 MFi 硬件）。
 *  · 配对码的显隐完全由 [IcocaBridge.State.pinCode] 驱动（含 45 秒保留期），不再随阶段抖动。
 */
class HomeFragment : Fragment() {

    private val app get() = App.provide(requireContext())


    /** 当前投屏模式；[render] 据此决定哪些控件有意义。 */
    private var currentMode: ProjectionMode = ProjectionMode.CARLINK

    /** WLAN 直连连续 10003（P2P 建链失败）计数，达到阈值后建议切换车载热点（见 [onCarLinkConnectFailed]）。 */
    private var p2pBringupFailStreak = 0

    /** 「建议切换车载热点」弹窗本进程只弹一次的守卫；重启应用后重置（用户可能改了主意）。 */
    private var p2pSuggestionShown = false

    /** 上一枚已画到屏幕上的配对码，用于「只在真的变了才记日志」。 */
    private var lastShownPin: String? = null

    /**
     * onResume 兜底检查是否已经为「本次残留」记过日志。
     *
     * 残留（手机被上一次会话留在 AOA 配件模式）不是一次性事件：只要没拔插，每次回到首页都成立。
     * 没有这个标志就会每 1~2 秒刷一条警告，把真正有用的日志淹掉。设备消失（用户拔插）时复位。
     */
    private var aoaResidueLogged = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        inflater.inflate(R.layout.fragment_home, container, false)

    override fun onResume() {
        super.onResume()
        // WiFi 站点 IP 可能在设置页/系统设置里变化，回到首页刷新一次（iCAR03，2026-11-28）。
        updateIpAddress()
        // 回到首页时恢复上次停留的 Tab（用户 2026-12-05：之前默认跳回 CarPlay）。
        hicarSelected = WirelessPreferences(requireContext()).homeHiCarTab
        setupModeSelection()
        logAoaResidueIfAny()
    }

    /**
     * 兜底诊断（2026-12-03）：当前模式是 CarLife、CarLife 已经没有活跃会话，但车机 host 侧仍
     * 枚举得到 0x18D1 —— 说明上一次会话把手机留在了 AOA 配件模式（AOA 没有「主机让设备退出
     * 配件模式」的命令，只能拔插线或等手机侧约 60s 超时）。
     *
     * 这里只记日志、不弹 Toast：每次回首页都弹太吵，交互提示交给用户主动切模式时的延迟复查。
     * 同一次残留只记一条，避免刷屏；设备真的消失（拔插过）后复位，下次残留还能再记。
     */
    private fun logAoaResidueIfAny() {
        val residue = currentMode == ProjectionMode.CARLIFE &&
            !CarLifeManager.isSessionActive() &&
            ProjectionArbiter.accessoryStillAttached(requireContext())
        if (residue) {
            if (!aoaResidueLogged) {
                aoaResidueLogged = true
                AppLog.w(
                    "HomeFragment: CarLife 无活跃会话，但手机仍停在 AOA 配件模式（vid=0x18D1）——" +
                        "USB 配件会话被上次会话占着，需拔插一次数据线才能恢复"
                )
            }
        } else {
            aoaResidueLogged = false
        }
    }

    // ------------------------------------------------------------------
    // 响应式：一份布局，两种排布
    // ------------------------------------------------------------------

    /**
     * 竖屏 / 窄屏下把「左右并排」的两行降级成上下堆叠，并收一点留白与字号。
     *
     * 判据用 `screenWidthDp < 600`：车机横屏面板普遍 ≥ 960dp，手机竖屏 411dp（1080/2.625），
     * 两者不会误判。因为布局只有一份，这里只调 orientation 与 LayoutParams，
     * 不碰任何 id —— 也就不会出现「某个方向少几个控件」。
     */
    private fun applyResponsiveLayout(view: View) {
        val cfg = resources.configuration
        // 竖屏（含 720×1280 竖装车机）走单列堆叠；宽度 <600 的手机也走单列。
        val narrow = cfg.screenWidthDp < 600 || cfg.screenHeightDp > cfg.screenWidthDp
        val padH = dp(if (narrow) 18 else 24)
        val homeRoot = view.findViewById<View>(R.id.home_root)
        homeRoot?.layoutParams?.let { lp -> lp.height = if (narrow) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT }
        (homeRoot as? LinearLayout)?.setPadding(0, 0, 0, if (narrow) dp(18) else dp(20))
        view.findViewById<TextView>(R.id.pairing_code)?.setTextSize(
            TypedValue.COMPLEX_UNIT_SP, if (narrow) 30f else 34f
        )
        // 根布局统一负责页面 padding（宽屏 24/20，竖屏 18/14）
        (view as? ViewGroup)?.setPadding(padH, dp(if (narrow) 14 else 20), padH, 0)

        val left = view.findViewById<View>(R.id.left_col)
        val center = view.findViewById<View>(R.id.center_col)
        val right = view.findViewById<View>(R.id.info_row)
        val bento = view.findViewById<LinearLayout>(R.id.bento_row)
        if (bento != null) {
            bento.layoutParams.height = if (narrow) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
            bento.orientation = if (narrow) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        }
        if (narrow) {
            (left?.layoutParams as? LinearLayout.LayoutParams)?.apply { width = LinearLayout.LayoutParams.MATCH_PARENT; height = LinearLayout.LayoutParams.WRAP_CONTENT; weight = 0f; marginStart = 0; topMargin = 0 }
            (center?.layoutParams as? LinearLayout.LayoutParams)?.apply { width = LinearLayout.LayoutParams.MATCH_PARENT; height = LinearLayout.LayoutParams.WRAP_CONTENT; weight = 0f; marginStart = 0; topMargin = dp(12) }
            (right?.layoutParams as? LinearLayout.LayoutParams)?.apply { width = LinearLayout.LayoutParams.MATCH_PARENT; height = LinearLayout.LayoutParams.WRAP_CONTENT; weight = 0f; marginStart = 0; topMargin = dp(12) }
        } else {
            (left?.layoutParams as? LinearLayout.LayoutParams)?.apply { width = dp(272); height = LinearLayout.LayoutParams.MATCH_PARENT; weight = 0f; marginStart = 0; topMargin = 0 }
            (center?.layoutParams as? LinearLayout.LayoutParams)?.apply { width = 0; height = LinearLayout.LayoutParams.MATCH_PARENT; weight = 1f; marginStart = dp(14); topMargin = 0 }
            (right?.layoutParams as? LinearLayout.LayoutParams)?.apply { width = dp(300); height = LinearLayout.LayoutParams.MATCH_PARENT; weight = 0f; marginStart = dp(14); topMargin = 0 }
        }
        // 左栏：模式卡撑满列高（宽屏）或自然高度（窄屏）
        left?.let { col ->
            val modesCard = (col as? LinearLayout)?.getChildAt(0)
            modesCard?.layoutParams?.let { lp -> lp.height = if (narrow) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT }
            val group = view.findViewById<LinearLayout>(R.id.mode_toggle_group)
            group?.layoutParams?.let { lp ->
                lp.height = if (narrow) ViewGroup.LayoutParams.WRAP_CONTENT else 0
                (lp as? LinearLayout.LayoutParams)?.weight = if (narrow) 0f else 1f
            }
            if (group != null) {
                for (i in 0 until group.childCount) {
                    val child = group.getChildAt(i)
                    val lp = child.layoutParams as? LinearLayout.LayoutParams ?: continue
                    if (narrow) {
                        lp.width = LinearLayout.LayoutParams.MATCH_PARENT
                        lp.height = dp(78)
                        lp.weight = 0f
                    } else {
                        lp.width = LinearLayout.LayoutParams.MATCH_PARENT
                        lp.height = 0
                        lp.weight = 1f
                    }
                }
            }
        }
        // Hero 卡：宽屏 flex:1，窄屏自然高度
        center?.let { col ->
            val hero = (col as? LinearLayout)?.getChildAt(0)
            (hero?.layoutParams as? LinearLayout.LayoutParams)?.apply {
                if (narrow) { height = LinearLayout.LayoutParams.WRAP_CONTENT; weight = 0f } else { height = 0; weight = 1f }
            }
        }
        // 右栏指南卡：宽屏 flex:1，窄屏自然高度
        (view.findViewById<View>(R.id.guide_card)?.layoutParams as? LinearLayout.LayoutParams)?.apply {
            if (narrow) { height = LinearLayout.LayoutParams.WRAP_CONTENT; weight = 0f } else { height = 0; weight = 1f }
        }
        // 窄屏下收起顶栏标语，顶栏按钮只留图标（预览竖屏规则）
        val header = (view as? ViewGroup)?.getChildAt(0) as? LinearLayout
        header?.let { h ->
            val brandRow = h.getChildAt(0) as? LinearLayout
            brandRow?.let { br ->
                if (br.childCount > 3) br.getChildAt(3).visibility = if (narrow) View.GONE else View.VISIBLE
            }
            listOf(R.id.rotate_button, R.id.exit_button, R.id.settings_button).forEach { id ->
                view.findViewById<View>(id)?.let { btn ->
                    (btn as? TextView)?.let { t ->
                        t.text = if (narrow) "" else when (id) {
                            R.id.rotate_button -> getString(R.string.home_rotate_display)
                            R.id.exit_button -> getString(R.string.da_close)
                            else -> getString(R.string.da_settings)
                        }
                        t.setPadding(dp(if (narrow) 11 else 13), 0, dp(if (narrow) 11 else 13), 0)
                    }
                }
            }
        }
        // 「连接 / 画面」两卡：宽屏并排，窄屏堆叠
        view.findViewById<LinearLayout>(R.id.config_row)?.let { row ->
            val connect = row.findViewById<View>(R.id.card_connect)
            val display = row.findViewById<View>(R.id.card_display)
            if (narrow) {
                row.orientation = LinearLayout.VERTICAL
                listOf(connect, display).forEach { v ->
                    (v?.layoutParams as? LinearLayout.LayoutParams)?.apply {
                        width = LinearLayout.LayoutParams.MATCH_PARENT; height = LinearLayout.LayoutParams.WRAP_CONTENT; weight = 0f
                    }
                }
                (display?.layoutParams as? LinearLayout.LayoutParams)?.apply { marginStart = 0; topMargin = dp(12) }
            } else {
                row.orientation = LinearLayout.HORIZONTAL
                (connect?.layoutParams as? LinearLayout.LayoutParams)?.apply {
                    width = 0; height = LinearLayout.LayoutParams.MATCH_PARENT; weight = 1f; marginStart = 0; topMargin = 0
                }
                (display?.layoutParams as? LinearLayout.LayoutParams)?.apply {
                    width = 0; height = LinearLayout.LayoutParams.MATCH_PARENT; weight = 1f; marginStart = dp(14); topMargin = 0
                }
            }
        }
    }

    private fun buildModeCards(view: View) {
        val group = view.findViewById<LinearLayout>(R.id.mode_toggle_group) ?: return
        val inflater = LayoutInflater.from(requireContext())
        data class ModeSpec(val id: Int, val icon: Int, val title: Int, val sub: Int)
        val specs = listOf(
            ModeSpec(R.id.mode_carlink, R.drawable.ic_mode_cast, R.string.mode_carlink, R.string.mode_carlink_sub),
            ModeSpec(R.id.mode_carlife, R.drawable.ic_mode_phone, R.string.mode_carlife, R.string.mode_carlife_sub),
            ModeSpec(R.id.mode_hicar, R.drawable.ic_mode_car, R.string.mode_hicar, R.string.mode_hicar_sub),
            ModeSpec(R.id.mode_carplay, R.drawable.ic_mode_play, R.string.mode_carplay, R.string.mode_carplay_sub),
        )
        group.removeAllViews()
        specs.forEachIndexed { index, spec ->
            val item = inflater.inflate(R.layout.item_mode_card, group, false)
            item.id = spec.id
            item.findViewById<ImageView>(R.id.modeIcon).setImageResource(spec.icon)
            item.findViewById<TextView>(R.id.modeTitle).setText(spec.title)
            item.findViewById<TextView>(R.id.modeSub).setText(spec.sub)
            val lp = item.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            if (index > 0) lp.topMargin = dp(8)
            group.addView(item, lp)
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    // ------------------------------------------------------------------
    // 三模式选择
    // ------------------------------------------------------------------

    /** 三模式选择（CarLink / CarLife / CarPlay）：切换即持久化 + 换档位 + 起对应链路。 */
    private fun setupModeSelection() {
        currentMode = ProjectionMode.current(requireContext())
        updateModeHint(currentMode)
        // 2026-12-05：HiCar Tab 选中时只能亮 HiCar，不能因为 onResume 又把 CarPlay 点亮。
        if (hicarSelected) {
            highlightHiCarButton(true)
            applyHiCarVisibility()
        } else {
            highlightModeButton(currentMode)
            applyModeVisibility(currentMode)
        }
        // 必须重画一次：onCreateView 之后的第一次 render 发生在 onResume 之前，那时 currentMode
        // 还是默认值 CARLINK —— 只改高亮不重画的话，重启后会出现「模式按钮选的是 CarLife、
        // 状态和按钮却是 CarLink 的」，看起来就是「选中的模式没保存」。
        render(app.icocaBridge.state.value)

        view?.findViewById<View>(R.id.mode_carlink)?.setOnClickListener {
            switchMode(ProjectionMode.CARLINK)
        }
        view?.findViewById<View>(R.id.mode_carlife)?.setOnClickListener {
            switchMode(ProjectionMode.CARLIFE)
        }
        view?.findViewById<View>(R.id.mode_carplay)?.setOnClickListener {
            switchMode(ProjectionMode.CARPLAY)
        }
        // HiCar 是第三种连接方式的 Tab（2026-12-05）：
        // 选它不跳页，而是把连接设置（有线/无线、车机热点、频段、蓝牙地址）直接展开在首页，
        // 只有真正投屏时才进全屏页 —— 与 CarLink/CarPlay「首页配置 + 独立投屏页」保持一致。
        view?.findViewById<View>(R.id.mode_hicar)?.setOnClickListener {
            selectHiCar()
        }
        setupHicarPanel()
    }

    /** 是否选中了 HiCar Tab（它不属于 ProjectionMode，单独记）。 */
    private var hicarSelected = false

    /** 已经因为「投屏中」跳过一次全屏页，避免重复打开。 */
    private var hicarProjectionOpened = false

    /** 无线 HiCar 的运行时权限：齐了再真正开始。 */
    private val hicarPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.all { it }) {
            beginHiCarWireless()
        } else {
            Toast.makeText(requireContext(), "缺少权限，无法开始 HiCar 无线连接", Toast.LENGTH_LONG).show()
        }
    }

    /** 有线 HiCar 的 VPN 授权：在首页拉系统授权页，同意后直接建连，不再跳冗余配置页。 */
    private val hicarVpnLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            beginHiCarWired()
        } else {
            Toast.makeText(requireContext(), "未授予 VPN 权限，无法用数据线连接", Toast.LENGTH_LONG).show()
        }
    }

    private fun selectHiCar() {
        hicarSelected = true
        WirelessPreferences(requireContext()).homeHiCarTab = true
        // 严格互斥：进 HiCar tab 先停 CarLink（ICCOA）链路，否则手机端继续弹 CarWith 配对、
        // 占着蓝牙/Wi-Fi，用户看到的就是「点 HiCar 却唤醒了 CarLink」（2026-12-10 用户反馈）。
        if (app.icocaBridge.isStarted) {
            app.icocaBridge.disconnectSession()
            AppLog.i("HomeFragment: 进入 HiCar Tab —— 已停掉 CarLink(ICCOA) 链路")
        }
        // CarLife 有线同样独占 AOA；进入 HiCar 时不能只换界面而留下后台 USB 会话。
        if (CarLifeManager.isSessionActive() || CarLifeManager.state.value.connected) {
            runCatching { CarLifeManager.disconnect() }
            AppLog.i("HomeFragment: 进入 HiCar Tab —— 已停掉 CarLife 有线链路")
        }
        // 仅选择 CarLife 也会先占有仲裁租约；即使尚未打开投屏，进 HiCar 同样必须归还。
        ProjectionArbiter.release(ProjectionMode.CARLIFE)
        highlightHiCarButton(true)
        applyHiCarVisibility()
        refreshHicarOptions()
        // 每次进入 HiCar Tab 重新检测原车 HiCar（用户可能刚停用/恢复）。
        refreshNativeHiCarWarning()
        (requireActivity().application as? HiCarApp)?.let { renderHiCarInline(it.wireless.state.value) }
        AppLog.i("HomeFragment: HiCar tab selected")
    }

    /** HiCar Tab 的可见性收口：收起 CarLink 的档位字段，只显示 HiCar 面板。 */
    private fun applyHiCarVisibility() {
        val v = view ?: return
        v.findViewById<View>(R.id.block_link_mode)?.visibility = View.GONE
        v.findViewById<View>(R.id.carlink_wifi_tabs)?.visibility = View.GONE
        v.findViewById<View>(R.id.block_resolution)?.visibility = View.GONE
        v.findViewById<View>(R.id.block_fps)?.visibility = View.GONE
        v.findViewById<View>(R.id.block_cast_dpi)?.visibility = View.GONE
        v.findViewById<View>(R.id.block_carlink_band)?.visibility = View.GONE
        v.findViewById<View>(R.id.hotspot_notice)?.visibility = View.GONE
        v.findViewById<View>(R.id.hotspot_row)?.visibility = View.GONE
        v.findViewById<View>(R.id.link_action_row)?.visibility = View.GONE
        // CarLink 的状态/配对码区不能在 HiCar Tab 下露出（否则显示「等待插入数据线」）。
        v.findViewById<View>(R.id.status_qr_row)?.visibility = View.GONE
        v.findViewById<View>(R.id.pairing_code_block)?.visibility = View.GONE
        // Hero 的提示行复用为 HiCar 通用提示；主按钮换成 hicar_open_button。
        v.findViewById<TextView>(R.id.hint_text)?.let { hint ->
            hint.setText(R.string.hicar_hint_common)
            hint.visibility = View.VISIBLE
        }
        v.findViewById<View>(R.id.wifi_button)?.visibility = View.GONE
        v.findViewById<View>(R.id.config_row)?.visibility = View.GONE
        v.findViewById<View>(R.id.card_connect)?.visibility = View.GONE
        v.findViewById<View>(R.id.card_display)?.visibility = View.GONE
        v.findViewById<View>(R.id.card_carlife)?.visibility = View.GONE
        v.findViewById<View>(R.id.card_carplay)?.visibility = View.GONE
        v.findViewById<View>(R.id.hicar_open_button)?.visibility = View.VISIBLE
        v.findViewById<TextView>(R.id.hicar_open_button)?.text = getString(R.string.da_reconnect)
        v.findViewById<TextView>(R.id.connection_status)?.text = getString(R.string.da_ready)
        v.findViewById<View>(R.id.mode_hint)?.let { (it as TextView).text = getString(R.string.hicar_hint_common) }
        v.findViewById<View>(R.id.hicar_card)?.visibility = View.VISIBLE
        v.findViewById<View>(R.id.block_hicar)?.visibility = View.VISIBLE
        updateGuideCard()
    }

    private fun highlightHiCarButton(on: Boolean) {
        view?.findViewById<View>(R.id.mode_hicar)?.isSelected = on
        if (on) {
            listOf(R.id.mode_carlink, R.id.mode_carlife, R.id.mode_carplay).forEach { id ->
                view?.findViewById<View>(id)?.isSelected = false
            }
        }
    }

    private fun setupHicarPanel() {
        val v = view ?: return
        val prefs = WirelessPreferences(requireContext())

        // 2026-12-08 用户要求：连接方式与无线档位直接放在 HiCar Tab 下，
        // 与 CarLink 的帧率/画质选择一致，不再跳独立配置页。
        v.findViewById<MaterialButtonToggleGroup>(R.id.hicar_link_tabs)?.let { tabs ->
            tabs.check(if (prefs.hicarWired) R.id.hicar_link_wired else R.id.hicar_link_wireless)
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val wired = checkedId == R.id.hicar_link_wired
                if (prefs.hicarWired == wired) return@addOnButtonCheckedListener
                // 切通道先停掉两条会话：旧的只停无线，切到无线档时有线会话还在后台占解码器/音频。
                val app = requireActivity().application as? HiCarApp
                app?.wireless?.takeIf { it.state.value.active }?.stop()
                app?.connection?.takeIf { it.state.value.active }?.stop()
                hicarProjectionOpened = false
                prefs.hicarWired = wired
                AppLog.i("HomeFragment: HiCar 连接方式 → ${if (wired) "有线(USB)" else "无线"}")
                refreshHicarOptions()
            }
        }
        v.findViewById<MaterialButtonToggleGroup>(R.id.hicar_wifi_tabs)?.let { tabs ->
            // 0.7.1：名称/密码已内联在本页，选「车机热点」不再要求先配好凭证。
            tabs.check(if (prefs.carHotspot) R.id.hicar_wifi_hotspot else R.id.hicar_wifi_direct)
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val hotspot = checkedId == R.id.hicar_wifi_hotspot
                if (hotspot && prefs.carHotspotSettings() == null) {
                    // 先试从「连接设置 → 车载热点」同步一份；还没有就保持选中，
                    // 提示用户直接在下方内联填写（不再强制弹回 WLAN 直连）。
                    val settings = Settings(requireContext())
                    if (settings.hotspotSsid.isNotEmpty() && settings.hotspotPassword.length >= 8) {
                        prefs.carHotspotName = settings.hotspotSsid
                        prefs.carHotspotPassword = settings.hotspotPassword
                    } else {
                        Toast.makeText(requireContext(), R.string.hicar_hotspot_fill_inline, Toast.LENGTH_LONG).show()
                    }
                }
                // 互斥：WLAN 直连关掉车机热点，车机热点关掉直连。
                prefs.carHotspot = hotspot
                prefs.wifiDirect = !hotspot
                (requireActivity().application as? HiCarApp)?.wireless?.takeIf { it.state.value.active }?.stop()
                AppLog.i("HomeFragment: HiCar 无线方式 → ${if (hotspot) "车机热点" else "WLAN 直连(P2P)"}")
                refreshHicarOptions()
            }
        }
        v.findViewById<Button>(R.id.hicar_open_button)?.setOnClickListener { toggleHiCar() }
        setupHicarInlineConfig()
        // 频段（0.7.2 从设置页搬来）：只在无线 + 车机热点档显示，随 hicar_hotspot_config 收展。
        v.findViewById<MaterialButtonToggleGroup>(R.id.hicar_band_tabs)?.let { tabs ->
            tabs.check(if (prefs.carHotspotFiveGhz) R.id.hicar_band_5 else R.id.hicar_band_24)
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val five = checkedId == R.id.hicar_band_5
                if (prefs.carHotspotFiveGhz == five) return@addOnButtonCheckedListener
                prefs.carHotspotFiveGhz = five
                AppLog.i("HomeFragment: HiCar 车机热点频段 → ${if (five) "5G" else "2.4G"}")
                // 频段参与建网协商：会话在跑时先停掉，保证下次按新频段协商（同设置页口径）。
                val app = requireActivity().application as? HiCarApp
                val wasActive = app?.wireless?.state?.value?.active == true
                if (wasActive) app?.wireless?.stop()
                Toast.makeText(
                    requireContext(),
                    if (wasActive) "频段已切换，已停止当前连接，请重新连接" else "频段已切换，下次连接生效",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        setupHicarAudioButtons()
        setupHicarWiredNetButton()
        startHiCarInlineWatch()
        refreshHicarOptions()
        refreshNativeHiCarWarning()
    }

    /**
     * 原车 HiCar 冲突提示（2026-12-09 用户要求）。
     * 部分车机 ROM 自带原厂 HiCar（如 com.mengbo.huaweihicar、com.huawei.hicar 等），
     * 它会抢占蓝牙配对与连接码通道，导致 QPlay 的 HiCar 一直连不上。
     * 这里扫描已安装的系统应用，命中即给出醒目提示 + 可直接执行的 adb 停用命令；
     * 用户停用（packageManager 不再 enabled）后卡片自动消失。
     */
    private fun refreshNativeHiCarWarning() {
        val v = view ?: return
        val ctx = requireContext()
        val card = v.findViewById<View>(R.id.hicar_native_card) ?: return
        val message = v.findViewById<TextView>(R.id.hicar_native_message) ?: return

        val selfPkg = ctx.packageName
        // 只关心仍启用的系统级 HiCar；QPlay 自己的包名与 openhc 一律排除。
        val installed = try {
            ctx.packageManager.getInstalledPackages(0)
        } catch (t: Throwable) {
            AppLog.w("HomeFragment: scan native HiCar failed: ${t.message}")
            emptyList()
        }
        val nativePkg = installed.firstOrNull { info ->
            val p = info.packageName
            val appInfo = info.applicationInfo
            val isSystem = appInfo != null &&
                (appInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
            // 已停用（enabled=0）的原车 HiCar 不会抢占通道，不提示。
            val stillEnabled = appInfo?.enabled == true
            p != selfPkg &&
                !p.startsWith("com.qplay") &&
                isSystem &&
                stillEnabled &&
                (p.contains("hicar", ignoreCase = true) || p.contains("huaweihicar", ignoreCase = true))
        }?.packageName

        if (nativePkg.isNullOrEmpty()) {
            card.visibility = View.GONE
            AppLog.i("HomeFragment: no native HiCar detected")
            return
        }
        card.visibility = View.VISIBLE
        message.text = getString(R.string.hicar_native_detected, nativePkg)
        AppLog.w("HomeFragment: native HiCar detected=$nativePkg (disable it before QPlay HiCar)")
    }

    /** 按有线/无线、直连/热点刷新面板提示；VPN 卡片只在线有线模式显示。 */
    private fun refreshHicarOptions() {
        val v = view ?: return
        val prefs = WirelessPreferences(requireContext())
        val wired = prefs.hicarWired
        v.findViewById<MaterialButtonToggleGroup>(R.id.hicar_link_tabs)?.visibility = View.VISIBLE
        v.findViewById<MaterialButtonToggleGroup>(R.id.hicar_wifi_tabs)?.visibility = if (wired) View.GONE else View.VISIBLE
        // 内联配置区（0.7.1）：蓝牙地址只在无线档显示；热点名称/密码只在选「车机热点」时显示。
        v.findViewById<View>(R.id.hicar_config)?.visibility = if (wired) View.GONE else View.VISIBLE
        v.findViewById<View>(R.id.hicar_hotspot_config)?.visibility =
            if (!wired && prefs.carHotspot) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.hicar_vpn_card)?.visibility = if (wired) View.VISIBLE else View.GONE
        // 有线网络方式（0.7.3）：只在有线档显示。
        v.findViewById<Button>(R.id.hicar_wired_net_button)?.visibility = if (wired) View.VISIBLE else View.GONE
        if (wired) {
            refreshHicarWiredNetLabel()
            val route = WiredRoutePolicy.decide(
                WiredNetworkPreferences(requireContext()).mode,
                VpnConsent.isGranted(requireContext()),
            )
            // 2026-12-10 修正误报：VpnService.prepare() 对「有授权页但还没同意」也返回 intent，
            // 这是 NeedsUserConsent（正常，首次点开始会弹授权框），不是「没有授权页」。只有
            // Unavailable 才是真的没有。旧代码把两样都当成「组件被精简」，K20 Pro 上误报。
            // 0.7.3：走用户态协议栈时根本不碰 VPN，上面那些提示不适用，直接说当前走哪条路。
            val message = if (route.userStack) {
                getString(R.string.hicar_wired_net_stack_hint)
            } else when (val consent = VpnConsent.check(requireContext())) {
                VpnConsent.Status.Granted -> "VPN 已授权，可直接用数据线连接。"
                is VpnConsent.Status.NeedsUserConsent ->
                    "有线连接首次需要系统 VPN 授权。点「开始连接」后会弹出授权框，选允许即可。"
                is VpnConsent.Status.Unavailable ->
                    "这台车机没有可用的 VPN 授权页：${consent.reason}。可把「有线网络方式」改成用户态协议栈（免 VPN），或切到无线。"
            }
            v.findViewById<TextView>(R.id.hicar_vpn_message)?.text = message
        }
        v.findViewById<TextView>(R.id.hicar_hint)?.text = when {
            wired -> "有线：用 USB 数据线把手机接到车机，首次连接手机上会弹出授权/连接码。"
            prefs.carHotspot -> getString(R.string.hicar_hint_car_hotspot)
            else -> "WLAN 直连：车机建 WiFi P2P 组给手机加入，不开热点；手机扫码后按提示连接。"
        }
    }

    /**
     * HiCar 内联配置（0.7.1 用户要求）：蓝牙地址、车机热点名称/密码直接放在首页 Tab，
     * 位于「WLAN 直连 / 车机热点」与「开始连接」之间，与 CarLink 同口径 —— 不再进
     * 「设置 → 连接设置 → HiCar 设置」。回车或失焦即保存；格式不对给明确原因，不静默吞掉。
     */
    private fun setupHicarInlineConfig() {
        val v = view ?: return
        val ctx = requireContext()
        val prefs = WirelessPreferences(ctx)
        val appSettings = AppSettings(ctx)

        val btInput = v.findViewById<EditText>(R.id.hicar_bt_input)
        // 预填：手填值优先，否则显示系统读到的地址（让用户看到当前生效的是哪个）。
        val shownAddress = BluetoothAddressPolicy.normalize(appSettings.manualBluetoothAddress)
            ?: BluetoothAddressPolicy.normalize(DeviceInfo.systemBluetoothAddress(ctx))
        btInput.setText(shownAddress.orEmpty())
        fun saveBt() {
            val raw = btInput.text?.toString()?.trim().orEmpty()
            if (raw.isEmpty()) {
                // 清空 = 回落系统地址（系统读不到时，开始连接会再提示填写）。
                if (appSettings.manualBluetoothAddress != null) {
                    appSettings.manualBluetoothAddress = null
                    Toast.makeText(ctx, "已清除，将使用系统蓝牙地址", Toast.LENGTH_SHORT).show()
                }
                return
            }
            val normalized = BluetoothAddressPolicy.normalize(raw)
            if (normalized == null) {
                Toast.makeText(ctx, R.string.hicar_bt_invalid, Toast.LENGTH_LONG).show()
                btInput.setText(appSettings.manualBluetoothAddress.orEmpty())
                return
            }
            if (normalized == appSettings.manualBluetoothAddress) {
                btInput.setText(normalized)
                return
            }
            appSettings.manualBluetoothAddress = normalized
            btInput.setText(normalized)
            Toast.makeText(ctx, "已保存：$normalized", Toast.LENGTH_SHORT).show()
        }
        btInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_NEXT) {
                saveBt(); true
            } else false
        }
        btInput.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveBt()
        }

        val ssidInput = v.findViewById<EditText>(R.id.hicar_hotspot_ssid)
        val pwdInput = v.findViewById<EditText>(R.id.hicar_hotspot_password)
        // 预填：HiCar 自己的凭证没填过时，从「连接设置 → 车载热点」同步（与 beginHiCarWireless 同源）。
        var name = prefs.carHotspotName
        var pwd = prefs.carHotspotPassword
        if (name.isEmpty() || pwd.isEmpty()) {
            val settings = Settings(ctx)
            if (name.isEmpty()) name = settings.hotspotSsid
            if (pwd.isEmpty()) pwd = settings.hotspotPassword
        }
        ssidInput.setText(name)
        pwdInput.setText(pwd)
        fun saveHotspot() {
            val ssid = ssidInput.text?.toString()?.trim().orEmpty()
            val password = pwdInput.text?.toString()?.trim().orEmpty()
            if (ssid == prefs.carHotspotName && password == prefs.carHotspotPassword) return
            prefs.carHotspotName = ssid
            prefs.carHotspotPassword = password
            // 同步到 Settings（连接设置页 / CarLink 内联配置同口径）。
            Settings(ctx).apply {
                hotspotSsid = ssid
                hotspotPassword = password
            }
            Toast.makeText(ctx, "已保存", Toast.LENGTH_SHORT).show()
        }
        ssidInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_NEXT) {
                saveHotspot(); true
            } else false
        }
        pwdInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveHotspot(); true
            } else false
        }
        ssidInput.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveHotspot()
        }
        pwdInput.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveHotspot()
        }
    }

    /**
     * 导航/音乐声道（0.7.2 从「设置 → 连接设置 → HiCar 设置」搬来）：
     * 两颗按钮直接显示当前值，点开选自动或 1～20 号；保存即持久化，下次连接生效。
     */
    private fun setupHicarAudioButtons() {
        val v = view ?: return
        refreshHicarAudioLabels()
        v.findViewById<Button>(R.id.hicar_nav_stream_button)?.setOnClickListener {
            editHicarStreamChannel(isNavigation = true)
        }
        v.findViewById<Button>(R.id.hicar_media_stream_button)?.setOnClickListener {
            editHicarStreamChannel(isNavigation = false)
        }
    }

    private fun refreshHicarAudioLabels() {
        val v = view ?: return
        val prefs = AudioPreferences(requireContext())
        v.findViewById<Button>(R.id.hicar_nav_stream_button)?.text =
            getString(R.string.hicar_nav_stream) + "：" + AudioStreamChoice.label(prefs.navigationStream)
        v.findViewById<Button>(R.id.hicar_media_stream_button)?.text =
            getString(R.string.hicar_media_stream) + "：" + AudioStreamChoice.label(prefs.mediaStream)
    }

    /** 声道选择：自动或 1～20 号（车机厂商加的声道号，编号同 DiPlay）。 */
    private fun editHicarStreamChannel(isNavigation: Boolean) {
        val ctx = requireContext()
        val prefs = AudioPreferences(ctx)
        val current = if (isNavigation) prefs.navigationStream else prefs.mediaStream
        val labels = (0..20).map { if (it == 0) "自动" else "$it 号" }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(if (isNavigation) R.string.hicar_nav_stream else R.string.hicar_media_stream)
            .setSingleChoiceItems(labels.toTypedArray(), current.coerceIn(0, 20)) { dialog, which ->
                if (isNavigation) prefs.navigationStream = which else prefs.mediaStream = which
                refreshHicarAudioLabels()
                Toast.makeText(ctx, "已保存，下次连接生效", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * 有线网络方式（0.7.3 移植 LinkeZhang/OpenHC 用户态协议栈，2026-12-13 用户要求）：
     * 一颗按钮直接显示当前档，点开选自动 / 总是 TUN / 总是用户态协议栈；保存即持久化，下次连接生效。
     * 用户态协议栈不需 VPN 授权，车机上常开代理（Clash 之类）时选它，两者不抢。
     */
    private fun setupHicarWiredNetButton() {
        val v = view ?: return
        refreshHicarWiredNetLabel()
        v.findViewById<Button>(R.id.hicar_wired_net_button)?.setOnClickListener { editHicarWiredNetMode() }
    }

    private fun refreshHicarWiredNetLabel() {
        val v = view ?: return
        val mode = WiredNetworkPreferences(requireContext()).mode
        v.findViewById<Button>(R.id.hicar_wired_net_button)?.text =
            getString(R.string.hicar_wired_net_title) + "：" + getString(hicarWiredNetLabel(mode))
    }

    private fun hicarWiredNetLabel(mode: WiredNetworkMode): Int = when (mode) {
        WiredNetworkMode.AUTO -> R.string.hicar_wired_net_auto
        WiredNetworkMode.TUN -> R.string.hicar_wired_net_tun
        WiredNetworkMode.USER_STACK -> R.string.hicar_wired_net_stack
    }

    private fun editHicarWiredNetMode() {
        val ctx = requireContext()
        val prefs = WiredNetworkPreferences(ctx)
        val modes = WiredNetworkMode.entries
        val labels = modes.map { getString(hicarWiredNetLabel(it)) }.toTypedArray()
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.hicar_wired_net_title)
            .setSingleChoiceItems(labels, modes.indexOf(prefs.mode)) { dialog, which ->
                prefs.mode = modes[which]
                refreshHicarWiredNetLabel()
                refreshHicarOptions()
                AppLog.i("HomeFragment: HiCar 有线网络方式 → ${prefs.mode}")
                Toast.makeText(ctx, R.string.hicar_wired_net_saved, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun editHicarBluetoothAddress() {
        val ctx = requireContext()
        val settings = AppSettings(ctx)
        val input = EditText(ctx).apply {
            hint = "AA:BB:CC:DD:EE:FF"
            setText(settings.manualBluetoothAddress.orEmpty())
            setSelection(text.length)
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.hicar_bt_address)
            .setMessage("车机蓝牙地址在车机「设置 → 关于本机 / 状态信息」里查看，或 root 后执行 settings get secure bluetooth_address。")
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val normalized = BluetoothAddressPolicy.normalize(input.text?.toString())
                if (normalized == null) {
                    Toast.makeText(ctx, "地址格式不对，应为 AA:BB:CC:DD:EE:FF", Toast.LENGTH_LONG).show()
                } else {
                    settings.manualBluetoothAddress = normalized
                    // 首页内联输入框同步刷新（0.7.1）。
                    view?.findViewById<EditText>(R.id.hicar_bt_input)?.setText(normalized)
                    Toast.makeText(ctx, "已保存：$normalized", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * 首页内联无线 HiCar：二维码/连接码/状态/开始停止都在这个面板里（2026-12-05 用户要求），
     * 只有进入投屏时才开全屏页。
     */
    private fun startHiCarInlineWatch() {
        val app = requireActivity().application as? HiCarApp ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    app.wireless.state.collect { state ->
                        // 2026-12-08：投屏开始必须开全屏页，哪怕用户当前不在 HiCar Tab
                        // （例如从桌面回连、或投屏中被系统拉回主页）。否则画面在后台解码却看不到，
                        // 音频焦点还留在后台，用户点桌面音乐就被踢停。
                        if (WirelessPreferences(requireContext()).hicarWired) return@collect
                        if (hicarSelected || state.phase == WirelessPhase.PROJECTING) renderHiCarInline(state)
                    }
                }
                // 2026-12-10：有线改成首页内联（不再跳配置页），这里同时盯着有线状态，
                // 只在有线档渲染，避免和无线面板互相覆盖。
                launch {
                    app.connection.state.collect { state ->
                        if (!WirelessPreferences(requireContext()).hicarWired) return@collect
                        if (hicarSelected || state.phase == Phase.PROJECTING) renderHiCarWiredInline(state)
                    }
                }
            }
        }
    }

    /** 首页有线 HiCar 面板：连接码/状态/开始停止，与无线面板共用一套控件。 */
    private fun renderHiCarWiredInline(state: ConnectionUiState) {
        val v = view ?: return
        val qr = v.findViewById<ImageView>(R.id.hicar_qr)
        val pin = v.findViewById<TextView>(R.id.hicar_pin)
        val status = v.findViewById<TextView>(R.id.hicar_status)
        val button = v.findViewById<Button>(R.id.hicar_open_button)

        val projecting = state.phase == Phase.PROJECTING
        qr.visibility = View.GONE
        qr.tag = null
        if (state.pinCode != null && !projecting) {
            pin.text = state.pinCode
            pin.visibility = View.VISIBLE
        } else {
            pin.visibility = View.GONE
        }
        val text = when {
            state.notice != null -> wiredNoticeText(state.notice!!)
            projecting -> "打开投屏 ›"
            state.pinCode != null -> "请在手机上输入连接码"
            state.active -> "正在连接：${state.step?.let { wiredStepText(it) } ?: wiredPhaseText(state.phase)}"
            else -> ""
        }
        status.text = text
        status.isVisible = text.isNotEmpty()
        status.isClickable = projecting
        status.setOnClickListener(if (projecting) { _ -> openHiCarWiredProjection() } else null)
        button.text = if (state.active) "断开连接" else "打开 HiCar 投屏"
        button.visibility = View.VISIBLE
        v.findViewById<View>(R.id.hicar_pin_block)?.visibility =
            if (pin.visibility == View.VISIBLE || qr.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        v.findViewById<TextView>(R.id.connection_status)?.text =
            if (state.active || state.pinCode != null) getString(R.string.da_connecting) else getString(R.string.da_ready)

        if (projecting && !hicarProjectionOpened) {
            hicarProjectionOpened = true
            openHiCarWiredProjection()
        }
        if (!state.active) hicarProjectionOpened = false
    }

    private fun wiredNoticeText(notice: com.qplay.hicar.Notice): String = when (notice) {
        com.qplay.hicar.Notice.VpnConsentRequired -> "需要允许 DPcar 使用 VPN 才能用数据线连接"
        is com.qplay.hicar.Notice.VpnUnavailable -> "VPN 不可用：${notice.reason}"
        com.qplay.hicar.Notice.IdentityMissing -> "缺少 OpenHC 身份文件，有线连接不可用"
        is com.qplay.hicar.Notice.IdentityInvalid -> "身份文件无效：${notice.reason}"
        is com.qplay.hicar.Notice.TrustStoreCorrupt -> "配对记录损坏：${notice.reason}"
        is com.qplay.hicar.Notice.TrustStoreUnavailable -> "配对记录不可用：${notice.reason}"
        is com.qplay.hicar.Notice.StartFailed -> "启动失败：${notice.reason}"
        is com.qplay.hicar.Notice.Ended -> "连接已结束：${notice.cause}"
    }

    private fun wiredPhaseText(phase: Phase): String = when (phase) {
        Phase.PREPARING -> "正在准备…"
        Phase.WAITING_FOR_PHONE -> "插入数据线，等待手机连接"
        Phase.USB_DEBUGGING_ON -> "请关闭手机的 USB 调试"
        Phase.WAITING_USB_PERMISSION -> "请在手机上点「允许」"
        Phase.CONFIRM_ON_PHONE -> "请在手机上点「连接」"
        Phase.CONNECTING -> "正在建立连接…"
        Phase.PAIRING -> "首次配对中"
        Phase.PROJECTING -> "投屏中"
        Phase.STOPPING -> "正在停止…"
        Phase.REPLUG_REQUIRED -> "请拔下数据线，等 5 秒再插上"
        Phase.IDLE -> ""
    }

    private fun wiredStepText(step: com.qplay.hicar.Step): String = when (step) {
        com.qplay.hicar.Step.USB_PERMISSION_PHONE -> "等待手机 USB 授权"
        com.qplay.hicar.Step.USB_PERMISSION_NETWORK -> "等待网络 USB 授权"
        com.qplay.hicar.Step.SENDING_CAR_INFO -> "发送车机信息"
        com.qplay.hicar.Step.PHONE_SWITCH -> "等待手机切换"
        com.qplay.hicar.Step.PHONE_SWITCH_SLOW -> "等待手机切换（较慢）"
        com.qplay.hicar.Step.OPENING_NETWORK -> "建立虚拟网卡"
        com.qplay.hicar.Step.WAITING_PHONE_LINK -> "等待手机接入"
        com.qplay.hicar.Step.HANDSHAKE -> "握手"
        com.qplay.hicar.Step.WAITING_AUTH -> "等待认证"
        com.qplay.hicar.Step.AUTHENTICATING -> "认证中"
        com.qplay.hicar.Step.DEVICE_SESSION -> "建立设备会话"
        com.qplay.hicar.Step.WAITING_PROJECTION -> "等待投屏请求"
        com.qplay.hicar.Step.NEGOTIATING -> "协商画面参数"
        com.qplay.hicar.Step.REPLUG_UNPLUG -> "请拔下数据线"
        com.qplay.hicar.Step.REPLUG_WAIT -> "等待 5 秒后重新插入"
    }

    /** 有线投屏页：纯画面，会话已在后台，复用同一块解码画面。 */
    private fun openHiCarWiredProjection() {
        startActivity(
            Intent(requireContext(), HiCarActivity::class.java)
                .putExtra(HiCarActivity.EXTRA_WIRED, true)
                .putExtra(HiCarActivity.EXTRA_PROJECT_ONLY, true),
        )
    }

    /** 建网方式切换后重启：闹钟挂系统层，不受 exitProcess 影响（同设置页）。 */
    private fun restartAppForTransport() {
        val ctx = requireContext().applicationContext
        val pi = android.app.PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, com.andrerinas.openheadunit.main.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        (ctx.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager).set(
            android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
            android.os.SystemClock.elapsedRealtime() + 200, pi,
        )
        kotlin.system.exitProcess(0)
    }

    /**
     * 切换 CarLink 无线建网方式（Tab 与「建链失败建议弹窗」共用一条路径）。
     *
     * <p>切「车机热点」时复用车机热点：flag 置回默认开（自愈历史上手动关过的存量设备），
     * 热点名称/密码没填好只提示不拦截。transport 只在 SDK 首次初始化时读取；
     * SDK 已起则必须重启才生效（同设置页）。
     */
    private fun switchCarLinkTransport(wantAp: Boolean) {
        val newTransport = if (wantAp) "ap" else "p2p"
        if (ApReusePrefs.transport(requireContext()) == newTransport) return
        if (wantAp) {
            ApReusePrefs.setFlag(requireContext(), true)
            if (!ApReusePrefs.isValidSsid(ApReusePrefs.ssid(requireContext())) ||
                !ApReusePrefs.isValidPassphrase(ApReusePrefs.password(requireContext()))
            ) {
                Toast.makeText(requireContext(), "车机热点尚未填好名称/密码，请在「连接设置 → 车载热点」补全", Toast.LENGTH_LONG).show()
            }
        }
        ApReusePrefs.setTransport(requireContext(), newTransport)
        app.settings.nativeApTransport = if (wantAp) 1 else 0
        app.settings.wifiConnectionMode = 3
        // 联动热点配置区可见性 + Tab 勾选状态（check 会再触发 listener，此时 transport 已相等，走同步分支返回，无回环）
        view?.findViewById<View>(R.id.carlink_hotspot_config)?.visibility = if (wantAp) View.VISIBLE else View.GONE
        view?.findViewById<MaterialButtonToggleGroup>(R.id.carlink_wifi_tabs)
            ?.check(if (wantAp) R.id.carlink_wifi_hotspot else R.id.carlink_wifi_direct)
        val sdkLive = app.icocaBridge.isSdkInitialized()
        if (sdkLive) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("切换建网方式")
                .setMessage("建网方式需重启应用才能生效。立即重启？")
                .setPositiveButton("立即重启") { _, _ -> restartAppForTransport() }
                .setNegativeButton("稍后", null)
                .show()
        } else {
            Toast.makeText(requireContext(), "已切换到${if (wantAp) "车机热点" else "WLAN 直连"}", Toast.LENGTH_SHORT).show()
        }
        AppLog.i("Home: CarLink 建网方式 → $newTransport")
    }

    /**
     * WLAN 直连建链失败 → 连续达到阈值时建议切换车载热点（0.7.13，MTK 8321 报障用户实测驱动）。
     *
     * <p>10003 = Wi-Fi P2P/热点没建成或手机没连上。这类车机（2.4G-only、低端方案）P2P 建组
     * 本身就不稳，继续重试只会无限弹手机邀请（30 秒自动重播机制）；「车载热点」不需要 P2P
     * 协商，通常能绕开。只在 WLAN 直连档提示；连续 3 次才弹，且本进程只弹一次，不做无限骚扰。
     */
    private fun onCarLinkConnectFailed(code: Int) {
        if (code != 10003) {
            // 非 10003（如 10008）不算 P2P 建组失败，不累积也不清零 —— 空转重播循环里两种码交替。
            return
        }
        if (p2pSuggestionShown) return
        if (ApReusePrefs.transport(requireContext()) != "p2p") return
        p2pBringupFailStreak++
        AppLog.i("Home: WLAN 直连建链失败（10003）连续 $p2pBringupFailStreak/$P2P_BRINGUP_FAIL_SUGGEST_THRESHOLD 次")
        if (p2pBringupFailStreak < P2P_BRINGUP_FAIL_SUGGEST_THRESHOLD) return
        p2pSuggestionShown = true
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("WLAN 直连多次建链失败")
            .setMessage(
                "这台车机用 WLAN 直连（Wi-Fi 直连）已连续 $P2P_BRINGUP_FAIL_SUGGEST_THRESHOLD 次建不起网络（错误 10003）。" +
                    "部分车机（尤其仅支持 2.4G 的机型）对 Wi-Fi 直连的支持不稳定。\n\n" +
                    "改用「车载热点」通常可以解决：手机连上车机热点即可投屏，无需 Wi-Fi 直连。"
            )
            .setPositiveButton("切换到车载热点") { _, _ ->
                AppLog.i("Home: 用户接受建议，WLAN 直连 → 车载热点")
                switchCarLinkTransport(true)
            }
            .setNegativeButton("仍用 WLAN 直连") { _, _ ->
                AppLog.i("Home: 用户拒绝切换建议，继续 WLAN 直连")
            }
            .show()
    }

    private fun toggleHiCar() {
        val prefs = WirelessPreferences(requireContext())
        if (prefs.hicarWired) {
            val app = requireActivity().application as? HiCarApp ?: return
            if (app.connection.state.value.active) {
                app.connection.stop()
            } else {
                startHiCarWired()
            }
            return
        }
        val app = requireActivity().application as? HiCarApp ?: return
        if (app.wireless.state.value.active) {
            app.wireless.stop()
        } else {
            startHiCarWireless()
        }
    }

    /** 有线 HiCar：先按「有线网络方式」设置定路由（2026-12-16 修复漏改）。
     * 用户态协议栈（2026-12-14 起默认档）根本不需要 VPN —— 直接建连，不弹授权框；
     * 只有明确走 TUN（设置里选了 TUN / 自动且已授权）才需要 VPN 授权。
     * 之前这里无条件查授权，等于把免 VPN 的默认档也拉了系统授权页：
     * 用户看到的就是「VPN 不是去掉了吗，怎么还弹『应用 unknown 请求建立 VPN 连接』」。 */
    private fun startHiCarWired() {
        val ctx = requireContext()
        val route = WiredRoutePolicy.decide(
            WiredNetworkPreferences(ctx).mode,
            VpnConsent.isGranted(ctx),
        )
        if (route.userStack) {
            AppLog.i("HomeFragment: HiCar 有线走${route.reason}，不查 VPN 授权直接建连")
            beginHiCarWired()
            return
        }
        when (val consent = VpnConsent.check(ctx)) {
            VpnConsent.Status.Granted -> beginHiCarWired()
            is VpnConsent.Status.NeedsUserConsent -> hicarVpnLauncher.launch(consent.intent)
            is VpnConsent.Status.Unavailable ->
                Toast.makeText(ctx, "这台车机没有可用的 VPN 授权页：${consent.reason}", Toast.LENGTH_LONG).show()
        }
    }

    private fun beginHiCarWired() {
        val ctx = requireContext()
        ContextCompat.startForegroundService(ctx, Intent(ctx, ConnectionService::class.java))
        (requireActivity().application as? HiCarApp)?.connection?.start()
    }

    private fun startHiCarWireless() {
        val ctx = requireContext()
        val prefs = WirelessPreferences(ctx)
        // 0.7.1：选了「车机热点」但名称/密码没填 —— 明确拒绝开始并指到内联输入框，
        // 不静默回落 WLAN 直连（usesWifiDirect 会在凭证为空时悄悄改走 P2P）。
        if (prefs.carHotspot) {
            if (prefs.carHotspotName.isEmpty() || prefs.carHotspotPassword.isEmpty()) {
                val settings = Settings(ctx)
                if (settings.hotspotSsid.isNotEmpty() && settings.hotspotPassword.length >= 8) {
                    prefs.carHotspotName = settings.hotspotSsid
                    prefs.carHotspotPassword = settings.hotspotPassword
                }
            }
            if (prefs.carHotspotSettings() == null) {
                Toast.makeText(ctx, R.string.hicar_hotspot_need_inline, Toast.LENGTH_LONG).show()
                view?.findViewById<EditText>(R.id.hicar_hotspot_ssid)?.requestFocus()
                return
            }
        }
        val manual = AppSettings(ctx).manualBluetoothAddress
        val system = DeviceInfo.systemBluetoothAddress(ctx)
        if (BluetoothAddressPolicy.normalize(manual) == null && BluetoothAddressPolicy.normalize(system) == null) {
            Toast.makeText(ctx, R.string.hicar_need_bt, Toast.LENGTH_LONG).show()
            editHicarBluetoothAddress()
            return
        }
        val missing = WirelessPermissions.missing(Build.VERSION.SDK_INT) { permission ->
            ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            hicarPermissions.launch(missing.toTypedArray())
            return
        }
        beginHiCarWireless()
    }

    private fun beginHiCarWireless() {
        val ctx = requireContext()
        val app = requireActivity().application as? HiCarApp ?: return
        val prefs = WirelessPreferences(ctx)
        // 默认走车机自带热点（2026-12-05 用户要求）：名称/密码还没单独填过时，
        // 从「连接设置 → 车载热点」同步一份，保证第一次就能直接用。
        if (prefs.carHotspot && (prefs.carHotspotName.isEmpty() || prefs.carHotspotPassword.isEmpty())) {
            val settings = Settings(ctx)
            val name = settings.hotspotSsid
            val password = settings.hotspotPassword
            if (name.isNotEmpty() && password.length >= 8) {
                prefs.carHotspotName = name
                prefs.carHotspotPassword = password
            }
        }
        ContextCompat.startForegroundService(ctx, Intent(ctx, WirelessService::class.java))
        app.wireless.start()
    }

    private fun renderHiCarInline(state: WirelessUiState) {
        val v = view ?: return
        val qr = v.findViewById<ImageView>(R.id.hicar_qr)
        val pin = v.findViewById<TextView>(R.id.hicar_pin)
        val status = v.findViewById<TextView>(R.id.hicar_status)
        val button = v.findViewById<Button>(R.id.hicar_open_button)

        val projecting = state.phase == WirelessPhase.PROJECTING
        val showQr = state.qrCode != null && !projecting && state.phase != WirelessPhase.STOPPING
        if (showQr) {
            val code = state.qrCode!!
            if (qr.tag != code) {
                qr.tag = code
                qr.setImageBitmap(qrBitmap(code))
            }
            qr.visibility = View.VISIBLE
        } else {
            qr.visibility = View.GONE
            qr.tag = null
        }
        if (state.pinCode != null && !projecting) {
            pin.text = state.pinCode
            pin.visibility = View.VISIBLE
        } else {
            pin.visibility = View.GONE
        }
        val text = when {
            state.notice != null -> hicarNoticeText(state.notice!!)
            projecting -> "打开投屏 ›"
            state.phase == WirelessPhase.WAITING_FOR_SCAN -> "用手机的 HiCar 扫描二维码"
            state.phase == WirelessPhase.CONNECTING && state.step != null -> "正在连接：${hicarStepText(state.step!!)}"
            state.phase == WirelessPhase.PREPARING -> "正在准备蓝牙广播…"
            state.phase == WirelessPhase.STOPPING -> "正在停止…"
            else -> ""
        }
        status.text = text
        status.isVisible = text.isNotEmpty()
        // 2026-12-09 用户要求：投屏中把「投屏中」换成可点的「打开投屏」，
        // 退回桌面后点它就能回到刚才那块画面（会话/解码器一直在后台）。
        status.isClickable = projecting
        status.setOnClickListener(if (projecting) { _ -> openHiCarProjection() } else null)
        button.text = if (state.active) "断开连接" else "打开 HiCar 投屏"
        button.visibility = View.VISIBLE
        v.findViewById<View>(R.id.hicar_pin_block)?.visibility =
            if (pin.visibility == View.VISIBLE || qr.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        v.findViewById<TextView>(R.id.connection_status)?.text =
            if (state.active || showQr || state.pinCode != null) getString(R.string.da_connecting) else getString(R.string.da_ready)

        if (projecting && !hicarProjectionOpened) {
            hicarProjectionOpened = true
            openHiCarProjection()
        }
        if (!state.active) hicarProjectionOpened = false
    }

    /** 重新拉起（或首次打开）HiCar 全屏投影页；会话在后台，复用同一块画面。 */
    private fun openHiCarProjection() {
        startActivity(
            Intent(requireContext(), HiCarActivity::class.java)
                .putExtra(HiCarActivity.EXTRA_WIRED, false)
                .putExtra(HiCarActivity.EXTRA_PROJECT_ONLY, true),
        )
    }

    private fun qrBitmap(content: String): Bitmap {
        val size = 512
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            for (x in 0 until size) {
                pixels[y * size + x] = if (matrix.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            }
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }

    private fun hicarStepText(step: com.qplay.hicar.wireless.WirelessStep): String = when (step) {
        com.qplay.hicar.wireless.WirelessStep.BLUETOOTH_HANDSHAKE -> "蓝牙握手"
        com.qplay.hicar.wireless.WirelessStep.WAITING_AUTH -> "等待手机认证"
        com.qplay.hicar.wireless.WirelessStep.CONFIRM_ON_PHONE -> "请在手机上确认"
        com.qplay.hicar.wireless.WirelessStep.AUTH_PAIRING -> "输入连接码"
        com.qplay.hicar.wireless.WirelessStep.AUTH_TRUSTED -> "免码回连"
        com.qplay.hicar.wireless.WirelessStep.NEGOTIATING_WIFI -> "协商 WiFi"
        com.qplay.hicar.wireless.WirelessStep.SENDING_NETWORK -> "发送网络信息"
        com.qplay.hicar.wireless.WirelessStep.WAITING_PHONE_JOIN -> "等待手机加入热点"
        com.qplay.hicar.wireless.WirelessStep.WIFI_HANDSHAKE -> "WiFi 握手"
        com.qplay.hicar.wireless.WirelessStep.DEVICE_SESSION -> "建立设备会话"
        com.qplay.hicar.wireless.WirelessStep.WAITING_PROJECTION -> "等待投屏"
        com.qplay.hicar.wireless.WirelessStep.NEGOTIATING_PROJECTION -> "协商投屏"
    }

    private fun hicarNoticeText(notice: WirelessNotice): String = when (notice) {
        WirelessNotice.IdentityMissing -> "缺少 OpenHC 身份文件，无线连接不可用"
        WirelessNotice.BluetoothAddressMissing -> "缺少车机蓝牙地址，请先填写"
        WirelessNotice.BluetoothUnsupported -> "这台车机不支持蓝牙"
        WirelessNotice.BluetoothOff -> "请打开车机蓝牙"
        WirelessNotice.HotspotUnsupported -> "这台车机是安卓 8.0 以下，用不了无线连接"
        WirelessNotice.WiredActive -> "有线连接正在进行，先停止有线再用无线"
        WirelessNotice.WiredOnly -> "设置里开着「只用数据线连接」，无线已关闭"
        is WirelessNotice.PermissionsDenied -> "缺少权限：${notice.missing.joinToString("、")}"
        is WirelessNotice.StartFailed -> "启动失败：${notice.reason}"
        is WirelessNotice.Ended -> "上次连接结束：${notice.cause}"
        is WirelessNotice.IdentityInvalid -> "身份文件无效：${notice.reason}"
        is WirelessNotice.TrustStoreCorrupt -> "配对记录损坏：${notice.reason}"
        is WirelessNotice.TrustStoreUnavailable -> "配对记录不可用：${notice.reason}"
    }

    private fun openHiCar() {
        val ctx = requireContext()
        val prefs = WirelessPreferences(ctx)
        if (!prefs.hicarWired) {
            val manual = AppSettings(ctx).manualBluetoothAddress
            val system = DeviceInfo.systemBluetoothAddress(ctx)
            if (BluetoothAddressPolicy.normalize(manual) == null && BluetoothAddressPolicy.normalize(system) == null) {
                Toast.makeText(ctx, R.string.hicar_need_bt, Toast.LENGTH_LONG).show()
                editHicarBluetoothAddress()
                return
            }
        }
        val intent = Intent(ctx, HiCarActivity::class.java)
            .putExtra(HiCarActivity.EXTRA_WIRED, prefs.hicarWired)
        startActivity(intent)
    }

    /**
     * 切模式：先把另一条链路彻底停掉，再起目标链路。
     *
     * 之前这里只写了 SharedPreferences —— 所以点 CarLife / CarPlay「没什么区别反应」：
     * 界面状态变了，链路一条没动。现在三条路各自有真实的动作。
     */
    private fun switchMode(mode: ProjectionMode) {
        val leavingHiCar = hicarSelected
        if (leavingHiCar) {
            // 从 HiCar 面板切回 CarLink/CarPlay：停掉 HiCar 会话（两种连接不能同时占音频/解码器），收起面板。
            hicarSelected = false
            WirelessPreferences(requireContext()).homeHiCarTab = false
            (requireActivity().application as? HiCarApp)?.wireless?.takeIf { it.state.value.active }?.stop()
            hicarProjectionOpened = false
            highlightHiCarButton(false)
            view?.findViewById<View>(R.id.block_hicar)?.visibility = View.GONE
            view?.findViewById<View>(R.id.hicar_card)?.visibility = View.GONE
            view?.findViewById<View>(R.id.hicar_pin_block)?.visibility = View.GONE
            view?.findViewById<View>(R.id.hicar_open_button)?.visibility = View.GONE
            view?.findViewById<View>(R.id.hicar_qr)?.visibility = View.GONE
            view?.findViewById<View>(R.id.hicar_pin)?.visibility = View.GONE
            view?.findViewById<View>(R.id.hicar_status)?.visibility = View.GONE
            if (mode == currentMode) {
                highlightModeButton(mode)
                updateModeHint(mode)
                applyModeVisibility(mode)
                // 从 HiCar 切回 CarLink：进 HiCar 时已 disconnectSession() 停掉 ICCOA，
                // 这里必须重新起链，否则模式按钮亮着却永远连不上（2026-12-10）。
                if (mode == ProjectionMode.CARLINK && !app.icocaBridge.isStarted) {
                    MainActivityBridge.startLink(requireActivity() as MainActivity)
                }
                // 从 HiCar 面板切回同一个 Tab 时，link_action_row 是被 applyHiCarVisibility() 收起的；
                // 这里不多画一次，「打开投屏 / 断开连接」就会一直不出现（用户 2026-12-05 反馈）。
                render(app.icocaBridge.state.value)
                return
            }
        }
        if (mode == currentMode) {
            // 重复点同一个模式：当作「重试一次」，但仍然不打断正在跑的会话。
            AppLog.i("HomeFragment: mode already $mode — ignoring")
            render(app.icocaBridge.state.value)
            return
        }
        val previous = currentMode
        currentMode = mode
        ProjectionMode.save(requireContext(), mode)
        AppLog.i("HomeFragment: mode $previous -> $mode")

        // ① 先停旧链路：三模式共用同一个 USB AOA 配件会话，旧链路没收干净就起新链路，
        //    手机会收到两次 accessory ident —— ACCESSORY_STRING_COUNT 从 6 累加到 11，
        //    最终 Accessory handshake timeout（AOA 没有「主机让设备退出配件模式」的命令）。
        when (mode) {
            ProjectionMode.CARLINK -> {
                // CarLife 侧先收干净，避免两个 SDK 同时抢 USB/AOA。
                runCatching { CarLifeManager.disconnect() }
                ProjectionArbiter.release(ProjectionMode.CARLIFE)
            }

            ProjectionMode.CARLIFE -> {
                // ICCOA 彻底停：广播停掉，手机不会再弹 CarWith 配对。
                if (app.icocaBridge.isStarted) app.icocaBridge.disconnectSession()
                ProjectionArbiter.release(ProjectionMode.CARLINK)
            }

            ProjectionMode.CARPLAY -> {
                // 没有 MFi 芯片就不可能有 CarPlay 会话；把两条链路都停掉，别让用户对着
                // 一个永远连不上的界面等。
                runCatching { CarLifeManager.disconnect() }
                ProjectionArbiter.release(ProjectionMode.CARLIFE)
                if (app.icocaBridge.isStarted) app.icocaBridge.disconnectSession()
                ProjectionArbiter.release(ProjectionMode.CARLINK)
            }
        }
        // CarPlay 的会话不挂在 Activity 上（2026-12-03 晚改为跨页面持续）：切走时必须真停，
        // 否则 Wi-Fi P2P 组和 AirPlay 监听一直占着，CarLink/CarLife 起链路时会抢 Wi-Fi/USB。
        if (previous == ProjectionMode.CARPLAY) {
            AppLog.i("HomeFragment: 离开 CarPlay，停掉 CarPlay 会话")
            runCatching { CarPlayRuntime.stop() }
        }

        // 旧模式可能是 CarPlay：它没有链路但照样占着租约（防止 CarLife 抢 USB），切走时也要还，
        // 否则下一次 acquire() 会被自己上一次的占位挡住。
        ProjectionArbiter.release(previous)

        // ② 停完旧链路后看车机 host 侧是否还枚举得到 0x18D1：还在 = 手机没退出配件模式，
        //    此刻再重发 ident 只会把字符串计数继续往上加，唯一自救是拔插一次数据线。
        //    但手机退出 accessory 模式要几秒（AOA 没有主机侧退出命令，只能等它自己回落），
        //    紧接着查几乎必然是 true —— 所以 800ms 后复查一次，两次都为真才提示，避免误报。
        if (ProjectionArbiter.accessoryStillAttached(requireContext())) {
            AppLog.i("HomeFragment: 停掉 $previous 后仍枚举到 AOA 配件设备，800ms 后复查")
            view?.postDelayed({
                // Fragment 可能已经 detach：此时 requireContext() 会抛，直接放弃这次提示。
                if (!isAdded) {
                    AppLog.i("HomeFragment: 复查时 Fragment 已 detach，跳过拔插提示")
                } else if (ProjectionArbiter.accessoryStillAttached(requireContext())) {
                    Toast.makeText(requireContext(), ProjectionArbiter.usbStuckHint(), Toast.LENGTH_LONG).show()
                    AppLog.w("HomeFragment: 停掉 $previous 800ms 后仍枚举到 AOA 配件设备，已提示用户拔插数据线")
                }
            }, AOA_STUCK_RECHECK_DELAY_MS)
        }

        // ③ 申请目标模式所有权：CarPlay 没有链路也占位，防止后台 CarLife 会话抢走 USB。
        if (!ProjectionArbiter.acquire(mode)) {
            val holder = ProjectionArbiter.owner()?.label ?: "其它模式"
            Toast.makeText(requireContext(), "$holder 会话占用中，先断开再切换", Toast.LENGTH_LONG).show()
            AppLog.w("HomeFragment: acquire($mode) 失败，owner=${ProjectionArbiter.owner()}，不起目标链路")
            return
        }

        // ④ 起目标链路。
        when (mode) {
            ProjectionMode.CARLINK -> {
                if (!app.icocaBridge.isStarted) {
                    (activity as? MainActivity)?.let { MainActivityBridge.startLink(it) }
                }
            }

            ProjectionMode.CARLIFE -> {
                CarLifeManager.init(requireContext().applicationContext)
                // 有线模式：插线即自动连接，不需要手动点「打开投屏」。
                // 「打开投屏」只用于从首页返回投屏页。
                registerCarLifeUsbAutoConnect()
                AppLog.i("HomeFragment: CarLife 已选择 USB 有线，等待插线自动连接")
            }

            ProjectionMode.CARPLAY -> {
                // 本机无 MFi 硬件，CarPlay 没有链路可起；所有权已占位，别的模式不会来抢 USB。
            }
        }

        updateModeHint(mode)
        highlightModeButton(mode)
        applyModeVisibility(mode)
        render(app.icocaBridge.state.value)
    }

    /**
     * 按模式显示对应档位（用户 2026-12-03：「不同的模式应该用的 tab 不一样」）。
     *
     *  · CarLink：连接方式（无线/有线）+ 分辨率（2K/1080p）+ 帧率（30/60）+ 热点 —— 全套可调，
     *    因为这几项都由 ICCOA 的 UCarConfig 决定，改档要重连。
     *  · CarLife：本轮只开放 **USB 有线（AOA）**，不跟随 CarLink 的全局无线/有线偏好；
     *    分辨率/帧率由手机端协商，首页只显示有线连接指引。
     *  · CarPlay：本机无 MFi 硬件，全部隐藏。
     */
    private fun applyModeVisibility(mode: ProjectionMode) {
        // HiCar Tab 选中时首页只显示 HiCar 面板，绝不能被模式刷新重新点亮 CarLink/CarPlay 档位。
        if (hicarSelected) return
        val v = view ?: return
        val carlink = mode == ProjectionMode.CARLINK
        val carplay = mode == ProjectionMode.CARPLAY
        // 无线/有线档只配置 CarLink。CarLife 本轮固定 USB 有线，避免误读 CarLink 的全局通道偏好。
        v.findViewById<View>(R.id.block_link_mode)?.visibility =
            if (carlink) View.VISIBLE else View.GONE
        // 建网 Tab 只在 CarLink 无线档显示（USB 档、CarLife/CarPlay 下无意义）。
        v.findViewById<View>(R.id.carlink_wifi_tabs)?.visibility =
            if (carlink && !app.settings.usbLinkPreferred) View.VISIBLE else View.GONE
        // 热点配置区只在「车机热点」(ap) 档显示，WLAN 直连 (p2p) 不需要。
        v.findViewById<View>(R.id.carlink_hotspot_config)?.visibility =
            if (carlink && !app.settings.usbLinkPreferred &&
                ApReusePrefs.transport(requireContext()) == "ap") View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.block_resolution)?.visibility = if (carlink) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.block_fps)?.visibility = if (carlink) View.VISIBLE else View.GONE
        // 投屏逻辑 DPI（2026-12-20）：只对 CarLink 有线/无线档有意义，与帧率同条件。
        v.findViewById<View>(R.id.block_cast_dpi)?.visibility = if (carlink) View.VISIBLE else View.GONE
        // 频段块（2026-12-13）：与建网 Tab 同条件 —— 只在 CarLink 无线档有意义，
        // USB 档没有射频可调；但不再跟着「车机热点」档走，WLAN 直连同样要能选频段。
        v.findViewById<View>(R.id.block_carlink_band)?.visibility =
            if (carlink && !app.settings.usbLinkPreferred) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.hotspot_notice)?.visibility = if (carlink) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.hotspot_row)?.visibility =
            if (carlink || carplay) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.refresh_pin_button)?.visibility = if (carlink) View.VISIBLE else View.GONE
        // 从 HiCar Tab 切回来时恢复被 applyHiCarVisibility 收起的状态区。
        v.findViewById<View>(R.id.status_qr_row)?.visibility = View.VISIBLE
        v.findViewById<View>(R.id.hint_text)?.visibility = View.VISIBLE
        if (!carlink) v.findViewById<View>(R.id.pairing_code_block)?.visibility = View.GONE
        // Bento 卡片显隐：CarLink → 连接+画面两卡；CarLife / CarPlay → 各自一张宽卡；HiCar → 全部收起。
        v.findViewById<View>(R.id.block_hicar)?.visibility = View.GONE
        v.findViewById<View>(R.id.hicar_card)?.visibility = View.GONE
        v.findViewById<View>(R.id.hicar_pin_block)?.visibility = View.GONE
        v.findViewById<View>(R.id.hicar_open_button)?.visibility = View.GONE
        v.findViewById<View>(R.id.wifi_button)?.visibility = View.GONE
        val carlife = mode == ProjectionMode.CARLIFE
        v.findViewById<View>(R.id.card_connect)?.visibility = if (carlink) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.card_display)?.visibility = if (carlink) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.card_carlife)?.visibility = if (carlife) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.card_carplay)?.visibility = if (carplay) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.config_row)?.visibility = if (carlink || carlife || carplay) View.VISIBLE else View.GONE
        updateGuideCard()
    }

    /**
     * 手机连接指南按 Tab 区分（0.7.1 用户要求）：
     * CarLink → OPPO / 小米；CarPlay → iPhone；HiCar → 华为 / 荣耀。
     * 切模式 / 切 HiCar Tab 都会走到这里，指南不再永远是 CarLink 那三段。
     */
    private fun updateGuideCard() {
        val v = view ?: return
        // 状态卡右上角的模式胶囊
        v.findViewById<TextView>(R.id.status_chip)?.text = when {
            hicarSelected -> getString(R.string.status_chip_hicar)
            currentMode == ProjectionMode.CARLIFE -> getString(R.string.status_chip_carlife)
            currentMode == ProjectionMode.CARPLAY -> getString(R.string.status_chip_carplay)
            else -> getString(R.string.status_chip_carlink)
        }
        val title = v.findViewById<TextView>(R.id.guide_title) ?: return
        val line0 = v.findViewById<TextView>(R.id.guide_line0)
        val line1 = v.findViewById<TextView>(R.id.guide_line1) ?: return
        val line2 = v.findViewById<TextView>(R.id.guide_line2) ?: return
        val line3 = v.findViewById<TextView>(R.id.guide_line3) ?: return
        val base = getString(R.string.home_carlink_guide)
        // 总述行（白字）默认收起，只有 CarLink 档用
        line0?.visibility = View.GONE
        when {
            hicarSelected -> {
                title.text = "$base · HiCar"
                line1.setText(R.string.home_hicar_huawei)
                line2.setText(R.string.home_hicar_connect)
                line3.setText(R.string.home_hicar_tip)
                line3.visibility = View.VISIBLE
            }
            currentMode == ProjectionMode.CARLIFE -> {
                title.text = "$base · CarLife"
                line1.setText(R.string.home_carlife_wired)
                line2.setText(R.string.home_carlife_open)
                line3.setText(R.string.home_carlife_tip)
                line3.visibility = View.VISIBLE
            }
            currentMode == ProjectionMode.CARPLAY -> {
                title.text = "$base · CarPlay"
                line1.setText(R.string.home_carplay_iphone)
                line2.setText(R.string.home_carplay_wireless)
                line3.setText(R.string.home_carplay_tip)
                line3.visibility = View.VISIBLE
            }
            else -> {
                title.text = "$base · CarLink"
                // 0.7.14：指南跟随「无线/有线」Tab —— 有线档给 USB 数据口 + 手机弹窗验证指引，
                // 无线档保留原有 OPPO / 小米步骤。
                // 0.7.14 后：支持范围总述提到最上面（白字），避免 OPPO 用户看到「Wi-Fi 直连」
                // 以为不能用 USB 有线；有线档第一行也是这句，实际指引在后两行。
                line0?.visibility = View.VISIBLE
                line0?.setText(R.string.home_carlink_all_android)
                if (app.settings.usbLinkPreferred) {
                    line1.setText(R.string.home_carlink_wired)
                    line2.setText(R.string.home_carlink_wired_check)
                } else {
                    line1.setText(R.string.home_carlink_oppo)
                    line2.setText(R.string.home_carlink_xiaomi)
                }
                line3.visibility = View.GONE
            }
        }
    }

    private fun highlightModeButton(mode: ProjectionMode) {
        // HiCar Tab 选中时不点亮 CarLink/CarPlay —— 切换 Tab 由 highlightHiCarButton 统一收口。
        if (hicarSelected) return
        listOf(
            R.id.mode_carlink to ProjectionMode.CARLINK,
            R.id.mode_carlife to ProjectionMode.CARLIFE,
            R.id.mode_carplay to ProjectionMode.CARPLAY,
        ).forEach { (id, m) ->
            // 0.1.0：模式卡改用 selector 背景（bg_mode_card / mode_card_text），只切 selected 态。
            view?.findViewById<View>(id)?.isSelected = (m == mode)
        }
    }

    private fun updateModeHint(mode: ProjectionMode) {
        val hint = view?.findViewById<TextView>(R.id.mode_hint) ?: return
        hint.text = when (mode) {
            ProjectionMode.CARLINK -> getString(R.string.mode_hint_carlink)
            ProjectionMode.CARLIFE -> getString(R.string.mode_hint_carlife)
            ProjectionMode.CARPLAY -> getString(R.string.mode_hint_carplay)
        }
    }

    /**
     * 首页常驻显示车机在已连接 WiFi 上的 IP + adb 端口 5555，省掉另开工具查地址。
     * 用 station IP（不是热点/AP 地址）—— adb connect <ip>:5555 走的就是这个网段。
     */
    private fun updateIpAddress() {
        val root = view ?: return
        val ip = com.andrerinas.openheadunit.utils.NetworkAddresses.stationIpv4(requireContext())
        root.findViewById<TextView>(R.id.home_ip_address)?.text =
            if (ip.isNullOrBlank()) getString(R.string.home_ip_unavailable)
            else getString(R.string.home_ip_address, ip)
    }

    override fun onViewCreated(view: View, state: Bundle?) {
        buildModeCards(view)
        applyResponsiveLayout(view)
        updateIpAddress()
        // 首页左上角：品牌名后直接跟版本号（0.2.9.6 用户要求，便于一眼确认装的是哪版）。
        view.findViewById<TextView>(R.id.version_label)?.text =
            "v" + com.andrerinas.openheadunit.BuildConfig.VERSION_NAME
        view.findViewById<View>(R.id.settings_button).setOnClickListener {
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
        }
        // 0.1.0：赞赏二维码 / 首页更新检测按钮已删除（render 逻辑与后台自动检测不受影响）。
        // 旋转显示（2026-12-03 用户要求）：一键 横↔竖，界面与投屏画布一起转，落盘持久化。
        view.findViewById<View>(R.id.rotate_button)?.setOnClickListener {
            val nowLandscape = ScreenOrientationLock.toggle(requireActivity())
            Toast.makeText(
                requireContext(),
                if (nowLandscape) R.string.home_rotate_toast_landscape
                else R.string.home_rotate_toast_portrait,
                Toast.LENGTH_SHORT
            ).show()
        }
        // 无线/有线 Tab（iCAR03，2026-11-17 用户决策：通道严格互斥，切 Tab 即生效）。
        view.findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.link_mode_tabs)?.let { tabs ->
            tabs.check(if (app.settings.usbLinkPreferred) R.id.link_mode_usb else R.id.link_mode_wireless)
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val wantUsb = checkedId == R.id.link_mode_usb
                if (app.settings.usbLinkPreferred == wantUsb) return@addOnButtonCheckedListener
                app.settings.usbLinkPreferred = wantUsb
                AppLog.i("Home: 连接方式 Tab → ${if (wantUsb) "USB 有线" else "无线"}（严格互斥：断开当前连接并切换通道）")
                // 建网 Tab 只在无线档有意义，切 USB 时收起。
                view?.findViewById<View>(R.id.carlink_wifi_tabs)?.visibility =
                    if (wantUsb) View.GONE else View.VISIBLE
                // 热点配置区跟随建网 Tab：有线档不显示。
                view?.findViewById<View>(R.id.carlink_hotspot_config)?.visibility =
                    if (wantUsb) View.GONE else View.VISIBLE
                app.icocaBridge.switchLinkChannel(wantUsb)
                updateGuideCard()
                // CarLife 之前完全没接这个 Tab：切了链路 CarLife 会话照旧跑在旧链路上，
                // 用户看到的就是「切换无线和有线没区别」（2026-12-03）。这里把旧会话断掉，
                // 回到投屏页会按新档位重新 startConnect。
                if (CarLifeManager.isSessionActive() || CarLifeManager.state.value.connected) {
                    runCatching { CarLifeManager.disconnect() }
                    AppLog.i("Home: 已断开 CarLife 旧链路，回投屏页按新档位重连")
                }
                render(app.icocaBridge.state.value)
            }
        }
        // CarLink 无线建网方式（2026-12-10 用户要求）：和 HiCar Tab 一样放在首页，
        // 不再藏进「连接设置」。WLAN直连=p2p，车机热点=ap，与设置页 selectMode 同一口径。
        view.findViewById<MaterialButtonToggleGroup>(R.id.carlink_wifi_tabs)?.let { tabs ->
            tabs.check(if (ApReusePrefs.transport(requireContext()) == "ap") R.id.carlink_wifi_hotspot else R.id.carlink_wifi_direct)
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val wantAp = checkedId == R.id.carlink_wifi_hotspot
                if (ApReusePrefs.transport(requireContext()) == if (wantAp) "ap" else "p2p") {
                    // 即使没切换，也同步一次可见性（首次渲染时可能没对上）
                    view.findViewById<View>(R.id.carlink_hotspot_config)
                        .visibility = if (wantAp) View.VISIBLE else View.GONE
                    return@addOnButtonCheckedListener
                }
                switchCarLinkTransport(wantAp)
            }
        }
        // 车载热点内联配置（0.6.8）：选「车机热点」时显示名称/密码输入框，回车即保存。
        val hotspotConfig = view.findViewById<View>(R.id.carlink_hotspot_config)
        val ssidInput = view.findViewById<EditText>(R.id.carlink_hotspot_ssid)
        val pwdInput = view.findViewById<EditText>(R.id.carlink_hotspot_password)
        // 预填当前值
        ssidInput.setText(ApReusePrefs.ssid(requireContext()).orEmpty())
        pwdInput.setText(ApReusePrefs.password(requireContext()).orEmpty())
        // 回车即保存
        fun saveHotspotConfig() {
            val ssid = ssidInput.text?.toString()?.trim().orEmpty()
            val pwd = pwdInput.text?.toString()?.trim().orEmpty()
            ApReusePrefs.setCredentials(requireContext(), ssid, pwd)
            Settings(requireContext()).apply {
                hotspotSsid = ssid
                hotspotPassword = pwd
            }
            Toast.makeText(requireContext(), "已保存", Toast.LENGTH_SHORT).show()
        }
        // 失焦即保存：用户可能点别处而非回车。两字段预填当前值，失焦时读回即正确。
        ssidInput.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveHotspotConfig()
        }
        pwdInput.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveHotspotConfig()
        }
        ssidInput.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_NEXT) {
                saveHotspotConfig()
                true
            } else false
        }
        pwdInput.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveHotspotConfig()
                true
            } else false
        }
        // 失焦即保存：用户可能点别处而非回车，两种路径都覆盖
        ssidInput.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveHotspotConfig()
        }
        pwdInput.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveHotspotConfig()
        }
        // 初始可见性：按当前 transport 决定
        val isAp = ApReusePrefs.transport(requireContext()) == "ap"
        hotspotConfig.visibility = if (isAp) View.VISIBLE else View.GONE
        // 车机热点频段（2026-12-13 用户要求：像 HiCar 那样放在启动页帧率下面、常显）。
        // 读写的就是全局 ask-five-ghz，与 IccoaFiveGhzGate 建网时同一个值 —— 不另存一份，
        // 免得首页和全局设置各说一套。频段在建组时才读，所以是下次连接生效，这里明说。
        // 可见性由 refreshModeUi / applyHiCarVisibility 按模式控制，不在这里跟着热点配置收展。
        view.findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.carlink_band_tabs)?.let { tabs ->
            tabs.check(if (app.settings.askFiveGhz) R.id.carlink_band_5 else R.id.carlink_band_24)
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val want5g = checkedId == R.id.carlink_band_5
                if (want5g == app.settings.askFiveGhz) return@addOnButtonCheckedListener
                app.settings.askFiveGhz = want5g
                val band = getString(if (want5g) R.string.hicar_band_value_5 else R.string.hicar_band_value_24)
                AppLog.i("Home: CarLink 车机热点频段 → $band（下次连接生效）")
                Toast.makeText(requireContext(), getString(R.string.carlink_band_saved, band), Toast.LENGTH_SHORT).show()
            }
        }
        // 分辨率档（iCAR03，2026-11-17）：改档需重连生效。
        view.findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.cast_resolution_tabs)?.let { tabs ->
            tabs.check(when (app.settings.castResolution) {
                1 -> R.id.cast_resolution_1080
                2 -> R.id.cast_resolution_720
                else -> R.id.cast_resolution_2k
            })
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val want = when (checkedId) {
                    R.id.cast_resolution_1080 -> 1
                    R.id.cast_resolution_720 -> 2
                    else -> 0
                }
                if (app.settings.castResolution == want) return@addOnButtonCheckedListener
                app.settings.castResolution = want
                AppLog.i("Home: 投屏分辨率档 → ${if (want == 1) "1080p" else if (want == 2) "720p" else "2K"}（改档需重连生效）")
                app.icocaBridge.reinitForResolution()
                Toast.makeText(requireContext(), R.string.cast_res_changed, Toast.LENGTH_SHORT).show()
                render(app.icocaBridge.state.value)
            }
        }
        // 投屏帧率快捷档：只写偏好，下次 SDK init/重连时读取；会话中不打断当前连接。
        view.findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.cast_fps_tabs)?.let { tabs ->
            tabs.check(if (app.settings.castFps == 60) R.id.cast_fps_60 else R.id.cast_fps_30)
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val fps = if (checkedId == R.id.cast_fps_60) 60 else 30
                if (app.settings.castFps == fps) return@addOnButtonCheckedListener
                app.settings.castFps = fps
                AppLog.i("Home: 投屏帧率 → ${fps}fps（下次连接生效）")
                render(app.icocaBridge.state.value)
            }
        }
        // 投屏逻辑 DPI 快捷入口（上游 0.8.25 的 cast_dpi_btn，2026-12-20 增量移植）：
        // 与「像素密度」区分——这一项让手机按该 DPI 缩放 CarLink 画面，0 = 自动（车机真实密度）。
        // 只写偏好，下次 SDK init/重连时读 IccoaManager 的 PREF_CAST_DPI，会话中不打断当前连接。
        view.findViewById<com.google.android.material.button.MaterialButton>(R.id.cast_dpi_btn)?.let { btn ->
            fun refreshCastDpiLabel() {
                val dpi = app.settings.castDpi
                btn.text = if (dpi <= 0) getString(R.string.auto) else dpi.toString()
            }
            refreshCastDpiLabel()
            btn.setOnClickListener {
                val labels = arrayOf(
                    getString(R.string.auto),
                    "120", "140", "160", "180", "200", "240", "280", "320"
                )
                val current = app.settings.castDpi
                val idx = if (current <= 0) 0 else labels.indexOf(current.toString()).coerceAtLeast(1)
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.cast_dpi_quick)
                    .setSingleChoiceItems(labels, idx) { dialog, which ->
                        val v = if (which == 0) 0 else labels[which].toInt()
                        if (app.settings.castDpi == v) return@setSingleChoiceItems
                        app.settings.castDpi = v
                        AppLog.i("Home: 投屏逻辑 DPI → ${if (v <= 0) "自动" else v.toString()}（下次连接生效）")
                        refreshCastDpiLabel()
                        dialog.dismiss()
                    }
                    .show()
            }
        }
        // 打开系统热点设置：车机 ROM 各异，给一个直连系统热点页的兜底入口
        //（2026-12-04 用户要求：移除 iCAR03 专属的热点控制工具分发，本应用面向全用户）。
        val openHotspotSettings = View.OnClickListener {
            com.andrerinas.openheadunit.utils.SystemIntentLauncher.open(
                requireContext(),
                Intent("com.android.settings.WIFI_TETHER_SETTINGS")
            )
        }
        view.findViewById<View>(R.id.hotspot_system_settings_button)?.setOnClickListener(openHotspotSettings)
        view.findViewById<View>(R.id.carplay_hotspot_button)?.setOnClickListener(openHotspotSettings)
        view.findViewById<View>(R.id.exit_button).setOnClickListener {
            SystemHome.go(requireContext())
        }
        view.findViewById<View>(R.id.wifi_button).setOnClickListener { openProjection() }
        view.findViewById<View>(R.id.disconnect_button)?.setOnClickListener {
            if (currentMode == ProjectionMode.CARLIFE) {
                // CarLife 的断开控制放在启动页（2026-12-03 用户要求，替代投屏页悬浮按钮）。
                AppLog.i("Home: CarLife 断开连接（启动页按钮）")
                CarLifeManager.disconnect()
                renderCarLifeSessionUi()
            } else if (currentMode == ProjectionMode.CARPLAY) {
                // CarPlay 跟 CarLife 一样：会话持续到用户在这里点「断开 CarPlay」才结束。
                AppLog.i("Home: CarPlay 断开连接（启动页按钮）")
                runCatching { CarPlayRuntime.stop() }
                renderCarPlaySessionUi()
            } else {
                AppLog.i("Home: disconnect tapped — ending the session")
                app.icocaBridge.disconnectSession()
            }
        }
        // Manual Connect：三种「没在广播」的态共用这颗按钮；CarLife 模式下它变成「打开 CarLife 投屏」。
        view.findViewById<View>(R.id.connect_button)?.setOnClickListener {
            when (currentMode) {
                ProjectionMode.CARLIFE -> {
                    // 「打开投屏」：会话已在跑就直接回投屏页（不再重置链路）；
                    // 断开连接用下面那颗「断开连接」按钮（2026-12-03 用户要求：控制放在启动页）。
                    openCarLifeProjection()
                    return@setOnClickListener
                }
                ProjectionMode.CARPLAY -> {
                    openCarPlayProjection()
                    return@setOnClickListener
                }
                ProjectionMode.CARLINK -> {
                    // 已连上时这颗按钮是「打开投屏」：回到正在跑的投屏页，不重连。
                    if (app.icocaBridge.state.value.phase == IcocaBridge.Phase.Connected) {
                        openProjection()
                        return@setOnClickListener
                    }
                }
            }
            when (app.icocaBridge.state.value.phase) {
                IcocaBridge.Phase.WaitingForHotspot -> (activity as? MainActivity)?.retryLinkStart()
                IcocaBridge.Phase.HotspotReady -> (activity as? MainActivity)?.startLinkFromReady()
                else -> if (!app.icocaBridge.connect()) {
                    Toast.makeText(requireContext(), R.string.da_connect_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
        // 长按 = CarPlay 能力自检（列缺项）。主流程不占入口，诊断收在长按里。
        view.findViewById<View>(R.id.connect_button)?.setOnLongClickListener {
            if (currentMode == ProjectionMode.CARPLAY) {
                showCarPlayDiagnostics()
                true
            } else {
                false
            }
        }
        // 手动刷新配对码：立刻重播一次，不必等 30 秒看门狗。
        view.findViewById<View>(R.id.refresh_pin_button)?.setOnClickListener {
            app.icocaBridge.refreshPairing()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { app.icocaBridge.state.collect { render(it) } }
                // CarLink 连接失败事件（0.7.13）：错误码单发事件 —— WLAN 直连反复建链失败时
                // 提示用户切换车载热点（MTK 8321 用户实测：10003 循环 + 手机被反复弹窗骚扰）。
                launch { app.icocaBridge.connectFailed.collect { onCarLinkConnectFailed(it) } }
                // CarLife 会话状态（2026-12-03）：启动页按钮要在「打开投屏 ⇄ 断开连接」之前切换。
                // 有线自动连接：状态变为 connected 时自动打开投屏页。
                launch {
                    var wasConnected = CarLifeManager.state.value.connected
                    CarLifeManager.state.collect { s ->
                        if (!wasConnected && s.connected && currentMode == ProjectionMode.CARLIFE) {
                            AppLog.i("HomeFragment: CarLife 有线自动连接成功 — 自动打开投屏页")
                            openCarLifeProjection()
                        }
                        wasConnected = s.connected
                        renderCarLifeSessionUi()
                    }
                }
                // CarPlay 会话状态（2026-12-03 晚）：会话现在跨页面持续，首页要能看到并断开它。
                launch { CarPlayRuntime.state.collect { renderCarPlaySessionUi() } }
            }
        }

        // Keep the AA service alive so the process (and with it the BLE advertisement) is not
        // reaped while the car sits on the standby screen.
        if (app.settings.autoStartOnBoot || app.settings.autoStartOnScreenOn) {
            ContextCompat.startForegroundService(requireContext(), Intent(requireContext(), AapService::class.java))
        }
    }

    /**
     * Paints one link state onto the standby screen.
     *
     * 配对码：只由 `state.pinCode` 是否存在决定显隐。保留期在 [IcocaBridge.updatePhase] 里，
     * 一次连接尝试失败引起的 `Advertising ⇄ Pairing` 抖动不会再让码闪掉。
     */
    private fun render(state: IcocaBridge.State) {
        val view = view ?: return
        val carlink = currentMode == ProjectionMode.CARLINK

        val status = when {
            currentMode == ProjectionMode.CARLIFE -> getString(R.string.mode_carlife)
            currentMode == ProjectionMode.CARPLAY -> getString(R.string.mode_carplay)
            else -> when (state.phase) {
                IcocaBridge.Phase.Idle,
                IcocaBridge.Phase.Advertising -> getString(R.string.da_ready)

                IcocaBridge.Phase.AwaitingUsb -> getString(R.string.da_waiting_usb)
                IcocaBridge.Phase.WaitingForHotspot -> getString(R.string.da_waiting_hotspot)
                IcocaBridge.Phase.HotspotReady -> getString(R.string.da_hotspot_ready)
                IcocaBridge.Phase.Disconnected -> getString(R.string.da_stopped)
                IcocaBridge.Phase.Pairing -> getString(R.string.da_connecting)
                IcocaBridge.Phase.Connected -> getString(R.string.da_connected)
            }
        }
        if (!hicarSelected) view.findViewById<TextView>(R.id.connection_status)?.text = status

        // 热点提示（iCAR03，2026-11-29 修订：车载热点改为推荐方式）。非 CarLink 模式不显示。
        view.findViewById<TextView>(R.id.hotspot_notice)?.let { notice ->
            if (!carlink) return@let
            val carHotspotMode = !app.settings.usbLinkPreferred &&
                app.settings.wifiConnectionMode == 3 && app.settings.nativeApTransport == 1
            val hotspotState = com.qplay.app.CarHotspotStatus.probe(requireContext())
            val hotspotOn = hotspotState == com.qplay.app.HotspotState.ENABLED
            when {
                carHotspotMode && hotspotOn -> {
                    notice.setText(R.string.hotspot_ap_on_notice)
                    notice.setTextColor(ContextCompat.getColor(requireContext(), R.color.da_ok))
                }
                carHotspotMode && hotspotState == com.qplay.app.HotspotState.UNKNOWN -> {
                    notice.setText(R.string.hotspot_ap_unknown_notice)
                    notice.setTextColor(ContextCompat.getColor(requireContext(), R.color.da_muted))
                }
                carHotspotMode -> {
                    notice.setText(R.string.hotspot_ap_off_notice)
                    notice.setTextColor(ContextCompat.getColor(requireContext(), R.color.da_warn))
                }
                !app.settings.usbLinkPreferred && hotspotOn -> {
                    notice.setText(R.string.hotspot_on_warning)
                    notice.setTextColor(ContextCompat.getColor(requireContext(), R.color.da_warn))
                }
                else -> {
                    notice.setText(
                        if (app.settings.usbLinkPreferred) R.string.hotspot_usb_notice
                        else R.string.hotspot_off_notice
                    )
                    notice.setTextColor(ContextCompat.getColor(requireContext(), R.color.da_muted))
                }
            }
        }

        // 配对码块：非 CarLink 模式一律不显示（CarLife 无码，CarPlay 无会话）。
        val code = state.pinCode
        view.findViewById<View>(R.id.pairing_code_block)?.let { block ->
            val show = carlink && !code.isNullOrBlank()
            if (show) view.findViewById<TextView>(R.id.pairing_code)?.text = code
            block.visibility = if (show) View.VISIBLE else View.GONE
            // 只在「码真的变了 / 显隐真的变了」时落一行日志：判断「码是不是每 1 秒换一个」
            // 只能靠这条，SDK 侧的 onPinCode 是 5 分钟节流过的。
            if (show && code != lastShownPin) {
                AppLog.i("Home: 配对码显示 → $code")
                lastShownPin = code
            } else if (!show && lastShownPin != null) {
                AppLog.i("Home: 配对码隐藏（上一枚 $lastShownPin）")
                lastShownPin = null
            }
        }

        val connected = state.phase == IcocaBridge.Phase.Connected
        // 0.1.0：CarLink 已连接时由 connect_button 承担「打开投屏」，旧 wifi_button 不再显示。
        view.findViewById<View>(R.id.wifi_button)?.visibility = View.GONE

        // 「打开投屏」与「断开连接」各占一半，常驻显示（用户 2026-12-05：切 Tab 后不能消失）。
        // 没有会话时「断开连接」置灰，而不是整颗藏起来。
        view.findViewById<View>(R.id.disconnect_button)?.visibility = View.VISIBLE
        if (currentMode == ProjectionMode.CARLINK) {
            view.findViewById<View>(R.id.disconnect_button)?.let { btn ->
                btn.isEnabled = connected
                btn.alpha = if (connected) 1f else 0.45f
            }
        }

        val stopped = state.phase == IcocaBridge.Phase.Disconnected
        val waitingHotspot = state.phase == IcocaBridge.Phase.WaitingForHotspot
        val hotspotReady = state.phase == IcocaBridge.Phase.HotspotReady

        // CarLife / CarPlay 模式下这颗按钮是模式入口，不是「恢复广播」。
        view.findViewById<View>(R.id.connect_button)?.let { button ->
            if (!carlink) {
                // CarPlay 档这颗按钮 = 「跑一次能力自检」，告诉用户缺哪几项硬件，
                // 而不是点一下就弹一句「不支持」（那样等于什么都没说）。
                button.visibility = View.VISIBLE
                (button as? TextView)?.setText(
                    if (currentMode == ProjectionMode.CARPLAY) R.string.home_carplay_check
                    else R.string.da_open
                )
            } else {
                // CarLink：按钮常驻。连上时它就是「打开投屏」，没连上才是「重新连接」。
                button.visibility = View.VISIBLE
                (button as? TextView)?.setText(
                    when {
                        waitingHotspot -> R.string.hotspot_gate_open_settings
                        connected -> R.string.da_open
                        else -> R.string.da_open
                    }
                )
            }
        }

        // 刷新配对码：会话中 / 停机 / 等热点 / 有线档都没有广播可刷。
        view.findViewById<View>(R.id.refresh_pin_button)?.visibility =
            if (!carlink) View.GONE
            else if (connected || stopped || waitingHotspot || hotspotReady ||
                state.phase == IcocaBridge.Phase.AwaitingUsb
            ) View.GONE else View.VISIBLE

        // 说明文本：三种模式各说各的。CarPlay 的结论已经在 mode_hint 里写全，
        // 同一段话在卡片里连出两遍没有意义 —— 底部那条直接收起。
        view.findViewById<TextView>(R.id.hint_text)?.let { hint ->
            if (hicarSelected) {
                hint.setText(R.string.hicar_hint_common)
                hint.visibility = View.VISIBLE
            } else {
                hint.visibility = if (currentMode == ProjectionMode.CARPLAY) View.GONE else View.VISIBLE
                // CarLife 本轮固定 USB 有线，连接提示不跟随 CarLink 的全局无线/有线偏好。
                val text: CharSequence = when {
                    currentMode == ProjectionMode.CARLIFE -> getString(R.string.da_hint_carlife)
                    stopped -> getString(R.string.da_stopped_hint)
                    waitingHotspot -> getString(R.string.da_waiting_hotspot_hint)
                    hotspotReady -> getString(R.string.da_hotspot_ready_hint)
                    state.phase == IcocaBridge.Phase.AwaitingUsb -> getString(R.string.da_waiting_usb_hint)
                    app.settings.usbLinkPreferred -> getString(R.string.link_mode_usb_hint)
                    else -> getString(R.string.da_hint)
                }
                hint.text = text
            }
        }

        // CarLife / CarPlay 档：会话状态覆盖上面按模式写死的文案（按钮文案 / 状态行）。
        if (currentMode == ProjectionMode.CARLIFE) renderCarLifeSessionUi()
        if (currentMode == ProjectionMode.CARPLAY) renderCarPlaySessionUi()

        // 两颗按钮都没东西可显示时整行收起，避免留一条 64dp 的空行。
        run {
            val v = view ?: return@run
            val row = v.findViewById<View>(R.id.link_action_row)
            val cb = v.findViewById<View>(R.id.connect_button)
            val db = v.findViewById<View>(R.id.disconnect_button)
            row?.visibility = if (hicarSelected) View.GONE
            else if (cb?.visibility == View.VISIBLE || db?.visibility == View.VISIBLE)
                View.VISIBLE else View.GONE
        }
    }

    /**
     * 启动页 CarLife 会话 UI（2026-12-03 用户要求）：
     *  · 「打开投屏」按钮 → 会话在跑时变「断开连接」，再点一次只断开、不进投屏页；
     *  · 状态行 → 显示「已连接」或 CarLifeManager 的实时进度（等待手机连入 / 正在建链 N/7…）。
     */
    private fun renderCarLifeSessionUi() {
        val v = view ?: return
        if (currentMode != ProjectionMode.CARLIFE) return
        val st = CarLifeManager.state.value
        val active = CarLifeManager.isSessionActive()
        // 打开投屏按钮保持「打开投屏」：会话在跑时点它 = 回投屏页，不重置链路。
        v.findViewById<View>(R.id.connect_button)?.let { button ->
            (button as? TextView)?.setText(R.string.da_open)
        }
        // 断开连接与「打开投屏」各占一半：常驻显示，无会话时置灰（2026-12-03 用户要求「拆成两半」）。
        v.findViewById<View>(R.id.disconnect_button)?.let { btn ->
            btn.visibility = View.VISIBLE
            btn.isEnabled = active
            btn.alpha = if (active) 1f else 0.45f
        }
        v.findViewById<TextView>(R.id.connection_status)?.let { status ->
            status.text = when {
                st.connected -> getString(R.string.da_connected)
                active && st.message.isNotBlank() -> st.message
                else -> getString(R.string.mode_carlife)
            }
        }
    }

    /**
     * 启动页 CarPlay 会话 UI（2026-12-03 晚）：
     *  · 会话跨页面持续，所以首页必须能看见它 —— 已连接/正在启动/等 iPhone，直接显示实时状态；
     *  · 「打开投屏」= 回投屏页（画面热挂，不重连）；「断开连接」= 真正停掉 CarPlay 会话。
     */
    private fun renderCarPlaySessionUi() {
        val v = view ?: return
        if (currentMode != ProjectionMode.CARPLAY) return
        val st = CarPlayRuntime.state.value
        val active = CarPlayRuntime.isRunning()
        v.findViewById<View>(R.id.connect_button)?.let { button ->
            (button as? TextView)?.setText(R.string.da_open)
        }
        v.findViewById<View>(R.id.disconnect_button)?.let { btn ->
            btn.visibility = View.VISIBLE
            btn.isEnabled = active
            btn.alpha = if (active) 1f else 0.45f
        }
        v.findViewById<TextView>(R.id.connection_status)?.let { status ->
            status.text = when {
                st.connected -> getString(R.string.da_connected)
                active && st.status.isNotBlank() -> st.status
                else -> getString(R.string.mode_carplay)
            }
        }
    }

    private fun openProjection() {
        OwnScreenStart.start(requireActivity(), IcocaProjectionActivity.intent(requireContext()))
    }

    /** CarLife 投屏页自带 SDK init + AOA 连接（见 CarLifeProjectionActivity.onCreate）。 */
    private fun openCarLifeProjection() {
        CarLifeManager.init(requireContext().applicationContext)
        // 有线模式：会话已在跑就直接回投屏页；没跑就启动连接并打开投屏页（首次点击也能用）。
        if (!CarLifeManager.isSessionActive() && !CarLifeManager.state.value.connected) {
            CarLifeManager.startConnect(wireless = false)
        }
        OwnScreenStart.start(requireActivity(), CarLifeProjectionActivity.intent(requireActivity()))
    }

    /** 有线 CarLife：插线即自动连接，不需要手动点「打开投屏」。 */
    private fun registerCarLifeUsbAutoConnect() {
        val filter = android.content.IntentFilter(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED)
        requireContext().registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                if (intent.action != android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED) return
                if (currentMode != ProjectionMode.CARLIFE) return
                if (CarLifeManager.isSessionActive() || CarLifeManager.state.value.connected) return
                AppLog.i("HomeFragment: CarLife USB 设备接入 — 自动启动有线连接")
                CarLifeManager.startConnect(wireless = false)
            }
        }, filter)
    }

    /** CarPlay 投屏页在 surfaceCreated 里拉起协议栈（见 CarPlayProjectionActivity）。 */
    private fun openCarPlayProjection() {
        OwnScreenStart.start(
            requireActivity(),
            com.andrerinas.openheadunit.carplay.CarPlayProjectionActivity.intent(requireActivity()),
        )
    }

    /**
     * CarPlay 能力自检（2026-12-03）。
     *
     * CarPlay 会话的第一跳是 MFi 认证：iPhone 要一套 Apple 签发的 P-256 设备证书对
     * challenge 签名，验不过就不会把 USB 枚举成 NCM 网卡，后面的 AirPlay 信令一步都走不了。
     * 本机没有 MFi 芯片 → 这条路当前必然不通，与其给一句「不支持」，不如把缺哪几项列清楚：
     * 用户要么去补硬件（CH341 + 认证芯片 / 板载 I2C），要么换成 CarLife/CarLink。
     *
     * 内容用可滚动 TextView 承载 —— 8 项全展开会超出 AlertDialog 的默认高度。
     */
    private fun showCarPlayDiagnostics() {
        val ctx = requireContext()
        val items = com.andrerinas.openheadunit.utils.CarPlayDiagnostics.run(ctx)
        val verdict = com.andrerinas.openheadunit.utils.CarPlayDiagnostics.verdict(items)
        val summary = com.andrerinas.openheadunit.utils.CarPlayDiagnostics.summary(items)
        val body = buildString {
            appendLine("CarPlay 自检 · $summary")
            appendLine()
            appendLine(verdict)
            appendLine()
            items.forEach { appendLine(it.line()) }
        }.trimEnd()

        val text = TextView(ctx).apply {
            text = body
            setTextIsSelectable(true)
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
            textSize = 13f
        }
        val scroll = android.widget.ScrollView(ctx).apply { addView(text) }

        android.app.AlertDialog.Builder(ctx)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    companion object {
        // Retained for existing automation entry points; self projection has no standby control.

        /**
         * WLAN 直连连续多少次 10003（P2P 建链失败）后建议切换车载热点。
         *
         * 阈值太小会把「单次抖动」也当「车机不支持」；太大在 30 秒一轮的空转重播里
         * 用户要多挨几分钟弹窗。3 次 ≈ 1.5~2 分钟，既确认是持续性问题又不拖太久。
         */
        private const val P2P_BRINGUP_FAIL_SUGGEST_THRESHOLD = 3

        /**
         * 切模式停完旧链路后，复查「手机是否还停在 AOA 配件模式」的延迟。
         *
         * 手机退出 accessory 模式要几秒（AOA 没有「主机让设备退出配件模式」的命令，只能等它
         * 自己回落），紧接着查几乎必然还是 0x18D1；800ms 实测足以把「正常回落」和「真的卡死」
         * 分开，再长用户会以为切模式没反应。
         */
        private const val AOA_STUCK_RECHECK_DELAY_MS = 800L
    }
}

/** 小桥：HomeFragment 需要在切模式时按「新起一次链」的语义拉起 ICCOA。 */
internal object MainActivityBridge {
    fun startLink(activity: MainActivity) {
        // ensureIcocaStarted 是 private，这里走公开的 startLinkFromReady / 权限路径即可：
        // 权限不齐时 MainActivity 会自己请求，链路在 onResume 里续上。
        activity.startLinkFromReady()
    }
}
