package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrpDnsTest {
    @Test fun prefersIpv4SystemDnsAndSkipsUnusableAddresses() {
        val servers = listOf(
            "fd00:6868:6868::1",
            "fe80::1%wlan0",
            "::1",
            "127.0.0.1",
            "0.0.0.0",
            "224.0.0.251",
            "169.254.1.1",
            "192.168.31.1",
            "223.5.5.5",
        )
        assertEquals("192.168.31.1", FrpDns.selectServer(servers))
    }

    @Test fun fallsBackToGlobalOrUlaIpv6WhenNoIpv4() {
        assertEquals("fd00:6868:6868::1", FrpDns.selectServer(listOf("fe80::1%wlan0", "::1", "fd00:6868:6868::1")))
        assertEquals("2001:4860:4860::8888", FrpDns.selectServer(listOf("2001:4860:4860::8888")))
    }

    @Test fun returnsNullForEmptyOrNonNumericOrAllUnusableServers() {
        assertNull(FrpDns.selectServer(emptyList()))
        assertNull(FrpDns.selectServer(listOf("router.local", "not-an-ip", "", "192.168.31.1:53")))
        assertNull(FrpDns.selectServer(listOf("127.0.0.1", "169.254.1.1", "::1", "fe80::1%wlan0")))
    }

    @Test fun ipv4DetectionDistinguishesLiteralFromHostname() {
        assertEquals(true, FrpConfig.isIpv4Literal("192.168.31.1"))
        assertEquals(true, FrpConfig.isIpv4Literal("127.0.0.1"))
        assertEquals(false, FrpConfig.isIpv4Literal("frp-hat.com"))
        assertEquals(false, FrpConfig.isIpv4Literal("999.1.1.1"))
        assertEquals(false, FrpConfig.isIpv4Literal("localhost"))
    }
}
