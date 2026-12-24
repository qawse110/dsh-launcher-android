package com.dsh.launcher.ui.miuix.components

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.dsh.launcher.ui.WebViewUiState
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * DSH Web UI 的沉浸宿主：网页自身拥有标题、导航与内容布局，因此不再叠加第二套 TopAppBar。
 * 加载、连接失败与进度只作为状态覆盖层，网页 DOM、手势和返回契约仍由 WebView 原实现处理。
 */
@Composable
internal fun WebViewMiuixScreen(
    webView: WebView,
    state: WebViewUiState,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    val snackbarHost = rememberMiuixFeedbackState()
    Scaffold(
        containerColor = MiuixTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHost) },
    ) { pagePadding ->
        Box(Modifier.fillMaxSize().padding(pagePadding).imePadding().background(MiuixTheme.colorScheme.background)) {
            AndroidView(
                factory = {
                    (webView.parent as? ViewGroup)?.removeView(webView)
                    webView
                },
                update = { view ->
                    view.visibility = if (state.errorVisible) View.INVISIBLE else View.VISIBLE
                },
                modifier = Modifier.fillMaxSize(),
            )
            if (state.loadingVisible && !state.errorVisible) {
                LoadingOverlay()
            }
            if (state.errorVisible) {
                ErrorOverlay(onRetry = onRetry, onBack = onBack)
            }
            if (state.progressVisible && !state.errorVisible) {
                ProgressLine(state.progress.coerceIn(0, 100) / 100f, Modifier.align(Alignment.TopCenter).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun LoadingOverlay() {
    Column(
        Modifier.fillMaxSize().background(MiuixTheme.colorScheme.background)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(MiuixTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Text("D", color = MiuixTheme.colorScheme.onPrimary, style = MiuixTheme.textStyles.title1, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.height(22.dp))
        CircularProgressIndicator(progress = null, size = 30.dp)
        Spacer(Modifier.height(16.dp))
        Text("正在连接本地工作台…", style = MiuixTheme.textStyles.headline2, color = MiuixTheme.colorScheme.onBackground)
        Text(
            "首次加载可能需要几秒，请稍候",
            modifier = Modifier.padding(top = 7.dp), style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun ErrorOverlay(onRetry: () -> Unit, onBack: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(MiuixTheme.colorScheme.background)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } },
        contentAlignment = Alignment.Center,
    ) {
        Card(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            insideMargin = PaddingValues(horizontal = 22.dp, vertical = 24.dp),
        ) {
            StatusPill("连接中断", MiuixTheme.colorScheme.error)
            Text(
                "暂时无法连接", modifier = Modifier.padding(top = 18.dp),
                style = MiuixTheme.textStyles.title2, color = MiuixTheme.colorScheme.onSurface,
            )
            Text(
                "本地服务可能还在启动、已停止，或端口被另一个应用占用。你的文件与会话仍安全保存在本机。",
                modifier = Modifier.padding(top = 9.dp), style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary, textAlign = TextAlign.Start,
            )
            Spacer(Modifier.height(22.dp))
            PrimaryButton("重新连接", onRetry)
            Spacer(Modifier.height(10.dp))
            SecondaryButton("返回启动器", onBack)
        }
    }
}
