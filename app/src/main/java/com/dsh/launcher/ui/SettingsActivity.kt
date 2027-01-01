package com.dsh.launcher.ui

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dsh.launcher.ui.miuix.theme.launcherSemanticColors
import com.dsh.launcher.core.InstalledMagpie
import com.dsh.launcher.core.MagpieDshIntegration
import com.dsh.launcher.core.MagpieInstaller
import com.dsh.launcher.core.MagpieOnlineClient
import com.dsh.launcher.core.MagpieRelease
import com.dsh.launcher.core.MagpieWebLauncher
import com.dsh.launcher.core.MagpieRemoteRuntime
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.dsh.launcher.core.OptionalEnvironment
import com.dsh.launcher.core.PreinstallStatus
import com.dsh.launcher.core.Supervisor
import com.dsh.launcher.ui.miuix.components.*
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale
import kotlin.concurrent.thread

/** 启动器设置：Magpie 为可选环境工具，DSH 接入默认关闭且只走官方适配器。 */
class SettingsActivity : AppCompatActivity() {
    private var busy = false
    private var integrationBusy = false
    private var checking = false
    private var installedState: InstalledMagpie? = null
    private var latest: MagpieRelease? = null
    private var metadataError: String? = null
    private var notice: String? = null
    private var integrationNotice: String? = null
    private var remoteBusy = false
    private var remoteNotice: String? = null
    private var lastCheckAt = 0L
    private var ui by mutableStateOf(MagpieSettingsUiState())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installedState = MagpieInstaller.inspectInstalled(this)
        refreshState()
        setMiuixContent {
            SettingsScreen(
                state = ui,
                onBack = { finish() },
                onPrimary = { onPrimary() },
                onSecondary = { onSecondary() },
                onIntegration = { onIntegrationToggle() },
                onRemoteToggle = { onRemoteToggle() },
                onRemoteCopy = { onRemoteCopy() },
                onRemoteBootstrap = { onRemoteBootstrap() },
                onRemoteRotate = { confirmRemoteRotate() },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        installedState = MagpieInstaller.inspectInstalled(this)
        if (MagpieRemoteRuntime.enabled(this) && !remoteBusy) {
            remoteBusy = true; refreshState()
            val app = applicationContext
            thread(name = "magpie-remote-resume") { runCatching { MagpieRemoteRuntime.ensure(app) }; runOnUiThread { if (!isFinishing && !isDestroyed) { remoteBusy = false; refreshState() } } }
            return
        }
        if (busy) { refreshState(); return }
        val now = SystemClock.elapsedRealtime()
        if (checking || lastCheckAt == 0L || now - lastCheckAt >= CHECK_TTL_MS || latest == null) {
            checkLatest(force = false)
        } else {
            refreshState()
        }
    }

    private fun integrationState(): IntegrationUi {
        val installed = installedState != null
        val enabled = MagpieDshIntegration.isEnabled(this)
        val gw = MagpieWebLauncher.snapshot()
        val status: String
        val tone: UiTone
        val button: String
        when {
            !installed -> { status = "接入 DSH · 需要先安装 Magpie"; tone = UiTone.MUTED; button = "开启接入 DSH" }
            integrationBusy -> { status = "正在处理 Magpie 接入…"; tone = UiTone.ACCENT; button = "请稍候…" }
            enabled -> {
                when {
                    gw.running -> {
                        status = if (gw.owned) "已开启 · Magpie 网关运行中（由启动器托管）" else "已开启 · 正在使用已有 Magpie 网关"
                        tone = UiTone.SUCCESS
                    }
                    gw.detail.contains("正在启动") -> { status = "已开启 · 正在启动 Magpie 网关…"; tone = UiTone.ACCENT }
                    else -> { status = "已开启 · 网关尚未就绪：${gw.detail.take(120)}"; tone = UiTone.WARNING }
                }
                button = "断开 DSH 并关闭接入"
            }
            else -> { status = "未开启 · DSH 保持自己的模型配置"; tone = UiTone.MUTED; button = "开启接入 DSH" }
        }
        val note = when {
            integrationNotice != null -> integrationNotice.orEmpty()
            !installed -> "安装 Magpie 后可开启。接入仅使用官方适配器，启动器不自行改写 DSH 配置。"
            enabled && gw.running -> "在 Magpie 配置网页的 Agents 页面找到 DeepSeek Harness 并选择模型；请开新会话。关闭前会先通过 Magpie 断开并恢复 DSH，再停止启动器拥有的网关。"
            enabled -> "启动 DSH 或打开配置网页时会尝试启动仅回环的 Magpie 网关。失败不会阻断 DSH 自带直连模型；使用 Magpie 的请求不会静默改发其他厂商。"
            else -> "默认关闭。开启前会确认已安装的 Magpie 确实识别这台设备的 DSH；启动器不会替你选模型，不读取或保存厂商 API Key。"
        }
        return IntegrationUi(status, tone, note, button, installed && !busy && !integrationBusy)
    }

    private fun onRemoteToggle() {
        if (remoteBusy || busy) return
        val enabling = !MagpieRemoteRuntime.enabled(this)
        if (enabling && installedState == null) { remoteNotice = "请先在线安装 Magpie，再开启 Tailscale 远程访问。"; refreshState(); return }
        remoteBusy = true; remoteNotice = if (enabling) "正在启动仅 Tailscale 的 Magpie 远程入口…" else "正在撤下 Tailscale 远程入口…"; refreshState()
        val app = applicationContext
        thread(name = "magpie-remote-toggle") {
            val st = runCatching { MagpieRemoteRuntime.setEnabled(app, enabling) }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                remoteBusy = false
                remoteNotice = when { st == null -> "操作失败，请重试"; enabling && st.running -> "已开启 HTTPS PWA 入口；首次请先复制根证书引导地址，在远程设备安装并信任根证书后再打开链接。"; enabling -> "未就绪：" + st.detail; else -> "已关闭；Magpie 远程入口已撤下。若 DSH HTTPS/PWA 仍开启，共享根证书引导页会继续保留。" }
                refreshState()
            }
        }
    }

