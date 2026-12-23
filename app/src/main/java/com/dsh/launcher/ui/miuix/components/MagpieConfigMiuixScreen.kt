package com.dsh.launcher.ui.miuix.components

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

/** Magpie 配置页外壳；WebView 实例由 Activity 持有，Compose 只承载并显示加载失败状态。 */
@Composable
fun MagpieConfigMiuixScreen(
    web: WebView,
    error: String?,
    onBack: () -> Unit,
    onRetry: () -> Unit,
) {
    MiuixPage(title = "Magpie 配置", onBack = onBack) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Text(
                "本地回环服务 · 仅从本机配置",
                modifier = Modifier.padding(horizontal = 22.dp, vertical = 6.dp),
                fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(factory = { web }, modifier = Modifier.fillMaxSize())
                if (error != null) {
                    Box(
                        Modifier.fillMaxSize().background(MiuixTheme.colorScheme.background).padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(20.dp)) {
                            Text("无法显示 Magpie 配置页", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Text(error, modifier = Modifier.padding(top = 10.dp, bottom = 16.dp), fontSize = 13.5.sp, lineHeight = 20.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            PrimaryButton("重试", onRetry)
                        }
                    }
                }
            }
        }
    }
}
