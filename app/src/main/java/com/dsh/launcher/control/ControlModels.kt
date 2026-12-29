package com.dsh.launcher.control

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 手机操控的运行期偏好：默认关闭，不自动在重启/后台恢复；只在用户点击后启动。 */
object ControlPrefs {
    private const val NAME = "device_control"
    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = sp(ctx).getBoolean("enabled", false)
    fun setEnabled(ctx: Context, v: Boolean) { sp(ctx).edit().putBoolean("enabled", v).apply() }
    fun allowRoot(ctx: Context) = sp(ctx).getBoolean("allow_root", false)
    fun setAllowRoot(ctx: Context, v: Boolean) { sp(ctx).edit().putBoolean("allow_root", v).apply() }
    fun allowShizuku(ctx: Context) = sp(ctx).getBoolean("allow_shizuku", false)
    fun setAllowShizuku(ctx: Context, v: Boolean) { sp(ctx).edit().putBoolean("allow_shizuku", v).apply() }
    /** 仅用户明确点击应用内撤销时置位；防止 onResume/后台探测把系统仍授予的权限自动重新启用。 */
    fun shizukuRevoked(ctx: Context) = sp(ctx).getBoolean("shizuku_revoked", false)
    fun enableShizuku(ctx: Context) { sp(ctx).edit().putBoolean("allow_shizuku", true).putBoolean("shizuku_revoked", false).apply() }
    fun revokeShizuku(ctx: Context) { sp(ctx).edit().putBoolean("allow_shizuku", false).putBoolean("shizuku_revoked", true).apply() }
}

class ControlError(val code: String, override val message: String) : Exception(message) {
    fun json(): org.json.JSONObject = org.json.JSONObject().put("code", code).put("message", message)
}

data class ExecResult(val exit: Int, val stdout: ByteArray, val stderr: String) {
    val text: String get() = stdout.toString(Charsets.UTF_8)
}

object ControlCommands {
    private val PKG = Regex("^[A-Za-z][A-Za-z0-9_.]+$")
    fun packageName(raw: String): String = raw.trim().also {
        if (!PKG.matches(it)) throw ControlError("INVALID_ARGUMENT", "应用包名不合法")
    }
    fun coord(raw: Double, max: Int): Int {
        if (!raw.isFinite() || raw < 0 || raw > max) throw ControlError("INVALID_ARGUMENT", "坐标超出屏幕范围")
        return raw.toInt()
    }
    fun duration(raw: Long?): Long = (raw ?: 300L).coerceIn(1L, 60_000L)
    fun tap(x: Int, y: Int) = "input tap " + x.coerceAtLeast(0) + " " + y.coerceAtLeast(0)
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long) = "input swipe " + x1.coerceAtLeast(0) + " " + y1.coerceAtLeast(0) + " " + x2.coerceAtLeast(0) + " " + y2.coerceAtLeast(0) + " " + duration(ms)
    fun longPress(x: Int, y: Int, ms: Long = 800L) = swipe(x, y, x, y, ms)
    fun key(keycode: String): String {
        if (!Regex("^[A-Z0-9_]+$").matches(keycode)) throw ControlError("INVALID_ARGUMENT", "按键名称不合法")
        return "input keyevent " + keycode
    }
    fun launch(pkg: String): String = "monkey -p " + packageName(pkg) + " -c android.intent.category.LAUNCHER 1"
    fun forceStop(pkg: String): String = "am force-stop " + packageName(pkg)
    /** Android input text 只可靠支持 ASCII 可见字符；单引号转义后作为单个 argv 传给 sh -c。 */
    fun textAscii(text: String): String {
        if (text.isEmpty()) return "input keyevent 0"
        if (text.any { it.code < 0x20 || it.code > 0x7e }) throw ControlError("UNSUPPORTED_ON_ANDROID", "未启用无障碍时 input text 仅支持 ASCII；Unicode 输入请启用无障碍服务")
        return "input text '" + text.replace("'", "'\\''") + "'"
    }
    fun globalKeyName(name: String): String {
        val k = name.trim().lowercase()
        return when (k) {
            "back" -> "KEYCODE_BACK"; "home" -> "KEYCODE_HOME"; "recents", "recent" -> "KEYCODE_APP_SWITCH"
            "notifications", "notification" -> "KEYCODE_STATUSBAR_EXPAND"
            "enter" -> "KEYCODE_ENTER"; "delete", "backspace" -> "KEYCODE_DEL"; "tab" -> "KEYCODE_TAB"
            "escape" -> "KEYCODE_ESCAPE"; "up" -> "KEYCODE_DPAD_UP"; "down" -> "KEYCODE_DPAD_DOWN"
            "left" -> "KEYCODE_DPAD_LEFT"; "right" -> "KEYCODE_DPAD_RIGHT"; "volume_up" -> "KEYCODE_VOLUME_UP"
            "volume_down" -> "KEYCODE_VOLUME_DOWN"; "power" -> "KEYCODE_POWER"; "search" -> "KEYCODE_SEARCH"
            else -> if (Regex("^[A-Z0-9_]+$").matches(name.trim().uppercase())) name.trim().uppercase() else throw ControlError("INVALID_ARGUMENT", "未知按键：" + name)
        }
    }
}

/** 原生待批准请求：只存在内存；关闭/超时/拒绝都失败关闭，shell 没有 remember。 */
object ControlApprovals {
    enum class Kind { APP, SHELL }
    private data class Pending(val kind: Kind, val title: String, val detail: String, val latch: CountDownLatch, val launch: Runnable)
    private val pending = java.util.concurrent.ConcurrentHashMap<String, Pending>()
    private val handler = Handler(Looper.getMainLooper())
    @Volatile var listener: ((String) -> Unit)? = null

    fun request(ctx: Context, kind: Kind, title: String, detail: String, timeoutSec: Long = 60): Boolean {
        val id = UUID.randomUUID().toString()
        val latch = CountDownLatch(1)
        val launch = Runnable {
            val i = Intent(ctx, ControlApprovalActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("approval_id", id).putExtra("approval_kind", kind.name).putExtra("approval_title", title).putExtra("approval_detail", detail)
            runCatching { ctx.startActivity(i) }
        }
        pending[id] = Pending(kind, title, detail, latch, launch)
        handler.post(launch)
        listener?.invoke("approval")
        return try {
            val answered = latch.await(timeoutSec.coerceIn(1, 120), TimeUnit.SECONDS)
            answered && decisions.remove(id) == true
        } finally {
            pending.remove(id)
            decisions.remove(id)
            listener?.invoke("resolved")
        }
    }
    fun current(id: String): PendingView? = pending[id]?.let { PendingView(it.kind.name, it.title, it.detail) }
    data class PendingView(val kind: String, val title: String, val detail: String)
    fun resolve(id: String, allow: Boolean): Boolean {
        val p = pending[id] ?: return false
        decisions[id] = allow
        p.latch.countDown()
        return true
    }
    private val decisions = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    fun decision(id: String): Boolean? = decisions.remove(id)
    fun count(): Int = pending.size
    fun denyAll() {
        for ((id, p) in pending) { decisions[id] = false; p.latch.countDown() }
    }
    fun retry(id: String) { pending[id]?.launch?.let { handler.post(it) } }
    fun cancelAll() {
        for ((id, p) in pending.toMap()) { decisions[id] = false; p.latch.countDown() }
        pending.clear()
    }
}
