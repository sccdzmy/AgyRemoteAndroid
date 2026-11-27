package com.agymac.agyremote.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class RemoteBookmark(
    val id: String,
    val name: String,
    val url: String
)

/**
 * 预留多账号 / 多环境隔离配置。
 * 后续扩展多账号时，可结合 WebViewCompat / WebView.setDataDirectorySuffix(profile.id)
 * 或独立 Cookie 存储实现完全隔离的多账号会话。
 */
data class AccountProfile(
    val id: String = "default",
    val displayName: String = "默认账号",
    val driveFolderId: String? = null
)

class AppPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("agy_remote_prefs", Context.MODE_PRIVATE)

    fun getCurrentUrl(): String {
        return prefs.getString(KEY_CURRENT_URL, DEFAULT_REMOTE_URL) ?: DEFAULT_REMOTE_URL
    }

    fun setCurrentUrl(url: String) {
        prefs.edit().putString(KEY_CURRENT_URL, url.trim()).apply()
    }

    fun isKeepAliveEnabled(): Boolean {
        return prefs.getBoolean(KEY_KEEP_ALIVE, false)
    }

    fun setKeepAliveEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_KEEP_ALIVE, enabled).apply()
    }

    fun getDriveFolderId(): String? {
        return prefs.getString(KEY_DRIVE_FOLDER_ID, null)
    }

    fun setDriveFolderId(folderId: String?) {
        prefs.edit().putString(KEY_DRIVE_FOLDER_ID, folderId).apply()
    }

    fun getBookmarks(): List<RemoteBookmark> {
        val raw = prefs.getString(KEY_BOOKMARKS, null)
        if (raw.isNullOrBlank()) {
            val defaults = listOf(
                RemoteBookmark(
                    id = "default_1",
                    name = "Antigravity 远程默认入口",
                    url = DEFAULT_REMOTE_URL
                )
            )
            saveBookmarks(defaults)
            return defaults
        }
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    add(
                        RemoteBookmark(
                            id = obj.optString("id", "bm_$i"),
                            name = obj.optString("name", "未命名设备"),
                            url = obj.optString("url", DEFAULT_REMOTE_URL)
                        )
                    )
                }
            }
        }.getOrElse { emptyList() }
    }

    fun saveBookmarks(bookmarks: List<RemoteBookmark>) {
        val array = JSONArray()
        bookmarks.forEach { bm ->
            array.put(
                JSONObject().apply {
                    put("id", bm.id)
                    put("name", bm.name)
                    put("url", bm.url)
                }
            )
        }
        prefs.edit().putString(KEY_BOOKMARKS, array.toString()).apply()
    }

    fun addOrUpdateBookmark(name: String, url: String): List<RemoteBookmark> {
        val cleanUrl = url.trim()
        val cleanName = name.trim().ifEmpty { cleanUrl }
        val current = getBookmarks().toMutableList()
        val existingIdx = current.indexOfFirst { it.url == cleanUrl }
        if (existingIdx >= 0) {
            current[existingIdx] = current[existingIdx].copy(name = cleanName)
        } else {
            current.add(
                RemoteBookmark(
                    id = "bm_${System.currentTimeMillis()}",
                    name = cleanName,
                    url = cleanUrl
                )
            )
        }
        saveBookmarks(current)
        return current
    }

    fun removeBookmark(id: String): List<RemoteBookmark> {
        val updated = getBookmarks().filterNot { it.id == id }
        saveBookmarks(updated)
        return updated
    }

    companion object {
        const val DEFAULT_REMOTE_URL = "https://antigravity.google.com/"
        private const val KEY_CURRENT_URL = "current_url"
        private const val KEY_KEEP_ALIVE = "keep_alive_enabled"
        private const val KEY_DRIVE_FOLDER_ID = "drive_inbox_folder_id"
        private const val KEY_BOOKMARKS = "remote_bookmarks_json"
    }
}
