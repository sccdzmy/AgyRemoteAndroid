package com.agymac.agyremote.ui

import android.view.ViewGroup
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddLink
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.agymac.agyremote.BuildConfig
import com.agymac.agyremote.data.RemoteBookmark
import com.agymac.agyremote.webview.RemoteWebViewHolder

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    uiState: MainUiState,
    webViewHolder: RemoteWebViewHolder,
    snackbarHostState: SnackbarHostState,
    onReloadClick: () -> Unit,
    onTakePhotoClick: () -> Unit,
    onPickPhotosClick: () -> Unit,
    onPickFilesClick: () -> Unit,
    onToggleKeepAlive: (Boolean) -> Unit,
    onSelectUrl: (String) -> Unit,
    onOpenInChromeCustomTab: (String) -> Unit,
    onAddBookmark: (name: String, url: String) -> Unit,
    onDeleteBookmark: (String) -> Unit,
    onGetDiagnosticReport: () -> String,
    onCopyDiagnosticReport: () -> Unit,
    onClearDiagnosticLogs: () -> Unit
) {
    var showUploadSheet by remember { mutableStateOf(false) }
    var showBookmarksDialog by remember { mutableStateOf(false) }
    var showDiagnosticDialog by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            Surface(
                tonalElevation = 2.dp,
                shadowElevation = 2.dp
            ) {
                Column(modifier = Modifier.statusBarsPadding()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { showBookmarksDialog = true }
                                .padding(horizontal = 4.dp)
                        ) {
                            Text(
                                text = uiState.pageTitle,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = uiState.currentUrl,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        IconButton(onClick = { showUploadSheet = true }) {
                            Icon(
                                imageVector = Icons.Default.CloudUpload,
                                contentDescription = "上传到 Google Drive",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }

                        IconButton(onClick = { showBookmarksDialog = true }) {
                            Icon(
                                imageVector = Icons.Default.Bookmarks,
                                contentDescription = "书签与设置"
                            )
                        }

                        IconButton(onClick = onReloadClick) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "手动刷新"
                            )
                        }
                    }

                    if (uiState.loadProgress in 1..99) {
                        LinearProgressIndicator(
                            progress = { uiState.loadProgress / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (uiState.isUploading) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = uiState.uploadStatusText,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            if (uiState.uploadProgress > 0f) {
                                LinearProgressIndicator(
                                    progress = { uiState.uploadProgress },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = {
                    val webView = webViewHolder.webView
                    (webView.parent as? ViewGroup)?.removeView(webView)
                    webView
                }
            )
        }
    }

    if (showUploadSheet) {
        ModalBottomSheet(onDismissRequest = { showUploadSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp)
            ) {
                Text(
                    text = "直传到 Google Drive (Antigravity-Inbox)",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
                ListItem(
                    headlineContent = { Text("拍照上传") },
                    supportingContent = { Text("调用相机拍照后直接传至云端并填入聊天框") },
                    leadingContent = {
                        Icon(Icons.Default.CameraAlt, contentDescription = null)
                    },
                    modifier = Modifier.clickable {
                        showUploadSheet = false
                        onTakePhotoClick()
                    }
                )
                ListItem(
                    headlineContent = { Text("从相册选择（支持多选）") },
                    supportingContent = { Text("批量上传截图或照片") },
                    leadingContent = {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = null)
                    },
                    modifier = Modifier.clickable {
                        showUploadSheet = false
                        onPickPhotosClick()
                    }
                )
                ListItem(
                    headlineContent = { Text("选择任意文件") },
                    supportingContent = { Text("PDF、代码、压缩包或日志文档") },
                    leadingContent = {
                        Icon(Icons.Default.FolderOpen, contentDescription = null)
                    },
                    modifier = Modifier.clickable {
                        showUploadSheet = false
                        onPickFilesClick()
                    }
                )
            }
        }
    }

    if (showBookmarksDialog) {
        BookmarksAndSettingsDialog(
            currentUrl = uiState.currentUrl,
            bookmarks = uiState.bookmarks,
            isKeepAliveEnabled = uiState.isKeepAliveEnabled,
            errorCount = uiState.diagnosticLogs.size,
            onDismiss = { showBookmarksDialog = false },
            onToggleKeepAlive = onToggleKeepAlive,
            onSelectUrl = { url ->
                showBookmarksDialog = false
                onSelectUrl(url)
            },
            onOpenInChromeCustomTab = { url ->
                showBookmarksDialog = false
                onOpenInChromeCustomTab(url)
            },
            onAddBookmark = onAddBookmark,
            onDeleteBookmark = onDeleteBookmark,
            onOpenDiagnostics = {
                showBookmarksDialog = false
                showDiagnosticDialog = true
            }
        )
    }

    if (showDiagnosticDialog) {
        val report = remember(uiState.diagnosticLogs, uiState.currentUrl) {
            onGetDiagnosticReport()
        }
        AlertDialog(
            onDismissRequest = { showDiagnosticDialog = false },
            title = { Text("WebView 诊断日志 (v${BuildConfig.VERSION_NAME})") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = report,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = onClearDiagnosticLogs) {
                    Text("清空")
                }
            },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        onCopyDiagnosticReport()
                        showDiagnosticDialog = false
                    }) {
                        Text("复制全部")
                    }
                    TextButton(onClick = { showDiagnosticDialog = false }) {
                        Text("关闭")
                    }
                }
            }
        )
    }
}

