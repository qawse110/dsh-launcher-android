package com.dsh.launcher.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.net.Inet4Address
import java.net.NetworkInterface

/** 局域网访问运行时：固定 mDNS 地址、私网 IP:3090 中继、网络变化与恢复。 */
object LanAccessRuntime {
    data class Status(
        val enabled: Boolean,
        val hostname: String,
        val authority: String,
        val fixedUrl: String,
        val lanIp: String?,
        val interfaceName: String?,
        val fallbackUrl: String?,
        val dshRunning: Boolean,
        val relayRunning: Boolean,
        val mdnsRunning: Boolean,
        val error: String?,
        val mdnsError: String?,
        val activeConnections: Int,
    ) {
        val ready: Boolean get() = enabled && dshRunning && relayRunning && mdnsRunning
        val waitingForLan: Boolean get() = enabled && lanIp == null
    }

    private val relay = LanTcpRelay(upstreamPort = LanAccessPolicy.WEB_PORT)
    private var mdns: MdnsResponder? = null
    private var boundIp: String? = null
    private var mdnsKey: String? = null
    private var lastError: String? = null
    private var mdnsError: String? = null
    @Volatile private var lastDshUp = false
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var callbackContext: Context? = null
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val refresh = Runnable {
        val c = callbackContext ?: return@Runnable
        runCatching { ensureForCurrentNetwork(c) }
    }

    /** 只读候选接口：Android 枚举本机 IPv4，由纯策略过滤。 */
    fun readCandidates(): List<LanAccessPolicy.Candidate> {
        val result = ArrayList<LanAccessPolicy.Candidate>()
        val en = try { NetworkInterface.getNetworkInterfaces() } catch (_: Throwable) { null } ?: return result
        while (en.hasMoreElements()) {
            val ni = try { en.nextElement() } catch (_: Throwable) { continue }
            val name = runCatching { ni.name }.getOrNull() ?: continue
            val up = runCatching { ni.isUp }.getOrDefault(false)
            val loop = runCatching { ni.isLoopback }.getOrDefault(false)
            val p2p = runCatching { ni.isPointToPoint }.getOrDefault(false)
            val addrs = runCatching { ni.inetAddresses }.getOrNull() ?: continue
            while (addrs.hasMoreElements()) {
                val addr = try { addrs.nextElement() } catch (_: Throwable) { continue }
                if (addr is Inet4Address) {
                    val ip = addr.hostAddress?.substringBefore('%') ?: continue
                    result.add(LanAccessPolicy.Candidate(name, ip, up, loop, p2p))
                }
            }
        }
        return result
    }

    /** DshFlow 生成 web 命令时追加的官方参数：仅开启时带固定权威与 public URL。 */
    fun webLaunchArgs(ctx: Context): List<String> {
        if (!LanAccessPrefs.enabled(ctx)) return emptyList()
        val host = LanAccessPrefs.hostname(ctx)
        return listOf(
            "--trusted-host", "$host:${LanAccessPolicy.LAN_PORT}",
            "--public-url", "http://$host:${LanAccessPolicy.LAN_PORT}/",
        )
    }

    @Synchronized
    fun status(ctx: Context): Status {
        val app = ctx.applicationContext
        val enabled = LanAccessPrefs.enabled(app)
        val host = LanAccessPrefs.hostname(app)
        val plan = LanAccessPolicy.plan(enabled, host, readCandidates())
        // 不在主线程做 socket 探测：status() 由 UI 主线程每秒读取，使用后台协调器缓存的最近结果。
        val dshUp = lastDshUp || relay.isRunning
        return Status(
            enabled = enabled, hostname = host, authority = plan.authority, fixedUrl = plan.fixedUrl,
            lanIp = plan.lanIp, interfaceName = plan.interfaceName, fallbackUrl = plan.fallbackUrl,
            dshRunning = dshUp, relayRunning = relay.isRunning, mdnsRunning = mdns?.isRunning == true,
            error = lastError, mdnsError = mdnsError ?: mdns?.lastError, activeConnections = relay.connectionCount,
        )
    }

