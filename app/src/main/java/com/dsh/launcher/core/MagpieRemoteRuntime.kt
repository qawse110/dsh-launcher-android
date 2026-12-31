package com.dsh.launcher.core

import android.content.Context

/** 仅 Tailscale 的 Magpie 配置网页远程入口。默认关闭；不监听 Wi-Fi、蜂窝、通配地址或 FRP。 */
object MagpieRemoteRuntime {
    const val PORT = 3091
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
    private var relay: LanTcpRelay? = null
    private var relayIp: String? = null
    private var relayUpstream: Int? = null
    private var appliedExternal: String? = null

    fun enabled(ctx: Context): Boolean = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)
    fun snapshot(): Status = last

    private fun stopRelay() {
        runCatching { relay?.stop() }
        relay = null; relayIp = null; relayUpstream = null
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
            stopRelay(); restoreLocal(app)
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
            stopRelay(); restoreLocal(app)
            last = Status(false, false, null, null, null, "未开启"); return last
        }
        val bin = MagpieInstaller.installedBinary(app)
        if (bin == null) {
            stopRelay(); restoreLocal(app)
            last = Status(true, false, null, null, null, "Magpie 尚未安装"); return last
        }
        val ts = LanAccessPolicy.selectTailscale(LanAccessRuntime.readCandidates())
        if (ts == null) {
            stopRelay(); restoreLocal(app)
            last = Status(true, false, null, null, null, "等待在线 Tailscale（tailscale0 / 100.64.0.0/10）"); return last
        }
        val external = "http://" + ts.ipv4 + ":" + PORT
        if (external != appliedExternal) {
            stopRelay(); appliedExternal = external
        }
        val gateway = MagpieWebLauncher.configureExternal(app, external)
        if (!gateway.running) {
            stopRelay()
            last = Status(true, false, ts.ipv4, null, null, "Magpie 服务未就绪：" + gateway.detail.take(120)); return last
        }
        val webPort = MagpieWebLauncher.activeWebPort()
        if (webPort == null) {
            stopRelay()
            last = Status(true, false, ts.ipv4, null, null, "Magpie 配置页未在回环就绪"); return last
        }
        if (relay?.isRunning == true && relayIp == ts.ipv4 && relayUpstream == webPort) {
            last = Status(true, true, ts.ipv4, webPort, "http://" + ts.ipv4 + ":" + PORT + "/?k=••••••", "运行中 · 仅监听 " + ts.ipv4 + ":" + PORT)
            return last
        }
        stopRelay()
        val r = LanTcpRelay(upstreamPort = webPort)
        return try {
            r.start(ts.ipv4, PORT)
            relay = r; relayIp = ts.ipv4; relayUpstream = webPort
            last = Status(true, true, ts.ipv4, webPort, "http://" + ts.ipv4 + ":" + PORT + "/?k=••••••", "运行中 · 仅监听 " + ts.ipv4 + ":" + PORT)
            last
        } catch (t: Throwable) {
            runCatching { r.stop() }
            last = Status(true, false, ts.ipv4, webPort, null, "Tailscale " + ts.ipv4 + ":" + PORT + " 无法监听：" + (t.message ?: t.javaClass.simpleName).take(100))
            last
        }
    }

    /** 仅本机启动器 UI 显式复制时调用；返回值含 bearer key，禁止记录/传给DSH/Intent广播。 */
    fun remoteLink(ctx: Context): String? {
        val st = ensure(ctx)
        if (!st.enabled || !st.running) return null
        val ip = st.ip ?: return null
        val key = MagpieRemoteAuth.getOrCreate(ctx)
        return "http://" + ip + ":" + PORT + "/?k=" + key
    }

    /** 重置凭据：先撤 relay，再使旧进程/旧链接失效并用新 key 重建自有 Magpie。 */
    @Synchronized
    fun rotateKey(ctx: Context): Status {
        val app = ctx.applicationContext
        stopRelay()
        MagpieRemoteAuth.reset(app)
        runCatching { MagpieWebLauncher.restartForNewKey(app) }
        return ensure(app)
    }

    internal fun resetForTest() {
        stopRelay(); appliedExternal = null; last = Status()
    }
}