    private fun onRemoteCopy() {
        if (remoteBusy || busy) return
        remoteBusy = true; remoteNotice = null; refreshState()
        val app = applicationContext
        thread(name = "magpie-remote-copy") {
            val link = runCatching { MagpieRemoteRuntime.remoteLink(app) }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                remoteBusy = false
                if (link != null) {
                    runCatching { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Magpie 远程链接（含密钥）", link)) }
                    remoteNotice = "已复制 HTTPS 远程链接。链接含登录密钥，任何持有人都可配置 Magpie 与使用已配置额度；请先在远程设备信任根证书再打开，勿公开分享。"
                } else remoteNotice = "当前未运行，未复制链接。请确认 Tailscale 在线并已开启远程访问。"
                refreshState()
            }
        }
    }

    /** 只复制公开根证书引导地址（不含登录 key）；远程设备先安装信任本地根 CA，HTTPS 才能作为 PWA 安装。 */
    private fun onRemoteBootstrap() {
        if (remoteBusy || busy) return
        val url = MagpieRemoteRuntime.bootstrapUrl()
        if (url == null) { remoteNotice = "当前未运行，未复制根证书引导地址。"; refreshState(); return }
        runCatching { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Magpie 根证书引导（公开）", url)) }
        remoteNotice = "已复制根证书引导地址（公开、不含密钥）：$url 。请先用远程设备浏览器打开它，按页面安装并信任根证书；之后重新打开 HTTPS 链接并选择安装应用。"
        refreshState()
    }

    private fun confirmRemoteRotate() {
        if (remoteBusy || busy) return
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("重置 Magpie 远程密钥？")
            .setMessage("旧链接、已登录的远程网页会话和已安装应用中的登录状态将失效，远程设备必须重新打开新链接；已信任的本机根证书保持不变。自有 Magpie 服务会重启，已接入的 DSH Magpie 请求可能短暂中断。")
            .setNegativeButton("取消", null)
            .setPositiveButton("重置并重启") { _, _ -> onRemoteRotate() }.show()
    }

    private fun onRemoteRotate() {
        remoteBusy = true; remoteNotice = "正在轮换密钥并重建远程入口…"; refreshState()
        val app = applicationContext
        thread(name = "magpie-remote-rotate") {
            val st = runCatching { MagpieRemoteRuntime.rotateKey(app) }.getOrNull()
            if (MagpieDshIntegration.isEnabled(app)) runCatching { MagpieDshIntegration.startForDsh(app) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                remoteBusy = false
                remoteNotice = if (st?.running == true) "远程密钥已重置；旧链接与登录会话已失效，请重新复制 HTTPS 链接并在已信任根证书的设备打开，必要时重新安装应用。" else "密钥已重置，但远程入口尚未就绪：" + (st?.detail ?: "请重试")
                refreshState()
            }
        }
    }

    private fun onIntegrationToggle() {
        if (integrationBusy || busy) return
        val enabling = !MagpieDshIntegration.isEnabled(this)
        integrationBusy = true
        integrationNotice = null
        refreshState()
        val app = applicationContext
        val desired = Supervisor.desiredRunning(app)
        thread(name = "magpie-dsh-toggle") {
            val result: Result<String> = if (enabling) {
                val enabled = MagpieDshIntegration.enable(app)
                if (enabled.isFailure) enabled else {
                    val base = enabled.getOrElse { "已开启 Magpie 接入。" }
                    val gw = MagpieWebLauncher.ensureGateway(app, keepForDsh = desired)
                    if (gw.running) Result.success("$base 本地网关已就绪。打开配置网页，在 Agents 页面为 DeepSeek Harness 选择模型；请开新会话。")
                    else Result.success("$base 网关暂未就绪：${gw.detail}。启动 DSH 时会重试；自带直连模型不受影响。")
                }
            } else MagpieDshIntegration.disable(app)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                integrationBusy = false
                installedState = MagpieInstaller.inspectInstalled(app)
                integrationNotice = result.fold({ it }, { it.message ?: "Magpie 接入操作失败" }).take(280)
                refreshState()
            }
        }
    }

