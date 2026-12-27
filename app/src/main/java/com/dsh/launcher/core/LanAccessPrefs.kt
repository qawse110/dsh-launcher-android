package com.dsh.launcher.core

import android.content.Context
import java.security.SecureRandom

/** 局域网访问偏好：只存开关与固定 hostname，不保存配对码、cookie、token 或密码。 */
object LanAccessPrefs {
    private const val FILE = "lan_access"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_HOSTNAME = "hostname"

    @Synchronized
    fun hostname(ctx: Context): String {
        val p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val existing = p.getString(KEY_HOSTNAME, null)
        if (existing != null && LanAccessPolicy.isValidHostname(existing)) return existing
        val generated = LanAccessPolicy.newHostname(secureRandom())
        p.edit().putString(KEY_HOSTNAME, generated).apply()
        return generated
    }

    fun enabled(ctx: Context): Boolean = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    fun setEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    /** 测试可复现；生产始终使用 SecureRandom。 */
    internal var secureRandomFactory: () -> SecureRandom = { SecureRandom() }
    private fun secureRandom() = secureRandomFactory()

    internal fun resetForTest(ctx: Context) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().clear().commit()
    }
}
