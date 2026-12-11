package com.zuoti.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val FORMAT_DOC_ASSET = "json_format_doc.md"
private const val FORMAT_DOC_FILENAME = "做题-题库JSON格式说明.md"

private val AI_IMPORT_PROMPT = """
请严格按照附件中的「做题」JSON 题库格式说明文档，将我提供的题目资料整理并转换为一个可直接导入的 UTF-8 编码 JSON 文件（schemaVersion 为 1，kind 为 "questionBank"）。

具体要求：
1. 根据资料内容合理划分课程（courses）与章节（chapters），完整提取所有题目到 questions 数组，保留原有的题干、选项、答案与解析；若原题缺少解析，可补充简洁准确的解析。
2. 准确匹配题型（singleChoice、multipleChoice、trueFalse、fillBlank、written）：
   - 判断题（trueFalse）的 options 必须且仅包含文本为“正确”和“错误”的两个选项；
   - 填空题（fillBlank）使用 acceptedAnswers 二维数组，不要包含 options 或 correctOptionIds；
   - 解答题（written）使用 referenceAnswer，不要包含 options、correctOptionIds 或 acceptedAnswers；
   - 若填写 keywords，每个关键词必须是对应题干或选项原文中精确出现的非空子串。
3. 所有 id（课程、章节、题目及选项）必须非空且在各自范围内唯一，courseId 与 chapterId 引用关系正确。
4. 直接生成并输出完整的、语法严格合法的 JSON 文件供我下载，不要遗漏题目，也不要包含注释或多余的格式错误。
""".trimIndent()

@Composable
internal fun AiImportPage(
    back: () -> Unit,
    importLocalJson: () -> Unit,
    showNotice: (String) -> Unit,
    showError: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var savedDoc by rememberSaveable { mutableStateOf(false) }
    var copiedPrompt by rememberSaveable { mutableStateOf(false) }
    var docPreview by remember { mutableStateOf<String?>(null) }

    val activeStep = when {
        !savedDoc -> 1
        !copiedPrompt -> 2
        else -> 3
    }

    val saveDocLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        val docText = context.assets.open(FORMAT_DOC_ASSET)
                            .bufferedReader(Charsets.UTF_8)
                            .use { it.readText() }
                        val output = context.contentResolver.openOutputStream(uri, "wt")
                            ?: error("无法创建文件")
                        output.bufferedWriter(Charsets.UTF_8).use { it.write(docText) }
                    }
                }.onSuccess {
                    savedDoc = true
                    showNotice("题库格式文档已保存到本地")
                }.onFailure { e ->
                    showError(e.localizedMessage ?: "保存格式文档失败，请重试。")
                }
            }
        }
    }

    fun copyPrompt() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("AI创建题库提示词", AI_IMPORT_PROMPT))
        copiedPrompt = true
        showNotice("提示词已复制到剪贴板")
    }

    fun openDocPreview() {
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    context.assets.open(FORMAT_DOC_ASSET)
                        .bufferedReader(Charsets.UTF_8)
                        .use { it.readText() }
                }
            }.onSuccess { text ->
                docPreview = text
            }.onFailure { e ->
                showError(e.localizedMessage ?: "无法读取题库格式文档。")
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        PageHeader("通过 AI 创建题库", back)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                "只需三步，即可借助任意 AI Agent 将 Word、PDF、图片或笔记等资料转为可导入的题库文件。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            StepGuideCard(
                step = 1,
                title = "将题库格式文档保存到本地",
                description = "先保存「做题」JSON 题库格式说明文档到手机本地，方便下一步作为附件发给 AI。",
                completed = savedDoc,
                active = activeStep == 1
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StepActionButton(
                        label = if (savedDoc) "重新保存格式文档" else "保存格式文档",
                        icon = Icons.Outlined.FileDownload,
                        primary = activeStep == 1,
                        onClick = { saveDocLauncher.launch(FORMAT_DOC_FILENAME) },
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = ::openDocPreview) {
                        Text("预览文档")
                    }
                }
            }

            StepGuideCard(
                step = 2,
                title = "复制提示词并发送给 AI Agent",
                description = "复制下方提示词，并将保存的题库格式文档与你的题目资料（Word、PDF、图片或其他任意格式）作为附件一并发送给 AI Agent。",
                completed = copiedPrompt,
                active = activeStep == 2
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    SelectionContainer {
                        Text(
                            AI_IMPORT_PROMPT,
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                StepActionButton(
                    label = if (copiedPrompt) "已复制，再次复制提示词" else "复制提示词",
                    icon = if (copiedPrompt) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                    primary = activeStep == 2,
                    onClick = ::copyPrompt,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            StepGuideCard(
                step = 3,
                title = "通过本地导入 AI 生成的 JSON 文件",
                description = "将 AI Agent 生成的 JSON 题库文件保存到本地后，点击下方按钮选择该文件即可预览并导入。",
                completed = false,
                active = activeStep == 3
            ) {
                StepActionButton(
                    label = "选择本地 JSON 文件导入",
                    icon = Icons.Outlined.FileOpen,
                    primary = activeStep == 3,
                    onClick = importLocalJson,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(Modifier.height(12.dp))
        }
    }

    docPreview?.let { text ->
        AlertDialog(
            onDismissRequest = { docPreview = null },
            title = { Text("题库 JSON 格式说明") },
            text = {
                SelectionContainer {
                    Text(
                        text,
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { docPreview = null }) { Text("关闭") }
            }
        )
    }
}

@Composable
private fun StepGuideCard(
    step: Int,
    title: String,
    description: String,
    completed: Boolean,
    active: Boolean,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val border = if (active) BorderStroke(1.5.dp, colors.primary) else null
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = paperCardColors(),
        border = border
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val badgeBg = when {
                    completed || active -> colors.primary
                    else -> colors.surfaceContainerHighest
                }
                val badgeFg = when {
                    completed || active -> colors.onPrimary
                    else -> colors.onSurfaceVariant
                }
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(badgeBg),
                    contentAlignment = Alignment.Center
                ) {
                    if (completed) {
                        Icon(Icons.Outlined.Check, contentDescription = "已完成", modifier = Modifier.size(16.dp), tint = badgeFg)
                    } else {
                        Text(step.toString(), style = MaterialTheme.typography.labelLarge, color = badgeFg)
                    }
                }
                Text(
                    title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium
                )
                if (completed) {
                    Text("已完成", style = MaterialTheme.typography.labelMedium, color = colors.primary)
                }
            }
            Text(
                description,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant
            )
            content()
        }
    }
}

@Composable
private fun StepActionButton(
    label: String,
    icon: ImageVector,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (primary) {
        Button(onClick = onClick, modifier = modifier) {
            Icon(icon, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(label)
        }
    } else {
        FilledTonalButton(onClick = onClick, modifier = modifier) {
            Icon(icon, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(label)
        }
    }
}