    /** 幂等协调：仅在 enabled 且 DSH 已运行且存在可用私网 IP 时绑定 relay + mDNS。 */
    @Synchronized
    fun ensureForCurrentNetwork(ctx: Context) {
        val app = ctx.applicationContext
        if (!LanAccessPrefs.enabled(app)) {
            stopGatewayLocked()
            unregisterNetworkCallbackLocked(app)
            lastError = null
            return
        }
        ensureNetworkCallbackLocked(app)
        val host = LanAccessPrefs.hostname(app)
        val plan = LanAccessPolicy.plan(true, host, readCandidates())
        val dshUp = runCatching { DshFlow.isPortListening(LanAccessPolicy.WEB_PORT) && DshFlow.httpResponds(LanAccessPolicy.WEB_PORT) }.getOrDefault(false)
        lastDshUp = dshUp
        val ip = plan.lanIp
        if (dshUp && !webScriptHasLanArgs(app, host)) {
            // 应用进程重建后 DSH 可能仍由旧脚本在跑：必须用带 trusted-host/public-url 的新脚本重启。
            relay.stop()
            boundIp = null
            stopMdnsLocked()
            lastError = null
            if (!restartForLanLocked(app) { msg -> AppLog.i("LanAccess", msg) }) {
                lastError = "DSH 正在运行但尚未应用局域网参数，稍后重试"
            }
            return
        }
        if (!dshUp || ip == null) {
            relay.stop()
            boundIp = null
            stopMdnsLocked()
            lastError = null
            return
        }
        if (relay.isRunning && boundIp == ip) {
            ensureMdnsLocked(app, plan)
            return
        }
        stopMdnsLocked()
        relay.stop()
        boundIp = null
        try {
            relay.start(ip, LanAccessPolicy.LAN_PORT)
            boundIp = ip
            lastError = null
        } catch (t: Throwable) {
            lastError = "端口 ${LanAccessPolicy.LAN_PORT} 无法在 $ip 监听：${t.message ?: t.javaClass.simpleName}"
            stopMdnsLocked()
            return
        }
        ensureMdnsLocked(app, plan)
    }

    private fun ensureMdnsLocked(app: Context, plan: LanAccessPolicy.Plan) {
        val ip = plan.lanIp ?: return
        val ifaceName = plan.interfaceName ?: return
        val key = "$ip|$ifaceName|${plan.hostname}"
        if (mdnsKey == key && mdns?.isRunning == true) return
        stopMdnsLocked()
        val responder = MdnsResponder(app)
        try {
            val iface = NetworkInterface.getByName(ifaceName)
                ?: error("找不到网络接口 $ifaceName")
            responder.start(iface, MdnsPackets.Config(hostname = plan.hostname, ipv4 = ip, port = LanAccessPolicy.LAN_PORT))
            mdns = responder
            mdnsKey = key
            mdnsError = null
        } catch (t: Throwable) {
            responder.stop()
            mdns = null
            mdnsKey = null
            mdnsError = "mDNS 固定域名发布失败：${t.message ?: t.javaClass.simpleName}"
        }
    }

    private fun stopMdnsLocked() {
        runCatching { mdns?.stop() }
        mdns = null
        mdnsKey = null
        mdnsError = null
    }

    private fun stopGatewayLocked() {
        relay.stop()
        boundIp = null
        stopMdnsLocked()
    }

    /** 用户切换开关：开启时若 DSH 已在跑但未带 LAN 参数，需重启本机 web（仍回环）后再放流。 */
    private fun webScriptHasLanArgs(app: Context, host: String): Boolean = runCatching {
        DshFlow.webLauncherFile(app).readText().contains("--trusted-host $host:${LanAccessPolicy.LAN_PORT}")
    }.getOrDefault(false)

    private fun restartForLanLocked(app: Context, log: (String) -> Unit): Boolean {
        log("[lan] DSH 正在运行但未带局域网参数，重启本机回环 web 以启用安全入口…")
        val launched = DshFlow.restartWebForPublishing(app, log) { ok ->
            if (!ok) runCatching { relay.stop() }
        }
        return launched
    }

    @Synchronized
    fun setEnabled(ctx: Context, enabled: Boolean, log: (String) -> Unit = {}): Boolean {
        val app = ctx.applicationContext
        if (!enabled) {
            LanAccessPrefs.setEnabled(app, false)
            stopGatewayLocked()
            lastError = null
            unregisterNetworkCallbackLocked(app)
            return true
        }
        LanAccessPrefs.setEnabled(app, true)
        val host = LanAccessPrefs.hostname(app)
        val running = runCatching { DshFlow.isPortListening(LanAccessPolicy.WEB_PORT) }.getOrDefault(false)
        if (running && !webScriptHasLanArgs(app, host)) {
            val ok = restartForLanLocked(app, log)
            if (!ok) lastError = "无法启动 DSH 以应用局域网参数（已有启动流程在执行？）"
            return ok
        }
        ensureForCurrentNetwork(app)
        return lastError == null
    }

    private fun ensureNetworkCallbackLocked(app: Context) {
        if (callback != null) return
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = scheduleRefresh()
            override fun onLost(network: Network) = scheduleRefresh()
            override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) = scheduleRefresh()
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = scheduleRefresh()
            private fun scheduleRefresh() {
                val c = callbackContext ?: return
                mainHandler.removeCallbacks(refresh)
                mainHandler.postDelayed(refresh, 900L)
            }
        }
        try {
            callbackContext = app
            cm.registerDefaultNetworkCallback(cb)
            callback = cb
        } catch (t: Throwable) {
            callback = null
            callbackContext = null
            lastError = "注册网络变化监听失败：${t.message}"
        }
    }

    private fun unregisterNetworkCallbackLocked(app: Context) {
        mainHandler.removeCallbacks(refresh)
        val cb = callback ?: return
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        runCatching { cm?.unregisterNetworkCallback(cb) }
        callback = null
        callbackContext = null
    }
}