    private fun refreshState() {
        val integration = integrationState()
        val remoteSnap = MagpieRemoteRuntime.snapshot()
        val remote = RemoteUi(
            enabled = remoteSnap.enabled,
            running = remoteSnap.running,
            busy = remoteBusy,
            status = when {
                remoteBusy -> "正在处理 Tailscale 远程访问…"
                !remoteSnap.enabled -> "已关闭 · 不创建 Tailscale 监听或远程链接"
                installedState == null -> "不可用 · 需要先安装 Magpie"
                remoteSnap.running -> "运行中 · 仅监听 " + remoteSnap.ip + ":" + MagpieRemoteRuntime.PORT + "（HTTPS · 可安装 PWA）"
                else -> remoteSnap.detail
            },
            tone = when { remoteBusy -> UiTone.ACCENT; remoteSnap.running -> UiTone.SUCCESS; remoteSnap.enabled -> UiTone.WARNING; else -> UiTone.MUTED },
            urlMasked = remoteSnap.urlMasked,
            notice = remoteNotice ?: when {
                remoteSnap.running -> "通过同一 tailnet 访问；首次请用远程设备打开根证书引导地址并信任本机根 CA，再用 HTTPS 链接登录并安装应用。这是 Magpie 独立登录，与 DSH 配对无关。"
                remoteSnap.enabled -> "等待在线 tailscale0；不会退回 Wi-Fi、蜂窝或公网监听。"
                else -> "默认关闭。开启后仅在当前 tailscale0 IPv4 上监听 3091（HTTPS PWA）和 3092（公开根证书引导）；不开放 Wi-Fi/FRP/公网。"
            },
            canToggle = !remoteBusy && !busy && (remoteSnap.enabled || installedState != null),
            button = when { remoteSnap.enabled -> "关闭 Tailscale 远程访问"; else -> "开启 Tailscale 远程访问" },
            canCopy = remoteSnap.running && !remoteBusy && !busy,
            canBootstrap = MagpieRemoteRuntime.bootstrapUrl() != null && !remoteBusy && !busy,
            canRotate = installedState != null && !remoteBusy && !busy,
        )
        val state = installedState
        val rel = if (metadataError == null) latest else null
        var status = ""
        var tone = UiTone.MUTED
        var primary = "在线安装 Magpie"
        var primaryEnabled = true
        var secondaryVisible = false
        var secondary = "检查更新"
        var secondaryEnabled = true
        var note = notice.orEmpty()
        if (busy) {
            primary = "请稍候…"; primaryEnabled = false; secondaryEnabled = false
            if (state != null) {
                secondaryVisible = true; secondary = "在线操作进行中…"
                status = if (rel != null && !MagpieInstaller.isLatest(state, rel)) "已安装 · 正在更新至 ${rel.tag}…" else "已安装 · 正在在线处理…"
                tone = UiTone.ACCENT
            } else {
                status = "未安装 · 正在在线安装…"; tone = UiTone.ACCENT
            }
            note = notice ?: "正在连接 Magpie 官方更新源，请保持网络连接；当前配置服务不会被强制停止。"
        } else if (state != null) {
            primary = "打开配置网页"; primaryEnabled = !remoteBusy
            secondaryVisible = true
            val updateAvailable = rel != null && !MagpieInstaller.isLatest(state, rel)
            when {
                checking -> { status = "已安装 · 正在检查官方更新…"; tone = UiTone.ACCENT; secondary = "检查中…"; secondaryEnabled = false }
                metadataError != null -> { status = "已安装 · 检查更新失败（仍可打开配置网页）"; tone = UiTone.WARNING; secondary = "重试检查更新" }
                updateAvailable && rel != null -> { status = "已安装 · 可更新至 ${rel.tag}"; tone = UiTone.WARNING; secondary = "更新至 ${rel.tag}" }
                rel != null -> { status = "已安装 · 已是最新 ${rel.tag}"; tone = UiTone.SUCCESS }
                else -> { status = "已安装 · 可使用配置网页"; tone = UiTone.ACCENT }
            }
            if (notice == null) note = when {
                metadataError != null -> "检查官方更新失败：$metadataError。已安装的 Magpie 不受影响，可稍后重试检查更新。"
                updateAvailable && rel != null -> String.format(Locale.US, "发现官方新版本 %s（%.1f MiB）。点击更新后在线下载并校验；不中断当前运行中的旧进程，重启配置服务后使用新版。", rel.tag, mib(rel.sizeBytes))
                rel != null -> "当前文件 SHA-256 与官方最新版一致，无需重复下载。不会自动启动 Magpie。"
                checking -> "正在读取官方最新 Release 元数据，不下载二进制。"
                else -> "已安装，不会自动启动；点上方按钮才启动仅回环的 Magpie Web 并进入配置。"
            }
        } else {
            secondaryEnabled = false
            when {
                checking -> { status = "未安装 · 正在获取官方最新版本…"; tone = UiTone.ACCENT; primary = "请稍候…"; primaryEnabled = false }
                metadataError != null -> { status = "未安装 · 无法检查官方最新版"; tone = UiTone.WARNING; primary = "重试并在线安装" }
                rel != null -> { status = "未安装 · 可在线安装 ${rel.tag}"; tone = UiTone.ACCENT; primary = "在线安装 Magpie" }
                else -> { status = "未安装 · 按需选择"; tone = UiTone.MUTED }
            }
            if (notice == null) note = when {
                metadataError != null -> "检查官方更新失败：$metadataError。Magpie 仍未安装；点上方按钮会重新检查并在线安装。"
                rel != null -> String.format(Locale.US, "将从 Magpie 官方更新源在线下载 %s（%.1f MiB）并校验大小与 SHA-256；不随 APK 携带二进制，不注册 DSH 插件。", rel.tag, mib(rel.sizeBytes))
                checking -> "正在读取官方最新 Release 元数据，不下载二进制。"
                else -> "不随首次安装写入环境；仅在主动点击后在线下载并校验官方 CLI。"
            }
        }
        ui = MagpieSettingsUiState(status, tone, note.orEmpty(), primary, primaryEnabled, secondaryVisible, secondary, secondaryEnabled, busy, integration, remote)
    }

