package com.dsh.launcher.core

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** 插件来源的只读解析器；不执行元数据中的任何字符串，只返回经过严格校验的版本/提交。 */
object PluginReleaseSource {
    const val REGISTRY_OFFICIAL = "https://registry.npmjs.org"
    const val REGISTRY_MIRROR = "https://registry.npmmirror.com"
    private const val MAX_BODY = 6 * 1024 * 1024

    data class HttpResponse(val code: Int, val body: String)
    fun interface HttpGet { fun get(url: String, accept: String): HttpResponse }
    class SourceException(message: String) : Exception(message)

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true).followSslRedirects(true).build()
    }

    val defaultHttp = HttpGet { url, accept ->
        val req = Request.Builder().url(url).header("Accept", accept).header("User-Agent", "DshLauncher-Android").build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body
            val declared = body?.contentLength() ?: -1L
            if (declared > MAX_BODY) throw SourceException("响应过大，已拒绝解析")
            val text = resp.peekBody((MAX_BODY + 1).toLong()).string()
            if (text.toByteArray(Charsets.UTF_8).size > MAX_BODY) throw SourceException("响应过大，已拒绝解析")
            HttpResponse(resp.code, text)
        }
    }

    data class NpmRelease(val packageName: String, val version: String, val registry: String)

    fun resolveNpm(packageName: String, http: HttpGet = defaultHttp): NpmRelease {
        if (!PluginUpdateLogic.validPackageName(packageName)) throw SourceException("npm 包名不合法")
        val encoded = URLEncoder.encode(packageName, "UTF-8").replace("+", "%20")
        val errors = ArrayList<String>()
        for (base in listOf(REGISTRY_OFFICIAL, REGISTRY_MIRROR)) {
            try {
                val url = base + "/" + encoded
                val r = http.get(url, "application/vnd.npm.install-v1+json")
                if (r.code != 200) throw SourceException("HTTP " + r.code)
                val j = JSONObject(r.body)
                val returnedName = j.optString("name", "")
                if (returnedName != packageName) throw SourceException("返回包名不一致")
                val tags = j.optJSONObject("dist-tags") ?: throw SourceException("缺少 dist-tags")
                val latest = tags.optString("latest", "").trim()
                if (!PluginUpdateLogic.validNpmExactSpec(packageName, latest)) throw SourceException("latest 不是合法精确 SemVer")
                val versions = j.optJSONObject("versions")
                if (versions != null && !versions.has(latest)) throw SourceException("dist-tags.latest 未出现在 versions 中")
                return NpmRelease(packageName, latest, base)
            } catch (t: Throwable) {
                val reason = when (t) {
                    is org.json.JSONException -> "元数据格式无效"
                    is SourceException -> t.message ?: "不可用"
                    is IOException -> "网络不可用"
                    else -> "不可用"
                }
                errors.add((if (base == REGISTRY_MIRROR) "备用源" else "官方源") + "：" + reason.take(80))
            }
        }
        throw SourceException("获取 npm 最新版失败（" + errors.joinToString("；") + "）")
    }

    data class GitRelease(val slug: String, val commit: String)

    fun resolveGithubHead(slug: String, http: HttpGet = defaultHttp): GitRelease {
        val parts = slug.split('/')
        if (parts.size != 2) throw SourceException("GitHub 仓库格式不合法")
        val owner = parts[0]; val repo = parts[1]
        // 借 gitExactSpec 同一白名单校验 owner/repo，commit 占位只用于检查坐标。
        if (PluginUpdateLogic.gitExactSpec(owner, repo, "0".repeat(40)) == null) throw SourceException("GitHub 仓库名不合法")
        val url = "https://api.github.com/repos/" + owner + "/" + repo + "/commits/HEAD"
        val r = try { http.get(url, "application/vnd.github+json") } catch (t: IOException) { throw SourceException("获取 GitHub 最新提交失败（网络不可用）") }
        if (r.code != 200) {
            val why = when (r.code) { 403 -> "API 限频或无权限"; 404 -> "仓库不存在或私有"; else -> "HTTP " + r.code }
            throw SourceException("获取 GitHub 最新提交失败（" + why + "）")
        }
        val sha = try { JSONObject(r.body).optString("sha", "") } catch (_: Throwable) { "" }
        if (!PluginUpdateLogic.validGitSha(sha)) throw SourceException("GitHub 返回的提交不是 40 位小写 SHA")
        return GitRelease(owner + "/" + repo, sha)
    }
}
