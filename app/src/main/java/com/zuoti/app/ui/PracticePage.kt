package com.zuoti.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.zuoti.app.Analytics
import com.zuoti.app.data.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

internal enum class MemorizeLayout { PAGED, WHOLE_PAPER }

@Composable
private fun nextPracticeChapter(repo: PracticeRepository, session: Session): ChapterRow? {
    if (session.mode != PracticeMode.SEQUENTIAL || session.chapterId == null) return null
    val chapters by remember(repo, session.courseId) { repo.chapterList(session.courseId) }.collectAsState(emptyList())
    return remember(chapters, session.chapterId) {
        chapters.asSequence().dropWhile { it.id != session.chapterId }.drop(1).firstOrNull { it.total > 0 }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PracticePage(
    repo: PracticeRepository,
    id: String,
    run: RunAction,
    back: () -> Unit,
    active: Boolean,
    swipeSubmit: Boolean,
    initialReview: Boolean,
    initialMemorizeLayout: MemorizeLayout?,
    cancelExam: () -> Unit,
    restart: () -> Unit,
    continuePractice: (Session, String?, MemorizeLayout?) -> Unit
) {
    val current by remember(repo, id) { repo.screen(id) }.collectAsState(null)
    val screen = current
    if (screen == null) {
        PageHeader("练习", back)
        return
    }
    val session = screen.session
    var finishedPages by rememberSaveable(id) {
        mutableStateOf(listOf(if (initialReview) "review" else "result"))
    }
    var reviewStart by rememberSaveable(id) { mutableIntStateOf(0) }
    val pages = if (session.finishedAt == null) listOf("questions") else finishedPages
    val showResult = { finishedPages = listOf("result") }
    PageTransitions(pages, showResult, active) { page, current ->
        if (page == "result") {
            if (current) LaunchedEffect(id) {
                Analytics.screen(if (session.mode == PracticeMode.EXAM) "exam_result" else "practice_result")
            }
            val nextChapter = nextPracticeChapter(repo, session)
            val wrongRemaining = if (session.mode == PracticeMode.WRONG) {
                val remaining by remember(repo, session.courseId, session.chapterId) {
                    repo.hasWrongQuestions(session.courseId, session.chapterId)
                }.collectAsState(null)
                remaining
            } else null
            SessionResult(screen, back, nextChapter, wrongRemaining, { chapter ->
                continuePractice(session, chapter, null)
            }) {
                run {
                    val start = if (screen.pendingCount > 0) repo.firstPendingIndex(id) ?: 0 else 0
                    repo.move(id, start)
                    reviewStart = start
                    finishedPages = listOf("result", "review")
                }
            }
        } else {
            val reviewing = page == "review"
            val goBack = if (reviewing && pages.size > 1) showResult else back
            PracticeQuestions(repo, id, screen, run, goBack, showResult, reviewing, current, swipeSubmit, cancelExam, restart,
                initialPage = if (reviewing) reviewStart else session.index,
                initialMemorizeLayout = if (reviewing) null else initialMemorizeLayout,
                onNextChapter = { chapter, layout -> continuePractice(session, chapter, layout) })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PracticeQuestions(repo: PracticeRepository, id: String, screen: PracticeScreen, run: RunAction,
                              back: () -> Unit, showResult: () -> Unit, reviewing: Boolean, current: Boolean, swipeSubmit: Boolean,
                              cancelExam: () -> Unit, restart: () -> Unit, initialPage: Int,
                              initialMemorizeLayout: MemorizeLayout?, onNextChapter: (String, MemorizeLayout) -> Unit) {
    val session = screen.session
    val q = screen.question
    val exam = session.mode == PracticeMode.EXAM
    val liveExam = exam && session.finishedAt == null
    val submitsEachAnswer = session.submitsEachAnswer
    val deferFeedback = liveExam && !submitsEachAnswer
    var history by rememberSaveable { mutableStateOf(false) }
    var picker by rememberSaveable { mutableStateOf(false) }
    var submitExam by rememberSaveable { mutableStateOf(false) }
    var confirmCancelExam by rememberSaveable { mutableStateOf(false) }
    var confirmFinish by rememberSaveable { mutableStateOf(false) }
    var confirmRestart by rememberSaveable(id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var wholePaper by rememberSaveable(id) { mutableStateOf(initialMemorizeLayout == MemorizeLayout.WHOLE_PAPER) }
    val canMemorize = session.mode == PracticeMode.SEQUENTIAL && session.finishedAt == null && !reviewing
    var memorizeEnabled by rememberSaveable(id) { mutableStateOf(initialMemorizeLayout != null) }
    val memorizing = canMemorize && memorizeEnabled
    if (current) LaunchedEffect(id, reviewing, memorizing, exam) {
        Analytics.screen(when {
            reviewing && exam -> "exam_review"
            reviewing -> "practice_review"
            exam -> "exam_questions"
            memorizing -> "memorize"
            else -> "practice_questions"
        })
    }
    val readOnly = reviewing || memorizing
    val entries = if (wholePaper || picker || deferFeedback) {
        remember(repo, id) { repo.pickerQuestions(id) }.collectAsState(null).value
    } else null
    val attempt = screen.attempt
    var localAnswer by remember(id, q.id, attempt?.id, reviewing, wholePaper) { mutableStateOf<List<String>?>(null) }
    val answer = localAnswer ?: screen.answer
    var revealFeedbackFor by remember(id) { mutableStateOf<String?>(null) }
    val editable = attempt == null && !readOnly
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val count = session.questionIds.size
    val index = session.index
    var modeStart by rememberSaveable(id) { mutableIntStateOf(initialPage) }
    val pager = key(wholePaper) { rememberPagerState(initialPage = modeStart) { count } }
    val list = key(wholePaper) { rememberLazyListState(initialFirstVisibleItemIndex = modeStart) }
    val visibleIndex by remember(wholePaper, pager, list) {
        derivedStateOf { if (wholePaper) list.firstVisibleItemIndex else pager.currentPage }
    }
    val atPaperEnd by remember(list) {
        derivedStateOf { list.layoutInfo.totalItemsCount > 0 && !list.canScrollForward }
    }
    fun switchMode() {
        focus.clearFocus()
        modeStart = visibleIndex
        wholePaper = !wholePaper
    }
    val scope = rememberCoroutineScope()
    val dragging by pager.interactionSource.collectIsDraggedAsState()
    // A vertical fling can briefly start a pager scroll without moving it horizontally.
    val paging by remember(pager) {
        derivedStateOf {
            pager.currentPageOffsetFraction != 0f ||
                pager.currentPage != pager.settledPage || pager.targetPage != pager.settledPage
        }
    }
    val changingPage = dragging || paging
    val ready = !changingPage && pager.settledPage == index
    LaunchedEffect(pager, list, wholePaper, current) {
        if (current) snapshotFlow {
            if (!wholePaper) pager.settledPage else list.firstVisibleItemIndex.takeUnless { list.isScrollInProgress }
        }.collect { page -> if (page != null) run { repo.move(id, page) } }
    }
    LaunchedEffect(changingPage) {
        if (changingPage) focus.clearFocus()
    }
    val last = index == count - 1
    // Only pages currently composed by the pager can be touched, including adjacent previews.
    val swipeAnswers = remember(id, wholePaper, reviewing) { mutableMapOf<String, Pair<Question, List<String>>>() }
    var lastPageSubmitted by remember(id, wholePaper, reviewing) { mutableStateOf(false) }
    val pendingSubmissions = remember(id, wholePaper, reviewing) { mutableSetOf<String>() }
    fun enqueueSubmission(question: Question, values: List<String>, fromSwipe: Boolean = false,
                          reveal: Boolean = true) {
        if (!pendingSubmissions.add(question.id)) return
        if (reveal) {
            focus.clearFocus()
            revealFeedbackFor = question.id.takeIf {
                values.all { it.isBlank() } || (question.options.isEmpty() && question.keywords.isEmpty())
            }
        }
        run {
            var accepted = false
            try {
                accepted = repo.submit(id, question.id, values, fromSwipe = fromSwipe)
                if (accepted) {
                    val method = if (fromSwipe) "swipe" else if (reveal) "button" else "auto"
                    Analytics.event("answer_submit", "method" to method,
                        "practice_mode" to session.mode.name.lowercase(), "question_type" to question.type.name.lowercase())
                }
            } finally {
                if (!accepted) pendingSubmissions.remove(question.id)
            }
        }
    }
    val change: (List<String>) -> Unit = {
        localAnswer = it
        if (submitsEachAnswer && (q.type == QuestionType.SINGLE || q.type == QuestionType.TRUE_FALSE)) {
            enqueueSubmission(q, it, reveal = false)
        } else {
            run { repo.editAnswer(session, q, it) }
        }
    }
    val submitting = submitsEachAnswer && editable
    val blankAnswer = answer.all { it.isBlank() }
    fun move(target: Int) {
        focus.clearFocus()
        scope.launch { if (wholePaper) list.scrollToItem(target) else pager.animateScrollToPage(target) }
    }
    fun endPractice() {
        focus.clearFocus()
        if (screen.answeredCount < count) confirmFinish = true
        else run { repo.finishPractice(id) }
    }
    val nextChapter = if (memorizing) {
        nextPracticeChapter(repo, session)?.takeIf { !wholePaper || atPaperEnd }
    } else null
    val endLabel = when {
        nextChapter != null -> "下一章"
        memorizing -> "退出背题"
        reviewing -> "查看结果"
        liveExam -> "交卷"
        else -> "结束练习"
    }
    fun onEnd() {
        when {
            nextChapter != null -> onNextChapter(nextChapter.id,
                if (wholePaper) MemorizeLayout.WHOLE_PAPER else MemorizeLayout.PAGED)
            memorizing -> memorizeEnabled = false
            reviewing -> showResult()
            liveExam -> { focus.clearFocus(); submitExam = true }
            else -> endPractice()
        }
    }
    Column(Modifier.fillMaxSize()) {
        val title = when {
            wholePaper -> "整卷浏览"
            exam && reviewing -> "试卷回顾"
            exam -> "模拟考试"
            reviewing -> "练习回顾"
            session.mode == PracticeMode.WRONG -> "错题重做"
            else -> screen.chapterTitle
        }
        PageHeader(title, back) {
            if (canMemorize) {
                PracticeModeSwitch(memorizing) { enabled ->
                    focus.clearFocus()
                    memorizeEnabled = enabled
                }
            }
            Box {
                IconButton(enabled = wholePaper || ready, onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "更多操作") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("选择题号") }, leadingIcon = { Icon(Icons.Outlined.GridView, null) },
                        onClick = { menu = false; picker = true })
                    if (!wholePaper && !liveExam) DropdownMenuItem(text = { Text("本题历史") }, leadingIcon = { Icon(Icons.Outlined.History, null) },
                        onClick = { menu = false; history = true })
                    if (!wholePaper && !exam && !readOnly && session.mode != PracticeMode.WRONG && attempt?.correct != null) {
                        DropdownMenuItem(text = { Text("重做本题") },
                            leadingIcon = { Icon(Icons.Outlined.Replay, null) },
                            onClick = { menu = false; run { repo.retry(id, q.id) } })
                    }
                    if (!readOnly && session.finishedAt == null) DropdownMenuItem(text = { Text("重新开始") },
                        leadingIcon = { Icon(Icons.Outlined.RestartAlt, null) },
                        onClick = { menu = false; focus.clearFocus(); confirmRestart = true })
                    if (liveExam) {
                        DropdownMenuItem(text = { Text("交卷") }, onClick = { menu = false; submitExam = true })
                        DropdownMenuItem(text = { Text("取消考试") }, onClick = {
                            menu = false
                            focus.clearFocus()
                            confirmCancelExam = true
                        })
                    }
                    if (!exam && !readOnly) DropdownMenuItem(text = { Text("结束练习") },
                        onClick = { menu = false; endPractice() })
                    if (reviewing) DropdownMenuItem(text = { Text(if (exam) "考试结果" else "练习总结") },
                        onClick = { menu = false; showResult() })
                }
            }
        }
        if (wholePaper) {
            if (liveExam && session.deadline != null) Box(Modifier.padding(horizontal = 20.dp)) { Countdown(session.deadline) }
            WholePaperQuestions(repo, session, entries, reviewing, memorizing, list, run, Modifier.weight(1f))
        } else {
            SwipeSubmitArea(
                pageForSwipe = {
                    val target = pager.targetPage
                    val pageId = session.questionIds[target]
                    when {
                        !current || !swipeSubmit || readOnly || session.finishedAt != null -> null
                        pageId in swipeAnswers && pageId !in pendingSubmissions -> target to PracticeSwipe.SUBMIT
                        target == count - 1 && !exam && (lastPageSubmitted || pageId in pendingSubmissions) ->
                            target to PracticeSwipe.FINISH
                        else -> null
                    }
                },
                onCapture = { page ->
                    // Touching during a fling can stop it between pages. Finish the remaining
                    // distance from that offset instead of snapping the content under the finger.
                    if (pager.currentPage != page || pager.currentPageOffsetFraction != 0f) {
                        scope.launch { pager.animateScrollToPage(page, animationSpec = tween(140)) }
                    }
                },
                onRelease = { page, action ->
                    when (action) {
                        PracticeSwipe.FINISH -> endPractice()
                        PracticeSwipe.SUBMIT -> swipeAnswers[session.questionIds[page]]?.let { (question, values) ->
                            enqueueSubmission(question, values, fromSwipe = true)
                        }
                    }
                },
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) {
                HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(),
                    beyondViewportPageCount = 1, key = { session.questionIds[it] }) { page ->
                    val pageId = session.questionIds[page]
                    val active = pageId == q.id
                    var preview by remember(id, pageId, reviewing) { mutableStateOf<PracticeScreen?>(null) }
                    if (active) SideEffect { preview = screen }
                    LaunchedEffect(id, pageId, active, reviewing) {
                        if (!active) preview = repo.previewQuestion(id, pageId)
                    }
                    DisposableEffect(pageId) {
                        onDispose { swipeAnswers.remove(pageId) }
                    }
                    val content = if (active) screen else preview ?: return@HorizontalPager
                    val question = content.question
                    val result = content.attempt
                    val values = if (active) answer else content.answer
                    SideEffect {
                        if (page == count - 1) lastPageSubmitted = result != null
                        if (result != null) pendingSubmissions.remove(pageId)
                        if (!readOnly && submitsEachAnswer && result == null &&
                            session.canSubmitAnswer(question, values, fromSwipe = true)) {
                            swipeAnswers[pageId] = question to values
                        } else {
                            swipeAnswers.remove(pageId)
                        }
                    }
                    val showFeedback = reviewing || (submitsEachAnswer && result != null)
                    val visibility = if (active) Modifier else Modifier.clearAndSetSemantics { }
                    Column(Modifier.fillMaxSize().then(visibility).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (liveExam && session.deadline != null) Countdown(session.deadline)
                        else if (exam || reviewing || session.mode == PracticeMode.WRONG)
                            Text(content.chapterTitle, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                        QuestionHeader(favorite = content.favorite, enabled = active && ready,
                            onToggleFavorite = { run { repo.toggleFavorite(question.id) } }) {
                            Surface(shape = MaterialTheme.shapes.medium, color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
                                Text(question.type.displayName, Modifier.padding(horizontal = 12.dp, vertical = 5.dp), style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        if (memorizing) {
                            QuestionWithReference(question)
                            return@Column
                        }
                        QuestionPrompt(question, showFeedback)
                        val displayedAnswer = when {
                            result != null -> result.answer
                            reviewing -> emptyList()
                            active -> answer
                            else -> content.answer
                        }
                        AnswerEditor(question, displayedAnswer, editable && active && ready, showFeedback, change)
                        if (showFeedback) {
                            val requester = remember { BringIntoViewRequester() }
                            PaperCard(Modifier.fillMaxWidth().bringIntoViewRequester(requester)) {
                                AnswerFeedback(question, result != null, result?.correct, Modifier.padding(16.dp)) { correct ->
                                    run { repo.selfGrade(id, pageId, correct) }
                                }
                            }
                            LaunchedEffect(result?.id, active, ready) {
                                if (active && ready && revealFeedbackFor == pageId) {
                                    revealFeedbackFor = null
                                    requester.bringIntoView()
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
        val completed = when {
            memorizing -> if (wholePaper && atPaperEnd) count else visibleIndex + 1
            deferFeedback -> remember(entries) {
                entries?.values?.count { entry -> entry.answer.any { it.isNotBlank() } }
            }
            else -> screen.answeredCount
        }
        PracticeProgressBar(screen, completed, memorizing, showResults = !memorizing && !deferFeedback)
        if (wholePaper) {
            Button(onClick = ::onEnd, modifier = Modifier.align(Alignment.End).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(endLabel)
            }
        } else {
            Surface(color = colors.surfaceContainer) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { focus.clearFocus(); picker = true }) {
                        Text("${visibleIndex + 1} / $count", style = MaterialTheme.typography.labelLarge)
                    }
                    FilledTonalButton(onClick = { move(index - 1) }, enabled = ready && index > 0,
                        modifier = Modifier.weight(1f)) {
                        Text("上一题")
                    }
                    val label = when {
                        submitting && !exam && blankAnswer -> "查看答案"
                        submitting -> "提交答案"
                        !last -> "下一题"
                        else -> endLabel
                    }
                    Button(onClick = {
                        when {
                            submitting -> enqueueSubmission(q, answer)
                            !last -> move(index + 1)
                            else -> onEnd()
                        }
                    }, enabled = ready && (!submitting || session.canSubmitAnswer(q, answer)),
                        modifier = Modifier.weight(1.15f)) {
                        Text(label)
                    }
                }
            }
        }
    }
    if (submitExam && liveExam) AlertDialog(onDismissRequest = { submitExam = false },
        title = { Text("确认交卷？") },
        text = { Text("交卷后可查看整张试卷的答案与解析，未作答的题目按零分计入。") },
        confirmButton = { Button(onClick = { submitExam = false; run { repo.finishExam(id) } }) { Text("确认交卷") } },
        dismissButton = { TextButton(onClick = { submitExam = false }) { Text("继续作答") } })
    if (confirmCancelExam && liveExam) AlertDialog(onDismissRequest = { confirmCancelExam = false },
        title = { Text("取消本次考试？") },
        text = {
            Text(if (submitsEachAnswer) "考试进度和未提交的草稿将删除，已提交的作答会保留在做题历史中。"
                else "本次考试的进度和草稿将删除，无法恢复。")
        },
        confirmButton = { TextButton(onClick = { confirmCancelExam = false; cancelExam() }) {
            Text("确认取消", color = colors.error)
        } },
        dismissButton = { TextButton(onClick = { confirmCancelExam = false }) { Text("继续作答") } })
    if (confirmRestart && session.finishedAt == null) AlertDialog(onDismissRequest = { confirmRestart = false },
        title = { Text("从第一题重新开始？") },
        text = { Text("保留已提交的做题记录，放弃本轮未提交的草稿。新一轮将按原题序从第一题开始。" +
            if (session.deadline != null) "考试将重新计时。" else "") },
        confirmButton = { Button(onClick = { confirmRestart = false; restart() }) { Text("重新开始") } },
        dismissButton = { TextButton(onClick = { confirmRestart = false }) { Text("取消") } })
    if (confirmFinish && !exam && !reviewing) AlertDialog(onDismissRequest = { confirmFinish = false },
        title = { Text("结束练习？") }, text = { Text("还有 ${count - screen.answeredCount} 题未提交，将计为未作答。") },
        confirmButton = { Button(onClick = { confirmFinish = false; run { repo.finishPractice(id) } }) { Text("确认结束") } },
        dismissButton = { TextButton(onClick = { confirmFinish = false }) { Text("继续作答") } })
    if (picker) ModalBottomSheet(onDismissRequest = { picker = false }, modifier = Modifier.fillMaxHeight()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            SectionTitle("选择题号")
            TextButton(onClick = { picker = false; switchMode() }) {
                Text(if (wholePaper) "逐题浏览" else "整卷浏览")
            }
        }
        if (entries == null) {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            LazyVerticalGrid(GridCells.Adaptive(80.dp), Modifier.fillMaxWidth().weight(1f),
                state = rememberLazyGridState(initialFirstVisibleItemIndex = visibleIndex),
                contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(count, key = { session.questionIds[it] }) { i ->
                    val entry = entries[session.questionIds[i]]
                    QuestionNumber(i + 1, visibleIndex == i, entry, deferFeedback) { picker = false; move(i) }
                }
            }
        }
    }
    if (history) ModalBottomSheet(onDismissRequest = { history = false }) {
        HistoryPanel(repo, q, run)
    }
}

private enum class PickerStatus(val label: String, val icon: ImageVector? = null) {
    UNANSWERED("未做"),
    CORRECT("正确"),
    WRONG("错误"),
    DRAFT("未提交", Icons.Outlined.Edit),
    ANSWERED("已作答", Icons.Outlined.Edit),
    PENDING("待自评", Icons.Outlined.Schedule)
}

@Composable
private fun QuestionNumber(number: Int, selected: Boolean, entry: PickerQuestion?, deferFeedback: Boolean, onClick: () -> Unit) {
    val status = when {
        !deferFeedback && entry?.correct == true -> PickerStatus.CORRECT
        !deferFeedback && entry?.correct == false -> PickerStatus.WRONG
        !deferFeedback && entry?.submitted == true -> PickerStatus.PENDING
        entry?.answer?.any { it.isNotBlank() } == true -> if (deferFeedback) PickerStatus.ANSWERED else PickerStatus.DRAFT
        else -> PickerStatus.UNANSWERED
    }
    val colors = MaterialTheme.colorScheme
    val (background, foreground) = when (status) {
        PickerStatus.UNANSWERED -> colors.surfaceContainerHigh to colors.onSurfaceVariant
        PickerStatus.CORRECT -> correctAnswerColors()
        PickerStatus.WRONG -> colors.errorContainer to colors.onErrorContainer
        else -> colors.secondaryContainer to colors.onSecondaryContainer
    }
    Surface(selected = selected, onClick = onClick, shape = MaterialTheme.shapes.medium,
        modifier = if (status.icon == null) Modifier.semantics { stateDescription = status.label } else Modifier,
        color = background, contentColor = foreground, border = if (selected) BorderStroke(2.dp, foreground) else null) {
        Column(Modifier.heightIn(min = 52.dp).padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(number.toString(), style = MaterialTheme.typography.titleMedium)
                if (entry?.favorite == true) Icon(Icons.Filled.Bookmark, "已收藏", Modifier.size(14.dp))
            }
            status.icon?.let { icon ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Icon(icon, null, Modifier.size(13.dp))
                    Text(status.label, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun PracticeModeSwitch(memorizing: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val label = if (memorizing) "背题" else "做题"
    val compactWidth = 38.dp
    val offset by animateDpAsState(
        targetValue = if (memorizing) compactWidth else 0.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "做题背题切换"
    )
    Surface(
        checked = memorizing,
        onCheckedChange = { checked ->
            haptics.performHapticFeedback(if (checked) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
            onCheckedChange(checked)
        },
        modifier = Modifier.semantics {
            role = Role.Switch
            contentDescription = "背题模式"
            stateDescription = label
        },
        shape = CircleShape,
        color = colors.surfaceContainerHighest,
        contentColor = colors.onSurfaceVariant
    ) {
        Box(Modifier.clearAndSetSemantics { }.padding(3.dp), contentAlignment = Alignment.CenterStart) {
            // The sliding label covers the abbreviation for the selected mode.
            val compact = Modifier.width(compactWidth)
            val compactStyle = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Center)
            Text("做", compact, style = compactStyle)
            Text("背", compact.align(Alignment.CenterEnd), style = compactStyle)
            Text(
                label,
                modifier = Modifier.offset { IntOffset(offset.roundToPx(), 0) }
                    .padding(end = compactWidth)
                    .background(colors.primary, CircleShape)
                    .padding(horizontal = 16.dp, vertical = 5.dp),
                color = colors.onPrimary,
                style = MaterialTheme.typography.labelLargeEmphasized,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun Countdown(deadline: Long) {
    var now by remember(deadline) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(deadline) {
        while (now < deadline) { delay(500); now = System.currentTimeMillis() }
    }
    val secs = ((deadline - now + 999) / 1000).coerceAtLeast(0)
    Text(String.format(Locale.ROOT, "剩余 %02d:%02d", secs / 60, secs % 60),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun QuestionHeader(
    favorite: Boolean,
    onToggleFavorite: () -> Unit,
    enabled: Boolean = true,
    label: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { label() }
        IconToggleButton(checked = favorite, enabled = enabled, onCheckedChange = { onToggleFavorite() }) {
            Icon(if (favorite) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                if (favorite) "取消收藏" else "收藏", tint = if (favorite) colors.primary else colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun QuestionWithReference(q: Question) {
    QuestionPrompt(q, showFeedback = true)
    if (q.options.isNotEmpty()) {
        AnswerEditor(q, emptyList(), editable = false, showFeedback = true) {}
    }
    PaperCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AnswerReference(q)
        }
    }
}

@Composable
internal fun QuestionPrompt(q: Question, showFeedback: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (q.prompt.isNotBlank()) {
            Text(highlightedText(q.prompt, if (showFeedback) q.keywords else emptyList()), style = MaterialTheme.typography.titleLarge)
        }
        if (q.images.isNotEmpty()) {
            QuestionImageGallery(q.images)
        }
    }
}

@Composable
internal fun AnswerEditor(q: Question, answer: List<String>, editable: Boolean, showFeedback: Boolean, change: (List<String>) -> Unit) {
    when (q.type) {
        QuestionType.SINGLE, QuestionType.MULTIPLE, QuestionType.TRUE_FALSE -> Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            q.options.forEachIndexed { i, choice ->
                ChoiceRow(choice, optionPrefix(q.type, i), q.type == QuestionType.MULTIPLE, answer,
                    choice.id in q.correctOptionIds, showFeedback, editable, change)
            }
        }
        QuestionType.FILL -> Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            q.acceptedAnswers.indices.forEach { i ->
                OutlinedTextField(value = answer.getOrNull(i).orEmpty(), onValueChange = { text ->
                    change(List(q.acceptedAnswers.size) { if (it == i) text else answer.getOrNull(it).orEmpty() })
                }, readOnly = !editable, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("第 " + (i + 1) + " 空") })
            }
        }
        QuestionType.WRITTEN -> OutlinedTextField(value = answer.firstOrNull().orEmpty(), onValueChange = { change(listOf(it)) },
            readOnly = !editable, modifier = Modifier.fillMaxWidth(), minLines = 4, label = { Text("我的答案") })
    }
}

@Composable
private fun correctAnswerColors() = if (isSystemInDarkTheme()) Color(0xFF185332) to Color(0xFFABF2C1)
    else Color(0xFFD5F5DF) to Color(0xFF12502B)

@Composable
private fun highlightedText(text: String, keywords: List<String>, prefix: String = "") = remember(text, keywords, prefix) {
    buildAnnotatedString {
        append(prefix)
        append(text)
        val marker = SpanStyle(background = Color(0xFFFFDF80), color = Color(0xFF332500))
        for (word in keywords.distinct()) {
            if (word.isBlank()) continue
            var start = text.indexOf(word)
            while (start >= 0) {
                addStyle(marker, prefix.length + start, prefix.length + start + word.length)
                start = text.indexOf(word, start + 1)
            }
        }
    }
}

@Composable
private fun ChoiceRow(choice: Choice, prefix: String, multi: Boolean, answer: List<String>, correct: Boolean,
                      showFeedback: Boolean, editable: Boolean, change: (List<String>) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val selected = choice.id in answer
    val control = if (multi) Modifier.toggleable(selected, enabled = editable, role = Role.Checkbox) { checked ->
        change(if (checked) answer + choice.id else answer - choice.id)
    } else Modifier.selectable(selected, enabled = editable, role = Role.RadioButton) { change(listOf(choice.id)) }
    val (background, foreground) = when {
        showFeedback && correct -> correctAnswerColors()
        showFeedback && selected -> colors.errorContainer to colors.onErrorContainer
        selected -> colors.primaryContainer to colors.onPrimaryContainer
        else -> Color.Transparent to colors.onSurface
    }
    val verdict = when {
        !showFeedback || !multi -> null
        correct && selected -> "选对"
        correct && answer.isNotEmpty() -> "漏选"
        correct -> "正确选项"
        selected -> "误选"
        else -> null
    }
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(background)) {
        Row(Modifier.fillMaxWidth().then(control).heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (multi) Checkbox(selected, null) else RadioButton(selected, null)
            Column(Modifier.weight(1f).padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (choice.text.isNotBlank() || prefix.isNotEmpty()) {
                    Text(highlightedText(choice.text, if (showFeedback) choice.keywords else emptyList(), prefix),
                        style = MaterialTheme.typography.bodyLarge, color = foreground)
                }
                if (choice.images.isNotEmpty()) {
                    QuestionImageGallery(choice.images, compact = true)
                }
                if (verdict != null) Text(verdict, style = MaterialTheme.typography.labelMedium, color = foreground)
            }
        }
        if (choice.explanation.isNotBlank()) {
            AnimatedVisibility(
                visible = showFeedback,
                enter = expandVertically(tween(240), expandFrom = Alignment.Top) + fadeIn(tween(240)),
                exit = ExitTransition.None
            ) {
                Text(choice.explanation, Modifier.padding(start = 52.dp, end = 12.dp, bottom = 12.dp),
                    style = MaterialTheme.typography.bodyMedium, color = foreground)
            }
        }
    }
}

private fun optionPrefix(type: QuestionType, index: Int): String = when {
    type == QuestionType.TRUE_FALSE -> ""
    index < 26 -> "${('A'.code + index).toChar()}.  "
    else -> "${index + 1}.  "
}

internal fun printable(q: Question, value: List<String>): String = when (q.type) {
    QuestionType.SINGLE, QuestionType.MULTIPLE, QuestionType.TRUE_FALSE -> q.options.mapIndexedNotNull { i, c ->
        if (c.id in value) optionPrefix(q.type, i) + c.text.ifBlank { "[图片]" } else null
    }.joinToString("；")
    QuestionType.FILL -> value.mapIndexed { i, s -> "第 " + (i + 1) + " 空：" + s.ifBlank { "未填" } }.joinToString("\n")
    QuestionType.WRITTEN -> value.firstOrNull().orEmpty()
}

private fun reference(q: Question) = when (q.type) {
    QuestionType.SINGLE, QuestionType.MULTIPLE, QuestionType.TRUE_FALSE -> printable(q, q.correctOptionIds)
    QuestionType.FILL -> q.acceptedAnswers.mapIndexed { i, values -> "第 " + (i + 1) + " 空：" + values.joinToString(" / ") }.joinToString("\n")
    QuestionType.WRITTEN -> q.referenceAnswer
}

@Composable
internal fun AnswerFeedback(q: Question, submitted: Boolean, correct: Boolean?, modifier: Modifier = Modifier,
                            selfGrade: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val status = when {
        !submitted -> "未作答"
        correct == null -> "待自评"
        correct -> "回答正确"
        else -> "回答错误"
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(status, style = MaterialTheme.typography.titleMediumEmphasized, color = when (correct) {
            true -> colors.primary
            false -> colors.error
            null -> colors.secondary
        })
        AnswerReference(q)
        if (submitted && correct == null) GradeButtons(selfGrade)
    }
}

@Composable
internal fun AnswerReference(q: Question) {
    val colors = MaterialTheme.colorScheme
    Text("参考答案", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
    val refText = reference(q)
    if (refText.isNotBlank()) Text(refText)
    if (q.referenceAnswerImages.isNotEmpty()) {
        QuestionImageGallery(q.referenceAnswerImages)
    }
    if (q.explanation.isNotBlank() || q.explanationImages.isNotEmpty()) {
        Text("解析", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        if (q.explanation.isNotBlank()) Text(q.explanation, style = MaterialTheme.typography.bodyMedium)
        if (q.explanationImages.isNotEmpty()) QuestionImageGallery(q.explanationImages)
    }
}

@Composable
private fun GradeButtons(action: (Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { action(false) }) { Text("答错") }
        Button(onClick = { action(true) }) { Text("答对") }
    }
}

@Composable
private fun HistoryPanel(repo: PracticeRepository, q: Question, run: RunAction) {
    val rows = remember(repo, q.id) { repo.history(q.id) }.collectAsLazyPagingItems()
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM) }
    SectionTitle("本题历史", Modifier.padding(horizontal = 20.dp))
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (rows.itemCount == 0) item { StateNote("暂无记录", "提交答案后可以在这里回看。") }
        items(rows.itemCount, key = rows.itemKey { it.id }) { i ->
            rows[i]?.let { a ->
                PaperCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val result = when (a.correct) { true -> "正确"; false -> "错误"; null -> "待自评" }
                        val mode = when (a.mode) {
                            PracticeMode.SEQUENTIAL -> "顺序刷题"
                            PracticeMode.WRONG -> "错题重做"
                            PracticeMode.FAVORITE -> "收藏练习"
                            PracticeMode.EXAM -> "模拟考试"
                        }
                        Text(result + " · " + mode, style = MaterialTheme.typography.labelLarge,
                            color = if (a.correct == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                        Text(if (a.answer.all { it.isBlank() }) "未作答" else printable(q, a.answer))
                        Text(date.format(Date(a.submittedAt)), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (a.correct == null && q.type == QuestionType.WRITTEN) {
                            val ref = reference(q)
                            if (ref.isNotBlank()) Text("参考答案：$ref")
                            if (q.referenceAnswerImages.isNotEmpty()) QuestionImageGallery(q.referenceAnswerImages, compact = true)
                            GradeButtons { correct -> run { repo.selfGradeAttempt(a.id, correct) } }
                        }
                    }
                }
            }
        }
        item { PageStatus(rows) }
    }
}
