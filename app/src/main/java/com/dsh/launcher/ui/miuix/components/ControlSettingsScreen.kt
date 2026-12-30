package com.dsh.launcher.ui.miuix.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dsh.launcher.control.ShizukuControlPolicy
import com.dsh.launcher.control.ShizukuUiModel
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

data class ControlSettingsUiState(
    val enabled: Boolean = false,
    val accessibility: Boolean = false,
    val rootAllowed: Boolean = false,
    val rootAuthorized: Boolean = false,
    val rootVerified: Boolean = false,
    val rootError: String? = null,
    val shizukuAllowed: Boolean = false,
    val shizukuReady: Boolean = false,
    val shizuku: ShizukuUiModel = ShizukuControlPolicy.evaluate(false, false, false, false, false),
    val pending: Int = 0,
    val authorizedGrants: List<String> = emptyList(),
    val busy: Boolean = false,
    val notice: String? = null,
    val error: String? = null,
)

@Composable
fun ControlSettingsScreen(state: ControlSettingsUiState, onBack: () -> Unit, onToggle: () -> Unit, onOpenA11y: () -> Unit, onRoot: () -> Unit, onShizuku: () -> Unit, onRevoke: () -> Unit) {
    MiuixPage(title = "手机操控（实验）", onBack = onBack) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle("风险与总开关")
            GroupCard { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("AI 可读取当前应用界面与截图、模拟点击和输入；Root/Shizuku shell 等同设备最高权限。开启后可操作任意已获你确认的应用，远程访问 DSH 时持有会话者也能发起请求。只在工具调用时读取当前屏幕，不后台录屏；所有高权限命令每次弹出原生确认。", style = MiuixTheme.textStyles.body2)
                PrimaryButton(if (state.enabled) "停止操控并撤销会话授权" else "开启手机操控…", onClick = onToggle, enabled = !state.busy)
                StatusLine(if (state.enabled) "运行中：仅本次服务进程有效；重启/进程结束后不会自动恢复。" else "已关闭：模型工具无法读取界面或注入操作。")
                StatusLine("待确认请求：" + state.pending + " · 当前已授权应用：" + state.authorizedGrants.size + " 个")
            } }
            state.notice?.let { Text(it, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.primary) }
            state.error?.let { Text(it, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error) }
            SectionTitle("可选后端")
            GroupCard { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("无障碍（独立服务，不改变保活无障碍权限）", style = MiuixTheme.textStyles.title2)
                StatusLine(if (state.accessibility) "已连接：提供语义节点树、手势、文本输入与 Android 11+ 截图。" else "未启用：在系统无障碍设置中开启「DSH 手机操控」，用户主动启用。")
                SecondaryButton("打开系统无障碍设置", onClick = onOpenA11y)
                HorizontalDivider()
                Text("Root（APatch / Magisk / KernelSU）", style = MiuixTheme.textStyles.title2)
                StatusLine(if (state.rootVerified) "已授权并验证：可截图、注入手势/按键、启动/停止应用与每条确认的 shell。" else if (state.rootAllowed) "已允许但当前 Root 尚未验证可用" + (state.rootError?.let { "：" + it } ?: "。") else state.rootError ?: "未允许")
                SecondaryButton(if (state.rootVerified) "撤销 Root 后端" else if (state.rootAllowed) "重新检测 Root" else "授权 / 检测 Root", onClick = onRoot, enabled = !state.busy)
                HorizontalDivider()
                Text("Shizuku / SUI", style = MiuixTheme.textStyles.title2)
                StatusLine(state.shizuku.status)
                SecondaryButton(state.shizuku.button, onClick = onShizuku, enabled = !state.busy && state.shizuku.action != com.dsh.launcher.control.ShizukuAction.NONE)
                HorizontalDivider()
                Text("ADB 后端", style = MiuixTheme.textStyles.title2)
                StatusLine("下一阶段支持：本版仅预留统一接口，不会声称 ADB 可用。")
            } }
            SectionTitle("当前会话授权")
            GroupCard { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusLine("同时只能操作前台应用；每个应用需独立确认，授权仅本次 DSH 控制会话。")
                if (state.authorizedGrants.isEmpty()) StatusLine("暂无已授权应用。") else for (g in state.authorizedGrants) Text("• " + g, style = MiuixTheme.textStyles.body2)
                SecondaryButton("撤销全部应用授权并取消待确认请求", onClick = onRevoke, enabled = state.enabled && (state.authorizedGrants.isNotEmpty() || state.pending > 0))
                StatusLine("关闭总开关会立即取消待确认请求并断开桥接；无障碍系统开关仍需用户自行关闭。")
            } }
        }
    }
}
