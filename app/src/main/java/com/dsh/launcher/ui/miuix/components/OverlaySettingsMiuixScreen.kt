package com.dsh.launcher.ui.miuix.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import com.dsh.launcher.overlay.OverlayPreviewView
import com.dsh.launcher.ui.OverlayConfirmUi
import com.dsh.launcher.ui.OverlaySettingsUiState
import com.dsh.launcher.ui.OverlayToggle
import com.dsh.launcher.ui.OverlayTone
import com.dsh.launcher.ui.miuix.theme.launcherSemanticColors
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val TTS_VOICES = linkedMapOf(
    "zh-CN-XiaoxiaoNeural" to "晓晓 · 女声自然",
    "en-US-EmmaMultilingualNeural" to "艾玛 · 中英双语",
    "zh-CN-XiaoyiNeural" to "晓伊 · 女声活泼",
    "zh-CN-YunxiNeural" to "云希 · 男声年轻",
    "zh-CN-YunjianNeural" to "云健 · 男声运动",
    "zh-CN-YunyangNeural" to "云扬 · 男声新闻",
    "zh-CN-liaoning-XiaobeiNeural" to "晓北 · 女声东北",
    "zh-CN-shaanxi-XiaoniNeural" to "晓妮 · 女声陕西",
)

private val HOLD_OPTIONS = linkedMapOf(10_000L to "10秒", 30_000L to "30秒", 60_000L to "1分钟", 120_000L to "2分钟", 0L to "不收起")
private val OVERLAY_TABS = listOf("外观与提醒", "语音播报", "服务与保活")

