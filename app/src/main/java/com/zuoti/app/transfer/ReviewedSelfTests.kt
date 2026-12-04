package com.zuoti.app.transfer

import com.zuoti.app.data.Chapter
import com.zuoti.app.data.Course
import com.zuoti.app.data.Question
import com.zuoti.app.data.selfTestChapter

private val whitespace = Regex("[\\s\\u00a0]+")
internal fun String.questionText() = trim().replace(whitespace, " ")

// Option letters and question IDs belong to the individual paper.
internal fun Question.reviewKey() = copy(id = "", chapterId = "", position = 0, prompt = prompt.questionText(),
    options = options.map { it.copy(id = (it.id in correctOptionIds).toString(), text = it.text.questionText(),
        keywords = emptyList(), explanation = "") }.sortedWith(compareBy({ it.text }, { it.id })),
    correctOptionIds = emptyList(), acceptedAnswers = acceptedAnswers.map { blank -> blank.map { it.questionText() }.sorted() },
    referenceAnswer = referenceAnswer.questionText(), keywords = emptyList(), explanation = "")

internal fun selfTestBank(course: Course, questions: Collection<Question>,
    sourceChapters: Collection<Chapter> = emptyList()): TransferFile {
    val byId = sourceChapters.associateBy { it.id }
    val grouped = questions.groupBy { byId[it.chapterId] ?: selfTestChapter(course.id, it.type) }
    val chapters = grouped.keys.sortedWith(compareBy({ it.id !in byId }, { it.position }))
    val rows = chapters.flatMap { chapter ->
        grouped.getValue(chapter).mapIndexed { i, q -> q.copy(chapterId = chapter.id, position = i) }
    }
    return TransferFile(1, FileKind.QUESTION_BANK, listOf(course),
        chapters.mapIndexed { i, chapter -> chapter.copy(position = i) }, rows)
}

internal class ReviewedSelfTests(course: XuexitongCourse) {
    val course = Course("xxt:${course.key}", course.title)
    private val unique = linkedMapOf<Question, Question>()
    private val chapters = linkedMapOf<String, Chapter>()
    private val recognized = mutableSetOf<List<String>>()
    private val skippedOnly = mutableSetOf<List<String>>()
    private val papers = mutableSetOf<String>()
    private var duplicates = 0
    private var skipped = 0
    private var emptyPapers = 0

    val size get() = synchronized(this) { unique.size }
    val coverage get() = synchronized(this) { unique.size + skippedOnly.size }
    fun hasPaper(id: String) = synchronized(this) { id in papers }

    @Synchronized fun add(identity: List<String>?, question: Question?, chapterTitle: String? = null) {
        if (question == null) {
            skipped++
            if (identity != null && identity !in recognized) skippedOnly.add(identity)
        } else {
            if (identity != null) {
                recognized.add(identity)
                skippedOnly.remove(identity)
            }
            val key = question.reviewKey()
            val previous = unique[key]
            if (previous != null) duplicates++
            if (previous == null || chapterTitle != null && previous.chapterId !in chapters) {
                val retained = previous ?: question
                unique[key] = if (chapterTitle == null) retained else {
                    val id = "${course.id}:chapter:$chapterTitle"
                    chapters.getOrPut(id) { Chapter(id, course.id, chapterTitle, chapters.size) }
                    retained.copy(chapterId = id)
                }
            }
        }
    }

    @Synchronized fun finishPaper(id: String, empty: Boolean) {
        papers.add(id)
        if (empty) emptyPapers++
    }

    @Synchronized fun bank(note: String? = null): XuexitongBank {
        if (unique.isEmpty()) throw XuexitongException("已读取的答卷中没有可导入且带参考答案的题目。")
        val summary = listOfNotNull(note, "已加载 ${unique.size} 道题，合并 ${duplicates} 道重复题。").joinToString(" ")
        return XuexitongBank(selfTestBank(course, unique.values, chapters.values), emptyPapers, skipped, summary)
    }
}
