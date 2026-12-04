package com.zuoti.app.update

import android.net.Uri
import com.zuoti.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

private const val REPOSITORY = "zxbmmmmmmmmm/Zuoti"
internal const val REPOSITORY_URL = "https://github.com/$REPOSITORY"

internal data class AppRelease(val tag: String, val title: String, val notes: String) {
    val url get() = "$REPOSITORY_URL/releases/tag/${Uri.encode(tag)}"
}

internal suspend fun findAppUpdate(): AppRelease? = withContext(Dispatchers.IO) {
    val connection = URL("https://api.github.com/repos/$REPOSITORY/releases/latest")
        .openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 8_000
        connection.readTimeout = 10_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "Zuoti/${BuildConfig.VERSION_NAME}")
        when (val status = connection.responseCode) {
            HttpURLConnection.HTTP_OK -> Unit
            HttpURLConnection.HTTP_NOT_FOUND -> throw IOException("未找到公开的正式发布版本。")
            HttpURLConnection.HTTP_FORBIDDEN, 429 -> throw IOException("GitHub 暂时限制了访问，请稍后再试。")
            else -> throw IOException("GitHub 返回 HTTP $status，请稍后再试。")
        }
        val json = JSONObject(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        val tag = json.getString("tag_name")
        if (compareVersions(tag, BuildConfig.VERSION_NAME) <= 0) return@withContext null
        fun field(name: String) = if (json.isNull(name)) "" else json.getString(name).trim()
        AppRelease(tag, field("name"), field("body"))
    } finally {
        connection.disconnect()
    }
}

private val versionPattern = Regex(
    """[vV]?(\d+(?:\.\d+)*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?"""
)

private fun compareVersions(left: String, right: String): Int {
    fun parse(value: String) = versionPattern.matchEntire(value.trim())?.groupValues
        ?: throw IOException("无法识别版本号「$value」。")
    val a = parse(left)
    val b = parse(right)
    val aCore = a[1].split('.')
    val bCore = b[1].split('.')
    for (i in 0 until maxOf(aCore.size, bCore.size)) {
        val order = aCore.getOrElse(i) { "0" }.toBigInteger().compareTo(bCore.getOrElse(i) { "0" }.toBigInteger())
        if (order != 0) return order
    }
    if (a[2].isEmpty() || b[2].isEmpty()) return a[2].isEmpty().compareTo(b[2].isEmpty())
    val aPre = a[2].split('.')
    val bPre = b[2].split('.')
    for (i in 0 until minOf(aPre.size, bPre.size)) {
        val x = aPre[i].takeIf { it.all(Char::isDigit) }?.toBigInteger()
        val y = bPre[i].takeIf { it.all(Char::isDigit) }?.toBigInteger()
        val order = when {
            x != null && y != null -> x.compareTo(y)
            x != null -> -1
            y != null -> 1
            else -> aPre[i].compareTo(bPre[i])
        }
        if (order != 0) return order
    }
    return aPre.size.compareTo(bPre.size)
}
