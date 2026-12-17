package com.zuoti.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Assignment
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.zuoti.app.Analytics
import com.zuoti.app.data.*

@Composable
internal fun ExamSetup(repo: PracticeRepository, id: String, run: RunAction, back: () -> Unit,
                       history: () -> Unit, open: (String) -> Unit) {
    val chapters by remember(repo, id) { repo.chapterList(id) }.collectAsState(emptyList())
    val questionCounts by remember(repo, id) { repo.examQuestionCounts(id) }.collectAsState(emptyList())
    val last by remember(repo, id) { repo.lastSession(id, PracticeMode.EXAM) }.collectAsState(null)
    var excluded by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var excludedTypes by rememberSaveable(id) { mutableStateOf<List<String>>(emptyList()) }
    var countInput by rememberSaveable { mutableStateOf<String?>(null) }
    var limited by rememberSaveable { mutableStateOf(false) }
    var minutes by rememberSaveable { mutableStateOf("30") }
    var showAnswersImmediately by rememberSaveable(id) { mutableStateOf(false) }
    val selected = chapters.filter { it.id !in excluded && it.total > 0 }
    val bankTypes = remember(questionCounts) {
        QuestionType.entries.filter { type -> questionCounts.any { it.type == type && it.total > 0 } }
    }
    val types = bankTypes.filter { it.name !in excludedTypes }
    fun availableCount(excludedChapters: List<String>, excludedQuestionTypes: List<String>) =
        questionCounts.sumOf {
            if (it.chapterId !in excludedChapters && it.type.name !in excludedQuestionTypes) it.total else 0
        }
    val available = availableCount(excluded, excludedTypes)
    val countText = countInput ?: minOf(20, available).toString()
    val count = countText.toIntOrNull() ?: 0
    val invalidCount = count !in 1..available
    val time = minutes.toIntOrNull() ?: 0
    val active = last?.takeIf { it.finishedAt == null }
    fun resumeExam(session: Session) {
        Analytics.event("exam_resume")
        open(session.id)
    }
    fun resetCountIfNeeded() {
        if ((countInput?.toIntOrNull() ?: 0) > availableCount(excluded, excludedTypes)) countInput = null
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("模拟考试", back)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (active != null) {
                item {
                    PaperCard(Modifier.fillMaxWidth(), { resumeExam(active) }) {
                        Row(Modifier.fillMaxWidth().padding(15.dp), verticalAlignment = Alignment.CenterVertically) {
                            ListLeadingIcon(Icons.AutoMirrored.Outlined.Assignment)
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text("继续上次考试", style = MaterialTheme.typography.titleMedium)
                                Text("共 ${active.questionIds.size} 题", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            item {
                PaperCard(Modifier.fillMaxWidth(), history) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        ListLeadingIcon(Icons.Outlined.History)
                        Text("考试历史", Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.titleMedium)
                        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (active != null) return@LazyColumn
            item { SectionTitle("组卷设置", Modifier.padding(top = 8.dp)) }
            item {
                PaperCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(value = countText, onValueChange = { if (it.all(Char::isDigit)) countInput = it },
                            label = { Text("随机抽题数") }, supportingText = {
                                Text(if (bankTypes.isNotEmpty() && types.isEmpty()) "请至少选择一种题型" else "符合所选章节和题型的题目共 ${available} 题")
                            },
                            isError = countInput != null && invalidCount, modifier = Modifier.fillMaxWidth(),
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        if (bankTypes.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            bankTypes.forEach { type ->
                                FilterChip(
                                    selected = type in types,
                                    onClick = {
                                        excludedTypes = if (type in types) excludedTypes + type.name
                                            else excludedTypes - type.name
                                        resetCountIfNeeded()
                                    },
                                    label = { Text(type.displayName) }
                                )
                            }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Timer, null, tint = MaterialTheme.colorScheme.primary)
                            Text("考试限时", Modifier.weight(1f).padding(start = 10.dp), style = MaterialTheme.typography.titleMedium)
                            Switch(checked = limited, onCheckedChange = { limited = it })
                        }
                        if (limited) OutlinedTextField(value = minutes, onValueChange = { if (it.all(Char::isDigit)) minutes = it },
                            label = { Text("限时（分钟）") }, isError = time <= 0, modifier = Modifier.fillMaxWidth(),
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Row(Modifier.fillMaxWidth().toggleable(showAnswersImmediately, role = Role.Switch,
                            onValueChange = { showAnswersImmediately = it }), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Visibility, null, tint = MaterialTheme.colorScheme.primary)
                            Text("解答后立刻展示答案", Modifier.weight(1f).padding(horizontal = 10.dp),
                                style = MaterialTheme.typography.titleMedium)
                            Switch(checked = showAnswersImmediately, onCheckedChange = null)
                        }
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("选择章节", Modifier.weight(1f))
                    TextButton(onClick = {
                        excluded = if (excluded.isEmpty()) chapters.map { it.id } else emptyList()
                        countInput = null
                    }) { Text(if (excluded.isEmpty()) "全不选" else "全选") }
                }
            }
            items(chapters, key = { it.id }) { chapter ->
                val checked = chapter.id !in excluded && chapter.total > 0
                PaperCard {
                    Row(Modifier.fillMaxWidth().toggleable(checked, enabled = chapter.total > 0,
                        role = Role.Checkbox, onValueChange = {
                            excluded = if (checked) excluded + chapter.id else excluded - chapter.id
                            resetCountIfNeeded()
                        }).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, onCheckedChange = null, enabled = chapter.total > 0)
                        Text(chapter.title, Modifier.weight(1f).padding(horizontal = 10.dp))
                        Text(chapter.total.toString() + " 题", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Button(onClick = {
                if (active != null) resumeExam(active)
                else run {
                    repo.startExam(id, selected.map { it.id }, count, if (limited) time else null, types,
                        showAnswersImmediately = showAnswersImmediately)?.let { sessionId ->
                        Analytics.event("exam_start", "timed" to limited.toString(),
                            "immediate_feedback" to showAnswersImmediately.toString())
                        open(sessionId)
                    }
                }
            }, enabled = active != null || (selected.isNotEmpty() && !invalidCount && (!limited || time > 0)),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).heightIn(min = 48.dp)) {
                Text(if (active != null) "继续考试" else "开始考试")
            }
        }
    }
}

internal fun accuracyPercent(correct: Int, total: Int) = (correct * 100L / total.coerceAtLeast(1)).toInt()

@Composable
internal fun SessionResult(
    state: PracticeScreen,
    back: () -> Unit,
    nextChapter: ChapterRow?,
    wrongRemaining: Boolean?,
    continuePractice: (String?) -> Unit,
    review: () -> Unit
) {
    val session = state.session
    val exam = session.mode == PracticeMode.EXAM
    val title = when (session.mode) {
        PracticeMode.EXAM -> "考试结果"
        PracticeMode.WRONG -> "错题重做总结"
        PracticeMode.FAVORITE -> "收藏练习总结"
        PracticeMode.SEQUENTIAL -> "练习总结"
    }
    val total = state.session.questionIds.size
    val pending = state.pendingCount
    val colors = MaterialTheme.colorScheme
    Column {
        PageHeader(title, back)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.primaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.AutoMirrored.Outlined.FactCheck, null, Modifier.size(36.dp))
                        Spacer(Modifier.height(14.dp))
                        if (!exam && session.chapterId != null) {
                            Text(state.chapterTitle, style = MaterialTheme.typography.titleMedium, color = colors.onPrimaryContainer)
                        }
                        Text(if (pending == 0) "${accuracyPercent(state.correctCount, total)}%" else "$pending 题",
                            style = MaterialTheme.typography.displayMediumEmphasized, color = colors.onPrimaryContainer)
                        Text(if (pending == 0) "正确率" else "解答题待自评", color = colors.onPrimaryContainer)
                    }
                }
            }
            item {
                PaperCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SectionTitle("答题情况")
                        listOf((if (exam) "试卷题数" else "练习题数") to total, "答对" to state.correctCount,
                            "答错" to state.answeredCount - state.correctCount - pending,
                            "未作答" to total - state.answeredCount, "待自评" to pending).forEach { (label, amount) ->
                            Row(Modifier.fillMaxWidth()) {
                                Text(label, Modifier.weight(1f), color = colors.onSurfaceVariant)
                                Text(amount.toString() + " 题", style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    }
                }
            }
            if (nextChapter != null) {
                item {
                    Button(onClick = { continuePractice(nextChapter.id) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text("下一章节 · ${nextChapter.title}")
                    }
                }
            }
            if (wrongRemaining == true) {
                item {
                    Button(onClick = { continuePractice(session.chapterId) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text("开始下一轮错题重做")
                    }
                }
            } else if (wrongRemaining == false) {
                item { Text("错题已全部订正", color = colors.onSurfaceVariant) }
            }
            if (session.mode == PracticeMode.SEQUENTIAL || session.mode == PracticeMode.FAVORITE) {
                item {
                    FilledTonalButton(onClick = { continuePractice(session.chapterId) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(if (session.chapterId != null) "重新练习本章" else "重新练习")
                    }
                }
            }
            item {
                val label = when {
                    exam && pending > 0 -> "查看试卷并自评"
                    exam -> "查看试卷"
                    pending > 0 -> "回顾练习并自评"
                    else -> "回顾练习"
                }
                val modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                if (exam) {
                    Button(onClick = review, modifier = modifier) { Text(label) }
                } else {
                    OutlinedButton(onClick = review, modifier = modifier) { Text(label) }
                }
            }
        }
    }
}
