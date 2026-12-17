package com.zuoti.app.data

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.room.withTransaction
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest

class PracticeRepository(private val db: ZuotiDatabase) {
    private val dao = db.dao()

    private fun <T : Any> paged(source: () -> PagingSource<Int, T>): Flow<PagingData<T>> =
        Pager(PagingConfig(pageSize = 30, initialLoadSize = 30, enablePlaceholders = false),
            pagingSourceFactory = source).flow

    fun courses(search: String = "") = paged { dao.courses(search.trim()) }
    fun course(id: String) = dao.course(id)
    suspend fun deleteCourse(id: String) = dao.deleteCourse(id)
    suspend fun clearCourseRecords(courseId: String) = db.withTransaction {
        dao.deleteCourseSessions(courseId)
        dao.deleteCourseAttempts(courseId)
    }

    fun chapters(courseId: String) = paged { dao.chapters(courseId) }
    fun chapterList(courseId: String) = dao.chapterList(courseId)
    fun examQuestionCounts(courseId: String) = dao.examQuestionCounts(courseId)
    fun examHistory(courseId: String) = dao.examHistory(courseId)
    fun hasWrongQuestions(courseId: String, chapterId: String?) =
        dao.hasQuestions(courseId, chapterId, QuestionFilter.WRONG.name).distinctUntilChanged()
    fun questions(courseId: String?, filter: QuestionFilter, search: String = "") =
        paged { dao.questions(courseId, filter.name, search.trim()) }
    fun history(questionId: String) = paged { dao.history(questionId) }
    fun wrongBook(courseId: String?, search: String) = paged { dao.wrongBook(courseId, search.trim()) }
    fun browseQuestions(courseId: String, chapterId: String?) = dao.browseQuestions(courseId, chapterId)
    fun paperQuestions(ids: List<String>) = db.invalidationTracker.createFlow("questions").map {
        db.withTransaction { ids.chunked(900).flatMap { dao.questionsByIds(it) }.associateBy { it.id } }
    }
    fun pickerQuestions(sessionId: String) = dao.pickerQuestions(sessionId).map { rows -> rows.associateBy { it.questionId } }

