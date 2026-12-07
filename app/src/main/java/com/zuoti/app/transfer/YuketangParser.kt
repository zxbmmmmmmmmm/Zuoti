package com.zuoti.app.transfer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Base64
import com.zuoti.app.data.Choice
import com.zuoti.app.data.Question
import com.zuoti.app.data.QuestionType
import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

internal data class YuketangParsedExercise(val questions: List<Question>, val skipped: Int)

internal fun parseYuketangExerciseProblems(
    problems: JsonArray,
    courseId: String,
    chapterId: String,
    leafId: String,
    fontMap: Map<Char, Char>,
    baseUrl: String
): YuketangParsedExercise {
    val result = mutableListOf<Question>()
    var skipped = 0
    for ((index, element) in problems.withIndex()) {
        val obj = element as? JsonObject ?: run { skipped++; continue }
        val question = parseSingleProblem(obj, courseId, chapterId, leafId, index, fontMap, baseUrl)
        if (question == null) skipped++ else result += question
    }
    return YuketangParsedExercise(result, skipped)
}

private fun parseSingleProblem(
    row: JsonObject,
    courseId: String,
    chapterId: String,
    leafId: String,
    index: Int,
    fontMap: Map<Char, Char>,
    baseUrl: String
): Question? {
    val content = row["content"] as? JsonObject ?: return null
    val user = row["user"] as? JsonObject
    val problemId = row.stringField("problem_id")
        ?: content.stringField("ProblemID")
        ?: content.stringField("problem_id")
        ?: "${leafId}_$index"
    val questionId = "$courseId:p:$problemId"

    val body = parseYuketangRichHtml(content.stringField("Body").orEmpty(), fontMap, baseUrl)
    if (body.text.isBlank() && body.images.isEmpty()) return null

    val typeStr = content.stringField("Type").orEmpty()
    val problemType = content.intField("ProblemType") ?: content.intField("problem_type")

    val explainHtml = user?.stringField("explain")
        ?: content.stringField("RemarkRich")
        ?: content.stringField("Remark")
        ?: user?.stringField("remark")
        ?: ""
    val explainRich = parseYuketangRichHtml(explainHtml, fontMap, baseUrl)

    val type = when {
        typeStr.equals("SingleChoice", true) || problemType == 1 -> QuestionType.SINGLE
        typeStr.equals("MultipleChoice", true) || problemType == 2 -> QuestionType.MULTIPLE
        typeStr.equals("Judgement", true) || problemType == 6 -> QuestionType.TRUE_FALSE
        typeStr.equals("FillBlank", true) || problemType == 4 -> QuestionType.FILL
        typeStr.equals("ShortAnswer", true) || problemType == 5 -> QuestionType.WRITTEN
        else -> return null
    }

    return when (type) {
        QuestionType.SINGLE, QuestionType.MULTIPLE -> {
            val rawOptions = content["Options"] as? JsonArray ?: return null
            val choices = rawOptions.mapNotNull { item ->
                val opt = item as? JsonObject ?: return@mapNotNull null
                val key = opt.stringField("key")?.trim() ?: return@mapNotNull null
                val rich = parseYuketangRichHtml(opt.stringField("value").orEmpty(), fontMap, baseUrl)
                if (rich.text.isBlank() && rich.images.isEmpty()) return@mapNotNull null
                Choice(id = key, text = rich.text, images = rich.images)
            }
            if (choices.size < 2) return null
            val choiceIds = choices.map { it.id }.toSet()
            val rawAnswers = extractChoiceAnswers(user?.get("answer"), content["Answer"])
            val correctIds = rawAnswers.map { it.trim() }.filter { it in choiceIds }.distinct()
            if (correctIds.isEmpty()) return null
            val finalType = if (type == QuestionType.SINGLE && correctIds.size == 1) QuestionType.SINGLE
            else if (type == QuestionType.MULTIPLE) QuestionType.MULTIPLE
            else return null
            Question(
                id = questionId,
                chapterId = chapterId,
                type = finalType,
                prompt = body.text,
                position = index,
                options = choices,
                correctOptionIds = correctIds,
                explanation = explainRich.text,
                images = body.images,
                explanationImages = explainRich.images
            )
        }
        QuestionType.TRUE_FALSE -> {
            val rawAnswers = extractChoiceAnswers(user?.get("answer"), content["Answer"])
            val truth = rawAnswers.firstOrNull()?.let(::parseTruthAnswer) ?: return null
            Question(
                id = questionId,
                chapterId = chapterId,
                type = QuestionType.TRUE_FALSE,
                prompt = body.text,
                position = index,
                options = listOf(Choice("true", "正确"), Choice("false", "错误")),
                correctOptionIds = listOf(if (truth) "true" else "false"),
                explanation = explainRich.text,
                images = body.images,
                explanationImages = explainRich.images
            )
        }
        QuestionType.FILL -> {
            val blanks = extractFillBlankAnswers(user?.get("answer"), content, fontMap, baseUrl)
            if (blanks.isEmpty()) return null
            Question(
                id = questionId,
                chapterId = chapterId,
                type = QuestionType.FILL,
                prompt = body.text,
                position = index,
                acceptedAnswers = blanks,
                explanation = explainRich.text,
                images = body.images,
                explanationImages = explainRich.images
            )
        }
        QuestionType.WRITTEN -> {
            val directAnswerHtml = content.stringField("Answer")
                ?: extractWrittenAnswerHtml(user?.get("answer"))
                ?: ""
            val directRich = parseYuketangRichHtml(directAnswerHtml, fontMap, baseUrl)
            val hasDirect = directRich.text.isNotBlank() || directRich.images.isNotEmpty()
            val refRich = if (hasDirect) directRich else explainRich
            if (refRich.text.isBlank() && refRich.images.isEmpty()) return null
            val extraExplain = if (hasDirect) explainRich else RichContent("", emptyList())
            Question(
                id = questionId,
                chapterId = chapterId,
                type = QuestionType.WRITTEN,
                prompt = body.text,
                position = index,
                referenceAnswer = refRich.text,
                explanation = extraExplain.text,
                images = body.images,
                referenceAnswerImages = refRich.images,
                explanationImages = extraExplain.images
            )
        }
    }
}

