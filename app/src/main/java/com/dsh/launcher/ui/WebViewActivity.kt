package com.dsh.launcher.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import com.dsh.launcher.core.*
import com.dsh.launcher.overlay.*
import com.dsh.launcher.service.*
import com.dsh.launcher.tts.*
import com.dsh.launcher.ui.*
import com.dsh.launcher.ui.miuix.components.WebViewMiuixScreen
import com.dsh.launcher.ui.miuix.components.setMiuixContent

/**
 * 内嵌 dsh Web UI 的界面。
 * dsh 运行在 127.0.0.1:3080，通过本地明文 HTTP 访问。
 */
class WebViewActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    /** 主框架失败后阻止随后的 onPageFinished 把错误卡重新隐藏。 */
    private var mainFrameFailed = false
    private var webUi by mutableStateOf(WebViewUiState())

    /** codex://new?prompt=... 等 deep link 带入的指令，页面就绪后自动填入输入框。 */
    private var pendingPrompt: String? = null
    private var promptInjected = false

    /** 网页文件选择器的回调：只在选择器打开期间持有，取消、异常或销毁时必须归还 null 防止网页输入框卡死。 */
    private var fileChooserCallback: android.webkit.ValueCallback<Array<android.net.Uri>>? = null

    /** 系统返回正在询问页面的短窗口，防止连按把同一浮层关闭两次或穿透回启动器。 */
    private var backPending = false

    /**
     * dsh-web-mobile v3.4.x 的返回约定：可见抽屉/sheet/菜单由 Escape 关闭，
     * 占据主区的侧栏 panel 通过 pushState 让浏览器 history 承接返回。
     * 原生层不假定某个标记一定响应 Escape：记录本次最上层对象，派发后只复查它是否真的关闭；
     * 底层抽屉仍打开时，关闭其上的设置 sheet 也算本次返回已消费。
     */
    private val webBackScript = "(function(){\n  var w=window,d=document;\n  var visible=function(el){\n    if(!el||!el.isConnected)return false;\n    var s=w.getComputedStyle(el);\n    if(!s||s.display==='none'||s.visibility==='hidden'||s.visibility==='collapse'||parseFloat(s.opacity)===0)return false;\n    var r=el.getBoundingClientRect();\n    return r.width>0&&r.height>0&&r.right>0&&r.bottom>0&&r.left<w.innerWidth&&r.top<w.innerHeight;\n  };\n  var layers=[];\n  var push=function(el){if(visible(el)&&layers.indexOf(el)<0)layers.push(el);};\n  var add=function(sel){try{Array.prototype.forEach.call(d.querySelectorAll(sel),push);}catch(e){}};\n  add('[role=\"dialog\"]');add('[role=\"menu\"]');add('[aria-modal=\"true\"]');add('[data-mobile-nav=\"file-picker\"]');\n  var frame=d.querySelector('[data-mobile-nav=\"frame\"]');\n  var frameLayer=null,frameKind='';\n  if(frame&&frame.hasAttribute('data-sidebar-collapsed')===false){frameLayer=frame;frameKind='drawer';}\n  else if(frame&&frame.hasAttribute('data-mobile-nav-right-open')){frameLayer=frame;frameKind='right';}\n  var hasLayer=layers.length>0||!!frameLayer;\n  if(!hasLayer){w.__dshLauncherBackLayer=null;return 0;}\n  // 记录本次尝试关闭的最上层对象；复查看它是否真的关闭，而不是要求底下所有层一起消失。\n  var primary=layers.length?layers[layers.length-1]:frameLayer;\n  w.__dshLauncherBackLayer={el:primary,kind:layers.length?'element':frameKind};\n  var target=d.activeElement;\n  if(!target||target===d.body||target===d.documentElement)target=primary;\n  var ev=new KeyboardEvent('keydown',{key:'Escape',code:'Escape',keyCode:27,which:27,bubbles:true,cancelable:true});\n  try{target.dispatchEvent(ev);}catch(e){return 2;}\n  return 1;\n})()"

    /** 返回复查：本次尝试关闭的最上层对象是否仍可见；不要求同时检查其它底层。 */
    private val webBackOverlayScript = "(function(){\n  var w=window,b=w.__dshLauncherBackLayer;\n  if(!b)return false;\n  var el=b.el;\n  if(!el||!el.isConnected)return false;\n  if(b.kind==='drawer')return el.hasAttribute('data-sidebar-collapsed')===false;\n  if(b.kind==='right')return el.hasAttribute('data-mobile-nav-right-open');\n  var s=w.getComputedStyle(el);\n  if(!s||s.display==='none'||s.visibility==='hidden'||s.visibility==='collapse'||parseFloat(s.opacity)===0)return false;\n  var r=el.getBoundingClientRect();\n  return r.width>0&&r.height>0&&r.right>0&&r.bottom>0&&r.left<w.innerWidth&&r.top<w.innerHeight;\n})()"

    /**
     * 真机实测：上游 panel 的 pushState 已置 history.state.mobilePanelExit=true，但 WebView.canGoBack() 仍为 false。
     * 仅在页面明确标记了该历史条目时才调用 history.back()，并记录进入前的宿主子页返回控件签名。
     */
    private val webHistoryBackScript = "(function(){\n  var s=history.state;\n  if(!s||s.mobilePanelExit!==true)return 0;\n  var subpage=function(){\n    var c=document.querySelector(\"section[data-plugin-panel] button[class*=\\\"_moreBack\\\"],section[data-plugin-panel] [data-plugin-detail] button[class*=\\\"_crumb\\\"],section[data-plugin-panel] [data-plugin-item-detail] button[class*=\\\"_crumb\\\"],section[data-plugin-panel] [data-plugin-row-detail] button[class*=\\\"_crumb\\\"]\");\n    return c?(String(c.className)+'|'+(c.innerText||c.textContent||'').trim()):'';\n  };\n  window.__dshLauncherHistoryBackSig=subpage();\n  try{history.back();return 1;}catch(e){return 0;}\n})()"

    /** 历史回退复查：marker 清除（退出 panel）或子页返回控件签名变化（上移一级）才算消费；约 100ms 一次。 */
    private val webHistoryBackStateScript = "(function(){\n  var before=window.__dshLauncherHistoryBackSig;\n  if(typeof before!=='string')return false;\n  var s=history.state;\n  if(s&&s.mobilePanelExit===true){\n  var subpage=function(){\n    var c=document.querySelector(\"section[data-plugin-panel] button[class*=\\\"_moreBack\\\"],section[data-plugin-panel] [data-plugin-detail] button[class*=\\\"_crumb\\\"],section[data-plugin-panel] [data-plugin-item-detail] button[class*=\\\"_crumb\\\"],section[data-plugin-panel] [data-plugin-row-detail] button[class*=\\\"_crumb\\\"]\");\n    return c?(String(c.className)+'|'+(c.innerText||c.textContent||'').trim()):'';\n  };\n    if(subpage()===before)return true;\n  }\n  window.__dshLauncherHistoryBackSig=null;\n  return false;\n})()"


    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingPrompt = intent?.data?.getQueryParameter("prompt")

        webView = WebView(this).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            visibility = View.VISIBLE
            // AndroidView 以子 View 的 LayoutParams 决定测量方式：缺省 wrap_content 会让
            // WebView 进入 wrap-content 高度模式，html/body 的 height:100% 退化成 0，
            // 页面被 overflow:hidden 裁掉后只剩空白。必须显式撑满父容器。
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        setMiuixContent {
            WebViewMiuixScreen(
                webView = webView,
                state = webUi,
                onRetry = {
                    beginLoading()
                    webView.loadUrl(DshFlow.webEntryUrl(this@WebViewActivity))
                },
                onBack = { finish() },
            )
        }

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
                        webUi = webUi.copy(progressVisible = false)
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
                com.dsh.launcher.ui.miuix.components.MiuixFeedback.show("页面渲染已中断，正在重新加载…")
                window.decorView.post { if (!isFinishing && !isDestroyed) recreate() }
                return true
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (!mainFrameFailed) webUi = webUi.copy(progress = newProgress, progressVisible = true)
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
                    com.dsh.launcher.ui.miuix.components.MiuixFeedback.show("没有可用的文件选择器")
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

    /** 先让升级后的移动前端消费返回：可见浮层走 Escape，panel 由 WebView 消耗自身 history。 */
    // Android View 仅是 WebView 的宿主；加载/错误/进度全部由 ui state 驱动。
    private fun beginLoading() {
        mainFrameFailed = false
        webUi = WebViewUiState(loadingVisible = true, errorVisible = false, progressVisible = true, progress = 0)
    }

    private fun hideLoading() {
        if (webUi.loadingVisible) webUi = webUi.copy(loadingVisible = false)
    }

    private fun showLoadError() {
        mainFrameFailed = true
        webUi = webUi.copy(loadingVisible = false, errorVisible = true, progressVisible = false)
    }

    private fun returnToLauncher() {
        // 直接结束整个任务会让用户回桌面；显式把启动器带到栈顶并刷新运行状态，
        // 既避免连按返回像卡住，也保留控制台/停止等入口。
        runCatching {
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_RETURN_FROM_WEB, true)
            })
        }
        finish()
    }

    /** 无可见浮层时离开网页：普通 WebView 历史优先，系统尚未识别 pushState 时由页面消费 mobilePanelExit。 */
    private fun finishPageBack() {
        if (webView.canGoBack()) {
            backPending = false
            webView.goBack()
            return
        }
        val asked = runCatching {
            webView.evaluateJavascript(webHistoryBackScript) { raw ->
                if (isFinishing || isDestroyed) { backPending = false; return@evaluateJavascript }
                if (raw == "1") {
                    webView.postDelayed({ verifyPageHistoryBack(19) }, 100L)
                } else {
                    backPending = false
                    leavePage()
                }
            }
        }.isSuccess
        if (!asked) { backPending = false; leavePage() }
    }

    /** 无可消费的页面历史时才离开 WebView 回启动器。 */
    private fun leavePage() {
        if (webView.canGoBack()) webView.goBack() else returnToLauncher()
    }

    /** 页面 history.back() 后复查：标记清除或子页控件签名变化即消费成功；超时才按原生能力兜底。 */
    private fun verifyPageHistoryBack(checksLeft: Int) {
        if (isFinishing || isDestroyed) { backPending = false; return }
        val asked = runCatching {
            webView.evaluateJavascript(webHistoryBackStateScript) { raw ->
                if (isFinishing || isDestroyed) { backPending = false; return@evaluateJavascript }
                if (raw == "true") {
                    if (checksLeft > 0) {
                        webView.postDelayed({ verifyPageHistoryBack(checksLeft - 1) }, 100L)
                    } else {
                        backPending = false
                        leavePage()
                    }
                } else {
                    backPending = false
                }
            }
        }.isSuccess
        if (!asked) { backPending = false; leavePage() }
    }

    /** Escape 派发后最多复查 4 次（约 650ms），只在本次目标浮层实际消失时消费返回。 */
    private fun verifyOverlayClosed(checksLeft: Int) {
        if (isFinishing || isDestroyed) { backPending = false; return }
        val asked = runCatching {
            webView.evaluateJavascript(webBackOverlayScript) { raw ->
                if (isFinishing || isDestroyed) { backPending = false; return@evaluateJavascript }
                if (raw == "false") {
                    backPending = false
                } else if (checksLeft > 0) {
                    webView.postDelayed({ verifyOverlayClosed(checksLeft - 1) }, 150L)
                } else {
                    finishPageBack()
                }
            }
        }.isSuccess
        if (!asked) finishPageBack()
    }

    override fun onBackPressed() {
        if (backPending) return
        backPending = true
        val asked = runCatching {
            webView.evaluateJavascript(webBackScript) { raw ->
                if (isFinishing || isDestroyed) { backPending = false; return@evaluateJavascript }
                when (raw) {
                    "1" -> webView.postDelayed({ verifyOverlayClosed(3) }, 200L)
                    "0" -> finishPageBack()
                    else -> finishPageBack()
                }
            }
        }.isSuccess
        if (!asked) {
            finishPageBack()
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        // singleTask 复用实例：再次点 codex:// 链接时更新待注入指令
        intent.data?.getQueryParameter("prompt")?.let {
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
                com.dsh.launcher.ui.miuix.components.MiuixFeedback.show("已填入指令，确认后发送即可")
            } else {
                // 兜底：找不到输入框就复制到剪贴板，用户手动粘贴
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("prompt", prompt))
                com.dsh.launcher.ui.miuix.components.MiuixFeedback.show("指令已复制，请在输入框粘贴")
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
