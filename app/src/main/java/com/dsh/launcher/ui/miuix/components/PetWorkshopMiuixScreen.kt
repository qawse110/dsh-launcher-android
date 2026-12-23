package com.dsh.launcher.ui.miuix.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.launcher.pet.workshop.WorkshopEntryUi
import com.dsh.launcher.pet.workshop.WorkshopTone
import com.dsh.launcher.pet.workshop.WorkshopUiState
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 宠物创意工坊外壳；目录、搜索、下载校验和安装状态仍由原 Activity 业务层控制。 */
@Composable
internal fun PetWorkshopMiuixScreen(
    state: WorkshopUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onQueryChange: (String) -> Unit,
    onCategory: (String) -> Unit,
    onCancel: () -> Unit,
    onInstall: (String) -> Unit,
    onLoadPreview: (String) -> Unit,
    onDismissConfirm: () -> Unit,
    onAcceptConfirm: () -> Unit,
) {
    val busy = state.busy
    MiuixPage(
        title = "宠物创意工坊",
        onBack = onBack,
        actions = { TextButton("刷新", onClick = onRefresh, enabled = !state.refreshing && !busy) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp, vertical = 6.dp)) {
            PageIntro(
                null,
                "公开目录 · 只读访问",
                "浏览公开 DSH-Go 宠物。安装需要联网下载并通过 ZIP、pack.json、PNG 与帧网格校验；宠物包只写入应用私有目录。这里不会登录、收藏、投稿或上传内容。",
            )
            TextField(
                value = state.query,
                onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth(),
                label = "搜索名称、作者、分类或标签",
                singleLine = true,
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                state.categories.forEach { category ->
                    Box(Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(top.yukonga.miuix.kmp.basic.ButtonDefaults.CornerRadius)).clickable { onCategory(category) }) {
                        StatusPill(category, if (category == state.category) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(state.status, modifier = Modifier.weight(1f), fontSize = 11.5.sp, lineHeight = 16.sp, color = toneColor(state.tone))
                if (state.cancelVisible) {
                    TextButton(
                        "取消下载",
                        onClick = onCancel,
                        enabled = state.cancelEnabled,
                        colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColors(textColor = MiuixTheme.colorScheme.error),
                    )
                }
            }
            if (state.progress != null) { Spacer(Modifier.height(6.dp)); ProgressLine(state.progress) }
            if (state.countText.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(state.countText, fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.loading) {
                    item { EmptyWorkshop("暂无公开目录", "请等待加载或点击右上角「刷新」重试。") }
                } else if (state.entries.isEmpty()) {
                    item { EmptyWorkshop("没有匹配的公开宠物", "换一个关键词或类别试试。") }
                } else {
                    items(items = state.entries, key = { it.key }) { entry ->
                        EntryCard(entry, busy, onLoadPreview) { onInstall(entry.key) }
                    }
                }
                item { Spacer(Modifier.height(12.dp)) }
            }
            Text(
                "仅显示公开目录；若网络或服务不可用会保留上次成功目录并展示原因。",
                modifier = Modifier.padding(vertical = 5.dp), fontSize = 10.5.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
    state.confirm?.let { confirm ->
        MiuixConfirmDialog(
            show = true, title = confirm.title, message = confirm.message,
            confirmText = confirm.confirmText, dismissText = confirm.dismissText,
            danger = confirm.kind == com.dsh.launcher.pet.workshop.WorkshopConfirmKind.REPLACE,
            onDismiss = onDismissConfirm, onConfirm = onAcceptConfirm,
        )
    }
}

@Composable
private fun EntryCard(
    entry: WorkshopEntryUi,
    busy: Boolean,
    onLoadPreview: (String) -> Unit,
    onInstall: () -> Unit,
) {
    if (entry.previewBitmap == null && !entry.previewLoaded) {
        LaunchedEffect(entry.key) { onLoadPreview(entry.key) }
    }
    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(14.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                Modifier.size(72.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(top.yukonga.miuix.kmp.basic.ButtonDefaults.CornerRadius))
                    .background(MiuixTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                if (entry.previewBitmap != null) {
                    Image(
                        bitmap = entry.previewBitmap.asImageBitmap(),
                        contentDescription = "${entry.title} 的预览图",
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text("预览", fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(entry.title, fontSize = 15.5.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (entry.meta.isNotBlank()) Text(entry.meta, modifier = Modifier.padding(top = 2.dp), fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Text(entry.details, modifier = Modifier.padding(top = 3.dp, bottom = 7.dp), fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                val label = when {
                    entry.installing -> "正在下载/安装…"
                    entry.selected -> "使用中 ✓"
                    entry.installed -> "重新安装"
                    else -> "下载并安装"
                }
                PrimaryButton(label, onInstall, enabled = !busy)
            }
        }
    }
}

@Composable
private fun EmptyWorkshop(title: String, detail: String) {
    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Text(detail, modifier = Modifier.padding(top = 4.dp), fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, textAlign = TextAlign.Start)
    }
}

@Composable
private fun toneColor(tone: WorkshopTone) = when (tone) {
    WorkshopTone.MUTED -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    WorkshopTone.ACCENT -> MiuixTheme.colorScheme.primary
    WorkshopTone.SUCCESS -> MiuixTheme.colorScheme.primary
    WorkshopTone.WARNING, WorkshopTone.ERROR -> MiuixTheme.colorScheme.error
}
