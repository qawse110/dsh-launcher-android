package com.dsh.launcher.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dsh.launcher.core.AppLog
import com.dsh.launcher.core.LanAccessRuntime
import com.dsh.launcher.ui.miuix.components.LanAccessScreen
import com.dsh.launcher.ui.miuix.components.LanAccessUiState
import com.dsh.launcher.ui.miuix.components.setMiuixContent
import kotlin.concurrent.thread

/** 局域网访问：仅管理开关与固定地址展示；认证/配对全部留给 DSH 官方远程连接。 */
class LanAccessActivity : AppCompatActivity() {
    private var ui by mutableStateOf(LanAccessUiState())
    private var notice: String? = null
    private var busy = false
    private var polling = false
    private val handler = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() {
            if (!polling) return
            refresh()
            handler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refresh()
        setMiuixContent {
            LanAccessScreen(
                state = ui,
                onBack = { finish() },
                onToggle = { checked -> onToggle(checked) },
                onConfirmEnable = { confirmEnable() },
                onCopyFixed = { copyFixedUrl() },
                onCopyTailscale = { copyTailscaleUrl() },
                onCopyTailscaleBootstrap = { copyTailscaleBootstrap() },
                onCopyOwnerLink = { copyOwnerLink() },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        polling = true
        handler.removeCallbacks(poll)
        handler.post(poll)
    }

    override fun onPause() {
        polling = false
        handler.removeCallbacks(poll)
        super.onPause()
    }

    private fun refresh() {
        val st = runCatching { LanAccessRuntime.status(this) }.getOrNull() ?: return
        ui = LanAccessUiState(
            enabled = st.enabled,
            fixedUrl = st.fixedUrl,
            fallbackUrl = st.fallbackUrl,
            authority = st.authority,
            ready = st.ready,
            waitingForLan = st.waitingForLan,
            dshRunning = st.dshRunning,
            relayRunning = st.relayRunning,
            mdnsRunning = st.mdnsRunning,
            activeConnections = st.activeConnections,
            tailscaleIp = st.tailscaleIp,
            tailscaleInterface = st.tailscaleInterface,
            tailscaleUrl = st.tailscaleUrl,
            tailscaleRelayRunning = st.tailscaleRelayRunning,
            tailscaleError = st.tailscaleError,
            tailscaleActiveConnections = st.tailscaleActiveConnections,
            tailscaleBootstrapUrl = st.tailscaleBootstrapUrl,
            error = st.error,
            mdnsError = st.mdnsError,
            busy = busy,
            notice = notice,
            showEnableConfirm = ui.showEnableConfirm,
        )
    }

    private fun onToggle(checked: Boolean) {
        if (busy) return
        if (!checked) {
            // 由确认弹窗的取消按钮走这里：仍处于关闭且无弹窗则不是有效动作。
            if (ui.enabled || ui.showEnableConfirm) {
                if (ui.showEnableConfirm && !ui.enabled) {
                    ui = ui.copy(showEnableConfirm = false)
                    return
                }
                applyEnabled(false)
            }
            return
        }
        if (ui.enabled) return
        ui = ui.copy(showEnableConfirm = true)
    }

    private fun confirmEnable() {
        if (busy) return
        ui = ui.copy(showEnableConfirm = false)
        applyEnabled(true)
    }

    private fun applyEnabled(enable: Boolean) {
        if (busy) return
        if (enable && ui.showEnableConfirm) return
        busy = true
        notice = if (enable) "正在开启局域网入口；如 DSH 正在运行会短暂重启本机 web，已有配对记录保留…" else "正在关闭局域网入口…"
        refresh()
        val app = applicationContext
        thread(name = "lan-access-toggle") {
            val ok = runCatching { LanAccessRuntime.setEnabled(app, enable) { msg -> AppLog.i("LanAccess", msg) } }.getOrDefault(false)
            val st = runCatching { LanAccessRuntime.status(app) }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                notice = when {
                    enable && ok -> "访问已开启；Wi-Fi 使用固定 .local 地址，Tailscale 在线时自动发布 HTTPS PWA 入口。自己的设备请先信任根证书引导页，再显式复制所有者登录链接以安装并完整使用 DSH 应用。"
                    enable -> "开启未完成：" + (st?.error ?: "启动流程可能正忙，请稍后重试")
                    ok -> "局域网入口已关闭；手机本机访问保持可用。"
                    else -> "关闭时遇到异常，请重试。"
                }
                refresh()
            }
        }
    }

    private fun copyTailscaleUrl() {
        val st = runCatching { LanAccessRuntime.status(this) }.getOrNull() ?: return
        val url = st.tailscaleUrl ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        runCatching { cm.setPrimaryClip(ClipData.newPlainText("DSH Tailscale 地址", url)) }
        notice = "Tailscale HTTPS 基础地址已复制：$url（供 DSH 官方配对或受限访问；官方配对的 non-owner 会话不能使用全部界面，可能收到 forbidden。要在自己的设备完整安装为应用，请使用“复制所有者登录链接”）"
        refresh()
    }

    /** 仅由用户显式点击复制临时所有者登录链接；原始令牌只在内存与系统剪贴板，不进 UI state、日志或文件。 */
    private fun copyOwnerLink() {
        val app = applicationContext
        thread(name = "lan-copy-owner-link") {
            val link = runCatching { LanAccessRuntime.remoteOwnerLink(app) }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (link == null) {
                    notice = "当前没有可用的 DSH 所有者登录链接；请确认 Tailscale 在线、DSH 已完成启动且 HTTPS 入口正在监听后重试。"
                } else {
                    runCatching { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("DSH 所有者临时登录链接（含令牌）", link)) }
                    notice = "已复制 DSH 所有者登录链接。链接含临时令牌，等同本机 DSH 所有者权限：可查看/修改工作区、文件、命令与已配置凭据，仅在自己的受信设备打开，勿公开粘贴或留在共享剪贴板。令牌随 DSH 重启失效；已有登录 Cookie 按 DSH 官方期限有效。请在准备安装或已安装 DSH 应用的同一浏览器环境打开。"
                }
                refresh()
            }
        }
    }

    /** 只复制公开根证书引导地址，不含任何 DSH 登录令牌或 cookie；供 Tailscale HTTPS/PWA 首次信任使用。 */
    private fun copyTailscaleBootstrap() {
        val st = runCatching { LanAccessRuntime.status(this) }.getOrNull() ?: return
        val url = st.tailscaleBootstrapUrl
        if (url == null) { notice = "根证书引导页当前未运行；请确认 Tailscale 在线、DSH 已就绪且局域网访问已开启。"; refresh(); return }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        runCatching { cm.setPrimaryClip(ClipData.newPlainText("DSH 根证书引导（公开）", url)) }
        notice = "已复制根证书引导地址（公开、不含登录令牌）：$url 。请先在该远程设备安装并信任根证书；自己的设备再打开上方复制的所有者登录链接，完整登录后安装 DSH 应用。官方配对仅用于受限设备，部分界面可能返回 forbidden。"
        refresh()
    }

    private fun copyFixedUrl() {
        val st = runCatching { LanAccessRuntime.status(this) }.getOrNull() ?: return
        if (st.fixedUrl.isBlank()) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        runCatching { cm.setPrimaryClip(ClipData.newPlainText("DSH 局域网固定地址", st.fixedUrl)) }
        notice = "固定地址已复制：${st.fixedUrl}（请确认对方与手机在同一 Wi-Fi）"
        refresh()
    }
}
