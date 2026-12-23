package com.dsh.launcher.core

import org.json.JSONObject

/**
 * Magpie 官方 DSH 适配器的 Android 接入契约。这里只做可单测的纯逻辑：
 * 不读取模型密钥、不生成 DSH provider 配置，也不解析 Magpie 的私有配置档。
 */
object MagpieDshContract {
    const val DEFAULT_GATEWAY_PORT = 3425

    /**
     * Magpie 自己的 HOME 仍是内置 Termux home；只额外告诉它真正的 DSH 目录和
     * 入口所在目录。DSH web 的 HOME 是 filesDir，而 Magpie web 的 HOME 是
     * Termux home，两者不同，所以不能靠 Magpie 自动猜。
     */
    fun magpieDshEnv(base: Map<String, String>, dshHome: String, dshBinDir: String): Map<String, String> {
        val env = LinkedHashMap(base)
        env["DSH_HOME"] = dshHome
        val path = base["PATH"].orEmpty()
        val parts = path.split(':').filter { it.isNotEmpty() }
        env["PATH"] = if (parts.contains(dshBinDir)) path else (listOf(dshBinDir) + parts).joinToString(":")
        return env
    }

    /** 从 Magpie 的 settings.json 只取网关端口；文件缺失用默认值，异常内容返回 null（不猜端口）。 */
    fun gatewayPort(settingsJson: String?): Int? {
        if (settingsJson.isNullOrBlank()) return DEFAULT_GATEWAY_PORT
        return try {
            val root = JSONObject(settingsJson)
            if (!root.has("port") || root.isNull("port")) return DEFAULT_GATEWAY_PORT
            val value = root.get("port")
            val port = when (value) {
                is Number -> value.toInt()
                is String -> value.trim().toIntOrNull()
                else -> null
            }
            port?.takeIf { it in 1..65535 }
        } catch (_: Throwable) { null }
    }

    /** /api/hello 必须是 2xx 且 name=magpie；只凭端口可连或 401 页面不能冒充网关。 */
    fun isMagpieHello(status: Int, body: String?): Boolean {
        if (status !in 200..299 || body.isNullOrBlank()) return false
        return try { JSONObject(body).optString("name") == "magpie" } catch (_: Throwable) { false }
    }

    /**
     * 官方状态入口在真实环境里应指出实际的 DSH profile 文件。这里只认这个
     * 可观察结果，不假定 Magpie 版本号或某个 DSH 版本支持与否。
     */
    fun recognizesDsh(statusExit: Int, output: String, dshHome: String, dshCliDir: String): Boolean {
        if (statusExit != 0 || output.isBlank()) return false
        val clean = stripAnsi(output).replace('\\', '/')
        // 状态入口即使找不到 CLI 也可能打印候选 profile 路径；必须排除这种伪识别。
        if (clean.contains("CLI not found", ignoreCase = true)) return false
        val normalizedHome = dshHome.replace('\\', '/').trimEnd('/')
        val normalizedCli = dshCliDir.replace('\\', '/').trimEnd('/')
        if (!clean.contains(normalizedHome)) return false
        if (!Regex("(?:profiles/[^\\s]+/)?cordis\\.patch\\.yml|config\\.ya?ml").containsMatchIn(clean)) return false
        // 只读探测同时验证 PATH 确实把官方 CLI 暴露给 Magpie；入口不必出现在输出里。
        return normalizedCli.isNotBlank()
    }

    fun recognizesDshHelp(exit: Int, output: String): Boolean =
        exit == 0 && Regex("magpie\\s+dsh\\s+disconnect").containsMatchIn(stripAnsi(output))

    fun stripAnsi(raw: String): String = raw.replace(Regex("\\u001B\\[[0-?]*[ -/]*[@-~]"), "")
}
