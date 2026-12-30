package com.dsh.launcher.control

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.util.Base64
import rikka.shizuku.Shizuku
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 仅由用户在设置页显式开启；不带 boot 恢复。提供本机回环的受限 JSON 行协议。 */
class DeviceControlService : Service() {
    private var server: ServerSocket? = null
    private var pool: ExecutorService? = null
    private var token: String = ""
    @Volatile private var listening = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopControl(this); return START_NOT_STICKY }
        startForeground(NOTIF_ID, notification())
        if (!listening) startBridge()
        return START_NOT_STICKY
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() { shutdown(); if (service === this) service = null; super.onDestroy() }

    private fun startBridge() {
        val sock = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val bytes = ByteArray(32); SecureRandom().nextBytes(bytes); token = Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)
        server = sock; listening = true; running = true
        pool = Executors.newCachedThreadPool()
        val f = bridgeFile(this)
        runCatching { f.parentFile?.mkdirs(); val tmp = File(f.parentFile, f.name + ".tmp"); tmp.writeText(JSONObject().put("version", 1).put("port", sock.localPort).put("token", token).toString()); tmp.setReadable(false, false); tmp.setReadable(true, true); tmp.setWritable(false, false); tmp.setWritable(true, true); f.delete(); tmp.renameTo(f) }
        pool!!.execute { while (listening) { val c = runCatching { sock.accept() }.getOrNull() ?: break; pool?.execute { handle(c) } } }
        ControlApprovals.listener = { ControlEvents.publish() }
    }
    private fun shutdown() {
        if (!listening && !running) return
        listening = false; running = false; token = ""; sessions.clear(); grants.clear(); ControlApprovals.cancelAll()
        runCatching { server?.close() }; server = null; runCatching { pool?.shutdownNow() }; pool = null
        runCatching { bridgeFile(this).delete() }
        runCatching { File(filesDir, "control-shots").deleteRecursively() }
        ControlPrefs.setEnabled(this, false); ControlEvents.publish()
    }
    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "手机操控", NotificationManager.IMPORTANCE_HIGH))
        val stop = PendingIntent.getBroadcast(this, 2, Intent(this, ControlStopReceiver::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 3, Intent(this, com.dsh.launcher.ui.ControlSettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle("AI 手机操控已开启").setContentText("模型可请求读取屏幕并操作手机；点按查看或立即停止").setOngoing(true).setContentIntent(open).addAction(Notification.Action.Builder(null, "停止操控", stop).build()).build()
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 120_000
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8)); val writer = OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8)
            fun send(o: JSONObject) { writer.write(o.toString()); writer.write("\n"); writer.flush() }
            var sessionKey: String? = null
            try {
                val first = JSONObject(reader.readLine() ?: return)
                if (!constantEq(first.optString("token"), token)) { send(JSONObject().put("ok", false).put("error", ControlError("AUTH_FAILED", "认证失败").json())); return }
                val session = UUID.randomUUID().toString().replace("-", "") + "_" + System.nanoTime()
                sessionKey = session; sessions.add(session); send(JSONObject().put("ok", true).put("result", JSONObject().put("protocol", 1).put("sessionToken", session)))
                while (listening) {
                    val line = reader.readLine() ?: break
                    if (line.length > 100_000) { send(JSONObject().put("ok", false).put("error", ControlError("INVALID_ARGUMENT", "请求过大").json())); continue }
                    val req = runCatching { JSONObject(line) }.getOrNull() ?: continue
                    val id = req.opt("id")
                    val resp = JSONObject().put("id", id)
                    try {
                        val st = req.optString("sessionToken"); if (!sessions.contains(st)) throw ControlError("SESSION_EXPIRED", "控制会话已失效，请重新开始")
                        val args = req.optJSONObject("args") ?: JSONObject(); val method = req.optString("method")
                        resp.put("ok", true); resp.put("result", dispatch(st, method, args))
                    } catch (e: ControlError) { resp.put("ok", false).put("error", e.json()) }
                    catch (t: Throwable) { resp.put("ok", false).put("error", ControlError("INTERNAL", (t.message ?: t.javaClass.simpleName).take(240)).json()) }
                    send(resp)
                }
            } catch (_: Throwable) {} finally { sessionKey?.let { sessions.remove(it); grants.remove(it) } }
        }
    }

    private fun dispatch(session: String, method: String, a: JSONObject): Any? {
        return when (method) {
            "getCapabilities" -> capabilities()
            "listApps" -> listApps()
            "getApp" -> { val app = findApp(a.optString("selector")); authorizeApp(session, app); app }
            "getState" -> {
                val a11y = ControlAccessibility.service
                if (a11y == null) {
                    val pkg = privilegedForeground() ?: throw ControlError("NO_ACTIVE_WINDOW", "当前没有可读取的活动窗口")
                    val app = appInfo(pkg); authorizeApp(session, app)
                    JSONObject().put("backend", "privileged").put("package", pkg).put("screen", screenInfo(a11y)).put("truncated", false).put("tree", JSONObject.NULL)
                } else { val pkg = a11y.foregroundPackage() ?: throw ControlError("NO_ACTIVE_WINDOW", "当前没有可读取的活动窗口"); authorizePkg(session, pkg); a11y.getState(a.optInt("maxElements", 300), a.optInt("maxDepth", 30)) }
            }
            "screenshot" -> {
                val a11y = ControlAccessibility.service
                val pkg = a11y?.foregroundPackage() ?: privilegedForeground() ?: throw ControlError("NO_ACTIVE_WINDOW", "当前没有活动窗口")
                authorizePkg(session, pkg)
                val bytes = if (a11y != null) a11y.screenshot() else { val backend = privilegedBackend() ?: throw ControlError("BACKEND_UNAVAILABLE", "没有可用的截图后端"); runPrivileged(backend, "screencap -p", 15_000).stdout }
                if (bytes.size < 8 || bytes.size > 20_000_000) throw ControlError("SECURE_WINDOW", "截图失败或为安全窗口")
                JSONObject().put("backend", if (a11y != null) "accessibility" else privilegedBackend()).put("mime", "image/png").put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
            }
            "click", "longClick", "swipe", "typeText", "pressKey" -> uiAction(session, method, a)
            "launchApp" -> { val app = findApp(a.optString("packageName")); authorizeApp(session, app); val a11y = ControlAccessibility.service; if (a11y != null) a11y.launchApp(app.getString("packageName")) else { val b = privilegedBackend() ?: throw ControlError("BACKEND_UNAVAILABLE", "没有可用的应用启动后端"); privChecked(b, ControlCommands.launch(app.getString("packageName"))) }; JSONObject().put("dispatched", true).put("packageName", app.getString("packageName")) }
            "forceStop" -> { val pkg = ControlCommands.packageName(a.optString("packageName")); authorizePkg(session, pkg); val b = privilegedBackend() ?: throw ControlError("BACKEND_UNAVAILABLE", "强制停止需要已授权的 Root 或 Shizuku"); privChecked(b, ControlCommands.forceStop(pkg)); JSONObject().put("dispatched", true) }
            "shell" -> shell(a.optString("command"), a.optString("backend", "auto"))
            else -> throw ControlError("UNKNOWN_METHOD", "未知方法：" + method)
        }
    }
    private fun capabilities(): JSONObject {
        val a = ControlAccessibility.service; val root = rootAllowed(this); val shizuku = shizukuReady(this)
        val screen = screenInfo(a)
        val km = getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager; val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val backends = JSONArray(); if (a != null) backends.put("accessibility"); if (root) backends.put("root"); if (shizuku) backends.put("shizuku")
        return JSONObject().put("enabled", running).put("backends", backends).put("adb", false).put("locked", km.isKeyguardLocked || !pm.isInteractive).put("screen", screen).put("accessibilityTree", a != null).put("screenshot", a != null || root || shizuku).put("uiActions", a != null || root || shizuku).put("unicodeText", a != null).put("shell", root || shizuku)
    }
    private fun listApps(): JSONArray {
        val pm = packageManager; val list = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val seen = HashSet<String>(); val arr = JSONArray(); val active = ControlAccessibility.service?.foregroundPackage()
        for (r in list) { val p = r.activityInfo.packageName; if (!seen.add(p)) continue; arr.put(JSONObject().put("packageName", p).put("label", runCatching { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() }.getOrDefault(p)).put("active", p == active)) }
        return arr
    }
    private fun appInfo(pkg: String): JSONObject {
        val pm = packageManager; val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: throw ControlError("APP_NOT_FOUND", "找不到应用：" + pkg)
        return JSONObject().put("packageName", pkg).put("label", runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(pkg))
    }
    private fun findApp(selector: String): JSONObject {
        val q = selector.trim(); if (q.isEmpty()) throw ControlError("INVALID_ARGUMENT", "需要应用包名或名称")
        runCatching { appInfo(q) }.getOrNull()?.let { return it }
        val pm = packageManager; val matches = ArrayList<Pair<String, String>>()
        for (r in pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            val p = r.activityInfo.packageName; val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() }.getOrDefault(p)
            if (label.equals(q, ignoreCase = true) || label.contains(q, ignoreCase = true)) if (matches.none { it.first == p }) matches.add(p to label)
        }
        if (matches.isEmpty()) throw ControlError("APP_NOT_FOUND", "找不到应用：" + q)
        if (matches.size > 1) throw ControlError("AMBIGUOUS_APP", "名称匹配多个应用，请使用包名：" + matches.joinToString("、") { it.second + "(" + it.first + ")" })
        return JSONObject().put("packageName", matches[0].first).put("label", matches[0].second)
    }
    private fun authorizePkg(session: String, pkg: String) { if (pkg == packageName) throw ControlError("SELF_PROTECTED", "禁止操控本启动器自身或确认界面"); if (pkg.startsWith("com.android.permissioncontroller") || pkg.startsWith("com.google.android.permissioncontroller")) throw ControlError("SENSITIVE_UI_BLOCKED", "禁止自动处理系统权限授权界面"); authorizeApp(session, appInfo(pkg)) }
    private fun authorizeApp(session: String, app: JSONObject) {
        val pkg = app.getString("packageName"); if (pkg == packageName) throw ControlError("SELF_PROTECTED", "禁止操控本启动器自身")
        if (grants[session]?.contains(pkg) == true) return
        val detail = "应用：" + app.optString("label") + "\n包名：" + pkg + "\n将可读取当前界面、截图并模拟点击/输入。"
        if (!ControlApprovals.request(this, ControlApprovals.Kind.APP, app.optString("label") + "（" + pkg + "）", detail)) throw ControlError("APP_DENIED", "用户拒绝或未确认对该应用的访问")
        grants.computeIfAbsent(session) { ConcurrentHashMap.newKeySet() }.add(pkg)
    }
    private fun uiAction(session: String, method: String, a: JSONObject): JSONObject {
        val a11y = ControlAccessibility.service
        val pkg = a11y?.foregroundPackage() ?: privilegedForeground() ?: throw ControlError("NO_ACTIVE_WINDOW", "没有活动窗口")
        authorizePkg(session, pkg)
        if (a11y != null) {
            val result: JSONObject = when (method) {
            "click" -> a11y.click(a.optString("id").ifEmpty { null }, a.optString("x","").toIntOrNull() ?: if (a.has("x")) a.optDouble("x").toInt() else null, a.optString("y","").toIntOrNull() ?: if (a.has("y")) a.optDouble("y").toInt() else null)
            "longClick" -> a11y.longClick(a.optString("id").ifEmpty { null }, if (a.has("x")) a.optDouble("x").toInt() else null, if (a.has("y")) a.optDouble("y").toInt() else null, a.optLong("durationMs", 800))
            "swipe" -> a11y.stroke(a.optDouble("x1").toInt(), a.optDouble("y1").toInt(), a.optDouble("x2").toInt(), a.optDouble("y2").toInt(), a.optLong("durationMs", 300))
            "typeText" -> a11y.setText(a.optString("id").ifEmpty { null }, a.optString("text"))
            "pressKey" -> { val n = a.optString("key"); val global = setOf("back","home","recents","recent","notifications","notification"); if (n.lowercase() in global) a11y.global(n) else { val b = privilegedBackend() ?: throw ControlError("BACKEND_UNAVAILABLE", "该按键需要已授权的 Root 或 Shizuku"); privChecked(b, ControlCommands.key(ControlCommands.globalKeyName(n))); JSONObject().put("dispatched", true).put("backend", b).put("via", "privileged-key") } }
            else -> throw ControlError("UNKNOWN_METHOD", method)
            }
            if (!result.has("backend")) result.put("backend", "accessibility")
            return result
        }
        val b = privilegedBackend() ?: throw ControlError("BACKEND_UNAVAILABLE", "无障碍服务未启用，且没有已授权的 Root/Shizuku")
        val cmd = when (method) {
            "click" -> { val x = if (a.has("x")) a.optDouble("x").toInt() else throw ControlError("UNSUPPORTED_ON_ANDROID", "无无障碍时 click 仅支持坐标"); val y = if (a.has("y")) a.optDouble("y").toInt() else throw ControlError("INVALID_ARGUMENT", "需要 y"); ControlCommands.tap(x, y) }
            "longClick" -> { val x = if (a.has("x")) a.optDouble("x").toInt() else throw ControlError("UNSUPPORTED_ON_ANDROID", "无无障碍时 longClick 仅支持坐标"); val y = if (a.has("y")) a.optDouble("y").toInt() else throw ControlError("INVALID_ARGUMENT", "需要 y"); ControlCommands.longPress(x, y, a.optLong("durationMs", 800)) }
            "swipe" -> ControlCommands.swipe(a.optDouble("x1").toInt(), a.optDouble("y1").toInt(), a.optDouble("x2").toInt(), a.optDouble("y2").toInt(), a.optLong("durationMs", 300))
            "typeText" -> ControlCommands.textAscii(a.optString("text"))
            "pressKey" -> ControlCommands.key(ControlCommands.globalKeyName(a.optString("key")))
            else -> throw ControlError("UNKNOWN_METHOD", method)
        }
        privChecked(b, cmd); return JSONObject().put("dispatched", true).put("backend", b).put("via", "privileged-input")
    }
    private fun shell(command: String, requested: String): JSONObject {
        if (command.isBlank()) throw ControlError("INVALID_ARGUMENT", "命令不能为空")
        if (command.length > 8192) throw ControlError("INVALID_ARGUMENT", "命令过长")
        val b = when (requested) { "root" -> if (rootAllowed(this)) "root" else null; "shizuku" -> if (shizukuReady(this)) "shizuku" else null; else -> privilegedBackend() } ?: throw ControlError("BACKEND_UNAVAILABLE", "没有已授权的高权限后端")
        if (!ControlApprovals.request(this, ControlApprovals.Kind.SHELL, "手机命令执行请求", b + "\n" + command, 90)) throw ControlError("SHELL_DENIED", "用户拒绝或超时，命令未执行")
        val r = runPrivileged(b, command, 30_000)
        fun clip(bytes: ByteArray) = bytes.toString(Charsets.UTF_8).take(200_000)
        return JSONObject().put("backend", b).put("exitCode", r.exit).put("stdout", clip(r.stdout)).put("stderr", r.stderr.take(30_000))
    }
    private fun privChecked(b: String, cmd: String) { val r = runPrivileged(b, cmd, 15_000); if (r.exit != 0) throw ControlError("ACTION_FAILED", "后端命令失败（exit=" + r.exit + "）：" + r.stderr.take(180)) }
    private fun privilegedForeground(): String? {
        val b = privilegedBackend() ?: return null; val out = runPrivileged(b, "dumpsys window windows | grep -E 'mCurrentFocus|mFocusedApp' | head -4", 5000).text
        val m = Regex("(?:u\\d+\\s+)?([A-Za-z][A-Za-z0-9_.]+)/").find(out); return m?.groupValues?.get(1)
    }
    private fun screenInfo(a: ControlAccessibilityService?): JSONObject {
        val dm = resources.displayMetrics; @Suppress("DEPRECATION") val rot = (getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.rotation
        return JSONObject().put("width", dm.widthPixels).put("height", dm.heightPixels).put("density", dm.density.toDouble()).put("rotation", rot)
    }

    companion object {
        const val CHANNEL = "dsh_device_control"; const val NOTIF_ID = 4491; const val ACTION_STOP = "com.dsh.launcher.control.STOP"
        @Volatile var running = false; private var service: DeviceControlService? = null
        internal val sessions = ConcurrentHashMap.newKeySet<String>()
        private val grants = ConcurrentHashMap<String, MutableSet<String>>()
        @Volatile var rootProbeOk = false; @Volatile var lastPrivilegeError: String? = null
        fun bridgeFile(ctx: Context) = File(ctx.applicationContext.filesDir, ".control-bridge.json")
        fun start(ctx: Context) { val c = ctx.applicationContext; ControlPrefs.setEnabled(c, true); val i = Intent(c, DeviceControlService::class.java); if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i) }
        fun stopControl(ctx: Context) { val c = ctx.applicationContext; ControlPrefs.setEnabled(c, false); ControlApprovals.cancelAll(); sessions.clear(); grants.clear(); runCatching { bridgeFile(c).delete() }; runCatching { File(c.filesDir, "control-shots").deleteRecursively() }; runCatching { c.stopService(Intent(c, DeviceControlService::class.java)) }; ControlEvents.publish() }
        fun revokeAll() { ControlApprovals.cancelAll(); grants.clear(); ControlEvents.publish() }
        internal fun grantsFor(session: String) = grants[session]?.toList() ?: emptyList()
        fun rootAllowed(ctx: Context): Boolean = rootProbeOk && ControlPrefs.allowRoot(ctx)
        /** 首次 Root 授权需用户在 APatch/Magisk/KernelSU 上点允许；等待实测60秒，超时才终止并保留可诊断原因。 */
        fun probeRoot(ctx: Context, timeoutMs: Long = 60_000L): Boolean {
            val r = runPrivilegedRaw("root", "id", timeoutMs)
            val ok = r.exit == 0 && r.text.contains("uid=0")
            rootProbeOk = ok
            lastPrivilegeError = if (ok) null else {
                val err = r.stderr.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: ""
                when {
                    r.exit == -124 -> "等待 Root 管理器授权超时（" + (timeoutMs / 1000L) + " 秒）；请在手机上点允许后重试"
                    r.exit == -1 -> err.ifBlank { "无法启动 Root 管理器 su" }.take(180)
                    else -> "exit=" + r.exit + err.let { if (it.isBlank()) "" else "：" + it.take(150) }
                }
            }
            return ok
        }
        fun shizukuReady(ctx: Context): Boolean = ShizukuGateway.ready(ctx, allowBlockingProbe = true)
        private fun privilegedBackend(ctx: Context): String? = when { rootAllowed(ctx) -> "root"; shizukuReady(ctx) -> "shizuku"; else -> null }
        private fun privilegedBackend(): String? = service?.let { privilegedBackend(it) }
        private fun runPrivileged(backend: String, cmd: String, timeout: Long): ExecResult = runPrivilegedRaw(backend, cmd, timeout)
        private fun runPrivilegedRaw(backend: String, cmd: String, timeout: Long): ExecResult {
            val p: Process = try { if (backend == "root") ProcessBuilder("/system/bin/su", "-c", cmd).start() else ShizukuGateway.startProcess(cmd) } catch (t: Throwable) { if (backend == "shizuku") ShizukuGateway.clearVerification(); return ExecResult(-1, ByteArray(0), "无法启动 " + backend + "：" + (t.cause?.message ?: t.message ?: t.javaClass.simpleName)) }
            val out = ByteArrayOutputStream(); val err = ByteArrayOutputStream(); val t1 = Thread { runCatching { p.inputStream.use { it.copyTo(out) } } }; val t2 = Thread { runCatching { p.errorStream.use { it.copyTo(err) } } }; t1.start(); t2.start()
            val finished = runCatching { p.waitFor(timeout, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!finished) { runCatching { p.destroyForcibly() }; return ExecResult(-124, out.toByteArray(), "执行超时，已终止。\n" + err.toString(Charsets.UTF_8.name())) }
            t1.join(800); t2.join(800); return ExecResult(runCatching { p.exitValue() }.getOrDefault(-1), out.toByteArray(), err.toString(Charsets.UTF_8.name()).take(30_000))
        }
        private fun constantEq(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(), b.toByteArray()) && b.isNotEmpty()
    }
    override fun onCreate() { super.onCreate(); service = this }
}
class ControlStopReceiver : BroadcastReceiver() { override fun onReceive(context: Context?, intent: Intent?) { if (intent?.action == DeviceControlService.ACTION_STOP) context?.let { DeviceControlService.stopControl(it) } } }
object ControlEvents {
    interface Listener { fun onControlChanged() }
    @Volatile var listener: Listener? = null
    fun publish() { runCatching { android.os.Handler(android.os.Looper.getMainLooper()).post { listener?.onControlChanged() } } }
}
