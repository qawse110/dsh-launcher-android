package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DshPublishingTest {
    private val host = "dsh-68d8deba.local"

    @Test fun lanOnlyKeepsExistingOfficialArguments() {
        val args = DshPublishing.buildArgs(true, host, null)
        assertEquals(listOf("--trusted-host", "$host:3090", "--public-url", "http://$host:3090/"), args)
        assertEquals(emptyList<String>(), DshPublishing.buildArgs(false, host, null))
    }

    @Test fun frpTcpOverridesPublishedUrlButKeepsLanTrustedHost() {
        val ep = FrpConfig.endpoints(FrpConfig.Settings(tcpEnabled = true, remotePort = 16080, serverAddr = "203.0.113.10"))
        val args = DshPublishing.buildArgs(true, host, ep)
        assertEquals(listOf("--trusted-host", "203.0.113.10:16080", "--trusted-host", "$host:3090", "--public-url", "http://203.0.113.10:16080/"), args)
    }

    @Test fun httpsIsCanonicalWhenBothEntriesEnabled() {
        val ep = FrpConfig.endpoints(FrpConfig.Settings(tcpEnabled = true, remotePort = 16080, httpsEnabled = true, domain = "dsh.example.com", serverAddr = "203.0.113.10"))
        val args = DshPublishing.buildArgs(false, host, ep)
        assertEquals(listOf("--trusted-host", "203.0.113.10:16080", "--trusted-host", "dsh.example.com", "--public-url", "https://dsh.example.com/"), args)
    }

    @Test fun tailscaleAddsTrustedHostWithoutChangingLanPublicUrlOrReplacingWifi() {
        val args = DshPublishing.buildArgs(true, host, null, listOf("100.75.56.41"))
        assertEquals(listOf("--trusted-host", "$host:3090", "--trusted-host", "100.75.56.41:3090", "--public-url", "http://$host:3090/"), args)
        // LAN 关闭时 Tailscale 不得单独进入 trusted-host（没有独立开关，也不会绕过总开关）。
        assertEquals(emptyList<String>(), DshPublishing.buildArgs(false, host, null, listOf("100.75.56.41")))
        // 仅接受严格 Tailscale CGNAT；不被 FRP 抢地址时去重。
        val filtered = DshPublishing.buildArgs(true, host, null, listOf("8.8.8.8", "100.128.0.1", "100.75.56.41", "100.75.56.41"))
        assertEquals(1, filtered.count { it == "100.75.56.41:3090" })
        assertTrue(filtered.none { it == "8.8.8.8:3090" || it == "100.128.0.1:3090" })
    }

    @Test fun tailscaleIsSecondaryTrustedHostWhenFrpIsCanonical() {
        val ep = FrpConfig.endpoints(FrpConfig.Settings(tcpEnabled = true, remotePort = 16080, httpsEnabled = true, domain = "dsh.example.com", serverAddr = "203.0.113.10"))
        val args = DshPublishing.buildArgs(true, host, ep, listOf("100.75.56.41"))
        assertEquals(listOf("--trusted-host", "203.0.113.10:16080", "--trusted-host", "dsh.example.com", "--trusted-host", "$host:3090", "--trusted-host", "100.75.56.41:3090", "--public-url", "https://dsh.example.com/"), args)
    }

    @Test fun parsesActualRenderedLauncherArguments() {
        val noArgs = "nohup /x/node /x/bin.js web --no-open > \"/x/web.log\" 2>&1 &"
        assertEquals("", DshPublishing.actualArgs(noArgs))
        val with = "nohup /x/node /x/bin.js web --no-open --trusted-host dsh.example.com --public-url https://dsh.example.com/ > \"/x/web.log\" 2>&1 &"
        assertEquals("--trusted-host dsh.example.com --public-url https://dsh.example.com/", DshPublishing.actualArgs(with))
        val desired = listOf("--trusted-host", "dsh.example.com", "--public-url", "https://dsh.example.com/")
        assertEquals(desired.joinToString(" "), DshPublishing.actualArgs(with))
        assertTrue(DshPublishing.actualArgs(with).contains("--public-url"))
    }
}
