package com.zuoti.app.transfer

import androidx.room.withTransaction
import com.zuoti.app.data.Attempt
import com.zuoti.app.data.Chapter
import com.zuoti.app.data.Course
import com.zuoti.app.data.Favorite
import com.zuoti.app.data.PracticeDao
import com.zuoti.app.data.Question
import com.zuoti.app.data.Session
import com.zuoti.app.data.SessionAnswer
import com.zuoti.app.data.ZuotiDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull

@Serializable
enum class FileKind {
    @SerialName("questionBank") QUESTION_BANK,
    @SerialName("practiceRecords") PRACTICE_RECORDS,
    @SerialName("backup") BACKUP
}

data class ImportPreview(val kind: FileKind, val summary: String)

@Serializable
internal data class TransferFile(
    val schemaVersion: Int,
    val kind: FileKind,
    val courses: List<Course> = emptyList(),
    val chapters: List<Chapter> = emptyList(),
    val questions: List<Question> = emptyList(),
    val attempts: List<Attempt> = emptyList(),
    val favorites: List<Favorite> = emptyList(),
    val sessions: List<Session> = emptyList(),
    val sessionAnswers: List<SessionAnswer> = emptyList()
)

private val bankKeys = setOf("courses", "chapters", "questions")
private val recordKeys = setOf("attempts")
private val backupKeys = bankKeys + recordKeys + setOf("favorites", "sessions", "sessionAnswers")
private val headerKeys = setOf("schemaVersion", "kind")

private fun FileKind.payloadKeys(): Set<String> = when (this) {
    FileKind.QUESTION_BANK -> bankKeys
    FileKind.PRACTICE_RECORDS -> recordKeys
    FileKind.BACKUP -> backupKeys
}

private val json = Json {
    prettyPrint = true
    encodeDefaults = true
}

internal fun decodeFile(text: String): TransferFile {
    try {
        val root = json.parseToJsonElement(text.removePrefix("\uFEFF")) as? JsonObject
            ?: error("JSON 顶层必须是对象。")
        val version = root["schemaVersion"] as? JsonPrimitive
        require(version?.isString == false && version.intOrNull == 1) {
            "schemaVersion 必须是数字 1。"
        }
        val kind = when ((root["kind"] as? JsonPrimitive)?.content) {
            "questionBank" -> FileKind.QUESTION_BANK
            "practiceRecords" -> FileKind.PRACTICE_RECORDS
            "backup" -> FileKind.BACKUP
            else -> error("kind 必须是 questionBank、practiceRecords 或 backup。")
        }
        val required = headerKeys + kind.payloadKeys()
        val missing = required - root.keys
        require(missing.isEmpty()) { "缺少字段 ${missing.joinToString()}。" }
        val allowed = if (kind == FileKind.QUESTION_BANK) required + recordKeys else required
        val extra = root.keys - allowed
        require(extra.isEmpty()) { "此类文件不支持字段 ${extra.joinToString()}。" }
        return json.decodeFromJsonElement<TransferFile>(root)
    } catch (e: SerializationException) {
        throw IllegalArgumentException("JSON 格式有误。\n${e.message.orEmpty().substringBefore("\nJSON input:").take(300)}", e)
    }
}

internal fun encodeFile(file: TransferFile): String {
    val keys = headerKeys + file.kind.payloadKeys() +
        (if (file.kind == FileKind.QUESTION_BANK && file.attempts.isNotEmpty()) recordKeys else emptySet())
    val full = json.encodeToJsonElement(file) as JsonObject
    val selected = JsonObject(full.filterKeys { it in keys })
    return json.encodeToString(JsonObject.serializer(), selected)
}

class JsonTransfer(private val db: ZuotiDatabase) {
    suspend fun preview(text: String, courseId: String? = null): ImportPreview =
        process(courseId, write = false) { decodeFile(text) }

    suspend fun importFile(text: String, courseId: String? = null): ImportPreview =
        process(courseId, write = true) { decodeFile(text) }

    internal suspend fun previewOnlineBank(file: TransferFile): ImportPreview =
        process(null, write = false, updateExisting = true) { file }

