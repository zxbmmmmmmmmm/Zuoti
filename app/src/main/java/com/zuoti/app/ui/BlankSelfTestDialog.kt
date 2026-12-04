package com.zuoti.app.ui

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.widget.FrameLayout
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.zuoti.app.transfer.CreatedSelfTest
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

internal enum class SubmissionState { Working, Verifying, Sent, Receipt, Stalled, MissingConfirmation }

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BlankSelfTestDialog(paper: CreatedSelfTest, message: String, statusChecks: Int = 0,
    onState: (SubmissionState) -> Unit = {}, cancel: () -> Unit) {
    val context = LocalContext.current
    var verifying by remember(paper) { mutableStateOf(false) }
    var step by remember(paper) { mutableStateOf("正在打开自测答卷") }
    val notifyState by rememberUpdatedState(onState)
    val web = remember(paper.examId) {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            // Course self-test pages may omit the viewport meta tag. Lay them out in
            // device-independent pixels so the verification slider stays touch-sized.
            settings.useWideViewPort = false
            settings.loadWithOverviewMode = false
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url
                    return url.scheme != "https" || url.host?.endsWith(".chaoxing.com") != true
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
    LaunchedEffect(web) {
        val jar = CookieManager.getInstance()
        // This screen is the application's only WebView cookie consumer.
        suspendCancellableCoroutine { cont -> jar.removeAllCookies { cont.resume(Unit) } }
        for (cookie in paper.cookies) {
            suspendCancellableCoroutine { cont -> jar.setCookie(paper.entryUrl, cookie) { cont.resume(Unit) } }
        }
        web.loadUrl(paper.entryUrl)
        val script = blankPaperControls(paper)
        var lastStage: String? = null
        var idleTicks = 0
        var sent = false
        while (true) {
            val status = suspendCancellableCoroutine { cont ->
                web.evaluateJavascript(script) { cont.resume(it) }
            }
            verifying = status == "\"captcha\""
            if (status == "\"submitted\"") sent = true
            idleTicks = if (verifying || lastStage != status) 0 else idleTicks + 1
            lastStage = status
            val state = when {
                status == "\"receipt\"" -> SubmissionState.Receipt
                verifying -> SubmissionState.Verifying
                status == "\"missingConfirmation\"" -> SubmissionState.MissingConfirmation
                sent -> SubmissionState.Sent
                idleTicks >= 150 -> SubmissionState.Stalled
                else -> SubmissionState.Working
            }
            notifyState(state)
            if (state in setOf(SubmissionState.Receipt, SubmissionState.Stalled, SubmissionState.MissingConfirmation)) break
            if (!sent || status == "\"submitted\"") when (status) {
                "\"entering\"" -> step = "正在进入自测答卷"
                "\"preview\"" -> step = "正在打开整卷预览"
                "\"loadingPreview\"" -> step = "正在加载整卷预览"
                "\"submitting\"" -> step = "已点交卷，等待学习通显示确认框"
                "\"retrying\"" -> step = "确认框尚未出现，正在重新打开"
                "\"submitted\"" -> step = "等待学习通确认交卷"
            }
            delay(400)
        }
    }
    if (verifying) {
        ModalBottomSheet(
            onDismissRequest = cancel,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            sheetGesturesEnabled = false,
            dragHandle = null
        ) {
            Column(Modifier.fillMaxSize()) {
                Text("学习通安全验证", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
                Text("请完成下方验证码，验证通过后将自动继续导入。", Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                SelfTestWebViewHost(web, Modifier.weight(1f).fillMaxWidth())
                TextButton(onClick = cancel, modifier = Modifier.padding(horizontal = 8.dp)) { Text("停止导入") }
            }
        }
    } else {
        // Keep the real page laid out even before it displays a verification challenge.
        SelfTestWebViewHost(web, Modifier.fillMaxSize().alpha(0f).clearAndSetSemantics {})
        AlertDialog(onDismissRequest = cancel, title = { Text(message) },
            text = {
                Column {
                    Text(step)
                    if (statusChecks > 0 && step == "等待学习通确认交卷") Text("已查询答卷状态 $statusChecks 次", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            },
            confirmButton = { TextButton(onClick = cancel) { Text("停止导入") } })
    }
}

@Composable
private fun SelfTestWebViewHost(web: WebView, modifier: Modifier) {
    AndroidView(modifier = modifier, factory = { context ->
        FrameLayout(context).apply {
            (web.parent as? ViewGroup)?.removeView(web)
            addView(web)
        }
    }, onRelease = { it.removeAllViews() })
}

// Use the platform's visible controls so that its entry checks and verification run normally.
private fun blankPaperControls(paper: CreatedSelfTest): String {
    require(paper.examId.all(Char::isDigit) && paper.relationId.all(Char::isDigit))
    return """
        (() => {
            if (location.origin === 'https://mooc1.chaoxing.com' && document.head &&
                !document.querySelector('meta[name="viewport"]')) {
                const viewport = document.createElement('meta');
                viewport.name = 'viewport';
                viewport.content = 'width=device-width, initial-scale=1';
                document.head.appendChild(viewport);
            }
            const value = id => document.getElementById(id)?.value;
            const query = new URLSearchParams(location.search);
            const visible = el => el && el.getBoundingClientRect().width > 0 &&
                el.getBoundingClientRect().height > 0 && getComputedStyle(el).visibility !== 'hidden';
            const challenge = document.querySelectorAll(
                '#captcha iframe, #captcha canvas, #captcha img, iframe[src*="captcha.chaoxing.com"], .cx_captcha_box');
            const captcha = document.getElementById('captcha');
            if (location.origin === 'https://captcha.chaoxing.com' || Array.from(challenge).some(visible) ||
                (visible(captcha) && /请完成安全验证|向右拖动滑块/.test(captcha.innerText))) {
                if (!document.getElementById('zuoti-verification-layout')) {
                    const style = document.createElement('style');
                    style.id = 'zuoti-verification-layout';
                    style.textContent = 'html, body { min-width: 0 !important; max-width: 100% !important; overflow-x: clip; }';
                    document.head.appendChild(style);
                }
                return 'captcha';
            }
            document.getElementById('zuoti-verification-layout')?.remove();
            if (location.origin !== 'https://mooc1.chaoxing.com') return;
            if (location.pathname.endsWith('/exam/test/look') &&
                query.get('examId') === '${paper.examId}' && query.get('examAnswerId') === '${paper.relationId}' &&
                value('answerId') === '${paper.relationId}') return 'receipt';
            function press(el, retryAfter) {
                if (!visible(el) || el.disabled) return;
                if (el.dataset.zuotiPressed &&
                    (!retryAfter || performance.now() - Number(el.dataset.zuotiPressed) < retryAfter)) return;
                el.dataset.zuotiPressed = String(performance.now());
                el.click();
            }
            if (location.pathname.endsWith('/examcode/examnotes')) {
                if (value('examId') !== '${paper.examId}' || value('answerId') !== '${paper.relationId}') return;
                if (document.readyState !== 'complete') return 'entering';
                const start = document.querySelector('#startBtn');
                const agreement = document.querySelector('.face_agreement .agree_check:not(.agree_checked)');
                if (visible(document.querySelector('#confirmEnterWin .confirm'))) {
                    press(document.querySelector('#confirmEnterWin .confirm'), 8000);
                } else if (visible(agreement)) {
                    press(agreement, 8000);
                } else if (start && !start.classList.contains('opa40') && !start.classList.contains('opa40_freeze')) {
                    press(start, 8000);
                }
                return 'entering';
            }
            const preview = location.pathname.endsWith('/mooc2/exam/preview');
            if (!preview && !location.pathname.endsWith('/exam/test/reVersionTestStartNew')) return;
            const exam = value('testPaperId') || value('examId') || query.get('tId');
            const answer = value('testUserRelationId') || value('answerId') || query.get('id');
            if (exam !== '${paper.examId}' || answer !== '${paper.relationId}') return;
            if (preview && document.readyState !== 'complete') return 'loadingPreview';
            const controls = Array.from(document.querySelectorAll('a,button,input[type=button]')).filter(visible);
            const label = el => (el.textContent || el.value || '').trim();
            const confirm = controls.find(el => /^(确认交卷|确定交卷|确认提交)$/.test(label(el)) ||
                (/^(确定|确认)$/.test(label(el)) && el.closest('#submitConfirmPop') &&
                    /交卷|提交/.test(el.closest('#submitConfirmPop').innerText)));
            const submit = controls.find(el => /^(交卷|提交试卷|提交答卷)$/.test(label(el)));
            const openPreview = controls.find(el => label(el) === '整卷预览');
            if (confirm) {
                // The site can reuse the same button for a different confirmation step.
                const prompt = (confirm.closest('.maskDiv')?.innerText || '') + (confirm.getAttribute('onclick') || '');
                if (confirm.dataset.zuotiPrompt !== prompt) {
                    delete confirm.dataset.zuotiPressed;
                    confirm.dataset.zuotiPrompt = prompt;
                }
                press(confirm);
                if (confirm.dataset.zuotiPressed) {
                    document.documentElement.dataset.zuotiConfirmed = '1';
                    return 'submitted';
                }
                return;
            }
            const page = document.documentElement.dataset;
            if (page.zuotiConfirmed) return 'submitted';
            if (preview && submit) {
                const attempts = Number(page.zuotiSubmitAttempts || 0);
                if (performance.now() >= Number(page.zuotiNextSubmit || 0)) {
                    if (attempts >= 3) return 'missingConfirmation';
                    if (!submit.disabled && submit.getAttribute('aria-disabled') !== 'true') {
                        page.zuotiSubmitAttempts = String(attempts + 1);
                        page.zuotiNextSubmit = String(performance.now() + 8000);
                        submit.click();
                    }
                }
                return Number(page.zuotiSubmitAttempts) > 1 ? 'retrying' : 'submitting';
            }
            if (submit) press(submit);
            else if (!preview && document.readyState === 'complete') press(openPreview, 8000);
            if (submit?.dataset.zuotiPressed) return 'submitting';
            if (openPreview?.dataset.zuotiPressed) return 'preview';
        })()
    """.trimIndent()
}
