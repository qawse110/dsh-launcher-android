package com.dsh.launcher.ui

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebStorage
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dsh.launcher.R
import com.dsh.launcher.core.MagpieWebLauncher
import com.dsh.launcher.ui.miuix.components.MagpieConfigMiuixScreen
import com.dsh.launcher.ui.miuix.components.setMiuixContent
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.DynamicColors

/** 内置 Magpie 配置页：地址只从同进程内存会话读取，不经 Intent extra、不写日志；WebView 会话数据由离开时的 origin 清理。 */
class MagpieConfigActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var errorBox: View
    private lateinit var errorText: TextView
    private var origin: String? = null
    private var errorMessage by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        Ui.applyDynamicColors(this)
        web = WebView(this)
        configureWeb()
        setMiuixContent {
            MagpieConfigMiuixScreen(
                web = web, error = errorMessage, onBack = { finish() }, onRetry = { loadConfig() },
            )
        }
        loadConfig()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG) }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(8), dp(18), dp(4)) }
        val back = MaterialButton(this).apply {
            text = "返回"; isAllCaps = false; minWidth = 0; minHeight = dp(48); textSize = 13.5f; setTextColor(Ui.TEXT_SECONDARY)
            backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.TRANSPARENT); insetTop = 0; insetBottom = 0
            setPadding(dp(8), 0, dp(10), 0); setIconResource(R.drawable.ic_ux_back); iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START; iconPadding = dp(6)
            iconTint = android.content.res.ColorStateList.valueOf(Ui.TEXT_SECONDARY); contentDescription = "返回启动器设置"; setOnClickListener { finish() }
        }
        top.addView(back, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))
        top.addView(TextView(this).apply { text = "Magpie 配置"; textSize = 20f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Ui.TEXT_PRIMARY) })
        root.addView(top)
        root.addView(TextView(this).apply { text = "本地回环服务 · 仅从本机配置"; textSize = 12f; setTextColor(Ui.TEXT_SECONDARY); setPadding(dp(22), 0, dp(22), dp(6)) })
        val frame = FrameLayout(this)
        web = WebView(this)
        configureWeb()
        frame.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(24), dp(24), dp(24), dp(24)); setBackgroundColor(Ui.BG) }
        box.addView(TextView(this).apply { text = "无法显示 Magpie 配置页"; textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Ui.TEXT_PRIMARY); gravity = Gravity.CENTER } )
        errorText = TextView(this).apply { textSize = 13.5f; setTextColor(Ui.TEXT_SECONDARY); gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(16)) }
        box.addView(errorText)
        box.addView(Ui.button(this, "重试", { loadConfig() }, filled = true).apply { contentDescription = "重试加载 Magpie 配置页" })
        errorBox = box; errorBox.visibility = View.GONE
        frame.addView(errorBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWeb() {
        web.setBackgroundColor(Ui.BG)
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.setSupportZoom(false)
        s.builtInZoomControls = false
        s.mediaPlaybackRequiresUserGesture = true
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                return !(u.scheme == "http" && (u.host == "127.0.0.1" || u.host == "localhost"))
            }
            override fun onPageFinished(view: WebView, url: String?) {
                errorMessage = null
            }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) showError("请返回设置重试启动。原因：" + error.description)
            }
        }
    }

    private fun loadConfig() {
        val url = MagpieWebLauncher.currentUrl()
        if (url == null) { showError("Magpie 本地服务未运行或本次会话已结束，请返回设置重新打开。"); return }
        origin = Uri.parse(url).let { "http://${it.host}:${it.port}" }
        errorMessage = null
        web.loadUrl(url)
    }

    private fun showError(message: String) {
        web.stopLoading()
        errorMessage = message.take(240)
    }

    @Deprecated("Use OnBackPressedDispatcher when available")
    override fun onBackPressed() {
        if (::web.isInitialized && errorMessage == null && web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    /**
     * 离开配置页时尝试清除本轮回环 origin 的登录 Cookie、DOM Storage、历史/缓存。
     * Cookie 串只在内存解析名称，绝不记录；DSH 的 3080 等其他 origin 数据不清除。
     */
    private fun clearEphemeralSession() {
        val o = origin ?: return
        try {
            val cm = CookieManager.getInstance()
            val current = cm.getCookie(o + "/")
            if (!current.isNullOrBlank()) {
                for (part in current.split(';')) {
                    val name = part.substringBefore('=').trim()
                    if (name.matches(Regex("[A-Za-z0-9_~\\-]+"))) cm.setCookie(o + "/", "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/")
                }
            }
            cm.flush()
        } catch (_: Throwable) {
            // 清理失败不影响原生返回；运行时 key 仅本轮有效，下一轮会换新 key。
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WebStorage.getInstance().deleteOrigin(o)
            }
        } catch (_: Throwable) {}
        try {
            web.clearHistory(); web.clearCache(true); web.clearFormData(); web.clearSslPreferences()
        } catch (_: Throwable) {}
    }

    override fun onDestroy() {
        if (::web.isInitialized) {
            clearEphemeralSession()
            web.stopLoading(); web.webChromeClient = null; web.webViewClient = WebViewClient(); web.removeAllViews(); web.destroy()
        }
        super.onDestroy()
    }
}
