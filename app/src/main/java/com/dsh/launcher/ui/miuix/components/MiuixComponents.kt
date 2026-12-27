package com.dsh.launcher.ui.miuix.components

import android.app.Activity
import android.graphics.drawable.ColorDrawable
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.dsh.launcher.ui.miuix.theme.LauncherMiuixTheme
import kotlinx.coroutines.channels.Channel
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 页面内的一次性提示。进入有界队列，由 RESUMED 的 Miuix Snackbar 宿主逐条消费，不进入业务状态。 */
object MiuixFeedback {
    private val queue = Channel<String>(Channel.UNLIMITED)
    fun show(message: String) { if (message.isNotBlank()) queue.trySend(message) }
    internal suspend fun next(): String = queue.receive()
}

private data class ConfirmationSnapshot(
    val title: String, val message: String?, val confirmText: String, val dismissText: String?,
    val dismissible: Boolean, val danger: Boolean, val alternateText: String?,
)

/** 把一个 Activity 的整个内容树切换到 Miuix。Activity 继续负责业务和生命周期。 */
fun AppCompatActivity.setMiuixContent(content: @Composable () -> Unit) {
    enableEdgeToEdge()
    setContent {
        LauncherMiuixTheme {
            SyncSystemBars()
            content()
        }
    }
}

@Composable
private fun SyncSystemBars() {
    val view = LocalView.current
    val background = MiuixTheme.colorScheme.surface
    val dark = background.luminance() < 0.55f
    SideEffect {
        val activity = view.context as? Activity ?: return@SideEffect
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        activity.window.setBackgroundDrawable(ColorDrawable(background.toArgb()))
        @Suppress("DEPRECATION")
        activity.window.statusBarColor = android.graphics.Color.TRANSPARENT
        @Suppress("DEPRECATION")
        activity.window.navigationBarColor = android.graphics.Color.TRANSPARENT
        WindowCompat.getInsetsController(activity.window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}

/** Miuix 页面骨架：官方 Scaffold/TopAppBar、单一 Snackbar 宿主和系统栏安全区。 */
@Composable
fun rememberMiuixFeedbackState(): SnackbarHostState {
    val snackbarHostState = remember { SnackbarHostState() }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, snackbarHostState) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                // 已消费的一次性消息不再跨 Activity 重播；离开页面时展示中的 Snackbar 随宿主一起取消即可。
                val message = MiuixFeedback.next()
                snackbarHostState.showSnackbar(message)
            }
        }
    }
    return snackbarHostState
}

@Composable
fun MiuixPage(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    header: (@Composable () -> Unit)? = null,
    bottomBar: @Composable () -> Unit = {},
    expandable: Boolean = onBack != null,
    content: @Composable (PaddingValues) -> Unit,
) {
    val snackbarHostState = rememberMiuixFeedbackState()
    // 有主滚动容器的二级页使用可折叠大标题；固定布局/沉浸页面保持紧凑。
    val scrollBehavior = if (expandable) MiuixScrollBehavior() else null
    Scaffold(
        modifier = if (scrollBehavior != null) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection) else Modifier,
        topBar = {
            TopAppBar(
                title = title,
                expandable = scrollBehavior != null,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    if (onBack != null) {
                        val back = remember { MiuixIcons.Symbol.Back.toImageVector() }
                        IconButton(onClick = onBack, minWidth = 48.dp, minHeight = 48.dp) {
                            Icon(imageVector = back, contentDescription = "返回", tint = MiuixTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
                        }
                    }
                },
                actions = actions,
                bottomContent = { header?.invoke() },
            )
        },
        bottomBar = bottomBar,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MiuixTheme.colorScheme.background,
    ) { innerPadding ->
        // edge-to-edge 页面统一处理 IME：输入框、终端与网页表单不会被软键盘遮住。
        Box(Modifier.fillMaxSize().imePadding()) { content(innerPadding) }
    }
}

@Composable
fun PageIntro(kicker: String?, title: String, body: String? = null) {
    Column(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 8.dp)) {
        if (kicker != null) Text(kicker, color = MiuixTheme.colorScheme.primary, style = MiuixTheme.textStyles.footnote1, fontWeight = FontWeight.Bold)
        Text(title, style = MiuixTheme.textStyles.title2, color = MiuixTheme.colorScheme.onBackground)
        if (body != null) Text(body, modifier = Modifier.padding(top = 8.dp), style = MiuixTheme.textStyles.body1, color = MiuixTheme.colorScheme.onBackgroundVariant)
    }
}

/** 小节标题只负责排版，保持紧邻下一张卡片；页面级水平留白由 SectionTitle 与 GroupCard 共同约定。 */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    SmallTitle(
        text = text,
        modifier = modifier.fillMaxWidth(),
        textColor = MiuixTheme.colorScheme.onBackgroundVariant,
    )
}

/** 页面主卡片：统一 12dp 页面边距、16dp 内边距和官方 Miuix 圆角/色板。 */
@Composable
fun GroupCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(),
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        content = content,
    )
}

/** 官方 BasicComponent 行：单一语义节点、原生按压反馈；需要跳转时 role=Button，禁用时不注册点击。 */
@Composable
fun ActionRow(
    title: String,
    subtitle: String? = null,
    trailingText: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    BasicComponent(
        title = title,
        summary = subtitle,
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(vertical = 10.dp),
        enabled = enabled,
        onClick = if (enabled) onClick else null,
        role = if (enabled && onClick != null) Role.Button else null,
        startAction = leading,
        endActions = {
            if (trailingText != null) Text(
                text = trailingText,
                modifier = Modifier.padding(start = 8.dp),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantActions,
            )
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            }
        },
    )
}

