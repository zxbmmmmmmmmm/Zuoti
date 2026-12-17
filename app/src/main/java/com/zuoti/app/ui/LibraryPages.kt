package com.zuoti.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AccessibleForward
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.zuoti.app.data.*
import com.zuoti.app.update.AppRelease

@Composable
internal fun HomePage(repo: PracticeRepository, open: (String) -> Unit, search: () -> Unit, settings: () -> Unit,
                     importFile: () -> Unit, lastPractice: LastPractice? = null,
                     resumePractice: (String) -> Unit = {}, update: AppRelease? = null) {
    val courses = remember(repo) { repo.courses() }.collectAsLazyPagingItems()
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        PageHeader("做题") {
            IconButton(onClick = search) { Icon(Icons.Outlined.Search, "搜索") }
            IconButton(onClick = settings) { Icon(Icons.Outlined.Settings, "设置") }
        }
        update?.let { UpdateBanner(it) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (lastPractice != null) {
                item(key = "continue-practice") {
                    ContinuePracticeCard(lastPractice) { resumePractice(lastPractice.session.id) }
                }
            } else {
                item { Text(if (courses.itemCount == 0) "我的题库" else "选择课程开始做题",
                    Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.headlineMedium) }
            }
            if (courses.itemCount == 0) item {
                when (courses.loadState.refresh) {
                    is LoadState.Error -> PageStatus(courses)
                    is LoadState.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> PaperCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("导入第一份题库", style = MaterialTheme.typography.headlineSmall)
                            Spacer(Modifier.height(8.dp))
                            Text("从本地文件、学习通或雨课堂导入课程，开始按章练习。", color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            items(courses.itemCount, key = courses.itemKey { it.id }) { index ->
                courses[index]?.let { course -> CourseCard(course) { open(course.id) } }
            }
            val pageStatus = if (courses.loadState.refresh is LoadState.Error) courses.loadState.refresh else courses.loadState.append
            if (courses.itemCount > 0 && pageStatus !is LoadState.NotLoading) item { PageStatus(courses) }
            item {
                PaperCard(Modifier.fillMaxWidth(), importFile) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        ListLeadingIcon(Icons.Outlined.FileOpen)
                        Text("导入题库", Modifier.weight(1f).padding(horizontal = 12.dp),
                            style = MaterialTheme.typography.titleLarge)
                        Icon(Icons.Outlined.ChevronRight, null, tint = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun ContinuePracticeCard(last: LastPractice, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val detail = when (last.session.mode) {
        PracticeMode.SEQUENTIAL -> last.chapterTitle
        PracticeMode.WRONG -> "错题重做"
        PracticeMode.FAVORITE -> "收藏练习"
        PracticeMode.EXAM -> "模拟考试"
    }
    val subtitle = listOf(last.courseTitle, detail).filter { it.isNotBlank() }.joinToString(" ")
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = colors.secondaryContainer,
            contentColor = colors.onSecondaryContainer
        )
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 20.dp, top = 16.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Icon(Icons.AutoMirrored.Outlined.AccessibleForward, null, Modifier.size(32.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("继续做题", style = MaterialTheme.typography.titleMedium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) {
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun CourseCard(course: CourseRow, open: () -> Unit) {
    CourseCard(course.title, open) {
        Text("${course.done} / ${course.total} 题", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Meter(if (course.total == 0) 0f else course.done.toFloat() / course.total, Modifier.fillMaxWidth())
    }
}

@Composable
internal fun CourseCard(title: String, open: (() -> Unit)?, details: @Composable () -> Unit) {
    PaperCard(Modifier.fillMaxWidth(), open) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                details()
            }
            Spacer(Modifier.width(20.dp))
            Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun CoursePage(repo: PracticeRepository, id: String, back: () -> Unit,
                       start: (PracticeMode, String?) -> Unit, browse: () -> Unit, list: (QuestionFilter) -> Unit,
                       exam: () -> Unit, export: (String, Boolean) -> Unit, update: () -> Unit,
                       clearRecords: () -> Unit, delete: () -> Unit) {
    val course by remember(repo, id) { repo.course(id) }.collectAsState(null)
    val chapters = remember(repo, id) { repo.chapters(id) }.collectAsLazyPagingItems()
    val last by remember(repo, id) { repo.lastSession(id, PracticeMode.SEQUENTIAL) }.collectAsState(null)
    val session = last
    val lastScreen = session?.let { remember(repo, it.id) { repo.screen(it.id) }.collectAsState(null).value }
    var menu by remember { mutableStateOf(false) }
    var confirmClear by rememberSaveable(id) { mutableStateOf(false) }
    var confirmDelete by rememberSaveable(id) { mutableStateOf(false) }
    var exportTitle by rememberSaveable(id) { mutableStateOf<String?>(null) }
    Column {
        PageHeader(course?.title ?: "课程", back) {
            Box {
                IconButton(onClick = { menu = true }, enabled = course != null) { Icon(Icons.Outlined.MoreVert, "更多操作") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("我的收藏") }, leadingIcon = { Icon(Icons.Outlined.BookmarkBorder, null) },
                        onClick = { menu = false; list(QuestionFilter.FAVORITE) })
                    DropdownMenuItem(text = { Text("导出题库") }, leadingIcon = { Icon(Icons.Outlined.FileDownload, null) },
                        onClick = { menu = false; exportTitle = course?.title })
                    DropdownMenuItem(text = { Text("更新题库") }, leadingIcon = { Icon(Icons.Outlined.Sync, null) },
                        onClick = { menu = false; update() })
                    DropdownMenuItem(text = { Text("清空做题记录") }, leadingIcon = { Icon(Icons.Outlined.History, null) },
                        onClick = { menu = false; confirmClear = true })
                    DropdownMenuItem(text = { Text("删除课程") }, leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null) },
                        colors = MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.error,
                            leadingIconColor = MaterialTheme.colorScheme.error),
                        onClick = { menu = false; confirmDelete = true })
                }
            }
        }
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                val hint = lastScreen?.let {
                    val progress = if (it.session.finishedAt != null) "重新练习" else "第 " + (it.session.index + 1) + " 题"
                    it.chapterTitle + " · " + progress
                }
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModeTile("顺序刷题", Icons.Rounded.PlayArrow, Modifier.weight(1.35f), hint ?: "按章节顺序练习", true) {
                        start(PracticeMode.SEQUENTIAL, null)
                    }
                    ModeTile("模拟考试", Icons.Outlined.Assignment, Modifier.weight(1f), action = exam)
                    ModeTile("错题重做", Icons.Outlined.RestartAlt, Modifier.weight(1f)) { start(PracticeMode.WRONG, null) }
                }
            }
            item {
                PaperCard(Modifier.padding(top = 8.dp).fillMaxWidth(), browse) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        ListLeadingIcon(Icons.AutoMirrored.Outlined.LibraryBooks)
                        Text("浏览题库", Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.titleMedium)
                        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item {
                PaperCard(Modifier.fillMaxWidth(), { list(QuestionFilter.WRONG) }) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        ListLeadingIcon(Icons.Outlined.MenuBook)
                        Text("错题本", Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.titleMedium)
                        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item { SectionTitle("章节列表", Modifier.padding(top = 16.dp, bottom = 4.dp)) }
            items(chapters.itemCount, key = chapters.itemKey { it.id }) { i ->
                chapters[i]?.let { chapter ->
                    PaperCard(Modifier.fillMaxWidth(), { start(PracticeMode.SEQUENTIAL, chapter.id) }) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            ListLeadingIcon(Icons.Outlined.Folder)
                            Text(chapter.title, Modifier.weight(1f).padding(horizontal = 12.dp),
                                style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(chapter.done.toString() + " / " + chapter.total, style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            item { PageStatus(chapters) }
        }
    }
    exportTitle?.let { title ->
        var includeRecords by rememberSaveable { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { exportTitle = null },
            title = { Text("导出《$title》") },
            text = {
                Row(Modifier.fillMaxWidth().toggleable(includeRecords, role = Role.Checkbox,
                    onValueChange = { includeRecords = it }).heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = includeRecords, onCheckedChange = null)
                    Text("保留做题记录", Modifier.padding(start = 12.dp))
                }
            },
            confirmButton = { Button(onClick = { exportTitle = null; export(title, includeRecords) }) { Text("导出") } },
            dismissButton = { TextButton(onClick = { exportTitle = null }) { Text("取消") } })
    }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false },
        icon = { Icon(Icons.Outlined.History, null) }, title = { Text("清空《${course?.title.orEmpty()}》的做题记录？") },
        text = { Text("将清空本课程的作答历史、错题本、练习进度、草稿和模拟考试记录，包括正在进行的考试。题库和收藏会保留。此操作无法撤销。") },
        confirmButton = { TextButton(onClick = { confirmClear = false; clearRecords() }) {
            Text("确认清空", color = MaterialTheme.colorScheme.error)
        } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } })
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false },
        icon = { Icon(Icons.Outlined.DeleteOutline, null) }, title = { Text("删除《${course?.title.orEmpty()}》？") },
        text = { Text("本课程的题目、作答记录、收藏和练习进度都将删除，无法撤销。") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; delete() }) {
            Text("确认删除", color = MaterialTheme.colorScheme.error)
        } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } })
}

