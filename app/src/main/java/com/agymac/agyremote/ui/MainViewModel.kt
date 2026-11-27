package com.agymac.agyremote.ui

import android.app.Application
import android.app.DownloadManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.agymac.agyremote.data.AppPreferences
import com.agymac.agyremote.data.RemoteBookmark
import com.agymac.agyremote.drive.DriveAuthManager
import com.agymac.agyremote.drive.DriveAuthOutcome
import com.agymac.agyremote.drive.DriveUploadResult
import com.agymac.agyremote.drive.DriveUploader
import com.agymac.agyremote.service.KeepAliveService
import com.agymac.agyremote.webview.RemoteWebViewHolder
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MainUiState(
    val currentUrl: String = AppPreferences.DEFAULT_REMOTE_URL,
    val pageTitle: String = "AgyRemote",
    val loadProgress: Int = 100,
    val isKeepAliveEnabled: Boolean = false,
    val isUploading: Boolean = false,
    val uploadProgress: Float = 0f,
    val uploadStatusText: String = "",
    val bookmarks: List<RemoteBookmark> = emptyList(),
    val diagnosticLogs: List<String> = emptyList()
)

sealed class UiEvent {
    data class ShowMessage(val text: String) : UiEvent()
    data class LaunchDriveConsent(val pendingIntent: PendingIntent) : UiEvent()
    data class LaunchWebFileChooser(val params: WebChromeClient.FileChooserParams?) : UiEvent()
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val prefs = AppPreferences(appContext)
    private val driveAuthManager = DriveAuthManager(appContext)
    private val driveUploader = DriveUploader(appContext, prefs)

