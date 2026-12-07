package com.zuoti.app.ui

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.zuoti.app.transfer.YuketangBank
import com.zuoti.app.transfer.YuketangClient
import com.zuoti.app.transfer.YuketangCourse
import com.zuoti.app.transfer.YuketangException
import com.zuoti.app.transfer.YuketangHomework
import com.zuoti.app.transfer.YuketangHomeworkCatalog
import com.zuoti.app.transfer.YuketangProgress
import com.zuoti.app.transfer.YuketangQrLogin
import com.zuoti.app.transfer.YuketangServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun YuketangImportPage(
    back: () -> Unit,
    active: Boolean,
    preview: suspend (bank: YuketangBank) -> Unit
) {
    val context = LocalContext.current
    val client = remember(context) { YuketangClient(context.applicationContext) }
    val prefs = remember(context) { context.getSharedPreferences("ykt-import", 0) }
    val scope = rememberCoroutineScope()

    var selectedServer by remember {
        val saved = prefs.getString("server", YuketangServer.CHANGJIANG.id)
        val initial = YuketangServer.entries.firstOrNull { it.id == saved } ?: YuketangServer.CHANGJIANG
        client.setServer(initial)
        mutableStateOf(initial)
    }
    var courses by remember { mutableStateOf<List<YuketangCourse>?>(null) }
    var catalog by remember { mutableStateOf<YuketangHomeworkCatalog?>(null) }
    var operation by remember { mutableStateOf<YuketangProgress?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var showWebLogin by remember { mutableStateOf(false) }
    var qrLogin by remember { mutableStateOf<YuketangQrLogin?>(null) }
    var qrStatus by remember { mutableStateOf("") }

    fun selectServer(server: YuketangServer) {
        selectedServer = server
        client.setServer(server)
        prefs.edit().putString("server", server.id).apply()
    }

    fun cancelWork() {
        job?.cancel()
        job = null
        operation = null
        refreshing = false
    }

    BackHandler(active && (showWebLogin || qrLogin != null || catalog != null)) {
        when {
            showWebLogin -> showWebLogin = false
            qrLogin != null -> {
                qrLogin = null
                cancelWork()
            }
            catalog != null -> catalog = null
        }
    }

    LaunchedEffect(active) {
        if (!active) {
            job?.cancel()
            showWebLogin = false
            qrLogin = null
        }
    }

    fun run(stage: String, refresh: Boolean = false, action: suspend () -> Unit) {
        if (!active || operation != null) return
        error = null
        refreshing = refresh
        operation = YuketangProgress(stage)
        job = scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: YuketangException) {
                error = e.message
            } catch (_: Exception) {
                error = "无法读取雨课堂数据，请稍后重试。"
            } finally {
                operation = null
                refreshing = false
            }
        }
    }

    fun completeWebLogin(cookieHeader: String) {
        showWebLogin = false
        client.applyCookieHeader(selectedServer, cookieHeader)
        run("正在加载${selectedServer.displayName}课程…") {
            courses = client.courses()
        }
    }

    fun startQrLogin() {
        if (!active || operation != null) return
        error = null
        qrStatus = "正在生成登录二维码…"
        job?.cancel()
        job = scope.launch {
            try {
                while (isActive) {
                    val qr = client.requestQrLogin(selectedServer)
                    qrLogin = qr
                    qrStatus = "请使用微信扫描二维码登录${selectedServer.displayName}"
                    val ok = client.pollQrLogin(qr.token)
                    if (ok) {
                        qrLogin = null
                        operation = YuketangProgress("登录成功，正在加载课程…")
                        courses = client.courses()
                        operation = null
                        return@launch
                    }
                    qrStatus = "二维码已过期，正在刷新…"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: YuketangException) {
                qrLogin = null
                error = e.message
            } catch (_: Exception) {
                qrLogin = null
                error = "二维码登录失败，请改用网页登录。"
            } finally {
                operation = null
            }
        }
    }

    fun openCourse(course: YuketangCourse) {
        run("正在读取《${course.title}》的作业列表…") {
            val loaded = client.homeworkCatalog(course)
            if (loaded.completedHomeworks.isEmpty()) {
                val msg = if (loaded.homeworks.isEmpty()) {
                    "《${course.title}》暂无可识别的雨课堂作业。"
                } else {
                    "《${course.title}》共有 ${loaded.homeworks.size} 份作业，但均尚未完成（仅支持导入已完成的作业）。"
                }
                throw YuketangException(msg)
            }
            catalog = loaded
        }
    }

    fun importSelected(currentCatalog: YuketangHomeworkCatalog, selectedLeafIds: Set<String>) {
        run("正在准备导入《${currentCatalog.course.title}》的作业…") {
            val bank = client.downloadHomeworks(currentCatalog, selectedLeafIds) { operation = it }
            operation = YuketangProgress("正在校验导入预览", "已获取 ${bank.file.questions.size} 道题")
            preview(bank)
        }
    }

    val busy = operation != null
    Column(Modifier.fillMaxSize()) {
        val currentCatalog = catalog
        val availableCourses = courses
        when {
            showWebLogin -> {
                YuketangWebLoginScreen(
                    server = selectedServer,
                    onBack = { showWebLogin = false },
                    onLoggedIn = ::completeWebLogin
                )
            }
            currentCatalog != null -> {
                YuketangHomeworkScopeStep(
                    catalog = currentCatalog,
                    busy = busy,
                    onBack = { catalog = null },
                    onImport = { selectedIds -> importSelected(currentCatalog, selectedIds) }
                )
            }
            availableCourses != null -> {
                PageHeader("从${selectedServer.displayName}导入", back = back) {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            client.clearSession()
                            courses = null
                            catalog = null
                        }
                    ) { Text("切换账号") }
                }
                YuketangCourseList(
                    courses = availableCourses,
                    refreshing = refreshing,
                    busy = busy,
                    onRefresh = {
                        run("正在刷新课程…", refresh = true) { courses = client.courses() }
                    },
                    onCourse = ::openCourse
                )
            }
            else -> {
                PageHeader("从雨课堂导入", back = back)
                YuketangLoginStep(
                    selectedServer = selectedServer,
                    busy = busy,
                    onSelectServer = ::selectServer,
                    onWebLogin = {
                        error = null
                        showWebLogin = true
                    },
                    onQrLogin = ::startQrLogin
                )
            }
        }
    }

    if (!active) return

    qrLogin?.let { qr ->
        YuketangQrLoginDialog(
            qr = qr,
            status = qrStatus,
            onRefresh = {
                qrLogin = null
                cancelWork()
                startQrLogin()
            },
            onDismiss = {
                qrLogin = null
                cancelWork()
            }
        )
    } ?: operation?.takeIf { !refreshing }?.let { progress ->
        AlertDialog(
            onDismissRequest = ::cancelWork,
            title = { Text(progress.stage) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (progress.detail.isNotEmpty()) Text(progress.detail)
                    val fraction = progress.fraction
                    if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = ::cancelWork) { Text("取消") } }
        )
    } ?: error?.let { message ->
        AlertDialog(
            onDismissRequest = { error = null },
            title = { Text("雨课堂提示") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { error = null }) { Text("知道了") } }
        )
    }
}

