package com.zuoti.app.data

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

private const val COURSE_STATS = """
    SELECT c.id, c.title, COUNT(q.id) AS total,
      COUNT(CASE WHEN EXISTS (SELECT 1 FROM attempts a WHERE a.questionId = q.id) THEN 1 END) AS done
    FROM courses c LEFT JOIN chapters ch ON ch.courseId = c.id LEFT JOIN questions q ON q.chapterId = ch.id
"""
private const val CHAPTER_STATS = """
    SELECT ch.id, ch.title, ch.position, ch.courseId, COUNT(q.id) AS total,
      COUNT(CASE WHEN EXISTS (SELECT 1 FROM attempts a WHERE a.questionId = q.id) THEN 1 END) AS done
    FROM chapters ch LEFT JOIN questions q ON q.chapterId = ch.id
    WHERE ch.courseId = :courseId GROUP BY ch.id ORDER BY ch.position, ch.id
"""
private const val LAST_GRADED_CORRECT = """(SELECT a.correct FROM attempts a
    WHERE a.questionId = q.id AND a.correct IS NOT NULL ORDER BY a.submittedAt DESC, a.rowid DESC LIMIT 1)"""
private const val QUESTION_FROM = """
    FROM questions q JOIN chapters ch ON q.chapterId = ch.id
    WHERE (:courseId IS NULL OR ch.courseId = :courseId)
      AND (:filter != 'FAVORITE' OR EXISTS (SELECT 1 FROM favorites f WHERE f.questionId = q.id))
      AND (:filter != 'WRONG' OR 0 = """ + LAST_GRADED_CORRECT + ")"
private const val LAST_SESSION = """
    SELECT * FROM sessions WHERE courseId = :courseId AND mode = :mode
    ORDER BY CASE WHEN mode='EXAM' AND finishedAt IS NULL THEN 0 ELSE 1 END, updatedAt DESC, rowid DESC LIMIT 1
"""
private const val SESSION_COUNTS = """
    COUNT(CASE WHEN a.correct = 1 THEN 1 END) AS correct,
    COUNT(CASE WHEN a.id IS NOT NULL AND a.correct IS NULL THEN 1 END) AS pending,
    COUNT(a.id) AS answered
"""

data class SessionCounts(val correct: Int, val pending: Int, val answered: Int)
data class ExamHistoryEntry(val id: String, val startedAt: Long, val finishedAt: Long,
                            val questionIds: List<String>, @Embedded val counts: SessionCounts)
data class WrongBookQuestion(@Embedded val question: Question, val courseId: String, val chapterTitle: String,
                             val lastAnswer: List<String>)
data class BrowseQuestion(@Embedded val question: Question, val chapterTitle: String, val favorite: Boolean)
data class ExamDeadline(val id: String, val deadline: Long)
data class ExamQuestionCount(val chapterId: String, val type: QuestionType, val total: Int)
data class PickerQuestion(val questionId: String, val answer: List<String>, val submitted: Boolean,
                         val correct: Boolean?, val favorite: Boolean)

@Dao
interface PracticeDao {
    @Query(COURSE_STATS + " WHERE instr(lower(c.title),lower(:search)) > 0 GROUP BY c.id ORDER BY c.position,c.id")
    fun courses(search: String): PagingSource<Int, CourseRow>

    @Query(COURSE_STATS + " WHERE c.id = :id GROUP BY c.id")
    fun course(id: String): Flow<CourseRow?>

    @Query(CHAPTER_STATS) fun chapters(courseId: String): PagingSource<Int, ChapterRow>
    @Query(CHAPTER_STATS) fun chapterList(courseId: String): Flow<List<ChapterRow>>
    @Query(CHAPTER_STATS) suspend fun chapterRows(courseId: String): List<ChapterRow>

    @Query("SELECT q.id,q.chapterId,ch.courseId,ch.title AS chapterTitle,q.prompt,q.type " + QUESTION_FROM +
        " AND instr(lower(q.prompt), lower(:search)) > 0 ORDER BY ch.courseId,ch.position,ch.id,q.position,q.id")
    fun questions(courseId: String?, filter: String, search: String): PagingSource<Int, QuestionRow>

