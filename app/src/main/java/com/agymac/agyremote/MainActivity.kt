package com.agymac.agyremote

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.WebChromeClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.agymac.agyremote.ui.MainScreen
import com.agymac.agyremote.ui.MainViewModel
import com.agymac.agyremote.ui.UiEvent
import com.agymac.agyremote.ui.theme.AgyRemoteTheme
import java.io.File

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private var pendingCameraUri: Uri? = null
    private var lastBackPressedAt: Long = 0L

    private val driveConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onDriveConsentResult(result.data)
    }

    private val webFileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris: Array<Uri>? = if (result.resultCode == RESULT_OK && result.data != null) {
            val data = result.data!!
            val clipData = data.clipData
            when {
                clipData != null && clipData.itemCount > 0 -> {
                    Array(clipData.itemCount) { i -> clipData.getItemAt(i).uri }
                }
                data.data != null -> arrayOf(data.data!!)
                else -> WebChromeClient.FileChooserParams.parseResult(result.resultCode, data)
            }
        } else {
            null
        }
        viewModel.onWebFileChooserResult(uris)
    }

    private val pickMultipleMediaLauncher = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(10)
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.uploadUrisToDrive(uris)
        }
    }

    private val pickDocumentsLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.uploadUrisToDrive(uris)
        }
    }

    private val takePictureLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = pendingCameraUri
        pendingCameraUri = null
        if (success && uri != null) {
            viewModel.uploadUrisToDrive(listOf(uri))
        }
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchCameraCapture()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.toggleKeepAlive(granted)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    // 第 1 层：尝试点击 SPA 网页左上角的「返回上一级」按钮
                    viewModel.webViewHolder.tryNavigateBackInPage { handledInPage ->
                        if (handledInPage) return@tryNavigateBackInPage

                        // 第 2 层：网页历史栈能后退则后退
                        if (viewModel.webViewHolder.canGoBack()) {
                            viewModel.webViewHolder.goBack()
                            return@tryNavigateBackInPage
                        }

                        // 第 3 层：已在最顶层，2 秒内二次侧滑才退到后台（不销毁 WebView）
                        val now = System.currentTimeMillis()
                        if (now - lastBackPressedAt < 2000L) {
                            moveTaskToBack(true)
                        } else {
                            lastBackPressedAt = now
                            Toast.makeText(
                                this@MainActivity,
                                "再滑一次退到后台（保持连接不重载）",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
        )

        handleShareIntent(intent)

        setContent {
            AgyRemoteTheme {
                val uiState by viewModel.uiState.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(Unit) {
                    viewModel.events.collect { event ->
                        when (event) {
                            is UiEvent.ShowMessage -> {
                                snackbarHostState.showSnackbar(event.text)
                            }
                            is UiEvent.LaunchDriveConsent -> {
                                val request = IntentSenderRequest.Builder(event.pendingIntent).build()
                                driveConsentLauncher.launch(request)
                            }
                            is UiEvent.LaunchWebFileChooser -> {
                                val chooserIntent = event.params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                                    addCategory(Intent.CATEGORY_OPENABLE)
                                    type = "*/*"
                                }
                                webFileChooserLauncher.launch(chooserIntent)
                            }
                        }
                    }
                }

                MainScreen(
                    uiState = uiState,
                    webViewHolder = viewModel.webViewHolder,
                    snackbarHostState = snackbarHostState,
                    onReloadClick = { viewModel.reloadPage() },
                    onTakePhotoClick = { requestCameraAndCapture() },
                    onPickPhotosClick = {
                        pickMultipleMediaLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onPickFilesClick = {
                        pickDocumentsLauncher.launch(arrayOf("*/*"))
                    },
                    onToggleKeepAlive = { enabled ->
                        if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            val granted = ContextCompat.checkSelfPermission(
                                this,
                                Manifest.permission.POST_NOTIFICATIONS
                            ) == PackageManager.PERMISSION_GRANTED
                            if (granted) {
                                viewModel.toggleKeepAlive(true)
                            } else {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        } else {
                            viewModel.toggleKeepAlive(enabled)
                        }
                    },
                    onSelectUrl = { url -> viewModel.loadAndSaveUrl(url) },
                    onOpenInChromeCustomTab = { url -> viewModel.openInChromeCustomTab(url) },
                    onAddBookmark = { name, url -> viewModel.addBookmark(name, url) },
                    onDeleteBookmark = { id -> viewModel.deleteBookmark(id) },
                    onGetDiagnosticReport = { viewModel.buildDiagnosticReport() },
                    onCopyDiagnosticReport = { viewModel.copyDiagnosticReport() },
                    onClearDiagnosticLogs = { viewModel.clearDiagnosticLogs() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    override fun onPause() {
        super.onPause()
        viewModel.flushCookies()
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        val sharedUris = when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri = getParcelableUriExtra(intent)
                if (uri != null) listOf(uri) else emptyList()
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                getParcelableUriListExtra(intent)
            }
            else -> emptyList()
        }
        if (sharedUris.isNotEmpty()) {
            // 清除 action 避免旋转或复用 Intent 时重复上传
            intent.action = null
            viewModel.uploadUrisToDrive(sharedUris)
        }
    }

    private fun getParcelableUriExtra(intent: Intent): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
    }

    private fun getParcelableUriListExtra(intent: Intent): List<Uri> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) ?: emptyList()
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
        }
    }

    private fun requestCameraAndCapture() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            launchCameraCapture()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun copyUriToFileProviderCache(uri: Uri): Uri? {
        return runCatching {
            val resolver = contentResolver
            var name = "media_${System.currentTimeMillis()}"
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) c.getString(idx)?.takeIf { it.isNotBlank() }?.let { name = it }
                }
            }
            if (!name.contains(".")) {
                val mime = resolver.getType(uri).orEmpty()
                val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                if (!ext.isNullOrBlank()) name = "$name.$ext"
            }
            val dir = File(cacheDir, "shared").apply { mkdirs() }
            val outFile = File(dir, "${System.currentTimeMillis()}_$name")
            resolver.openInputStream(uri)?.use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            val fpUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", outFile)
            grantUriPermission(packageName, fpUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            fpUri
        }.getOrNull()
    }

    private fun launchCameraCapture() {
        val cameraDir = File(cacheDir, "camera").apply { mkdirs() }
        val photoFile = File(cameraDir, "capture_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(
            this,
            "$packageName.fileprovider",
            photoFile
        )
        pendingCameraUri = uri
        takePictureLauncher.launch(uri)
    }
}