    private fun mib(bytes: Long): Double = bytes / (1024.0 * 1024.0)

    private fun checkLatest(force: Boolean) {
        if (checking || busy) return
        checking = true; metadataError = null; notice = null
        refreshState()
        thread(name = "magpie-update-check") {
            val result = runCatching { MagpieOnlineClient.latestRelease(force) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                checking = false; lastCheckAt = SystemClock.elapsedRealtime()
                result.onSuccess { latest = it; metadataError = null }.onFailure { metadataError = MagpieOnlineClient.describeError(it) }
                refreshState()
            }
        }
    }

    private fun onPrimary() {
        if (busy || integrationBusy || checking && installedState == null) return
        if (installedState != null) openConfig() else onlineAction()
    }

    private fun onSecondary() {
        if (busy || integrationBusy || checking) return
        val state = installedState ?: return
        val rel = latest
        if (rel != null && metadataError == null && !MagpieInstaller.isLatest(state, rel)) onlineAction() else checkLatest(force = true)
    }

    private fun onlineAction() {
        if (busy || integrationBusy) return
        val expectUpdate = installedState != null
        busy = true; checking = false; metadataError = null
        notice = if (expectUpdate) "正在检查官方更新版本…" else "正在获取官方最新 Release…"
        refreshState()
        val app = applicationContext
        thread(name = "magpie-online-install") {
            var target: MagpieRelease? = null
            var result: com.dsh.launcher.core.MagpieInstallResult? = null
            var failure: String? = null
            var lastProgressPost = 0L
            try {
                val rel = MagpieOnlineClient.latestRelease(force = true)
                target = rel
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    latest = rel; metadataError = null; lastCheckAt = SystemClock.elapsedRealtime()
                    notice = if (MagpieInstaller.isLatest(installedState, rel)) "官方最新版 ${rel.tag} 已安装，无需重复下载。" else String.format(Locale.US, "正在从 Magpie 官方更新源下载 %s（%.1f MiB）并校验…", rel.tag, mib(rel.sizeBytes))
                    refreshState()
                }
                result = MagpieInstaller.install(app, rel) { done, total ->
                    val now = SystemClock.elapsedRealtime()
                    if (done == total || done == 0L || now - lastProgressPost >= 150L) {
                        lastProgressPost = now
                        runOnUiThread {
                            if (isFinishing || isDestroyed || !busy) return@runOnUiThread
                            val pct = if (total > 0) (done * 100 / total).coerceIn(0, 100) else 0
                            notice = String.format(Locale.US, "正在下载 ${rel.tag}：%d%%（%.1f / %.1f MiB），完成后校验 SHA-256…", pct, mib(done), mib(total))
                            refreshState()
                        }
                    }
                }
            } catch (t: Throwable) { failure = MagpieOnlineClient.describeError(t) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                installedState = MagpieInstaller.inspectInstalled(app)
                val res = result
                val rel = target
                if (res != null && rel != null) {
                    latest = rel; metadataError = null
                    notice = when (res.status) {
                        PreinstallStatus.INSTALLED -> if (expectUpdate) "${res.message}。正在运行的旧 Magpie 进程不会被强杀；重启配置服务后使用新版。" else "${res.message}。尚未启动；点击打开配置网页后开始本地服务。"
                        PreinstallStatus.ALREADY_PRESENT -> res.message
                        else -> (if (expectUpdate) "在线更新未完成" else "在线安装未完成") + "：${res.message}。可检查网络后重试。"
                    }
                } else {
                    val err = failure ?: MagpieOnlineClient.describeError(null)
                    metadataError = err; lastCheckAt = SystemClock.elapsedRealtime()
                    notice = if (expectUpdate) "检查/更新未完成：$err。已安装版本保持可用。" else "在线安装前检查失败：$err。可检查网络后重试。"
                }
                refreshState()
            }
        }
    }

    private fun openConfig() {
        if (busy || integrationBusy) return
        busy = true; notice = "正在启动仅回环的 Magpie 配置服务…"; refreshState()
        val app = applicationContext
        thread(name = "magpie-config-open") {
            val result = MagpieWebLauncher.open(app)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                installedState = MagpieInstaller.inspectInstalled(app)
                notice = if (result.isSuccess) "本地 Magpie 配置服务已就绪。" else "无法打开配置网页：" + (result.exceptionOrNull()?.message ?: "未知错误").take(180)
                refreshState()
                if (result.isSuccess) startActivity(Intent(this@SettingsActivity, MagpieConfigActivity::class.java))
            }
        }
    }

    companion object { private const val CHECK_TTL_MS = 60_000L }
}