    internal suspend fun importOnlineBank(file: TransferFile): ImportPreview =
        process(null, write = true, updateExisting = true) { file }

    private suspend fun process(
        courseId: String?, write: Boolean, updateExisting: Boolean = false, read: () -> TransferFile
    ): ImportPreview = withContext(Dispatchers.IO) {
        val file = read()
        db.withTransaction {
            val dao = db.dao()
            val target = if (updateExisting) file.courses.single().id.takeIf { dao.courseValue(it) != null } else courseId
            val preview = if (target != null) updateCourse(dao, target, file, write, updateExisting)
            else when (file.kind) {
                FileKind.QUESTION_BANK -> importBank(dao, file, write)
                FileKind.PRACTICE_RECORDS -> return@withTransaction importRecords(dao, file, write)
                FileKind.BACKUP -> return@withTransaction restoreBackup(dao, file, write)
            }
            if (file.attempts.isEmpty()) return@withTransaction preview
            val records = importRecords(dao, file, write)
            preview.copy(summary = preview.summary + records.summary)
        }
    }

    private suspend fun courseBank(dao: PracticeDao, id: String) = TransferFile(
        schemaVersion = 1, kind = FileKind.QUESTION_BANK,
        courses = listOf(requireNotNull(dao.courseValue(id)) { "课程已不存在。" }),
        chapters = dao.courseChapters(id), questions = dao.courseQuestions(id)
    )

    suspend fun exportCourse(id: String, includeRecords: Boolean = false): String = withContext(Dispatchers.IO) {
        encodeFile(db.withTransaction {
            val dao = db.dao()
            val bank = courseBank(dao, id)
            if (includeRecords) bank.copy(attempts = dao.courseAttempts(id)) else bank
        })
    }

    private suspend fun updateCourse(dao: PracticeDao, id: String, incoming: TransferFile, write: Boolean,
        online: Boolean): ImportPreview {
        require(incoming.kind == FileKind.QUESTION_BANK && incoming.courses.singleOrNull()?.id == id) {
            "请选择仅包含当前课程（ID 为「${id}」）的题库 JSON 文件。"
        }
        validateBank(incoming)
        val current = courseBank(dao, id)
        val chapters = current.chapters.associateBy { it.id }
        val questions = current.questions.associateBy { it.id }
        val file = if (online && id.startsWith("xxt:class:")) {
            // Retain the original option letters and ID used by the learner's earlier answers.
            val incomingIds = incoming.questions.mapTo(hashSetOf()) { it.id }
            val existing = current.questions.filterNot { it.id in incomingIds }.associateBy { it.reviewKey() }
            incoming.copy(questions = incoming.questions.map { q ->
                if (q.id in questions) q else existing[q.reviewKey()] ?: q
            })
        } else incoming
        val addedChapters = file.chapters.filter { it.id !in chapters }
        val addedQuestions = file.questions.filter { it.id !in questions }
        for (chunk in addedChapters.chunked(900)) {
            val conflict = dao.existingChapterId(chunk.map { it.id })
            require(conflict == null) { "章节 ID「${conflict}」已被其他课程使用。" }
        }
        for (chunk in addedQuestions.chunked(900)) {
            val conflict = dao.existingQuestionId(chunk.map { it.id })
            require(conflict == null) { "题目 ID「${conflict}」已被其他课程使用。" }
        }
        val changedQuestions = file.questions.filter { it.id in questions && questions[it.id] != it }
        if (changedQuestions.isNotEmpty()) {
            val mergedQuestions = questions + changedQuestions.associateBy { it.id }
            val state = current.copy(chapters = current.chapters + addedChapters, attempts = dao.courseAttempts(id),
                sessions = dao.courseSessions(id), sessionAnswers = dao.courseSessionAnswers(id))
            try {
                validateAttempts(state.attempts, mergedQuestions)
                validatePracticeState(state, mergedQuestions)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("更新与已有作答或练习进度冲突。请为不兼容的题目使用新 ID。\n${e.message}", e)
            }
        }
        val changedChapters = file.chapters.filter { it.id in chapters && chapters[it.id] != it }
        if (write) {
            dao.setCourse(file.courses.single())
            dao.setChapters(addedChapters + changedChapters)
            dao.setQuestions(addedQuestions + changedQuestions)
        }
        return ImportPreview(file.kind, "《${file.courses.single().title}》将新增 ${addedChapters.size} 个章节、${addedQuestions.size} 道题，修改 ${changedChapters.size} 个章节、${changedQuestions.size} 道题。文件中未列出的内容和已有学习记录会保留。")
    }

