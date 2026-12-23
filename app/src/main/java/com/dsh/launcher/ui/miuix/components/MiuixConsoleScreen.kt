package com.dsh.launcher.ui.miuix.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.launcher.ui.ConsoleTone
import com.dsh.launcher.ui.ConsoleUiState
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Miuix 命令控制台；所有命令执行、历史和进程操作都在 Activity 原有实现中。 */
@Composable
internal fun MiuixConsoleScreen(
    state: ConsoleUiState,
    input: String,
    onInputChange: (String) -> Unit,
    onBack: () -> Unit,
    onQuickStart: () -> Unit,
    onRestart: () -> Unit,
    onStop: () -> Unit,
    onCheckService: () -> Unit,
    onToggleAdvanced: () -> Unit,
    onCopy: () -> Unit,
    onClear: () -> Unit,
    onRun: () -> Unit,
    onPrevHistory: () -> Unit,
    onNextHistory: () -> Unit,
    onNodeVersion: () -> Unit,
    onTerminal: () -> Unit,
    onPlugins: () -> Unit,
    onCheckUpdate: () -> Unit,
    onCheckUpdateNext: () -> Unit,
    onClearHistory: () -> Unit,
    onExit: () -> Unit,
    onDismissConfirm: () -> Unit,
    onAcceptConfirm: () -> Unit,
) {
    MiuixPage(title = "命令控制台", onBack = onBack) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 20.dp, vertical = 6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                StatusPill(if (state.serviceUp) "dsh 运行中" else "dsh 已停止", if (state.serviceUp) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Spacer(Modifier.weight(1f))
                StatusPill(state.stateText, consoleTone(state.stateTone))
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ConsoleChip("启动服务", MiuixTheme.colorScheme.primary, onQuickStart)
                ConsoleChip("重启", MiuixTheme.colorScheme.primary, onRestart)
                ConsoleChip("停止", MiuixTheme.colorScheme.error, onStop)
                ConsoleChip("服务状态", MiuixTheme.colorScheme.onSurfaceVariantSummary, onCheckService)
                ConsoleChip(if (state.advanced) "收起工具" else "高级工具", MiuixTheme.colorScheme.onSurfaceVariantSummary, onToggleAdvanced)
            }
            if (state.advanced) {
                Spacer(Modifier.height(8.dp))
                Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(12.dp)) {
                    Text("高级工具 · Node、终端、插件与更新", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton("Node 版本", onClick = onNodeVersion, modifier = Modifier.weight(1f))
                        TextButton("打开终端", onClick = onTerminal, modifier = Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton("插件管理", onClick = onPlugins, modifier = Modifier.weight(1f))
                        TextButton("检查更新", onClick = onCheckUpdate, modifier = Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton("更新 next（预发布）", onClick = onCheckUpdateNext, modifier = Modifier.weight(1f))
                        TextButton("清空命令历史", onClick = onClearHistory, modifier = Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(6.dp))
                    TextButton("退出控制台", onClick = onExit, modifier = Modifier.fillMaxWidth(), colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColors(textColor = MiuixTheme.colorScheme.error))
                }
            }
            Spacer(Modifier.height(10.dp))
            Card(Modifier.fillMaxWidth().weight(1f), insideMargin = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("输出", modifier = Modifier.weight(1f), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    TextButton("复制", onClick = onCopy, minWidth = 44.dp, minHeight = 32.dp)
                    TextButton("清屏", onClick = onClear, minWidth = 44.dp, minHeight = 32.dp)
                }
                val scrollState = rememberScrollState()
                var follow by remember { mutableStateOf(true) }
                val threshold = with(LocalDensity.current) { 32.dp.roundToPx() }
                LaunchedEffect(scrollState) {
                    snapshotFlow { (scrollState.maxValue - scrollState.value) to scrollState.maxValue }.collect { (remaining, max) ->
                        follow = max == 0 || remaining <= threshold
                    }
                }
                LaunchedEffect(state.output) {
                    if (follow) scrollState.scrollTo(scrollState.maxValue)
                }
                SelectionContainer(Modifier.fillMaxWidth().weight(1f).verticalScroll(scrollState)) {
                    Text(
                        state.output.ifBlank { "等待输出…" },
                        modifier = Modifier.fillMaxWidth(),
                        fontSize = 12.sp, lineHeight = 18.sp, fontFamily = FontFamily.Monospace,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextField(
                    value = input,
                    onValueChange = onInputChange,
                    modifier = Modifier.weight(1f),
                    label = "输入命令",
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onRun() }),
                )
                Spacer(Modifier.width(6.dp))
                TextButton("上", onClick = onPrevHistory, minWidth = 38.dp, minHeight = 40.dp)
                TextButton("下", onClick = onNextHistory, minWidth = 38.dp, minHeight = 40.dp)
                Spacer(Modifier.width(4.dp))
                top.yukonga.miuix.kmp.basic.Button(
                    onClick = onRun, minWidth = 68.dp, minHeight = 44.dp,
                    colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.buttonColorsPrimary(),
                ) { Text("运行", color = MiuixTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold) }
            }
        }
    }
    state.confirm?.let { confirm ->
        MiuixConfirmDialog(
            show = true, title = confirm.title, message = confirm.message, confirmText = confirm.confirmText,
            danger = true, onDismiss = onDismissConfirm, onConfirm = onAcceptConfirm,
        )
    }
}

@Composable
private fun ConsoleChip(label: String, color: Color, onClick: () -> Unit) {
    Box(Modifier.clickable(onClick = onClick)) { StatusPill(label, color) }
}

@Composable
private fun consoleTone(tone: ConsoleTone): Color = when (tone) {
    ConsoleTone.MUTED -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    ConsoleTone.ACCENT -> MiuixTheme.colorScheme.primary
    ConsoleTone.SUCCESS -> MiuixTheme.colorScheme.primary
    ConsoleTone.ERROR -> MiuixTheme.colorScheme.error
}
