package com.zuoti.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
private const val MAX_BITMAP_EDGE = 2048

internal object QuestionImageCache {
    private val cache = object : LruCache<String, ImageBitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            ((value.width.toLong() * value.height.toLong() * 4L) / 1024L).toInt().coerceAtLeast(1)
    }

    suspend fun load(context: Context, source: String): ImageBitmap? {
        val trimmed = source.trim()
        if (trimmed.isEmpty()) return null
        val key = sha256(trimmed)
        cache.get(key)?.let { return it }
        val decoded = withContext(Dispatchers.IO) {
            val bytes = readBytes(context.applicationContext, trimmed, key) ?: return@withContext null
            decodeBitmap(bytes)?.asImageBitmap()
        } ?: return null
        cache.put(key, decoded)
        return decoded
    }

    private fun readBytes(context: Context, source: String, key: String): ByteArray? {
        if (source.startsWith("data:", ignoreCase = true)) {
            val payload = source.substringAfter("base64,", "")
            if (payload.isBlank()) return null
            return runCatching { Base64.decode(payload, Base64.DEFAULT) }.getOrNull()
        }
        val dir = File(context.cacheDir, "question-images")
        val file = File(dir, "$key.img")
        if (file.isFile && file.length() > 0) {
            runCatching { return file.readBytes() }
        }
        return runCatching {
            val conn = (URL(source).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                val out = ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > MAX_IMAGE_BYTES) return@runCatching null
                    }
                }
                val bytes = out.toByteArray()
                if (bytes.isNotEmpty()) {
                    dir.mkdirs()
                    runCatching { file.writeBytes(bytes) }
                }
                bytes
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private fun decodeBitmap(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > MAX_BITMAP_EDGE || bounds.outHeight / sample > MAX_BITMAP_EDGE) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).toHexString()
}

@Composable
internal fun QuestionImageGallery(
    images: List<String>,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    if (images.isEmpty()) return
    var zoomed by remember { mutableStateOf<ImageBitmap?>(null) }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        images.forEach { source ->
            QuestionImageItem(source = source, compact = compact, onZoom = { zoomed = it })
        }
    }
    zoomed?.let { bitmap ->
        ImageZoomDialog(bitmap = bitmap, onDismiss = { zoomed = null })
    }
}

@Composable
private fun QuestionImageItem(source: String, compact: Boolean, onZoom: (ImageBitmap) -> Unit) {
    val context = LocalContext.current
    var retryKey by remember(source) { mutableIntStateOf(0) }
    var loading by remember(source, retryKey) { mutableStateOf(true) }
    var bitmap by remember(source, retryKey) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(source, retryKey) {
        loading = true
        bitmap = QuestionImageCache.load(context, source)
        loading = false
    }

    val loaded = bitmap
    val maxHeight = if (compact) 180.dp else 320.dp
    when {
        loaded != null -> {
            // White card backing keeps transparent engineering diagrams readable in dark mode.
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = Color.White,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .clip(MaterialTheme.shapes.medium)
                    .clickable { onZoom(loaded) }
            ) {
                val aspect = (loaded.width.toFloat() / loaded.height.coerceAtLeast(1).toFloat()).coerceIn(0.4f, 4f)
                Image(
                    bitmap = loaded,
                    contentDescription = "题目配图，点击放大",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp, max = maxHeight)
                        .aspectRatio(aspect, matchHeightConstraintsFirst = false)
                        .padding(6.dp)
                )
            }
        }
        loading -> {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth().height(if (compact) 72.dp else 112.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                }
            }
        }
        else -> {
            Surface(
                onClick = { retryKey++ },
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Outlined.BrokenImage, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("图片加载失败，点击重试", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun ImageZoomDialog(bitmap: ImageBitmap, onDismiss: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.92f))
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 5f)
                        scale = nextScale
                        offset = if (nextScale <= 1.01f) Offset.Zero else offset + pan
                    }
                }
        ) {
            Box(
                Modifier
                    .align(Alignment.Center)
                    .padding(16.dp)
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y
                    )
                    .clip(MaterialTheme.shapes.medium)
                    .background(Color.White)
                    .padding(8.dp)
            ) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "放大查看图片",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            FilledTonalIconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(16.dp)
            ) {
                Icon(Icons.Outlined.Close, "关闭大图")
            }
        }
    }
}
