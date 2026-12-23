package com.dsh.launcher.ui.miuix.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.launcher.R
import com.dsh.launcher.ui.EnvAction
import com.dsh.launcher.ui.EnvChipUi
import com.dsh.launcher.ui.MainActivityUiState
import com.dsh.launcher.ui.MainTone
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 启动器主界面：Miuix 负责呈现，DSH/Magpie 服务流程仍完全由 MainActivity 控制。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MiuixMainScreen(
    state: MainActivityUiState,
    onPrimary: () -> Unit,
    onOpenConsole: () -> Unit,
    onTerminal: () -> Unit,
    onPlugins: () -> Unit,
    onOverlay: () -> Unit,
    onSettings: () -> Unit,
    onHelp: () -> Unit,
    onCore: () -> Unit,
    onStop: () -> Unit,
    onEnvAction: (EnvAction) -> Unit,
    onRollback: () -> Unit,
    onConfirmTemp: () -> Unit,
    onDismissDialog: () -> Unit,
    onAcceptDialog: () -> Unit,
    onRefresh: () -> Unit,
) {
    MiuixPage(
        title = "启动器",
        actions = { TextButton("刷新", onClick = onRefresh) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(MiuixTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) { Text("D", color = MiuixTheme.colorScheme.onPrimary, fontSize = 22.sp, fontWeight = FontWeight.Black) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("DeepSeek Harness", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text("本地智能体工作台", modifier = Modifier.padding(top = 2.dp), fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
            Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(11.dp).clip(CircleShape).background(toneColor(state.tone)))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        state.title, modifier = Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold,
                        color = if (state.tone == MainTone.ERROR) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.width(8.dp))
                    StatusPill(state.statusBadge, toneColor(state.tone))
                }
                if (state.subtitle.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(state.subtitle, fontSize = 13.5.sp, lineHeight = 20.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
                if (state.showProgress) {
                    Spacer(Modifier.height(14.dp))
                    ProgressLine(null)
                    if (state.flowTimer != null) {
                        Spacer(Modifier.height(7.dp))
                        Text(state.flowTimer, modifier = Modifier.fillMaxWidth(), fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, textAlign = TextAlign.End)
                    }
                }
                if (state.showLog && state.miniLog.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainerHighest).padding(12.dp),
                    ) {
                        Text("实时进度", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Text(
                            state.miniLog, modifier = Modifier.padding(top = 6.dp),
                            fontSize = 10.5.sp, lineHeight = 15.sp, fontFamily = FontFamily.Monospace,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 6,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                PrimaryButton(state.primaryLabel, onPrimary, enabled = state.primaryEnabled)
            }
            state.rollback?.let { rollback ->
                Spacer(Modifier.height(12.dp))
                Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
                    Text("⏪ 临时更新 · 回滚保护中", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.error)
                    Text(rollback.confirmLine, modifier = Modifier.padding(top = 7.dp), fontSize = 12.sp, lineHeight = 18.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    if (rollback.warning != null) {
                        Text(rollback.warning, modifier = Modifier.padding(top = 6.dp), fontSize = 12.sp, lineHeight = 18.sp, color = MiuixTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondaryButton(rollback.rollbackLabel, onRollback, Modifier.weight(1f))
                        PrimaryButton("确认此版本", onConfirmTemp, Modifier.weight(1f))
                    }
                }
            }
            SectionTitle("快捷工具")
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                ToolTile(R.drawable.ic_ux_console, "命令控制台", "日志与诊断", onOpenConsole, Modifier.weight(1f))
                ToolTile(R.drawable.ic_ux_terminal, "终端", "命令行工具", onTerminal, Modifier.weight(1f))
            }
            Spacer(Modifier.height(9.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                ToolTile(R.drawable.ic_ux_plugins, "插件与扩展", "管理与安装", onPlugins, Modifier.weight(1f))
                ToolTile(R.drawable.ic_ux_overlay, "悬浮窗与桌宠", "外观与显示", onOverlay, Modifier.weight(1f))
            }
            Spacer(Modifier.height(9.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                ToolTile(R.drawable.ic_ux_guide, "操作指南", if (state.helpExpanded) "收起使用与保活说明" else "使用与保活", onHelp, Modifier.weight(1f))
                ToolTile(R.drawable.ic_ux_settings, "设置", "按需工具与选项", onSettings, Modifier.weight(1f))
            }
            Spacer(Modifier.height(9.dp))
            ToolTile(
                R.drawable.ic_ux_update, "DSH 核心", state.updateSubtitle, onCore,
                modifier = Modifier.fillMaxWidth(), enabled = state.updateEnabled, subtitleColor = toneColor(state.updateTone),
            )
            if (state.showStop) {
                Spacer(Modifier.height(10.dp))
                DangerButton("停止本地服务", onStop)
            }
            if (state.helpExpanded) {
                Spacer(Modifier.height(10.dp))
                Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
                    Text("使用与保活", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "① 首次使用：点「安装并启动」即可自动完成 Node 解压、dsh 安装、内置插件装配与兼容修复，随后启动服务并进入工作台。\n" +
                        "② 之后每次打开会自动快速启动，就绪后直接进入 WebUI，通常约 10–20 秒。\n" +
                        "③ 「命令控制台」查看完整安装/运行日志，「终端」提供命令行环境；「DSH 核心」可检查或执行更新。\n" +
                        "④ 「停止本地服务」会结束后台进程与保活，正在运行的任务会被中断。\n\n" +
                        "提示：\n· 全程免 Termux 配置，内置 aarch64 Node 运行时。\n· 安装日志：/sdcard/Download/DshLauncher/install_log.txt\n· 悬浮窗、无障碍、电池优化可在「运行环境」点琥珀色状态项按需授权，不影响先进入工作台。",
                        modifier = Modifier.padding(top = 10.dp), fontSize = 12.5.sp, lineHeight = 20.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            SectionTitle("运行环境")
            if (state.envChips.isEmpty()) {
                StatusLine("正在检查运行环境…")
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    state.envChips.forEach { chip ->
                        val clickable = chip.action != EnvAction.NONE
                        Box(
                            Modifier.clip(RoundedCornerShape(50)).then(
                                if (clickable) Modifier.clickable(role = Role.Button) { onEnvAction(chip.action) } else Modifier,
                            ),
                        ) { StatusPill(chip.label, toneColor(chip.tone)) }
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
    state.confirm?.let { confirm ->
        MiuixConfirmDialog(
            show = true, title = confirm.title, message = confirm.message, confirmText = confirm.confirmText,
            dismissText = confirm.dismissText, dismissible = confirm.dismissible, danger = confirm.danger,
            onDismiss = onDismissDialog, onConfirm = onAcceptDialog,
        )
    }
}

@Composable
private fun ToolTile(
    icon: Int,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    subtitleColor: Color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
) {
    Card(
        modifier = modifier.alpha(if (enabled) 1f else 0.55f),
        insideMargin = PaddingValues(14.dp),
        onClick = if (enabled) onClick else null,
        showIndication = enabled,
    ) {
        Image(painterResource(icon), contentDescription = null, modifier = Modifier.size(22.dp))
        Text(title, modifier = Modifier.padding(top = 10.dp), fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(subtitle, modifier = Modifier.padding(top = 3.dp), fontSize = 11.5.sp, lineHeight = 16.sp, color = subtitleColor)
    }
}

@Composable
private fun toneColor(tone: MainTone): Color = when (tone) {
    MainTone.NEUTRAL -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    MainTone.ACCENT -> MiuixTheme.colorScheme.primary
    MainTone.SUCCESS -> MiuixTheme.colorScheme.primary
    MainTone.WARNING, MainTone.ERROR -> MiuixTheme.colorScheme.error
}
