package com.zuoti.app.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zuoti.app.Analytics
import com.zuoti.app.BuildConfig
import com.zuoti.app.data.PracticeMode
import com.zuoti.app.data.PracticeRepository
import com.zuoti.app.data.QuestionFilter
import com.zuoti.app.transfer.FileKind
import com.zuoti.app.transfer.ImportPreview
import com.zuoti.app.transfer.JsonTransfer
import com.zuoti.app.update.REPOSITORY_URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal typealias RunAction = (suspend () -> Unit) -> Unit

private data class PendingImport(
    val details: ImportPreview,
    val source: String,
    val courseId: String? = null,
    val title: String? = null,
    val note: String? = null,
    val returnHomeAfterImport: Boolean = true,
    val apply: suspend () -> Unit
)

/** Finishes accepted edits in input order even while the Activity is being recreated. */
internal class PracticeActions : ViewModel() {
    private val work = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    val failures = Channel<String>(Channel.BUFFERED)

    init {
        viewModelScope.launch {
            for (action in work) {
                try { action() }
                catch (cancel: CancellationException) { throw cancel }
                catch (e: Exception) { failures.send(e.localizedMessage ?: "操作失败，请重试") }
            }
        }
    }

    fun enqueue(action: suspend () -> Unit) { work.trySend(action) }
}

