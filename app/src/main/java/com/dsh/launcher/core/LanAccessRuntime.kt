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
        val tailscaleIp: String? = null,
        val tailscaleInterface: String? = null,
        val tailscaleUrl: String? = null,
        val tailscaleRelayRunning: Boolean = false,
        val tailscaleError: String? = null,
        val tailscaleActiveConnections: Int = 0,
        val tailscaleBootstrapUrl: String? = null,
    ) {
        val ready: Boolean get() = enabled && dshRunning && relayRunning && mdnsRunning
        val tailscaleReady: Boolean get() = enabled && dshRunning && tailscaleRelayRunning
        val waitingForLan: Boolean get() = enabled && lanIp == null
    }

    private val relay = LanTcpRelay(upstreamPort = LanAccessPolicy.WEB_PORT)
    private var tailscaleProxy: MagpieRemoteHttpsProxy? = null
    private var boundTailscaleIp: String? = null
    private var boundTailscaleLeafFp: String? = null
    private var tailscaleError: String? = null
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
        val candidates = readCandidates()
        val plan = LanAccessPolicy.plan(enabled, host, candidates)
        val ts = LanAccessPolicy.selectTailscale(candidates)?.let { LanAccessPolicy.tailscaleEndpoint(it) }
        // 不在主线程做 socket 探测：status() 由 UI 主线程每秒读取，使用后台协调器缓存的最近结果。
        val dshUp = lastDshUp || relay.isRunning || tailscaleProxy?.isRunning == true
        val tsRunning = tailscaleProxy?.isRunning == true && ts != null && boundTailscaleIp == ts.ipv4
        return Status(
            enabled = enabled, hostname = host, authority = plan.authority, fixedUrl = plan.fixedUrl,
            lanIp = plan.lanIp, interfaceName = plan.interfaceName, fallbackUrl = plan.fallbackUrl,
            dshRunning = dshUp, relayRunning = relay.isRunning, mdnsRunning = mdns?.isRunning == true,
            error = lastError, mdnsError = mdnsError ?: mdns?.lastError, activeConnections = relay.connectionCount,
            tailscaleIp = ts?.ipv4, tailscaleInterface = ts?.interfaceName, tailscaleUrl = ts?.url,
            tailscaleRelayRunning = tsRunning,
            tailscaleError = tailscaleError, tailscaleActiveConnections = tailscaleProxy?.connectionCount ?: 0,
            tailscaleBootstrapUrl = if (enabled && dshUp && tsRunning) RemotePwaBootstrapRuntime.url() else null,
        )
    }

    /** 仅用于显式复制到自己的受信 Tailscale 设备的临时所有者登录链接；不得记录、持久化或放进 UI state。 */
    fun remoteOwnerLink(ctx: Context): String? {
        val st = status(ctx.applicationContext)
        if (!st.tailscaleReady || st.tailscaleIp == null) return null
        val token = DshFlow.currentWebLaunchToken(ctx.applicationContext) ?: return null
        return composeOwnerLink(st.tailscaleUrl, token)
    }

    internal fun composeOwnerLink(baseUrl: String?, token: String?): String? {
        if (baseUrl.isNullOrBlank() || token.isNullOrBlank() || !baseUrl.startsWith("https://")) return null
        return baseUrl.trimEnd('/') + "/?token=" + token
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
        val candidates = readCandidates()
        val plan = LanAccessPolicy.plan(true, host, candidates)
        val tailscale = LanAccessPolicy.selectTailscale(candidates)?.let { LanAccessPolicy.tailscaleEndpoint(it) }
        val dshUp = runCatching { DshFlow.isPortListening(LanAccessPolicy.WEB_PORT) && DshFlow.httpResponds(LanAccessPolicy.WEB_PORT) }.getOrDefault(false)
        lastDshUp = dshUp
        // Tailscale 上线/下线/IP 变更会改变 LAN 管理的 trusted-host 集合，必须让 DSH 真正加载新参数或撤下旧 authority。
        if (dshUp && !runCatching { DshPublishing.scriptMatches(app) }.getOrDefault(false)) {
            stopGatewayLocked()
            lastError = null
            if (!restartForLanLocked(app) { msg -> AppLog.i("LanAccess", msg) }) {
                lastError = "DSH 正在运行但尚未应用局域网/Tailscale 参数，稍后重试"
            }
            return
        }
        if (!dshUp) {
            stopGatewayLocked()
            lastError = null
            return
        }
        // Wi-Fi 信道：固定 mDNS + RFC1918 地址监听；失败不影响独立的 Tailscale 信道。
        val ip = plan.lanIp
        if (ip == null) {
            relay.stop(); boundIp = null; stopMdnsLocked(); lastError = null
        } else if (relay.isRunning && boundIp == ip) {
            ensureMdnsLocked(app, plan)
        } else {
            stopMdnsLocked()
            relay.stop()
            boundIp = null
            try {
                relay.start(ip, LanAccessPolicy.LAN_PORT)
                boundIp = ip
                lastError = null
                ensureMdnsLocked(app, plan)
            } catch (t: Throwable) {
                lastError = "端口 ${LanAccessPolicy.LAN_PORT} 无法在 $ip 监听：${t.message ?: t.javaClass.simpleName}"
                boundIp = null
                stopMdnsLocked()
            }
        }
        // Tailscale 信道：绑定在线 tailscale0 IPv4:3090 的 HTTPS PWA 反代，不绑定通配地址、不启动 mDNS；Wi-Fi 原入口保持不变。
        if (tailscale == null) {
            stopTailscaleLocked()
        } else {
            val identity = try {
                MagpieRemoteTlsStore.getOrCreate(app, tailscale.ipv4)
            } catch (t: Throwable) {
                stopTailscaleLocked()
                tailscaleError = "无法创建 DSH 远程 HTTPS 身份：" + (t.message ?: t.javaClass.simpleName).take(90)
                return
            }
            val boot = RemotePwaBootstrapRuntime.update("dsh", RemotePwaBootstrapRuntime.wantFor(identity))
            if (!boot.running) {
                stopTailscaleLocked()
                tailscaleError = "DSH 根证书引导端口 ${RemotePwaBootstrapRuntime.PORT} 无法监听：" + (boot.error ?: "未知错误").take(80)
                return
            }
            val leafFp = MagpieRemoteTls.fingerprint(identity.leafCert)
            if (tailscaleProxy?.isRunning == true && boundTailscaleIp == tailscale.ipv4 && boundTailscaleLeafFp == leafFp) return
            tailscaleProxy?.stop(); tailscaleProxy = null; boundTailscaleIp = null; boundTailscaleLeafFp = null; tailscaleError = null
            try {
                val canonicalAuthority = tailscale.ipv4 + ":" + LanAccessPolicy.LAN_PORT
                val proxy = MagpieRemoteHttpsProxy(
                    upstreamPort = LanAccessPolicy.WEB_PORT,
                    sslContext = MagpieRemoteTls.sslContext(identity),
                    resources = DshRemotePwaAssets.httpsResources(),
                    injectedHtmlTag = DshRemotePwaAssets.INJECT_TAG,
                    canonicalAuthority = canonicalAuthority,
                    coldLaunchBridge = DshPwaLaunchBridge(canonicalAuthority),
                )
                proxy.start(tailscale.ipv4, LanAccessPolicy.LAN_PORT)
                tailscaleProxy = proxy
                boundTailscaleIp = tailscale.ipv4
                boundTailscaleLeafFp = leafFp
                tailscaleError = null
            } catch (t: Throwable) {
                tailscaleProxy?.stop(); tailscaleProxy = null; boundTailscaleIp = null; boundTailscaleLeafFp = null
                RemotePwaBootstrapRuntime.update("dsh", null)
                tailscaleError = "Tailscale 地址 ${tailscale.ipv4}:${LanAccessPolicy.LAN_PORT} 的 DSH HTTPS 无法监听：${t.message ?: t.javaClass.simpleName}"
            }
        }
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

    private fun stopTailscaleLocked() {
        runCatching { tailscaleProxy?.stop() }
        tailscaleProxy = null
        boundTailscaleIp = null
        boundTailscaleLeafFp = null
        tailscaleError = null
        RemotePwaBootstrapRuntime.update("dsh", null)
    }

    private fun stopGatewayLocked() {
        relay.stop()
        boundIp = null
        stopMdnsLocked()
        stopTailscaleLocked()
    }

    /** 用户切换开关：开启时若 DSH 已在跑但未带当前 LAN/Tailscale 参数，需重启本机 web（仍回环）后再放流。 */
    private fun restartForLanLocked(app: Context, log: (String) -> Unit): Boolean {
        log("[lan] DSH 正在运行但未带当前局域网/Tailscale 参数，重启本机回环 web 以更新安全入口…")
        val launched = DshFlow.restartWebForPublishing(app, log) { ok ->
            if (ok) runCatching { ensureForCurrentNetwork(app) }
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
            // 立即停止两路监听后，若 DSH 仍在运行且脚本还信任旧 LAN/Tailscale authority，将其撤下（保留仍有效的 FRP 参数）。
            val running = runCatching { DshFlow.isPortListening(LanAccessPolicy.WEB_PORT) }.getOrDefault(false)
            if (running && !runCatching { DshPublishing.scriptMatches(app) }.getOrDefault(false)) {
                val launched = restartForLanLocked(app, log)
                if (!launched) lastError = "入口已停止，但 DSH 撤下参数未启动；稍后会自动重试"
                return launched
            }
            return true
        }
        LanAccessPrefs.setEnabled(app, true)
        val host = LanAccessPrefs.hostname(app)
        val running = runCatching { DshFlow.isPortListening(LanAccessPolicy.WEB_PORT) }.getOrDefault(false)
        if (running && !runCatching { DshPublishing.scriptMatches(app) }.getOrDefault(false)) {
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
