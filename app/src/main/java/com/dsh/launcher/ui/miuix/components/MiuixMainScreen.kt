package com.dsh.launcher.ui.miuix.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dsh.launcher.R
import com.dsh.launcher.ui.EnvAction
import com.dsh.launcher.ui.EnvChipUi
import com.dsh.launcher.ui.MainActivityUiState
import com.dsh.launcher.ui.MainTone
import com.dsh.launcher.ui.miuix.theme.launcherSemanticColors
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 启动器主界面：页面只负责呈现状态，安装/启动/Magpie 流程仍由 MainActivity 持有。 */
@Composable
internal fun MiuixMainScreen(
    state: MainActivityUiState,
    onPrimary: () -> Unit,
    onOpenConsole: () -> Unit,
    onTerminal: () -> Unit,
    onPlugins: () -> Unit,
    onOverlay: () -> Unit,
    onLanAccess: () -> Unit,
    onFrpAccess: () -> Unit,
    onControl: () -> Unit,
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
        Column(Modifier.fillMaxSize().padding(padding).verticalScrollCompat().padding(bottom = 28.dp)) {
            Box(Modifier.padding(horizontal = 12.dp)) {
                PageIntro(
                    kicker = "DEEPSEEK HARNESS",
                    title = "本地智能体工作台",
                    body = "服务与数据保留在这台设备上；安装、更新和运行状态都可以在这里管理。",
                )
            }
            StatusCard(state, onPrimary)
            state.rollback?.let { RollbackCard(it, onRollback, onConfirmTemp) }
            SectionTitle("快捷入口")
            GroupCard {
                ToolRow(R.drawable.ic_ux_console, "命令控制台", "安装日志、运行诊断与历史记录", onOpenConsole)
                HorizontalDivider()
                ToolRow(R.drawable.ic_ux_terminal, "终端", "设备上的命令行环境", onTerminal)
                HorizontalDivider()
                ToolRow(R.drawable.ic_ux_plugins, "插件与扩展", "管理已安装插件与可选工具", onPlugins)
                HorizontalDivider()
                ToolRow(R.drawable.ic_ux_overlay, "悬浮窗与桌宠", "外观、显示与交互设置", onOverlay)
                HorizontalDivider()
                ToolRow(R.drawable.ic_ux_lan, "局域网访问", "固定地址 · 官方远程配对", onLanAccess)
                HorizontalDivider()
                ToolRow(R.drawable.ic_ux_frp, "FRP 远程访问", "frpc · 公网固定入口（TCP / HTTPS）", onFrpAccess)
                HorizontalDivider()
                ToolRow(R.drawable.ic_ux_control, "手机操控（实验）", "AI 读屏/手势 · 无障碍、Root、Shizuku；默认关闭", onControl)
                HorizontalDivider()
                ToolRow(R.drawable.ic_ux_settings, "设置", "按需工具、环境与启动选项", onSettings)
            }
            SectionTitle("帮助与核心")
            GroupCard {
                ActionRow(
                    title = if (state.helpExpanded) "使用与保活说明" else "使用与保活",
                    subtitle = if (state.helpExpanded) "收起安装、启动与后台保活说明" else "安装、启动与后台保活说明",
                    onClick = onHelp,
                    leading = { ToolGlyph(R.drawable.ic_ux_guide) },
                    trailing = { Text(if (state.helpExpanded) "收起" else "展开", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantActions) },
                )
                if (state.helpExpanded) HelpCard()
                HorizontalDivider()
                ActionRow(
                    title = "DSH 核心",
                    subtitle = state.updateSubtitle,
                    enabled = state.updateEnabled,
                    onClick = onCore,
                    leading = { ToolGlyph(R.drawable.ic_ux_update) },
                    trailing = { ToneDot(state.updateTone) },
                )
            }
            if (state.showStop) {
                Spacer(Modifier.height(12.dp))
                Box(Modifier.padding(horizontal = 12.dp)) {
                    DangerButton("停止本地服务", onStop)
                }
            }
            SectionTitle("运行环境")
            EnvironmentCard(state.envChips, onEnvAction)
        }
        val confirm = state.confirm
        MiuixConfirmDialog(
            show = confirm != null, title = confirm?.title.orEmpty(), message = confirm?.message,
            confirmText = confirm?.confirmText.orEmpty(), dismissText = confirm?.dismissText,
            dismissible = confirm?.dismissible ?: true, danger = confirm?.danger ?: false,
            onDismiss = onDismissDialog, onConfirm = onAcceptDialog,
        )
    }
}

