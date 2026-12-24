package com.dsh.launcher.ui.miuix.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.launcher.ui.ConsoleTone
import com.dsh.launcher.ui.ConsoleUiState
import com.dsh.launcher.ui.miuix.theme.launcherSemanticColors
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Miuix 命令控制台；命令执行、历史和进程操作都在 Activity 业务层。 */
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
    MiuixPage(title = "命令控制台", onBack = onBack, expandable = false) { padding ->
        // 软键盘弹出时先收起顶部服务操作，把高度让给输出与输入；收起键盘自动恢复。
        val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (!imeVisible) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusPill(if (state.serviceUp) "dsh 运行中" else "dsh 已停止", if (state.serviceUp) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Spacer(Modifier.weight(1f))
                    StatusPill(state.stateText, consoleTone(state.stateTone))
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ConsoleAction("启动服务", primary = true, onClick = onQuickStart)
                    ConsoleAction("重启", primary = true, onClick = onRestart)
                    ConsoleAction("停止", danger = true, onClick = onStop)
                    ConsoleAction("服务状态", onClick = onCheckService)
                    ConsoleAction(if (state.advanced) "收起工具" else "高级工具", onClick = onToggleAdvanced)
                }
            }
            if (state.advanced && !imeVisible) {
                Card(
                    Modifier.padding(horizontal = 12.dp).padding(bottom = 8.dp).fillMaxWidth(),
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text("Node、终端、插件与更新", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton("Node 版本", onClick = onNodeVersion, modifier = Modifier.weight(1f), minHeight = 48.dp)
                        TextButton("打开终端", onClick = onTerminal, modifier = Modifier.weight(1f), minHeight = 48.dp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton("插件管理", onClick = onPlugins, modifier = Modifier.weight(1f), minHeight = 48.dp)
                        TextButton("检查更新", onClick = onCheckUpdate, modifier = Modifier.weight(1f), minHeight = 48.dp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton("更新 next（预发布）", onClick = onCheckUpdateNext, modifier = Modifier.weight(1f), minHeight = 48.dp)
                        TextButton("清空命令历史", onClick = onClearHistory, modifier = Modifier.weight(1f), minHeight = 48.dp)
                    }
                    Spacer(Modifier.height(4.dp))
                    TextButton(
                        "退出控制台", onClick = onExit, modifier = Modifier.fillMaxWidth(), minHeight = 48.dp,
                        colors = ButtonDefaults.textButtonColors(color = MiuixTheme.colorScheme.error, textColor = MiuixTheme.colorScheme.onError),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            ConsoleOutput(state, onCopy, onClear, Modifier.weight(1f))
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MiuixInputField(
                    value = input,
                    onValueChange = onInputChange,
                    modifier = Modifier.weight(1f),
                    label = "输入命令",
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    onImeAction = onRun,
                )
                Spacer(Modifier.width(6.dp))
                TextButton("上", onClick = onPrevHistory, minWidth = 48.dp, minHeight = 48.dp)
                TextButton("下", onClick = onNextHistory, minWidth = 48.dp, minHeight = 48.dp)
                Spacer(Modifier.width(4.dp))
                Button(
                    onClick = onRun, minWidth = 72.dp, minHeight = 48.dp,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) { Text("运行", color = MiuixTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold) }
            }
        }
        val confirm = state.confirm
        MiuixConfirmDialog(
            show = confirm != null, title = confirm?.title.orEmpty(), message = confirm?.message,
            confirmText = confirm?.confirmText.orEmpty(), danger = true,
            onDismiss = onDismissConfirm, onConfirm = onAcceptConfirm,
        )
    }
}

/** 输出区独立拥有一份 Lazy 滚动状态；reverseLayout 让最新行始终贴底且可稳定自动跟随。 */
@Composable
private fun ConsoleOutput(state: ConsoleUiState, onCopy: () -> Unit, onClear: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        modifier.padding(horizontal = 12.dp).padding(bottom = 8.dp).fillMaxWidth(),
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "输出", modifier = Modifier.weight(1f), style = MiuixTheme.textStyles.footnote1,
                fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            TextButton("复制", onClick = onCopy, minWidth = 48.dp, minHeight = 48.dp)
            TextButton("清屏", onClick = onClear, minWidth = 48.dp, minHeight = 48.dp)
        }
        if (state.lines.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text("等待输出…", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            return@Card
        }
        val listState = rememberLazyListState()
        var follow by remember { mutableStateOf(true) }
        val atBottom by remember {
            derivedStateOf { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0 }
        }
        LaunchedEffect(atBottom) { follow = atBottom }
        LaunchedEffect(state.lines.firstOrNull()?.id) {
            if (follow) listState.scrollToItem(0)
        }
        Spacer(Modifier.height(4.dp))
        SelectionContainer(Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), reverseLayout = true) {
                items(items = state.lines, key = { it.id }, contentType = { "console-line" }) { line ->
                    Text(
                        text = line.text.ifEmpty { " " },
                        modifier = Modifier.fillMaxWidth(),
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 12.sp, lineHeight = 17.sp, fontFamily = FontFamily.Monospace),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ConsoleAction(
    label: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    danger: Boolean = false,
) {
    val colors = when {
        danger -> ButtonDefaults.buttonColors(color = MiuixTheme.colorScheme.error, contentColor = MiuixTheme.colorScheme.onError)
        primary -> ButtonDefaults.buttonColorsPrimary()
        else -> ButtonDefaults.buttonColors()
    }
    val contentColor = when {
        danger -> MiuixTheme.colorScheme.onError
        primary -> MiuixTheme.colorScheme.onPrimary
        else -> MiuixTheme.colorScheme.onSecondaryVariant
    }
    Button(
        onClick = onClick,
        cornerRadius = 50.dp, minHeight = 48.dp,
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        colors = colors,
    ) {
        Text(label, style = MiuixTheme.textStyles.footnote1, fontWeight = FontWeight.Medium, color = contentColor)
    }
}

@Composable
private fun consoleTone(tone: ConsoleTone): Color {
    val semantic = launcherSemanticColors()
    return when (tone) {
        ConsoleTone.MUTED -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        ConsoleTone.ACCENT -> MiuixTheme.colorScheme.primary
        ConsoleTone.SUCCESS -> semantic.success
        ConsoleTone.ERROR -> MiuixTheme.colorScheme.error
    }
}
