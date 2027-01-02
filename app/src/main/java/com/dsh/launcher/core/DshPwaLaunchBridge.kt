package com.dsh.launcher.core

import java.util.Locale

/**
 * Android 已安装 Chromium 应用冷启动时，首个根文档导航可能被标为 cross-site，
 * 浏览器因此不发送 DSH 的 SameSite=Strict 登录 Cookie。这里只识别这一种请求，
 * 返回不含任何会话信息的静态同源跳板，由浏览器自行再发起一次同源导航。
 *
 * 不认证、不代发请求、不改写/删除 Sec-Fetch-*、Origin 或 Cookie；最终是否可用仍由 DSH 决定。
 */
class DshPwaLaunchBridge(canonicalAuthority: String) {
    init {
        require(AUTHORITY.matches(canonicalAuthority)) { "invalid canonical authority" }
    }

    private val authority = canonicalAuthority.lowercase(Locale.ROOT)
    private val origin = "https://" + authority

    enum class Action { BOUNCE, RESUME }

    /** 只对精确的根冷启动或本机保留地址返回动作；其余请求一律返回 null，原样走上游。 */
    fun classify(req: MagpieRemoteHttpsProxy.Request): Action? {
        if (req.method != "GET" || req.header("upgrade") != null) return null
        // 我们的动作只适用于没有正文的普通 GET；避免把带正文/分块的请求提前截断。
        if (req.header("content-length") != null || req.header("transfer-encoding") != null) return null
        if (single(req, "host")?.let { it.equals(authority, ignoreCase = true) } != true) return null
        val origins = headers(req, "origin")
        if (origins.size > 1) return null
        if (origins.isNotEmpty()) {
            val value = origins.single().trim()
            if (value.isNotEmpty() && !value.equals(origin, ignoreCase = true)) return null
        }
        if (fetchValue(req, "sec-fetch-mode") != "navigate") return null
        if (fetchValue(req, "sec-fetch-dest") != "document") return null
        val site = fetchValue(req, "sec-fetch-site") ?: return null
        return when {
            req.target == "/" && site == "cross-site" -> Action.BOUNCE
            req.target == RESUME_TARGET && site == "same-origin" -> Action.RESUME
            else -> null
        }
    }

    private fun headers(req: MagpieRemoteHttpsProxy.Request, name: String): List<String> =
        req.headers.filter { it.name.equals(name, ignoreCase = true) }.map { it.value }

    private fun single(req: MagpieRemoteHttpsProxy.Request, name: String): String? {
        val values = headers(req, name)
        return if (values.size == 1) values.single().trim() else null
    }

    private fun fetchValue(req: MagpieRemoteHttpsProxy.Request, name: String): String? =
        single(req, name)?.lowercase(Locale.ROOT)

    companion object {
        const val RESUME_QUERY = "__dsh_launcher_resume=1"
        const val RESUME_TARGET = "/?$RESUME_QUERY"
        const val RESUME_JS_PATH = "/dsh-pwa-resume.js"
        private val AUTHORITY = Regex("^[A-Za-z0-9.\\[\\]:-]+$")

        /** 固定静态页面：无凭据、无请求数据、无内联脚本/样式，只有同源外部跳转脚本与手动链接。 */
        val bootstrapHtml: ByteArray = """
            <!doctype html>
            <html lang="zh-CN">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>正在打开 DeepSeek Harness</title>
            </head>
            <body>
            <main>
            <p>正在打开 DeepSeek Harness…</p>
            <p><a href="$RESUME_TARGET">如果没有自动打开，请点这里继续</a></p>
            </main>
            <script src="$RESUME_JS_PATH"></script>
            </body>
            </html>
        """.trimIndent().toByteArray(Charsets.UTF_8) + '\n'.code.toByte()

        val resumeJs: ByteArray = ("window.location.replace('" + RESUME_TARGET + "');\n").toByteArray(Charsets.UTF_8)
    }
}
