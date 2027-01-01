package com.dsh.launcher.core

import android.content.Context

/** 仅 Tailscale 的 Magpie 配置网页远程入口。默认关闭；不监听 Wi-Fi、蜂窝、通配地址或 FRP。 */
object MagpieRemoteRuntime {
    const val PORT = 3091
    const val BOOTSTRAP_PORT = MagpieRemotePwaAssets.BOOTSTRAP_PORT
    private const val PREFS = "magpie_remote_access"
    private const val KEY_ENABLED = "enabled"

    data class Status(
        val enabled: Boolean = false,
        val running: Boolean = false,
        val ip: String? = null,
        val webPort: Int? = null,
        val urlMasked: String? = null,
        val detail: String = "未开启",
    )

    @Volatile private var last = Status()
    private var proxy: MagpieRemoteHttpsProxy? = null
    private var relayIp: String? = null
    private var relayUpstream: Int? = null
    private var relayLeafFp: String? = null
    private var appliedExternal: String? = null

    fun enabled(ctx: Context): Boolean = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)
    fun snapshot(): Status = last

    private fun stopRelay() {
        runCatching { proxy?.stop() }
        proxy = null; relayIp = null; relayUpstream = null; relayLeafFp = null
    }

    private fun stopAndRelease() {
        stopRelay()
        RemotePwaBootstrapRuntime.update("magpie", null)
    }

    private fun restoreLocal(ctx: Context) {
        if (appliedExternal != null) {
            appliedExternal = null
            runCatching { MagpieWebLauncher.configureExternal(ctx, null) }
        }
    }

    @Synchronized
    fun setEnabled(ctx: Context, value: Boolean): Status {
        val app = ctx.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, value).apply()
        if (!value) {
            stopAndRelease(); restoreLocal(app)
            last = Status(false, false, null, null, null, "未开启")
            return last
        }
        return ensure(app)
    }

    /** 幂等协调：Tailscale 接口/IP 或 Magpie web 端口变化时重建中继，外部失败绝不影响 DSH 回环网关。 */
    @Synchronized
    fun ensure(ctx: Context): Status {
        val app = ctx.applicationContext
        if (!enabled(app)) {
            stopAndRelease(); restoreLocal(app)
            last = Status(false, false, null, null, null, "未开启"); return last
        }
        val bin = MagpieInstaller.installedBinary(app)
        if (bin == null) {
            stopAndRelease(); restoreLocal(app)
            last = Status(true, false, null, null, null, "Magpie 尚未安装"); return last
        }
        val ts = LanAccessPolicy.selectTailscale(LanAccessRuntime.readCandidates())
        if (ts == null) {
            stopAndRelease(); restoreLocal(app)
            last = Status(true, false, null, null, null, "等待在线 Tailscale（tailscale0 / 100.64.0.0/10）"); return last
        }
        val external = "https://" + ts.ipv4 + ":" + PORT
        if (external != appliedExternal) {
            stopAndRelease(); appliedExternal = external
        }
        val gateway = MagpieWebLauncher.configureExternal(app, external)
        if (!gateway.running) {
            stopAndRelease()
            last = Status(true, false, ts.ipv4, null, null, "Magpie 服务未就绪：" + gateway.detail.take(120)); return last
        }
        val webPort = MagpieWebLauncher.activeWebPort()
        if (webPort == null) {
            stopAndRelease()
            last = Status(true, false, ts.ipv4, null, null, "Magpie 配置页未在回环就绪"); return last
        }
        val identity = try {
            MagpieRemoteTlsStore.getOrCreate(app, ts.ipv4)
        } catch (t: Throwable) {
            stopAndRelease()
            last = Status(true, false, ts.ipv4, webPort, null, "无法创建远程 HTTPS 身份：" + (t.message ?: t.javaClass.simpleName).take(100))
            return last
        }
        val boot = RemotePwaBootstrapRuntime.update("magpie", RemotePwaBootstrapRuntime.wantFor(identity))
        if (!boot.running) {
            stopAndRelease()
            last = Status(true, false, ts.ipv4, webPort, null, "远程根证书引导端口 " + BOOTSTRAP_PORT + " 无法监听：" + (boot.error ?: "未知错误").take(80))
            return last
        }
        val leafFp = MagpieRemoteTls.fingerprint(identity.leafCert)
        if (proxy?.isRunning == true && relayIp == ts.ipv4 && relayUpstream == webPort && relayLeafFp == leafFp) {
            last = runningStatus(ts.ipv4, webPort)
            return last
        }
        stopRelay()
        val r = try {
            val pwaIcons = linkedMapOf(
                MagpieRemotePwaAssets.ICON_180_PATH to app.assets.open("magpie-pwa-icon-180.png").use { it.readBytes() },
                MagpieRemotePwaAssets.ICON_192_PATH to app.assets.open("magpie-pwa-icon-192.png").use { it.readBytes() },
                MagpieRemotePwaAssets.ICON_512_PATH to app.assets.open("magpie-pwa-icon-512.png").use { it.readBytes() },
            )
            MagpieRemoteHttpsProxy(
                upstreamPort = webPort,
                sslContext = MagpieRemoteTls.sslContext(identity),
                resources = MagpieRemotePwaAssets.httpsResources(identity.caCert.encoded, MagpieRemoteTls.caPem(identity.caCert).toByteArray(Charsets.US_ASCII), pwaIcons),
                injectedHtmlTag = MagpieRemotePwaAssets.INJECT_TAG,
            )
        } catch (t: Throwable) {
            stopAndRelease()
            last = Status(true, false, ts.ipv4, webPort, null, "无法准备远程 HTTPS：" + (t.message ?: t.javaClass.simpleName).take(100))
            return last
        }
        return try {
            r.start(ts.ipv4, PORT)
            proxy = r; relayIp = ts.ipv4; relayUpstream = webPort; relayLeafFp = leafFp
            last = runningStatus(ts.ipv4, webPort)
            last
        } catch (t: Throwable) {
            runCatching { r.stop() }
            stopAndRelease()
            last = Status(true, false, ts.ipv4, webPort, null, "Tailscale " + ts.ipv4 + ":" + PORT + " 无法监听：" + (t.message ?: t.javaClass.simpleName).take(100))
            last
        }
    }

    private fun runningStatus(ip: String, webPort: Int): Status =
        Status(true, true, ip, webPort, "https://" + ip + ":" + PORT + "/?k=••••••", "运行中 · 仅监听 " + ip + ":" + PORT + "（HTTPS PWA）")

    /** 仅本机启动器 UI 显式复制时调用；返回值含 bearer key，禁止记录/传给DSH/Intent广播。 */
    fun remoteLink(ctx: Context): String? {
        val st = ensure(ctx)
        if (!st.enabled || !st.running) return null
        val ip = st.ip ?: return null
        val key = MagpieRemoteAuth.getOrCreate(ctx)
        return "https://" + ip + ":" + PORT + "/?k=" + key
    }

    /** 公开根证书引导地址：不含密钥，仅 Tailscale 可达；远程客户端首次信任根 CA 时使用。 */
    fun bootstrapUrl(): String? {
        val st = last
        val ip = st.ip ?: return null
        return if (st.enabled && st.running) RemotePwaBootstrapRuntime.url() else null
    }

    /** 重置凭据：先撤 relay，再使旧进程/旧链接失效并用新 key 重建自有 Magpie。 */
    @Synchronized
    fun rotateKey(ctx: Context): Status {
        val app = ctx.applicationContext
        stopAndRelease()
        MagpieRemoteAuth.reset(app)
        runCatching { MagpieWebLauncher.restartForNewKey(app) }
        return ensure(app)
    }

    internal fun resetForTest() {
        stopAndRelease(); appliedExternal = null; last = Status(); MagpieRemoteTlsStore.resetForTest(); RemotePwaBootstrapRuntime.resetForTest()
    }
}