private enum class UiTone { MUTED, ACCENT, SUCCESS, WARNING }
private data class IntegrationUi(val status: String, val tone: UiTone, val note: String, val button: String, val buttonEnabled: Boolean)
private data class RemoteUi(val enabled: Boolean = false, val running: Boolean = false, val busy: Boolean = false, val status: String = "", val tone: UiTone = UiTone.MUTED, val urlMasked: String? = null, val notice: String = "", val canToggle: Boolean = false, val button: String = "开启 Tailscale 远程访问", val canCopy: Boolean = false, val canBootstrap: Boolean = false, val canRotate: Boolean = false)
private data class MagpieSettingsUiState(
    val status: String = "未安装 · 按需选择",
    val tone: UiTone = UiTone.MUTED,
    val note: String = "",
    val primary: String = "在线安装 Magpie",
    val primaryEnabled: Boolean = true,
    val secondaryVisible: Boolean = false,
    val secondary: String = "检查更新",
    val secondaryEnabled: Boolean = true,
    val busy: Boolean = false,
    val integration: IntegrationUi = IntegrationUi("接入 DSH · 需要先安装 Magpie", UiTone.MUTED, "", "开启接入 DSH", false),
    val remote: RemoteUi = RemoteUi(),
)

@Composable
private fun SettingsScreen(
    state: MagpieSettingsUiState,
    onBack: () -> Unit,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
    onIntegration: () -> Unit,
    onRemoteToggle: () -> Unit,
    onRemoteCopy: () -> Unit,
    onRemoteBootstrap: () -> Unit,
    onRemoteRotate: () -> Unit,
) {
    val tool = OptionalEnvironment.magpie
    MiuixPage(title = "设置", onBack = onBack) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(top = 4.dp, bottom = 16.dp),
        ) {
            Box(Modifier.padding(horizontal = 12.dp)) {
                PageIntro("启动器", "可选环境与扩展", "工具不随首装自动安装；DSH 接入默认关闭，需要时在这里主动开启。")
            }
            SectionTitle("可选工具 · 默认关闭")
            Card(
                Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(),
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("在线环境工具", modifier = Modifier.weight(1f), style = MiuixTheme.textStyles.footnote1, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.primary)
                    StatusPill(if (state.busy) "处理中" else "按需", if (state.busy) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
                Text(tool.title, modifier = Modifier.padding(top = 8.dp), style = MiuixTheme.textStyles.title2, color = MiuixTheme.colorScheme.onSurface)
                Text(tool.summary, modifier = Modifier.padding(top = 8.dp), style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Text(
                    "${tool.source} · ${tool.license} · 官方 Android arm64 CLI",
                    modifier = Modifier.padding(top = 8.dp), style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                )
                Spacer(Modifier.height(12.dp))
                StatusLine(state.status, toneColor(state.tone))
                if (state.note.isNotBlank()) { Spacer(Modifier.height(5.dp)); StatusLine(state.note) }
                if (state.busy) { Spacer(Modifier.height(10.dp)); ProgressLine(null) }
                Spacer(Modifier.height(14.dp))
                PrimaryButton(state.primary, onPrimary, enabled = state.primaryEnabled)
                if (state.secondaryVisible) {
                    Spacer(Modifier.height(8.dp))
                    SecondaryButton(state.secondary, onSecondary, enabled = state.secondaryEnabled)
                }
            }
            SectionTitle("接入 DSH · 官方适配器")
            Card(
                Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(),
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            ) {
                StatusLine(state.integration.status, toneColor(state.integration.tone))
                if (state.integration.note.isNotBlank()) {
                    Spacer(Modifier.height(5.dp))
                    StatusLine(state.integration.note)
                }
                Spacer(Modifier.height(12.dp))
                SecondaryButton(state.integration.button, onIntegration, enabled = state.integration.buttonEnabled)
            }
            SectionTitle("Magpie 远程访问 · 仅 Tailscale · 可安装 PWA")
            Card(
                Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(),
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            ) {
                StatusLine(state.remote.status, toneColor(state.remote.tone))
                if (state.remote.busy) { Spacer(Modifier.height(8.dp)); ProgressLine(null) }
                state.remote.urlMasked?.let {
                    Spacer(Modifier.height(8.dp))
                    Text("远程入口（密钥已遮蔽）：$it", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurface)
                }
                if (state.remote.notice.isNotBlank()) { Spacer(Modifier.height(5.dp)); StatusLine(state.remote.notice) }
                Spacer(Modifier.height(10.dp))
                SecondaryButton(state.remote.button, onRemoteToggle, enabled = state.remote.canToggle)
                if (state.remote.enabled) {
                    Spacer(Modifier.height(8.dp))
                    SecondaryButton("复制 Magpie 远程链接", onRemoteCopy, enabled = state.remote.canCopy)
                    Spacer(Modifier.height(8.dp))
                    SecondaryButton("复制根证书引导地址（首次设置）", onRemoteBootstrap, enabled = state.remote.canBootstrap)
                    Spacer(Modifier.height(8.dp))
                    SecondaryButton("重置远程密钥", onRemoteRotate, enabled = state.remote.canRotate)
                }
                Spacer(Modifier.height(8.dp))
                StatusLine("仅绑定 tailscale0 的 100.64/10 IPv4：3091 为本机终止 TLS 的 HTTPS 反向代理，向回环 Magpie 叠加可安装 manifest 与 Service Worker；3092 只提供公开根证书下载和引导，不代理 Magpie。不开放 Wi-Fi、FRP、公网或 mDNS。")
                StatusLine("HTTPS 证书由本机私有根 CA 签发。每台远程设备首次需打开根证书引导地址并手动信任该 CA；不信任时浏览器会拦截，不能注册 Service Worker 或安装应用。根私钥以 AndroidKeyStore 加密保存，仅本机使用。")
                StatusLine("远程链接等同 Magpie 配置权限，可能修改模型来源并使用已配置额度；只在需要时开启并只发给自己的设备。关闭会撤下 3091/3092；重置密钥会使旧链接与已登录会话失效，已安装应用需重新打开新链接登录。")
            }
            SectionTitle("安装与安全说明")
            Card(
                Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(),
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            ) {
                StatusLine("仅安装命令行到应用私有内置环境 bin/magpie；安装与更新需联网访问 Magpie 官方更新源（usemagpie.ai，GitHub 官方地址为备用），并校验声明大小与 SHA-256，失败保留已有版本。")
                Spacer(Modifier.height(8.dp))
                StatusLine("安装不会自动启动；打开配置网页或开启 DSH 接入后，才启动仅绑定 127.0.0.1 的 Magpie 服务。")
                Spacer(Modifier.height(8.dp))
                StatusLine("配置页的专属网页密钥由 AndroidKeyStore 加密保存并只交给 Magpie 子进程与本机复制动作，不写入启动器日志或报告；远程 HTTPS 登录 Cookie 由 Magpie 签发并持久保存，关闭浏览器后安装的应用仍依赖该会话。WebView 可能将其存入站点数据，离开配置页时清除该回环站点的 Cookie、本地存储、历史与缓存。远程链接仅在用户显式复制后进入系统剪贴板，请勿公开分享。")
            }
        }
    }
}

@Composable
private fun toneColor(tone: UiTone): Color = when (tone) {
    UiTone.MUTED -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    UiTone.ACCENT -> MiuixTheme.colorScheme.primary
    UiTone.SUCCESS -> launcherSemanticColors().success
    UiTone.WARNING -> launcherSemanticColors().warning
}
