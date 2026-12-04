package com.zuoti.app.ui

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zuoti.app.BuildConfig
import com.zuoti.app.update.AppRelease
import com.zuoti.app.update.findAppUpdate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

internal sealed interface UpdateResult {
    data object Checking : UpdateResult
    data object Current : UpdateResult
    data class Available(val release: AppRelease) : UpdateResult
    data class Failed(val message: String) : UpdateResult
}

internal class AppUpdates : ViewModel() {
    var result by mutableStateOf<UpdateResult>(UpdateResult.Current)
        private set
    var available by mutableStateOf<AppRelease?>(null)
        private set

    init { check() }

    fun check() {
        if (result == UpdateResult.Checking) return
        result = UpdateResult.Checking
        viewModelScope.launch {
            result = try {
                val release = findAppUpdate()
                available = release
                if (release == null) UpdateResult.Current else UpdateResult.Available(release)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                UpdateResult.Failed(when (e) {
                    is SocketTimeoutException -> "连接 GitHub 超时，请稍后再试。"
                    is UnknownHostException -> "无法连接 GitHub，请检查网络后重试。"
                    is IOException -> e.localizedMessage ?: "无法读取发布信息，请重试。"
                    else -> "无法读取 GitHub 发布信息，请稍后再试。"
                })
            }
        }
    }
}

@Composable
internal fun UpdateBanner(release: AppRelease) {
    var showDetails by rememberSaveable(release.tag) { mutableStateOf(false) }
    Surface(onClick = { showDetails = true }, color = MaterialTheme.colorScheme.primaryContainer) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.SystemUpdate, null)
            Text("发现新版本 ${release.tag}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text("查看更新", style = MaterialTheme.typography.labelLarge)
            Icon(Icons.Outlined.ChevronRight, null)
        }
    }
    if (showDetails) UpdateDialog(UpdateResult.Available(release), onDismiss = { showDetails = false })
}

@Composable
internal fun UpdateDialog(result: UpdateResult, onDismiss: () -> Unit, onRetry: (() -> Unit)? = null) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val release = (result as? UpdateResult.Available)?.release
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (release == null) "检查更新" else "发现新版本 ${release.tag}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (result) {
                    UpdateResult.Checking -> {
                        Text("正在检查 GitHub 上的最新版本…")
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    UpdateResult.Current -> Text("当前版本 ${BuildConfig.VERSION_NAME} 已是最新版本。")
                    is UpdateResult.Failed -> Text(result.message)
                    is UpdateResult.Available -> {
                        Text("当前版本 ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
                        val title = result.release.title
                        if (title.isNotBlank() && title != result.release.tag) {
                            Text(title, style = MaterialTheme.typography.titleMedium)
                        }
                        Text(result.release.notes.ifBlank { "此版本未提供更新说明。" })
                    }
                }
            }
        },
        confirmButton = {
            when {
                release != null -> Button(onClick = {
                    try {
                        uriHandler.openUri(release.url)
                    } catch (_: IllegalArgumentException) {
                        Toast.makeText(context, "无法打开发布页，请检查是否安装了浏览器。", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("前往发布页") }
                result is UpdateResult.Failed && onRetry != null -> TextButton(onClick = onRetry) { Text("重试") }
                else -> TextButton(onClick = onDismiss) { Text("关闭") }
            }
        },
        dismissButton = {
            if (release != null || result is UpdateResult.Failed) TextButton(onClick = onDismiss) { Text("关闭") }
        })
}