@Composable
fun ZuotiApp(repo: PracticeRepository, transfer: JsonTransfer) {
    val context = LocalContext.current
    val browsingPrefs = remember(context) { context.getSharedPreferences("practice-browsing", 0) }
    var swipeSubmit by remember(browsingPrefs) { mutableStateOf(browsingPrefs.getBoolean("swipeSubmit", true)) }
    val scope = rememberCoroutineScope()
    val actions: PracticeActions = viewModel()
    val updates: AppUpdates = viewModel()
    var showUpdateCheck by rememberSaveable { mutableStateOf(false) }
    val run: RunAction = actions::enqueue
    var stack by rememberSaveable { mutableStateOf<List<String>>(listOf("home")) }
    val route = stack.last()
    val snacks = remember(route) { SnackbarHostState() }
    val noticeScope = key(route) { rememberCoroutineScope() }
    LaunchedEffect(actions, snacks) { for (message in actions.failures) snacks.showSnackbar(message) }
    fun pageRoute(page: String, vararg args: String) =
        (listOf(page) + args.map { Uri.encode(it) }).joinToString("/")
    fun push(page: String, vararg args: String) {
        val next = pageRoute(page, *args)
        if (stack.last() != next) stack = stack + next
    }
    fun pop() { if (stack.size > 1) stack = stack.dropLast(1) }
    var pending by remember { mutableStateOf<PendingImport?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var importSources by rememberSaveable { mutableStateOf(false) }
    var importNotice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(snacks, importNotice) {
        importNotice?.let {
            snacks.showSnackbar(it)
            importNotice = null
        }
    }
    fun fileJob(operation: String, vararg params: Pair<String, String>, job: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                job()
                Analytics.event(operation, *params, "outcome" to "success")
            }
            catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) {
                Analytics.event(operation, *params, "outcome" to "failure")
                error = e.localizedMessage ?: "文件无法读取或写入，请重新选择。"
            }
            finally { busy = false }
        }
    }
    suspend fun preview(source: String, courseId: String? = null, read: () -> String) {
        val text = withContext(Dispatchers.IO) { read() }
        val details = transfer.preview(text, courseId)
        pending = PendingImport(details, source, courseId) { transfer.importFile(text, courseId) }
    }
    var importCourseId by rememberSaveable { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val courseId = importCourseId
        importCourseId = null
        if (uri != null) fileJob("import_preview", "import_source" to "local") {
            preview("local", courseId) { context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: error("无法打开此文件") }
        }
    }
    var exportCourseId by rememberSaveable { mutableStateOf<String?>(null) }
    var exportCourseRecords by rememberSaveable { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val courseId = exportCourseId
        val includeRecords = exportCourseRecords
        exportCourseId = null
        exportCourseRecords = false
        val kind = if (courseId == null) "backup" else if (includeRecords) "course_records" else "course"
        if (uri != null) fileJob("file_export", "file_kind" to kind) {
            withContext(Dispatchers.IO) {
                val json = if (courseId != null) transfer.exportCourse(courseId, includeRecords) else transfer.export(FileKind.BACKUP)
                val output = context.contentResolver.openOutputStream(uri, "wt") ?: error("无法创建文件")
                output.bufferedWriter(Charsets.UTF_8).use { it.write(json) }
            }
            noticeScope.launch { snacks.showSnackbar("JSON 已导出") }
        }
    }
    fun pickFile(courseId: String? = null) {
        importCourseId = courseId
        pick.launch(arrayOf("application/json", "text/*", "application/octet-stream"))
    }
    val chooseImportSource = { importSources = true }
    val lastPractice by remember(repo) { repo.unfinishedPractice() }.collectAsState(null)
    val start: (String, String?, PracticeMode, String?) -> Unit = { course, chapter, mode, question ->
        run {
            val id = repo.startPractice(course, chapter, mode, question)
            if (id != null) {
                Analytics.event("practice_open", "practice_mode" to mode.name.lowercase())
                push("practice", id)
            }
            else noticeScope.launch { snacks.showSnackbar("当前没有可练习的题目") }
        }
    }
    val resume: (String) -> Unit = { sessionId ->
        run {
            if (stack.last() == "home") {
                val session = repo.resumeSession(sessionId)
                if (stack.last() == "home") {
                    if (session != null) {
                        Analytics.event("practice_resume", "practice_mode" to session.mode.name.lowercase())
                        stack = listOf("home", pageRoute("course", session.courseId), pageRoute("practice", session.id))
                    } else {
                        noticeScope.launch { snacks.showSnackbar("上次做题已结束") }
                    }
                }
            }
        }
    }
    StudyTheme {
        Scaffold(containerColor = MaterialTheme.colorScheme.surface,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snacks) }) { insets ->
            Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding()) {
                PageTransitions(stack, ::pop) { page, active ->
                    val parts = remember(page) { page.split('/').map(Uri::decode) }
                    if (active && parts.first() != "practice" && parts.first() != "exam-paper") {
                        LaunchedEffect(page) {
                            val name = when (parts.first()) {
                                "files" -> "settings"
                                "list" -> when (parts.getOrNull(2)) {
                                    QuestionFilter.WRONG.name -> "wrong_questions"
                                    QuestionFilter.FAVORITE.name -> "favorite_questions"
                                    else -> "question_list"
                                }
                                "exam" -> "exam_setup"
                                else -> parts.first().replace('-', '_')
                            }
                            Analytics.screen(name)
                        }
                    }
                    when (parts.first()) {
                        "home" -> HomePage(repo, { push("course", it) }, { push("search") }, { push("settings") },
                            chooseImportSource, lastPractice, resume, updates.available)
                        "files", "settings" -> SettingsPage(::pop, swipeSubmit, onSwipeSubmitChange = { enabled ->
                            swipeSubmit = enabled
                            Analytics.event("swipe_submit_change", "enabled" to enabled.toString())
                            browsingPrefs.edit().putBoolean("swipeSubmit", enabled).apply()
                        }, checkUpdate = {
                            updates.check()
                            showUpdateCheck = true
                        }) {
                            exportCourseId = null
                            save.launch("做题-完整备份.json")
                        }
                        "ai-import" -> AiImportPage(
                            back = ::pop,
                            importLocalJson = { pickFile() },
                            showNotice = { message -> noticeScope.launch { snacks.showSnackbar(message) } },
                            showError = { message -> error = message }
                        )
                        "xuexitong" -> XuexitongImportPage(::pop, active) { bank, returnHomeAfterImport ->
                            val details = transfer.previewOnlineBank(bank.file)
                            val note = buildList {
                                bank.batchNotice?.let { add(it) }
                                if (bank.skippedChapters > 0) add("${bank.skippedChapters} 个章节没有可导入的自测题")
                                if (bank.skippedQuestions > 0) add("${bank.skippedQuestions} 道题的题目或答案无法完整识别")
                            }.joinToString("，").takeIf { it.isNotEmpty() }
                            if (stack.last() == page) {
                                val title = bank.file.courses.single().title
                                pending = PendingImport(details, "xuexitong", title = "导入《$title》", note = note,
                                    returnHomeAfterImport = returnHomeAfterImport) {
                                    transfer.importOnlineBank(bank.file)
                                }
                            }
                        }
                        "yuketang" -> YuketangImportPage(::pop, active) { bank ->
                            val details = transfer.previewOnlineBank(bank.file)
                            val summary = listOfNotNull(bank.notice, details.summary).joinToString("\n")
                            val note = buildList {
                                if (bank.skippedHomeworks > 0) add("${bank.skippedHomeworks} 份作业没有可导入的题目")
                                if (bank.skippedQuestions > 0) add("${bank.skippedQuestions} 道题未公开参考答案或暂不支持")
                            }.joinToString("，").takeIf { it.isNotEmpty() }
                            if (stack.last() == page) {
                                val title = bank.file.courses.single().title
                                pending = PendingImport(details.copy(summary = summary), "yuketang", title = "导入《$title》", note = note,
                                    returnHomeAfterImport = true) {
                                    transfer.importOnlineBank(bank.file)
                                }
                            }
                        }
                        "course" -> CoursePage(repo, parts[1], ::pop, { mode, chapter -> start(parts[1], chapter, mode, null) },
                            { push("browse", parts[1]) },
                            { filter -> push("list", parts[1], filter.name) }, { push("exam", parts[1]) },
                            export = { title, includeRecords ->
                                exportCourseId = parts[1]
                                exportCourseRecords = includeRecords
                                val suffix = if (includeRecords) "题库与做题记录" else "题库"
                                save.launch("${title.replace('/', '_').replace('\\', '_')}-$suffix.json")
                            },
                            update = { pickFile(parts[1]) },
                            clearRecords = {
                                run {
                                    repo.clearCourseRecords(parts[1])
                                    noticeScope.launch { snacks.showSnackbar("已清空本课程的做题记录") }
                                }
                            },
                            delete = {
                                fileJob("course_delete") {
                                    repo.deleteCourse(parts[1])
                                    BrowseProgressStore.open(context).clearCourse(parts[1])
                                    if (stack.last() == page) pop()
                                }
                            })
                        "browse" -> QuestionBankBrowsePage(repo, parts[1], run, ::pop)
                        "search", "list" -> {
                            val course = parts.getOrNull(1)
                            val filter = parts.getOrNull(2)?.let(QuestionFilter::valueOf) ?: QuestionFilter.ALL
                            QuestionListPage(repo, course, filter, ::pop, { push("course", it) }) { row ->
                                val mode = when (filter) {
                                    QuestionFilter.WRONG -> PracticeMode.WRONG
                                    QuestionFilter.FAVORITE -> PracticeMode.FAVORITE
                                    else -> PracticeMode.SEQUENTIAL
                                }
                                start(row.courseId, if (filter == QuestionFilter.ALL) row.chapterId else null, mode, row.id)
                            }
                        }
                        "practice", "exam-paper" -> PracticePage(repo, parts[1], run, ::pop, active, swipeSubmit,
                            initialReview = parts.first() == "exam-paper",
                            initialMemorizeLayout = parts.getOrNull(2)?.let(MemorizeLayout::valueOf), cancelExam = {
                            run {
                                if (repo.cancelExam(parts[1]) && stack.last() == page) pop()
                            }
                        }, restart = {
                            run {
                                if (stack.last() == page) {
                                    val next = repo.restartSession(parts[1])
                                    if (next != null && stack.last() == page) {
                                        stack = stack.dropLast(1) + pageRoute("practice", next)
                                    }
                                }
                            }
                        }) { session, chapter, memorizeLayout ->
                            run {
                                if (stack.last() == page) {
                                    val next = repo.startPractice(session.courseId, chapter, session.mode,
                                        fromStart = memorizeLayout != null)
                                    if (stack.last() == page) {
                                        if (next != null) {
                                            val target = if (memorizeLayout == null) pageRoute("practice", next)
                                                else pageRoute("practice", next, memorizeLayout.name)
                                            stack = stack.dropLast(1) + target
                                        } else noticeScope.launch { snacks.showSnackbar("当前没有可练习的题目") }
                                    }
                                }
                            }
                        }
                        "exam" -> ExamSetup(repo, parts[1], run, ::pop,
                            history = { push("exam-history", parts[1]) }, open = { push("practice", it) })
                        "exam-history" -> ExamHistoryPage(repo, parts[1], ::pop,
                            openPaper = { push("exam-paper", it) }, openResult = { push("practice", it) })
                    }
                }
            }
        }
        if (showUpdateCheck) {
            UpdateDialog(updates.result, onDismiss = { showUpdateCheck = false }, onRetry = updates::check)
        }
        if (importSources) {
            ImportSourceSheet(onDismiss = { importSources = false }, ai = {
                importSources = false
                push("ai-import")
            }, local = {
                importSources = false
                pickFile()
            }, online = {
                importSources = false
                push("xuexitong")
            }, yuketang = {
                importSources = false
                push("yuketang")
            }, sample = {
                importSources = false
                fileJob("import_preview", "import_source" to "sample") {
                    preview("sample") { context.assets.open("sample.json").bufferedReader(Charsets.UTF_8).use { it.readText() } }
                }
            })
        }
        pending?.let { (details, source, courseId, title, note, returnHomeAfterImport, apply) ->
            val backup = details.kind == FileKind.BACKUP
            AlertDialog(onDismissRequest = { pending = null }, icon = { Icon(Icons.Outlined.FileOpen, null) },
                title = { Text(title ?: if (courseId != null) "更新题库？" else if (backup) "恢复完整备份？" else "导入预览") },
                text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(details.summary)
                    note?.let { Text("本次跳过以下内容：$it。") }
                    if (backup) Text("恢复将替换此设备上的题库、记录和练习进度。", color = MaterialTheme.colorScheme.error)
                } },
                confirmButton = { Button(onClick = {
                    pending = null
                    fileJob("file_import", "import_source" to source, "file_kind" to details.kind.name.lowercase(),
                        "course_update" to (courseId != null).toString()) {
                        apply()
                        if (returnHomeAfterImport && courseId == null && (backup || details.kind == FileKind.QUESTION_BANK)) stack = listOf("home")
                        importNotice = if (courseId != null) "题库已更新" else if (backup) "备份已恢复" else "导入成功"
                    }
                }) { Text(if (courseId != null) "确认更新" else if (backup) "确认替换并恢复" else "确认导入") } },
                dismissButton = { TextButton(onClick = { pending = null }) { Text("取消") } })
        }
        if (busy) AlertDialog(onDismissRequest = {}, title = { Text("正在处理") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {})
        error?.let { message ->
            AlertDialog(onDismissRequest = { error = null }, title = { Text("操作失败") },
                text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
                confirmButton = { TextButton(onClick = { error = null }) { Text("知道了") } })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ImportSourceSheet(onDismiss: () -> Unit, ai: () -> Unit, local: () -> Unit, online: () -> Unit,
                              yuketang: () -> Unit, sample: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("选择导入方式", style = MaterialTheme.typography.titleLarge)
            FileAction("通过AI创建题库", "借助 AI 将 Word、PDF 等资料转为题库 JSON", Icons.Outlined.AutoAwesome, ai)
            FileAction("本地", "题库、做题记录或完整备份 JSON", Icons.Outlined.FileOpen, local)
            FileAction("学习通", "登录后选择自测课程", Icons.Outlined.School, online)
            FileAction("雨课堂", "选择服务器并导入已完成作业", Icons.Outlined.CloudDownload, yuketang)
            FileAction("示例题库", null, Icons.Outlined.AutoStories, sample)
        }
    }
}

