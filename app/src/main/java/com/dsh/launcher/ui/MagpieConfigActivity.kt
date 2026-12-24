package com.dsh.launcher.ui

import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebStorage
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import com.dsh.launcher.core.MagpieWebLauncher
import com.dsh.launcher.ui.miuix.components.MagpieConfigMiuixScreen
import com.dsh.launcher.ui.miuix.components.setMiuixContent

/** 内置 Magpie 配置页：地址只从同进程内存会话读取，不经 Intent extra、不写日志；WebView 会话数据由离开时的 origin 清理。 */
class MagpieConfigActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private var origin: String? = null
    private var errorMessage by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        // 与 WebViewActivity 相同：Compose AndroidView 需要 MATCH_PARENT，否则网页 100% 高度会塌成 0。
        web.layoutParams = android.view.ViewGroup.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
        )
        configureWeb()
        setMiuixContent {
            MagpieConfigMiuixScreen(
                web = web, error = errorMessage, onBack = { finish() }, onRetry = { loadConfig() },
            )
        }
        loadConfig()
    }

    private fun configureWeb() {
        web.setBackgroundColor(android.graphics.Color.TRANSPARENT)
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
