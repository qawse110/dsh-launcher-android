package com.dsh.launcher.core

import android.content.Context
import java.util.Locale

/** frpc 远程访问的配置模型与纯策略；只允许转发本机 DSH。 */
object FrpConfig {
    const val VERSION = "0.72.1"
    const val ARCHIVE_NAME = "frp_" + VERSION + "_linux_arm64.tar.gz"
    const val ARCHIVE_SHA256 = "3e871c34999cc25a20078fe3ccd3e58c6bdd339abe7a07320c5431cb08f0ce2d"
    const val ARCHIVE_SIZE = 12_931_461L
    // 官方 Release 资产 API：固定资产 ID，Accept: application/octet-stream 取得同一归档；
    // 某些网络对 github.com/releases/download 跳转域名超时，而 api.github.com 可正常返回官方字节。
    const val RELEASE_URL = "https://api.github.com/repos/fatedier/frp/releases/assets/866174521"
    const val DSH_HOST = "127.0.0.1"
    const val DSH_PORT = 3080

    data class Settings(
        val enabled: Boolean = false,
        val serverAddr: String = "",
        val serverPort: Int = 7000,
        val token: String = "",
        val tlsEnabled: Boolean = true,
        val tcpEnabled: Boolean = false,
        val remotePort: Int = 0,
        val publicHost: String = "",
        val httpsEnabled: Boolean = false,
        val domain: String = "",
    )

    data class Endpoints(
        val tcpAuthority: String? = null,
        val tcpUrl: String? = null,
        val httpsAuthority: String? = null,
        val httpsUrl: String? = null,
        val publicUrl: String? = null,
        val trustedHosts: List<String> = emptyList(),
    )

    data class Validation(val ok: Boolean, val errors: List<String>)

    private val IPV4 = Regex("^(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])([.](25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])){3}$")
    private val LABEL = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")

    fun normalizeHost(raw: String): String? {
        val v = raw.trim().trimEnd('.').lowercase(Locale.US)
        if (v.isEmpty() || v.length > 253) return null
        if (IPV4.matches(v)) return v
        if (v.all { it.isDigit() || it == '.' }) return null
        val labels = v.split('.')
        if (labels.any { !LABEL.matches(it) }) return null
        return v
    }

    fun normalizeDomain(raw: String): String? {
        val v = normalizeHost(raw) ?: return null
        if (IPV4.matches(v) || !v.contains('.')) return null
        return if (v.all { it.code < 128 }) v else null
    }

    fun isIpv4Literal(raw: String): Boolean = IPV4.matches(normalizeHost(raw) ?: "")

    fun publicHostFor(s: Settings): String {
        val explicit = normalizeHost(s.publicHost)
        return if (!explicit.isNullOrEmpty()) explicit else normalizeHost(s.serverAddr) ?: ""
    }

    fun proxyBase(ctx: Context): String {
        val id = LanAccessPrefs.hostname(ctx).removePrefix("dsh-").substringBefore('.')
        return "dsh-" + id
    }

    fun validate(s: Settings, certPairPresent: Boolean = true): Validation {
        val errors = ArrayList<String>()
        if (normalizeHost(s.serverAddr) == null) errors.add("服务器地址需为 IPv4 或 ASCII 域名（不含协议、路径、端口）")
        if (s.serverPort !in 1..65535) errors.add("服务器端口需在 1..65535")
        if (s.token.isEmpty() || s.token.any { it.code < 0x20 || it.code == 0x7f }) errors.add("Token 不能为空且不能包含换行或控制字符")
        if (!s.tcpEnabled && !s.httpsEnabled) errors.add("至少启用一种入口：TCP 端口或 HTTPS 域名")
        if (s.tcpEnabled) {
            if (s.remotePort !in 1..65535) errors.add("TCP 远程端口需在 1..65535")
            val ph = s.publicHost.trim()
            if (ph.isNotEmpty() && normalizeHost(ph) == null) errors.add("TCP 公网主机需为 IPv4 或 ASCII 域名（不含协议、路径、端口）")
        }
        if (s.httpsEnabled) {
            if (normalizeDomain(s.domain) == null) errors.add("HTTPS 域名需为精确 ASCII FQDN（例如 dsh.example.com，不支持通配/端口）")
            if (!certPairPresent) errors.add("HTTPS 入口需要先导入证书链和未加密私钥")
        }
        return Validation(errors.isEmpty(), errors)
    }

