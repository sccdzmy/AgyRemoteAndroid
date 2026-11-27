package com.agymac.agyremote.drive

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.agymac.agyremote.data.AppPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class DriveUploadResult(
    val fileId: String,
    val fileName: String,
    val webViewLink: String
)

/**
 * 基于 OkHttp + Google Drive REST API v3 的上传器。
 * 统一使用 Resumable Upload，支持小文件与大文件及实时进度回调。
 */
class DriveUploader(
    private val context: Context,
    private val prefs: AppPreferences
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    suspend fun uploadUri(
        uri: Uri,
        accessToken: String,
        onProgress: (Float) -> Unit
    ): DriveUploadResult = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val (originalName, fileSize) = queryFileMeta(resolver, uri)
        val mimeType = resolver.getType(uri) ?: "application/octet-stream"
        val timestampPrefix = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val finalName = "${timestampPrefix}_$originalName"

        val folderId = ensureInboxFolder(accessToken)
        try {
            performResumableUpload(
                resolver = resolver,
                uri = uri,
                fileName = finalName,
                mimeType = mimeType,
                fileSize = fileSize,
                folderId = folderId,
                accessToken = accessToken,
                onProgress = onProgress
            )
        } catch (e: FolderNotFoundException) {
            // 如果缓存的文件夹在云端被删除，清掉缓存重新创建并重试一次
            prefs.setDriveFolderId(null)
            val newFolderId = ensureInboxFolder(accessToken)
            performResumableUpload(
                resolver = resolver,
                uri = uri,
                fileName = finalName,
                mimeType = mimeType,
                fileSize = fileSize,
                folderId = newFolderId,
                accessToken = accessToken,
                onProgress = onProgress
            )
        }
    }

    private fun ensureInboxFolder(accessToken: String): String {
        val cached = prefs.getDriveFolderId()
        if (!cached.isNullOrBlank()) {
            return cached
        }

        val query = "name = '$INBOX_FOLDER_NAME' and mimeType = 'application/vnd.google-apps.folder' and trashed = false"
        val encodedQuery = URLEncoder.encode(query, "UTF-8")
        val searchUrl = "https://www.googleapis.com/drive/v3/files?q=$encodedQuery&fields=files(id,name)&spaces=drive"

        val searchReq = Request.Builder()
            .url(searchUrl)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        client.newCall(searchReq).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("查询 Drive 目录失败 (${resp.code}): $bodyStr")
            }
            val files = JSONObject(bodyStr).optJSONArray("files")
            if (files != null && files.length() > 0) {
                val foundId = files.getJSONObject(0).getString("id")
                prefs.setDriveFolderId(foundId)
                return foundId
            }
        }

        // 目录不存在，创建 Antigravity-Inbox
        val createJson = JSONObject().apply {
            put("name", INBOX_FOLDER_NAME)
            put("mimeType", "application/vnd.google-apps.folder")
        }.toString()

        val createReq = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files?fields=id")
            .header("Authorization", "Bearer $accessToken")
            .post(createJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(createReq).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("创建 Drive 目录失败 (${resp.code}): $bodyStr")
            }
            val createdId = JSONObject(bodyStr).getString("id")
            prefs.setDriveFolderId(createdId)
            return createdId
        }
    }

    private fun performResumableUpload(
        resolver: ContentResolver,
        uri: Uri,
        fileName: String,
        mimeType: String,
        fileSize: Long,
        folderId: String,
        accessToken: String,
        onProgress: (Float) -> Unit
    ): DriveUploadResult {
        val metadataJson = JSONObject().apply {
            put("name", fileName)
            put("parents", JSONArray(listOf(folderId)))
        }.toString()

        val initReqBuilder = Request.Builder()
            .url("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id,name,webViewLink")
            .header("Authorization", "Bearer $accessToken")
            .header("X-Upload-Content-Type", mimeType)
            .post(metadataJson.toRequestBody("application/json; charset=utf-8".toMediaType()))

        if (fileSize > 0) {
            initReqBuilder.header("X-Upload-Content-Length", fileSize.toString())
        }

        val uploadSessionUrl: String = client.newCall(initReqBuilder.build()).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (resp.code == 404) {
                throw FolderNotFoundException()
            }
            if (!resp.isSuccessful) {
                throw IOException("初始化上传会话失败 (${resp.code}): $bodyStr")
            }
            resp.header("Location") ?: throw IOException("Google Drive 未返回上传 Session Location")
        }

        val streamingBody = object : RequestBody() {
            override fun contentType() = mimeType.toMediaType()

            override fun contentLength(): Long = if (fileSize > 0) fileSize else -1L

            override fun writeTo(sink: BufferedSink) {
                val input = resolver.openInputStream(uri)
                    ?: throw IOException("无法读取所选文件: $uri")
                input.use { stream ->
                    val buffer = ByteArray(16 * 1024)
                    var uploaded = 0L
                    while (true) {
                        val read = stream.read(buffer)
                        if (read == -1) break
                        sink.write(buffer, 0, read)
                        uploaded += read
                        if (fileSize > 0) {
                            onProgress((uploaded.toFloat() / fileSize.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                    sink.flush()
                }
            }
        }

        val uploadReq = Request.Builder()
            .url(uploadSessionUrl)
            .put(streamingBody)
            .build()

        client.newCall(uploadReq).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (resp.code == 404) {
                throw FolderNotFoundException()
            }
            if (!resp.isSuccessful) {
                throw IOException("文件上传失败 (${resp.code}): $bodyStr")
            }
            val json = JSONObject(bodyStr)
            val id = json.getString("id")
            val name = json.optString("name", fileName)
            val link = json.optString("webViewLink").ifBlank {
                "https://drive.google.com/file/d/$id/view"
            }
            onProgress(1f)
            return DriveUploadResult(fileId = id, fileName = name, webViewLink = link)
        }
    }

    private fun queryFileMeta(resolver: ContentResolver, uri: Uri): Pair<String, Long> {
        var name = "upload_${System.currentTimeMillis()}"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) {
                        cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        size = cursor.getLong(sizeIdx)
                    }
                }
            }
        return name to size
    }

    private class FolderNotFoundException : Exception()

    companion object {
        const val INBOX_FOLDER_NAME = "Antigravity-Inbox"
    }
}