    private val _uiState = MutableStateFlow(
        MainUiState(
            currentUrl = prefs.getCurrentUrl(),
            isKeepAliveEnabled = prefs.isKeepAliveEnabled(),
            bookmarks = prefs.getBookmarks()
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 16)
    val events = _events.asSharedFlow()

    private var webFileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingUploadUris: List<Uri> = emptyList()
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                webViewHolder.recoverIfNeeded()
            }
        }
    }

    val webViewHolder: RemoteWebViewHolder = RemoteWebViewHolder(
        appContext = appContext,
        onPageTitleChanged = { title ->
            _uiState.update { it.copy(pageTitle = title) }
        },
        onUrlChanged = { url ->
            _uiState.update { it.copy(currentUrl = url) }
            if (shouldRememberUrl(url)) {
                // 去掉 ?p=... 插件/子视图参数，只记住干净的远程实例主地址
                val cleanInstanceUrl = url.substringBefore("?").substringBefore("#")
                prefs.setCurrentUrl(cleanInstanceUrl)
            }
        },
        onProgressChanged = { progress ->
            _uiState.update { it.copy(loadProgress = progress) }
        },
        onDiagnosticLog = { entry ->
            _uiState.update { state ->
                val next = (state.diagnosticLogs + entry).takeLast(50)
                state.copy(diagnosticLogs = next)
            }
        },
        onDownloadRequested = { url, userAgent, contentDisposition, mimeType ->
            enqueueHttpDownload(url, userAgent, contentDisposition, mimeType)
        },
        onBase64Download = { base64Data, fileName, mimeType ->
            saveBase64ToDownloads(base64Data, fileName, mimeType)
        },
        onShowFileChooserRequested = { callback, params ->
            webFileChooserCallback?.onReceiveValue(null)
            webFileChooserCallback = callback
            _events.tryEmit(UiEvent.LaunchWebFileChooser(params))
            true
        }
    )

    init {
        webViewHolder.loadIfNeeded(prefs.getCurrentUrl())
        KeepAliveService.onQuickReplyListener = { replyText ->
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                webViewHolder.injectTextToInput(replyText, autoSend = true) { ok ->
                    if (!ok) {
                        copyToClipboard(replyText)
                        _events.tryEmit(UiEvent.ShowMessage("未检测到对话输入框，回复已复制到剪贴板"))
                    }
                }
            }
        }
        if (prefs.isKeepAliveEnabled()) {
            KeepAliveService.start(appContext)
        }
        runCatching {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
        }
    }

    fun onWebFileChooserResult(uris: Array<Uri>?) {
        webFileChooserCallback?.onReceiveValue(uris)
        webFileChooserCallback = null
    }

    fun openInChromeCustomTab(url: String) {
        val target = normalizeUrl(url)
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // 标准 Chrome Custom Tabs 协议 Extra，直接调用 Chrome 完整网络栈（HTTP/3 QUIC）
                val extras = android.os.Bundle().apply {
                    putBinder("android.support.customtabs.extra.SESSION", null)
                }
                putExtras(extras)
                putExtra("android.support.customtabs.extra.TITLE_VISIBILITY", 1)
                putExtra("android.support.customtabs.extra.SHARE_MENU_ITEM", true)
            }
            appContext.startActivity(intent)
        } catch (e: Exception) {
            _events.tryEmit(UiEvent.ShowMessage("无法启动 Chrome 真身模式: ${e.localizedMessage ?: "未知错误"}"))
        }
    }

    fun reloadPage() {
        webViewHolder.reload()
    }

    fun loadAndSaveUrl(url: String, bookmarkName: String? = null) {
        val normalized = normalizeUrl(url)
        prefs.setCurrentUrl(normalized)
        val updatedBookmarks = if (!bookmarkName.isNullOrBlank()) {
            prefs.addOrUpdateBookmark(bookmarkName, normalized)
        } else {
            _uiState.value.bookmarks
        }
        _uiState.update {
            it.copy(
                currentUrl = normalized,
                bookmarks = updatedBookmarks
            )
        }
        webViewHolder.loadUrl(normalized)
    }

    fun addBookmark(name: String, url: String) {
        val normalized = normalizeUrl(url)
        val updated = prefs.addOrUpdateBookmark(name, normalized)
        _uiState.update { it.copy(bookmarks = updated) }
    }

    fun deleteBookmark(id: String) {
        val updated = prefs.removeBookmark(id)
        _uiState.update { it.copy(bookmarks = updated) }
    }

    fun toggleKeepAlive(enabled: Boolean) {
        prefs.setKeepAliveEnabled(enabled)
        _uiState.update { it.copy(isKeepAliveEnabled = enabled) }
        if (enabled) {
            KeepAliveService.start(appContext)
            _events.tryEmit(UiEvent.ShowMessage("已开启后台保活服务"))
        } else {
            KeepAliveService.stop(appContext)
            _events.tryEmit(UiEvent.ShowMessage("已关闭后台保活服务"))
        }
    }

    fun uploadUrisToDrive(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (_uiState.value.isUploading) {
            _events.tryEmit(UiEvent.ShowMessage("当前正在上传其他文件，请稍候"))
            return
        }

        viewModelScope.launch {
            when (val authOutcome = driveAuthManager.authorize()) {
                is DriveAuthOutcome.Authorized -> {
                    executeUploads(uris, authOutcome.accessToken)
                }
                is DriveAuthOutcome.NeedsUserConsent -> {
                    pendingUploadUris = uris
                    _events.tryEmit(UiEvent.LaunchDriveConsent(authOutcome.pendingIntent))
                }
                is DriveAuthOutcome.Error -> {
                    _events.tryEmit(UiEvent.ShowMessage("Drive 授权失败: ${authOutcome.message}"))
                }
            }
        }
    }

    fun onDriveConsentResult(data: Intent?) {
        val urisToResume = pendingUploadUris
        pendingUploadUris = emptyList()

        when (val outcome = driveAuthManager.extractTokenFromIntent(data)) {
            is DriveAuthOutcome.Authorized -> {
                if (urisToResume.isNotEmpty()) {
                    viewModelScope.launch {
                        executeUploads(urisToResume, outcome.accessToken)
                    }
                } else {
                    _events.tryEmit(UiEvent.ShowMessage("Google Drive 授权成功"))
                }
            }
            is DriveAuthOutcome.Error -> {
                _events.tryEmit(UiEvent.ShowMessage("Drive 授权取消或失败: ${outcome.message}"))
            }
            is DriveAuthOutcome.NeedsUserConsent -> Unit
        }
    }

    private suspend fun executeUploads(uris: List<Uri>, accessToken: String) {
        _uiState.update {
            it.copy(
                isUploading = true,
                uploadProgress = 0f,
                uploadStatusText = "准备上传 ${uris.size} 个文件..."
            )
        }

        val results = mutableListOf<DriveUploadResult>()
        try {
            uris.forEachIndexed { index, uri ->
                _uiState.update {
                    it.copy(
                        uploadStatusText = "正在上传 (${index + 1}/${uris.size})...",
                        uploadProgress = 0f
                    )
                }
                val result = driveUploader.uploadUri(uri, accessToken) { progress ->
                    _uiState.update { state ->
                        state.copy(uploadProgress = progress)
                    }
                }
                results.add(result)
            }

            val handoffPrompt = buildHandoffPrompt(results)
            copyToClipboard(handoffPrompt)
            webViewHolder.injectTextToInput(handoffPrompt) { injected ->
                val tip = if (injected) {
                    "已上传 ${results.size} 个文件并填入输入框（已同步复制剪贴板）"
                } else {
                    "已上传 ${results.size} 个文件并复制到剪贴板，请直接粘贴发送"
                }
                _events.tryEmit(UiEvent.ShowMessage(tip))
            }
        } catch (e: Exception) {
            _events.tryEmit(UiEvent.ShowMessage("上传失败: ${e.localizedMessage ?: "未知错误"}"))
        } finally {
            _uiState.update {
                it.copy(
                    isUploading = false,
                    uploadProgress = 0f,
                    uploadStatusText = ""
                )
            }
        }
    }

    private fun buildHandoffPrompt(results: List<DriveUploadResult>): String {
        if (results.size == 1) {
            val item = results.first()
            return """
                请通过 gdrive 插件读取我刚上传的文件：
                - 文件名: ${item.fileName}
                - 链接: ${item.webViewLink}
            """.trimIndent()
        }
        val lines = results.joinToString("\n") { "- ${it.fileName}: ${it.webViewLink}" }
        return "请通过 gdrive 插件读取我刚上传的 ${results.size} 个文件：\n$lines"
    }

    private fun copyToClipboard(text: String) {
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Antigravity Drive Link", text))
    }

    private fun shouldRememberUrl(url: String): Boolean {
        if (!url.startsWith("https://")) return false
        // 不记忆 Google 登录中转页或异常锚点页，只记忆真正的远程应用/会话页面
        if (url.contains("accounts.google.com")) return false
        if (url.endsWith("#main-content")) return false
        return url.contains("antigravity.google.com/") && url.removeSuffix("/") != "https://antigravity.google.com"
    }

    private fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed
        }
        return "https://$trimmed"
    }

    private fun enqueueHttpDownload(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String
    ) {
        try {
            // 直接跳转系统外部浏览器处理下载，避免 DownloadManager 把 Google Drive 的 APK 误存为 .bin
            val externalIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(externalIntent)
            _events.tryEmit(UiEvent.ShowMessage("已调用外部浏览器打开下载链接"))
        } catch (e: Exception) {
            _events.tryEmit(UiEvent.ShowMessage("打开外部浏览器失败: ${e.localizedMessage ?: "未知错误"}"))
        }
    }

    private fun saveBase64ToDownloads(base64Data: String, fileName: String, mimeType: String) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                val safeName = fileName.ifBlank { "download_${System.currentTimeMillis()}" }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                        put(MediaStore.Downloads.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val resolver = appContext.contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        resolver.openOutputStream(uri)?.use { it.write(bytes) }
                        values.clear()
                        values.put(MediaStore.Downloads.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                    }
                } else {
                    val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    dir.mkdirs()
                    java.io.File(dir, safeName).writeBytes(bytes)
                }
                _events.tryEmit(UiEvent.ShowMessage("已保存到系统「下载」目录: $safeName"))
            } catch (e: Exception) {
                _events.tryEmit(UiEvent.ShowMessage("保存文件失败: ${e.localizedMessage ?: "未知错误"}"))
            }
        }
    }

    fun buildDiagnosticReport(): String {
        val header = webViewHolder.getEnvironmentSummary()
        val logs = _uiState.value.diagnosticLogs
        return if (logs.isEmpty()) {
            "$header\n\n(暂无捕获到 JS/HTTP/网络错误)"
        } else {
            "$header\n\n--- Recent Errors (${logs.size}) ---\n" + logs.joinToString("\n")
        }
    }

    fun copyDiagnosticReport() {
        copyToClipboard(buildDiagnosticReport())
        _events.tryEmit(UiEvent.ShowMessage("诊断日志已复制到剪贴板"))
    }

    fun clearDiagnosticLogs() {
        _uiState.update { it.copy(diagnosticLogs = emptyList()) }
    }

    fun flushCookies() {
        webViewHolder.flushCookies()
    }

    override fun onCleared() {
        super.onCleared()
        runCatching {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        }
        KeepAliveService.onQuickReplyListener = null
        webViewHolder.destroy()
    }
}