@Composable
private fun ModeTile(title: String, icon: ImageVector, modifier: Modifier, hint: String? = null,
                     featured: Boolean = false, action: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val darkFeatured = featured && isSystemInDarkTheme()
    Surface(onClick = action, modifier = modifier.fillMaxHeight(), shape = MaterialTheme.shapes.large,
        color = if (darkFeatured) colors.primaryContainer else paperCardColors().containerColor,
        contentColor = when {
            darkFeatured -> colors.onPrimaryContainer
            featured -> colors.primary
            else -> colors.onSurface
        }) {
        Column(Modifier.fillMaxWidth().heightIn(min = 104.dp).padding(horizontal = 4.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icon, null, Modifier.size(24.dp))
            Spacer(Modifier.height(8.dp))
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (hint != null) Text(hint, Modifier.padding(top = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun QuestionListPage(repo: PracticeRepository, courseId: String?, filter: QuestionFilter,
                             back: () -> Unit, openCourse: (String) -> Unit, open: (QuestionRow) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val title = when (filter) {
        QuestionFilter.ALL -> "搜索"
        QuestionFilter.WRONG -> "错题本"
        QuestionFilter.FAVORITE -> "我的收藏"
    }
    Column {
        PageHeader(title, back)
        val focus = LocalFocusManager.current
        OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            placeholder = { Text(if (courseId == null) "搜索课程或题目" else "搜索题目") },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            trailingIcon = if (query.isEmpty()) null else { { IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "清除") } } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
        if (filter == QuestionFilter.WRONG) {
            WrongBookList(repo, courseId, query, open)
            return@Column
        }
        val rows = remember(repo, courseId, filter, query) { repo.questions(courseId, filter, query.trim()) }.collectAsLazyPagingItems()
        val courses = if (courseId == null && query.isNotBlank())
            remember(repo, query) { repo.courses(query.trim()) }.collectAsLazyPagingItems() else null
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (courses != null && courses.itemCount > 0) {
                item { SectionTitle("课程") }
                items(courses.itemCount, key = courses.itemKey { "course-" + it.id }) { i ->
                    courses[i]?.let { CourseCard(it) { openCourse(it.id) } }
                }
                item { SectionTitle("题目", Modifier.padding(top = 10.dp)) }
            }
            items(rows.itemCount, key = rows.itemKey { "question-" + it.id }) { i ->
                rows[i]?.let { q ->
                    PaperCard(Modifier.fillMaxWidth(), { open(q) }) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(q.type.displayName + "  ·  " + q.chapterTitle, style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(q.prompt.ifBlank { "[图片题]" }, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            if (rows.itemCount == 0 && (courses?.itemCount ?: 0) == 0 && rows.loadState.refresh is LoadState.NotLoading) item {
                val detail = when {
                    query.isNotEmpty() -> "换个关键词试试。"
                    filter == QuestionFilter.FAVORITE -> "在答题页点击书签，可以把题目保存在这里。"
                    else -> "请先导入题库。"
                }
                StateNote(if (query.isBlank()) "暂时没有题目" else "没有找到匹配结果", detail)
            }
            item { PageStatus(rows) }
        }
    }
}

@Composable
private fun WrongBookList(repo: PracticeRepository, courseId: String?, query: String, open: (QuestionRow) -> Unit) {
    val rows = remember(repo, courseId, query) { repo.wrongBook(courseId, query) }.collectAsLazyPagingItems()
    LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp)) {
        items(rows.itemCount, key = rows.itemKey { it.question.id }) { index ->
            val row = rows[index] ?: return@items
            val q = row.question
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${q.type.displayName} · ${row.chapterTitle}", style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
                QuestionPrompt(q, showFeedback = true)
                if (q.options.isNotEmpty()) AnswerEditor(q, row.lastAnswer, editable = false, showFeedback = true) {}
                Text("上次答案", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(if (row.lastAnswer.all { it.isBlank() }) "未作答" else printable(q, row.lastAnswer))
                AnswerReference(q)
                OutlinedButton(onClick = { open(QuestionRow(q.id, q.chapterId, row.courseId, row.chapterTitle, q.prompt, q.type)) },
                    modifier = Modifier.align(Alignment.End)) { Text("重做本题") }
            }
        }
        if (rows.itemCount == 0 && rows.loadState.refresh is LoadState.NotLoading) item {
            if (query.isBlank()) StateNote("暂时没有题目", "答错的题目会出现在这里，重做答对后会自动移出。")
            else StateNote("没有找到匹配结果", "换个关键词试试。")
        }
        item { PageStatus(rows) }
    }
}

@Composable
internal fun <T : Any> PageStatus(items: LazyPagingItems<T>) {
    val state = if (items.loadState.refresh is LoadState.Error) items.loadState.refresh else items.loadState.append
    when (state) {
        is LoadState.Loading -> Box(Modifier.fillMaxWidth().padding(10.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
        is LoadState.Error -> TextButton(onClick = items::retry) { Text("加载失败，点击重试") }
        else -> Unit
    }
}