    suspend fun monitorExamDeadlines() {
        dao.nextExamDeadline().distinctUntilChanged().collectLatest { next ->
            if (next != null) awaitDeadline(next.id, next.deadline)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun lastSession(courseId: String, mode: PracticeMode): Flow<Session?> {
        val latest = dao.lastSession(courseId, mode)
        if (mode != PracticeMode.EXAM) {
            return latest
        }
        return latest.transformLatest { session ->
            if (session != null && expired(session, System.currentTimeMillis())) {
                emit(db.withTransaction { currentSession(session.id) })
            } else {
                emit(session)
                awaitDeadline(session)
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun unfinishedPractice(): Flow<LastPractice?> =
        db.invalidationTracker.createFlow("sessions", "courses", "chapters", "questions")
            .map { db.withTransaction { readUnfinishedPractice() } }
            .distinctUntilChanged()
            .transformLatest { state ->
                emit(state)
                awaitDeadline(state?.session)
            }

    private suspend fun readUnfinishedPractice(): LastPractice? {
        val latest = dao.latestSessionValue() ?: return null
        val session = currentSession(latest.id) ?: return null
        if (session.finishedAt != null) return null
        val questionId = session.questionIds.getOrNull(session.index) ?: return null
        val question = dao.question(questionId) ?: return null
        val course = dao.courseValue(session.courseId) ?: return null
        val chapterTitle = dao.chapterTitle(session.chapterId ?: question.chapterId).orEmpty()
        return LastPractice(session, course.title, chapterTitle)
    }

    suspend fun resumeSession(sessionId: String): Session? = db.withTransaction {
        val session = currentSession(sessionId) ?: return@withTransaction null
        if (session.finishedAt != null) return@withTransaction null
        val now = System.currentTimeMillis()
        if (session.mode == PracticeMode.SEQUENTIAL) {
            val ids = dao.orderedIds(session.courseId, session.chapterId, QuestionFilter.ALL.name)
            if (ids.isEmpty()) return@withTransaction null
            val selectedId = session.questionIds.getOrNull(session.index)
            val index = ids.indexOf(selectedId).coerceAtLeast(0)
            val updated = session.copy(questionIds = ids, index = index, updatedAt = now)
            dao.setSession(updated)
            return@withTransaction updated
        }
        val questionId = session.questionIds.getOrNull(session.index) ?: return@withTransaction null
        if (dao.question(questionId) == null) return@withTransaction null
        dao.touch(session.id, now)
        session.copy(updatedAt = now)
    }

    suspend fun startPractice(
        courseId: String,
        chapterId: String? = null,
        mode: PracticeMode = PracticeMode.SEQUENTIAL,
        questionId: String? = null,
        fromStart: Boolean = false
    ): String? = db.withTransaction {
        require(mode != PracticeMode.EXAM)
        val last = if (mode == PracticeMode.SEQUENTIAL && chapterId == null && questionId == null) {
            dao.lastSessionValue(courseId, mode)
        } else null
        val scope = when {
            chapterId != null -> chapterId
            last != null -> last.chapterId
            mode != PracticeMode.SEQUENTIAL -> null
            questionId != null -> dao.question(questionId)?.chapterId
            else -> dao.chapterRows(courseId).firstOrNull { it.total > 0 }?.id
        }
        val previous = (last ?: dao.chapterSession(courseId, scope, mode))?.takeIf { it.finishedAt == null }
        val filter = when (mode) {
            PracticeMode.WRONG -> QuestionFilter.WRONG
            PracticeMode.FAVORITE -> QuestionFilter.FAVORITE
            else -> QuestionFilter.ALL
        }
        val ids = if (mode == PracticeMode.WRONG && previous != null) {
            // Keep corrected questions in this round so the result still counts them.
            if (questionId == null || questionId in previous.questionIds) previous.questionIds
            else {
                if (questionId !in dao.orderedIds(courseId, scope, filter.name)) return@withTransaction null
                previous.questionIds + questionId
            }
        } else dao.orderedIds(courseId, scope, filter.name)
        if (ids.isEmpty() || (questionId != null && questionId !in ids)) return@withTransaction null
        val selectedId = questionId ?: previous?.let { it.questionIds.getOrNull(it.index) }
        val index = if (fromStart) 0 else ids.indexOf(selectedId).coerceAtLeast(0)
        val now = System.currentTimeMillis()
        val session = previous?.copy(questionIds = ids, index = index, updatedAt = now)
            ?: Session(newId(), courseId, mode, ids, index, now, now, chapterId = scope)
        if (previous != null && mode == PracticeMode.FAVORITE && previous.questionIds != ids) {
            val removed = previous.questionIds - ids.toHashSet()
            removed.chunked(900).forEach { dao.removeOutOfScopeAnswers(session.id, it) }
        }
        if (previous != null && (mode == PracticeMode.FAVORITE || (mode == PracticeMode.WRONG && questionId != null))) {
            // Reopening this question for another try keeps the previous submission in its history.
            val currentId = ids[index]
            val assigned = dao.sessionAnswer(session.id, currentId)?.attemptId
            if (assigned != null && dao.attempt(assigned)?.correct != null) {
                dao.setAnswer(SessionAnswer(session.id, currentId, emptyList()))
            }
        }
        dao.setSession(session)
        session.id
    }

    suspend fun startExam(
        courseId: String,
        chapterIds: List<String>,
        count: Int,
        minutes: Int?,
        types: List<QuestionType> = QuestionType.entries,
        showAnswersImmediately: Boolean = false
    ): String? =
        db.withTransaction {
            if (count <= 0 || chapterIds.isEmpty() || types.isEmpty() || (minutes != null && minutes <= 0)) {
                return@withTransaction null
            }
            val now = System.currentTimeMillis()
            val previous = dao.lastSessionValue(courseId, PracticeMode.EXAM)
            if (previous != null && previous.finishedAt == null) {
                if (!expired(previous, now)) return@withTransaction previous.id
                finish(previous, previous.deadline!!)
            }
            val chapters = chapterIds.distinct()
            val questionTypes = types.distinct()
            // Older Android SQLite builds cap one statement at 999 bound parameters.
            val ids = if (chapters.size <= 900) dao.examIds(courseId, chapters, questionTypes, count) else {
                chapters.chunked(900).flatMap { dao.examIds(courseId, it, questionTypes, Int.MAX_VALUE) }
                    .shuffled().take(count)
            }
            if (ids.isEmpty()) return@withTransaction null
            val session = Session(newId(), courseId, PracticeMode.EXAM, ids, 0, now, now,
                deadline = minutes?.let { now + it * 60_000L }, showAnswersImmediately = showAnswersImmediately)
            dao.insertSessions(listOf(session))
            session.id
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun screen(sessionId: String): Flow<PracticeScreen?> =
        db.invalidationTracker.createFlow("sessions", "session_answers", "questions", "chapters", "attempts", "favorites")
            .map { db.withTransaction { readScreen(sessionId) } }
            .distinctUntilChanged()
            .transformLatest { state ->
                emit(state)
                awaitDeadline(state?.session)
            }

    private suspend fun awaitDeadline(session: Session?) {
        if (session?.deadline != null && session.finishedAt == null) {
            awaitDeadline(session.id, session.deadline)
        }
    }

    private suspend fun awaitDeadline(id: String, deadline: Long) {
        var remaining = deadline - System.currentTimeMillis()
        while (remaining > 0) {
            delay(remaining)
            remaining = deadline - System.currentTimeMillis()
        }
        // A backup restore may have replaced this session while the timer was waiting.
        db.withTransaction { currentSession(id) }
    }

    suspend fun previewQuestion(sessionId: String, questionId: String): PracticeScreen? =
        db.withTransaction { readScreen(sessionId, questionId) }

    private suspend fun readScreen(sessionId: String, questionId: String? = null): PracticeScreen? {
        val session = currentSession(sessionId) ?: return null
        val question = dao.question(questionId ?: session.questionIds.getOrNull(session.index) ?: return null) ?: return null
        val answer = dao.sessionAnswer(sessionId, question.id)
        val counts = dao.sessionCounts(sessionId)
        return PracticeScreen(
            session, question, dao.chapterTitle(question.chapterId).orEmpty(), answer?.answer.orEmpty(),
            answer?.attemptId?.let { dao.attempt(it) }, dao.isFavorite(question.id),
            counts.correct, counts.pending, counts.answered
        )
    }

    // All callers already hold a database transaction, including the first read after a process restart.
    private suspend fun currentSession(id: String): Session? {
        val session = dao.session(id) ?: return null
        if (!expired(session, System.currentTimeMillis())) return session
        finish(session, session.deadline!!)
        return dao.session(id)
    }

    private fun expired(session: Session, now: Long) = session.mode == PracticeMode.EXAM &&
        session.finishedAt == null && session.deadline != null && now >= session.deadline

    suspend fun editAnswer(session: Session, question: Question, answer: List<String>) {
        if (session.submitsEachAnswer && (question.type == QuestionType.SINGLE || question.type == QuestionType.TRUE_FALSE)) {
            submit(session.id, question.id, answer)
        } else saveAnswer(session.id, question.id, answer)
    }

    suspend fun saveAnswer(sessionId: String, questionId: String, answer: List<String>) = db.withTransaction {
        val session = currentSession(sessionId) ?: return@withTransaction
        if (session.finishedAt != null || questionId !in session.questionIds) return@withTransaction
        val previous = dao.sessionAnswer(sessionId, questionId)
        if (previous?.attemptId != null || previous?.answer == answer) return@withTransaction
        val question = dao.question(questionId) ?: return@withTransaction
        if (!isValidDraftAnswer(question, answer)) return@withTransaction
        dao.setAnswer(SessionAnswer(sessionId, questionId, answer))
        dao.touch(sessionId, System.currentTimeMillis())
    }

    suspend fun submit(sessionId: String, questionId: String, answer: List<String>? = null, fromSwipe: Boolean = false): Boolean = db.withTransaction {
        val session = currentSession(sessionId) ?: return@withTransaction false
        if (!session.submitsEachAnswer || session.finishedAt != null || questionId !in session.questionIds) {
            return@withTransaction false
        }
        val question = dao.question(questionId) ?: return@withTransaction false
        val saved = dao.sessionAnswer(sessionId, questionId)
        if (saved?.attemptId != null) return@withTransaction true
        val draft = SessionAnswer(sessionId, questionId, answer ?: saved?.answer.orEmpty())
        if (!session.canSubmitAnswer(question, draft.answer, fromSwipe)) return@withTransaction false
        val now = System.currentTimeMillis()
        record(session, question, draft, now)
        dao.touch(sessionId, now)
        true
    }

    private suspend fun record(session: Session, question: Question, draft: SessionAnswer, at: Long) {
        val attempt = buildAttempt(session, question, draft, at)
        dao.insertAttempts(listOf(attempt))
        dao.setAnswer(draft.copy(attemptId = attempt.id))
    }

    suspend fun selfGrade(sessionId: String, questionId: String, correct: Boolean) = db.withTransaction {
        val attemptId = dao.sessionAnswer(sessionId, questionId)?.attemptId ?: return@withTransaction
        if (dao.question(questionId)?.type != QuestionType.WRITTEN) return@withTransaction
        dao.gradePending(attemptId, correct)
    }

    suspend fun selfGradeAttempt(attemptId: String, correct: Boolean) = db.withTransaction {
        val attempt = dao.attempt(attemptId) ?: return@withTransaction
        if (attempt.correct == null && dao.question(attempt.questionId)?.type == QuestionType.WRITTEN) {
            dao.gradePending(attemptId, correct)
        }
    }

    suspend fun firstPendingIndex(sessionId: String): Int? = db.withTransaction {
        val session = currentSession(sessionId) ?: return@withTransaction null
        val pending = dao.pendingIds(sessionId).toHashSet()
        session.questionIds.indexOfFirst { it in pending }.takeIf { it >= 0 }
    }

    suspend fun retry(sessionId: String, questionId: String) = db.withTransaction {
        val session = dao.session(sessionId) ?: return@withTransaction
        if (session.mode == PracticeMode.EXAM || session.finishedAt != null || questionId !in session.questionIds) {
            return@withTransaction
        }
        val attemptId = dao.sessionAnswer(sessionId, questionId)?.attemptId ?: return@withTransaction
        if (dao.attempt(attemptId)?.correct == null) return@withTransaction
        dao.setAnswer(SessionAnswer(sessionId, questionId, emptyList()))
        dao.touch(sessionId, System.currentTimeMillis())
    }

    suspend fun move(sessionId: String, index: Int) = db.withTransaction {
        val session = currentSession(sessionId) ?: return@withTransaction
        if (index in session.questionIds.indices && session.index != index) {
            dao.move(sessionId, index, if (session.finishedAt == null) System.currentTimeMillis() else session.updatedAt)
        }
    }

    suspend fun restartSession(sessionId: String): String? = db.withTransaction {
        val session = currentSession(sessionId) ?: return@withTransaction null
        if (session.finishedAt != null) return@withTransaction null
        val now = System.currentTimeMillis()
        val next = session.copy(id = newId(), index = 0, startedAt = now, updatedAt = now,
            deadline = session.deadline?.let { now + (it - session.startedAt) })
        dao.discardDrafts(sessionId)
        dao.finish(sessionId, now)
        dao.insertSessions(listOf(next))
        next.id
    }

    suspend fun cancelExam(sessionId: String): Boolean = db.withTransaction {
        val session = currentSession(sessionId) ?: return@withTransaction false
        if (session.mode != PracticeMode.EXAM || session.finishedAt != null) return@withTransaction false
        dao.deleteSession(sessionId)
        true
    }

    suspend fun finishExam(sessionId: String) = db.withTransaction {
        val session = dao.session(sessionId) ?: return@withTransaction
        if (session.mode == PracticeMode.EXAM && session.finishedAt == null) {
            val now = System.currentTimeMillis()
            finish(session, session.deadline?.coerceAtMost(now) ?: now)
        }
    }

    suspend fun finishPractice(sessionId: String) = db.withTransaction {
        val session = dao.session(sessionId) ?: return@withTransaction
        if (session.mode != PracticeMode.EXAM && session.finishedAt == null) {
            dao.finish(sessionId, System.currentTimeMillis())
        }
    }

    private suspend fun finish(session: Session, at: Long) {
        val answered = dao.sessionAnswers(session.id).filter { draft ->
            draft.attemptId == null && draft.answer.any { it.isNotBlank() }
        }
        for (batch in answered.chunked(900)) {
            val questions = dao.questionsByIds(batch.map { it.questionId }).associateBy { it.id }
            val attempts = batch.map { buildAttempt(session, questions.getValue(it.questionId), it, at) }
            dao.insertAttempts(attempts)
            dao.setAnswers(batch.zip(attempts) { draft, attempt -> draft.copy(attemptId = attempt.id) })
        }
        dao.finish(session.id, at)
    }

    private fun buildAttempt(session: Session, question: Question, draft: SessionAnswer, at: Long) =
        Attempt(newId(), question.id, draft.answer, session.mode, at, gradeAnswer(question, draft.answer))

    suspend fun toggleFavorite(questionId: String) = db.withTransaction {
        if (dao.isFavorite(questionId)) dao.removeFavorite(questionId)
        else if (dao.question(questionId) != null) dao.insertFavorites(listOf(Favorite(questionId)))
    }

    private fun newId() = UUID.randomUUID().toString()
}
