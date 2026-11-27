package com.agymac.agyremote.webview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 持久化持有 WebView 实例，与 Compose/Activity 生命周期解耦，避免旋转屏幕、键盘弹出或切后台导致重载。
 */
class RemoteWebViewHolder(
    private val appContext: Context,
    private val onPageTitleChanged: (String) -> Unit,
    private val onUrlChanged: (String) -> Unit,
    private val onProgressChanged: (Int) -> Unit,
    private val onDiagnosticLog: (String) -> Unit,
    private val onDownloadRequested: (url: String, userAgent: String, contentDisposition: String, mimeType: String) -> Unit,
    private val onBase64Download: (base64Data: String, fileName: String, mimeType: String) -> Unit,
    private val onShowFileChooserRequested: (ValueCallback<Array<Uri>>, WebChromeClient.FileChooserParams?) -> Boolean
) {

    val webView: WebView = createConfiguredWebView(appContext.applicationContext)

    private var hasLoadedInitialUrl = false
    private var mainFrameRetryCount = 0
    private var lastLoadProgress = 100
    @Volatile
    var needsRecoveryReload: Boolean = false
        private set

    private val stallWatchdogRunnable = Runnable {
        if (lastLoadProgress < 80 && mainFrameRetryCount < MAX_AUTO_RETRIES) {
            mainFrameRetryCount++
            emitLog("WATCHDOG", "首包加载超时（进度 $lastLoadProgress%），强制打断死连接并重连 ($mainFrameRetryCount/$MAX_AUTO_RETRIES)")
            webView.stopLoading()
            webView.reload()
        }
    }

    private val connectingWatchdogRunnable = Runnable {
        webView.evaluateJavascript(
            "(function(){ var t = (document.body && document.body.innerText) ? document.body.innerText : ''; return t.indexOf('Connecting to instance') >= 0 && t.length < 200; })()"
        ) { result ->
            if (result == "true" && mainFrameRetryCount < MAX_AUTO_RETRIES) {
                mainFrameRetryCount++
                emitLog("WATCHDOG", "卡在 Connecting to instance 超过 14 秒，自动重连 ($mainFrameRetryCount/$MAX_AUTO_RETRIES)")
                webView.stopLoading()
                webView.reload()
            }
        }
    }

    fun getEnvironmentSummary(): String {
        val pkg = WebViewCompat.getCurrentWebViewPackage(appContext)
        val webViewInfo = if (pkg != null) "${pkg.packageName} (${pkg.versionName})" else "unknown"
        return buildString {
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("WebView: $webViewInfo")
            appendLine("UA: ${webView.settings.userAgentString}")
            append("CurrentURL: ${webView.url ?: "none"}")
        }
    }

    private fun emitLog(tag: String, message: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        onDiagnosticLog("[$ts][$tag] $message")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createConfiguredWebView(context: Context): WebView {
        return WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            // 禁止过度滚动回弹，避免误触发网页下拉刷新
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = true
            isHorizontalScrollBarEnabled = false

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(false)
                useWideViewPort = true
                loadWithOverviewMode = true
                cacheMode = WebSettings.LOAD_DEFAULT
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

                // 清理默认 UA 中的 "; wv" 标记，伪装为标准 Chrome Mobile UA 以降低 Google 登录拦截率
                val cleanedUa = userAgentString
                    .replace("; wv)", ")")
                    .replace("Version/4.0 ", "")
                userAgentString = cleanedUa
            }

            val webViewInstance = this
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(webViewInstance, true)
            }

            addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun saveBase64File(base64Data: String, fileName: String, mimeType: String) {
                        onBase64Download(base64Data, fileName, mimeType)
                    }
                },
                "AgyDownloadBridge"
            )

            setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                val guessedName = URLUtil.guessFileName(url, contentDisposition, mimeType)
                when {
                    url.startsWith("http://") || url.startsWith("https://") -> {
                        onDownloadRequested(url, userAgent, contentDisposition, mimeType)
                    }
                    url.startsWith("blob:") -> {
                        val js = """
                            (function() {
                                fetch(${JSONObject.quote(url)})
                                    .then(function(r) { return r.blob(); })
                                    .then(function(blob) {
                                        var reader = new FileReader();
                                        reader.onloadend = function() {
                                            var res = reader.result || '';
                                            var idx = res.indexOf(',');
                                            var b64 = idx >= 0 ? res.substring(idx + 1) : res;
                                            window.AgyDownloadBridge.saveBase64File(b64, ${JSONObject.quote(guessedName)}, blob.type || ${JSONObject.quote(mimeType)});
                                        };
                                        reader.readAsDataURL(blob);
                                    });
                            })();
                        """.trimIndent()
                        evaluateJavascript(js, null)
                    }
                    url.startsWith("data:") -> {
                        val idx = url.indexOf(',')
                        if (idx >= 0) {
                            onBase64Download(url.substring(idx + 1), guessedName, mimeType)
                        }
                    }
                }
            }

            // 仅对主站注入轻量 CSS，彻底隐藏左上角 Skip to main content，不干扰 iframe 和网页自身的重连机制
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(
                    this,
                    HIDE_SKIP_LINK_SCRIPT,
                    setOf("https://antigravity.google.com")
                )
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val targetUrl = request?.url?.toString().orEmpty()
                    val currentUrl = view?.url.orEmpty()
                    // 防止切回前台时误触 Skip to main content 导致从实例子路径跳回根路径 #main-content 触发重连
                    if (targetUrl.endsWith("#main-content") && currentUrl.isNotBlank() && !currentUrl.endsWith("#main-content")) {
                        return true
                    }
                    // Google Drive 下载/预览链接直接跳转外部浏览器（避免 WebView 下载成 .bin 且支持直接安装 APK）
                    if (targetUrl.startsWith("https://drive.google.com/") || targetUrl.startsWith("https://drive.usercontent.google.com/")) {
                        onDownloadRequested(targetUrl, settings.userAgentString, "", "")
                        return true
                    }
                    // 全部在当前 WebView 内加载，保持单容器体验（包括 OAuth 重定向）
                    return false
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    lastLoadProgress = 10
                    url?.let(onUrlChanged)
                    view?.removeCallbacks(stallWatchdogRunnable)
                    view?.removeCallbacks(connectingWatchdogRunnable)
                    view?.postDelayed(stallWatchdogRunnable, 10_000L)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    lastLoadProgress = 100
                    needsRecoveryReload = false
                    view?.removeCallbacks(stallWatchdogRunnable)
                    view?.removeCallbacks(connectingWatchdogRunnable)
                    // 页面加载完后检查 25 秒内是否仍卡死在 Connecting to instance（避免 14 秒过早打断正常慢网握手）
                    if (url?.contains("antigravity.google.com") == true) {
                        view?.postDelayed(connectingWatchdogRunnable, 25_000L)
                    } else {
                        mainFrameRetryCount = 0
                    }
                    url?.let(onUrlChanged)
                    CookieManager.getInstance().flush()
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    val reqUrl = request?.url?.toString().orEmpty()
                    val desc = error?.description?.toString().orEmpty()
                    val code = error?.errorCode ?: -1
                    val isMain = request?.isForMainFrame == true
                    val mainFlag = if (isMain) "MAIN" else "SUB"
                    emitLog("NET_ERR/$mainFlag", "code=$code $desc | $reqUrl")

                    // 主页面遇到代理/5G 瞬断（如 ERR_CONNECTION_CLOSED）激进退避重连，避免卡白屏
                    if (isMain) {
                        needsRecoveryReload = true
                        view?.removeCallbacks(stallWatchdogRunnable)
                        if (mainFrameRetryCount < MAX_AUTO_RETRIES) {
                            mainFrameRetryCount++
                            val delayMs = when (mainFrameRetryCount) {
                                1 -> 800L
                                2 -> 1500L
                                3 -> 2500L
                                else -> 4000L
                            }
                            emitLog("AUTO_RETRY", "第 $mainFrameRetryCount/$MAX_AUTO_RETRIES 次自动重连 (${delayMs}ms)...")
                            view?.postDelayed({
                                view.stopLoading()
                                view.reload()
                            }, delayMs)
                        }
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?
                ) {
                    super.onReceivedHttpError(view, request, errorResponse)
                    val status = errorResponse?.statusCode ?: -1
                    val reqUrl = request?.url?.toString().orEmpty()
                    val mainFlag = if (request?.isForMainFrame == true) "MAIN" else "SUB"
                    emitLog("HTTP_$status/$mainFlag", reqUrl)
                }

                override fun onReceivedSslError(
                    view: WebView?,
                    handler: SslErrorHandler?,
                    error: SslError?
                ) {
                    emitLog("SSL_ERR", "primaryError=${error?.primaryError} | ${error?.url}")
                    super.onReceivedSslError(view, handler, error)
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    super.onProgressChanged(view, newProgress)
                    lastLoadProgress = newProgress
                    if (newProgress >= 80) {
                        view?.removeCallbacks(stallWatchdogRunnable)
                    }
                    onProgressChanged(newProgress)
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    super.onReceivedTitle(view, title)
                    if (!title.isNullOrBlank()) {
                        onPageTitleChanged(title)
                    }
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    return onShowFileChooserRequested(filePathCallback, fileChooserParams)
                }

                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                    consoleMessage?.let {
                        when (it.messageLevel()) {
                            ConsoleMessage.MessageLevel.ERROR -> {
                                val line = "${it.message()} (${it.sourceId()}:${it.lineNumber()})"
                                Log.e("AgyRemoteWeb", "[JS ERROR] $line")
                                emitLog("JS_ERR", line)
                            }
                            ConsoleMessage.MessageLevel.WARNING -> {
                                val msg = it.message().orEmpty()
                                if (msg.contains("error", ignoreCase = true) || msg.contains("fail", ignoreCase = true) || msg.contains("socket", ignoreCase = true) || msg.contains("rpc", ignoreCase = true)) {
                                    emitLog("JS_WARN", msg)
                                }
                            }
                            else -> Unit
                        }
                    }
                    return super.onConsoleMessage(consoleMessage)
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    request?.grant(request.resources)
                }
            }
        }
    }

    fun loadIfNeeded(url: String) {
        if (!hasLoadedInitialUrl) {
            hasLoadedInitialUrl = true
            webView.loadUrl(url)
        }
    }

    fun loadUrl(url: String) {
        hasLoadedInitialUrl = true
        webView.loadUrl(url)
    }

    fun reload() {
        mainFrameRetryCount = 0
        needsRecoveryReload = false
        webView.stopLoading()
        webView.reload()
    }

    fun recoverIfNeeded() {
        if (needsRecoveryReload || lastLoadProgress < 80) {
            emitLog("NET_RECOVER", "检测到网络恢复，自动触发重连")
            mainFrameRetryCount = 0
            webView.stopLoading()
            webView.reload()
        }
    }

    fun canGoBack(): Boolean = webView.canGoBack()

    fun goBack() {
        if (webView.canGoBack()) {
            webView.goBack()
        }
    }

    /**
     * 尝试触发 SPA 网页内部左上角的「返回上一级」按钮；若无，则返回 false 交由原生历史栈处理。
     */
    fun tryNavigateBackInPage(onResult: (Boolean) -> Unit) {
        val script = """
            (function() {
                function isVisible(el) {
                    if (!el) return false;
                    var rect = el.getBoundingClientRect();
                    if (rect.width === 0 || rect.height === 0) return false;
                    var style = window.getComputedStyle(el);
                    return style.display !== 'none' && style.visibility !== 'hidden' && style.opacity !== '0';
                }
                // 1. 优先找带精确 Back / 返回 语义的可见按钮（严格排除 feedback 等包含 back 子串的误匹配）
                var candidates = document.querySelectorAll('button, a, [role="button"]');
                for (var i = 0; i < candidates.length; i++) {
                    var el = candidates[i];
                    if (!isVisible(el)) continue;
                    var label = ((el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('title') || '')).trim().toLowerCase();
                    if (!label || label.indexOf('feedback') >= 0) continue;
                    if (/\bback\b/.test(label) || label.indexOf('返回') >= 0 || label.indexOf('上一级') >= 0 || label.indexOf('上一页') >= 0) {
                        el.click();
                        return true;
                    }
                }
                // 2. 兜底找左上角区域（x < 80, y < 100）带返回箭头 SVG / 图标的按钮
                for (var j = 0; j < candidates.length; j++) {
                    var btn = candidates[j];
                    if (!isVisible(btn)) continue;
                    var r = btn.getBoundingClientRect();
                    if (r.left >= 0 && r.left < 80 && r.top >= 0 && r.top < 100 && r.width <= 64 && r.height <= 64) {
                        var label2 = ((btn.getAttribute('aria-label') || '') + ' ' + (btn.getAttribute('title') || '')).toLowerCase();
                        if (label2.indexOf('feedback') >= 0) continue;
                        var text = (btn.innerText || '').trim().toLowerCase();
                        var html = (btn.innerHTML || '').toLowerCase();
                        if (text === 'arrow_back' || text === '←' || html.indexOf('arrow') >= 0 || html.indexOf('m20 11h7.83') >= 0 || html.indexOf('m15.41') >= 0) {
                            btn.click();
                            return true;
                        }
                    }
                }
                return false;
            })();
        """.trimIndent()
        webView.evaluateJavascript(script) { result ->
            onResult(result == "true")
        }
    }

    fun flushCookies() {
        CookieManager.getInstance().flush()
    }

    /**
     * 尝试把文本注入当前网页的聊天输入框，并触发 React/Vue 等前端框架的 input/change 事件。
     * @param autoSend 为 true 时在填入后自动点击发送按钮（用于通知栏/超级岛快捷回复）。
     */
    fun injectTextToInput(text: String, autoSend: Boolean = false, onResult: (Boolean) -> Unit) {
        val escaped = JSONObject.quote(text)
        val autoSendFlag = if (autoSend) "true" else "false"
        val script = """
            (function() {
                var textToInsert = $escaped;
                var shouldAutoSend = $autoSendFlag;
                function isVisible(el) {
                    if (!el) return false;
                    var style = window.getComputedStyle(el);
                    return style.display !== 'none' && style.visibility !== 'hidden' && el.offsetParent !== null;
                }
                var candidates = [];
                document.querySelectorAll('textarea').forEach(function(el) {
                    if (isVisible(el) && !el.disabled && !el.readOnly) candidates.push(el);
                });
                document.querySelectorAll('[contenteditable="true"]').forEach(function(el) {
                    if (isVisible(el)) candidates.push(el);
                });
                document.querySelectorAll('input[type="text"], input:not([type])').forEach(function(el) {
                    if (isVisible(el) && !el.disabled && !el.readOnly) candidates.push(el);
                });

                if (candidates.length === 0) return false;
                var target = document.activeElement && candidates.indexOf(document.activeElement) >= 0
                    ? document.activeElement
                    : candidates[candidates.length - 1];

                target.focus();
                if (target.tagName === 'TEXTAREA' || target.tagName === 'INPUT') {
                    var proto = target.tagName === 'TEXTAREA'
                        ? window.HTMLTextAreaElement.prototype
                        : window.HTMLInputElement.prototype;
                    var nativeSetter = Object.getOwnPropertyDescriptor(proto, 'value').set;
                    var existing = target.value || '';
                    var nextVal = existing.length > 0 ? (existing + '\n' + textToInsert) : textToInsert;
                    if (nativeSetter) {
                        nativeSetter.call(target, nextVal);
                    } else {
                        target.value = nextVal;
                    }
                    target.dispatchEvent(new Event('input', { bubbles: true }));
                    target.dispatchEvent(new Event('change', { bubbles: true }));
                } else if (target.isContentEditable) {
                    var currentText = target.innerText || '';
                    var combined = currentText.trim().length > 0 ? (currentText + '\n' + textToInsert) : textToInsert;
                    target.innerText = combined;
                    target.dispatchEvent(new InputEvent('input', { bubbles: true, data: textToInsert, inputType: 'insertText' }));
                } else {
                    return false;
                }

                if (shouldAutoSend) {
                    setTimeout(function() {
                        var sendSelectors = [
                            'button[aria-label*="Send" i]',
                            'button[aria-label*="发送"]',
                            'button[type="submit"]'
                        ];
                        for (var i = 0; i < sendSelectors.length; i++) {
                            var btn = document.querySelector(sendSelectors[i]);
                            if (btn && isVisible(btn) && !btn.disabled) {
                                var lbl = (btn.getAttribute('aria-label') || '').toLowerCase();
                                if (lbl.indexOf('feedback') >= 0) continue;
                                btn.click();
                                return;
                            }
                        }
                        // 兜底：在输入框上触发 Enter 键发送
                        target.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                    }, 150);
                }
                return true;
            })();
        """.trimIndent()

        webView.evaluateJavascript(script) { result ->
            onResult(result == "true")
        }
    }

    fun destroy() {
        webView.removeCallbacks(stallWatchdogRunnable)
        webView.removeCallbacks(connectingWatchdogRunnable)
        flushCookies()
        webView.stopLoading()
        webView.destroy()
    }

    companion object {
        private const val MAX_AUTO_RETRIES = 4
        private val HIDE_SKIP_LINK_SCRIPT = """
            (function() {
                // 仅在顶层窗口隐藏 Skip to main content，避免影响任何插件 iframe 或网页正常事件循环
                if (window.self !== window.top) return;

                function hideSkipLinks() {
                    try {
                        if (!document.getElementById('agy-hide-skip-style')) {
                            var style = document.createElement('style');
                            style.id = 'agy-hide-skip-style';
                            style.textContent = 'a[href*="#main-content"], .skip-to-main, [class*="skip-to-main"], [class*="skip-link"] { display: none !important; visibility: hidden !important; pointer-events: none !important; opacity: 0 !important; }';
                            (document.head || document.documentElement).appendChild(style);
                        }
                        document.querySelectorAll('a, button').forEach(function(el) {
                            if ((el.textContent || '').trim().toLowerCase() === 'skip to main content') {
                                el.style.setProperty('display', 'none', 'important');
                                el.style.setProperty('pointer-events', 'none', 'important');
                            }
                        });
                    } catch (e) {}
                }

                if (document.readyState === 'loading') {
                    document.addEventListener('DOMContentLoaded', hideSkipLinks);
                } else {
                    hideSkipLinks();
                }

                document.addEventListener('click', function(e) {
                    var link = e.target && e.target.closest ? e.target.closest('a[href*="#main-content"]') : null;
                    if (link) {
                        e.preventDefault();
                        e.stopImmediatePropagation();
                    }
                }, true);
            })();
        """.trimIndent()
    }
}