@Composable
fun ToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    SwitchPreference(
        checked = checked,
        onCheckedChange = onCheckedChange,
        title = title,
        summary = subtitle,
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(vertical = 8.dp),
        enabled = enabled,
    )
}

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick = onClick, modifier = modifier.fillMaxWidth(), enabled = enabled, colors = ButtonDefaults.buttonColorsPrimary(), minHeight = 50.dp) {
        Text(text, style = MiuixTheme.textStyles.button, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick = onClick, modifier = modifier.fillMaxWidth(), enabled = enabled, minHeight = 48.dp) {
        Text(text, style = MiuixTheme.textStyles.button)
    }
}

@Composable
fun DangerButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick, modifier = modifier.fillMaxWidth(), enabled = enabled,
        colors = ButtonDefaults.buttonColors(color = MiuixTheme.colorScheme.error, contentColor = MiuixTheme.colorScheme.onError), minHeight = 48.dp,
    ) { Text(text, style = MiuixTheme.textStyles.button) }
}

/** 互斥选项的官方可按压胶囊：保留 Button 的角色、焦点、状态与统一按压反馈。 */
@Composable
fun ChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        cornerRadius = 50.dp,
        minWidth = 48.dp,
        minHeight = 40.dp,
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        colors = if (selected) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(),
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryVariant,
        )
    }
}

@Composable
fun StatusPill(text: String, color: Color = MiuixTheme.colorScheme.primary) {
    Box(Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text(text, color = color, style = MiuixTheme.textStyles.footnote1, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun StatusLine(text: String, color: Color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, style = MiuixTheme.textStyles.footnote1, color = color, textAlign = TextAlign.Start)
}

@Composable
fun ProgressLine(progress: Float?, modifier: Modifier = Modifier) {
    if (progress == null) LinearProgressIndicator(modifier = modifier.fillMaxWidth())
    else LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = modifier.fillMaxWidth())
}

@Composable
fun EmptyState(title: String, body: String? = null) {
    Column(Modifier.fillMaxWidth().padding(vertical = 36.dp, horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = MiuixTheme.textStyles.headline2, color = MiuixTheme.colorScheme.onBackground)
        if (body != null) Text(body, modifier = Modifier.padding(top = 6.dp), style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onBackgroundVariant, textAlign = TextAlign.Center)
    }
}

/** 常驻组合的 Miuix OverlayDialog；退出动画期间保留最后一次内容快照。 */
@Composable
fun MiuixConfirmDialog(
    show: Boolean,
    title: String,
    message: String?,
    confirmText: String = "确定",
    dismissText: String? = "取消",
    dismissible: Boolean = true,
    danger: Boolean = false,
    alternateText: String? = null,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onAlternate: (() -> Unit)? = null,
    onDismissFinished: (() -> Unit)? = null,
) {
    val current = ConfirmationSnapshot(title, message, confirmText, dismissText, dismissible, danger, alternateText)
    var retained by remember { mutableStateOf(current) }
    val visible = if (show) current else retained
    // 关闭完成后才更新保留快照；合成期只读，避免在 Compose 写入状态导致跳帧。
    LaunchedEffect(show, current) {
        if (show) retained = current
    }
    OverlayDialog(
        show = show,
        title = visible.title,
        summary = visible.message,
        onDismissRequest = if (visible.dismissible) onDismiss else null,
        onDismissFinished = { onDismissFinished?.invoke() },
    ) {
        val alt = visible.alternateText
        if (alt != null && onAlternate != null) {
            TextButton(text = alt, onClick = onAlternate, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            val dismiss = visible.dismissText
            if (dismiss != null) {
                TextButton(text = dismiss, onClick = onDismiss, modifier = Modifier.weight(1f), minHeight = 48.dp)
            }
            TextButton(
                text = visible.confirmText, onClick = onConfirm,
                modifier = if (dismiss != null) Modifier.weight(1f) else Modifier.fillMaxWidth(),
                minHeight = 48.dp,
                colors = if (visible.danger) ButtonDefaults.textButtonColors(color = MiuixTheme.colorScheme.error, textColor = MiuixTheme.colorScheme.onError) else ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

private class TextSync(var lastReported: String)

/** 密码输入遮挡：使用 Miuix 的 value-based TextField 以支持 visualTransformation。 */
@Composable
fun MiuixPasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        label = label,
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
    )
}

/** Official RC06 state-based field; Activity 的字符串状态仍是唯一业务真源。 */
@Composable
fun MiuixInputField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onImeAction: (() -> Unit)? = null,
) {
    val state = rememberTextFieldState(initialText = value)
    val sync = remember { TextSync(value) }
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    // 外部状态（例如发送后清空）才重置草稿；用户连续输入不得被迟到的重组回写覆盖。
    LaunchedEffect(value) {
        if (value != sync.lastReported) {
            sync.lastReported = value
            if (state.text.toString() != value) state.edit { replace(0, length, value) }
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { text ->
            if (text != sync.lastReported) {
                sync.lastReported = text
                latestOnValueChange(text)
            }
        }
    }
    TextField(
        state = state,
        modifier = modifier,
        label = label,
        enabled = enabled,
        keyboardOptions = keyboardOptions,
        onKeyboardAction = onImeAction?.let { action -> KeyboardActionHandler { action() } },
        lineLimits = if (singleLine) TextFieldLineLimits.SingleLine else TextFieldLineLimits.Default,
    )
}

@Composable
fun ScrollColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), content = content)
}

@Composable
fun HorizontalRule(modifier: Modifier = Modifier) {
    HorizontalDivider(modifier = modifier.padding(vertical = 2.dp))
}
