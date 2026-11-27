package com.agymac.agyremote.drive

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await

sealed class DriveAuthOutcome {
    data class Authorized(val accessToken: String) : DriveAuthOutcome()
    data class NeedsUserConsent(val pendingIntent: PendingIntent) : DriveAuthOutcome()
    data class Error(val message: String, val cause: Throwable? = null) : DriveAuthOutcome()
}

/**
 * 基于 Google Play Services (GMS) 的 Drive 静默授权管理器。
 * 仅申请 drive.file 最小权限；首次需要用户确认，后续由系统账号静默续期 Token。
 */
class DriveAuthManager(private val context: Context) {

    private val authorizationClient by lazy {
        Identity.getAuthorizationClient(context.applicationContext)
    }

    suspend fun authorize(): DriveAuthOutcome {
        return try {
            val request = AuthorizationRequest.Builder()
                .setRequestedScopes(listOf(Scope(SCOPE_DRIVE_FILE)))
                .build()

            val result: AuthorizationResult = authorizationClient.authorize(request).await()
            if (result.hasResolution()) {
                val pendingIntent = result.pendingIntent
                if (pendingIntent != null) {
                    DriveAuthOutcome.NeedsUserConsent(pendingIntent)
                } else {
                    DriveAuthOutcome.Error("GMS 未返回可用的授权弹窗 Intent")
                }
            } else {
                val token = result.accessToken
                if (!token.isNullOrBlank()) {
                    DriveAuthOutcome.Authorized(token)
                } else {
                    DriveAuthOutcome.Error("未获取到 Google Drive Access Token")
                }
            }
        } catch (e: Exception) {
            DriveAuthOutcome.Error(e.localizedMessage ?: "Google Drive 授权失败", e)
        }
    }

    fun extractTokenFromIntent(data: Intent?): DriveAuthOutcome {
        return try {
            val result = authorizationClient.getAuthorizationResultFromIntent(data)
            val token = result.accessToken
            if (!token.isNullOrBlank()) {
                DriveAuthOutcome.Authorized(token)
            } else {
                DriveAuthOutcome.Error("授权完成但未返回 Access Token")
            }
        } catch (e: Exception) {
            DriveAuthOutcome.Error(e.localizedMessage ?: "解析授权结果失败", e)
        }
    }

    companion object {
        const val SCOPE_DRIVE_FILE = "https://www.googleapis.com/auth/drive.file"
    }
}
