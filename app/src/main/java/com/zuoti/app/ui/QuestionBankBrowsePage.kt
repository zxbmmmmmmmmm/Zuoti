package com.zuoti.app.ui

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zuoti.app.data.BrowseQuestion
import com.zuoti.app.data.ChapterRow
import com.zuoti.app.data.PracticeRepository
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

internal data class BrowsePosition(
    val questionId: String?,
    val index: Int,
    val offset: Int
)

internal class BrowseProgressStore(private val prefs: SharedPreferences) {
    private fun coursePrefix(courseId: String) = Uri.encode(courseId)
    private fun chapterPrefKey(courseId: String) = "chapter|${coursePrefix(courseId)}"
    private fun scopeKey(courseId: String, chapterId: String?) =
        "${coursePrefix(courseId)}|${chapterId?.let(Uri::encode).orEmpty()}"

    fun loadSelectedChapter(courseId: String): String? =
        prefs.getString(chapterPrefKey(courseId), null)

    fun saveSelectedChapter(courseId: String, chapterId: String?) {
        prefs.edit().apply {
            if (chapterId == null) remove(chapterPrefKey(courseId))
            else putString(chapterPrefKey(courseId), chapterId)
        }.apply()
    }

    fun loadPosition(courseId: String, chapterId: String?): BrowsePosition {
        val key = scopeKey(courseId, chapterId)
        return BrowsePosition(
            questionId = prefs.getString("q|$key", null),
            index = prefs.getInt("i|$key", 0).coerceAtLeast(0),
            offset = prefs.getInt("o|$key", 0).coerceAtLeast(0)
        )
    }

    fun savePosition(courseId: String, chapterId: String?, questionId: String?, index: Int, offset: Int) {
        val key = scopeKey(courseId, chapterId)
        prefs.edit()
            .putString("q|$key", questionId)
            .putInt("i|$key", index.coerceAtLeast(0))
            .putInt("o|$key", offset.coerceAtLeast(0))
            .apply()
    }

    fun clearCourse(courseId: String) {
        val prefix = coursePrefix(courseId)
        val chapterKey = chapterPrefKey(courseId)
        val editor = prefs.edit()
        for (key in prefs.all.keys) {
            if (key == chapterKey ||
                key.startsWith("q|$prefix|") ||
                key.startsWith("i|$prefix|") ||
                key.startsWith("o|$prefix|")
            ) {
                editor.remove(key)
            }
        }
        editor.apply()
    }