/** 悬浮窗与桌宠设置页；外观预览是专用 View，其余全部为 Miuix。 */
@Composable
internal fun OverlaySettingsMiuixScreen(
    state: OverlaySettingsUiState,
    preview: OverlayPreviewView,
    onBack: () -> Unit,
    onTab: (Int) -> Unit,
    onStyle: (String) -> Unit,
    onPetSize: (String) -> Unit,
    onHold: (Long) -> Unit,
    onToggle: (OverlayToggle, Boolean) -> Unit,
    onSelectPet: (String) -> Unit,
    onRemovePet: (String) -> Unit,
    onWorkshop: () -> Unit,
    onImportNative: () -> Unit,
    onImportLegacy: () -> Unit,
    onRefreshPets: () -> Unit,
    onResetPositions: () -> Unit,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onGrantOverlay: () -> Unit,
    onGrantBattery: () -> Unit,
    onA11ySettings: () -> Unit,
    onA11yFix: () -> Unit,
    onOpenWeb: () -> Unit,
    onTtsEngine: (String) -> Unit,
    onTtsVoice: (String) -> Unit,
    onPreviewVoice: () -> Unit,
    onKeepAlive: (Int) -> Unit,
    onDismissConfirm: () -> Unit,
    onAcceptConfirm: () -> Unit,
    onAlternateConfirm: () -> Unit,
) {
    MiuixPage(
        title = "悬浮窗与桌宠",
        onBack = onBack,
        header = {
            // 页面标签固定在顶部栏底部，滚动内容时仍可直接切换，且不参与正文滚动。
            TabRow(
                tabs = OVERLAY_TABS,
                selectedTabIndex = state.activeTab.coerceIn(0, OVERLAY_TABS.lastIndex),
                onTabSelected = onTab,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(top = 4.dp, bottom = 16.dp),
        ) {
            Box(Modifier.padding(horizontal = 12.dp)) {
                PageIntro(null, "按需调整状态桥接", "外观、语音和后台保活分别设置；预览只做展示，不会创建额外系统悬浮窗。")
            }
            when (state.activeTab) {
                0 -> AppearanceTab(state, preview, onStyle, onPetSize, onHold, onToggle, onSelectPet, onRemovePet, onWorkshop, onImportNative, onImportLegacy, onRefreshPets, onResetPositions)
                1 -> SpeechTab(state, onTtsEngine, onTtsVoice, onPreviewVoice)
                else -> ServiceTab(state, onStartService, onStopService, onGrantOverlay, onGrantBattery, onA11ySettings, onA11yFix, onOpenWeb, onKeepAlive)
            }
            Spacer(Modifier.height(28.dp))
        }
        val confirm = state.confirm
        MiuixConfirmDialog(
            show = confirm != null, title = confirm?.title.orEmpty(), message = confirm?.message,
            confirmText = confirm?.confirmText.orEmpty(),
            danger = confirm?.kind == com.dsh.launcher.ui.OverlayConfirmKind.REMOVE_NATIVE_PET,
            alternateText = confirm?.alternateText, onAlternate = onAlternateConfirm,
            onDismiss = onDismissConfirm, onConfirm = onAcceptConfirm,
        )
    }
}

@Composable
private fun AppearanceTab(
    state: OverlaySettingsUiState,
    preview: OverlayPreviewView,
    onStyle: (String) -> Unit,
    onPetSize: (String) -> Unit,
    onHold: (Long) -> Unit,
    onToggle: (OverlayToggle, Boolean) -> Unit,
    onSelectPet: (String) -> Unit,
    onRemovePet: (String) -> Unit,
    onWorkshop: () -> Unit,
    onImportNative: () -> Unit,
    onImportLegacy: () -> Unit,
    onRefreshPets: () -> Unit,
    onResetPositions: () -> Unit,
) {
    SectionTitle("外观实时预览")
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
                AndroidView(
                    factory = {
                        (preview.parent as? android.view.ViewGroup)?.removeView(preview)
                        preview
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 190.dp),
                )
        StatusLine("示例：调用工具 / 正在分析项目。修改样式、大小、桌宠和显示内容后立即更新；这里只做外观预览。", modifier = Modifier.padding(top = 8.dp))
    }
    SectionTitle("悬浮窗样式")
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        OptionChips(listOf("pill" to "状态条", "pet" to "桌宠"), state.style, onStyle)
        StatusLine("状态条：紧凑文字悬浮窗；桌宠：动画角色跟随 dsh 状态（兼容 DSH-Go 原生宠物包与旧 Codex 桌宠包）。长按悬浮窗可快速切换。", modifier = Modifier.padding(top = 6.dp))
    }
    if (state.style == "pet") {
        SectionTitle("桌宠")
        Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
            OptionChips(listOf("small" to "小", "medium" to "中", "large" to "大"), state.petSize, onPetSize)
            ToggleRow("显示气泡", "桌宠上方显示状态气泡；点击气泡打开 dsh Web", state.showPetBubble) { onToggle(OverlayToggle.PET_BUBBLE, it) }
            ToggleRow("桌宠发声（TTS）", "任务完成/出错/新任务/调用工具时语音播报，互动台词也会朗读（需系统 TTS 引擎）", state.petTts) { onToggle(OverlayToggle.PET_TTS, it) }
            ToggleRow("显示桌宠名称", "气泡中显示桌宠名字", state.showPetName) { onToggle(OverlayToggle.PET_NAME, it) }
            ToggleRow("闲时主动冒泡", "dsh 空闲时桌宠每隔几分钟随机说一句台词", state.showAmbientBubble) { onToggle(OverlayToggle.AMBIENT, it) }
            ToggleRow("拖拽抛落", "松手后桌宠沿抛出方向做抛物线坠落", state.petFall) { onToggle(OverlayToggle.PET_FALL, it) }
            Spacer(Modifier.height(8.dp))
            OptionChips(state.petCompletionHoldMs, HOLD_OPTIONS, onHold)
            StatusLine("任务完成后「已完成」气泡的停留时长；「不收起」则一直显示到新任务开始。", modifier = Modifier.padding(top = 4.dp))
            HorizontalRule(Modifier.padding(vertical = 8.dp))
            state.pets.forEach { pet ->
                RadioButtonPreference(
                    title = pet.title,
                    summary = pet.meta.ifBlank { null },
                    selected = pet.id == state.selectedPetId,
                    onClick = { onSelectPet(pet.id) },
                    insideMargin = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                    endActions = if (pet.native) {
                        {
                            Spacer(Modifier.weight(1f))
                            TextButton("移除", onClick = { onRemovePet(pet.id) }, minWidth = 48.dp, minHeight = 48.dp)
                        }
                    } else null,
                )
            }
            if (state.pets.size <= 1) StatusLine("目前只有内置默认桌宠。可导入 DSH-Go 原生宠物包，或到创意工坊挑选。")
            Spacer(Modifier.height(6.dp))
            PrimaryButton("进入宠物创意工坊", onWorkshop)
            Spacer(Modifier.height(8.dp))
            SecondaryButton(if (state.importingNative) "正在导入 DSH-Go 宠物包…" else "导入 DSH-Go 宠物包（.zip）", onImportNative, enabled = !state.importingNative)
            Spacer(Modifier.height(4.dp))
            SecondaryButton("导入旧 Codex 桌宠（选择文件夹）", onImportLegacy)
            Spacer(Modifier.height(8.dp))
            SecondaryButton("刷新列表", onRefreshPets)
            if (state.importHint != null) StatusLine(state.importHint, modifier = Modifier.padding(top = 8.dp))
            StatusLine("原生包会在安装前完整校验 ZIP、pack.json、PNG 与帧网格。旧 Codex 包也可复制到 /sdcard/Download/DshLauncher/codex-pets/。", modifier = Modifier.padding(top = 6.dp))
        }
    }
    SectionTitle("位置与吸附")
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        ToggleRow("松手自动贴边", "拖动限制在屏幕内；轻放时吸附最近的左侧或右侧边。关闭抛落后仅贴边。", state.edgeSnap) { onToggle(OverlayToggle.EDGE_SNAP, it) }
        Spacer(Modifier.height(8.dp))
        SecondaryButton("重置悬浮窗位置", onResetPositions)
        StatusLine("重置会清除两种样式的保存坐标与桌宠停靠点；正在运行的悬浮窗会在下一次状态刷新时回到默认点。", modifier = Modifier.padding(top = 6.dp))
    }
    SectionTitle("显示内容")
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        ToggleRow("悬浮窗显示", "在其它应用上层显示 dsh 运行状态", state.overlayEnabled) { onToggle(OverlayToggle.OVERLAY, it) }
        ToggleRow("显示状态", "显示思考中 / 输出中 / 调用工具等状态", state.showStatus) { onToggle(OverlayToggle.SHOW_STATUS, it) }
        ToggleRow("显示最近输出", "悬浮窗中附带最近 AI 文本", state.showLastText) { onToggle(OverlayToggle.SHOW_LAST_TEXT, it) }
        ToggleRow("空闲时隐藏", "dsh 空闲时自动隐藏悬浮窗", state.hideWhenIdle) { onToggle(OverlayToggle.HIDE_IDLE, it) }
        ToggleRow("智能适配内容", "内容少时紧凑显示，内容多时自动展开", state.displayModeAuto) { onToggle(OverlayToggle.AUTO_MODE, it) }
        ToggleRow("完整模式", "智能适配关闭时固定显示 3 行", state.displayModeFull, enabled = !state.displayModeAuto) { onToggle(OverlayToggle.FULL_MODE, it) }
    }
    SectionTitle("提醒方式")
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        ToggleRow("声音提示", "AI 输出结束后由应用自身播放提示音", state.soundEnabled) { onToggle(OverlayToggle.SOUND, it) }
        ToggleRow("通知提示", "发送静默通知（不附带提示音）", state.notifyEnabled) { onToggle(OverlayToggle.NOTIFY, it) }
    }
}