    fun endpoints(s: Settings): Endpoints {
        val tcpAuth = if (s.tcpEnabled && s.remotePort in 1..65535) {
            val host = publicHostFor(s)
            if (host.isNotEmpty()) host + ":" + s.remotePort else null
        } else null
        val tcpUrl = tcpAuth?.let { "http://" + it + "/" }
        val httpsAuth = if (s.httpsEnabled) normalizeDomain(s.domain) else null
        val httpsUrl = httpsAuth?.let { "https://" + it + "/" }
        val trusted = ArrayList<String>()
        if (tcpAuth != null) trusted.add(tcpAuth)
        if (httpsAuth != null) trusted.add(httpsAuth)
        return Endpoints(tcpAuth, tcpUrl, httpsAuth, httpsUrl, httpsUrl ?: tcpUrl, trusted)
    }

    /** TOML 基础字符串完整转义；token 只写入私有配置，不进入日志。 */
    private fun tomlString(raw: String): String {
        val sb = StringBuilder("\"")
        for (ch in raw) {
            val c = ch.code
            when {
                c == 0x5c -> sb.append("\\\\")
                c == 0x22 -> sb.append("\\\"")
                c == 0x0a -> sb.append("\\n")
                c == 0x0d -> sb.append("\\r")
                c == 0x09 -> sb.append("\\t")
                c < 0x20 || c == 0x7f -> sb.append(String.format(Locale.US, "\\u%04x", c))
                else -> sb.append(ch)
            }
        }
        return sb.append("\"").toString()
    }

    fun buildToml(s: Settings, proxyBase: String, crtPath: String, keyPath: String, dnsServer: String? = null): String {
        val server = normalizeHost(s.serverAddr) ?: error("invalid serverAddr")
        val sb = StringBuilder()
        sb.append("serverAddr = ").append(tomlString(server)).append('\n')
        sb.append("serverPort = ").append(s.serverPort).append('\n')
        if (!dnsServer.isNullOrBlank()) sb.append("dnsServer = ").append(tomlString(dnsServer.trim())).append('\n')
        sb.append("loginFailExit = false\n")
        sb.append("auth.method = \"token\"\n")
        sb.append("auth.token = ").append(tomlString(s.token)).append('\n')
        sb.append("transport.tls.enable = ").append(if (s.tlsEnabled) "true" else "false").append('\n')
        sb.append("log.to = \"console\"\n")
        sb.append("log.level = \"info\"\n")
        sb.append("log.disablePrintColor = true\n")
        if (s.tcpEnabled) {
            sb.append("\n[[proxies]]\n")
            sb.append("name = ").append(tomlString(proxyBase + "-tcp")).append('\n')
            sb.append("type = \"tcp\"\n")
            sb.append("localIP = \"").append(DSH_HOST).append("\"\n")
            sb.append("localPort = ").append(DSH_PORT).append('\n')
            sb.append("remotePort = ").append(s.remotePort).append('\n')
        }
        if (s.httpsEnabled) {
            val domain = normalizeDomain(s.domain) ?: error("invalid domain")
            sb.append("\n[[proxies]]\n")
            sb.append("name = ").append(tomlString(proxyBase + "-https")).append('\n')
            sb.append("type = \"https\"\n")
            sb.append("customDomains = [").append(tomlString(domain)).append("]\n")
            sb.append("[proxies.plugin]\n")
            sb.append("type = \"https2http\"\n")
            sb.append("localAddr = \"").append(DSH_HOST).append(":").append(DSH_PORT).append("\"\n")
            sb.append("crtPath = ").append(tomlString(crtPath)).append('\n')
            sb.append("keyPath = ").append(tomlString(keyPath)).append('\n')
            sb.append("hostHeaderRewrite = ").append(tomlString(domain)).append('\n')
        }
        return sb.toString()
    }
}
