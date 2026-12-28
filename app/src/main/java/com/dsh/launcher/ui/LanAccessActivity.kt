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
                    enable && ok -> "访问已开启；连接 Wi-Fi 后自动发布固定 .local 地址，Tailscale 在线时自动增加其专属入口。"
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
        notice = "Tailscale 地址已复制：$url（仅同一 tailnet 且 ACL 允许的对端可达，需单独配对）"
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
