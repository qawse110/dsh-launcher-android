package com.dsh.launcher.ui

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dsh.launcher.control.ControlAccessibility
import com.dsh.launcher.control.ControlApprovals
import com.dsh.launcher.control.ControlEvents
import com.dsh.launcher.control.ControlPrefs
import com.dsh.launcher.control.DeviceControlService
import com.dsh.launcher.control.ShizukuGateway
import com.dsh.launcher.control.ShizukuPhase
import com.dsh.launcher.ui.miuix.components.ControlSettingsScreen
import com.dsh.launcher.ui.miuix.components.ControlSettingsUiState
import com.dsh.launcher.ui.miuix.components.setMiuixContent
import rikka.shizuku.Shizuku
import kotlin.concurrent.thread

class ControlSettingsActivity : AppCompatActivity(), Shizuku.OnRequestPermissionResultListener {
    private var ui by mutableStateOf(ControlSettingsUiState())
    private val handler = Handler(Looper.getMainLooper())
    private var shizukuAwaiting = false
    private var shizukuProbing = false
    private val refreshEvents = object : ControlEvents.Listener { override fun onControlChanged() { refresh() } }
    private val ticker = object : Runnable { override fun run() { refresh(); handler.postDelayed(this, 1000) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { Shizuku.addRequestPermissionResultListener(this) }
        setMiuixContent {
            ControlSettingsScreen(ui, { finish() }, ::toggleEnabled, ::openAccessibility, ::toggleRoot, ::requestShizuku, ::revokeAll)
        }
    }
    override fun onResume() {
        super.onResume()
        // 回到页面或从管理器手动改权限后强制重新验证一次；已成功状态不允许 ticker 周期重复执行特权命令。
        if (ControlPrefs.allowShizuku(this) && !ControlPrefs.shizukuRevoked(this)) ShizukuGateway.clearVerification()
        ControlEvents.listener = refreshEvents; handler.removeCallbacks(ticker); handler.post(ticker); refresh()
        // 进程重建会清空内存中的 rootProbeOk；若用户此前已允许后端，恢复页面时自动重新验证已持久化的 su 授权。
        if (ControlPrefs.allowRoot(this) && !DeviceControlService.rootProbeOk && !ui.busy) {
            probeRootAsync("检测到已允许 Root；正在重新验证实际 su 能力（已保存的授权通常无需再次弹窗）…")
        }
    }
    override fun onPause() { handler.removeCallbacks(ticker); if (ControlEvents.listener === refreshEvents) ControlEvents.listener = null; super.onPause() }
    override fun onDestroy() { runCatching { Shizuku.removeRequestPermissionResultListener(this) }; super.onDestroy() }

    private fun refresh() {
        val enabled = DeviceControlService.running
        val grants = DeviceControlService.sessions.flatMap { DeviceControlService.grantsFor(it) }.distinct().sorted()
        val snap = ShizukuGateway.snapshot()
        var allowed = ControlPrefs.allowShizuku(this)
        val revoked = ControlPrefs.shizukuRevoked(this)
        if (!snap.binderAlive || snap.preV11) {
            shizukuAwaiting = false
            if (!snap.binderAlive) ShizukuGateway.clearVerification()
        }
        // 只有服务明确回答“未授权”才清应用内启用；checkSelfPermission 的 true 缓存不能当作当前权限的充分证据。
        if (allowed && snap.binderAlive && !snap.preV11 && !snap.cachedGranted) {
            ControlPrefs.setAllowShizuku(this, false); allowed = false; ShizukuGateway.clearVerification()
        }
        // 本应用发起请求后若系统弹窗回调丢失，轻量轮询发现已授权可兜底启用；显式应用内撤销永不自动恢复。
        if (!allowed && !revoked && shizukuAwaiting && snap.binderAlive && !snap.preV11 && snap.cachedGranted) {
            ControlPrefs.enableShizuku(this); allowed = true; shizukuAwaiting = false; ShizukuGateway.clearVerification()
        }
        val model = com.dsh.launcher.control.ShizukuControlPolicy.evaluate(
            binderAlive = snap.binderAlive, preV11 = snap.preV11, cachedGranted = snap.cachedGranted,
            appAllowed = allowed, appRevoked = revoked, awaitingResult = shizukuAwaiting, probing = shizukuProbing,
            verified = ShizukuGateway.verified, probeError = ShizukuGateway.probeError,
        )
        val report = if (model.phase == ShizukuPhase.VERIFY_FAILED) model.error else null
        val cleanNotice = if (ui.notice?.startsWith("Shizuku/SUI 已授权并验证") == true && model.phase != ShizukuPhase.READY) null else ui.notice
        ui = ui.copy(
            enabled = enabled, accessibility = ControlAccessibility.available(), rootAllowed = ControlPrefs.allowRoot(this),
            rootAuthorized = enabled && DeviceControlService.rootAllowed(this), rootVerified = ControlPrefs.allowRoot(this) && DeviceControlService.rootProbeOk,
            rootError = DeviceControlService.lastPrivilegeError, shizukuAllowed = allowed,
            shizukuReady = enabled && model.phase == ShizukuPhase.READY, shizuku = model, pending = ControlApprovals.count(), authorizedGrants = grants,
            notice = cleanNotice, error = report ?: ui.error?.takeUnless { it.startsWith("Shizuku/SUI 特权探测失败") },
        )
        if (allowed && GatewayNeedsProbe()) launchProbe()
    }

    private fun GatewayNeedsProbe(): Boolean = ShizukuGateway.needsProbe(ControlPrefs.allowShizuku(this) && !ControlPrefs.shizukuRevoked(this), 10_000L)

    /** 后台只读探测 id -u；结果回主线程发布，离开页面/销毁后的迟到结果丢弃。 */
    private fun launchProbe() {
        if (shizukuProbing) return
        shizukuProbing = true
        ui = ui.copy(shizuku = ui.shizuku.copy(phase = ShizukuPhase.VERIFYING, status = "系统已授权，正在验证 shell uid 特权…", button = "正在验证…", action = com.dsh.launcher.control.ShizukuAction.NONE))
        thread(name = "shizuku-probe") {
            val result = runCatching { ShizukuGateway.probe() }.getOrElse { ShizukuGateway.ProbeResult(false, null, it.message ?: it.javaClass.simpleName) }
            runOnUiThread {
                shizukuProbing = false
                if (result.stale) { refresh(); return@runOnUiThread }
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (result.ok) ui = ui.copy(notice = "Shizuku/SUI 已授权并验证：可通过 shell uid 执行特权操作。", error = null)
                else ui = ui.copy(error = "Shizuku/SUI 特权探测失败：" + (result.detail ?: "未知错误"), notice = null)
                refresh()
            }
        }
    }
    private fun toggleEnabled() {
        if (DeviceControlService.running) {
            DeviceControlService.stopControl(this); ui = ui.copy(notice = "已停止控制、断开桥接并撤销所有会话授权。", error = null); refresh(); return
        }
        AlertDialog.Builder(this).setTitle("开启 AI 手机操控？").setMessage("开启后，AI 可请求读取屏幕、截图、模拟点击/输入和启动应用，也可在每次单独确认后执行 Root/Shizuku 高权限 shell。\n\n屏幕可能包含聊天、密码管理器、支付等敏感内容；即使逐应用确认，高权限 shell 一旦批准可读取设备数据。仅在你本人使用、理解风险并随时能查看手机时开启。\n\n关闭应用、系统回收进程或重启后不会自动恢复。").setNegativeButton("取消", null).setPositiveButton("我了解风险，仅本次开启") { _, _ ->
            runCatching { DeviceControlService.start(this); ui = ui.copy(notice = "控制服务已开启；请继续启用至少一个后端。", error = null) }.onFailure { ui = ui.copy(error = "无法启动控制服务：" + (it.message ?: it.javaClass.simpleName)) }
            refresh()
        }.show()
    }
    private fun openAccessibility() { runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }.onFailure { ui = ui.copy(error = "无法打开无障碍设置：" + it.message) } }
    private fun toggleRoot() {
        if (ui.busy) return
        if (ControlPrefs.allowRoot(this) && DeviceControlService.rootProbeOk) {
            ControlPrefs.setAllowRoot(this, false); DeviceControlService.rootProbeOk = false; DeviceControlService.lastPrivilegeError = null
            ui = ui.copy(notice = "已撤销应用内 Root 后端许可；系统 Root 管理器中的授权需另行撤销。", error = null, rootError = null); refresh(); return
        }
        probeRootAsync(if (ControlPrefs.allowRoot(this)) "正在重新检测 Root；若管理器再次询问请点允许（最长等待 60 秒）…" else "正在请求 Root；请留意 APatch/Magisk/KernelSU 授权弹窗并在 60 秒内点允许…")
    }
    private fun probeRootAsync(message: String) {
        if (ui.busy) return
        ui = ui.copy(busy = true, notice = message, error = null); refresh()
        thread(name = "control-root-probe") {
            val ok = DeviceControlService.probeRoot(this, 60_000L)
            val why = DeviceControlService.lastPrivilegeError
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (ok) {
                    ControlPrefs.setAllowRoot(this, true)
                    ui = ui.copy(busy = false, notice = "Root 已授权并验证：可提供特权截图、输入、应用控制与逐条确认的 shell。", error = null)
                } else {
                    ControlPrefs.setAllowRoot(this, false)
                    ui = ui.copy(busy = false, notice = null, error = "Root 尚不可用：" + (why ?: "未获授权，请在 APatch/Magisk/KernelSU 中允许本应用"), rootError = why ?: "未获授权或 Root 管理器未响应")
                }
                refresh()
            }
        }
    }
    private fun requestShizuku() {
        if (shizukuProbing) return
        val snap = ShizukuGateway.snapshot()
        if (!snap.binderAlive) { ui = ui.copy(error = "未检测到 Shizuku/SUI 服务。请安装并启动 Shizuku 或 SUI 后再试；应用不会自动安装第三方管理器。", notice = null); refresh(); return }
        if (snap.preV11) { ui = ui.copy(error = "当前 Shizuku 版本过旧（v11 以前不受支持），请更新管理器。", notice = null); refresh(); return }
        val allowed = ControlPrefs.allowShizuku(this)
        if (allowed) {
            val needsReverify = !snap.cachedGranted || ShizukuGateway.verified == false
            if (needsReverify) {
                // 缓存可能仍为 GRANTED 但实际执行已失败：强制重新走管理器请求确认，不把旧缓存当成功。
                ControlPrefs.setAllowShizuku(this, false); ShizukuGateway.clearVerification(); shizukuAwaiting = true
                ui = ui.copy(notice = "正在向 Shizuku/SUI 重新确认授权并验证实际特权…", error = null); refresh(); sendPermissionRequest(); return
            }
            // 只有已验证可用的后端再次点击才是用户明确的应用内撤销。
            ControlPrefs.revokeShizuku(this); shizukuAwaiting = false; ShizukuGateway.clearVerification()
            ui = ui.copy(notice = "已撤销应用内 Shizuku/SUI 后端许可；系统授权可在对应管理器中撤销，应用不会自动恢复。", error = null); refresh(); return
        }
        if (snap.cachedGranted) {
            // 系统/管理器已授权：这是启用并实际验证，不是只改布尔值伪报成功。
            ControlPrefs.enableShizuku(this); shizukuAwaiting = false; ShizukuGateway.clearVerification()
            ui = ui.copy(notice = "系统已授权，正在启用并验证 shell uid 特权…", error = null); refresh(); return
        }
        shizukuAwaiting = true; ShizukuGateway.clearVerification()
        ui = ui.copy(notice = "已向 Shizuku/SUI 请求系统授权，请在管理器的弹窗中选择…", error = null); refresh(); sendPermissionRequest()
    }
    private fun sendPermissionRequest() {
        ShizukuGateway.requestPermission(REQUEST_SHIZUKU).onFailure {
            shizukuAwaiting = false; ControlPrefs.setAllowShizuku(this, false); ShizukuGateway.clearVerification()
            ui = ui.copy(error = "请求 Shizuku/SUI 授权失败：" + (it.message ?: it.javaClass.simpleName), notice = null); refresh()
        }
    }
    override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
        if (requestCode != REQUEST_SHIZUKU) return
        shizukuAwaiting = false
        if (grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            ControlPrefs.enableShizuku(this); ShizukuGateway.clearVerification()
            ui = ui.copy(notice = "系统授权已返回，正在验证 shell uid 特权…", error = null); refresh()
        } else {
            ControlPrefs.setAllowShizuku(this, false); ShizukuGateway.clearVerification()
            ui = ui.copy(error = "Shizuku/SUI 授权被拒绝；可再次点击请求，或先在管理器中允许本应用。", notice = null); refresh()
        }
    }
    private fun revokeAll() { DeviceControlService.revokeAll(); ui = ui.copy(notice = "已撤销全部会话应用授权并拒绝所有待确认请求。", error = null); refresh() }
    companion object { private const val REQUEST_SHIZUKU = 4401 }
}
