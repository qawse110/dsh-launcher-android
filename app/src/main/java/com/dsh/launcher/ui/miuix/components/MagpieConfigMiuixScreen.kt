package com.dsh.launcher.ui.miuix.components

import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Magpie 配置页外壳；WebView 实例由 Activity 持有，Compose 只承载与呈现加载失败状态。 */
@Composable
fun MagpieConfigMiuixScreen(
    web: WebView,
    error: String?,
    onBack: () -> Unit,
    onRetry: () -> Unit,
) {
    MiuixPage(title = "Magpie 配置", onBack = onBack, expandable = false) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Text(
                "本地回环服务 · 仅从本机配置",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                    factory = {
                        (web.parent as? ViewGroup)?.removeView(web)
                        web
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                if (error != null) {
                    Box(
                        Modifier.fillMaxSize().background(MiuixTheme.colorScheme.background).padding(12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(20.dp)) {
                            Text("无法显示 Magpie 配置页", style = MiuixTheme.textStyles.title2, color = MiuixTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
                            Text(error, modifier = Modifier.padding(top = 10.dp, bottom = 16.dp), style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            PrimaryButton("重试", onRetry)
                        }
                    }
                }
            }
        }
    }
}