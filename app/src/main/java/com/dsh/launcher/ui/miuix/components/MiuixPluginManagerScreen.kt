package com.dsh.launcher.ui.miuix.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.launcher.ui.PluginManagerUiState
import com.dsh.launcher.ui.PluginRowAction
import com.dsh.launcher.ui.PluginRowUi
import com.dsh.launcher.ui.PluginUpdateUi
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 插件与扩展页的 Miuix 呈现；所有安装/修复动作仍回调 Activity 现有实现。 */
@Composable
internal fun MiuixPluginManagerScreen(
    state: PluginManagerUiState,
    repoInput: String,
    onRepoChange: (String) -> Unit,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onCheckUpdates: () -> Unit,
    onUpdatePlugin: (String) -> Unit,
    onUpdateAll: () -> Unit,
    onInstallCatalog: (String) -> Unit,
    onBootstrap: () -> Unit,
    onReset: () -> Unit,
    onRewire: () -> Unit,
    onRestart: () -> Unit,
    onBundledAction: (String, PluginRowAction) -> Unit,
    onPresetRewire: () -> Unit,
    onUninstall: (String) -> Unit,
    onInstallRepo: () -> Unit,
    onToggleLog: () -> Unit,
    onCopyLog: () -> Unit,
    onAcceptDialog: () -> Unit,
    onDismissDialog: () -> Unit,
) {
    MiuixPage(
        title = "插件与扩展",
        onBack = onBack,
        actions = {
            TextButton("刷新", onClick = onRefresh, enabled = !state.busy)
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            // 状态摘要固定在列表之上；只有下方列表滚动，避免双滚动容器和顶部状态滚出视野。
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(if (state.serviceUp) "dsh 运行中" else "dsh 已停止", if (state.serviceUp) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Spacer(Modifier.width(10.dp))
                Text("随包校验 · 官方 dsh plugin 安装", modifier = Modifier.weight(1f), style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            if (state.busy || state.loading) ProgressLine(null, Modifier.padding(horizontal = 16.dp).padding(bottom = 4.dp))
            if (!state.ready) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 8.dp)) {
                    item {
                        Box(Modifier.padding(horizontal = 12.dp)) {
                            PageIntro("插件", "先准备运行环境", "自动安装会解压内置 Node、在线获取 DSH、装配五个内置组件并启动服务，全程需联网。完成后这里会显示组件健康状态。")
                        }
                    }
                    item {
                        Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(18.dp)) {
                            StatusPill("尚未安装", MiuixTheme.colorScheme.error)
                            Text("插件源与 DSH 尚未就绪", modifier = Modifier.padding(top = 12.dp), style = MiuixTheme.textStyles.title3, color = MiuixTheme.colorScheme.onSurface)
                            Spacer(Modifier.height(12.dp))
                            PrimaryButton("自动安装并启动", onBootstrap, enabled = !state.busy)
                        }
                    }
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    item { PluginOverview(state, onReset, onRewire, onRestart) }
                    item { SectionTitle("内置组件 · ${state.bundledCount} 个") }
                    if (state.loading) {
                        item { StatusLine("正在扫描目录、包元数据、装配状态与内置源…", modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp)) }
                    } else {
                        items(state.builtins, key = { it.id }) { row ->
                            PluginCard(row) { onBundledAction(row.id, row.action) }
                        }
                    }
                    item { SectionTitle("路由预设 · 内置") }
                    item {
                        PluginCard(
                            PluginRowUi("preset", "路由预设", "router-spec / router-standard 与当前 DSH profile 的装配状态", "preset", if (state.presetOk) "已安装" else "待装配", if (state.presetOk) PluginRowAction.NONE else PluginRowAction.WIRE),
                        ) { onPresetRewire() }
                    }
                    item { SectionTitle("已安装的在线扩展 · ${state.extraCount} 个") }
                    if (state.extras.isNotEmpty()) {
                        item { ExtrasUpdateCard(state, onCheckUpdates, onUpdateAll, onRestart) }
                    }
                    if (state.extras.isEmpty()) {
                        item { StatusLine("还没有在线扩展。可在下方「可选预装插件」或仓库入口安装；首次安装时跳过的项目也不会丢失。", modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp)) }
                    } else {
                        items(state.extras, key = { it.id }) { row ->
                            PluginCard(row, enabled = !state.busy, onUpdate = { onUpdatePlugin(row.id) }) { onUninstall(row.id) }
                        }
                    }
                    item { SectionTitle("可选预装插件 · 未安装 ${state.catalogAvailable.size} 个") }
                    if (state.catalogAvailable.isEmpty()) {
                        item { StatusLine("全部可选预装插件均已安装；可在上方检查更新或卸载。", modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp)) }
                    } else {
                        items(state.catalogAvailable, key = { "catalog:" + it.id }) { row ->
                            PluginCard(row, enabled = !state.busy) { onInstallCatalog(row.id) }
                        }
                    }
                    state.catalogNotice?.let { notice ->
                        item {
                            val good = notice.startsWith("已安装") || notice.contains("已存在")
                            Text(notice, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MiuixTheme.textStyles.footnote1, lineHeight = 19.sp, color = if (good) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.error)
                        }
                    }
                    if (state.restartNeeded && state.extras.isEmpty()) {
                        item { Box(Modifier.padding(horizontal = 12.dp)) { SecondaryButton("重启 DSH 以加载新安装的扩展", onRestart, Modifier.fillMaxWidth(), enabled = !state.busy) } }
                    }
                    item { SectionTitle("安装在线扩展") }
                    item { InstallRepoCard(repoInput, state.busy, onRepoChange, onInstallRepo) }
                    item { Spacer(Modifier.height(12.dp)) }
                }
            }
            PluginLogCard(state, onToggleLog, onCopyLog)
        }
        val dialog = state.dialog
        MiuixConfirmDialog(
            show = dialog != null, title = dialog?.title.orEmpty(), message = dialog?.message,
            confirmText = dialog?.confirmText.orEmpty(), onDismiss = onDismissDialog, onConfirm = onAcceptDialog,
        )
    }
}

