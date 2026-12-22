package com.dsh.launcher.ui

import com.dsh.launcher.core.PreinstallCatalog

/** 控制台自动跟随判定：只有视图已经位于底部附近才跟随新输出，用户上翻阅读后不被抢走。 */
object ConsoleScrollModel {
    fun shouldFollow(maxScroll: Int, scrollY: Int, slopPx: Int): Boolean {
        if (maxScroll <= 0) return true
        return (maxScroll - scrollY) <= slopPx.coerceAtLeast(0)
    }
}

/** 插件技术标识 → 用户可读标题。未知扩展安全回退到原始包名，不隐藏身份。 */
object PluginDisplay {
    private val builtinTitles = mapOf(
        "dsh-status-bridge" to "状态桥接",
        "@dsh-external/dsh-status-bridge" to "状态桥接",
        "dsh-android-links" to "Android 存储桥接",
        "@dsh-external/dsh-android-links" to "Android 存储桥接",
        "dsh-web-mobile" to "移动端适配",
        "dsh-advisor-mobile-patch" to "顾问移动端补丁",
        "@dsh-external/dsh-advisor-mobile-patch" to "顾问移动端补丁",
        // 旧标识保留用于升级过渡期的展示；退役装配由 install-dsh 清理。
        "dsh-mobile-nav" to "移动端适配",
        "@dsh-external/dsh-mobile-nav" to "移动端适配",
        "dsh-net-proxy" to "网络代理",
        "router-preset" to "路由预设",
    )

    fun title(idOrName: String): String {
        builtinTitles[idOrName]?.let { return it }
        PreinstallCatalog.find(idOrName)?.let { return it.title }
        return idOrName
    }
}