@Composable
private fun StatusCard(state: MainActivityUiState, onPrimary: () -> Unit) {
    Card(
        modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(),
        insideMargin = PaddingValues(horizontal = 18.dp, vertical = 18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ToneDot(state.tone, size = 10.dp)
            Spacer(Modifier.width(9.dp))
            Text(
                state.title, modifier = Modifier.weight(1f), style = MiuixTheme.textStyles.title2,
                color = if (state.tone == MainTone.ERROR) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.width(8.dp))
            StatusPill(state.statusBadge, toneColor(state.tone))
        }
        if (state.subtitle.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(state.subtitle, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        if (state.showProgress) {
            Spacer(Modifier.height(14.dp))
            ProgressLine(null)
            if (state.flowTimer != null) {
                Spacer(Modifier.height(7.dp))
                Text(state.flowTimer, modifier = Modifier.fillMaxWidth(), style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, textAlign = TextAlign.End)
            }
        }
        if (state.showLog && state.miniLog.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainerHighest).padding(12.dp),
            ) {
                Text("实时进度", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Text(
                    state.miniLog, modifier = Modifier.padding(top = 6.dp),
                    style = MiuixTheme.textStyles.footnote2, fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 6,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        PrimaryButton(state.primaryLabel, onPrimary, enabled = state.primaryEnabled)
    }
}

@Composable
private fun RollbackCard(rollback: com.dsh.launcher.ui.RollbackUi, onRollback: () -> Unit, onConfirmTemp: () -> Unit) {
    val colors = launcherSemanticColors()
    Spacer(Modifier.height(12.dp))
    Card(
        modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(),
        insideMargin = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ToneDot(MainTone.WARNING, size = 9.dp)
            Spacer(Modifier.width(8.dp))
            Text("临时更新 · 回滚保护中", style = MiuixTheme.textStyles.headline2, color = colors.warning)
        }
        Text(rollback.confirmLine, modifier = Modifier.padding(top = 7.dp), style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        if (rollback.warning != null) {
            Text(rollback.warning, modifier = Modifier.padding(top = 6.dp), style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.error)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(rollback.rollbackLabel, onRollback, Modifier.weight(1f))
            PrimaryButton("确认此版本", onConfirmTemp, Modifier.weight(1f))
        }
    }
}

@Composable
private fun HelpCard() {
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text("使用与保活", style = MiuixTheme.textStyles.headline2)
        Text(
            "① 首次使用：点「安装并启动」即可自动完成 Node 解压、dsh 安装、内置插件装配与兼容修复，随后启动服务并进入工作台。\n" +
                "② 之后每次打开会自动快速启动，就绪后直接进入 WebUI，通常约 10–20 秒。\n" +
                "③ 「命令控制台」查看完整安装/运行日志，「终端」提供命令行环境；「DSH 核心」可检查或执行更新。\n" +
                "④ 「停止本地服务」会结束后台进程与保活，正在运行的任务会被中断。\n\n" +
                "提示：\n· 全程免 Termux 配置，内置 aarch64 Node 运行时。\n· 安装日志：/sdcard/Download/DshLauncher/install_log.txt\n· 悬浮窗、无障碍、电池优化可在「运行环境」点按状态项按需授权，不影响先进入工作台。",
            modifier = Modifier.padding(top = 8.dp), style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun EnvironmentCard(chips: List<EnvChipUi>, onEnvAction: (EnvAction) -> Unit) {
    GroupCard {
        if (chips.isEmpty()) {
            ActionRow(title = "正在检查运行环境…", enabled = false)
        } else {
            chips.forEachIndexed { index, chip ->
                if (index > 0) HorizontalDivider()
                val clickable = chip.action != EnvAction.NONE
                ActionRow(
                    title = chip.label,
                    subtitle = if (clickable) "点按前往系统设置处理" else null,
                    enabled = true,
                    onClick = if (clickable) ({ onEnvAction(chip.action) }) else null,
                    leading = { ToneDot(chip.tone, size = 8.dp) },
                    trailingText = if (clickable) "去设置" else null,
                )
            }
        }
    }
}

@Composable
private fun ToolRow(icon: Int, title: String, subtitle: String, onClick: () -> Unit, enabled: Boolean = true) {
    ActionRow(title = title, subtitle = subtitle, onClick = onClick, enabled = enabled, leading = { ToolGlyph(icon) })
}

@Composable
private fun ToolGlyph(icon: Int) {
    // 旧快捷入口资源是白色单色矢量；必须交给 Miuix Icon 按主题着色，浅色模式才可读。
    Icon(
        painter = painterResource(icon),
        contentDescription = null,
        modifier = Modifier.size(22.dp),
        tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
    )
    Spacer(Modifier.width(14.dp))
}

@Composable
private fun ToneDot(tone: MainTone, size: androidx.compose.ui.unit.Dp = 9.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(toneColor(tone)))
}

@Composable
private fun toneColor(tone: MainTone): Color {
    val colors = launcherSemanticColors()
    return when (tone) {
        MainTone.NEUTRAL -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        MainTone.ACCENT -> MiuixTheme.colorScheme.primary
        MainTone.SUCCESS -> colors.success
        MainTone.WARNING -> colors.warning
        MainTone.ERROR -> MiuixTheme.colorScheme.error
    }
}

/** 页面唯一滚动容器；所有内容共享同一份滚动状态。 */
@Composable
private fun Modifier.verticalScrollCompat(): Modifier = this.verticalScroll(rememberScrollState())
