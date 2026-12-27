package com.dsh.launcher.core

import android.content.Context
import java.io.File

/** frp 草稿/已应用设置的私有持久化；只保存开关、地址、token 与入口参数，不保存 DSH 凭据。 */
object FrpPrefs {
    private const val FILE = "frp_settings"
    private const val K_ENABLED = "enabled"
    private const val K_SERVER = "serverAddr"
    private const val K_PORT = "serverPort"
    private const val K_TOKEN = "token"
    private const val K_TLS = "tlsEnabled"
    private const val K_TCP = "tcpEnabled"
    private const val K_REMOTE = "remotePort"
    private const val K_HOST = "publicHost"
    private const val K_HTTPS = "httpsEnabled"
    private const val K_DOMAIN = "domain"

    fun rootDir(ctx: Context): File = File(ctx.filesDir, "frp")
    fun binDir(ctx: Context): File = File(rootDir(ctx), "bin")
    fun configFile(ctx: Context): File = File(rootDir(ctx), "frpc.toml")
    fun logFile(ctx: Context): File = File(rootDir(ctx), "frpc.log")

    fun load(ctx: Context): FrpConfig.Settings {
        val p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return FrpConfig.Settings(
            enabled = p.getBoolean(K_ENABLED, false),
            serverAddr = p.getString(K_SERVER, "") ?: "",
            serverPort = p.getInt(K_PORT, 7000),
            token = p.getString(K_TOKEN, "") ?: "",
            tlsEnabled = p.getBoolean(K_TLS, true),
            tcpEnabled = p.getBoolean(K_TCP, false),
            remotePort = p.getInt(K_REMOTE, 0),
            publicHost = p.getString(K_HOST, "") ?: "",
            httpsEnabled = p.getBoolean(K_HTTPS, false),
            domain = p.getString(K_DOMAIN, "") ?: "",
        )
    }

    @Synchronized
    fun save(ctx: Context, s: FrpConfig.Settings) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(K_ENABLED, s.enabled)
            .putString(K_SERVER, s.serverAddr.trim())
            .putInt(K_PORT, s.serverPort)
            .putString(K_TOKEN, s.token)
            .putBoolean(K_TLS, s.tlsEnabled)
            .putBoolean(K_TCP, s.tcpEnabled)
            .putInt(K_REMOTE, s.remotePort)
            .putString(K_HOST, s.publicHost.trim())
            .putBoolean(K_HTTPS, s.httpsEnabled)
            .putString(K_DOMAIN, s.domain.trim())
            .commit()
    }

    /** 清除配置、token 与证书；保留已下载的 frpc 程序。 */
    @Synchronized
    fun clearSettings(ctx: Context) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().clear().commit()
        runCatching { configFile(ctx).delete() }
        runCatching { FrpCertStore.clear(ctx) }
    }

    internal fun resetForTest(ctx: Context) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().clear().commit()
    }
}
