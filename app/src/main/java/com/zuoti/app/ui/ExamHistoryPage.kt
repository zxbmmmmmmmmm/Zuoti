package com.zuoti.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.zuoti.app.data.ExamHistoryEntry
import com.zuoti.app.data.PracticeRepository
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

private const val RECENT_EXAMS = 5
private val examDate = DateTimeFormatter.ofPattern("M月d日 HH:mm")
private val chartDate = DateTimeFormatter.ofPattern("M/d")
private val chartTime = DateTimeFormatter.ofPattern("HH:mm")

private data class ScorePoint(val time: ZonedDateTime, val percent: Int)

private val ExamHistoryEntry.score: Int?
    get() = if (counts.pending > 0) null else accuracyPercent(counts.correct, questionIds.size)

private val ExamHistoryEntry.startTime
    get() = Instant.ofEpochMilli(startedAt).atZone(ZoneId.systemDefault())

@Composable
internal fun ExamHistoryPage(repo: PracticeRepository, courseId: String, back: () -> Unit,
                             openPaper: (String) -> Unit, openResult: (String) -> Unit) {
    val history by remember(repo, courseId) { repo.examHistory(courseId) }.collectAsState(null)
    Column(Modifier.fillMaxSize()) {
        PageHeader("考试历史", back)
        val exams = history
        if (exams == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        if (exams.isEmpty()) {
            StateNote("暂无考试记录", "交卷后可在这里查看成绩和试卷。")
            return@Column
        }
        val recent = remember(exams) {
            exams.asSequence().mapNotNull { exam -> exam.score?.let { ScorePoint(exam.startTime, it) } }
                .take(RECENT_EXAMS).toList().asReversed()
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                if (recent.isEmpty()) {
                    StateNote("暂无成绩", "完成解答题自评后，这里会显示成绩走势。")
                } else {
                    ScoreChart(recent)
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("全部考试", Modifier.weight(1f))
                    Text("共 ${exams.size} 次", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(exams, key = { it.id }) { exam ->
                ExamHistoryItem(exam, { openPaper(exam.id) }, { openResult(exam.id) })
            }
        }
    }
}

@Composable
private fun ScoreChart(scores: List<ScorePoint>) {
    val colors = MaterialTheme.colorScheme
    val sameDay = scores.first().time.toLocalDate() == scores.last().time.toLocalDate()
    val format = if (scores.size > 1 && sameDay) chartTime else chartDate
    val plotHeight = 100.dp
    fun offset(percent: Int) = plotHeight * (1 - percent / 100f)
    PaperCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("最近 ${scores.size} 次成绩", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(16.dp))
            Column(Modifier.clearAndSetSemantics {
                contentDescription = scores.joinToString("，") { "${it.time.format(examDate)} 正确率 ${it.percent}%" }
            }) {
                Row(Modifier.fillMaxWidth().zIndex(1f)) {
                    scores.forEach { score ->
                        Text("${score.percent}%", Modifier.weight(1f).wrapContentWidth().offset(y = offset(score.percent))
                            .background(paperCardColors().containerColor, MaterialTheme.shapes.extraSmall)
                            .padding(horizontal = 2.dp),
                            style = MaterialTheme.typography.labelLarge, color = colors.primary)
                    }
                }
                Canvas(Modifier.fillMaxWidth().height(plotHeight + 16.dp)) {
                    val step = size.width / scores.size
                    fun y(percent: Int) = (8.dp + offset(percent)).toPx()
                    for (level in listOf(0, 50, 100)) {
                        drawLine(colors.outlineVariant.copy(alpha = .5f), Offset(0f, y(level)),
                            Offset(size.width, y(level)), 1.dp.toPx())
                    }
                    val points = scores.mapIndexed { i, score -> Offset((i + .5f) * step, y(score.percent)) }
                    if (points.size > 1) {
                        val path = Path()
                        path.moveTo(points.first().x, points.first().y)
                        points.drop(1).forEach { path.lineTo(it.x, it.y) }
                        drawPath(path, colors.primary, style = Stroke(width = 2.dp.toPx()))
                        path.lineTo(points.last().x, y(0))
                        path.lineTo(points.first().x, y(0))
                        path.close()
                        drawPath(path, Brush.verticalGradient(listOf(colors.primary.copy(alpha = .16f),
                            colors.primary.copy(alpha = 0f))))
                    }
                    points.forEach { point ->
                        drawCircle(colors.primary, 5.dp.toPx(), point)
                        drawCircle(colors.surface, 2.5.dp.toPx(), point)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    scores.forEach { score ->
                        Text(score.time.format(format), Modifier.weight(1f), textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun ExamHistoryItem(exam: ExamHistoryEntry, openPaper: () -> Unit, openResult: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val score = exam.score
    val low = score != null && score < 60
    val background = if (low) colors.errorContainer else colors.surfaceContainer
    val foreground = if (low) colors.onErrorContainer else colors.onSurfaceVariant
    val seconds = (exam.finishedAt - exam.startedAt).coerceAtLeast(0) / 1000
    val duration = if (seconds < 60) "$seconds 秒" else "${seconds / 60} 分钟"
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Surface(onClick = openPaper, color = background, contentColor = foreground,
            shape = RoundedCornerShape(16.dp, 3.dp, 3.dp, 16.dp),
            modifier = Modifier.weight(1f).fillMaxHeight().semantics { onClick("查看试卷详情", null) }) {
            Column(Modifier.padding(start = 32.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                Text("自测", style = MaterialTheme.typography.titleMedium)
                Text("${exam.questionIds.size}题  ${exam.startTime.format(examDate)}",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        Surface(onClick = openResult, color = background, contentColor = foreground,
            shape = RoundedCornerShape(3.dp, 16.dp, 16.dp, 3.dp),
            modifier = Modifier.widthIn(min = 80.dp).fillMaxHeight().semantics { onClick("查看考试结果", null) }) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                if (score == null) Text("待自评", style = MaterialTheme.typography.titleMedium)
                else Text("$score%", style = MaterialTheme.typography.titleLarge, fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold)
                Text(duration, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
