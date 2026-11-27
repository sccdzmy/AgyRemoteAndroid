package com.agymac.agyremote

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.agymac.agyremote.service.KeepAliveService
import com.agymac.agyremote.ui.theme.AgyRemoteTheme

/**
 * 透明悬浮快捷回复弹窗：点击澎湃 OS 超级岛上的「快捷回复」按钮时直接浮在当前应用上方，
 * 发送后自动写入后台保活的 WebView 并立刻关闭，不打断当前操作。
 */
class QuickReplyActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            AgyRemoteTheme {
                var text by remember { mutableStateOf("") }
                val focusRequester = remember { FocusRequester() }

                LaunchedEffect(Unit) {
                    focusRequester.requestFocus()
                }

                Dialog(
                    onDismissRequest = { finish() },
                    properties = DialogProperties(usePlatformDefaultWidth = false)
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        tonalElevation = 6.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "AgyRemote 快捷回复",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedTextField(
                                value = text,
                                onValueChange = { text = it },
                                placeholder = { Text("输入指令直接发给当前对话…") },
                                maxLines = 4,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focusRequester)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = { finish() }) {
                                    Text("取消")
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Button(
                                    enabled = text.isNotBlank(),
                                    onClick = {
                                        val msg = text.trim()
                                        val listener = KeepAliveService.onQuickReplyListener
                                        if (listener != null) {
                                            listener.invoke(msg)
                                            KeepAliveService.updateStatus(
                                                this@QuickReplyActivity,
                                                "已快捷回复：${if (msg.length > 16) msg.take(16) + "…" else msg}"
                                            )
                                            Toast.makeText(this@QuickReplyActivity, "已发送到当前对话", Toast.LENGTH_SHORT).show()
                                        } else {
                                            Toast.makeText(this@QuickReplyActivity, "请先打开 AgyRemote 保持会话在线", Toast.LENGTH_SHORT).show()
                                        }
                                        finish()
                                    }
                                ) {
                                    Text("发送")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
