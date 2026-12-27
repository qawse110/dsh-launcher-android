package com.dsh.launcher.core

import java.security.SecureRandom

/** 局域网访问的纯策略：固定地址、可用私网 IPv4 选择、DSH 启动参数。 */
object LanAccessPolicy {
    const val LAN_PORT = 3090
    const val WEB_PORT = 3080
    const val HOST_PREFIX = "dsh-"
    const val HOST_SUFFIX = ".local"
    const val HOST_PATTERN = "^dsh-[0-9a-f]{8}\\.local$"

    data class Candidate(
        val interfaceName: String,
        val ipv4: String,
        val isUp: Boolean = true,
        val isLoopback: Boolean = false,
        val isPointToPoint: Boolean = false,
    )

    data class Plan(
        val enabled: Boolean,
        val hostname: String,
        val authority: String,
        val fixedUrl: String,
        val lanIp: String?,
        val interfaceName: String?,
        val fallbackUrl: String?,
        val dshArgs: List<String>,
    ) {
        val ready: Boolean get() = enabled && lanIp != null
    }

    fun newHostname(random: SecureRandom = SecureRandom()): String {
        val hex = CharArray(8) { "0123456789abcdef"[random.nextInt(16)] }.concatToString()
        return "$HOST_PREFIX$hex$HOST_SUFFIX"
    }

    fun isValidHostname(value: String): Boolean = Regex(HOST_PATTERN).matches(value)

    fun plan(enabled: Boolean, hostname: String, candidates: List<Candidate>): Plan {
        val authority = "$hostname:$LAN_PORT"
        val fixedUrl = "http://$authority/"
        val chosen = if (enabled) select(candidates) else null
        val fallback = chosen?.let { "http://${it.ipv4}:$LAN_PORT/" }
        val args = if (enabled) listOf(
            "--trusted-host", authority,
            "--public-url", fixedUrl,
        ) else emptyList()
        return Plan(
            enabled = enabled,
            hostname = hostname,
            authority = authority,
            fixedUrl = fixedUrl,
            lanIp = chosen?.ipv4,
            interfaceName = chosen?.interfaceName,
            fallbackUrl = fallback,
            dshArgs = args,
        )
    }

    /** 只选本机 WiFi/以太网/热点的 RFC1918 私网 IPv4；绝不选 loopback/公网/蜂窝/VPN。 */
    fun select(candidates: List<Candidate>): Candidate? {
        return candidates.asSequence()
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
            .filter { allowedInterface(it.interfaceName) }
            .filter { isRfc1918(it.ipv4) }
            .sortedWith(compareBy<Candidate>({ priority(it.interfaceName) }, { it.interfaceName }, { it.ipv4 }))
            .firstOrNull()
    }

    private fun allowedInterface(name: String): Boolean {
        val n = name.lowercase()
        if (n.startsWith("p2p")) return false
        return n.startsWith("wlan") || n.startsWith("swlan") || n.startsWith("wifi") ||
            n.startsWith("softap") || Regex("^ap[0-9]+$").matches(n) ||
            n.startsWith("eth") || n.startsWith("rndis") || n.startsWith("usb")
    }

    private fun priority(name: String): Int {
        val n = name.lowercase()
        return when {
            n == "wlan0" -> 0
            n.startsWith("wlan") -> 10
            n.startsWith("swlan") -> 20
            n.startsWith("wifi") -> 25
            n.startsWith("eth") -> 30
            n.startsWith("rndis") -> 40
            n.startsWith("usb") -> 45
            n.startsWith("ap") -> 50
            n.startsWith("softap") -> 60
            else -> 90
        }
    }

    fun isRfc1918(ip: String): Boolean {
        val parts = ip.split(".")
        if (parts.size != 4) return false
        val nums = parts.map { p -> p.toIntOrNull()?.takeIf { it in 0..255 && (p.length == 1 || !p.startsWith("0")) } ?: return false }
        return when (nums[0]) {
            10 -> true
            172 -> nums[1] in 16..31
            192 -> nums[1] == 168
            else -> false
        }
    }

    fun ipv4Bytes(ip: String): ByteArray? {
        if (!isRfc1918(ip)) return null
        return ip.split(".").map { it.toInt().toByte() }.toByteArray()
    }
}
