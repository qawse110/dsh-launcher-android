// 顶层构建文件：声明插件版本，供各模块统一使用
// 注：AGP 9.0 已内置 Kotlin 支持，无需单独应用 org.jetbrains.kotlin.android
plugins {
    id("com.android.application") version "9.0.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
}