@Composable
private fun PluginOverview(
    state: PluginManagerUiState,
    onReset: () -> Unit,
    onRewire: () -> Unit,
    onRestart: () -> Unit,
) {
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (state.issues.isEmpty()) "全部正常" else "发现 ${state.issues.size} 项需要处理", style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.Bold)
                Text(
                    if (state.issues.isEmpty()) "内置组件与预设已装配，可在下方查看详情。" else "先尝试一键修复；失败时展开底部日志查看详情。",
                    modifier = Modifier.padding(top = 4.dp), style = MiuixTheme.textStyles.footnote1, lineHeight = 18.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            StatusPill(if (state.issues.isEmpty()) "健康" else "需处理", if (state.issues.isEmpty()) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.error)
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth()) {
            Metric(state.bundledCount, "内置组件", Modifier.weight(1f))
            Metric(state.extraCount, "在线扩展", Modifier.weight(1f))
            Metric(state.issues.size, "待处理", Modifier.weight(1f), if (state.issues.isEmpty()) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.error)
        }
        if (state.issues.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(state.issues.take(3).joinToString("\n") { "· $it" } + if (state.issues.size > 3) "\n· 另有 ${state.issues.size - 3} 项，详见日志" else "", style = MiuixTheme.textStyles.footnote1, lineHeight = 19.sp, color = MiuixTheme.colorScheme.error)
        }
        Spacer(Modifier.height(14.dp))
        if (state.issues.isNotEmpty()) {
            PrimaryButton("一键重置修复", onReset, enabled = !state.busy)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("重新装配", onRewire, Modifier.weight(1f), enabled = !state.busy)
                SecondaryButton("重启服务", onRestart, Modifier.weight(1f), enabled = !state.busy)
            }
        } else {
            PrimaryButton("重新装配内置组件", onRewire, enabled = !state.busy)
            Spacer(Modifier.height(8.dp))
            SecondaryButton("重启本地服务", onRestart, enabled = !state.busy)
        }
    }
}

@Composable
private fun Metric(num: Int, label: String, modifier: Modifier = Modifier, color: androidx.compose.ui.graphics.Color = MiuixTheme.colorScheme.onSurface) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(num.toString(), style = MiuixTheme.textStyles.title2, fontWeight = FontWeight.Bold, color = color)
        Text(label, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
    }
}

