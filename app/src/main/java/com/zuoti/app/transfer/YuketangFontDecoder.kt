package com.zuoti.app.transfer

import android.content.Context
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

internal data class RichContent(val text: String, val images: List<String>)

internal class YuketangFontDecoder(private val hashes: LongArray, private val chars: CharArray) {

    fun parseFontMap(ttfBytes: ByteArray): Map<Char, Char> {
        if (ttfBytes.size < 12) return emptyMap()
        val buf = ByteBuffer.wrap(ttfBytes).order(ByteOrder.BIG_ENDIAN)
        val numTables = buf.getShort(4).toInt() and 0xFFFF
        val tables = HashMap<String, Pair<Int, Int>>(numTables)
        for (i in 0 until numTables) {
            val off = 12 + i * 16
            if (off + 16 > ttfBytes.size) break
            val tag = String(ttfBytes, off, 4, Charsets.US_ASCII)
            val offset = buf.getInt(off + 8)
            val length = buf.getInt(off + 12)
            if (offset >= 0 && length >= 0 && offset.toLong() + length.toLong() <= ttfBytes.size) {
                tables[tag] = offset to length
            }
        }
        val head = tables["head"] ?: return emptyMap()
        val maxp = tables["maxp"] ?: return emptyMap()
        val locaTable = tables["loca"] ?: return emptyMap()
        val cmapTable = tables["cmap"] ?: return emptyMap()
        val glyfTable = tables["glyf"] ?: return emptyMap()

        if (head.second < 52 || maxp.second < 6) return emptyMap()
        val indexToLocFormat = buf.getShort(head.first + 50).toInt()
        val numGlyphs = buf.getShort(maxp.first + 4).toInt() and 0xFFFF
        if (numGlyphs <= 0) return emptyMap()

        val loca = IntArray(numGlyphs + 1)
        for (i in 0..numGlyphs) {
            loca[i] = if (indexToLocFormat == 0) {
                val p = locaTable.first + i * 2
                if (p + 2 > ttfBytes.size) return emptyMap()
                (buf.getShort(p).toInt() and 0xFFFF) * 2
            } else {
                val p = locaTable.first + i * 4
                if (p + 4 > ttfBytes.size) return emptyMap()
                buf.getInt(p)
            }
        }

        val cpToGid = parseCmap(buf, cmapTable.first, ttfBytes.size)
        if (cpToGid.isEmpty()) return emptyMap()

        val sha256 = MessageDigest.getInstance("SHA-256")
        val result = HashMap<Char, Char>(cpToGid.size)
        for ((cp, gid) in cpToGid) {
            if (cp !in 0..0xFFFF || gid < 0 || gid >= numGlyphs) continue
            val gStart = glyfTable.first + loca[gid]
            val gEnd = glyfTable.first + loca[gid + 1]
            if (gStart < 0 || gEnd <= gStart || gEnd > ttfBytes.size) continue
            sha256.reset()
            sha256.update(ttfBytes, gStart, gEnd - gStart)
            val digest = sha256.digest()
            val key = readLongBE(digest, 0)
            val real = lookup(key) ?: continue
            result[cp.toChar()] = real
        }
        return result
    }