@Composable
private fun BookmarksAndSettingsDialog(
    currentUrl: String,
    bookmarks: List<RemoteBookmark>,
    isKeepAliveEnabled: Boolean,
    errorCount: Int,
    onDismiss: () -> Unit,
    onToggleKeepAlive: (Boolean) -> Unit,
    onSelectUrl: (String) -> Unit,
    onOpenInChromeCustomTab: (String) -> Unit,
    onAddBookmark: (name: String, url: String) -> Unit,
    onDeleteBookmark: (String) -> Unit,
    onOpenDiagnostics: () -> Unit
) {
    var inputUrl by remember(currentUrl) { mutableStateOf(currentUrl) }
    var inputName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("远程地址与保活设置 (v${BuildConfig.VERSION_NAME})") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.PowerSettingsNew,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text("后台保活服务", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "防止切去微信/相册时断连重载",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Switch(
                        checked = isKeepAliveEnabled,
                        onCheckedChange = onToggleKeepAlive
                    )
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                OutlinedTextField(
                    value = inputUrl,
                    onValueChange = { inputUrl = it },
                    label = { Text("远程连接 URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = inputName,
                    onValueChange = { inputName = it },
                    label = { Text("书签名称（如：MacBook Pro）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = {
                            if (inputUrl.isNotBlank()) {
                                onOpenInChromeCustomTab(inputUrl)
                            }
                        }
                    ) {
                        Text("Chrome 真身")
                    }
                    TextButton(
                        onClick = {
                            if (inputUrl.isNotBlank()) {
                                onAddBookmark(inputName, inputUrl)
                                inputName = ""
                            }
                        }
                    ) {
                        Icon(Icons.Default.AddLink, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("存书签")
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Button(
                        onClick = {
                            if (inputUrl.isNotBlank()) {
                                onSelectUrl(inputUrl)
                            }
                        }
                    ) {
                        Text("打开")
                    }
                }

                if (bookmarks.isNotEmpty()) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    Text("已保存设备书签", style = MaterialTheme.typography.labelMedium)
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp)
                    ) {
                        items(bookmarks, key = { it.id }) { bm ->
                            ListItem(
                                headlineContent = {
                                    Text(bm.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = {
                                    Text(bm.url, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                trailingContent = {
                                    IconButton(onClick = { onDeleteBookmark(bm.id) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "删除")
                                    }
                                },
                                modifier = Modifier.clickable { onSelectUrl(bm.url) }
                            )
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onOpenDiagnostics) {
                Text(if (errorCount > 0) "诊断日志 ($errorCount)" else "诊断日志")
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
}
