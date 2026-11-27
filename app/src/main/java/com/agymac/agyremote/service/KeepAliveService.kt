package com.agymac.agyremote.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.agymac.agyremote.AgyRemoteApp
import com.agymac.agyremote.MainActivity
import com.agymac.agyremote.QuickReplyActivity
import com.agymac.agyremote.R
import org.json.JSONObject

class KeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_STATUS -> {
                val status = intent.getStringExtra(EXTRA_STATUS_TEXT) ?: "点击快速返回 Antigravity 会话"
                startForeground(NOTIFICATION_ID, buildNotification(status))
                return START_STICKY
            }
            ACTION_QUICK_REPLY -> {
                val replyText = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(KEY_QUICK_REPLY)
                    ?.toString()
                    ?.trim()
                if (!replyText.isNullOrEmpty()) {
                    val preview = if (replyText.length > 18) replyText.take(18) + "…" else replyText
                    onQuickReplyListener?.invoke(replyText)
                    // 立即刷新通知以结束超级岛/通知栏的回复转圈状态
                    startForeground(NOTIFICATION_ID, buildNotification("已快捷回复：$preview"))
                    return START_STICKY
                }
            }
        }

        startForeground(NOTIFICATION_ID, buildNotification("点击快速返回 Antigravity 会话"))
        return START_STICKY
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, KeepAliveService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // 改用普通可点击按钮拉起透明悬浮回复弹窗，确保澎湃 OS 4 超级岛卡片 100% 显示「快捷回复」按钮
        val replyIntent = Intent(this, QuickReplyActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val replyPendingIntent = PendingIntent.getActivity(
            this,
            2,
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val replyAction = NotificationCompat.Action.Builder(
            0,
            "快捷回复",
            replyPendingIntent
        ).build()

        val islandExtras = buildHyperOsSuperIslandExtras()

        return NotificationCompat.Builder(this, AgyRemoteApp.CHANNEL_KEEP_ALIVE)
            .setContentTitle("AgyRemote · 远程保活中")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFF38BDF8.toInt())
            .setOngoing(true)
            .setSilent(true)
            .setUsesChronometer(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openPendingIntent)
            .addAction(replyAction)
            .addAction(0, "停止保活", stopPendingIntent)
            .addExtras(islandExtras)
            .build()
    }

    /**
     * 注入小米澎湃 OS 焦点通知（超级岛）与 Android 16+ Live Updates (Promoted Ongoing) 元数据。
     * 注：澎湃 OS 正式版对第三方 App 上岛可能有系统白名单校验；若未命中白名单，将自动优雅降级为标准常驻通知。
     */
    private fun buildHyperOsSuperIslandExtras(): Bundle {
        val focusParam = JSONObject().apply {
            put("param_v2", JSONObject().apply {
                put("business", "agy_remote_keep_alive")
                put("ticker", "AgyRemote 远程已连接")
                put("enableFloat", false)
                put("updatable", true)
                put("baseInfo", JSONObject().apply {
                    put("type", 1)
                    put("title", "AgyRemote")
                    put("content", "远程会话保活中")
                    put("subTitle", "点击返回")
                })
                put("param_island", JSONObject().apply {
                    put("islandProperty", 1)
                    put("highlightColor", "#38BDF8")
                    put("bigIslandArea", JSONObject().apply {
                        put("imageTextInfoLeft", JSONObject().apply {
                            put("type", 1)
                            put("textInfo", JSONObject().apply {
                                put("title", "AgyRemote")
                                put("content", "已连接")
                            })
                        })
                    })
                    put("smallIslandArea", JSONObject().apply {
                        put("combinePicInfo", JSONObject().apply {
                            put("title", "AGY")
                        })
                    })
                })
            })
        }.toString()

        return Bundle().apply {
            putString("miui.focus.param", focusParam)
            putBoolean("android.requestPromotedOngoing", true)
            putString("android.shortCriticalText", "AGY 保活")
        }
    }

    companion object {
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_STOP = "com.agymac.agyremote.ACTION_STOP_KEEP_ALIVE"
        private const val ACTION_QUICK_REPLY = "com.agymac.agyremote.ACTION_QUICK_REPLY"
        private const val ACTION_UPDATE_STATUS = "com.agymac.agyremote.ACTION_UPDATE_STATUS"
        private const val EXTRA_STATUS_TEXT = "extra_status_text"
        private const val KEY_QUICK_REPLY = "agy_quick_reply_text"

        @Volatile
        var onQuickReplyListener: ((String) -> Unit)? = null

        fun updateStatus(context: Context, statusText: String) {
            val intent = Intent(context, KeepAliveService::class.java).apply {
                action = ACTION_UPDATE_STATUS
                putExtra(EXTRA_STATUS_TEXT, statusText)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun start(context: Context) {
            val intent = Intent(context, KeepAliveService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, KeepAliveService::class.java)
            context.stopService(intent)
        }
    }
}
