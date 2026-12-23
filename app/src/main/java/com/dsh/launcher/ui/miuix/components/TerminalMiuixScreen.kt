package com.dsh.launcher.ui.miuix.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.dsh.launcher.ui.TerminalDialogKind
import com.dsh.launcher.ui.TerminalUiState
import com.termux.view.TerminalView
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.extra.SuperDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val TERMINAL_KEYS: List<Pair<String, String>> = listOf(
    "ESC" to "\u001b", "TAB" to "\t",
    "↑" to "\u001b[A", "↓" to "\u001b[B", "←" to "\u001b[D", "→" to "\u001b[C",
    "|" to "|", "/" to "/", "-" to "-", "_" to "_",
    "\"" to "\"", "'" to "'",
    "(" to "(", ")" to ")",
    "[" to "[", "]" to "]", "{" to "{", "}" to "}", "<" to "<", ">" to ">",
    "&" to "&", "!" to "!", "^" to "^", "=" to "=", "+" to "+",
    "%" to "%", "#" to "#", "$" to "$", "~" to "~", "." to ".", "," to ",",
    ":" to ":", ";" to ";", "?" to "?", "*" to "*", "@" to "@",
    "CTRL+C" to "\u0003", "CTRL+D" to "\u0004", "CTRL+Z" to "\u001A",
    "CTRL+L" to "\u000c", "CTRL+U" to "\u0015",
)

/** Miuix 终端宿主外壳；TerminalView/PTY、按键处理和剪贴板语义保持原实现。 */
@Composable
internal fun TerminalMiuixScreen(
    terminalView: TerminalView,
    state: TerminalUiState,
    onBack: () -> Unit,
    onPaste: () -> Unit,
    onMore: () -> Unit,
    onKey: (String) -> Unit,
    onFontDecrease: () -> Unit,
    onFontIncrease: () -> Unit,
    onRestartRequest: () -> Unit,
    onExitRequest: () -> Unit,
    onDismissDialog: () -> Unit,
    onAcceptDialog: () -> Unit,
) {
    MiuixPage(
        title = "终端",
        onBack = onBack,
        actions = {
            TextButton("粘贴", onClick = onPaste, minHeight = 36.dp, insideMargin = PaddingValues(horizontal = 10.dp, vertical = 5.dp))
            TextButton("${state.fontSize}sp", onClick = onMore, minHeight = 36.dp, insideMargin = PaddingValues(horizontal = 10.dp, vertical = 5.dp))
            TextButton("更多", onClick = onMore, minHeight = 36.dp, insideMargin = PaddingValues(horizontal = 10.dp, vertical = 5.dp))
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    state.status,
                    modifier = Modifier.weight(1f), fontSize = 11.5.sp, maxLines = 1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                if (state.ctrlActive) StatusPill("Ctrl", MiuixTheme.colorScheme.primary)
            }
            AndroidView(
                factory = { (terminalView.parent as? android.view.ViewGroup)?.removeView(terminalView); terminalView },
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TERMINAL_KEYS.forEach { (label, ch) ->
                    val isCtrl = label.startsWith("CTRL")
                    if (isCtrl) {
                        Button(
                            onClick = { onKey(ch) },
                            minHeight = 40.dp,
                            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            colors = ButtonDefaults.buttonColorsPrimary(),
                        ) { Text(label, color = MiuixTheme.colorScheme.onPrimary, fontSize = 13.sp) }
                    } else {
                        TextButton(label, onClick = { onKey(ch) }, minHeight = 40.dp, insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp))
                    }
                }
            }
            Text(
                "音量键=Ctrl · 长按终端可复制\n更多：调整字体 / 重启会话 / 退出",
                modifier = Modifier.fillMaxWidth().background(MiuixTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                fontSize = 12.sp, lineHeight = 18.sp, textAlign = TextAlign.Center,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
    state.dialog?.let { dialog ->
        when (dialog) {
            TerminalDialogKind.MORE -> TerminalMoreDialog(
                state = state, onFontDecrease = onFontDecrease, onFontIncrease = onFontIncrease,
                onRestartRequest = onRestartRequest, onExitRequest = onExitRequest, onDismiss = onDismissDialog,
            )
            TerminalDialogKind.RESTART -> MiuixConfirmDialog(
                show = true, title = "重启终端会话？", message = "当前会话中正在运行的命令会被终止，并启动一个新的 shell。",
                confirmText = "重启", danger = true, onDismiss = onDismissDialog, onConfirm = onAcceptDialog,
            )
            TerminalDialogKind.EXIT -> MiuixConfirmDialog(
                show = true, title = "退出终端？", message = "终端会话中可能还有正在运行的命令，退出将终止该会话。",
                confirmText = "退出", danger = true, onDismiss = onDismissDialog, onConfirm = onAcceptDialog,
            )
        }
    }
}

@Composable
private fun TerminalMoreDialog(
    state: TerminalUiState,
    onFontDecrease: () -> Unit,
    onFontIncrease: () -> Unit,
    onRestartRequest: () -> Unit,
    onExitRequest: () -> Unit,
    onDismiss: () -> Unit,
) {
    val visible = remember { mutableStateOf(true) }
    SuperDialog(
        show = visible, title = "终端选项", onDismissRequest = { visible.value = false; onDismiss() },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton("减小字体（当前 ${state.fontSize}sp）", onClick = { visible.value = false; onFontDecrease() }, modifier = Modifier.fillMaxWidth())
            TextButton("增大字体（当前 ${state.fontSize}sp）", onClick = { visible.value = false; onFontIncrease() }, modifier = Modifier.fillMaxWidth())
            TextButton("重启终端会话", onClick = { visible.value = false; onRestartRequest() }, modifier = Modifier.fillMaxWidth())
            TextButton("退出终端", onClick = { visible.value = false; onExitRequest() }, modifier = Modifier.fillMaxWidth())
        }
    }
}