    @Query("""SELECT q.*, ch.courseId, ch.title AS chapterTitle, latest.answer AS lastAnswer
        FROM questions q JOIN chapters ch ON q.chapterId = ch.id
        JOIN attempts latest ON latest.rowid = (SELECT a.rowid FROM attempts a WHERE a.questionId = q.id
            ORDER BY a.submittedAt DESC, a.rowid DESC LIMIT 1)
        WHERE (:courseId IS NULL OR ch.courseId = :courseId) AND instr(lower(q.prompt), lower(:search)) > 0
          AND 0 = """ + LAST_GRADED_CORRECT + " ORDER BY ch.courseId,ch.position,ch.id,q.position,q.id")
    fun wrongBook(courseId: String?, search: String): PagingSource<Int, WrongBookQuestion>

    @Query("""SELECT q.*, ch.title AS chapterTitle, (f.questionId IS NOT NULL) AS favorite
        FROM questions q JOIN chapters ch ON q.chapterId = ch.id
        LEFT JOIN favorites f ON f.questionId = q.id
        WHERE ch.courseId = :courseId AND (:chapterId IS NULL OR ch.id = :chapterId)
        ORDER BY ch.position, ch.id, q.position, q.id""")
    fun browseQuestions(courseId: String, chapterId: String?): Flow<List<BrowseQuestion>>

    @Query("SELECT q.id " + QUESTION_FROM + " AND (:chapterId IS NULL OR ch.id = :chapterId) ORDER BY ch.position,ch.id,q.position,q.id")
    suspend fun orderedIds(courseId: String, chapterId: String?, filter: String): List<String>

    @Query("SELECT EXISTS(SELECT 1 " + QUESTION_FROM + " AND (:chapterId IS NULL OR ch.id = :chapterId))")
    fun hasQuestions(courseId: String, chapterId: String?, filter: String): Flow<Boolean>

    @Query("""
        SELECT q.chapterId, q.type, COUNT(*) AS total
        FROM questions q JOIN chapters ch ON q.chapterId = ch.id
        WHERE ch.courseId = :courseId
        GROUP BY q.chapterId, q.type
    """)
    fun examQuestionCounts(courseId: String): Flow<List<ExamQuestionCount>>

    @Query("""SELECT s.id, s.startedAt, s.finishedAt, s.questionIds, """ + SESSION_COUNTS + """
        FROM sessions s
        LEFT JOIN session_answers sa ON sa.sessionId = s.id
        LEFT JOIN attempts a ON a.id = sa.attemptId
        WHERE s.courseId = :courseId AND s.mode = 'EXAM' AND s.finishedAt IS NOT NULL
        GROUP BY s.id
        ORDER BY s.finishedAt DESC, s.rowid DESC""")
    fun examHistory(courseId: String): Flow<List<ExamHistoryEntry>>

    @Query("""
        SELECT q.id FROM questions q JOIN chapters ch ON q.chapterId = ch.id
        WHERE ch.courseId = :courseId AND ch.id IN (:chapterIds) AND q.type IN (:types)
        ORDER BY random() LIMIT :count
    """)
    suspend fun examIds(courseId: String, chapterIds: List<String>, types: List<QuestionType>, count: Int): List<String>