@Composable
private fun SettingsPage(back: () -> Unit, swipeSubmit: Boolean, onSwipeSubmitChange: (Boolean) -> Unit,
                         checkUpdate: () -> Unit, exportAll: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    Column {
        PageHeader("设置", back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PaperCard(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().toggleable(swipeSubmit, role = Role.Switch,
                    onValueChange = onSwipeSubmitChange).padding(15.dp), verticalAlignment = Alignment.CenterVertically) {
                    ListLeadingIcon(Icons.Outlined.SwipeLeft)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text("滑动提交答案", style = MaterialTheme.typography.titleMedium)
                        Text("逐题浏览且即时展示答案时，左滑后松手提交本题。", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = swipeSubmit, onCheckedChange = null)
                }
            }
            FileAction("导出所有数据", "所有题库、作答、收藏和练习进度", Icons.Outlined.FileDownload, exportAll)
            FileAction("检查更新", "版本 ${BuildConfig.VERSION_NAME}", Icons.Outlined.SystemUpdate, checkUpdate)
            FileAction("项目主页", "点击跳转 Github 项目主页", Icons.Outlined.Link, action = {
                try {
                    uriHandler.openUri(REPOSITORY_URL)
                } catch (_: IllegalArgumentException) {
                    Toast.makeText(context, "无法打开 GitHub 项目主页，请检查是否安装了浏览器。", Toast.LENGTH_SHORT).show()
                }
            }, trailingIcon = Icons.AutoMirrored.Outlined.OpenInNew)
        }
    }
}

@Composable
private fun FileAction(title: String, text: String?, icon: ImageVector, action: () -> Unit,
                       trailingIcon: ImageVector = Icons.Outlined.ChevronRight) {
    PaperCard(Modifier.fillMaxWidth(), action) {
        Row(Modifier.fillMaxWidth().padding(15.dp), verticalAlignment = Alignment.CenterVertically) {
            ListLeadingIcon(icon)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                text?.let{
                    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Icon(trailingIcon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
