package com.zuoti.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.zuoti.app.data.*

@Composable
internal fun WholePaperQuestions(repo: PracticeRepository, session: Session, reviewing: Boolean,
                                state: LazyListState, run: RunAction, modifier: Modifier = Modifier) {
    val ids = session.questionIds
    val questions = remember(repo, ids) { repo.paperQuestions(ids) }.collectAsState(null).value
    val entries = remember(repo, session.id) { repo.pickerQuestions(session.id) }.collectAsState(null).value
    if (questions == null || entries == null) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val submitsEachAnswer = session.submitsEachAnswer
    val focus = LocalFocusManager.current
    LazyColumn(modifier.fillMaxWidth(), state = state,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
        itemsIndexed(ids, key = { _, id -> id }) { index, id ->
            val q = questions[id] ?: return@itemsIndexed
            val entry = entries[id]
            val submitted = entry?.submitted == true
            val editable = session.finishedAt == null && !reviewing && !submitted
            val feedback = reviewing || (submitsEachAnswer && submitted)
            var draft by remember(session.id, submitted) { mutableStateOf<List<String>?>(null) }
            val answer = when {
                submitted -> entry.answer
                reviewing -> emptyList()
                else -> draft ?: entry?.answer.orEmpty()
            }
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("第 ${index + 1} 题 · ${q.type.displayName}", style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary)
                    val favorite = entry?.favorite == true
                    IconToggleButton(checked = favorite, onCheckedChange = { run { repo.toggleFavorite(id) } }) {
                        Icon(if (favorite) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                            if (favorite) "取消收藏" else "收藏")
                    }
                }
                QuestionPrompt(q, feedback)
                AnswerEditor(q, answer, editable, feedback) { value ->
                    draft = value
                    run { repo.editAnswer(session, q, value) }
                }
                if (feedback) {
                    AnswerFeedback(q, submitted, entry?.correct) { correct -> run { repo.selfGrade(session.id, id, correct) } }
                } else if (editable && submitsEachAnswer) {
                    FilledTonalButton(onClick = {
                        focus.clearFocus()
                        run { repo.submit(session.id, id, answer) }
                    }, enabled = session.canSubmitAnswer(q, answer), modifier = Modifier.align(Alignment.End)) {
                        Text(if (session.mode != PracticeMode.EXAM && answer.all { it.isBlank() }) "查看答案" else "提交答案")
                    }
                }
            }
        }
    }
}
