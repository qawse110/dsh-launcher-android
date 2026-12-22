package com.dsh.launcher.ui

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.dsh.launcher.R
import com.dsh.launcher.core.InstalledMagpie
import com.dsh.launcher.core.MagpieInstaller
import com.dsh.launcher.core.MagpieOnlineClient
import com.dsh.launcher.core.MagpieRelease
import com.dsh.launcher.core.MagpieWebLauncher
import com.dsh.launcher.core.OptionalEnvironment
import com.dsh.launcher.core.PreinstallStatus
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.DynamicColors
import java.util.Locale
import kotlin.concurrent.thread

/**
 * 原生启动器设置：Magpie 为非 DSH 插件可选环境工具，从 Magpie 官方更新源在线安装与更新。
 * 进入设置仅在后台检查元数据；只有用户点击才下载二进制，不自动安装或启动。
 */
class SettingsActivity : AppCompatActivity() {
    private lateinit var statusView: TextView
    private lateinit var noteView: TextView
    private lateinit var actionBtn: MaterialButton
    private lateinit var secondaryBtn: MaterialButton
    private var busy = false
    private var checking = false
    private var installedState: InstalledMagpie? = null
    private var latest: MagpieRelease? = null
    private var metadataError: String? = null
    private var notice: String? = null
    private var lastCheckAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        Ui.applyDynamicColors(this)
        setContentView(buildUi())
        installedState = MagpieInstaller.inspectInstalled(this)
        refreshState()
    }

    override fun onResume() {
        super.onResume()
        installedState = MagpieInstaller.inspectInstalled(this)
        if (busy) { refreshState(); return }
        val now = SystemClock.elapsedRealtime()
        if (checking || lastCheckAt == 0L || now - lastCheckAt >= CHECK_TTL_MS || latest == null) {
            checkLatest(force = false)
        } else {
            refreshState()
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG) }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(8), dp(20), 0) }
        val back = MaterialButton(this).apply {
            text = "返回"; isAllCaps = false; minWidth = 0; minHeight = dp(48); textSize = 13.5f
            setTextColor(Ui.TEXT_SECONDARY); backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
            insetTop = 0; insetBottom = 0; setPadding(dp(8), 0, dp(10), 0); setIconResource(R.drawable.ic_ux_back)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START; iconPadding = dp(6); iconTint = android.content.res.ColorStateList.valueOf(Ui.TEXT_SECONDARY)
            contentDescription = "返回启动器"; setOnClickListener { finish() }
        }
        top.addView(back, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))
        root.addView(top)
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(24)) }
        content.addView(TextView(this).apply { text = "启动器"; textSize = 12.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Ui.BRAND); letterSpacing = 0.06f })
        content.addView(TextView(this).apply { text = "设置"; textSize = 28f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Ui.TEXT_PRIMARY); setPadding(0, dp(6), 0, 0) })
        content.addView(TextView(this).apply { text = "工具不随首装自动安装；需要时在这里主动在线安装或更新。"; textSize = 13.5f; setTextColor(Ui.TEXT_SECONDARY); setPadding(0, dp(8), 0, dp(8)) })
        content.addView(Ui.sectionLabel(this, "可选工具（非 DSH 插件）").apply { setPadding(0, dp(8), 0, dp(6)) })
        val tool = OptionalEnvironment.magpie
        val card = Ui.card(this, radiusDp = 18, background = Ui.SURFACE_CONTAINER, stroke = Ui.withAlpha(Ui.OUTLINE, 0x99), elevationDp = 0f).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            isFocusable = true
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(col)
        col.addView(TextView(this).apply { text = "在线环境工具 · 非 DSH 插件"; textSize = 11.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Ui.BRAND) })
        col.addView(TextView(this).apply { text = tool.title; textSize = 19f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Ui.TEXT_PRIMARY); setPadding(0, dp(6), 0, 0) })
        col.addView(TextView(this).apply { text = tool.summary; textSize = 13.5f; setTextColor(Ui.TEXT_SECONDARY); setLineSpacing(dp(3).toFloat(), 1f); setPadding(0, dp(8), 0, 0) })
        col.addView(TextView(this).apply {
            text = "${tool.source} · ${tool.license} · 官方 Android arm64 CLI\n从 Magpie 官方更新源在线下载并校验，GitHub 为备用；不随 APK 携带二进制，未安装时不写入内置 Termux。"
            textSize = 11.5f; typeface = Typeface.MONOSPACE; setTextColor(Ui.TEXT_SECONDARY); setLineSpacing(dp(2).toFloat(), 1f); setPadding(0, dp(9), 0, 0)
        })
        statusView = TextView(this).apply { textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(14), 0, 0) }
        col.addView(statusView)
        noteView = TextView(this).apply { textSize = 12.5f; setTextColor(Ui.TEXT_SECONDARY); setLineSpacing(dp(2).toFloat(), 1f); setPadding(0, dp(5), 0, 0) }
        col.addView(noteView)
        actionBtn = Ui.button(this, "在线安装 Magpie", { onPrimary() }, filled = true).apply {
            textSize = 15f; typeface = Typeface.DEFAULT_BOLD; cornerRadius = dp(16); minHeight = dp(52); setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        col.addView(actionBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        secondaryBtn = Ui.button(this, "检查更新", { onSecondary() }, filled = false).apply {
            textSize = 14f; typeface = Typeface.DEFAULT_BOLD; cornerRadius = dp(14); minHeight = dp(48); setPadding(dp(10), dp(8), dp(10), dp(8)); visibility = View.GONE
        }
        col.addView(secondaryBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        col.addView(TextView(this).apply {
            text = "仅安装命令行到应用私有内置环境 bin/magpie，不注册为 DSH 插件。安装/更新需联网访问 Magpie 官方更新源（usemagpie.ai，GitHub 官方地址为备用），并校验声明大小与 SHA-256；失败保留已有版本。打开配置网页时才启动仅绑定 127.0.0.1 的 Magpie 服务；登录密钥不写入启动器日志或报告。配置页运行期间 WebView 可能将其存入站点数据，离开配置页时清除该回环站点的 Cookie、本地存储、历史与缓存。"
            textSize = 12f; setTextColor(Ui.TEXT_SECONDARY); setLineSpacing(dp(2).toFloat(), 1f); setPadding(0, dp(12), 0, 0)
        })
        content.addView(card)
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private fun refreshState() {
        val state = installedState
        val rel = if (metadataError == null) latest else null
        if (busy) {
            actionBtn.isEnabled = false; actionBtn.alpha = 0.55f; actionBtn.text = "请稍候…"
            secondaryBtn.isEnabled = false; secondaryBtn.alpha = 0.55f
            if (state != null) {
                secondaryBtn.visibility = View.VISIBLE; secondaryBtn.text = "在线操作进行中…"
                statusView.text = if (rel != null && !MagpieInstaller.isLatest(state, rel)) "已安装 · 正在更新至 ${rel.tag}…" else "已安装 · 正在在线处理…"
                statusView.setTextColor(Ui.BRAND)
            } else {
                secondaryBtn.visibility = View.GONE
                statusView.text = "未安装 · 正在在线安装…"
                statusView.setTextColor(Ui.BRAND)
            }
            noteView.text = notice ?: "正在连接 Magpie 官方更新源，请保持网络连接；当前配置服务不会被强制停止。"
            return
        }
        actionBtn.alpha = 1f
        secondaryBtn.alpha = 1f
        if (state != null) {
            actionBtn.text = "打开配置网页"; actionBtn.contentDescription = "打开 Magpie 本地配置网页"; actionBtn.isEnabled = true
            secondaryBtn.visibility = View.VISIBLE
            val updateAvailable = rel != null && !MagpieInstaller.isLatest(state, rel)
            when {
                checking -> {
                    statusView.text = "已安装 · 正在检查官方更新…"; statusView.setTextColor(Ui.BRAND)
                    secondaryBtn.text = "检查中…"; secondaryBtn.isEnabled = false; secondaryBtn.alpha = 0.55f
                }
                metadataError != null -> {
                    statusView.text = "已安装 · 检查更新失败（仍可打开配置网页）"; statusView.setTextColor(Ui.WARNING)
                    secondaryBtn.text = "重试检查更新"; secondaryBtn.isEnabled = true
                }
                updateAvailable && rel != null -> {
                    statusView.text = "已安装 · 可更新至 ${rel.tag}"; statusView.setTextColor(Ui.WARNING)
                    secondaryBtn.text = "更新至 ${rel.tag}"; secondaryBtn.isEnabled = true
                }
                rel != null -> {
                    statusView.text = "已安装 · 已是最新 ${rel.tag}"; statusView.setTextColor(Ui.SUCCESS)
                    secondaryBtn.text = "检查更新"; secondaryBtn.isEnabled = true
                }
                else -> {
                    statusView.text = "已安装 · 可使用配置网页"; statusView.setTextColor(Ui.BRAND)
                    secondaryBtn.text = "检查更新"; secondaryBtn.isEnabled = true
                }
            }
            noteView.text = notice ?: when {
                metadataError != null -> "检查官方更新失败：$metadataError。已安装的 Magpie 不受影响，可稍后重试检查更新。"
                updateAvailable && rel != null -> String.format(Locale.US, "发现官方新版本 %s（%.1f MiB）。点击更新后在线下载并校验；不中断当前运行中的旧进程，重启配置服务后使用新版。", rel.tag, mib(rel.sizeBytes))
                rel != null -> "当前文件 SHA-256 与官方最新版一致，无需重复下载。不会自动启动 Magpie。"
                checking -> "正在读取官方最新 Release 元数据，不下载二进制。"
                else -> "已安装，不会自动启动；点上方按钮才启动仅回环的 Magpie Web 并进入配置。"
            }
        } else {
            secondaryBtn.visibility = View.GONE; secondaryBtn.isEnabled = false
            when {
                checking -> {
                    statusView.text = "未安装 · 正在获取官方最新版本…"; statusView.setTextColor(Ui.BRAND)
                    actionBtn.text = "请稍候…"; actionBtn.isEnabled = false; actionBtn.alpha = 0.55f
                }
                metadataError != null -> {
                    statusView.text = "未安装 · 无法检查官方最新版"; statusView.setTextColor(Ui.WARNING)
                    actionBtn.text = "重试并在线安装"; actionBtn.isEnabled = true
                }
                rel != null -> {
                    statusView.text = "未安装 · 可在线安装 ${rel.tag}"; statusView.setTextColor(Ui.BRAND)
                    actionBtn.text = "在线安装 Magpie"; actionBtn.isEnabled = true
                }
                else -> {
                    statusView.text = "未安装 · 按需选择"; statusView.setTextColor(Ui.TEXT_PRIMARY)
                    actionBtn.text = "在线安装 Magpie"; actionBtn.isEnabled = true
                }
            }
            noteView.text = notice ?: when {
                metadataError != null -> "检查官方更新失败：$metadataError。Magpie 仍未安装；点上方按钮会重新检查并在线安装。"
                rel != null -> String.format(Locale.US, "将从 Magpie 官方更新源在线下载 %s（%.1f MiB）并校验大小与 SHA-256；不随 APK 携带二进制，不注册 DSH 插件。", rel.tag, mib(rel.sizeBytes))
                checking -> "正在读取官方最新 Release 元数据，不下载二进制。"
                else -> "不随首次安装写入环境；仅在主动点击后在线下载并校验官方 CLI。"
            }
        }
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
                result.onSuccess { latest = it; metadataError = null }
                    .onFailure { metadataError = MagpieOnlineClient.describeError(it) }
                refreshState()
            }
        }
    }

    private fun onPrimary() {
        if (busy || checking && installedState == null) return
        if (installedState != null) openConfig() else onlineAction()
    }

    private fun onSecondary() {
        if (busy || checking) return
        val state = installedState ?: return
        val rel = latest
        if (rel != null && metadataError == null && !MagpieInstaller.isLatest(state, rel)) {
            onlineAction()
        } else {
            checkLatest(force = true)
        }
    }

    private fun onlineAction() {
        if (busy) return
        val expectUpdate = installedState != null
        busy = true; checking = false; metadataError = null
        notice = if (expectUpdate) "正在检查官方更新版本…" else "正在获取官方最新 Release…"
        refreshState()
        val app = applicationContext
        thread(name = "magpie-online-install") {
            var target: MagpieRelease? = null
            var result = null as com.dsh.launcher.core.MagpieInstallResult?
            var failure: String? = null
            var lastProgressPost = 0L
            try {
                val rel = MagpieOnlineClient.latestRelease(force = true)
                target = rel
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    latest = rel; metadataError = null; lastCheckAt = SystemClock.elapsedRealtime()
                    notice = if (MagpieInstaller.isLatest(installedState, rel)) {
                        "官方最新版 ${rel.tag} 已安装，无需重复下载。"
                    } else {
                        String.format(Locale.US, "正在从 Magpie 官方更新源下载 %s（%.1f MiB）并校验…", rel.tag, mib(rel.sizeBytes))
                    }
                    refreshState()
                }
                result = MagpieInstaller.install(app, rel, onProgress = { done, total ->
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
                })
            } catch (t: Throwable) {
                failure = MagpieOnlineClient.describeError(t)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                installedState = MagpieInstaller.inspectInstalled(app)
                val res = result
                val rel = target
                if (res != null && rel != null) {
                    latest = rel; metadataError = null
                    notice = when (res.status) {
                        PreinstallStatus.INSTALLED -> if (expectUpdate) {
                            "${res.message}。正在运行的旧 Magpie 进程不会被强杀；重启配置服务后使用新版。"
                        } else {
                            "${res.message}。尚未启动；点击打开配置网页后开始本地服务。"
                        }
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
        if (busy) return
        busy = true; notice = "正在启动仅回环的 Magpie 配置服务…"; refreshState()
        val app = applicationContext
        thread(name = "magpie-config-open") {
            val result = MagpieWebLauncher.open(app)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                installedState = MagpieInstaller.inspectInstalled(app)
                if (result.isSuccess) {
                    notice = "本地 Magpie 配置服务已就绪。"
                    refreshState()
                    startActivity(Intent(this@SettingsActivity, MagpieConfigActivity::class.java))
                } else {
                    notice = "无法打开配置网页：" + (result.exceptionOrNull()?.message ?: "未知错误").take(180)
                    refreshState()
                }
            }
        }
    }

    companion object {
        private const val CHECK_TTL_MS = 60_000L
    }
}