@Composable
private fun YuketangLoginStep(
    selectedServer: YuketangServer,
    busy: Boolean,
    onSelectServer: (YuketangServer) -> Unit,
    onWebLogin: () -> Unit,
    onQrLogin: () -> Unit
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Text("选择雨课堂服务器并登录", style = MaterialTheme.typography.headlineSmall)
            Text(
                "登录后可选择课程并勾选已完成的作业范围进行导入，题目中的图片会自动离线保存到本地题库。",
                Modifier.padding(top = 6.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        item {
            PaperCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("雨课堂服务器", style = MaterialTheme.typography.titleMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        for (srv in YuketangServer.entries) {
                            FilterChip(
                                selected = srv == selectedServer,
                                enabled = !busy,
                                onClick = { onSelectServer(srv) },
                                label = { Text(srv.displayName) }
                            )
                        }
                    }
                    Text(
                        selectedServer.baseUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        item {
            Button(
                onClick = onWebLogin,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(Icons.Outlined.Language, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("网页登录（支持账号密码、验证码、学校认证与微信扫码）")
            }
        }
        item {
            OutlinedButton(
                onClick = onQrLogin,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(Icons.Outlined.QrCodeScanner, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("微信二维码登录")
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun YuketangWebLoginScreen(
    server: YuketangServer,
    onBack: () -> Unit,
    onLoggedIn: (String) -> Unit
) {
    val context = LocalContext.current
    val latestOnLoggedIn by rememberUpdatedState(onLoggedIn)
    var completed by remember(server) { mutableStateOf(false) }
    var pageTitle by remember(server) { mutableStateOf("登录${server.displayName}") }

    fun readLoggedInCookie(): String? {
        val raw = CookieManager.getInstance().getCookie(server.baseUrl).orEmpty()
        val hasSession = raw.split(';').any { part ->
            val eq = part.indexOf('=')
            eq > 0 && part.substring(0, eq).trim() == "sessionid" && part.substring(eq + 1).trim().isNotEmpty()
        }
        return raw.takeIf { hasSession }
    }

    val web = remember(server) {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val scheme = request.url.scheme?.lowercase()
                    return scheme != "https" && scheme != "http"
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    val title = view.title?.takeIf { it.isNotBlank() }
                    if (title != null) pageTitle = title
                    if (!completed) {
                        readLoggedInCookie()?.let { cookie ->
                            completed = true
                            latestOnLoggedIn(cookie)
                        }
                    }
                }
            }
        }
    }

    DisposableEffect(web) {
        onDispose {
            web.stopLoading()
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
            CookieManager.getInstance().removeAllCookies(null)
        }
    }

    LaunchedEffect(web, server) {
        val jar = CookieManager.getInstance()
        jar.removeAllCookies(null)
        jar.flush()
        web.loadUrl("${server.baseUrl}/v2/web/index")
        while (!completed) {
            delay(800)
            readLoggedInCookie()?.let { cookie ->
                completed = true
                latestOnLoggedIn(cookie)
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        PageHeader(pageTitle, back = onBack) {
            TextButton(onClick = {
                val cookie = CookieManager.getInstance().getCookie(server.baseUrl).orEmpty()
                if (cookie.isNotBlank()) {
                    completed = true
                    latestOnLoggedIn(cookie)
                }
            }) { Text("已登录，继续") }
        }
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = { ctx ->
                FrameLayout(ctx).apply {
                    (web.parent as? ViewGroup)?.removeView(web)
                    addView(web)
                }
            },
            onRelease = { it.removeAllViews() }
        )
    }
}

@Composable
private fun YuketangQrLoginDialog(
    qr: YuketangQrLogin,
    status: String,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit
) {
    val bitmap = remember(qr.qrBytes) {
        qr.qrBytes?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("微信扫码登录") },
        text = {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    Modifier
                        .size(220.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(Color.White)
                        .padding(10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = "雨课堂微信登录二维码",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        CircularProgressIndicator()
                    }
                }
                Text(status, style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = { TextButton(onClick = onRefresh) { Text("刷新二维码") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.YuketangCourseList(
    courses: List<YuketangCourse>,
    refreshing: Boolean,
    busy: Boolean,
    onRefresh: () -> Unit,
    onCourse: (YuketangCourse) -> Unit
) {
    val focus = LocalFocusManager.current
    val listState = rememberLazyListState()
    var query by rememberSaveable { mutableStateOf("") }
    val keyword = query.trim()
    val matches = remember(courses, keyword) {
        if (keyword.isEmpty()) courses else courses.filter {
            it.title.contains(keyword, ignoreCase = true) ||
                it.classroomName.contains(keyword, ignoreCase = true) ||
                it.teacher.contains(keyword, ignoreCase = true) ||
                it.school.contains(keyword, ignoreCase = true)
        }
    }
    fun search(text: String) {
        query = text
        listState.requestScrollToItem(0)
    }
    OutlinedTextField(
        query,
        ::search,
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        singleLine = true,
        placeholder = { Text("搜索课程、班级、教师或学校") },
        leadingIcon = { Icon(Icons.Outlined.Search, null) },
        trailingIcon = if (query.isEmpty()) null else {
            { IconButton(onClick = { search("") }) { Icon(Icons.Outlined.Close, "清除搜索") } }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() })
    )
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = { if (!busy) onRefresh() }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (matches.isEmpty()) item {
                Text(
                    if (courses.isEmpty()) "当前账号没有已加入的雨课堂课程。" else "没有找到匹配的课程。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            items(matches, key = { it.classroomId }) { course ->
                val open = {
                    focus.clearFocus()
                    onCourse(course)
                }
                CourseCard(course.title, if (busy) null else open) {
                    val subtitle = listOf(course.classroomName, course.teacher, course.school)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                    if (subtitle.isNotBlank()) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

private data class HomeworkChapterGroup(
    val key: String,
    val title: String,
    val homeworks: List<YuketangHomework>
)

@Composable
private fun ColumnScope.YuketangHomeworkScopeStep(
    catalog: YuketangHomeworkCatalog,
    busy: Boolean,
    onBack: () -> Unit,
    onImport: (Set<String>) -> Unit
) {
    val completed = remember(catalog) { catalog.completedHomeworks }
    val groups = remember(completed) {
        val map = LinkedHashMap<String, MutableList<YuketangHomework>>()
        for (hw in completed) {
            val key = "${hw.chapterId}::${hw.chapterTitle}"
            map.getOrPut(key) { mutableListOf() }.add(hw)
        }
        map.entries.map { (key, list) ->
            HomeworkChapterGroup(
                key = key,
                title = list.first().chapterTitle.ifBlank { "未分类作业" },
                homeworks = list
            )
        }
    }
    var selectedIds by remember(catalog) { mutableStateOf(completed.map { it.leafId }.toSet()) }
    var expandedGroups by remember(catalog) { mutableStateOf(emptySet<String>()) }
    var query by rememberSaveable(catalog.course.classroomId) { mutableStateOf("") }
    val keyword = query.trim()

    val filteredGroups = remember(groups, keyword) {
        if (keyword.isEmpty()) groups
        else groups.mapNotNull { group ->
            if (group.title.contains(keyword, ignoreCase = true)) group
            else {
                val matched = group.homeworks.filter {
                    it.title.contains(keyword, ignoreCase = true) ||
                        it.sectionTitle.contains(keyword, ignoreCase = true)
                }
                if (matched.isEmpty()) null else group.copy(homeworks = matched)
            }
        }
    }
    val allVisibleIds = remember(filteredGroups) {
        filteredGroups.flatMap { g -> g.homeworks.map { it.leafId } }.toSet()
    }
    val allVisibleSelected = allVisibleIds.isNotEmpty() && selectedIds.containsAll(allVisibleIds)
    val allExpanded = filteredGroups.isNotEmpty() && filteredGroups.all { it.key in expandedGroups }

    PageHeader("选择导入作业", back = onBack)
    Column(Modifier.weight(1f)) {
        val summary = buildString {
            append("《${catalog.course.title}》共 ${completed.size} 份已完成作业")
            if (catalog.uncompletedCount > 0) append("（已过滤 ${catalog.uncompletedCount} 份未完成）")
        }
        Text(
            summary,
            Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
            singleLine = true,
            placeholder = { Text("筛选章节或作业名称") },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            trailingIcon = if (query.isEmpty()) null else {
                { IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "清除筛选") } }
            }
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "已选 ${selectedIds.size} / ${completed.size} 份",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Row {
                TextButton(onClick = {
                    expandedGroups = if (allExpanded) emptySet() else filteredGroups.map { it.key }.toSet()
                }) { Text(if (allExpanded) "全部收起" else "全部展开") }
                TextButton(onClick = {
                    selectedIds = if (allVisibleSelected) selectedIds - allVisibleIds else selectedIds + allVisibleIds
                }) { Text(if (allVisibleSelected) "全不选" else "全选") }
            }
        }
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (filteredGroups.isEmpty()) {
                item {
                    StateNote("没有匹配的作业", "换个关键词试试。")
                }
            }
            items(filteredGroups, key = { it.key }) { group ->
                val groupLeafIds = group.homeworks.map { it.leafId }.toSet()
                val checkedCount = groupLeafIds.count { it in selectedIds }
                val toggleState = when (checkedCount) {
                    0 -> ToggleableState.Off
                    groupLeafIds.size -> ToggleableState.On
                    else -> ToggleableState.Indeterminate
                }
                val expanded = keyword.isNotEmpty() || group.key in expandedGroups
                PaperCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    expandedGroups = if (group.key in expandedGroups) expandedGroups - group.key
                                    else expandedGroups + group.key
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TriStateCheckbox(
                                state = toggleState,
                                onClick = {
                                    selectedIds = if (toggleState == ToggleableState.On) selectedIds - groupLeafIds
                                    else selectedIds + groupLeafIds
                                }
                            )
                            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                                Text(group.title, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "已选 $checkedCount / ${group.homeworks.size} 份作业",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                contentDescription = if (expanded) "收起章节" else "展开章节",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (expanded) {
                            HorizontalDivider(Modifier.padding(horizontal = 12.dp))
                            group.homeworks.forEach { hw ->
                                val checked = hw.leafId in selectedIds
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .toggleable(checked, role = Role.Checkbox) { next ->
                                            selectedIds = if (next) selectedIds + hw.leafId else selectedIds - hw.leafId
                                        }
                                        .padding(start = 24.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(checked = checked, onCheckedChange = null)
                                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                        Text(
                                            hw.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (hw.sectionTitle.isNotBlank() && hw.sectionTitle != hw.title) {
                                            Text(
                                                hw.sectionTitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    val badge = if (hw.totalCount > 0) "${hw.totalCount} 题" else "已完成"
                                    Text(
                                        badge,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Button(
            onClick = { onImport(selectedIds) },
            enabled = selectedIds.isNotEmpty() && !busy,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).heightIn(min = 48.dp)
        ) {
            Text("开始导入（已选 ${selectedIds.size} 份作业）")
        }
    }
}
