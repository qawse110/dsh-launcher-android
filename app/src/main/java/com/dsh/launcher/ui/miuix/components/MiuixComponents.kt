package com.dsh.launcher.ui.miuix.components

import android.app.Activity
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.dsh.launcher.ui.miuix.theme.LauncherMiuixTheme
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.extra.SuperDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 把一个 Activity 的整个内容树切换到 Miuix。Activity 继续负责业务和生命周期。 */
fun AppCompatActivity.setMiuixContent(content: @Composable () -> Unit) {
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
    val background = MiuixTheme.colorScheme.background
    val light = background.luminance() > 0.55f
    SideEffect {
        val activity = view.context as? Activity ?: return@SideEffect
        @Suppress("DEPRECATION")
        activity.window.statusBarColor = background.toArgb()
        @Suppress("DEPRECATION")
        activity.window.navigationBarColor = background.toArgb()
        WindowCompat.getInsetsController(activity.window, view).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }
}

/** Miuix 页面骨架：统一顶栏、系统栏安全区和页面底色。 */
@Composable
fun MiuixPage(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = title,
                navigationIcon = {
                    if (onBack != null) {
                        TextButton(
                            text = "返回",
                            onClick = onBack,
                            minWidth = 48.dp,
                            minHeight = 40.dp,
                            insideMargin = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                },
                actions = actions,
            )
        },
        bottomBar = bottomBar,
        containerColor = MiuixTheme.colorScheme.background,
        content = content,
    )
}

@Composable
fun PageIntro(kicker: String?, title: String, body: String? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)) {
        if (kicker != null) Text(kicker, color = MiuixTheme.colorScheme.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text(title, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onBackground)
        if (body != null) Text(body, modifier = Modifier.padding(top = 8.dp), fontSize = 13.sp, lineHeight = 20.sp, color = MiuixTheme.colorScheme.onBackgroundVariant)
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    SmallTitle(text, modifier = modifier, insideMargin = PaddingValues(start = 4.dp, top = 16.dp, bottom = 6.dp))
}

@Composable
fun GroupCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        content = content,
    )
}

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
    Row(
        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp)
            .then(if (onClick != null && enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
) {
        if (leading != null) { leading(); Spacer(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = if (enabled) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.disabledOnSurface)
            if (subtitle != null) Text(subtitle, modifier = Modifier.padding(top = 3.dp), fontSize = 12.sp, lineHeight = 17.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        if (trailingText != null) Text(trailingText, modifier = Modifier.padding(start = 8.dp), fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantActions)
        if (trailing != null) { Spacer(Modifier.width(8.dp)); trailing() }
    }
}

@Composable
fun ToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = if (enabled) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.disabledOnSurface)
            if (subtitle != null) Text(subtitle, modifier = Modifier.padding(top = 3.dp), fontSize = 12.sp, lineHeight = 17.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = if (enabled) onCheckedChange else null, enabled = enabled)
    }
}

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        colors = ButtonDefaults.buttonColorsPrimary(),
        minHeight = 50.dp,
    ) {
        Text(text, color = MiuixTheme.colorScheme.onPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick = onClick, modifier = modifier.fillMaxWidth(), enabled = enabled, minHeight = 48.dp) {
        Text(text, color = MiuixTheme.colorScheme.onSecondaryVariant, fontSize = 14.sp)
    }
}

@Composable
fun DangerButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(color = MiuixTheme.colorScheme.error),
        minHeight = 46.dp,
    ) { Text(text, color = MiuixTheme.colorScheme.onError, fontSize = 14.sp) }
}

@Composable
fun StatusPill(text: String, color: Color = MiuixTheme.colorScheme.primary) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.14f))
            .padding(horizontal = 11.dp, vertical = 6.dp),
    ) { Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
}

@Composable
fun StatusLine(text: String, color: Color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, fontSize = 12.sp, lineHeight = 18.sp, color = color, textAlign = TextAlign.Start)
}

@Composable
fun ProgressLine(progress: Float?, modifier: Modifier = Modifier) {
    LinearProgressIndicator(progress = progress?.coerceIn(0f, 1f), modifier = modifier.fillMaxWidth())
}

@Composable
fun EmptyState(title: String, body: String? = null) {
    Column(Modifier.fillMaxWidth().padding(vertical = 36.dp, horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onBackground)
        if (body != null) Text(body, modifier = Modifier.padding(top = 6.dp), fontSize = 13.sp, color = MiuixTheme.colorScheme.onBackgroundVariant, textAlign = TextAlign.Center)
    }
}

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
) {
    val visible = remember { mutableStateOf(show) }
    LaunchedEffect(show) { visible.value = show }
    SuperDialog(
        show = visible,
        title = title,
        summary = message,
        onDismissRequest = if (dismissible) ({ visible.value = false; onDismiss() }) else null,
    ) {
        if (alternateText != null && onAlternate != null) {
            TextButton(text = alternateText, onClick = { visible.value = false; onAlternate() }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (dismissText != null) {
                TextButton(text = dismissText, onClick = { visible.value = false; onDismiss() }, modifier = Modifier.weight(1f))
            }
            if (danger) {
                Button(onClick = { visible.value = false; onConfirm() }, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(color = MiuixTheme.colorScheme.error)) {
                    Text(confirmText, color = MiuixTheme.colorScheme.onError, fontWeight = FontWeight.Bold)
                }
            } else {
                Button(onClick = { visible.value = false; onConfirm() }, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColorsPrimary()) {
                    Text(confirmText, color = MiuixTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun ScrollColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), content = content)
}

@Composable
fun HorizontalRule(modifier: Modifier = Modifier) {
    HorizontalDivider(modifier = modifier.padding(vertical = 2.dp))
}
