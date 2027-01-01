package com.dsh.launcher.core

/**
 * 共享的本机私有根证书引导入口：Magpie 与 DSH 的 Tailscale HTTPS PWA 复用同一根 CA 与 3092 引导页。
 * 每个运行时通过 owner 上报需求；最后一个使用者撤下后停止监听。只提供公开证书与通用安装步骤。
 */
object RemotePwaBootstrapRuntime {
    const val PORT = MagpieRemotePwaAssets.BOOTSTRAP_PORT

    data class Want(val ip: String, val caDer: ByteArray, val caPem: ByteArray, val fingerprint: String)
    data class Outcome(val running: Boolean, val url: String?, val error: String?)

    private val wants = LinkedHashMap<String, Want>()
    private var server: MagpieRemoteBootstrapServer? = null
    private var servedKey: String? = null

    fun wantFor(identity: MagpieRemoteTls.Identity): Want = Want(
        identity.ip, identity.caCert.encoded,
        MagpieRemoteTls.caPem(identity.caCert).toByteArray(Charsets.US_ASCII),
        MagpieRemoteTls.fingerprint(identity.caCert),
    )

    @Synchronized
    fun update(owner: String, want: Want?): Outcome {
        if (want == null) wants.remove(owner) else wants[owner] = want
        val desired = wants.values.firstOrNull()
        if (desired == null) {
            stopLocked()
            return Outcome(false, null, null)
        }
        val key = desired.ip + "|" + desired.fingerprint
        if (server?.isRunning == true && servedKey == key) return Outcome(true, urlLocked(), null)
        stopLocked()
        return try {
            val b = MagpieRemoteBootstrapServer(desired.ip, desired.caDer, desired.caPem, desired.fingerprint)
            b.start(PORT)
            server = b; servedKey = key
            Outcome(true, urlLocked(), null)
        } catch (t: Throwable) {
            stopLocked()
            Outcome(false, null, t.message ?: t.javaClass.simpleName)
        }
    }

    @Synchronized
    fun url(): String? = if (server?.isRunning == true) urlLocked() else null

    private fun urlLocked(): String? = servedKey?.substringBefore('|')?.let { "http://$it:$PORT/" }

    @Synchronized
    private fun stopLocked() {
        runCatching { server?.stop() }
        server = null; servedKey = null
    }

    @Synchronized
    internal fun resetForTest() {
        wants.clear(); stopLocked()
    }
}
