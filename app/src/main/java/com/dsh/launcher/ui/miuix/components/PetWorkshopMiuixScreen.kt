package com.dsh.launcher.ui.miuix.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import com.dsh.launcher.ui.miuix.theme.launcherSemanticColors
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
        Column(Modifier.fillMaxSize().padding(padding).padding(top = 4.dp, bottom = 8.dp)) {
            Box(Modifier.padding(horizontal = 12.dp)) {
                PageIntro(
                    null,
                    "公开目录 · 只读访问",
                    "浏览公开 DSH-Go 宠物。安装需要联网下载并通过 ZIP、pack.json、PNG 与帧网格校验；宠物包只写入应用私有目录。这里不会登录、收藏、投稿或上传内容。",
                )
            }
            MiuixInputField(
                value = state.query,
                onValueChange = onQueryChange,
                modifier = Modifier.padding(horizontal = 12.dp).fillMaxWidth(),
                label = "搜索名称、作者、分类或标签",
            )
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                state.categories.forEach { category ->
                    ChoiceChip(label = category, selected = category == state.category, onClick = { onCategory(category) })
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(state.status, modifier = Modifier.weight(1f), style = MiuixTheme.textStyles.footnote2, color = toneColor(state.tone))
                if (state.cancelVisible) {
                    TextButton(
                        "取消下载",
                        onClick = onCancel,
                        enabled = state.cancelEnabled,
                        minHeight = 48.dp,
                        colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColors(color = MiuixTheme.colorScheme.error, textColor = MiuixTheme.colorScheme.onError),
                    )
                }
            }
            if (state.progress != null) { Spacer(Modifier.height(6.dp)); ProgressLine(state.progress, Modifier.padding(horizontal = 12.dp)) }
            if (state.countText.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(state.countText, modifier = Modifier.padding(horizontal = 12.dp), style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f).padding(top = 4.dp)) {
                if (state.loading) {
                    item { EmptyWorkshop("暂无公开目录", "请等待加载或点击右上角「刷新」重试。") }
                } else if (state.entries.isEmpty()) {
                    item { EmptyWorkshop("没有匹配的公开宠物", "换一个关键词或类别试试。") }
                } else {
                    items(items = state.entries, key = { it.key }) { entry ->
                        EntryCard(entry, busy, onLoadPreview) { onInstall(entry.key) }
                    }
                }
                item { Spacer(Modifier.height(8.dp)) }
            }
            Text(
                "仅显示公开目录；若网络或服务不可用会保留上次成功目录并展示原因。",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        val confirm = state.confirm
        MiuixConfirmDialog(
            show = confirm != null, title = confirm?.title.orEmpty(), message = confirm?.message,
            confirmText = confirm?.confirmText.orEmpty(), dismissText = confirm?.dismissText,
            danger = confirm?.kind == com.dsh.launcher.pet.workshop.WorkshopConfirmKind.REPLACE,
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
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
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
                    Text("预览", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(entry.title, style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (entry.meta.isNotBlank()) Text(entry.meta, modifier = Modifier.padding(top = 2.dp), style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Text(entry.details, modifier = Modifier.padding(top = 3.dp, bottom = 7.dp), style = MiuixTheme.textStyles.footnote2, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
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
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        Text(title, style = MiuixTheme.textStyles.subtitle, fontWeight = FontWeight.Bold)
        Text(detail, modifier = Modifier.padding(top = 4.dp), style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, textAlign = TextAlign.Start)
    }
}

@Composable
private fun toneColor(tone: WorkshopTone) = when (tone) {
    WorkshopTone.MUTED -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    WorkshopTone.ACCENT -> MiuixTheme.colorScheme.primary
    WorkshopTone.SUCCESS -> launcherSemanticColors().success
    WorkshopTone.WARNING -> launcherSemanticColors().warning
    WorkshopTone.ERROR -> MiuixTheme.colorScheme.error
}