@Composable
private fun PluginCard(row: PluginRowUi, enabled: Boolean = true, onUpdate: (() -> Unit)? = null, onAction: () -> Unit) {
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(row.title, style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.Bold)
                if (row.description.isNotBlank()) Text(row.description, modifier = Modifier.padding(top = 4.dp), style = MiuixTheme.textStyles.footnote2, lineHeight = 17.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Row(Modifier.padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusPill(row.status, if (row.action == PluginRowAction.UNINSTALL || row.action == PluginRowAction.NONE || row.action == PluginRowAction.INSTALL) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.error)
                    if (row.version.isNotBlank()) { Spacer(Modifier.width(8.dp)); Text(row.version, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantActions) }
                }
                when (val u = row.update) {
                    PluginUpdateUi.None -> Unit
                    PluginUpdateUi.Checking -> Text("正在检查更新…", modifier = Modifier.padding(top = 5.dp), style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.primary)
                    is PluginUpdateUi.UpToDate -> Text(u.detail, modifier = Modifier.padding(top = 5.dp), style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.primary)
                    is PluginUpdateUi.Available -> Column(Modifier.padding(top = 7.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        StatusPill("可更新 " + u.targetLabel, MiuixTheme.colorScheme.primary)
                        Text(u.detail, style = MiuixTheme.textStyles.footnote2, lineHeight = 17.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    is PluginUpdateUi.Skipped -> Text(u.reason, modifier = Modifier.padding(top = 5.dp), style = MiuixTheme.textStyles.footnote2, lineHeight = 17.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    is PluginUpdateUi.Failed -> Text("检查失败：" + u.reason, modifier = Modifier.padding(top = 5.dp), style = MiuixTheme.textStyles.footnote2, lineHeight = 17.sp, color = MiuixTheme.colorScheme.error)
                }
            }
            if (row.action != PluginRowAction.NONE || (onUpdate != null && row.update is PluginUpdateUi.Available)) {
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    if (onUpdate != null && row.update is PluginUpdateUi.Available) {
                        TextButton("更新", onClick = onUpdate, enabled = enabled, minWidth = 48.dp, minHeight = 48.dp, insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp))
                    }
                    if (row.action != PluginRowAction.NONE) {
                        val label = when (row.action) { PluginRowAction.REPAIR -> "修复"; PluginRowAction.WIRE -> "装配"; PluginRowAction.UNINSTALL -> "卸载"; PluginRowAction.INSTALL -> "安装"; else -> "" }
                        TextButton(label, onClick = onAction, enabled = enabled, minWidth = 48.dp, minHeight = 48.dp, insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ExtrasUpdateCard(state: PluginManagerUiState, onCheck: () -> Unit, onUpdateAll: () -> Unit, onRestart: () -> Unit) {
    val available = state.extras.count { it.update is PluginUpdateUi.Available }
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("在线扩展更新", style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.Bold)
                Text("检查 npm registry 的 latest 与 GitHub 默认分支 HEAD；仅预装/手动更新时安装最新版。", modifier = Modifier.padding(top = 3.dp), style = MiuixTheme.textStyles.footnote2, lineHeight = 17.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            Spacer(Modifier.width(8.dp))
            StatusPill(when { state.updatesChecking -> "检查中"; available > 0 -> "可更新 $available"; else -> "检查完成" }, if (available > 0) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        Text("更新时仅本次放开 pnpm 发布冷却期；构建脚本审批、可信度/异常来源及 DSH 版本兼容检查仍然生效。", modifier = Modifier.padding(top = 7.dp), style = MiuixTheme.textStyles.footnote2, lineHeight = 17.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        state.updateNotice?.let { notice ->
            Text(notice, modifier = Modifier.padding(top = 7.dp), style = MiuixTheme.textStyles.footnote1, lineHeight = 19.sp, color = if (notice.startsWith("已更新") || notice.startsWith("DSH")) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.error)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            SecondaryButton("重新检查", onCheck, Modifier.weight(1f), enabled = !state.busy)
            PrimaryButton(if (available > 0) "全部更新（$available）" else "全部更新至最新版", onUpdateAll, Modifier.weight(1f), enabled = !state.busy && !state.updatesChecking && available > 0)
        }
        if (state.restartNeeded) {
            Spacer(Modifier.height(8.dp))
            SecondaryButton("重启 DSH 以加载更新", onRestart, Modifier.fillMaxWidth(), enabled = !state.busy)
        }
    }
}

@Composable
private fun InstallRepoCard(repoInput: String, busy: Boolean, onRepoChange: (String) -> Unit, onInstall: () -> Unit) {
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        Text("从 GitHub 安装在线扩展", style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.Bold)
        Text("通过官方 dsh plugin 获取；安装完成后自动重新扫描装配状态。", modifier = Modifier.padding(top = 4.dp), style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        Spacer(Modifier.height(10.dp))
        MiuixInputField(value = repoInput, onValueChange = onRepoChange, label = "owner/repo 或 GitHub 链接", enabled = !busy)
        Spacer(Modifier.height(10.dp))
        PrimaryButton("安装仓库插件", onInstall, enabled = !busy)
    }
}

@Composable
private fun PluginLogCard(state: PluginManagerUiState, onToggle: () -> Unit, onCopy: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 6.dp, bottom = 12.dp),
        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("运行日志", style = MiuixTheme.textStyles.subtitle, fontWeight = FontWeight.Bold)
                Text(if (state.logExpanded) "可选中复制安装与修复输出" else "默认收起，执行操作时自动展开", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            TextButton(if (state.logExpanded) "收起" else "展开", onClick = onToggle, minWidth = 48.dp, minHeight = 48.dp)
            TextButton("复制", onClick = onCopy, minWidth = 48.dp, minHeight = 48.dp)
        }
        if (state.logExpanded) {
            Spacer(Modifier.height(6.dp))
            SelectionContainer {
                Text(
                    state.logText.ifBlank { "暂无日志" },
                    modifier = Modifier.fillMaxWidth().heightIn(max = 148.dp).verticalScroll(rememberScrollState()),
                    fontSize = 11.sp, lineHeight = 16.sp, fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}
