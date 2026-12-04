package com.zuoti.app.transfer

import com.zuoti.app.data.Choice
import com.zuoti.app.data.Question
import com.zuoti.app.data.QuestionType
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

private val sourceId = Regex("[A-Za-z0-9_-]+")
private val examParam = Regex("(?:^|[?&])examId=([A-Za-z0-9_-]+)(?=&|$)", RegexOption.IGNORE_CASE)
private val answerParam = Regex("(?:^|[?&])examAnswerId=([A-Za-z0-9_-]+)(?=&|$)", RegexOption.IGNORE_CASE)

internal fun parseXuexitongCourses(page: Document, school: String): List<XuexitongCourse> =
    page.select("ul.infoList > li[id]").mapNotNull { row ->
        val id = row.id()
        val title = row.selectFirst("div p span")?.text().orEmpty()
        if (sourceId.matches(id) && title.isNotBlank()) XuexitongCourse(id, title, school) else null
    }

internal fun parseXuexitongChapters(page: Document): List<Pair<String, String>> =
    page.select(".topicList > ul.con > li[id]").filter { sourceId.matches(it.id()) }.map { row ->
        val title = row.attr("title").ifBlank { row.selectFirst("[title]")?.attr("title").orEmpty() }
        row.id() to title.ifBlank { row.ownText().ifBlank { row.text() } }
    }.distinctBy { it.first }

internal fun parseXuexitongAttempt(url: String, page: Document): Pair<String, String>? {
    val currentExam = examParam.find(url)?.groupValues?.get(1)
    val exam = page.selectFirst("input[name=examId]")?.attr("value")?.takeIf(sourceId::matches)
    val answer = page.selectFirst("input[name=examAnswerId]")?.attr("value")
    if (exam != null && (currentExam == null || currentExam == exam) && answer != null && sourceId.matches(answer)) {
        return exam to answer
    }
    val expectedExam = currentExam ?: exam
    val links = sequenceOf(url) + Regex("[^\\s\"'<>]+")
        .findAll(Parser.unescapeEntities(page.outerHtml(), false)).map { it.value }
    return links.firstNotNullOfOrNull { link ->
        val examId = examParam.find(link)?.groupValues?.get(1) ?: return@firstNotNullOfOrNull null
        if (expectedExam != null && examId != expectedExam) return@firstNotNullOfOrNull null
        val answerId = answerParam.find(link)?.groupValues?.get(1) ?: return@firstNotNullOfOrNull null
        examId to answerId
    }
}

internal data class XuexitongQuestions(val questions: List<Question>, val skipped: Int)

private val viewPaper = Regex("""viewPaper\('(\d+)'\);?""")
private val startPaper = Regex("""goTest\('(\d+)',\s*(\d+),\s*(\d+),""")

internal fun findCreatedSelfTest(page: Document, title: String, courseId: String): Pair<String, String>? {
    val row = page.select(".bottomList li [onclick]").singleOrNull {
        it.selectFirst(".right-content .overHidden2")?.text() == title
    } ?: return null
    val args = startPaper.find(row.attr("onclick").trim()) ?: return null
    if (args.range.first != 0 || args.groupValues[1] != courseId) return null
    return args.groupValues[2] to args.groupValues[3]
}

internal fun parseCompletedSelfTests(page: Document): List<Pair<String, String>> =
    page.select(".bottomList li [onclick]").mapNotNull { row ->
        val id = viewPaper.matchEntire(row.attr("onclick").trim())?.groupValues?.get(1)
        val title = row.selectFirst(".right-content .overHidden2")?.text()
        if (id != null && !title.isNullOrBlank()) id to title else null
    }.distinctBy { it.first }

