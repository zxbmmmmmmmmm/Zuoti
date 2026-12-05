package com.zuoti.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.zuoti.app.transfer.XuexitongBank
import com.zuoti.app.transfer.XuexitongClient
import com.zuoti.app.transfer.XuexitongCourse
import com.zuoti.app.transfer.XuexitongException
import com.zuoti.app.transfer.XuexitongProgress
import com.zuoti.app.transfer.BlankSelfTestOffer
import com.zuoti.app.transfer.CreatedSelfTest
import com.zuoti.app.transfer.NoCompletedSelfTest
import com.zuoti.app.transfer.ReviewedSelfTests
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun XuexitongImportPage(back: () -> Unit, active: Boolean,
    client: XuexitongClient = remember { XuexitongClient() },
    preview: suspend (bank: XuexitongBank, returnHomeAfterImport: Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var account by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var courses by remember { mutableStateOf<List<XuexitongCourse>?>(null) }
    var operation by remember { mutableStateOf<XuexitongProgress?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var statusChecks by remember { mutableIntStateOf(0) }
    val submission = remember { MutableStateFlow(SubmissionState.Working) }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var offer by remember { mutableStateOf<BlankSelfTestOffer?>(null) }
    var webPaper by remember { mutableStateOf<CreatedSelfTest?>(null) }
    val prefs = LocalContext.current.getSharedPreferences("xxt-selftest-import", 0)
    fun batchKey(course: XuexitongCourse) = "${course.key}/${course.cpi}"
    var reviewed by remember { mutableStateOf<ReviewedSelfTests?>(null) }
    var exiting by remember { mutableStateOf(false) }

    fun requestExit() {
        if (reviewed != null) exiting = true
        webPaper = null
        job?.cancel()
    }

    BackHandler(active && reviewed != null) { requestExit() }
    LaunchedEffect(active) { if (!active) job?.cancel() }

    fun run(message: String, refresh: Boolean = false, action: suspend () -> Unit) {
        if (!active || operation != null) return
        error = null
        refreshing = refresh
        operation = XuexitongProgress(message)
        job = scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: NoCompletedSelfTest) {
                offer = e.offer
            } catch (e: XuexitongException) {
                error = e.message
                if ((reviewed?.size ?: 0) > 0) exiting = true
            } catch (_: Exception) {
                error = "无法读取学习通课程，请稍后重试。"
                if ((reviewed?.size ?: 0) > 0) exiting = true
            } finally {
                webPaper = null
                operation = null
                refreshing = false
            }
        }
    }

    fun savedPapers(key: String) = prefs.getStringSet("$key/papers", emptySet()).orEmpty()
        .map { it.substringBefore('|') to it.substringAfter('|') }.sortedBy { it.first }

    fun loadedBatchPapers(key: String, collection: ReviewedSelfTests?) =
        savedPapers(key).filter { collection?.hasPaper(it.first) == true }

    suspend fun showBank(bank: XuexitongBank, returnHomeAfterImport: Boolean = true) {
        operation = XuexitongProgress("正在校验导入预览", "已获取 ${bank.file.questions.size} 道题")
        preview(bank, returnHomeAfterImport)
        reviewed = null
    }

    fun readCourse(course: XuexitongCourse) {
        run("正在获取《${course.title}》的自测题…") {
            val key = batchKey(course)
            val collection = ReviewedSelfTests(course)
            if (course.classId != null) reviewed = collection
            showBank(client.download(course, prefs.contains(key), savedPapers(key), collection) { operation = it })
        }
    }

    fun importLoaded() {
        val collection = reviewed ?: return
        val returnHomeAfterImport = !exiting
        exiting = false
        offer = null
        run("正在校验已加载的题目") { showBank(collection.bank(), returnHomeAfterImport) }
    }

    fun createAndImport(plan: BlankSelfTestOffer, maximum: Int?) {
        val collection = reviewed ?: return
        offer = null
        run("正在准备《${plan.course.title}》的自测…") {
            val key = batchKey(plan.course)
            val finished = loadedBatchPapers(key, collection).associateTo(linkedMapOf()) { it }
            var pendingTitle = prefs.getString(key, null)?.takeIf { it.isNotBlank() && it !in finished.values }
            prefs.edit().putInt("$key/maximum", maximum ?: 0).apply()
            var withoutNew = 0
            fun coverage() = "已识别 ${collection.coverage}/${plan.counts.total} 道，可导入 ${collection.size} 道" +
                if (withoutNew > 0) "，最近 ${withoutNew} 份未发现新题" else ""
            while (if (maximum == null) collection.coverage < plan.counts.total else finished.size < maximum) {
                val part = finished.size + 1
                val label = if (maximum == null) "第 ${part} 份自测" else "第 ${part}/${maximum} 份自测"
                operation = XuexitongProgress("正在准备$label", coverage())
                val before = collection.coverage
                val name = pendingTitle ?: "题库导入自测-${UUID.randomUUID()}"
                prefs.edit().putString(key, name).apply()
                val paper = client.prepareBlankSelfTest(plan, name)
                val completed = if (paper != null) {
                    statusChecks = 0
                    submission.value = SubmissionState.Working
                    webPaper = paper
                    operation = XuexitongProgress(label, coverage())
                    awaitSubmittedPaper(submission, paper, { statusChecks = it }) {
                        client.completedPaper(plan, name, paper.relationId)
                    }
                } else client.completedPaper(plan, name)
                    ?: throw XuexitongException("尚未找到本次自测的交卷记录，请稍后继续。")
                webPaper = null
                finished[completed.first] = completed.second
                prefs.edit().putStringSet("$key/papers", finished.map { "${it.key}|${it.value}" }.toSet())
                    .putString(key, "").apply()
                pendingTitle = null
                val available = client.readReviewedPaper(plan.course, plan.openc, completed.first, label, collection) {
                    operation = it.copy(detail = listOf(it.detail, coverage()).filter(String::isNotBlank).joinToString("\n"))
                }
                if (!available) throw XuexitongException("这份自测答卷已不可用，请重新选择课程继续抽题。")
                withoutNew = if (collection.coverage == before) withoutNew + 1 else 0
            }
            showBank(collection.bank("本次计划已完成 ${finished.size} 份自测，已识别 ${collection.coverage}/${plan.counts.total} 道。"))
            prefs.edit().remove(key).remove("$key/papers").remove("$key/maximum").apply()
        }
    }

    val busy = operation != null
    val canSignIn = !busy && account.isNotBlank() && password.isNotEmpty()
    fun signIn() {
        if (!canSignIn) return
        val username = account.trim()
        val secret = password
        password = ""
        focus.clearFocus()
        run("正在登录并加载课程…") { courses = client.signIn(username, secret) }
    }

    Column(Modifier.fillMaxSize()) {
        PageHeader("从学习通导入", back = { if (reviewed != null) requestExit() else back() })
        val available = courses
        if (available == null) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Text("登录学习通", style = MaterialTheme.typography.headlineSmall)
                    Text("使用学习通手机号和密码登录，查看可导入的自测课程。",
                        Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                item {
                    OutlinedTextField(account, { account = it }, Modifier.fillMaxWidth(),
                        enabled = !busy, label = { Text("手机号") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next))
                }
                item {
                    OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(),
                        enabled = !busy, label = { Text("密码") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { signIn() }))
                }
                item { Button(onClick = ::signIn, enabled = canSignIn) { Text("登录并获取课程") } }
            }
        } else {
            XuexitongCourseList(available, refreshing, busy, onRefresh = {
                run("正在刷新课程…", refresh = true) { courses = client.courses() }
            }, onCourse = ::readCourse)
        }
    }
    if (!active) return
    val paper = webPaper
    if (exiting) {
        val count = reviewed?.size ?: 0
        SelfTestExitDialog(count, operation == null, error, ::importLoaded) {
            exiting = false
            reviewed = null
            offer = null
            error = null
        }
    } else if (paper != null) {
        key(paper.examId) { BlankSelfTestDialog(paper, listOfNotNull(operation?.stage, operation?.detail).joinToString("\n"),
            statusChecks, onState = { submission.value = it }, cancel = ::requestExit) }
    } else if (operation != null && !refreshing) {
        val progress = requireNotNull(operation)
        AlertDialog(onDismissRequest = ::requestExit, title = { Text(progress.stage) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (progress.detail.isNotEmpty()) Text(progress.detail)
                    val fraction = progress.fraction
                    if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = ::requestExit) {
                Text(if (reviewed != null) "停止获取" else "取消")
            } })
    } else if (offer != null) {
        val plan = requireNotNull(offer)
        val key = batchKey(plan.course)
        SelfTestPlanDialog(plan, reviewed?.size ?: 0, prefs.contains(key), loadedBatchPapers(key, reviewed).size,
            prefs.getInt("$key/maximum", -1), onStart = { createAndImport(plan, it) },
            onLoaded = ::importLoaded, onDismiss = {
                if ((reviewed?.size ?: 0) > 0 || prefs.contains(key)) requestExit()
                else { offer = null; reviewed = null }
            })
    } else error?.let { message ->
        AlertDialog(onDismissRequest = { error = null; reviewed = null }, title = { Text("学习通提示") },
            text = { Text(message) }, confirmButton = { TextButton(onClick = { error = null; reviewed = null }) { Text("知道了") } })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ColumnScope.XuexitongCourseList(courses: List<XuexitongCourse>, refreshing: Boolean, busy: Boolean,
    onRefresh: () -> Unit, onCourse: (XuexitongCourse) -> Unit) {
    val focus = LocalFocusManager.current
    val listState = rememberLazyListState()
    var query by rememberSaveable { mutableStateOf("") }
    val keyword = query.trim()
    val matches = remember(courses, keyword) {
        if (keyword.isEmpty()) courses else courses.filter {
            it.title.contains(keyword, ignoreCase = true) || it.school.contains(keyword, ignoreCase = true)
        }
    }
    fun search(text: String) {
        query = text
        listState.requestScrollToItem(0)
    }
    OutlinedTextField(query, ::search, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        singleLine = true, placeholder = { Text("搜索课程、班级或学校") },
        leadingIcon = { Icon(Icons.Outlined.Search, null) },
        trailingIcon = if (query.isEmpty()) null else { {
            IconButton(onClick = { search("") }) { Icon(Icons.Outlined.Close, "清除搜索") }
        } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = { if (!busy) onRefresh() }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = listState,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (matches.isEmpty()) item {
                Text(if (courses.isEmpty()) "当前账号没有可导入的自测课程。" else "没有找到匹配的课程。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(matches, key = { it.key }) { course ->
                val open = {
                    focus.clearFocus()
                    onCourse(course)
                }
                CourseCard(course.title, if (busy) null else open) {
                    if (course.school.isNotBlank()) Text(course.school, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
internal fun SelfTestExitDialog(count: Int, stopped: Boolean, error: String?, onLoaded: () -> Unit, onExit: () -> Unit) {
    AlertDialog(onDismissRequest = {}, title = { Text("结束本次获取？") },
        text = { Text(listOfNotNull(error, "已加载 ${count} 道可导入的题目。已提交的答卷保存在学习通。").joinToString("\n")) },
        confirmButton = { TextButton(onClick = onLoaded, enabled = stopped && count > 0) { Text("导入已加载的题目") } },
        dismissButton = { TextButton(onClick = onExit, enabled = stopped) { Text("直接退出") } })
}

@Composable
internal fun SelfTestPlanDialog(plan: BlankSelfTestOffer, loaded: Int, resume: Boolean, finished: Int,
    savedMaximum: Int, onStart: (Int?) -> Unit, onLoaded: () -> Unit, onDismiss: () -> Unit) {
    val multiple = plan.counts.total > plan.limit
    var untilComplete by remember(plan) { mutableStateOf(multiple && savedMaximum == 0) }
    var number by remember(plan) { mutableStateOf((savedMaximum.takeIf { it > 0 }?.toLong() ?: plan.minimumPapers).toString()) }
    val maximum = if (multiple) number.toIntOrNull()?.takeIf { it > 0 } else 1
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (resume) "继续自测导入？" else "创建并提交空白自测？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("《${plan.course.title}》共 ${plan.counts.total} 道题，由于每份自测最多 ${plan.limit} 道题目，需要多次创建自测才能导入所有题目。")
                if (loaded > 0) Text("已有答卷已加载 ${loaded} 道不同的题目。")
                if (resume) Text("本次计划此前已提交 ${finished} 份，计入指定次数。")
                if (multiple) {
                    for ((value, label) in listOf(false to "指定自测次数", true to "重复抽取，直到抽齐")) {
                        Row(Modifier.fillMaxWidth().clickable { untilComplete = value }.padding(vertical = 4.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            RadioButton(selected = untilComplete == value, onClick = null)
                            Text(label, Modifier.padding(start = 12.dp))
                        }
                    }
                    if (untilComplete) Text("此模式不限次数，会持续创建并交卷并合并重复题目。可随时停止并导入已加载的题目。")
                    else OutlinedTextField(number, { number = it }, singleLine = true,
                        label = { Text("创建次数") }, isError = maximum == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                Text("注意：空白交卷会在学习通留下记录")
                if (loaded > 0) TextButton(onClick = onLoaded) { Text("仅导入已加载的 ${loaded} 道题") }
            }
        }, confirmButton = { TextButton(onClick = { onStart(if (untilComplete) null else maximum) },
            enabled = untilComplete || maximum != null) { Text(if (resume) "继续导入" else "创建并提交") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}

internal suspend fun awaitSubmittedPaper(state: StateFlow<SubmissionState>, paper: CreatedSelfTest,
    onCheck: (Int) -> Unit, lookup: suspend () -> Pair<String, String>?): Pair<String, String> {
    var checks = 0
    while (true) {
        val phase = state.first { it != SubmissionState.Working && it != SubmissionState.Verifying }
        if (phase == SubmissionState.Receipt) return paper.relationId to paper.title
        val completed = try {
            lookup()
        } catch (e: XuexitongException) {
            if (state.value == SubmissionState.Receipt) return paper.relationId to paper.title
            throw e
        }
        if (completed != null) return completed
        if (state.value == SubmissionState.Receipt) return paper.relationId to paper.title
        if (phase == SubmissionState.MissingConfirmation) {
            throw XuexitongException("学习通的整卷预览已加载，但点击交卷后仍未显示确认框。请重新选择该课程继续这份答卷。")
        }
        if (phase == SubmissionState.Stalled) {
            throw XuexitongException("自测页面未能完成交卷。请重新选择该课程继续本次自测。")
        }
        onCheck(++checks)
        withTimeoutOrNull(3500) { state.first { it != SubmissionState.Sent } }
        if (checks >= 12 && state.value == SubmissionState.Sent) {
            throw XuexitongException("学习通尚未确认这份答卷已完成。进度已保留，请重新选择该课程继续。")
        }
    }
}
