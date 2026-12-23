package com.dsh.launcher.core

/**
 * 可选环境工具元数据（不是 DSH 插件，也不随 APK 携带可执行二进制）。
 * Magpie 仅在用户进入启动器「设置」并主动操作时，从 Magpie 官方更新源在线获取并校验。
 */
data class EnvironmentTool(
    val id: String,
    val assetName: String,
    val repository: String,
    val releasesUrl: String,
    val title: String,
    val summary: String,
    val license: String,
    val source: String,
) {
    /** 供旧待安装记录/展示使用的稳定版本无关标识；不表示固定二进制版本。 */
    val spec: String get() = id
    val licenseAssetPath: String get() = "optional-tools/magpie-LICENSE.txt"
}

object OptionalEnvironment {
    const val MAGPIE_REPOSITORY = "yetone/magpie"
    const val MAGPIE_ASSET_NAME = "magpie-cli-android-arm64"
    const val MAGPIE_UPDATE_FEED_URL = "https://usemagpie.ai/api/latest"
    const val MAGPIE_LATEST_API_URL = "https://api.github.com/repos/yetone/magpie/releases/latest"
    const val MAGPIE_RELEASES_URL = "https://github.com/yetone/magpie/releases"
    const val MAGPIE_DOWNLOAD_ROOT = "https://github.com/yetone/magpie/releases/download/"
    const val MAGPIE_EXECUTABLE_NAME = "magpie"
    const val MAGPIE_LICENSE_ASSET_PATH = "optional-tools/magpie-LICENSE.txt"

    /** 每次运行只解析官方最新稳定 Release；不在 APK 或清单里固定版本、大小或摘要。 */
    val magpie = EnvironmentTool(
        id = "magpie",
        assetName = MAGPIE_ASSET_NAME,
        repository = MAGPIE_REPOSITORY,
        releasesUrl = MAGPIE_RELEASES_URL,
        title = "Magpie 本地网关（在线环境工具）",
        summary = "从 Magpie 官方更新源在线获取并校验的 Android arm64 命令行工具：在启动器「设置」中按需安装与更新，不随 APK 携带二进制，不随首装写入环境。可显式开启官方 DSH 接入，由启动器提供真实 DSH 路径并托管仅回环的网关；模型选择、DSH 配置写入与断开恢复交给 Magpie 官方适配器。默认关闭，不替用户选模型。",
        license = "MIT",
        source = "yetone/magpie",
    )

    val all: List<EnvironmentTool> = listOf(magpie)
    val magpieSpec: String get() = magpie.spec

    fun toolById(id: String): EnvironmentTool? = all.firstOrNull { it.id == id }

    fun supportsAbi(abis: List<String>): Boolean = abis.any { it.equals("arm64-v8a", ignoreCase = true) }

    fun requiresInternet(tool: EnvironmentTool): Boolean = tool.id == magpie.id

    fun find(id: String?): EnvironmentTool? = all.firstOrNull { it.id == id }

    fun normalize(ids: List<String>): List<String> = ids.filter { it == magpie.id }.distinct()

    /** 只允许固定官方仓库、arm64 资产名与 MIT 证书描述；版本/摘要必须来自当次联网解析。 */
    fun isTrusted(tool: EnvironmentTool): Boolean =
        tool.id == magpie.id && tool.assetName == MAGPIE_ASSET_NAME && tool.repository == MAGPIE_REPOSITORY &&
            tool.releasesUrl == MAGPIE_RELEASES_URL && tool.license == "MIT" && tool.source == "yetone/magpie"

    fun isKnown(tool: EnvironmentTool): Boolean = isTrusted(tool)
}
