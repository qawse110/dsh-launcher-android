package com.dsh.launcher.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Bundle
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 独立、默认未启用的手机操控无障碍服务。与 KeepAlive 保活服务完全分离。 */
class ControlAccessibilityService : AccessibilityService() {
    @Volatile private var generation = 0
    private val nodes = HashMap<String, AccessibilityNodeInfo>()
    private var lastRootPackage: String? = null
    private val executor = Executors.newSingleThreadExecutor()
    override fun onServiceConnected() { super.onServiceConnected(); ControlAccessibility.service = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onUnbind(intent: Intent?): Boolean { close(); return super.onUnbind(intent) }
    override fun onDestroy() { close(); super.onDestroy() }
    private fun close() { if (ControlAccessibility.service === this) ControlAccessibility.service = null; synchronized(nodes) { nodes.clear(); generation++ } }

    private fun rootOrThrow(): AccessibilityNodeInfo {
        val root = rootInActiveWindow ?: throw ControlError("NO_ACTIVE_WINDOW", "当前没有可读取的活动窗口")
        if (root.packageName?.toString() == packageName) throw ControlError("SELF_PROTECTED", "禁止操控本启动器自身或确认界面")
        return root
    }
    private fun checkUnlocked() {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (km.isKeyguardLocked || !pm.isInteractive) throw ControlError("LOCKED", "设备已锁屏或熄屏；请先由用户解锁")
    }
    private fun screenInfo(): JSONObject {
        val dm = resources.displayMetrics
        @Suppress("DEPRECATION") val rotation = (getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.rotation
        return JSONObject().put("width", dm.widthPixels).put("height", dm.heightPixels).put("density", dm.density.toDouble()).put("rotation", rotation)
    }
    private fun isEditable(n: AccessibilityNodeInfo) = n.isEditable || (n.className?.toString()?.contains("EditText") == true)
    private fun sensitive(n: AccessibilityNodeInfo) = n.isPassword || ((n.inputType and 0xfff) in setOf(0x81, 0x91, 0xa1, 0xc1, 0xe1))
    private fun bounded(s: CharSequence?, max: Int = 500): String? = s?.toString()?.take(max)

    fun getState(maxElements: Int = 300, maxDepth: Int = 30): JSONObject {
        checkUnlocked(); val root = rootOrThrow()
        val pkg = root.packageName?.toString() ?: "unknown"; lastRootPackage = pkg
        val cap = maxElements.coerceIn(1, 800); val depthCap = maxDepth.coerceIn(1, 50)
        val context = JSONObject()
        val unique = LinkedHashMap<String, AccessibilityNodeInfo>()
        val counters = IntArray(1)
        fun walk(n: AccessibilityNodeInfo, depth: Int): JSONObject? {
            if (counters[0] >= cap) return null
            val id = synchronized(nodes) { "g" + generation + ":" + counters[0] }
            counters[0]++
            synchronized(nodes) { nodes[id] = n }
            val cls = bounded(n.className, 160) ?: ""; val editable = isEditable(n); val secret = sensitive(n)
            val rect = android.graphics.Rect(); n.getBoundsInScreen(rect)
            val o = JSONObject().put("id", id).put("class", cls)
            if (!secret) {
                bounded(n.text)?.takeIf { it.isNotEmpty() }?.let { o.put("text", it) }
                bounded(n.contentDescription)?.takeIf { it.isNotEmpty() }?.let { o.put("description", it) }
            }
            bounded(n.viewIdResourceName, 200)?.let { o.put("viewId", it) }
            o.put("bounds", JSONObject().put("left", rect.left).put("top", rect.top).put("right", rect.right).put("bottom", rect.bottom))
            o.put("clickable", n.isClickable).put("longClickable", n.isLongClickable).put("editable", editable).put("scrollable", n.isScrollable).put("enabled", n.isEnabled).put("checkable", n.isCheckable).put("checked", n.isChecked).put("selected", n.isSelected).put("focused", n.isFocused).put("password", secret)
            if (depth < depthCap) {
                val kids = JSONArray()
                for (i in 0 until n.childCount) {
                    if (counters[0] >= cap) break
                    val c = runCatching { n.getChild(i) }.getOrNull() ?: continue
                    walk(c, depth + 1)?.let { kids.put(it) }
                }
                if (kids.length() > 0) o.put("children", kids)
            }
            return o
        }
        val tree = walk(root, 0) ?: throw ControlError("NO_ACTIVE_WINDOW", "无法读取界面节点")
        return JSONObject().put("backend", "accessibility").put("package", pkg).put("screen", screenInfo()).put("truncated", counters[0] >= cap).put("tree", tree)
    }

    private fun node(id: String): AccessibilityNodeInfo {
        val (gen, idx) = parseNodeId(id)
        val n = synchronized(nodes) {
            if (gen != generation) throw ControlError("STALE_SNAPSHOT", "节点快照已过期，请重新 getState")
            nodes[id] ?: throw ControlError("STALE_SNAPSHOT", "节点不存在于当前快照")
        }
        if (n.packageName?.toString() == packageName) throw ControlError("SELF_PROTECTED", "禁止操控本启动器自身")
        return n
    }
    private fun center(id: String): IntArray {
        val n = node(id); val r = android.graphics.Rect(); n.getBoundsInScreen(r)
        if (r.isEmpty) throw ControlError("STALE_SNAPSHOT", "目标节点没有可见区域")
        return intArrayOf(r.centerX(), r.centerY())
    }
    private fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
        checkUnlocked(); val path = Path(); path.moveTo(x1, y1); if (x1 != x2 || y1 != y2) path.lineTo(x2, y2)
        val stroke = GestureDescription.StrokeDescription(path, 0, ms.coerceIn(1, 60_000)); val gd = GestureDescription.Builder().addStroke(stroke).build()
        val latch = CountDownLatch(1); val ok = BooleanArray(1)
        val posted = dispatchGesture(gd, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { ok[0] = true; latch.countDown() }
            override fun onCancelled(gestureDescription: GestureDescription?) { ok[0] = false; latch.countDown() }
        }, null)
        if (!posted || !latch.await(8, TimeUnit.SECONDS) || !ok[0]) throw ControlError("GESTURE_FAILED", "系统未接受或取消了手势")
        return true
    }
    fun click(nid: String?, x: Int?, y: Int?): JSONObject {
        checkUnlocked(); rootOrThrow()
        if (nid != null) {
            val n = node(nid)
            if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return JSONObject().put("dispatched", true).put("via", "node-action")
            val c = center(nid); gesture(c[0].toFloat(), c[1].toFloat(), c[0].toFloat(), c[1].toFloat(), 60)
            return JSONObject().put("dispatched", true).put("via", "gesture")
        }
        val px = x ?: throw ControlError("INVALID_ARGUMENT", "click 需要节点 id 或 x/y"); val py = y ?: throw ControlError("INVALID_ARGUMENT", "click 需要节点 id 或 x/y")
        gesture(px.toFloat(), py.toFloat(), px.toFloat(), py.toFloat(), 60)
        return JSONObject().put("dispatched", true).put("via", "gesture")
    }
    fun longClick(nid: String?, x: Int?, y: Int?, ms: Long): JSONObject {
        checkUnlocked(); rootOrThrow()
        if (nid != null) {
            val n = node(nid); val c = center(nid)
            if (ms <= 1200 && n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return JSONObject().put("dispatched", true).put("via", "node-action")
            gesture(c[0].toFloat(), c[1].toFloat(), c[0].toFloat(), c[1].toFloat(), ms.coerceIn(500, 60_000))
            return JSONObject().put("dispatched", true).put("via", "gesture")
        }
        val px = x ?: throw ControlError("INVALID_ARGUMENT", "longClick 需要节点 id 或 x/y"); val py = y ?: throw ControlError("INVALID_ARGUMENT", "longClick 需要节点 id 或 x/y")
        gesture(px.toFloat(), py.toFloat(), px.toFloat(), py.toFloat(), ms.coerceIn(500, 60_000)); return JSONObject().put("dispatched", true).put("via", "gesture")
    }
    fun stroke(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long): JSONObject {
        checkUnlocked(); rootOrThrow(); gesture(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), ms); return JSONObject().put("dispatched", true).put("via", "gesture")
    }
    fun setText(nid: String?, text: String): JSONObject {
        checkUnlocked()
        val n = if (nid != null) node(nid) else findFocusedEditable(rootOrThrow()) ?: throw ControlError("NO_EDITABLE_TARGET", "没有聚焦的可编辑节点；请先点击输入框或在 typeText 指定节点 id")
        if (sensitive(n) || n.isPassword) throw ControlError("PASSWORD_BLOCKED", "禁止读取或输入密码/凭据字段，请由用户本人输入")
        if (!isEditable(n)) throw ControlError("INVALID_ARGUMENT", "目标节点不是可编辑输入框")
        n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) throw ControlError("TEXT_INPUT_FAILED", "节点拒绝设置文本")
        return JSONObject().put("dispatched", true).put("via", "accessibility-set-text")
    }
    private fun findFocusedEditable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (n.isFocused && isEditable(n)) return n
        for (i in 0 until n.childCount) runCatching { n.getChild(i) }.getOrNull()?.let { findFocusedEditable(it)?.let { f -> return f } }
        return null
    }
    fun global(name: String): JSONObject {
        val action = when (name.trim().lowercase()) {
            "back" -> GLOBAL_ACTION_BACK; "home" -> GLOBAL_ACTION_HOME; "recents", "recent" -> GLOBAL_ACTION_RECENTS
            "notifications", "notification" -> GLOBAL_ACTION_NOTIFICATIONS
            else -> throw ControlError("UNSUPPORTED_ON_ANDROID", "无障碍后端仅支持全局返回/主页/最近任务/通知栏")
        }
        if (!performGlobalAction(action)) throw ControlError("ACTION_FAILED", "系统未接受全局手势")
        return JSONObject().put("dispatched", true).put("via", "global-action").put("action", name)
    }
    fun screenshot(): ByteArray {
        checkUnlocked(); val pkg = rootInActiveWindow?.packageName?.toString()
        if (pkg == packageName) throw ControlError("SELF_PROTECTED", "禁止截取本启动器确认界面")
        if (android.os.Build.VERSION.SDK_INT < 30) throw ControlError("BACKEND_UNAVAILABLE", "无障碍截图需要 Android 11+")
        val latch = CountDownLatch(1); var bmp: Bitmap? = null; var failure: String? = null
        takeScreenshot(android.view.Display.DEFAULT_DISPLAY, executor, object : TakeScreenshotCallback {
            override fun onSuccess(screenshot: ScreenshotResult) {
                try {
                    val hb = screenshot.hardwareBuffer
                    val raw = Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                    bmp = raw?.copy(Bitmap.Config.ARGB_8888, false)
                    hb.close()
                } catch (t: Throwable) { failure = t.message ?: "无法转换截图" } finally { latch.countDown() }
            }
            override fun onFailure(errorCode: Int) { failure = "系统拒绝截图（代码 " + errorCode + "）；可能为安全窗口 FLAG_SECURE"; latch.countDown() }
        })
        if (!latch.await(10, TimeUnit.SECONDS)) throw ControlError("SCREENSHOT_FAILED", "无障碍截图超时")
        val image = bmp ?: throw ControlError("SECURE_WINDOW", failure ?: "无法截取当前窗口（可能受 FLAG_SECURE 保护）")
        return ByteArrayOutputStream().use { out -> image.compress(Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() }
    }
    fun foregroundPackage(): String? = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
    fun launchApp(pkg: String) {
        val i = packageManager.getLaunchIntentForPackage(pkg) ?: throw ControlError("APP_NOT_FOUND", "找不到可启动的应用：" + pkg)
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(i)
    }
    fun isEditableFocused(): Boolean = runCatching { val r = rootInActiveWindow ?: return false; findFocusedEditable(r) != null }.getOrDefault(false)
    fun hasEditable(): Boolean {
        val r = runCatching { rootInActiveWindow }.getOrNull() ?: return false
        fun walk(n: AccessibilityNodeInfo): Boolean { if (isEditable(n)) return true; for (i in 0 until n.childCount) if (runCatching { n.getChild(i) }.getOrNull()?.let { walk(it) } == true) return true; return false }
        return runCatching { walk(r) }.getOrDefault(false)
    }
    companion object {
        internal fun parseNodeId(id: String): Pair<Int, String> {
            val p = id.split(":", limit = 2); val g = p.getOrNull(0)?.removePrefix("g")?.toIntOrNull() ?: -1
            if (g < 0 || p.size != 2) throw ControlError("STALE_SNAPSHOT", "节点 id 无效，请重新 getState")
            return g to id
        }
    }
}

object ControlAccessibility {
    @Volatile var service: ControlAccessibilityService? = null
    fun available(): Boolean = service != null
}
