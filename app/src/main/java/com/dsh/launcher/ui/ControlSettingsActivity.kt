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
import com.dsh.launcher.ui.miuix.components.ControlSettingsScreen
import com.dsh.launcher.ui.miuix.components.ControlSettingsUiState
import com.dsh.launcher.ui.miuix.components.setMiuixContent
import rikka.shizuku.Shizuku
import kotlin.concurrent.thread

class ControlSettingsActivity : AppCompatActivity(), Shizuku.OnRequestPermissionResultListener {
    private var ui by mutableStateOf(ControlSettingsUiState())
    private val handler = Handler(Looper.getMainLooper())
    private val refreshEvents = object : ControlEvents.Listener { override fun onControlChanged() { refresh() } }
    private val ticker = object : Runnable { override fun run() { refresh(); handler.postDelayed(this, 1000) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { Shizuku.addRequestPermissionResultListener(this) }
        setMiuixContent {
            ControlSettingsScreen(ui, { finish() }, ::toggleEnabled, ::openAccessibility, ::toggleRoot, ::requestShizuku, ::revokeAll)
        }
    }
    override fun onResume() { super.onResume(); ControlEvents.listener = refreshEvents; handler.post(ticker); refresh() }
    override fun onPause() { handler.removeCallbacks(ticker); if (ControlEvents.listener === refreshEvents) ControlEvents.listener = null; super.onPause() }
    override fun onDestroy() { runCatching { Shizuku.removeRequestPermissionResultListener(this) }; super.onDestroy() }

    private fun refresh() {
        val enabled = DeviceControlService.running
        val grants = DeviceControlService.sessions.flatMap { DeviceControlService.grantsFor(it) }.distinct().sorted()
        ui = ui.copy(
            enabled = enabled, accessibility = ControlAccessibility.available(), rootAllowed = ControlPrefs.allowRoot(this),
            rootAuthorized = enabled && DeviceControlService.rootAllowed(this), shizukuAllowed = ControlPrefs.allowShizuku(this),
            shizukuReady = enabled && DeviceControlService.shizukuReady(this), pending = ControlApprovals.count(), authorizedGrants = grants,
        )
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
        if (ControlPrefs.allowRoot(this)) { ControlPrefs.setAllowRoot(this, false); ui = ui.copy(notice = "已撤销应用内 Root 后端许可；系统 Root 管理器中的授权需另行撤销。", error = null); refresh(); return }
        ui = ui.copy(busy = true, error = null, notice = "正在请求 Root（手机上的 Root 管理器可能弹出授权）…"); refresh()
        thread(name = "control-root-probe") {
            val ok = DeviceControlService.probeRoot(this)
            runOnUiThread { if (isFinishing || isDestroyed) return@runOnUiThread; if (ok) { ControlPrefs.setAllowRoot(this, true); ui = ui.copy(busy = false, notice = "Root 已授权；可提供特权截图、输入、应用控制与逐条确认的 shell。", error = null) } else ui = ui.copy(busy = false, notice = null, error = "Root 不可用或未获授权（需在 APatch/Magisk/KernelSU 中允许本应用）。") ; refresh() }
        }
    }
    private fun requestShizuku() {
        if (ControlPrefs.allowShizuku(this)) { ControlPrefs.setAllowShizuku(this, false); ui = ui.copy(notice = "已撤销应用内 Shizuku/SUI 后端许可；系统授权可在对应管理器中撤销。", error = null); refresh(); return }
        val ping = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!ping) { ui = ui.copy(error = "未检测到 Shizuku/SUI 服务。请安装并启动 Shizuku 或 SUI 后再试；应用不会自动安装第三方管理器。", notice = null); return }
        val granted = runCatching { Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        if (granted) { ControlPrefs.setAllowShizuku(this, true); ui = ui.copy(notice = "Shizuku/SUI 已授权，可提供 shell uid 的特权操作。", error = null); refresh(); return }
        runCatching { Shizuku.requestPermission(REQUEST_SHIZUKU) }.onFailure { ui = ui.copy(error = "请求 Shizuku 授权失败：" + (it.message ?: it.javaClass.simpleName)) }
    }
    override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
        if (requestCode != REQUEST_SHIZUKU) return
        if (grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED) { ControlPrefs.setAllowShizuku(this, true); ui = ui.copy(notice = "Shizuku/SUI 已授权；本版通过 binder API 检测 shell uid，可用性以实际探测为准。", error = null) }
        else ui = ui.copy(error = "Shizuku/SUI 授权被拒绝。", notice = null)
        refresh()
    }
    private fun revokeAll() { DeviceControlService.revokeAll(); ui = ui.copy(notice = "已撤销全部会话应用授权并拒绝所有待确认请求。", error = null); refresh() }
    companion object { private const val REQUEST_SHIZUKU = 4401 }
}
