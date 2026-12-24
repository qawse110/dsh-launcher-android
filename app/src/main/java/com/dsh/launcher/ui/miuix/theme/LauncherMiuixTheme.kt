package com.dsh.launcher.ui.miuix.theme

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * Miuix 自带 primary / error 色阶，但不规定业务里的成功、警告色。
 * 这里集中维护两套明暗可读的语义色，页面不再各自挑 Material 色值。
 */
@Immutable
data class LauncherSemanticColors(
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
)

@Composable
fun launcherSemanticColors(): LauncherSemanticColors {
    val scheme = MiuixTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    return remember(dark, scheme.primary, scheme.error) {
        if (dark) LauncherSemanticColors(
            success = Color(0xFF86E3A5), onSuccess = Color(0xFF07351A), successContainer = Color(0xFF173D29),
            warning = Color(0xFFFFD077), onWarning = Color(0xFF3B2600), warningContainer = Color(0xFF463408),
        ) else LauncherSemanticColors(
            success = Color(0xFF146C3B), onSuccess = Color.White, successContainer = Color(0xFFE4F5EA),
            warning = Color(0xFF875300), onWarning = Color.White, warningContainer = Color(0xFFFFF0D2),
        )
    }
}

/** 启动器统一的 Miuix 主题：跟随系统深浅色，Android 12+ 从壁纸取色；旧系统沿用品牌蓝种子。 */
@Composable
fun LauncherMiuixTheme(content: @Composable () -> Unit) {
    val wallpaperDynamic = Build.VERSION.SDK_INT >= 31
    val controller = remember(wallpaperDynamic) {
        ThemeController(
            colorSchemeMode = ColorSchemeMode.MonetSystem,
            // keyColor 为 null 时 ThemeController 使用系统壁纸取色；旧系统没有 Monet，改用品牌种子生成可读色板。
            keyColor = if (wallpaperDynamic) null else Color(0xFF4D6BFE),
        )
    }
    MiuixTheme(controller = controller) { content() }
}