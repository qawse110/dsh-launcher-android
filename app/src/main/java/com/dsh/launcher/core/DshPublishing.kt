package com.dsh.launcher.core

import android.content.Context

/** 合并 LAN 与 FRP 的 DSH 官方 Host/入口参数；任何时刻 DSH 只发布一个 public-url。 */
object DshPublishing {
    fun activeFrp(ctx: Context): FrpConfig.Settings? {
        val s = FrpPrefs.load(ctx)
        if (!s.enabled) return null
        val v = FrpConfig.validate(s, FrpCertStore.status(ctx).pairPresent)
        return if (v.ok) s else null
    }

    fun buildArgs(lanEnabled: Boolean, lanHost: String, frp: FrpConfig.Endpoints?, tailscaleIps: List<String> = emptyList()): List<String> {
        val trusted = ArrayList<String>()
        if (frp != null) trusted.addAll(frp.trustedHosts)
        if (lanEnabled && lanHost.isNotBlank()) {
            val lanAuthority = lanHost + ":" + LanAccessPolicy.LAN_PORT
            if (!trusted.contains(lanAuthority)) trusted.add(lanAuthority)
            // Tailscale 只增加受信任的数值 IP authority，仍是 LAN 的附加通道；绝不取代固定 .local public-url。
            for (ip in tailscaleIps) {
                if (!LanAccessPolicy.isTailscaleCgnat(ip)) continue
                val authority = ip + ":" + LanAccessPolicy.LAN_PORT
                if (!trusted.contains(authority)) trusted.add(authority)
            }
        }
        if (trusted.isEmpty() && frp?.publicUrl == null) return emptyList()
        val args = ArrayList<String>()
        for (a in trusted) { args.add("--trusted-host"); args.add(a) }
        val publicUrl = frp?.publicUrl ?: ("http://" + lanHost + ":" + LanAccessPolicy.LAN_PORT + "/")
        args.add("--public-url"); args.add(publicUrl)
        return args
    }

    fun args(ctx: Context): List<String> {
        val lanEnabled = LanAccessPrefs.enabled(ctx)
        val lanHost = if (lanEnabled) LanAccessPrefs.hostname(ctx) else ""
        val active = activeFrp(ctx)
        val endpoints = active?.let { FrpConfig.endpoints(it) }
        val tailscaleIps = if (lanEnabled) {
            runCatching { listOfNotNull(LanAccessPolicy.selectTailscale(LanAccessRuntime.readCandidates())?.ipv4) }.getOrDefault(emptyList())
        } else emptyList()
        return buildArgs(lanEnabled, lanHost, endpoints, tailscaleIps)
    }

    /** 从已渲染启动脚本取 web --no-open 之后的实际参数；用于判断运行中的 DSH 是否需重启。 */
    fun actualArgs(script: String): String {
        val marker = "web --no-open"
        val line = script.lineSequence().firstOrNull { it.contains(marker) } ?: return ""
        val rest = line.substringAfter(marker)
        val end = rest.indexOf(" >")
        return (if (end >= 0) rest.substring(0, end) else rest).trim()
    }

    fun scriptMatches(ctx: Context, desired: List<String> = args(ctx)): Boolean {
        val script = runCatching { DshFlow.webLauncherFile(ctx).readText() }.getOrNull() ?: return false
        return actualArgs(script) == desired.joinToString(" ")
    }
}
