@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.zuoti.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class QuestionType(val displayName: String) {
    @SerialName("singleChoice") SINGLE("单选题"),
    @SerialName("multipleChoice") MULTIPLE("多选题"),
    @SerialName("trueFalse") TRUE_FALSE("判断题"),
    @SerialName("fillBlank") FILL("填空题"),
    @SerialName("written") WRITTEN("解答题")
}

@Serializable
enum class PracticeMode {
    @SerialName("sequential") SEQUENTIAL,
    @SerialName("wrong") WRONG,
    @SerialName("favorite") FAVORITE,
    @SerialName("exam") EXAM
}

enum class QuestionFilter { ALL, WRONG, FAVORITE }

@Serializable
@Entity(tableName = "courses")
data class Course(@PrimaryKey val id: String, val title: String, val position: Int = 0)

@Serializable
@Entity(tableName = "chapters", indices = [Index("courseId")],
    foreignKeys = [ForeignKey(Course::class, ["id"], ["courseId"], onDelete = ForeignKey.CASCADE)])
data class Chapter(@PrimaryKey val id: String, val courseId: String, val title: String, val position: Int = 0)

internal fun selfTestChapter(course: String, type: QuestionType) =
    Chapter("$course:type:${type.name}", course, type.displayName, type.ordinal)

@Serializable
data class Choice(
    val id: String,
    val text: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val keywords: List<String> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val explanation: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER) val images: List<String> = emptyList()
)

@Serializable
@Entity(tableName = "questions", indices = [Index("chapterId")],
    foreignKeys = [ForeignKey(Chapter::class, ["id"], ["chapterId"], onDelete = ForeignKey.CASCADE)])
data class Question(
    @PrimaryKey val id: String,
    val chapterId: String,
    val type: QuestionType,
    val prompt: String,
    val position: Int = 0,
    val options: List<Choice> = emptyList(),
    val correctOptionIds: List<String> = emptyList(),
    val acceptedAnswers: List<List<String>> = emptyList(),
    val referenceAnswer: String = "",
    val explanation: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val keywords: List<String> = emptyList(),
    @ColumnInfo(defaultValue = "[]")
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val images: List<String> = emptyList(),
    @ColumnInfo(defaultValue = "[]")
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val referenceAnswerImages: List<String> = emptyList(),
    @ColumnInfo(defaultValue = "[]")
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val explanationImages: List<String> = emptyList()
)

@Serializable
@Entity(tableName = "attempts", indices = [Index(value = ["questionId", "submittedAt"])],
    foreignKeys = [ForeignKey(Question::class, ["id"], ["questionId"], onDelete = ForeignKey.CASCADE)])
data class Attempt(
    @PrimaryKey val id: String,
    val questionId: String,
    val answer: List<String>,
    val mode: PracticeMode,
    val submittedAt: Long,
    val correct: Boolean? = null
)

@Serializable
@Entity(tableName = "favorites",
    foreignKeys = [ForeignKey(Question::class, ["id"], ["questionId"], onDelete = ForeignKey.CASCADE)])
data class Favorite(@PrimaryKey val questionId: String)

@Serializable
@Entity(tableName = "sessions", indices = [Index(value = ["courseId", "mode", "updatedAt"])],
    foreignKeys = [ForeignKey(Course::class, ["id"], ["courseId"], onDelete = ForeignKey.CASCADE)])
data class Session(
    @PrimaryKey val id: String,
    val courseId: String,
    val mode: PracticeMode,
    val questionIds: List<String>,
    val index: Int,
    val startedAt: Long,
    val updatedAt: Long,
    val deadline: Long? = null,
    val finishedAt: Long? = null,
    val chapterId: String? = null,
    @ColumnInfo(defaultValue = "0")
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val showAnswersImmediately: Boolean = false
) {
    val submitsEachAnswer: Boolean get() = mode != PracticeMode.EXAM || showAnswersImmediately
}