internal fun parseReviewedSelfTest(page: Document, chapterId: String,
    onQuestion: (List<String>?, Question?, String?) -> Unit = { _, _, _ -> },
    onProgress: (Int, Int) -> Unit = { _, _ -> }): XuexitongQuestions {
    val rows = page.select(".questionLi")
    val ids = mutableSetOf<String>()
    onProgress(0, rows.size)
    val questions = rows.mapIndexedNotNull { index, row ->
        val question = parseReviewedQuestion(row, chapterId, index)?.takeIf { ids.add(it.id) }
        onQuestion(reviewedIdentity(row), question, question?.let { reviewedChapterTitle(row) })
        val done = index + 1
        if (done % 16 == 0 || done == rows.size) onProgress(done, rows.size)
        question
    }.distinctBy { it.id }
    return XuexitongQuestions(questions, rows.size - questions.size)
}

private val chapterLabel = Regex("""^(?:所属章节|章节名称|章节)\s*[:：]\s*""")

private fun reviewedChapterTitle(row: Element): String? {
    val element = row.selectFirst("[data-chapter-name], .chapterName, .chapter-name")
    val title = row.attr("data-chapter-name").ifBlank { element?.attr("data-chapter-name").orEmpty() }
        .ifBlank { element?.text().orEmpty() }
    if (title.isNotBlank()) return title.replaceFirst(chapterLabel, "").questionText().ifBlank { null }

    // A label can be followed by a separate span containing the chapter name.
    for (label in row.select("*").filter { chapterLabel.containsMatchIn(it.ownText()) }) {
        if (label.closest(".mark_name, .qtDetail, .rightAnswerContent, .stuAnswerContent") != null) continue
        val name = label.text().replaceFirst(chapterLabel, "").ifBlank { label.nextElementSibling()?.text().orEmpty() }
        if (name.isNotBlank()) return name.questionText()
    }
    return null
}

private fun reviewedIdentity(row: Element): List<String>? {
    // Signed query parameters on media can change between two views of the same question.
    fun content(node: Element, option: Boolean): String {
        val text = node.text().questionText()
        val media = node.select("img, audio, video, source, math, svg").map {
            if (it.normalName() in setOf("math", "svg")) it.outerHtml()
            else it.attr("src").substringBefore('?').substringBefore('#')
        }.filter { it.isNotBlank() }
        return (listOf(if (option) text.replaceFirst(leadingOptionLabel, "") else text) + media).joinToString("\u0000")
    }
    val stem = row.selectFirst(".mark_name .qtContent") ?: return null
    val prompt = content(stem, false).takeIf(String::isNotBlank) ?: return null
    return listOf(row.selectFirst(".mark_name .colorShallow")?.text().orEmpty(), prompt) +
        row.select(".qtDetail > li").map { content(it, true) }.sorted()
}

private fun parseReviewedQuestion(row: Element, chapterId: String, index: Int): Question? {
    val id = row.attr("data").takeIf(sourceId::matches) ?: return null
    val stem = row.selectFirst(".mark_name .qtContent") ?: return null
    val type = row.selectFirst(".mark_name .colorShallow")?.text()?.trim('(', ')', '（', '）')
    val answers = row.select(".mark_answer .rightAnswerContent")
    val options = row.select(".qtDetail > li")
    if (stem.text().isBlank() || answers.isEmpty() || answers.any { it.text().isBlank() } ||
        (listOf(stem) + options + answers).any { it.selectFirst("img, math, audio, video, svg") != null }) {
        return null
    }
    val base = Question("$chapterId:$id", chapterId, QuestionType.WRITTEN, stem.text(), position = index)
    return when (type) {
        "单选题", "多选题" -> {
            val choices = options.mapIndexed { i, option ->
                val label = ('A' + i).toString()
                val match = optionLabel.find(option.text()) ?: return null
                if (match.range.first != 0 || match.groupValues[1] != label) return null
                Choice(label, option.text().substring(match.range.last + 1).trim())
            }
            val answer = answers.singleOrNull()?.text() ?: return null
            val selected = answer.filter { it in 'A'..'Z' }.map(Char::toString)
            if (!choiceAnswer.matches(answer) || selected.isEmpty() || selected.distinct() != selected ||
                choices.size < 2 || choices.any { it.text.isEmpty() } || !choices.map { it.id }.containsAll(selected) ||
                type == "单选题" && selected.size != 1) return null
            base.copy(type = if (type == "单选题") QuestionType.SINGLE else QuestionType.MULTIPLE,
                options = choices, correctOptionIds = selected.sorted())
        }
        "判断题" -> {
            val correct = answers.singleOrNull()?.text()?.let(::truthValue) ?: return null
            base.copy(type = QuestionType.TRUE_FALSE, options = listOf(Choice("true", "正确"), Choice("false", "错误")),
                correctOptionIds = listOf(correct.toString()))
        }
        "填空题" -> {
            val blanks = parseBlanks(answers.joinToString(" ") { it.text() }, 0) ?: return null
            base.copy(type = QuestionType.FILL, acceptedAnswers = blanks.map(::listOf))
        }
        "简答题", "论述题", "问答题", "计算题" -> base.copy(referenceAnswer = answers.joinToString("\n") { it.text() })
        else -> null
    }
}

