package com.dsh.launcher.core

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * Magpie 官方更新源/资产下载客户端（GitHub Release 为备用）。只在用户打开设置/点击操作时联网，不自动下载、不携带令牌。
 * 下载的每一跳（含重定向）都必须通过 MagpieUrlPolicy；错误信息不回显 URL/query/响应体。
 */
object MagpieOnlineClient {
    private const val USER_AGENT = "DSH-Launcher-Android"
    private val metadataClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()
    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(false)
        .addNetworkInterceptor(OfficialDownloadInterceptor())
        .build()

    private val cacheLock = Any()
    private var cachedAt = 0L
    private var cached: MagpieRelease? = null

    /** force=false 时使用短期内存缓存，避免 Settings 恢复/重绘反复请求 API 导致限流。 */
    fun latestRelease(force: Boolean, maxCacheAgeMs: Long = 60_000L): MagpieRelease {
        if (!force) synchronized(cacheLock) {
            val c = cached
            if (c != null && System.nanoTime() - cachedAt in 0..(maxCacheAgeMs * 1_000_000L)) return c
        }
        val release = fetchLatestRelease()
        synchronized(cacheLock) { cached = release; cachedAt = System.nanoTime() }
        return release
    }

    internal fun clearCache() { synchronized(cacheLock) { cached = null; cachedAt = 0L } }

    private fun fetchLatestRelease(): MagpieRelease {
        var firstFailure: Throwable? = null
        // 首选 Magpie 官方更新源：同时给出官方站点资产与 GitHub 官方备用地址；
        // 不依赖 GitHub API 的匿名额度，也能使用官方站点 CDN 直连。
        try {
            val body = getJson(OptionalEnvironment.MAGPIE_UPDATE_FEED_URL)
            return MagpieReleaseSource.parseLatestFeed(body).getOrThrow()
        } catch (t: Throwable) {
            firstFailure = t
        }
        // 官方更新源不可用时，再回退到 GitHub 官方最新 Release 元数据。
        try {
            val body = getJson(OptionalEnvironment.MAGPIE_LATEST_API_URL)
            return MagpieReleaseSource.parseLatest(body).getOrThrow()
        } catch (t: Throwable) {
            throw IOException(describeError(firstFailure ?: t))
        }
    }

    private fun getJson(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .get().build()
        metadataClient.newCall(request).execute().use { response ->
            val code = response.code
            if (code != 200) {
                val suffix = if (code == 403 || code == 429) "请求受限或暂时不可用" else "暂时不可用"
                throw IOException("官方更新服务${suffix}（HTTP $code），请稍后重试")
            }
            return response.body?.string() ?: throw IOException("官方更新服务元数据响应为空")
        }
    }

    /** 打开官方 release 资产字节流，并把整个下载链交给 block；响应/流由 use 关闭。 */
    internal fun <T> withDownload(release: MagpieRelease, block: (InputStream) -> T): T {
        var lastFailure: IOException? = null
        for (url in release.downloadUrls) {
            if (!MagpieUrlPolicy.isAllowedDownloadUrl(url)) {
                lastFailure = IOException("下载地址不是受信任的官方 HTTPS 地址，已中止")
                continue
            }
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/octet-stream")
                .header("Accept-Encoding", "identity")
                .header("User-Agent", USER_AGENT)
                .get().build()
            try {
                downloadClient.newCall(request).execute().use { response ->
                    if (response.code !in 200..299) {
                        throw IOException("官方二进制下载失败（HTTP ${response.code}），请稍后重试")
                    }
                    val body = response.body ?: throw IOException("官方二进制下载响应为空")
                    val declared = body.contentLength()
                    if (declared >= 0L && declared != release.sizeBytes) {
                        throw IOException("官方下载长度与 Release 元数据不一致，已中止")
                    }
                    return body.byteStream().use(block)
                }
            } catch (e: IOException) {
                // 仅在尚未消费/校验资产前连接失败时尝试下一个官方地址；
                // 一旦进入流式安装，长度/摘要/磁盘等失败由核心吸收并保留旧版，不重复下载。
                lastFailure = e
            }
        }
        throw lastFailure ?: IOException("官方更新源没有可用的下载地址，请检查网络后重试")
    }

    /** 界面向用户展示的脱敏错误：不拼接原始异常内容、URL、HTTP 响应体或运行时 key。 */
    fun describeError(error: Throwable?): String {
        val message = error?.message?.trim().orEmpty()
        val safePrefixes = listOf("官方", "下载", "校验", "无法", "磁盘", "临时", "新版", "SHA-256", "不支持", "GitHub", "旧版", "在线")
        if (message.isNotEmpty() && message.length <= 180 && safePrefixes.any { message.startsWith(it) } && !message.contains("://")) {
            return message
        }
        return when (error) {
            is UnknownHostException -> "无法连接 Magpie 官方更新服务，请检查网络后重试"
            is SocketTimeoutException -> "连接官方发布服务超时，请检查网络后重试"
            is IOException -> "网络连接中断或官方响应异常，请稍后重试"
            else -> "在线操作失败，请稍后重试"
        }
    }
}

/** OkHttp 在网络层（重定向后的每一跳）调用；非官方白名单 HTTPS 立即中止，先于响应体消费。 */
internal class OfficialDownloadInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!MagpieUrlPolicy.isAllowedDownloadUrl(request.url.toString())) {
            throw IOException("下载重定向到不受信任的地址，已中止")
        }
        return chain.proceed(request)
    }
}
