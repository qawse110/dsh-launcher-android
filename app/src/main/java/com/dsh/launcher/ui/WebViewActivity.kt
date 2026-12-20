package com.dsh.launcher.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.color.DynamicColors
import com.dsh.launcher.core.*
import com.dsh.launcher.overlay.*
import com.dsh.launcher.service.*
import com.dsh.launcher.tts.*
import com.dsh.launcher.ui.*
import com.dsh.launcher.R

/**
 * 内嵌 dsh Web UI 的界面。
 * dsh 运行在 127.0.0.1:3080，通过本地明文 HTTP 访问。
 */
class WebViewActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var errorView: LinearLayout
    /** 主框架失败后阻止随后的 onPageFinished 把错误卡重新隐藏。 */
    private var mainFrameFailed = false

    /** codex://new?prompt=... 等 deep link 带入的指令，页面就绪后自动填入输入框。 */
    private var pendingPrompt: String? = null
    private var promptInjected = false

    /** 网页文件选择器的回调：只在选择器打开期间持有，取消、异常或销毁时必须归还 null 防止网页输入框卡死。 */
    private var fileChooserCallback: android.webkit.ValueCallback<Array<android.net.Uri>>? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        Ui.applyDynamicColors(this)
        pendingPrompt = intent?.data?.getQueryParameter("prompt")

        webView = WebView(this).apply { setBackgroundColor(Ui.BG) }
        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }

        // 顶部细进度条（真实页面加载进度）；加载阶段另有居中的品牌化覆盖层，避免黑屏等待。
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(Ui.BRAND)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3), Gravity.TOP)
        }

        root.addView(webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val loadingView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Ui.BG)
            isClickable = true // 加载遮罩拦截触摸，避免误点尚未就绪的页面
        }
        loadingView.addView(Ui.brandMark(this, "D"), LinearLayout.LayoutParams(dp(52), dp(52)))
        loadingView.addView(ProgressBar(this).apply {
            indeterminateTintList = ColorStateList.valueOf(Ui.BRAND)
        }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { topMargin = dp(22) })
        loadingView.addView(TextView(this).apply {
            text = "正在连接本地工作台…"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT_PRIMARY)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        loadingView.addView(TextView(this).apply {
            text = "首次加载可能需要几秒，请稍候"
            textSize = 12.5f
            setTextColor(Ui.TEXT_MUTED)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(7) })
        root.addView(loadingView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // 离线/启动失败兜底：与主界面一致的圆角、间距、图标与文案层级。
        errorView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Ui.BG)
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = View.GONE
            isClickable = true
        }
        val errCard = Ui.card(this, radiusDp = 24, background = Ui.SURFACE_CONTAINER_HIGH,
            stroke = Ui.withAlpha(Ui.OUTLINE, 0xAA), elevationDp = 0f).apply {
            setContentPadding(dp(22), dp(26), dp(22), dp(22))
        }
        val errCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val errBadge = FrameLayout(this).apply {
            background = Ui.rounded(this@WebViewActivity, Ui.withAlpha(Ui.WARNING, 0x1F), 16, Ui.withAlpha(Ui.WARNING, 0x55))
        }
        errBadge.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_ux_update)
            imageTintList = ColorStateList.valueOf(Ui.WARNING)
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
        errCol.addView(errBadge, LinearLayout.LayoutParams(dp(52), dp(52)))
        errCol.addView(TextView(this).apply {
            text = "暂时无法连接"
            textSize = 21f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT_PRIMARY)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        errCol.addView(TextView(this).apply {
            text = "本地服务可能还在启动、已停止，或端口被另一个应用占用。你的文件与会话仍安全保存在本机。"
            textSize = 14f
            setTextColor(Ui.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            setLineSpacing(dp(3).toFloat(), 1f)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(9) })
        val retry = Ui.button(this, "重新连接", {}, filled = true).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            cornerRadius = dp(18)
        }
        errCol.addView(retry, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(22) })
        val backToLauncher = Ui.button(this, "返回启动器", { finish() }, filled = false).apply {
            textSize = 14f
            cornerRadius = dp(16)
            backgroundTintList = ColorStateList.valueOf(Ui.SURFACE_INPUT)
            setTextColor(Ui.TEXT_PRIMARY)
        }
        errCol.addView(backToLauncher, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(10) })
        errCard.addView(errCol, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        errorView.addView(errCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(errorView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(progressBar)

        fun beginLoading() {
            mainFrameFailed = false
            errorView.visibility = View.GONE
            webView.visibility = View.VISIBLE
            loadingView.animate().cancel()
            loadingView.alpha = 1f
            loadingView.visibility = View.VISIBLE
            progressBar.visibility = View.VISIBLE
        }
        fun hideLoading() {
            if (loadingView.visibility != View.VISIBLE) return
            loadingView.animate().cancel()
            loadingView.animate().alpha(0f).setDuration(180L).withEndAction {
                loadingView.visibility = View.GONE
                loadingView.alpha = 1f
            }.start()
        }
        fun showLoadError() {
            mainFrameFailed = true
            loadingView.animate().cancel()
            loadingView.alpha = 1f
            loadingView.visibility = View.GONE
            progressBar.visibility = View.GONE
            webView.visibility = View.GONE
            errorView.visibility = View.VISIBLE
        }
        retry.setOnClickListener {
            beginLoading()
            // 重新从 token 入口换取 cookie：服务重启后旧会话可能失效，单纯 reload 会卡在 401。
            // 令牌只交给 WebView 加载，不进入界面文案。
            webView.loadUrl(DshFlow.webEntryUrl(this))
        }

        setContentView(root)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                beginLoading()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (mainFrameFailed) return
                // 入口令牌无效或端口被其他应用占用时，dsh 会返回 401 英文纯文本页而不是 JS 应用。
                // 仅识别该认证提示并切换到启动器自己的可重试错误卡，不把它当作正常加载完成。
                view?.evaluateJavascript("(document.body && document.body.innerText || '').slice(0, 400)") { raw ->
                    if (mainFrameFailed || isFinishing || isDestroyed) return@evaluateJavascript
                    val text = raw ?: return@evaluateJavascript
                    if (text.contains("authentication required", ignoreCase = true) || text.contains("reopen the URL printed by dsh web", ignoreCase = true)) {
                        showLoadError()
                    } else {
                        progressBar.visibility = View.GONE
                        hideLoading()
                        maybeInjectPrompt()
                        injectComposerLayoutFix()
                    }
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) showLoadError()
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                // 401 是 0.3 的认证挑战，交给 WebView 正常换 cookie；只有主文档 5xx 才是服务故障。
                if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 0) >= 500) {
                    showLoadError()
                }
            }

            /**
             * 老设备或低内存时 WebView 渲染进程可能被系统回收。接管异常并重建页面，
             * 避免整个启动器崩溃；只重建当前 Activity，不改动 dsh 服务与用户数据。
             */
            override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                android.util.Log.w("WebViewActivity", "renderer gone, crashed=" + detail?.didCrash())
                if (isFinishing || isDestroyed) return true
                android.widget.Toast.makeText(this@WebViewActivity, "页面渲染已中断，正在重新加载…", android.widget.Toast.LENGTH_SHORT).show()
                window.decorView.post { if (!isFinishing && !isDestroyed) recreate() }
                return true
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (!mainFrameFailed) progressBar.progress = newProgress
            }

            /** 把 WebUI 的附件/图片等文件输入接到系统选择器；支持单选、多选与取消。 */
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: android.webkit.ValueCallback<Array<android.net.Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                // 若上一次选择器未正常回收，先以取消结束旧请求，避免两个输入框互相覆盖。
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback ?: return false
                val intent = runCatching { fileChooserParams?.createIntent() }.getOrNull()
                    ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
                    }
                return try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent.createChooser(intent, "选择要上传的文件"), REQ_FILE_CHOOSER)
                    true
                } catch (t: Throwable) {
                    android.util.Log.w("WebViewActivity", "file chooser unavailable", t)
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = null
                    android.widget.Toast.makeText(this@WebViewActivity, "没有可用的文件选择器", android.widget.Toast.LENGTH_SHORT).show()
                    false
                }
            }
        }

        // 0.3 的 Web 入口需要进程级 token，首次访问用它换取持久 cookie；令牌不进入任何界面文案。
        webView.loadUrl(com.dsh.launcher.core.DshFlow.webEntryUrl(this))
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_FILE_CHOOSER) {
            val callback = fileChooserCallback
            fileChooserCallback = null
            val result = if (resultCode == RESULT_OK) {
                runCatching { WebChromeClient.FileChooserParams.parseResult(resultCode, data) }.getOrNull()
            } else null
            callback?.onReceiveValue(result)
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onDestroy() {
        // 未完成的选择请求必须显式取消，否则 Web 页面的 file input 会一直等待 change 事件。
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        super.onDestroy()
    }

    override fun onBackPressed() {
        // dsh WebUI 是 SPA，浏览器级回退没有意义；但直接结束整个任务会让用户回桌面。
        // 显式把现有启动器带到栈顶并刷新运行状态，既避免连按返回像卡住，也保留控制台/停止等入口。
        runCatching {
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_RETURN_FROM_WEB, true)
            })
        }
        finish()
    }

    override fun onNewIntent(intent: android.content.Intent?) {
        super.onNewIntent(intent)
        // singleTask 复用实例：再次点 codex:// 链接时更新待注入指令
        intent?.data?.getQueryParameter("prompt")?.let {
            pendingPrompt = it
            promptInjected = false
            maybeInjectPrompt()
        }
    }

    /** 页面就绪后把 deep link 的 prompt 填入 WebUI 输入框（SPA 渲染延迟 1.2s 再试）。 */
    private fun maybeInjectPrompt() {
        val prompt = pendingPrompt?.takeIf { it.isNotBlank() } ?: return
        if (promptInjected) return
        webView.postDelayed({
            if (promptInjected || isFinishing) return@postDelayed
            promptInjected = true
            injectPrompt(prompt)
        }, 1_200L)
    }

    private fun injectPrompt(prompt: String) {
        val json = org.json.JSONObject.quote(prompt)
        val js = """
            (function(){
              var p = $json;
              var ta = document.querySelector('textarea');
              if (ta) {
                var setter = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value').set;
                setter.call(ta, p);
                ta.dispatchEvent(new Event('input', {bubbles: true}));
                ta.focus();
                return 'ok';
              }
              var ce = document.querySelector('[contenteditable="true"]');
              if (ce) {
                ce.focus();
                document.execCommand('insertText', false, p);
                return 'ok';
              }
              return 'miss';
            })();
        """.trimIndent()
        webView.evaluateJavascript(js) { result ->
            if (result?.contains("ok") == true) {
                android.widget.Toast.makeText(this, "已填入指令，确认后发送即可", android.widget.Toast.LENGTH_SHORT).show()
            } else {
                // 兜底：找不到输入框就复制到剪贴板，用户手动粘贴
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("prompt", prompt))
                android.widget.Toast.makeText(this, "指令已复制，请在输入框粘贴", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * WebUI 输入框下方控件行的布局修复（上游 dsh 的样式问题，本地注入规避）：
     * 模型名 / 思考强度过长时模型座位变宽，把这一行挤到换行（该行是
     * flex-wrap:wrap + space-between），左侧控件因此被顶到上一行。
     * 上游 CSS 中「思考强度」是 flex:none（永不压缩），只有模型名在省略，
     * 所以光省略模型名压不掉整行宽度。
     *
     * 不依赖构建哈希类名（每次发版都会变）：改用结构特征定位——
     * button[aria-haspopup="menu"] 且有 >=2 个直接子 span（模型名 + 思考强度）。
     * 注入后由 MutationObserver + resize 自维持，SPA 重渲染后自动重贴。
     */
    private fun injectComposerLayoutFix() {
        val js = """
            (function(){
              if (window.__dshComposerFix) return 'skip';
              window.__dshComposerFix = true;

              function findModelTrigger(){
                var btns = document.querySelectorAll('button[aria-haspopup="menu"]');
                var fallback = null;
                for (var i = 0; i < btns.length; i++) {
                  var b = btns[i];
                  var spans = b.querySelectorAll(':scope > span');
                  if (spans.length < 2) continue;      // 模型名 + 思考强度
                  var title = b.getAttribute('title') || '';
                  if (title !== '') return b;           // 模型触发器带 title=模型名
                  if (!fallback) fallback = b;
                }
                return fallback;
              }
              function findWrapRow(t){
                var row = t.parentElement;
                while (row && row !== document.body) {
                  var cs = getComputedStyle(row);
                  if (cs.display === 'flex' && cs.flexWrap === 'wrap') return row;
                  row = row.parentElement;
                }
                return null;
              }
              function fix(){
                var t = findModelTrigger();
                if (!t) return false;
                var row = findWrapRow(t);
                // 去重键带上文案：切换模型/思考强度后文案变化也能重新评估
                var cap = 'min(190px,36cqw)';
                var key = cap + '|' + (t.textContent || '');
                if (t.__dshCap === key && (!row || row.style.flexWrap === 'nowrap')) return true;
                t.__dshCap = key;

                if (row) {
                  row.style.flexWrap = 'nowrap';
                  for (var r = 0; r < row.children.length; r++) {
                    var c = row.children[r];
                    if (c.style) { c.style.minWidth = '0'; c.style.flexShrink = '1'; }
                  }
                }
                t.style.maxWidth = cap;
                t.style.minWidth = '0';
                t.style.flexShrink = '1';
                var spans = t.querySelectorAll(':scope > span');
                for (var i = 0; i < spans.length; i++) {
                  var s = spans[i];
                  s.style.minWidth = '0';
                  s.style.overflow = 'hidden';
                  s.style.textOverflow = 'ellipsis';
                  s.style.whiteSpace = 'nowrap';
                  if (i > 0) s.style.flex = '0 1 auto';
                }
                if (spans.length > 1) {
                  spans[1].style.display = '';
                  if (t.scrollWidth > t.clientWidth + 2) spans[1].style.display = 'none';
                }
                return true;
              }
              var timer = null;
              function schedule(){
                if (timer) clearTimeout(timer);
                timer = setTimeout(fix, 60);
              }
              fix();
              setTimeout(fix, 800);
              new MutationObserver(schedule).observe(document.body, {childList:true, subtree:true});
              window.addEventListener('resize', schedule);
              return 'ok';
            })();
        """.trimIndent()
        webView.evaluateJavascript(js) { }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val TARGET_URL = "http://127.0.0.1:" + com.dsh.launcher.core.DshFlow.WEB_PORT
        private const val REQ_FILE_CHOOSER = 4501
    }
}