private const val questionSelector = "div.zm_box.bgColor"
private const val answerSelector = "div.zr_bg"

internal fun parseXuexitongQuestions(page: Document, chapterId: String): XuexitongQuestions {
    val questions = mutableListOf<Question>()
    var skipped = 0
    var prompt: Element? = null
    var answers = mutableListOf<Element>()
    fun finishQuestion() {
        val node = prompt ?: return
        // Answer nodes belong to the preceding question until the next question begins.
        val question = answers.singleOrNull()?.let { parseQuestion(node, it, chapterId, questions.size + skipped) }
        if (question == null) skipped++ else questions += question
    }
    for (node in page.select("$questionSelector, $answerSelector")) {
        if (node.`is`(questionSelector)) {
            finishQuestion()
            prompt = node
            answers = mutableListOf()
        } else if (prompt != null) {
            answers.add(node)
        }
    }
    finishQuestion()
    return XuexitongQuestions(questions.distinctBy { it.id }, skipped)
}

private val questionNumber = Regex("^\\d+\\s*[、.．]\\s*")
private val typeLabel = Regex("^(?:[（(【\\[]\\s*(单选题|多选题|判断题|填空题|简答题|问答题|论述题|计算题)\\s*[）)】\\]]\\s*|" +
    "(单选题|多选题|判断题|填空题|简答题|问答题|论述题|计算题)\\s*[:：]\\s*)")
private val optionLabel = Regex("(?<![A-Za-z0-9])([A-Z])[.．、:：]\\s*")
private val leadingOptionLabel = Regex("^[A-Z][.．、:：]\\s*")
private val correctLabel = Regex("(?:正确答案|参考答案|标准答案)\\s*[:：]\\s*")
private val ownAnswerLabel = Regex("(?:我的答案|学生答案)\\s*[:：]")
private val explanationLabel = Regex("(?:答案解析|试题解析|解析)\\s*[:：]\\s*")
private val answerBoundary = Regex("(?:我的答案|学生答案|答案解析|试题解析|解析|得分)\\s*[:：]")
private val fillIndex = Regex("[（(]\\s*(\\d+)\\s*[）)]|第\\s*(\\d+)\\s*空\\s*[:：]")
private val blankMarker = Regex("[_＿]{2,}|[（(]\\s*[）)]")
private val choiceAnswer = Regex("[A-Z\\s,，、;；]+")