    private fun lookup(unsignedKey: Long): Char? {
        var low = 0
        var high = hashes.size - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val cmp = java.lang.Long.compareUnsigned(hashes[mid], unsignedKey)
            when {
                cmp < 0 -> low = mid + 1
                cmp > 0 -> high = mid - 1
                else -> return chars[mid]
            }
        }
        return null
    }

    private fun parseCmap(buf: ByteBuffer, cmapOff: Int, limit: Int): Map<Int, Int> {
        if (cmapOff + 4 > limit) return emptyMap()
        val numSub = buf.getShort(cmapOff + 2).toInt() and 0xFFFF
        val map = HashMap<Int, Int>()
        for (i in 0 until numSub) {
            val rec = cmapOff + 4 + i * 8
            if (rec + 8 > limit) break
            val subOff = cmapOff + buf.getInt(rec + 4)
            if (subOff < 0 || subOff + 2 > limit) continue
            when (buf.getShort(subOff).toInt() and 0xFFFF) {
                4 -> parseCmapFormat4(buf, subOff, limit, map)
                12 -> parseCmapFormat12(buf, subOff, limit, map)
            }
        }
        return map
    }

    private fun parseCmapFormat4(buf: ByteBuffer, subOff: Int, limit: Int, out: MutableMap<Int, Int>) {
        if (subOff + 14 > limit) return
        val segCount = (buf.getShort(subOff + 6).toInt() and 0xFFFF) / 2
        val endCodes = subOff + 14
        val startCodes = endCodes + segCount * 2 + 2
        val idDeltas = startCodes + segCount * 2
        val idRangeOffsets = idDeltas + segCount * 2
        if (idRangeOffsets + segCount * 2 > limit) return
        for (s in 0 until segCount) {
            val end = buf.getShort(endCodes + s * 2).toInt() and 0xFFFF
            val start = buf.getShort(startCodes + s * 2).toInt() and 0xFFFF
            if (start == 0xFFFF) break
            val delta = buf.getShort(idDeltas + s * 2).toInt()
            val rangeOff = buf.getShort(idRangeOffsets + s * 2).toInt() and 0xFFFF
            for (c in start..end) {
                val gid = if (rangeOff == 0) {
                    (c + delta) and 0xFFFF
                } else {
                    val addr = idRangeOffsets + s * 2 + rangeOff + (c - start) * 2
                    if (addr < 0 || addr + 2 > limit) 0
                    else {
                        val raw = buf.getShort(addr).toInt() and 0xFFFF
                        if (raw != 0) (raw + delta) and 0xFFFF else 0
                    }
                }
                if (gid != 0 && c !in out) out[c] = gid
            }
        }
    }

    private fun parseCmapFormat12(buf: ByteBuffer, subOff: Int, limit: Int, out: MutableMap<Int, Int>) {
        if (subOff + 16 > limit) return
        val nGroups = buf.getInt(subOff + 12)
        for (g in 0 until nGroups) {
            val go = subOff + 16 + g * 12
            if (go + 12 > limit) break
            val start = buf.getInt(go)
            val end = buf.getInt(go + 4)
            val startGid = buf.getInt(go + 8)
            if (start < 0 || end < start || end > 0x10FFFF) continue
            for (c in start..end) {
                val gid = startGid + (c - start)
                if (gid != 0 && c !in out) out[c] = gid
            }
        }
    }

    companion object {
        @Volatile
        private var cached: YuketangFontDecoder? = null

        fun fromAssets(context: Context): YuketangFontDecoder {
            cached?.let { return it }
            synchronized(this) {
                cached?.let { return it }
                val decoder = context.applicationContext.assets.open("yuketang_font_map.bin").use { input ->
                    val data = DataInputStream(input.buffered())
                    val count = data.readInt()
                    val hashes = LongArray(count)
                    val chars = CharArray(count)
                    for (i in 0 until count) {
                        hashes[i] = data.readLong()
                        chars[i] = data.readUnsignedShort().toChar()
                    }
                    YuketangFontDecoder(hashes, chars)
                }
                cached = decoder
                return decoder
            }
        }
    }
}

private fun readLongBE(bytes: ByteArray, offset: Int): Long {
    var value = 0L
    for (i in 0 until 8) {
        value = (value shl 8) or (bytes[offset + i].toLong() and 0xFFL)
    }
    return value
}

private val blockTags = setOf("p", "div", "li", "tr", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote")
private val multiSpaces = Regex("[ \\t\\u00a0\\u200b]+")
private val multiNewlines = Regex("\\n{3,}")

internal fun parseYuketangRichHtml(html: String, fontMap: Map<Char, Char>, baseUrl: String): RichContent {
    if (html.isBlank()) return RichContent("", emptyList())
    val doc = Jsoup.parseBodyFragment(html, baseUrl)
    val images = mutableListOf<String>()
    val text = StringBuilder()

    fun walk(node: Node, encrypted: Boolean) {
        when (node) {
            is TextNode -> {
                val raw = node.wholeText
                if (encrypted && fontMap.isNotEmpty()) {
                    for (ch in raw) text.append(fontMap[ch] ?: ch)
                } else {
                    text.append(raw)
                }
            }
            is Element -> {
                val tag = node.normalName()
                if (tag == "script" || tag == "style") return
                if (tag == "img") {
                    val src = node.absUrl("src").ifBlank { node.attr("src").trim() }
                    if (src.startsWith("https://", true) || src.startsWith("http://", true) ||
                        src.startsWith("data:image/", true)) {
                        images += src
                    }
                    return
                }
                if (tag == "br") {
                    text.append('\n')
                    return
                }
                if (node.hasClass("blank-item")) {
                    text.append(" ____ ")
                    return
                }
                val isBlock = tag in blockTags
                if (isBlock && text.isNotEmpty() && text.last() != '\n') {
                    text.append('\n')
                }
                val nextEncrypted = encrypted || node.hasClass("xuetangx-com-encrypted-font")
                for (child in node.childNodes()) {
                    walk(child, nextEncrypted)
                }
                if (isBlock && text.isNotEmpty() && text.last() != '\n') {
                    text.append('\n')
                }
            }
        }
    }

    walk(doc.body(), false)
    val cleaned = text.toString()
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .lines()
        .map { it.replace(multiSpaces, " ").trim() }
        .joinToString("\n")
        .replace(multiNewlines, "\n\n")
        .trim()
    return RichContent(cleaned, images)
}
