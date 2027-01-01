package com.dsh.launcher.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 局域网固定地址策略：只选私有 Wi-Fi/热点 IPv4，固定 mDNS 地址与可信参数稳定。 */
class LanAccessPolicyTest {
    private val host = "dsh-68d8deba.local"
    private fun c(name: String, ip: String, up: Boolean = true, loop: Boolean = false, p2p: Boolean = false) = LanAccessPolicy.Candidate(name, ip, up, loop, p2p)

    @Test fun `默认关闭时不监听不给 DSH 加任何参数`() {
        val plan = LanAccessPolicy.plan(false, host, listOf(c("wlan0", "192.168.31.46")))
        assertFalse(plan.enabled)
        assertFalse(plan.ready)
        assertNull(plan.lanIp)
        assertNull(plan.fallbackUrl)
        assertTrue(plan.dshArgs.isEmpty())
        assertEquals("http://dsh-68d8deba.local:3090/", plan.fixedUrl)
    }

    @Test fun `开启时生成固定地址、可信 Host 与 Origin 参数及当前 IP 备用地址`() {
        val plan = LanAccessPolicy.plan(true, host, listOf(c("wlan0", "192.168.31.46")))
        assertTrue(plan.ready)
        assertEquals("192.168.31.46", plan.lanIp)
        assertEquals("dsh-68d8deba.local:3090", plan.authority)
        assertEquals("http://dsh-68d8deba.local:3090/", plan.fixedUrl)
        assertEquals("http://192.168.31.46:3090/", plan.fallbackUrl)
        assertEquals(listOf("--trusted-host", "dsh-68d8deba.local:3090", "--public-url", "http://dsh-68d8deba.local:3090/"), plan.dshArgs)
        // 绝不使用通配绑定或通配可信 Host。
        assertFalse(plan.dshArgs.contains("0.0.0.0"))
        assertFalse(plan.dshArgs.any { it == "*" || it.endsWith(":3090/*") })
    }

    @Test fun `只选择 RFC1918 且允许的局域网接口`() {
        val all = listOf(
            c("lo", "127.0.0.1", loop = true),
            c("rmnet_data0", "10.20.30.40"),
            c("tun0", "10.8.0.2"),
            c("wlan0", "8.8.8.8"),
            c("wlan0", "172.15.255.255"),
            c("p2p0", "192.168.49.1", p2p = true),
            c("wlan0", "192.168.31.46"),
        )
        assertEquals("192.168.31.46", LanAccessPolicy.select(all)?.ipv4)
        assertNull(LanAccessPolicy.select(all.filter { it.interfaceName != "wlan0" || it.ipv4 != "192.168.31.46" }))
    }

    @Test fun `WiFi 优先于热点且停用或点对点接口被过滤`() {
        val chosen = LanAccessPolicy.select(listOf(
            c("ap0", "192.168.43.1"),
            c("wlan0", "192.168.31.46", up = false),
            c("wlan1", "192.168.31.47"),
            c("eth0", "10.0.0.5"),
            c("rndis0", "192.168.42.129"),
        ))
        assertEquals("wlan1", chosen?.interfaceName)
        assertEquals("192.168.43.1", LanAccessPolicy.select(listOf(c("ap0", "192.168.43.1")))?.ipv4)
        assertNull(LanAccessPolicy.select(emptyList()))
    }

    @Test fun `RFC1918 边界与 IPv4 字节转换校验严格`() {
        assertTrue(LanAccessPolicy.isRfc1918("10.0.0.1"))
        assertTrue(LanAccessPolicy.isRfc1918("172.16.0.1"))
        assertTrue(LanAccessPolicy.isRfc1918("172.31.255.254"))
        assertTrue(LanAccessPolicy.isRfc1918("192.168.255.1"))
        for (bad in listOf("172.32.0.1", "192.169.0.1", "172.15.9.9", "100.64.0.1", "169.254.1.1", "0.0.0.0", "192.168.01.1", "192.168.1", "192.168.1.256", "not-ip", "")) {
            assertFalse(bad, LanAccessPolicy.isRfc1918(bad))
        }
        assertArrayEquals(byteArrayOf(192.toByte(), 168.toByte(), 31, 46), LanAccessPolicy.ipv4Bytes("192.168.31.46"))
        assertNull(LanAccessPolicy.ipv4Bytes("8.8.8.8"))
    }

