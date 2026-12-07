package com.zuoti.app.transfer

import com.zuoti.app.data.Attempt
import com.zuoti.app.data.PracticeMode
import com.zuoti.app.data.Question
import com.zuoti.app.data.QuestionType
import com.zuoti.app.data.gradeAnswer
import com.zuoti.app.data.isAnswerComplete
import com.zuoti.app.data.isValidDraftAnswer
import java.net.URI

private val dataImageUri = Regex("^data:image/[A-Za-z0-9.+-]+;base64,[A-Za-z0-9+/=\\r\\n\\s]+$")

internal fun isValidImageSource(source: String): Boolean {
    val value = source.trim()
    if (value.isEmpty()) return false
    if (value.startsWith("data:", ignoreCase = true)) {
        return dataImageUri.matches(value) && value.substringAfter("base64,").any { !it.isWhitespace() }
    }
    val uri = runCatching { URI(value) }.getOrNull() ?: return false
    return (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) && !uri.host.isNullOrBlank()
}

private fun validateImages(images: List<String>, path: String) {
    images.forEachIndexed { i, src ->
        require(isValidImageSource(src)) { "${path}[${i}] 应为有效的 data:image/...;base64,... 数据或 http/https 图片地址。" }
    }
}

private fun <T> indexRows(rows: List<T>, path: String, id: (T) -> String): Map<String, T> {
    val indexed = HashMap<String, T>(rows.size)
    rows.forEachIndexed { i, row ->
        val key = id(row)
        require(key.isNotBlank()) { "${path}[${i}] 的 ID 为空。" }
        require(indexed.put(key, row) == null) { "${path}[${i}] 的 ID「${key}」重复。" }
    }
    return indexed
}

private fun validateKeywords(keywords: List<String>, text: String, path: String) {
    keywords.forEachIndexed { i, word ->
        require(word.isNotBlank() && word in text) { "${path}.keywords[${i}] 应为原文中的非空片段。" }
    }
}

internal fun validateBank(file: TransferFile) {
    val courses = indexRows(file.courses, "courses") { it.id }
    val chapters = indexRows(file.chapters, "chapters") { it.id }
    indexRows(file.questions, "questions") { it.id }
    file.courses.forEachIndexed { i, course ->
        require(course.title.isNotBlank()) { "courses[${i}].title 不能为空。" }
    }
    file.chapters.forEachIndexed { i, chapter ->
        require(chapter.title.isNotBlank()) { "chapters[${i}].title 不能为空。" }
        require(chapter.courseId in courses) { "chapters[${i}].courseId 找不到课程「${chapter.courseId}」。" }
    }
    file.questions.forEachIndexed { i, q ->
        val path = "questions[${i}]"
        require(q.chapterId in chapters) { "${path}.chapterId 找不到章节「${q.chapterId}」。" }
        require(q.prompt.isNotBlank() || q.images.isNotEmpty()) { "${path}.prompt 和 images 不能同时为空。" }
        validateKeywords(q.keywords, q.prompt, path)
        validateImages(q.images, "${path}.images")
        validateImages(q.referenceAnswerImages, "${path}.referenceAnswerImages")
        validateImages(q.explanationImages, "${path}.explanationImages")
        when (q.type) {
            QuestionType.SINGLE, QuestionType.MULTIPLE, QuestionType.TRUE_FALSE -> {
                val choices = indexRows(q.options, "${path}.options") { it.id }
                q.options.forEachIndexed { j, choice ->
                    validateKeywords(choice.keywords, choice.text, "${path}.options[${j}]")
                    validateImages(choice.images, "${path}.options[${j}].images")
                }
                require(choices.size >= 2 && q.options.all { it.text.isNotBlank() || it.images.isNotEmpty() }) {
                    "${path}.options 至少需要两个有选项文字或图片的选项。"
                }
                require(q.correctOptionIds.isNotEmpty() && q.correctOptionIds.all { it in choices } &&
                    q.correctOptionIds.distinct().size == q.correctOptionIds.size) {
                    "${path}.correctOptionIds 应包含本题有效且不重复的选项 ID。"
                }
                if (q.type == QuestionType.TRUE_FALSE) {
                    require(q.options.size == 2 && q.options.map { it.text }.toSet() == setOf("正确", "错误")) {
                        "${path}.options 判断题需要「正确」和「错误」各一个选项。"
                    }
                }
                require(q.type == QuestionType.MULTIPLE || q.correctOptionIds.size == 1) {
                    "${path}.correctOptionIds 单选题和判断题需要一个正确选项。"
                }
                require(q.acceptedAnswers.isEmpty()) { "${path}.acceptedAnswers 仅用于填空题。" }
                require(q.referenceAnswerImages.isEmpty()) { "${path}.referenceAnswerImages 仅用于解答题。" }
            }
            QuestionType.FILL -> {
                require(q.acceptedAnswers.isNotEmpty() &&
                    q.acceptedAnswers.all { blank -> blank.isNotEmpty() && blank.all { it.isNotBlank() } }) {
                    "${path}.acceptedAnswers 应为每一空提供至少一个非空答案。"
                }
                require(q.options.isEmpty() && q.correctOptionIds.isEmpty()) { "${path} 的填空题包含多余的选项。" }
                require(q.referenceAnswerImages.isEmpty()) { "${path}.referenceAnswerImages 仅用于解答题。" }
            }
            QuestionType.WRITTEN -> {
                require(q.referenceAnswer.isNotBlank() || q.referenceAnswerImages.isNotEmpty()) {
                    "${path}.referenceAnswer 和 referenceAnswerImages 不能同时为空。"
                }
                require(q.options.isEmpty() && q.correctOptionIds.isEmpty() && q.acceptedAnswers.isEmpty()) {
                    "${path} 的解答题包含多余的选项或填空答案。"
                }
            }
        }
    }
}