@Composable
private fun SpeechTab(
    state: OverlaySettingsUiState,
    onEngine: (String) -> Unit,
    onVoice: (String) -> Unit,
    onPreview: () -> Unit,
) {
    val voiceOpen = remember { mutableStateOf(false) }
    SectionTitle("TTS 播报")
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        Text("播报引擎", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        Spacer(Modifier.height(4.dp))
        OptionChips(listOf("system" to "系统引擎（离线）", "edge" to "Edge 在线语音"), state.ttsEngine, onEngine)
        if (state.ttsEngine == "edge") {
            Spacer(Modifier.height(12.dp))
            SecondaryButton("音色：${state.ttsVoiceLabel}  ▸", { voiceOpen.value = true })
            Spacer(Modifier.height(10.dp))
            PrimaryButton("试听当前音色", onPreview)
        }
        if (state.previewStatus != null) StatusLine(state.previewStatus, toneColor(state.previewTone), Modifier.padding(top = 8.dp))
        StatusLine("音色点击弹窗直选；Edge 试听与播报需联网，失败自动回退系统引擎。", modifier = Modifier.padding(top = 8.dp))
    }
    OverlayDialog(
        show = voiceOpen.value, title = "选择 Edge 音色",
        onDismissRequest = { voiceOpen.value = false },
    ) {
        Column {
            TTS_VOICES.forEach { (id, label) ->
                ActionRow(
                    title = label,
                    trailing = if (id == state.ttsVoice) {
                        { Text("✓", style = MiuixTheme.textStyles.body1, color = MiuixTheme.colorScheme.primary) }
                    } else null,
                    onClick = { onVoice(id); voiceOpen.value = false },
                )
            }
        }
    }
}

