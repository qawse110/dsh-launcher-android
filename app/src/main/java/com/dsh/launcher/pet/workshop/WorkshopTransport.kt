package com.dsh.launcher.pet.workshop

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class WorkshopHttpResponse(
    val status: Int,
    val body: ByteArray,
    val etag: String?,
    val contentType: String?,
    val contentLength: Long?,
)

data class WorkshopDownloadResult(
    val status: Int,
    val bytesWritten: Long,
    val contentLength: Long?,
)

/** 允许 JVM 测试替换的 HTTP 边界；没有 CookieJar、Authorization 或任意请求凭据。 */
interface WorkshopTransport {
    fun get(url: String, headers: Map<String, String>, maxBytes: Long): WorkshopHttpResponse
    fun download(
        url: String,
        headers: Map<String, String>,
        maxBytes: Long,
        destination: File,
        onProgress: (Long, Long?) -> Unit,
        isCancelled: () -> Boolean,
    ): WorkshopDownloadResult
}

class OkHttpWorkshopTransport(userAgent: String) : WorkshopTransport {
    private val ua = userAgent.take(64)
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    override fun get(url: String, headers: Map<String, String>, maxBytes: Long): WorkshopHttpResponse {
        val builder = Request.Builder().url(url).get().header("User-Agent", ua)
        for ((k, v) in headers) builder.header(k, v)
        client.newCall(builder.build()).execute().use { response ->
            val body = response.body
            val declared = body?.contentLength()?.takeIf { it >= 0L }
            if (declared != null && declared > maxBytes) {
                throw WorkshopException("workshop_body_too_large", "工坊响应超过允许大小")
            }
            val out = java.io.ByteArrayOutputStream()
            if (body != null) {
                body.byteStream().use { input ->
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) throw WorkshopException("workshop_body_too_large", "工坊响应超过允许大小")
                        out.write(buf, 0, n)
                    }
                }
            }
            return WorkshopHttpResponse(response.code, out.toByteArray(), response.header("ETag"), response.header("Content-Type"), declared)
        }
    }

    override fun download(
        url: String,
        headers: Map<String, String>,
        maxBytes: Long,
        destination: File,
        onProgress: (Long, Long?) -> Unit,
        isCancelled: () -> Boolean,
    ): WorkshopDownloadResult {
        val builder = Request.Builder().url(url).get().header("User-Agent", ua)
        for ((k, v) in headers) builder.header(k, v)
        val call = client.newCall(builder.build())
        call.execute().use { response ->
            val declared = response.body?.contentLength()?.takeIf { it >= 0L }
            if (response.code != 200) return WorkshopDownloadResult(response.code, 0L, declared)
            if (declared != null && declared > maxBytes) throw WorkshopException("workshop_body_too_large", "下载包超过目录声明的大小")
            var total = 0L
            destination.parentFile?.mkdirs()
            FileOutputStream(destination).use { output ->
                response.body?.byteStream()?.use { input ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        if (isCancelled()) throw WorkshopCancelled()
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        total += n
                        if (total > maxBytes) throw WorkshopException("workshop_body_too_large", "下载包超过目录声明的大小")
                        output.write(buf, 0, n)
                        onProgress(total, declared)
                    }
                } ?: throw WorkshopException("workshop_bad_body", "工坊下载响应没有正文")
                output.flush()
                try { output.fd.sync() } catch (_: Exception) {}
            }
            return WorkshopDownloadResult(200, total, declared)
        }
    }
}
