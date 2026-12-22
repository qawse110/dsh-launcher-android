package com.dsh.launcher.core

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.IOException

/** 一次解析得到的官方 Magpie Release；sizeBytes/sha256 必须来自官方元数据。 */
data class MagpieRelease(
    val tag: String,
    val version: String,
    val assetName: String,
    /** 首选下载地址：当前官方更新源下发的官方资产地址（受 MagpieUrlPolicy 约束）。 */
    val assetUrl: String,
    val sizeBytes: Long,
    val sha256: String,
    /** 官方更新源附带的 GitHub 官方备用地址；只在首选连接失败时尝试。 */
    val fallbackUrl: String? = null,
) {
    val downloadUrls: List<String> get() = listOfNotNull(assetUrl, fallbackUrl).distinct()
}

/** 解析 Magpie 官方更新源或 GitHub 官方 Release 元数据；缺字段/异常大小/非白名单地址均拒绝。 */
object MagpieReleaseSource {
    const val MAX_ASSET_BYTES: Long = 384L * 1024L * 1024L
    private val TAG = Regex("^v(\\d+\\.\\d+\\.\\d+)$")
    private val VERSION = Regex("^\\d+\\.\\d+\\.\\d+$")
    private val DIGEST = Regex("^sha256:([0-9a-fA-F]{64})$")
    private val SHA = Regex("^([0-9a-fA-F]{64})$")

    /** 上游官方更新源 `usemagpie.ai/api/latest`：version 无 v 前缀，assets[name] 含 url/size/sha256/github。 */
    fun parseLatestFeed(json: String): Result<MagpieRelease> = runCatching {
        val root = JSONObject(json)
        val version = root.optString("version", "").trim()
        if (!VERSION.matches(version)) throw IOException("官方更新源版本格式异常，未下载")
        val assets = root.optJSONObject("assets") ?: throw IOException("官方更新源缺少资产列表")
        val asset = assets.optJSONObject(OptionalEnvironment.MAGPIE_ASSET_NAME)
            ?: throw IOException("官方更新源未提供 magpie-cli-android-arm64 资产")
        val size = asset.optLong("size", -1L)
        if (size <= 0L || size > MAX_ASSET_BYTES) throw IOException("官方 arm64 资产大小异常，未下载")
        val sha = asset.optString("sha256", "").trim()
        val hash = SHA.matchEntire(sha)?.groupValues?.get(1)?.lowercase()
            ?: throw IOException("官方更新源未提供有效 SHA-256 摘要，拒绝下载")
        val url = asset.optString("url", "").trim()
        if (!MagpieUrlPolicy.isAllowedDownloadUrl(url)) throw IOException("官方更新源下发了不受信任的下载地址，已拒绝")
        val github = asset.optString("github", "").trim().takeIf { it.isNotEmpty() }
        if (github != null && !MagpieUrlPolicy.isAllowedDownloadUrl(github)) {
            throw IOException("官方更新源下发了不受信任的备用下载地址，已拒绝")
        }
        MagpieRelease(
            tag = "v$version",
            version = version,
            assetName = OptionalEnvironment.MAGPIE_ASSET_NAME,
            assetUrl = url,
            sizeBytes = size,
            sha256 = hash,
            fallbackUrl = github,
        )
    }

    /** 备用来源：GitHub `releases/latest` 的 asset digest (`sha256:<hex>`)。 */
    fun parseLatest(json: String): Result<MagpieRelease> = runCatching {
        val root = JSONObject(json)
        if (root.optBoolean("draft", false) || root.optBoolean("prerelease", false)) {
            throw IOException("官方最新 Release 仍是预发布或草稿，未选择可安装版本")
        }
        val tag = root.optString("tag_name", "").trim()
        val match = TAG.matchEntire(tag) ?: throw IOException("官方 Release 版本标签格式异常，未下载")
        val assets = root.optJSONArray("assets") ?: throw IOException("官方 Release 缺少资产列表")
        val found = ArrayList<JSONObject>()
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            if (a.optString("name", "") == OptionalEnvironment.MAGPIE_ASSET_NAME) found += a
        }
        if (found.size != 1) throw IOException("官方 Release 未唯一提供 magpie-cli-android-arm64 资产")
        val asset = found[0]
        if (asset.optString("state", "uploaded") != "uploaded") throw IOException("官方 arm64 资产尚未上传完成")
        val size = asset.optLong("size", -1L)
        if (size <= 0L || size > MAX_ASSET_BYTES) throw IOException("官方 arm64 资产大小异常，未下载")
        val digest = asset.optString("digest", "").trim()
        val d = DIGEST.matchEntire(digest)?.groupValues?.get(1)?.lowercase()
            ?: throw IOException("官方 Release 未提供有效 SHA-256 摘要，拒绝下载")
        MagpieRelease(
            tag = tag,
            version = match.groupValues[1],
            assetName = OptionalEnvironment.MAGPIE_ASSET_NAME,
            assetUrl = OptionalEnvironment.MAGPIE_DOWNLOAD_ROOT + tag + "/" + OptionalEnvironment.MAGPIE_ASSET_NAME,
            sizeBytes = size,
            sha256 = d,
        )
    }
}

/**
 * 下载链每跳都经网络安全拦截器校验：只接受 HTTPS 443 且主机是 github.com、*.githubusercontent.com
 * 或 Magpie 官方资产站点 usemagpie.ai。不依赖仅检查初始 URL；违规重定向立即失败并清理临时文件。
 */
object MagpieUrlPolicy {
    private const val OFFICIAL_SITE = "usemagpie.ai"
    fun isAllowedDownloadUrl(raw: String): Boolean {
        val url = raw.toHttpUrlOrNull() ?: return false
        if (url.scheme != "https" || url.port != 443) return false
        val host = url.host.lowercase()
        return host == OFFICIAL_SITE || host == "github.com" ||
            (host.length > ".githubusercontent.com".length && host.endsWith(".githubusercontent.com"))
    }
}