@Composable
private fun ServiceTab(
    state: OverlaySettingsUiState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onGrantOverlay: () -> Unit,
    onGrantBattery: () -> Unit,
    onA11ySettings: () -> Unit,
    onA11yFix: () -> Unit,
    onOpenWeb: () -> Unit,
    onKeepAlive: (Int) -> Unit,
) {
    if (state.permissionHint != null) {
        SectionTitle("权限状态")
        Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(16.dp)) { StatusLine(state.permissionHint, toneColor(state.permissionTone)) }
    }
    SectionTitle("服务控制")
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        PrimaryButton("启动桥接服务", onStart)
        Spacer(Modifier.height(8.dp))
        DangerButton("停止服务", onStop)
    }
    SectionTitle("后台保活")
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        val options = linkedMapOf(0 to "关闭", 15 to "15分钟", 30 to "30分钟", 60 to "1小时", -1 to "常驻")
        OptionChips(state.idleKeepAliveMinutes, options, onKeepAlive)
        StatusLine("灭屏且无任务时，在所选时长内保持 dsh 与状态桥接活跃；任务运行中始终全程保活。「常驻」会增加待机耗电。", modifier = Modifier.padding(top = 6.dp))
    }
    SectionTitle("权限与保活")
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        SecondaryButton("授予悬浮窗权限", onGrantOverlay)
        Spacer(Modifier.height(8.dp))
        SecondaryButton("忽略电池优化（防后台杀）", onGrantBattery)
        Spacer(Modifier.height(8.dp))
        SecondaryButton("无障碍保活（可选，强烈推荐）", onA11ySettings)
        Spacer(Modifier.height(8.dp))
        SecondaryButton("一键修复无障碍通道", onA11yFix)
        Spacer(Modifier.height(8.dp))
        SecondaryButton("打开 dsh Web", onOpenWeb)
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun <T> OptionChips(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (value, label) ->
            ChoiceChip(label = label, selected = value == selected, onClick = { onSelect(value) })
        }
    }
}

@Composable
private fun OptionChips(selected: Long, options: Map<Long, String>, onSelect: (Long) -> Unit) {
    OptionChips(options.entries.map { it.key to it.value }, selected, onSelect)
}

@Composable
private fun OptionChips(selected: Int, options: Map<Int, String>, onSelect: (Int) -> Unit) {
    OptionChips(options.entries.map { it.key to it.value }, selected, onSelect)
}

@Composable
private fun toneColor(tone: OverlayTone): Color {
    val semantic = launcherSemanticColors()
    return when (tone) {
        OverlayTone.MUTED -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        OverlayTone.ACCENT -> MiuixTheme.colorScheme.primary
        OverlayTone.SUCCESS -> semantic.success
        OverlayTone.WARNING -> semantic.warning
        OverlayTone.ERROR -> MiuixTheme.colorScheme.error
    }
}