    @Query("SELECT * FROM attempts WHERE questionId=:questionId ORDER BY submittedAt DESC,rowid DESC")
    fun history(questionId: String): PagingSource<Int, Attempt>
    @Query(LAST_SESSION) fun lastSession(courseId: String, mode: PracticeMode): Flow<Session?>
    @Query(LAST_SESSION) suspend fun lastSessionValue(courseId: String, mode: PracticeMode): Session?
    @Query("SELECT * FROM sessions ORDER BY updatedAt DESC, rowid DESC LIMIT 1")
    suspend fun latestSessionValue(): Session?
    @Query("SELECT * FROM sessions WHERE courseId=:courseId AND chapterId IS :chapterId AND mode=:mode ORDER BY updatedAt DESC,rowid DESC LIMIT 1")
    suspend fun chapterSession(courseId: String, chapterId: String?, mode: PracticeMode): Session?
    @Query("SELECT * FROM sessions WHERE id=:id") suspend fun session(id: String): Session?
    @Query("SELECT * FROM questions WHERE id=:id") suspend fun question(id: String): Question?
    @Query("SELECT * FROM questions WHERE id IN (:ids)") suspend fun questionsByIds(ids: List<String>): List<Question>
    @Query("SELECT id FROM chapters WHERE id IN (:ids) LIMIT 1") suspend fun existingChapterId(ids: List<String>): String?
    @Query("SELECT id FROM questions WHERE id IN (:ids) LIMIT 1") suspend fun existingQuestionId(ids: List<String>): String?
    @Query("SELECT id,deadline FROM sessions WHERE mode='EXAM' AND finishedAt IS NULL AND deadline IS NOT NULL ORDER BY deadline,id LIMIT 1")
    fun nextExamDeadline(): Flow<ExamDeadline?>
    @Query("SELECT title FROM chapters WHERE id=:id") suspend fun chapterTitle(id: String): String?
    @Query("SELECT * FROM attempts WHERE id=:id") suspend fun attempt(id: String): Attempt?
    @Query("SELECT * FROM session_answers WHERE sessionId=:sessionId AND questionId=:questionId")
    suspend fun sessionAnswer(sessionId: String, questionId: String): SessionAnswer?
    @Query("SELECT * FROM session_answers WHERE sessionId=:sessionId")
    suspend fun sessionAnswers(sessionId: String): List<SessionAnswer>
    @Query("""
        SELECT q.id AS questionId, COALESCE(sa.answer, '[]') AS answer,
               a.id IS NOT NULL AS submitted, a.correct, f.questionId IS NOT NULL AS favorite
        FROM sessions s JOIN chapters ch ON ch.courseId = s.courseId
        JOIN questions q ON q.chapterId = ch.id
        LEFT JOIN session_answers sa ON sa.sessionId = s.id AND sa.questionId = q.id
        LEFT JOIN attempts a ON a.id = sa.attemptId
        LEFT JOIN favorites f ON f.questionId = q.id
        WHERE s.id = :sessionId AND (s.chapterId IS NULL OR s.chapterId = ch.id)
          AND (sa.questionId IS NOT NULL OR f.questionId IS NOT NULL)
    """)
    fun pickerQuestions(sessionId: String): Flow<List<PickerQuestion>>
    @Query("DELETE FROM session_answers WHERE sessionId=:sessionId AND questionId IN (:questionIds)")
    suspend fun removeOutOfScopeAnswers(sessionId: String, questionIds: List<String>)
    @Query("DELETE FROM session_answers WHERE sessionId=:sessionId AND attemptId IS NULL")
    suspend fun discardDrafts(sessionId: String)
    @Query("SELECT sa.questionId FROM session_answers sa JOIN attempts a ON sa.attemptId=a.id WHERE sa.sessionId=:sessionId AND a.correct IS NULL")
    suspend fun pendingIds(sessionId: String): List<String>
    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE questionId=:id)") suspend fun isFavorite(id: String): Boolean
    @Query("DELETE FROM favorites WHERE questionId=:id") suspend fun removeFavorite(id: String)

    @Query("SELECT " + SESSION_COUNTS + """
        FROM session_answers sa JOIN attempts a ON sa.attemptId=a.id WHERE sa.sessionId=:sessionId
    """)
    suspend fun sessionCounts(sessionId: String): SessionCounts

    @Query("UPDATE sessions SET `index`=:index, updatedAt=:at WHERE id=:id") suspend fun move(id: String, index: Int, at: Long)
    @Query("UPDATE sessions SET updatedAt=:at WHERE id=:id") suspend fun touch(id: String, at: Long)
    @Query("UPDATE sessions SET finishedAt=:at,updatedAt=:at WHERE id=:id AND finishedAt IS NULL")
    suspend fun finish(id: String, at: Long)
    @Query("DELETE FROM sessions WHERE id=:id") suspend fun deleteSession(id: String)
    @Query("DELETE FROM sessions WHERE courseId=:courseId")
    suspend fun deleteCourseSessions(courseId: String)
    @Query("""DELETE FROM attempts WHERE questionId IN (
        SELECT q.id FROM questions q JOIN chapters ch ON ch.id=q.chapterId WHERE ch.courseId=:courseId
    )""")
    suspend fun deleteCourseAttempts(courseId: String)
    @Query("UPDATE attempts SET correct=:correct WHERE id=:id AND correct IS NULL")
    suspend fun gradePending(id: String, correct: Boolean)

    @Upsert suspend fun setAnswer(answer: SessionAnswer)
    @Upsert suspend fun setAnswers(answers: List<SessionAnswer>)
    @Upsert suspend fun setSession(session: Session)

    @Query("SELECT * FROM courses WHERE id=:id") suspend fun courseValue(id: String): Course?
    @Query("SELECT * FROM chapters WHERE courseId=:id ORDER BY position,id")
    suspend fun courseChapters(id: String): List<Chapter>
    @Query("SELECT q.* FROM questions q JOIN chapters ch ON ch.id=q.chapterId WHERE ch.courseId=:id ORDER BY q.chapterId,q.position,q.id")
    suspend fun courseQuestions(id: String): List<Question>
    @Query("SELECT a.* FROM attempts a JOIN questions q ON q.id=a.questionId JOIN chapters ch ON ch.id=q.chapterId WHERE ch.courseId=:id")
    suspend fun courseAttempts(id: String): List<Attempt>
    @Query("SELECT * FROM sessions WHERE courseId=:id") suspend fun courseSessions(id: String): List<Session>
    @Query("SELECT a.* FROM session_answers a JOIN sessions s ON s.id=a.sessionId WHERE s.courseId=:id")
    suspend fun courseSessionAnswers(id: String): List<SessionAnswer>
    @Upsert suspend fun setCourse(course: Course)
    @Upsert suspend fun setChapters(chapters: List<Chapter>)
    @Upsert suspend fun setQuestions(questions: List<Question>)
    @Query("DELETE FROM courses WHERE id=:id") suspend fun deleteCourse(id: String)

    @Query("SELECT * FROM courses ORDER BY position,id") suspend fun allCourses(): List<Course>
    @Query("SELECT * FROM chapters ORDER BY courseId,position,id") suspend fun allChapters(): List<Chapter>
    @Query("SELECT * FROM questions ORDER BY chapterId,position,id") suspend fun allQuestions(): List<Question>
    @Query("SELECT * FROM attempts ORDER BY submittedAt,rowid") suspend fun allAttempts(): List<Attempt>
    @Query("SELECT * FROM favorites ORDER BY questionId") suspend fun allFavorites(): List<Favorite>
    @Query("SELECT * FROM sessions ORDER BY rowid") suspend fun allSessions(): List<Session>
    @Query("SELECT * FROM session_answers ORDER BY sessionId,questionId") suspend fun allSessionAnswers(): List<SessionAnswer>
    @Insert suspend fun insertCourses(courses: List<Course>)
    @Insert suspend fun insertChapters(chapters: List<Chapter>)
    @Insert suspend fun insertQuestions(questions: List<Question>)
    @Insert suspend fun insertAttempts(attempts: List<Attempt>)
    @Insert suspend fun insertFavorites(favorites: List<Favorite>)
    @Insert suspend fun insertSessions(sessions: List<Session>)
    @Insert suspend fun insertSessionAnswers(answers: List<SessionAnswer>)
    @Query("DELETE FROM courses") suspend fun clearCourses()
}

@Database(entities = [Course::class, Chapter::class, Question::class, Attempt::class, Favorite::class,
    Session::class, SessionAnswer::class], version = 4, exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 1, to = 2),
        AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4)
    ])
@TypeConverters(DataConverters::class)
abstract class ZuotiDatabase : RoomDatabase() {
    abstract fun dao(): PracticeDao

    companion object {
        fun open(context: Context): ZuotiDatabase =
            Room.databaseBuilder(context.applicationContext, ZuotiDatabase::class.java, "zuoti.db").build()
    }
}
