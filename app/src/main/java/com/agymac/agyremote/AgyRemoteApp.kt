package com.agymac.agyremote

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.webkit.WebView

class AgyRemoteApp : Application() {

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Android 16/17 实时活动与澎湃 4 超级岛要求渠道重要性至少为 DEFAULT（不能为 LOW），
            // 关闭声音和震动以保持静音无打扰。
            val channel = NotificationChannel(
                CHANNEL_KEEP_ALIVE,
                getString(R.string.notification_channel_keep_alive),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = getString(R.string.notification_channel_keep_alive_desc)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_KEEP_ALIVE = "keep_alive_live_channel"
    }
}
