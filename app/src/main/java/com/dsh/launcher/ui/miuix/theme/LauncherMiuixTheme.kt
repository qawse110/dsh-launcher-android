package com.dsh.launcher.ui.miuix.theme

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.basic.Text as MiuixText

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

/** 仅用于验证依赖与 Compose 编译器；页面迁移后移除。 */
@Composable
internal fun MiuixToolchainProbe() { LauncherMiuixTheme { MiuixText("Miuix") } }