private fun extractChoiceAnswers(userAnswer: JsonElement?, contentAnswer: JsonElement?): List<String> {
    fun fromElement(el: JsonElement?): List<String> = when (el) {
        is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
        is JsonPrimitive -> {
            val raw = el.contentOrNull?.trim().orEmpty()
            if (raw.isEmpty()) emptyList()
            else if (raw.equals("true", true) || raw.equals("false", true) || raw == "正确" || raw == "错误") listOf(raw)
            else raw.split(',', '，', ';', '；', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        }
        else -> emptyList()
    }
    return fromElement(userAnswer).ifEmpty { fromElement(contentAnswer) }
}

private fun parseTruthAnswer(raw: String): Boolean? = when (raw.trim().uppercase()) {
    "TRUE", "T", "1", "正确", "对", "√", "✓", "A" -> true
    "FALSE", "F", "0", "错误", "错", "×", "✗", "B" -> false
    else -> null
}

private fun extractFillBlankAnswers(
    userAnswer: JsonElement?,
    content: JsonObject,
    fontMap: Map<Char, Char>,
    baseUrl: String
): List<List<String>> {
    fun decodeValues(values: List<String>): List<String> = values.mapNotNull { raw ->
        val parsed = parseYuketangRichHtml(raw, fontMap, baseUrl).text.trim()
        parsed.takeIf { it.isNotEmpty() }
    }.distinct()

    fun fromElement(el: JsonElement?): List<List<String>> = when (el) {
        is JsonObject -> el.entries
            .sortedBy { it.key.toIntOrNull() ?: Int.MAX_VALUE }
            .mapNotNull { (_, value) ->
                val list = when (value) {
                    is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    is JsonPrimitive -> listOfNotNull(value.contentOrNull)
                    is JsonObject -> listOfNotNull(value.stringField("answer"))
                }
                decodeValues(list).takeIf { it.isNotEmpty() }
            }
        is JsonArray -> el.mapNotNull { item ->
            val list = when (item) {
                is JsonArray -> item.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                is JsonPrimitive -> listOfNotNull(item.contentOrNull)
                is JsonObject -> (item["Answers"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    ?: listOfNotNull(item.stringField("answer"))
            }
            decodeValues(list).takeIf { it.isNotEmpty() }
        }
        else -> emptyList()
    }

    val fromUser = fromElement(userAnswer)
    if (fromUser.isNotEmpty()) return fromUser

    val blanksArray = content["Blanks"] as? JsonArray
    if (blanksArray != null) {
        val fromBlanks = blanksArray.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val list = (obj["Answers"] as? JsonArray ?: obj["answers"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            decodeValues(list).takeIf { it.isNotEmpty() }
        }
        if (fromBlanks.isNotEmpty()) return fromBlanks
    }
    return emptyList()
}

private fun extractWrittenAnswerHtml(el: JsonElement?): String? = when (el) {
    is JsonPrimitive -> el.contentOrNull?.takeIf { it.isNotBlank() }
    is JsonObject -> el.stringField("content") ?: el.stringField("answer")
    is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString("\n").takeIf { it.isNotBlank() }
    else -> null
}

internal fun encodeImageBytesToDataUri(bytes: ByteArray, contentType: String?): String? {
    if (bytes.isEmpty()) return null
    val detectedMime = detectImageMime(bytes, contentType) ?: return null
    // Keep small original PNG/JPEG/WebP/GIF directly so diagrams stay razor-sharp.
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    if (bytes.size <= 140 * 1024 && bounds.outWidth <= 1400 && bounds.outHeight <= 1400) {
        return "data:$detectedMime;base64,${Base64.encodeToString(bytes, Base64.NO_WRAP)}"
    }
    // Downscale and compress larger images to stay lightweight inside JSON & SQLite.
    var sample = 1
    while (bounds.outWidth / sample > 1280 || bounds.outHeight / sample > 1280) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
    return try {
        val scaled = if (bitmap.width > 1280 || bitmap.height > 1280) {
            val ratio = 1280f / maxOf(bitmap.width, bitmap.height)
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * ratio).toInt().coerceAtLeast(1),
                (bitmap.height * ratio).toInt().coerceAtLeast(1), true)
        } else bitmap
        val out = ByteArrayOutputStream()
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        scaled.compress(format, 82, out)
        if (scaled !== bitmap) scaled.recycle()
        val encoded = out.toByteArray()
        val finalBytes = if (encoded.size < bytes.size) encoded else bytes
        val finalMime = if (encoded.size < bytes.size) "image/webp" else detectedMime
        "data:$finalMime;base64,${Base64.encodeToString(finalBytes, Base64.NO_WRAP)}"
    } finally {
        bitmap.recycle()
    }
}

private fun detectImageMime(bytes: ByteArray, contentType: String?): String? {
    if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
        bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) return "image/png"
    if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() &&
        bytes[2] == 0xFF.toByte()) return "image/jpeg"
    if (bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
        String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP") return "image/webp"
    if (bytes.size >= 6 && String(bytes, 0, 3, Charsets.US_ASCII) == "GIF") return "image/gif"
    val clean = contentType?.substringBefore(';')?.trim()?.lowercase()
    return clean?.takeIf { it.startsWith("image/") }
}

internal fun JsonObject.stringField(key: String): String? =
    (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

internal fun JsonObject.intField(key: String): Int? =
    (get(key) as? JsonPrimitive)?.intOrNull
        ?: (get(key) as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