@Serializable
@Entity(tableName = "session_answers", primaryKeys = ["sessionId", "questionId"],
    indices = [Index("questionId"), Index("attemptId")],
    foreignKeys = [
        ForeignKey(Session::class, ["id"], ["sessionId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(Question::class, ["id"], ["questionId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(Attempt::class, ["id"], ["attemptId"], onDelete = ForeignKey.SET_NULL)
    ])
data class SessionAnswer(
    val sessionId: String,
    val questionId: String,
    val answer: List<String>,
    val attemptId: String? = null
)

data class CourseRow(val id: String, val title: String, val done: Int, val total: Int)
data class ChapterRow(val id: String, val courseId: String, val title: String, val position: Int, val done: Int, val total: Int)
data class QuestionRow(val id: String, val chapterId: String, val courseId: String, val chapterTitle: String, val prompt: String, val type: QuestionType)
data class LastPractice(val session: Session, val courseTitle: String, val chapterTitle: String)
data class PracticeScreen(
    val session: Session,
    val question: Question,
    val chapterTitle: String,
    val answer: List<String>,
    val attempt: Attempt?,
    val favorite: Boolean,
    val correctCount: Int,
    val pendingCount: Int,
    val answeredCount: Int
)

class DataConverters {
    @TypeConverter fun stringsToJson(value: List<String>): String = Json.encodeToString(value)
    @TypeConverter fun stringsFromJson(value: String): List<String> = Json.decodeFromString(value)
    @TypeConverter fun choicesToJson(value: List<Choice>): String = Json.encodeToString(value)
    @TypeConverter fun choicesFromJson(value: String): List<Choice> = Json.decodeFromString(value)
    @TypeConverter fun blanksToJson(value: List<List<String>>): String = Json.encodeToString(value)
    @TypeConverter fun blanksFromJson(value: String): List<List<String>> = Json.decodeFromString(value)
}

fun isValidDraftAnswer(question: Question, answer: List<String>): Boolean = when (question.type) {
    QuestionType.SINGLE, QuestionType.TRUE_FALSE -> answer.isEmpty() || answer.size == 1 && question.options.any { it.id == answer[0] }
    QuestionType.MULTIPLE -> answer.distinct().size == answer.size &&
        answer.all { id -> question.options.any { it.id == id } }
    QuestionType.FILL -> answer.size <= question.acceptedAnswers.size
    QuestionType.WRITTEN -> answer.size <= 1
}

fun isAnswerComplete(question: Question, answer: List<String>): Boolean = when (question.type) {
    QuestionType.SINGLE, QuestionType.MULTIPLE, QuestionType.TRUE_FALSE -> answer.isNotEmpty() && isValidDraftAnswer(question, answer)
    QuestionType.FILL -> answer.size == question.acceptedAnswers.size && answer.all { it.isNotBlank() }
    QuestionType.WRITTEN -> answer.size == 1 && answer.first().isNotBlank()
}

fun canSubmitPracticeAnswer(question: Question, answer: List<String>): Boolean =
    isValidDraftAnswer(question, answer) && (answer.all { it.isBlank() } || isAnswerComplete(question, answer))

internal fun Session.canSubmitAnswer(question: Question, answer: List<String>, fromSwipe: Boolean = false): Boolean {
    if (mode != PracticeMode.EXAM) return canSubmitPracticeAnswer(question, answer)
    val swipeBlankChoice = fromSwipe && showAnswersImmediately && answer.isEmpty() &&
        (question.type == QuestionType.SINGLE || question.type == QuestionType.TRUE_FALSE)
    return swipeBlankChoice || isAnswerComplete(question, answer)
}

fun gradeAnswer(question: Question, answer: List<String>): Boolean? = when (question.type) {
    QuestionType.SINGLE, QuestionType.MULTIPLE, QuestionType.TRUE_FALSE -> isAnswerComplete(question, answer) &&
        answer.toSet() == question.correctOptionIds.toSet()
    QuestionType.FILL -> isAnswerComplete(question, answer) && question.acceptedAnswers.indices.all { i ->
        question.acceptedAnswers[i].any { it.trim() == answer[i].trim() }
    }
    QuestionType.WRITTEN -> if (answer.all { it.isBlank() }) false else null
}