private fun parseQuestion(promptNode: Element, answerNode: Element, chapterId: String, position: Int): Question? {
    val stem = promptNode.clone().also { it.select(answerSelector).remove() }
    val media = "img[src], math, audio, video, svg"
    if (stem.selectFirst(media) != null || answerNode.selectFirst(media) != null) return null
    val source = stem.text().replaceFirst(questionNumber, "")
    val marker = typeLabel.find(source)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
    val content = source.replaceFirst(typeLabel, "").replaceFirst(questionNumber, "")
    val optionMarkers = optionLabel.findAll(content).toList()
    val labels = optionMarkers.map { it.groupValues[1] }
    val hasOptions = marker in setOf(null, "单选题", "多选题", "判断题") && labels.size >= 2 &&
        labels == List(labels.size) { ('A' + it).toString() }
    val options = if (hasOptions) optionMarkers.mapIndexed { index, match ->
        val end = optionMarkers.getOrNull(index + 1)?.range?.first ?: content.length
        Choice(labels[index], content.substring(match.range.last + 1, end).trim())
    } else emptyList()
    val prompt = (if (hasOptions) content.take(optionMarkers.first().range.first) else content).trim()
    if (prompt.isEmpty() || options.any { it.text.isBlank() }) return null

    val detail = answerNode.text()
    val correct = correctLabel.find(detail)
    if (correct == null && ownAnswerLabel.containsMatchIn(detail)) return null
    val answerText = detail.substring(correct?.let { it.range.last + 1 } ?: 0)
    val answer = answerText.substring(0, answerBoundary.find(answerText)?.range?.first ?: answerText.length).trim()
    if (answer.isEmpty()) return null
    val explanation = explanationLabel.find(detail)?.let {
        val text = detail.substring(it.range.last + 1)
        text.substring(0, answerBoundary.find(text)?.range?.first ?: text.length).trim()
    }.orEmpty()

    val base = Question("", chapterId, QuestionType.WRITTEN, prompt, explanation = explanation)
    val truth = truthValue(answer) ?: options.singleOrNull { it.id == answer.uppercase() }?.let { truthValue(it.text) }
    val question = when {
        marker == "判断题" || marker == null && options.isEmpty() && truth != null -> {
            val correctId = when (truth) {
                true -> "true"
                false -> "false"
                null -> return null
            }
            base.copy(type = QuestionType.TRUE_FALSE, options = listOf(Choice("true", "正确"), Choice("false", "错误")),
                correctOptionIds = listOf(correctId))
        }
        marker == "单选题" || marker == "多选题" || hasOptions -> {
            val upper = answer.uppercase()
            if (!choiceAnswer.matches(upper)) return null
            val selected = upper.filter { it in 'A'..'Z' }.map(Char::toString)
            if (selected.isEmpty() || selected.distinct().size != selected.size || !labels.containsAll(selected) || options.isEmpty() ||
                marker == "单选题" && selected.size != 1) return null
            val type = if (marker == "多选题" || selected.size > 1) QuestionType.MULTIPLE else QuestionType.SINGLE
            base.copy(type = type, options = options, correctOptionIds = selected.sorted())
        }
        marker == "填空题" || marker == null && blankMarker.containsMatchIn(prompt) -> {
            val blanks = parseBlanks(answer, blankMarker.findAll(prompt).count()) ?: return null
            base.copy(type = QuestionType.FILL, acceptedAnswers = blanks.map(::listOf))
        }
        else -> base.copy(referenceAnswer = answer)
    }
    // Display order and explanation can change without changing the question or its grading.
    val fingerprint = MessageDigest.getInstance("SHA-256")
        .digest(Json.encodeToString(question.copy(explanation = "")).toByteArray(Charsets.UTF_8)).toHexString()
    return question.copy(id = "$chapterId:$fingerprint", position = position)
}

private fun truthValue(answer: String): Boolean? = when (answer.uppercase()) {
    "正确", "对", "√", "✓", "TRUE", "T" -> true
    "错误", "错", "×", "✗", "FALSE", "F" -> false
    else -> null
}

private fun parseBlanks(answer: String, expected: Int): List<String>? {
    val markers = fillIndex.findAll(answer).toList()
    if (markers.isEmpty()) return if (expected <= 1) listOf(answer) else null
    val order = markers.map { it.groupValues[1].ifEmpty { it.groupValues[2] }.toIntOrNull() }
    if (markers.first().range.first != 0 || order != List(markers.size) { it + 1 } ||
        (expected > 0 && expected != markers.size)) return null
    val values = markers.mapIndexed { index, marker ->
        val end = markers.getOrNull(index + 1)?.range?.first ?: answer.length
        answer.substring(marker.range.last + 1, end).trim().trimEnd(';', '；').trimEnd()
    }
    return values.takeIf { it.all(String::isNotBlank) }
}
