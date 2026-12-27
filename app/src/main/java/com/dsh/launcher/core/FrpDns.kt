package com.dsh.launcher.core

import android.content.Context
import android.net.ConnectivityManager
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Android 上官方 frpc（纯 Go 静态二进制）不读取 Android 系统解析器；未指定 dnsServer 时会回退到
 * /etc/resolv.conf 缺失后的本机 [::1]:53。运行时从当前网络的 LinkProperties 取系统 DNS 写入配置，
 * 不硬编码公共 DNS，也不把网络相关的 DNS 地址持久化为用户设置。
 */
object FrpDns {
    sealed interface Plan {
        /** IPv4 字面量 serverAddr，不需要 DNS。 */
        data object NotNeeded : Plan
        data class Selected(val server: String) : Plan
        data class Unavailable(val message: String) : Plan
    }

    private fun isNumericCandidate(raw: String): Boolean {
        val s = raw.trim()
        val looksV6 = s.contains(':') && s.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
        val looksV4 = s.isNotEmpty() && s.all { it.isDigit() || it == '.' }
        return looksV4 || looksV6
    }

    private fun parseNumeric(raw: String): InetAddress? {
        val s = raw.trim()
        if (!isNumericCandidate(s)) return null
        return runCatching { InetAddress.getByName(s) }.getOrNull()
    }

    /** 纯选择策略：优先 IPv4 单播 DNS，避开 loopback/any/link-local/multicast；只在必要时回退全局/ULA IPv6。 */
    fun selectServer(addresses: List<String>): String? {
        val usable = ArrayList<Pair<String, InetAddress>>()
        for (raw in addresses) {
            val s = raw.trim()
            if (s.isEmpty() || s.contains('%')) continue // link-local zone 依赖具体接口，不交给静态 dnsServer
            val addr = parseNumeric(s) ?: continue
            if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isMulticastAddress) continue
            if (addr !is Inet4Address && addr !is Inet6Address) continue
            usable.add(s.trimStart('[').trimEnd(']') to addr)
        }
        return usable.firstOrNull { it.second is Inet4Address }?.first ?: usable.firstOrNull { it.second is Inet6Address }?.first
    }

    internal fun systemServers(ctx: Context): List<String> {
        return try {
            val cm = ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return emptyList()
            val network = cm.activeNetwork ?: return emptyList()
            val lp = cm.getLinkProperties(network) ?: return emptyList()
            lp.dnsServers.mapNotNull { it.hostAddress }
        } catch (_: Throwable) { emptyList() }
    }

    fun current(ctx: Context): List<String> = systemServers(ctx)

    fun plan(ctx: Context, settings: FrpConfig.Settings): Plan {
        val host = FrpConfig.normalizeHost(settings.serverAddr)
        if (host != null && FrpConfig.isIpv4Literal(host)) return Plan.NotNeeded
        val label = host ?: settings.serverAddr.trim()
        val dns = selectServer(systemServers(ctx))
        return if (dns != null) Plan.Selected(dns) else Plan.Unavailable(
            "当前网络没有可用的系统 DNS，无法解析 frps 域名 " + label + "；请连接 Wi-Fi/移动数据或检查系统 DNS 设置。"
        )
    }
}