private fun validateAnswerShape(q: Question, answer: List<String>, path: String) {
    require(isValidDraftAnswer(q, answer)) { "${path}.answer 与题目「${q.id}」的题型或选项不符。" }
}

internal fun validateAttempts(attempts: List<Attempt>, questions: Map<String, Question>) {
    indexRows(attempts, "attempts") { it.id }
    attempts.forEachIndexed { i, attempt ->
        val path = "attempts[${i}]"
        val q = questions[attempt.questionId]
            ?: error("${path}.questionId 找不到题目「${attempt.questionId}」，请先导入对应题库。")
        validateAnswerShape(q, attempt.answer, path)
        require(attempt.submittedAt >= 0L) { "${path}.submittedAt 应为 Unix 毫秒时间戳。" }
        val partialExamAnswer = attempt.mode == PracticeMode.EXAM && q.type == QuestionType.FILL &&
            attempt.answer.any { it.isNotBlank() }
        val blankAllowed = attempt.mode != PracticeMode.EXAM || q.type == QuestionType.SINGLE || q.type == QuestionType.TRUE_FALSE
        val blankSubmission = blankAllowed && attempt.answer.all { it.isBlank() } &&
            attempt.correct == false
        require(blankSubmission || partialExamAnswer || isAnswerComplete(q, attempt.answer)) {
            "${path}.answer 缺少已提交的答案。"
        }
        require(q.type == QuestionType.WRITTEN || gradeAnswer(q, attempt.answer) == attempt.correct) {
            "${path}.correct 与题目「${q.id}」的自动判分不一致。"
        }
    }
}

internal fun validatePracticeState(file: TransferFile, questions: Map<String, Question>) {
    indexRows(file.favorites, "favorites") { it.questionId }
    file.favorites.forEachIndexed { i, favorite ->
        require(favorite.questionId in questions) { "favorites[${i}].questionId 找不到题目「${favorite.questionId}」。" }
    }
    val sessions = indexRows(file.sessions, "sessions") { it.id }
    val courses = file.courses.map { it.id }.toSet()
    val chapters = file.chapters.associateBy { it.id }
    val sessionQuestions = file.sessions.associate { it.id to it.questionIds.toSet() }
    val activeExamCourses = HashSet<String>()
    file.sessions.forEachIndexed { i, s ->
        val path = "sessions[${i}]"
        require(s.courseId in courses) { "${path}.courseId 找不到课程「${s.courseId}」。" }
        require(s.index in s.questionIds.indices) { "${path}.index 超出题序范围。" }
        require(sessionQuestions.getValue(s.id).size == s.questionIds.size) { "${path}.questionIds 含有重复题目。" }
        require(s.questionIds.all { chapters[questions[it]?.chapterId]?.courseId == s.courseId }) {
            "${path}.questionIds 含有缺失的题目或其他课程的题目。"
        }
        if (s.chapterId != null) {
            require(chapters[s.chapterId]?.courseId == s.courseId &&
                s.questionIds.all { questions[it]?.chapterId == s.chapterId }) {
                "${path}.chapterId 与课程或题序不符。"
            }
        }
        require(s.startedAt >= 0 && s.updatedAt >= 0 && (s.deadline ?: 0L) >= 0 && (s.finishedAt ?: 0L) >= 0) {
            "${path} 的时间应为 Unix 毫秒时间戳。"
        }
        if (s.mode == PracticeMode.EXAM && s.finishedAt == null) {
            require(activeExamCourses.add(s.courseId)) { "${path} 存在同一课程的第二场未结束考试。" }
        }
        require(s.deadline == null || s.mode == PracticeMode.EXAM) { "${path}.deadline 仅用于模拟考试。" }
        require(!s.showAnswersImmediately || s.mode == PracticeMode.EXAM) {
            "${path}.showAnswersImmediately 仅用于模拟考试。"
        }
    }
    val attempts = file.attempts.associateBy { it.id }
    val used = HashSet<Pair<String, String>>()
    val linkedAttempts = HashSet<String>()
    file.sessionAnswers.forEachIndexed { i, row ->
        val path = "sessionAnswers[${i}]"
        val session = sessions[row.sessionId] ?: error("${path}.sessionId 找不到练习「${row.sessionId}」。")
        require(used.add(row.sessionId to row.questionId)) { "${path} 含有重复的练习与题目组合。" }
        require(row.questionId in sessionQuestions.getValue(session.id)) { "${path}.questionId 不在这次练习的题序中。" }
        validateAnswerShape(questions.getValue(row.questionId), row.answer, path)
        if (session.mode == PracticeMode.EXAM && session.finishedAt != null && row.answer.any { it.isNotBlank() }) {
            require(row.attemptId != null) { "${path}.attemptId 缺少已交卷答案的作答记录。" }
        }
        row.attemptId?.let { id ->
            val attempt = attempts[id] ?: error("${path}.attemptId 找不到作答记录「${id}」。")
            require(attempt.questionId == row.questionId && attempt.mode == session.mode && attempt.answer == row.answer) {
                "${path}.attemptId 引用的记录与本题答案或模式不符。"
            }
            require(linkedAttempts.add(id)) { "${path}.attemptId 重复引用作答记录「${id}」。" }
            require(session.submitsEachAnswer || session.finishedAt != null) {
                "${path}.attemptId 引用的考试尚未交卷。"
            }
        }
    }
}