    companion object {
        fun open(context: Context) = BrowseProgressStore(
            context.getSharedPreferences("question-bank-browse", Context.MODE_PRIVATE)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuestionBankBrowsePage(
    repo: PracticeRepository,
    courseId: String,
    run: RunAction,
    back: () -> Unit
) {
    val context = LocalContext.current
    val store = remember(context) { BrowseProgressStore.open(context) }
    val chapters by remember(repo, courseId) { repo.chapterList(courseId) }.collectAsState(null)
    var selectedChapterId by rememberSaveable(courseId) {
        mutableStateOf(store.loadSelectedChapter(courseId))
    }

    LaunchedEffect(chapters, selectedChapterId) {
        val loaded = chapters ?: return@LaunchedEffect
        if (selectedChapterId != null && loaded.none { it.id == selectedChapterId }) {
            selectedChapterId = null
            store.saveSelectedChapter(courseId, null)
        }
    }

    val questions by remember(repo, courseId, selectedChapterId) {
        repo.browseQuestions(courseId, selectedChapterId)
    }.collectAsState(null)

    var picker by rememberSaveable(courseId) { mutableStateOf(false) }
    var visibleIndex by remember(courseId, selectedChapterId) { mutableIntStateOf(0) }
    var jumpTarget by remember(courseId, selectedChapterId) { mutableStateOf<Int?>(null) }

    Column(Modifier.fillMaxSize()) {
        val loadedQuestions = questions
        PageHeader("浏览题库", back) {
            if (!loadedQuestions.isNullOrEmpty()) {
                val displayIndex = visibleIndex.coerceIn(0, loadedQuestions.lastIndex)
                TextButton(onClick = { picker = true }) {
                    Text("${displayIndex + 1} / ${loadedQuestions.size}", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        val loadedChapters = chapters
        if (!loadedChapters.isNullOrEmpty()) {
            ChapterFilterRow(
                chapters = loadedChapters,
                selectedChapterId = selectedChapterId,
                onSelect = { next ->
                    if (selectedChapterId != next) {
                        selectedChapterId = next
                        store.saveSelectedChapter(courseId, next)
                    }
                }
            )
        }

        if (loadedQuestions == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (loadedQuestions.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                StateNote(
                    title = "暂时没有题目",
                    detail = if (selectedChapterId == null) "当前课程还没有可浏览的题目。" else "当前章节还没有题目。"
                )
            }
        } else {
            key(courseId, selectedChapterId) {
                val initial = remember(courseId, selectedChapterId) {
                    resolveInitialPosition(store.loadPosition(courseId, selectedChapterId), loadedQuestions)
                }
                val listState = rememberLazyListState(
                    initialFirstVisibleItemIndex = initial.first,
                    initialFirstVisibleItemScrollOffset = initial.second
                )
                val latestQuestions by rememberUpdatedState(loadedQuestions)

                LaunchedEffect(listState) {
                    snapshotFlow { listState.firstVisibleItemIndex }
                        .distinctUntilChanged()
                        .collect { idx -> visibleIndex = idx }
                }

                LaunchedEffect(courseId, selectedChapterId, listState) {
                    snapshotFlow {
                        if (listState.isScrollInProgress) null
                        else listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
                    }.filterNotNull().distinctUntilChanged().collect { (idx, offset) ->
                        val items = latestQuestions
                        if (items.isNotEmpty()) {
                            val clamped = idx.coerceIn(0, items.lastIndex)
                            store.savePosition(courseId, selectedChapterId, items[clamped].question.id, clamped, offset)
                        }
                    }
                }

                DisposableEffect(courseId, selectedChapterId, listState) {
                    onDispose {
                        val items = latestQuestions
                        if (items.isNotEmpty()) {
                            val clamped = listState.firstVisibleItemIndex.coerceIn(0, items.lastIndex)
                            store.savePosition(
                                courseId,
                                selectedChapterId,
                                items[clamped].question.id,
                                clamped,
                                listState.firstVisibleItemScrollOffset
                            )
                        }
                    }
                }

                LaunchedEffect(jumpTarget, listState) {
                    val target = jumpTarget ?: return@LaunchedEffect
                    jumpTarget = null
                    val items = latestQuestions
                    if (items.isNotEmpty()) {
                        val clamped = target.coerceIn(0, items.lastIndex)
                        listState.scrollToItem(clamped)
                        store.savePosition(courseId, selectedChapterId, items[clamped].question.id, clamped, 0)
                    }
                }

                BrowseQuestionList(
                    questions = loadedQuestions,
                    showChapterTitle = selectedChapterId == null,
                    state = listState,
                    onToggleFavorite = { questionId -> run { repo.toggleFavorite(questionId) } },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    if (picker && !questions.isNullOrEmpty()) {
        val loaded = questions!!
        val currentIdx = visibleIndex.coerceIn(0, loaded.lastIndex)
        ModalBottomSheet(onDismissRequest = { picker = false }, modifier = Modifier.fillMaxHeight()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SectionTitle("选择题号")
                Text(
                    "共 ${loaded.size} 题",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(72.dp),
                modifier = Modifier.fillMaxWidth().weight(1f),
                state = rememberLazyGridState(initialFirstVisibleItemIndex = currentIdx),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(loaded.size, key = { loaded[it].question.id }) { i ->
                    val selected = i == currentIdx
                    val item = loaded[i]
                    val colors = MaterialTheme.colorScheme
                    Surface(
                        selected = selected,
                        onClick = {
                            picker = false
                            jumpTarget = i
                        },
                        shape = MaterialTheme.shapes.medium,
                        color = if (selected) colors.primaryContainer else colors.surfaceContainerHigh,
                        contentColor = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        border = if (selected) BorderStroke(2.dp, colors.primary) else null
                    ) {
                        Row(
                            Modifier.heightIn(min = 48.dp).padding(6.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${i + 1}", style = MaterialTheme.typography.titleMedium)
                            if (item.favorite) {
                                Spacer(Modifier.width(2.dp))
                                Icon(Icons.Filled.Bookmark, "已收藏", Modifier.size(14.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun resolveInitialPosition(saved: BrowsePosition, questions: List<BrowseQuestion>): Pair<Int, Int> {
    if (questions.isEmpty()) return 0 to 0
    val matched = saved.questionId?.let { id -> questions.indexOfFirst { it.question.id == id } } ?: -1
    return when {
        matched >= 0 -> matched to if (matched == saved.index) saved.offset else 0
        else -> saved.index.coerceIn(0, questions.lastIndex) to 0
    }
}

@Composable
private fun ChapterFilterRow(
    chapters: List<ChapterRow>,
    selectedChapterId: String?,
    onSelect: (String?) -> Unit
) {
    val rowState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(chapters, selectedChapterId) {
        val targetIndex = if (selectedChapterId == null) 0
        else chapters.indexOfFirst { it.id == selectedChapterId }.let { if (it >= 0) it + 1 else 0 }
        if (targetIndex > 0) {
            rowState.scrollToItem((targetIndex - 1).coerceAtLeast(0))
        }
    }
    LazyRow(
        state = rowState,
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "all-chapters") {
            FilterChip(
                selected = selectedChapterId == null,
                onClick = {
                    onSelect(null)
                    scope.launch { rowState.animateScrollToItem(0) }
                },
                label = { Text("全部章节") }
            )
        }
        items(chapters, key = { it.id }) { chapter ->
            FilterChip(
                selected = selectedChapterId == chapter.id,
                onClick = { onSelect(chapter.id) },
                label = {
                    Text(
                        "${chapter.title} (${chapter.total})",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
        }
    }
}

@Composable
private fun BrowseQuestionList(
    questions: List<BrowseQuestion>,
    showChapterTitle: Boolean,
    state: LazyListState,
    onToggleFavorite: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        state = state,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)
    ) {
        itemsIndexed(questions, key = { _, item -> item.question.id }) { index, row ->
            val q = row.question
            val header = buildString {
                append("第 ${index + 1} 题 · ${q.type.displayName}")
                if (showChapterTitle && row.chapterTitle.isNotBlank()) {
                    append(" · ${row.chapterTitle}")
                }
            }
            Column(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        header,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    IconToggleButton(
                        checked = row.favorite,
                        onCheckedChange = { onToggleFavorite(q.id) }
                    ) {
                        Icon(
                            if (row.favorite) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                            if (row.favorite) "取消收藏" else "收藏",
                            tint = if (row.favorite) colors.primary else colors.onSurfaceVariant
                        )
                    }
                }
                QuestionPrompt(q, showFeedback = true)
                if (q.options.isNotEmpty()) {
                    AnswerEditor(q, emptyList(), editable = false, showFeedback = true) {}
                }
                PaperCard(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AnswerReference(q)
                    }
                }
            }
            if (index < questions.lastIndex) {
                HorizontalDivider(
                    Modifier.padding(vertical = 4.dp),
                    color = colors.outlineVariant.copy(alpha = 0.5f)
                )
            }
        }
    }
}
