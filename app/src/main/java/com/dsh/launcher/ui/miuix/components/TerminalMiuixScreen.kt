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
import top.yukonga.miuix.kmp.overlay.OverlayDialog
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
        expandable = false,
        actions = {
            TextButton("粘贴", onClick = onPaste, minHeight = 48.dp, insideMargin = PaddingValues(horizontal = 10.dp, vertical = 6.dp))
            TextButton("${state.fontSize}sp", onClick = onMore, minHeight = 48.dp, insideMargin = PaddingValues(horizontal = 10.dp, vertical = 6.dp))
            TextButton("更多", onClick = onMore, minHeight = 48.dp, insideMargin = PaddingValues(horizontal = 10.dp, vertical = 6.dp))
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    state.status,
                    modifier = Modifier.weight(1f), style = MiuixTheme.textStyles.footnote2, maxLines = 1,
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
                            minHeight = 48.dp,
                            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            colors = ButtonDefaults.buttonColorsPrimary(),
                        ) { Text(label, color = MiuixTheme.colorScheme.onPrimary, style = MiuixTheme.textStyles.footnote1) }
                    } else {
                        TextButton(label, onClick = { onKey(ch) }, minHeight = 48.dp, insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp))
                    }
                }
            }
            Text(
                "音量键=Ctrl · 长按终端可复制\n更多：调整字体 / 重启会话 / 退出",
                modifier = Modifier.fillMaxWidth().background(MiuixTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                style = MiuixTheme.textStyles.footnote2, textAlign = TextAlign.Center,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        TerminalMoreDialog(
            state = state, visible = state.dialog == TerminalDialogKind.MORE,
            onFontDecrease = onFontDecrease, onFontIncrease = onFontIncrease,
            onRestartRequest = onRestartRequest, onExitRequest = onExitRequest, onDismiss = onDismissDialog,
        )
        MiuixConfirmDialog(
            show = state.dialog == TerminalDialogKind.RESTART, title = "重启终端会话？",
            message = "当前会话中正在运行的命令会被终止，并启动一个新的 shell。",
            confirmText = "重启", danger = true, onDismiss = onDismissDialog, onConfirm = onAcceptDialog,
        )
        MiuixConfirmDialog(
            show = state.dialog == TerminalDialogKind.EXIT, title = "退出终端？",
            message = "终端会话中可能还有正在运行的命令，退出将终止该会话。",
            confirmText = "退出", danger = true, onDismiss = onDismissDialog, onConfirm = onAcceptDialog,
        )
    }
}

@Composable
private fun TerminalMoreDialog(
    state: TerminalUiState,
    visible: Boolean,
    onFontDecrease: () -> Unit,
    onFontIncrease: () -> Unit,
    onRestartRequest: () -> Unit,
    onExitRequest: () -> Unit,
    onDismiss: () -> Unit,
) {
    OverlayDialog(show = visible, title = "终端选项", onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton("减小字体（当前 ${state.fontSize}sp）", onClick = onFontDecrease, modifier = Modifier.fillMaxWidth())
            TextButton("增大字体（当前 ${state.fontSize}sp）", onClick = onFontIncrease, modifier = Modifier.fillMaxWidth())
            TextButton("重启终端会话", onClick = onRestartRequest, modifier = Modifier.fillMaxWidth())
            TextButton("退出终端", onClick = onExitRequest, modifier = Modifier.fillMaxWidth())
        }
    }
}
