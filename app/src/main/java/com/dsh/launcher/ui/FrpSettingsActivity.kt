package com.dsh.launcher.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dsh.launcher.core.AppLog
import com.dsh.launcher.core.FrpCertStore
import com.dsh.launcher.core.FrpConfig
import com.dsh.launcher.core.FrpConfigImport
import com.dsh.launcher.core.FrpInstaller
import com.dsh.launcher.core.FrpPrefs
import com.dsh.launcher.core.FrpRuntime
import com.dsh.launcher.ui.miuix.components.FrpSettingsScreen
import com.dsh.launcher.ui.miuix.components.FrpSettingsUiState
import com.dsh.launcher.ui.miuix.components.setMiuixContent
import kotlin.concurrent.thread

/** FRP 远程访问：frpc 在线安装、私有配置/证书、托管启停与状态展示。 */
class FrpSettingsActivity : AppCompatActivity() {
    private var ui by mutableStateOf(FrpSettingsUiState())
    private var saved = FrpConfig.Settings()
    private var busy = false
    private var polling = false
    private var pendingPickKey = false
    private val handler = Handler(Looper.getMainLooper())

    private val pemPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) importPem(uri, pendingPickKey)
    }

    private val configPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) importConfigUri(uri)
    }

    private val poll = object : Runnable {
        override fun run() {
            if (!polling) return
            refresh()
            handler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        saved = FrpPrefs.load(this)
        ui = FrpSettingsUiState(draft = saved.copy(token = ""), tokenSaved = saved.token.isNotEmpty())
        refresh()
        setMiuixContent {
            FrpSettingsScreen(
                state = ui,
                onBack = { finish() },
                onDraftChange = { next -> ui = ui.copy(draft = next, notice = null, error = null, importSummary = emptyList()); refreshDraftValidation() },
                onTokenInput = { v -> ui = ui.copy(tokenInput = v.take(512), tokenSaved = saved.token.isNotEmpty() && v.isEmpty(), notice = null, error = null, importSummary = emptyList()); refreshDraftValidation() },
                onPasteConfig = ::pasteConfig,
                onImportConfigFile = { configPicker.launch(arrayOf("*/*")) },
                onDownload = ::startDownload,
                onCancelDownload = { FrpInstaller.cancelDownload(); ui = ui.copy(notice = "正在取消下载…") },
                onPickCert = { pendingPickKey = false; pemPicker.launch(arrayOf("*/*")) },
                onPickKey = { pendingPickKey = true; pemPicker.launch(arrayOf("*/*")) },
                onToggle = ::onToggle,
                onConfirmEnable = { ui = ui.copy(showEnableConfirm = false); saveApply(ui.draft.copy(enabled = true)) },
                onSave = { saveApply(ui.draft.copy(enabled = saved.enabled)) },
                onCopy = ::copyText,
                onRequestClear = { ui = ui.copy(showClearConfirm = true) },
                onCancelClear = { ui = ui.copy(showClearConfirm = false) },
                onConfirmClear = { ui = ui.copy(showClearConfirm = false); clearAll() },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        polling = true
        handler.removeCallbacks(poll)
        handler.post(poll)
        thread(name = "frp-page-ensure") { runCatching { FrpRuntime.ensure(applicationContext) } }
    }

    override fun onPause() {
        polling = false
        handler.removeCallbacks(poll)
        super.onPause()
    }

    private fun effectiveToken(input: String, fallbackSaved: String): String = input.ifEmpty { fallbackSaved }

    private fun refreshDraftValidation() {
        val certs = FrpCertStore.status(this)
        val probe = ui.draft.copy(token = effectiveToken(ui.tokenInput, saved.token))
        val errors = if (ui.draft.enabled || ui.tokenInput.isNotEmpty()) FrpConfig.validate(probe, certs.pairPresent).errors else emptyList()
        // 未开启时也展示缺失项，只有两种入口都未选择且未开始编辑地址时避免噪音。
        val show = errors.filterNot { it.startsWith("Token") && !ui.draft.enabled && ui.tokenInput.isEmpty() && probe.token.isEmpty() }
        ui = ui.copy(draftValidation = show, certStatus = certs)
    }

    private fun refresh() {
        val st = runCatching { FrpRuntime.status(this) }.getOrNull() ?: return
        val certs = st.certStatus
        val probe = ui.draft.copy(token = effectiveToken(ui.tokenInput, saved.token))
        val errors = FrpConfig.validate(probe, certs.pairPresent).errors.filterNot { it.startsWith("Token") && !ui.draft.enabled && ui.tokenInput.isEmpty() && probe.token.isEmpty() }
        val refreshedNotice = if (ui.notice?.startsWith("设置已保存；正在重启") == true && (st.processAlive || st.retryPending)) {
            "设置已保存并已应用；当前连接状态以上方卡片为准。"
        } else ui.notice
        ui = ui.copy(
            notice = refreshedNotice,
            installedVersion = st.installed?.version,
            installedShaPrefix = st.installed?.sha256?.take(12),
            certStatus = certs,
            draftValidation = errors,
            dshUp = st.dshUp,
            processAlive = st.processAlive,
            connected = st.connected,
            retryPending = st.retryPending,
            dnsServer = st.dnsServer,
            lastError = st.lastError,
            logs = st.logs,
            busy = busy,
        )
    }

    private fun startDownload() {
        if (busy || ui.downloading) return
        ui = ui.copy(downloading = true, downloadDone = 0L, downloadTotal = FrpConfig.ARCHIVE_SIZE, notice = "正在连接官方 GitHub Release 下载 frpc v" + FrpConfig.VERSION + "…", error = null)
        val app = applicationContext
        thread(name = "frp-installer") {
            val result = runCatching {
                FrpInstaller.install(app, onProgress = { done, total ->
                    runOnUiThread { if (!isFinishing && !isDestroyed) ui = ui.copy(downloadDone = done, downloadTotal = total) }
                }, onLog = { AppLog.i("FrpInstaller", it) })
            }.getOrElse { FrpInstaller.Result(FrpInstaller.Status.FAILED, "安装异常，请稍后重试", null) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                ui = ui.copy(downloading = false, notice = if (result.status != FrpInstaller.Status.FAILED) result.message else null, error = if (result.status == FrpInstaller.Status.FAILED) result.message else null)
                refresh()
            }
        }
    }

    private fun importPem(uri: Uri, key: Boolean) {
        if (busy || ui.downloading) return
        val app = applicationContext
        thread(name = "frp-pem-import") {
            val r = runCatching {
                val bytes = contentResolver.openInputStream(uri)?.use { input ->
                    val buf = ByteArray(16 * 1024); val out = java.io.ByteArrayOutputStream(); var total = 0
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        total += n; if (total > 256 * 1024) throw IllegalArgumentException("文件超过 256 KiB，已拒绝导入")
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                } ?: throw IllegalArgumentException("无法读取所选文件")
                if (key) FrpCertStore.importKey(app, bytes) else FrpCertStore.importCertificate(app, bytes)
            }.getOrElse { Result.failure(it) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (r.isSuccess) ui = ui.copy(notice = (if (key) "私钥：" else "证书：") + r.getOrNull().orEmpty(), error = null)
                else ui = ui.copy(error = r.exceptionOrNull()?.message ?: "导入失败", notice = null)
                refresh()
            }
        }
    }

    private fun onToggle(checked: Boolean) {
        if (busy || ui.downloading) return
        if (checked) {
            if (!saved.enabled) ui = ui.copy(showEnableConfirm = true)
        } else {
            if (ui.showEnableConfirm && !saved.enabled) { ui = ui.copy(showEnableConfirm = false); return }
            if (saved.enabled) saveApply(ui.draft.copy(enabled = false))
        }
    }

    private fun saveApply(next: FrpConfig.Settings) {
        if (busy) return
        busy = true
        ui = ui.copy(busy = true, notice = "正在保存并应用 FRP 设置…", error = null)
        refresh()
        val app = applicationContext
        val effective = next.copy(token = effectiveToken(ui.tokenInput, saved.token))
        thread(name = "frp-apply") {
            val res = runCatching { FrpRuntime.apply(app, effective) { msg -> AppLog.i("FrpRuntime", msg) } }
                .getOrElse { FrpRuntime.ApplyResult(false, it.message ?: "应用失败") }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                if (res.ok) {
                    saved = FrpPrefs.load(app)
                    ui = ui.copy(draft = saved.copy(token = ""), tokenInput = "", tokenSaved = saved.token.isNotEmpty(), importSummary = emptyList(), notice = res.message, error = null)
                } else {
                    ui = ui.copy(notice = null, error = res.message)
                }
                refresh()
            }
        }
    }

    private fun clearAll() {
        if (busy || ui.downloading) return
        busy = true
        ui = ui.copy(busy = true, notice = "正在清除 FRP 配置、token 与证书…", error = null)
        val app = applicationContext
        thread(name = "frp-clear") {
            val res = runCatching { FrpRuntime.clearAll(app) { msg -> AppLog.i("FrpRuntime", msg) } }
                .getOrElse { FrpRuntime.ApplyResult(false, it.message ?: "清除失败") }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                saved = FrpPrefs.load(app)
                ui = ui.copy(draft = saved.copy(token = ""), tokenInput = "", tokenSaved = saved.token.isNotEmpty(), importSummary = emptyList(), notice = if (res.ok) res.message else null, error = if (res.ok) null else res.message)
                refresh()
            }
        }
    }


    private fun pasteConfig() {
        if (busy || ui.downloading) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = runCatching { cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() }.getOrNull()
        if (text.isNullOrBlank()) {
            ui = ui.copy(notice = null, error = "剪贴板中没有可粘贴的文本配置")
            return
        }
        parseAndFillConfig(text)
    }

    private fun importConfigUri(uri: Uri) {
        if (busy || ui.downloading) return
        ui = ui.copy(notice = "正在读取配置文件…", error = null)
        thread(name = "frp-config-import") {
            val textResult = runCatching {
                val bytes = contentResolver.openInputStream(uri)?.use { input ->
                    val buf = ByteArray(16 * 1024); val out = java.io.ByteArrayOutputStream(); var total = 0
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        total += n
                        if (total > 256 * 1024) throw IllegalArgumentException("配置文件超过 256 KiB，已拒绝导入")
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                } ?: throw IllegalArgumentException("无法打开所选文件")
                FrpConfigImport.decodeUtf8(bytes)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val text = textResult.getOrNull()
                if (text == null) {
                    ui = ui.copy(notice = null, error = "无法读取配置文件：" + (textResult.exceptionOrNull()?.message ?: "不是有效的 UTF-8 文本").take(160), importSummary = emptyList())
                } else {
                    ui = ui.copy(notice = null)
                    parseAndFillConfig(text)
                }
            }
        }
    }

    /** 只解析到内存表单：不保存、不启用、不打印配置文本/token，证书/私钥仍需单独选择。 */
    private fun parseAndFillConfig(text: String) {
        val r = FrpConfigImport.parse(text)
        if (!r.ok || r.settings == null) {
            ui = ui.copy(notice = null, error = "无法导入配置：" + r.errors.joinToString("；").take(300), importSummary = emptyList())
            return
        }
        val imported = r.settings
        val next = ui.draft.copy(
            serverAddr = imported.serverAddr, serverPort = imported.serverPort, token = "",
            tlsEnabled = imported.tlsEnabled, tcpEnabled = imported.tcpEnabled, remotePort = imported.remotePort,
            publicHost = imported.publicHost, httpsEnabled = imported.httpsEnabled, domain = imported.domain,
        )
        ui = ui.copy(draft = next, tokenInput = imported.token, tokenSaved = false, importSummary = r.summary, notice = "已解析配置并填入表单；尚未保存或启用，请核对后点击保存并应用。", error = null)
        refreshDraftValidation()
    }

    private fun copyText(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        runCatching { cm.setPrimaryClip(ClipData.newPlainText("DSH FRP 公网地址", text)) }
        ui = ui.copy(notice = "已复制：" + text + "（请确认已保存并启用 FRP）")
    }
}