    private suspend fun importBank(dao: PracticeDao, file: TransferFile, write: Boolean): ImportPreview {
        validateBank(file)
        val courses = newRows("courses", file.courses, dao.allCourses()) { it.id }
        val chapters = newRows("chapters", file.chapters, dao.allChapters()) { it.id }
        val questions = newRows("questions", file.questions, dao.allQuestions()) { it.id }
        if (write) {
            dao.insertCourses(courses)
            dao.insertChapters(chapters)
            dao.insertQuestions(questions)
        }
        val duplicates = file.courses.size - courses.size + file.chapters.size - chapters.size +
            file.questions.size - questions.size
        return ImportPreview(file.kind, "新增 ${courses.size} 门课程、${chapters.size} 个章节、${questions.size} 道题，重复 ${duplicates} 项。")
    }

    private suspend fun importRecords(dao: PracticeDao, file: TransferFile, write: Boolean): ImportPreview {
        val questions = (if (file.kind == FileKind.QUESTION_BANK) file.questions else dao.allQuestions()).associateBy { it.id }
        validateAttempts(file.attempts, questions)
        val attempts = newRows("attempts", file.attempts, dao.allAttempts()) { it.id }
        if (write) dao.insertAttempts(attempts)
        return ImportPreview(file.kind, "新增 ${attempts.size} 条作答记录，重复 ${file.attempts.size - attempts.size} 条。")
    }

    private suspend fun restoreBackup(dao: PracticeDao, file: TransferFile, write: Boolean): ImportPreview {
        validateBank(file)
        val questions = file.questions.associateBy { it.id }
        validateAttempts(file.attempts, questions)
        validatePracticeState(file, questions)
        if (write) {
            dao.clearCourses()
            dao.insertCourses(file.courses)
            dao.insertChapters(file.chapters)
            dao.insertQuestions(file.questions)
            dao.insertAttempts(file.attempts)
            dao.insertFavorites(file.favorites)
            dao.insertSessions(file.sessions)
            dao.insertSessionAnswers(file.sessionAnswers)
        }
        return ImportPreview(file.kind, "完整备份包含 ${file.courses.size} 门课程、${file.questions.size} 道题、${file.attempts.size} 条作答记录和 ${file.sessions.size} 次练习。")
    }

    suspend fun export(kind: FileKind): String = withContext(Dispatchers.IO) {
        val file = db.withTransaction {
            val dao = db.dao()
            val withBank = kind != FileKind.PRACTICE_RECORDS
            val backup = kind == FileKind.BACKUP
            TransferFile(
                schemaVersion = 1,
                kind = kind,
                courses = if (withBank) dao.allCourses() else emptyList(),
                chapters = if (withBank) dao.allChapters() else emptyList(),
                questions = if (withBank) dao.allQuestions() else emptyList(),
                attempts = if (kind != FileKind.QUESTION_BANK) dao.allAttempts() else emptyList(),
                favorites = if (backup) dao.allFavorites() else emptyList(),
                sessions = if (backup) dao.allSessions() else emptyList(),
                sessionAnswers = if (backup) dao.allSessionAnswers() else emptyList()
            )
        }
        encodeFile(file)
    }
}

private fun <T> newRows(field: String, incoming: List<T>, existing: List<T>, id: (T) -> String): List<T> {
    val byId = existing.associateBy(id)
    return incoming.filterIndexed { index, row ->
        val previous = byId[id(row)]
        require(previous == null || previous == row) {
            "${field}[${index}] 的 ID「${id(row)}」已存在且内容不同。"
        }
        previous == null
    }
}