    @Test fun tailscaleAcceptsOnlyTailscaleInterfaceInCgnatAndAllowsPointToPoint() {
        val ts = c("tailscale0", "100.75.56.41", p2p = true)
        val wifi = c("wlan0", "192.168.31.24")
        assertEquals("tailscale0", LanAccessPolicy.selectTailscale(listOf(wifi, ts))?.interfaceName)
        assertEquals("100.75.56.41", LanAccessPolicy.selectTailscale(listOf(ts))?.ipv4)
        assertEquals("https://100.75.56.41:3090/", LanAccessPolicy.tailscaleEndpoint(ts)?.url)
        // 普通 Wi-Fi 策略绝不因 Tailscale 被取代；Tailscale 也不抢占普通 LAN。
        assertEquals("wlan0", LanAccessPolicy.select(listOf(wifi, ts))?.interfaceName)
        assertNull(LanAccessPolicy.select(listOf(ts)))
    }

    @Test fun tailscaleCgnatBoundariesAndStrictInterfaceValidation() {
        for (good in listOf("100.64.0.0", "100.64.0.1", "100.100.1.2", "100.127.255.255")) assertTrue(good, LanAccessPolicy.isTailscaleCgnat(good))
        for (bad in listOf("100.63.255.255", "100.128.0.0", "100.64.01.1", "100.64.0", "100.64.0.256", "100.64.0.1:3090", "192.168.31.24", "8.8.8.8", "fd7a:115c:a1e0::1", "")) assertFalse(bad, LanAccessPolicy.isTailscaleCgnat(bad))
        for (goodName in listOf("tailscale0", "tailscale1", "TailScale2")) assertTrue(goodName, LanAccessPolicy.isTailscaleInterface(goodName))
        for (badName in listOf("tun0", "tailscale", "tailscale0evil", "xtailscale0", "rmnet_data0", "wlan0")) assertFalse(badName, LanAccessPolicy.isTailscaleInterface(badName))
        val good = c("tailscale0", "100.75.56.41", p2p = true)
        val rejected = listOf(
            c("tun0", "100.75.56.41", p2p = true),
            c("wlan0", "100.75.56.41"),
            c("tailscale0", "100.128.0.1", p2p = true),
            c("tailscale0", "192.168.31.24", p2p = true),
            c("tailscale0", "100.75.56.41", up = false, p2p = true),
            c("tailscale0", "100.75.56.41", loop = true, p2p = true),
        )
        assertTrue(rejected.all { LanAccessPolicy.selectTailscale(listOf(it)) == null })
        assertNotNull(LanAccessPolicy.tailscaleEndpoint(good))
        assertNull(LanAccessPolicy.tailscaleEndpoint(c("tun0", "100.75.56.41")))
    }

    @Test fun `主机名为固定随机格式且每次随机不同`() {
        val a = LanAccessPolicy.newHostname()
        val b = LanAccessPolicy.newHostname()
        assertTrue(a, LanAccessPolicy.isValidHostname(a))
        assertTrue(b, LanAccessPolicy.isValidHostname(b))
        assertTrue(a.matches(Regex("dsh-[0-9a-f]{8}\\.local")))
        assertTrue(a != b)
        for (bad in listOf("dsh-68d8deba.local.evil.com", "evil.example", "dsh-zzzzzzzz.local", "dsh-1234.local", "http://dsh-68d8deba.local")) {
            assertFalse(bad, LanAccessPolicy.isValidHostname(bad))
        }
    }
}
