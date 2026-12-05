package com.zuoti.app.transfer

import com.zuoti.app.data.Chapter
import com.zuoti.app.data.Course
import com.zuoti.app.data.Question
import java.io.IOException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLEncoder
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Connection
import org.jsoup.HttpStatusException
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

internal data class XuexitongCourse(val id: String, val title: String, val school: String,
    val classId: String? = null, val cpi: String? = null) {
    val key get() = if (classId == null) id else "class:$id:$classId"
}

internal data class XuexitongBank(val file: TransferFile, val skippedChapters: Int, val skippedQuestions: Int,
    val batchNotice: String? = null)

internal class XuexitongException(message: String, val httpStatus: Int? = null) : Exception(message)

internal data class XuexitongProgress(val stage: String, val detail: String = "", val fraction: Float? = null)

internal data class SelfTestCounts(val total: Int, val remaining: Int?) {
    val onlyUnattempted get() = total > 0 && remaining == total
    fun drawSize(limit: Int) = minOf(total, limit, 500)
}
internal data class BlankSelfTestOffer(val course: XuexitongCourse, val listUrl: String, val openc: String,
    val counts: SelfTestCounts, val limit: Int) {
    val minimumPapers get() = (counts.total.toLong() + limit - 1) / limit
}
internal class NoCompletedSelfTest(val offer: BlankSelfTestOffer) : Exception()
internal data class CreatedSelfTest(val title: String, val entryUrl: String, val examId: String,
    val relationId: String, val cookies: List<String>)
private const val courseHost = "https://mooc1.chaoxing.com"

private const val passportHost = "passport2.chaoxing.com"
private const val selfTestUrl = "https://exm-mayuan-ans.chaoxing.com"
private const val maxResponseBytes = 8 * 1024 * 1024
private val deletedPaperMessage = Regex("""(?:自测|答卷|试卷|考试|测验|记录)\s*(?:已经|已被|被|已)?\s*(?:删除|不存在)""")

// Each import screen owns an in-memory Chaoxing session. Protocol reference: notnotype/xxt.
internal open class XuexitongClient {
    private val session = Jsoup.newSession()
        .userAgent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
        .timeout(15_000)
        .maxBodySize(maxResponseBytes)
        .ignoreContentType(true)
        .followRedirects(false)

    open suspend fun signIn(username: String, password: String): List<XuexitongCourse> {
        withContext(Dispatchers.IO) {
            session.cookieStore().removeAll()
            val response = request("https://$passportHost/fanyalogin", mapOf(
                "fid" to "-1",
                "uname" to username,
                "password" to loginPassword(password),
                "refer" to "https%3A%2F%2Fi.chaoxing.com",
                "t" to "true",
                "forbidotherlogin" to "0"
            ))
            val result = response.jsonObject("学习通登录接口返回了无法识别的响应。")
            if ((result["status"] as? JsonPrimitive)?.booleanOrNull != true) {
                throw XuexitongException("登录失败，请检查手机号和密码，或在学习通完成账号验证后重试。")
            }
        }
        return courses()
    }

    suspend fun courses(): List<XuexitongCourse> = withContext(Dispatchers.IO) {
        val enrolled = request("https://mooc1-api.chaoxing.com/mycourse/backclazzdata?view=json&rss=1")
            .jsonObject("无法读取学习通课程列表。")
        if (enrolled.field("result") == "0" && enrolled.field("msg") == "请重新登录") {
            throw XuexitongException("学习通登录已失效，请重新登录。")
        }
        val classes = (enrolled["channelList"] as? JsonArray)?.mapNotNull { item ->
            val row = item as? JsonObject ?: return@mapNotNull null
            val content = row["content"] as? JsonObject ?: return@mapNotNull null
            val course = ((content["course"] as? JsonObject)?.get("data") as? JsonArray)
                ?.firstOrNull() as? JsonObject ?: return@mapNotNull null
            val id = course.field("id") ?: return@mapNotNull null
            val title = course.field("name") ?: return@mapNotNull null
            val classId = content.field("id") ?: return@mapNotNull null
            val cpi = row.field("cpi") ?: return@mapNotNull null
            XuexitongCourse(id, title, content.field("name").orEmpty(), classId, cpi)
        }.orEmpty()
        // School self-tests use a separate service that can redirect to login even for an active course session.
        var schoolLookupFailed = false
        val schools = try {
            val site = request("https://i.chaoxing.com/base/cacheUserOrg")
                .jsonObject("无法读取学习通学校列表。")["site"] as? JsonArray
                ?: throw XuexitongException("无法读取学习通学校列表。")
            site.filterIsInstance<JsonObject>()
        } catch (_: XuexitongException) {
            schoolLookupFailed = true
            emptyList()
        }
        val courses = schools.flatMap { school ->
            val id = school.field("fid") ?: return@flatMap emptyList()
            try {
                parseXuexitongCourses(selfTest("courses", mapOf("fid" to id)).parse(), school.field("schoolname").orEmpty())
            } catch (_: XuexitongException) {
                schoolLookupFailed = true
                emptyList()
            }
        }
        if (classes.isEmpty() && courses.isEmpty() && schoolLookupFailed) {
            throw XuexitongException("暂时无法读取学习通学校自测课程，请稍后重试。")
        }
        (classes + courses).distinctBy { it.key }
    }

    open suspend fun download(course: XuexitongCourse, resumeBatch: Boolean,
        batchPapers: List<Pair<String, String>>, reviewed: ReviewedSelfTests,
        onProgress: (XuexitongProgress) -> Unit): XuexitongBank = withContext(Dispatchers.IO) {
        if (course.classId != null) return@withContext downloadClassSelfTests(course, resumeBatch, batchPapers, reviewed, onProgress)
        val courseQuery = mapOf("courseId" to course.id)
        val mode = selfTest("mode", courseQuery).parse()
        val classId = mode.selectFirst("input[name=classId]")?.attr("value").orEmpty()
        val cpi = mode.selectFirst("input[name=cpi]")?.attr("value").orEmpty()
        if (classId.isBlank() || cpi.isBlank()) {
            throw XuexitongException("这门课程没有可识别的自测入口。")
        }
        val parameters = courseQuery + mapOf("classId" to classId, "cpi" to cpi)
        val catalog = parseXuexitongChapters(selfTest("chapter-test", parameters).parse())
        if (catalog.isEmpty()) throw XuexitongException("这门课程没有可导入的自测章节。")

        val localCourse = Course("xxt:${course.id}", course.title)
        val chapters = mutableListOf<Chapter>()
        val questions = mutableListOf<Question>()
        var skippedChapters = 0
        var skippedQuestions = 0
        for ((index, entry) in catalog.withIndex()) {
            val (id, title) = entry
            onProgress(XuexitongProgress("正在读取第 ${index + 1}/${catalog.size} 个章节", "已获取 ${questions.size} 道题",
                index.toFloat() / catalog.size))
            val start = selfTest("start-test", parameters + mapOf(
                "dirid" to id, "reset" to "false", "protocol_v" to "1"
            ))
            val attempt = parseXuexitongAttempt(start.url().toString(), start.parse())
            if (attempt == null) {
                skippedChapters++
                continue
            }
            val (examId, answerId) = attempt
            val details = request(queryUrl("$selfTestUrl/exam/phone/look-detail", courseQuery + mapOf(
                "classId" to classId, "examId" to examId, "examAnswerId" to answerId, "protocol_v" to "1"
            ))).parse()
            val chapterId = "${localCourse.id}:$id"
            val report = parseXuexitongQuestions(details, chapterId)
            skippedQuestions += report.skipped
            if (report.questions.isEmpty()) {
                skippedChapters++
                continue
            }
            chapters += Chapter(chapterId, localCourse.id, title.ifBlank { "章节 ${index + 1}" }, index)
            questions += report.questions
        }
        if (questions.isEmpty()) throw XuexitongException("学习通没有返回可导入且带参考答案的自测题。")
        onProgress(XuexitongProgress("已读完 ${catalog.size} 个章节", "已获取 ${questions.size} 道题", 1f))
        XuexitongBank(selfTestBank(localCourse, questions, chapters), skippedChapters, skippedQuestions)
    }

    private suspend fun downloadClassSelfTests(course: XuexitongCourse, resumeBatch: Boolean,
        batchPapers: List<Pair<String, String>>, reviewed: ReviewedSelfTests, onProgress: (XuexitongProgress) -> Unit): XuexitongBank {
        val context = mapOf("courseid" to course.id, "clazzid" to requireNotNull(course.classId),
            "cpi" to requireNotNull(course.cpi))
        val menu = request(queryUrl("$courseHost/visit/stucoursemiddle",
            context + mapOf("ismooc2" to "1", "v" to "2"))).parse()
        if (menu.selectFirst("li[dataname] a") == null) {
            throw XuexitongException("学习通未返回课程菜单，请稍后重试。")
        }
        val entry = menu.selectFirst("li[dataname=zc] a")
        val openc = menu.selectFirst("#openc")?.attr("value").orEmpty()
        val examEnc = menu.selectFirst("#examEnc")?.attr("value").orEmpty()
        if (openc.isBlank() || examEnc.isBlank()) {
            throw XuexitongException("学习通未返回打开自测所需的课程参数，请稍后重试。")
        }
        val entryUrl = entry?.attr("data-url").orEmpty().ifBlank { "$courseHost/mooc2/exam/exam-list" }
        val target = resolveXuexitongRedirect(URI(menu.location()), entryUrl)
        val pageParameters = listOf("t", "userId", "enc2").mapNotNull { id ->
            menu.getElementById(id)?.attr("value")?.takeIf { it.isNotBlank() }?.let { id to it }
        }.toMap()
        val listUrl = queryUrl(target.toString().substringBefore('#'), context + pageParameters + mapOf(
            "enc" to examEnc, "openc" to openc, "type" to "1", "ut" to "s", "pageHeader" to "5"
        ))
        onProgress(XuexitongProgress("正在获取已完成的答卷列表"))
        val listing = request(listUrl).parse()
        val listedPapers = parseCompletedSelfTests(listing)
        val listedIds = listedPapers.mapTo(mutableSetOf()) { it.first }
        val papers = (listedPapers + batchPapers).distinctBy { it.first }
        var availablePapers = 0
        for ((index, paper) in papers.withIndex()) {
            val available = readReviewedPaper(course, openc, paper.first, "第 ${index + 1}/${papers.size} 份答卷",
                reviewed, listed = paper.first in listedIds, onProgress = onProgress)
            if (available) availablePapers++
        }
        if (listing.selectFirst("a[onclick*=checkPendingSelfTask]") != null) {
            val limit = listing.selectFirst("#maxSelfQueNum")?.attr("value")?.toIntOrNull()?.coerceAtMost(500) ?: 0
            if (limit > 0) {
                val counts = try { questionCounts(course, listing) } catch (e: XuexitongException) {
                    if (reviewed.size == 0 || resumeBatch) throw e else null
                }
                if (counts != null && counts.total > 0 && (availablePapers == 0 || resumeBatch ||
                        (counts.total > limit || availablePapers < papers.size) && reviewed.coverage < counts.total)) {
                    throw NoCompletedSelfTest(BlankSelfTestOffer(course, listUrl, openc, counts, limit))
                }
                if (availablePapers == 0) throw XuexitongException("这门课暂无可抽取的自测题目。")
            }
        }
        if (availablePapers == 0) throw XuexitongException("这门课没有可查看的已完成答卷或可用的新建自测入口。")
        return reviewed.bank()
    }

    suspend fun readReviewedPaper(course: XuexitongCourse, openc: String, id: String, label: String,
        reviewed: ReviewedSelfTests, listed: Boolean = true, onProgress: (XuexitongProgress) -> Unit): Boolean = withContext(Dispatchers.IO) {
        if (reviewed.hasPaper(id)) return@withContext true
        val page = try {
            downloadPaper(queryUrl("$courseHost/exam/test/reVersionPaperMarkContentNew", course.classQuery() +
                mapOf("p" to "1", "id" to id, "ut" to "s", "newMooc" to "true", "openc" to openc)), label, onProgress)
        } catch (e: XuexitongException) {
            if (e.httpStatus == 404 || e.httpStatus == 410) return@withContext false
            throw e
        }
        val context = coroutineContext
        val parsed = parseReviewedSelfTest(page, "${reviewed.course.id}:$id", reviewed::add) { done, total ->
            context.ensureActive()
            onProgress(XuexitongProgress("正在解析$label", "已检查 $done/$total 道题，去重后已加载 ${reviewed.size} 道",
                if (total > 0) done.toFloat() / total else null))
        }
        if (parsed.questions.isEmpty() && parsed.skipped == 0) {
            if (!listed || deletedPaperMessage.containsMatchIn(page.text())) return@withContext false
            throw XuexitongException("学习通暂未返回这份答卷的题目，请稍后继续。")
        }
        reviewed.finishPaper(id, parsed.questions.isEmpty())
        true
    }

    private suspend fun downloadPaper(url: String, label: String, onProgress: (XuexitongProgress) -> Unit): Document {
        val stage = "正在下载$label"
        onProgress(XuexitongProgress(stage, "等待学习通返回答卷"))
        val response = request(url, streamBody = true)
        // bodyStream delivers decoded bytes. A compressed Content-Length measures different bytes.
        val total = response.header("Content-Length")?.toIntOrNull()?.takeIf {
            it > 0 && response.header("Content-Encoding").let { encoding -> encoding == null || encoding.equals("identity", true) }
        }
        val bytes = try {
            runInterruptible {
                response.bodyStream().use { input ->
                    val buffer = ByteArray(16 * 1024)
                    val output = ByteArrayOutputStream()
                    var lastReported = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        val read = output.size()
                        if (read >= maxResponseBytes) throw XuexitongException("学习通返回的页面过大，无法完整导入。")
                        if (lastReported == 0 || read - lastReported >= 32 * 1024 || read == total) {
                            val detail = if (total == null) "已接收 ${read / 1024} KiB"
                                else "已接收 ${read / 1024}/${(total + 1023L) / 1024} KiB"
                            onProgress(XuexitongProgress(stage, detail, total?.let { (read.toFloat() / it).coerceAtMost(1f) }))
                            lastReported = read
                        }
                    }
                    output.toByteArray()
                }
            }
        } catch (_: IOException) {
            throw XuexitongException("答卷下载中断，请检查网络后重试。")
        }
        onProgress(XuexitongProgress("正在读取$label", "答卷已下载，正在识别题目"))
        return Jsoup.parse(ByteArrayInputStream(bytes), response.charset(), response.url().toString())
    }

    private fun XuexitongCourse.classQuery() = mapOf("courseId" to id, "classId" to requireNotNull(classId),
        "cpi" to requireNotNull(cpi))

    private suspend fun questionCounts(course: XuexitongCourse, listing: Document): SelfTestCounts {
        val total = questionCount(course, false)
        val remaining = if (listing.selectFirst("input#doNoRepeat") != null) questionCount(course, true) else null
        if (remaining != null && remaining > total) throw XuexitongException("学习通返回的未做题数大于总题数，请刷新后重试。")
        return SelfTestCounts(total, remaining)
    }

    private suspend fun questionCount(course: XuexitongCourse, onlyUnattempted: Boolean): Int {
        val count = request(queryUrl("$courseHost/mooc2/exam/exam-question-count",
            course.classQuery() + mapOf("createType" to "0", "doNoRepeat" to onlyUnattempted.toString())))
            .jsonObject("无法获取自测题量。")
        val total = count.field("count")?.toIntOrNull()
        if (count.field("status") != "true" || total == null || total < 0) throw XuexitongException("无法获取自测题量。")
        return total
    }

    suspend fun prepareBlankSelfTest(offer: BlankSelfTestOffer, title: String): CreatedSelfTest? =
        withContext(Dispatchers.IO) {
            val params = offer.course.classQuery()
            val listing = request(offer.listUrl).parse()
            val completed = parseCompletedSelfTests(listing)
            if (completed.any { it.second == title }) return@withContext null
            fun created(page: Document): CreatedSelfTest? {
                val ids = findCreatedSelfTest(page, title, offer.course.id) ?: return null
                val url = queryUrl("$courseHost/exam/test/examcode/examnotes", params + ("examId" to ids.first))
                val cookies = session.cookieStore().get(URI(courseHost)).filter { !it.hasExpired() }
                    .map { "${it.name}=${it.value}; Path=/; Secure; HttpOnly" }
                return CreatedSelfTest(title, url, ids.first, ids.second, cookies)
            }
            created(listing)?.let { return@withContext it }
            if (listing.selectFirst("a[onclick*=checkPendingSelfTask]") == null)
                throw XuexitongException("当前页面没有新建自测入口。")
            if (listing.selectFirst("#allowMultiplePendingSelfTask")?.attr("value") != "true") {
                val pending = request(queryUrl("$courseHost/mooc2/exam/check-pending-self-task", params))
                    .jsonObject("无法确认自测生成状态。")
                if (pending.field("status") != "true" || (pending.field("pendingTaskId")?.toLongOrNull() ?: 0) > 0)
                    throw XuexitongException("学习通有自测正在生成，或暂时无法确认状态。请稍后再获取。")
            }
            val counts = questionCounts(offer.course, listing)
            if (counts.total != offer.counts.total) throw XuexitongException("课程题量已变化，请重新选择课程确认抽题计划。")
            val count = counts.drawSize(offer.limit)
            if (count == 0) return@withContext null
            val config = mapOf("createType" to "0", "selectType" to "0", "selftestMode" to "0",
                "limitTime" to "60", "questionNum" to count.toString(),
                "openc" to listing.selectFirst("#openc")?.attr("value").orEmpty(), "title" to title,
                "selectDirs" to "[]", "selectTypes" to "[]", "selectEasy" to "[]", "selectTopics" to "[]",
                "selectLabels" to "[]", "recommendSet" to "{}", "doNoRepeat" to counts.onlyUnattempted.toString(), "zykCourseId" to "0", "zykEnc" to "")
            val result = request("$courseHost/mooc2/exam/create-self-test", params + config)
                .jsonObject("未能确认创建结果，请稍后重新获取。")
            val task = result.field("taskId")
            if (result.field("status") != "true" || task == null)
                throw XuexitongException(result.field("msg") ?: "学习通未能创建自测。")
            repeat(40) {
                delay(3000)
                val status = request(queryUrl("$courseHost/mooc2/exam/selftest-autopapertask-status",
                    params + ("taskId" to task))).jsonObject("无法读取自测生成进度。")
                when (status.field("taskStatus")) {
                    "ok" -> created(request(offer.listUrl).parse())?.let { return@withContext it }
                    "busy", "running" -> Unit
                    else -> throw XuexitongException("学习通未能生成自测，请查看课程自测列表。")
                }
            }
            throw XuexitongException("自测尚在生成，请稍后重新获取。")
        }

    suspend fun completedPaper(offer: BlankSelfTestOffer, title: String, relationId: String? = null): Pair<String, String>? = withContext(Dispatchers.IO) {
        val completed = parseCompletedSelfTests(request(offer.listUrl).parse())
        if (relationId == null) completed.singleOrNull { it.second == title }
        else completed.singleOrNull { it.first == relationId }
    }

    private suspend fun selfTest(path: String, query: Map<String, String>): Connection.Response =
        request(queryUrl("$selfTestUrl/selftest/$path", query))

    private suspend fun request(url: String, form: Map<String, String>? = null, streamBody: Boolean = false): Connection.Response {
        var target = URI(url)
        repeat(6) { hop ->
            val host = target.host.orEmpty()
            if (form == null && host.startsWith("passport", ignoreCase = true)) {
                throw XuexitongException("学习通登录已失效，请重新登录。")
            }
            if (target.path.equals("/antispiderShowVerify.ac", ignoreCase = true)) {
                throw XuexitongException("学习通要求安全验证，请完成验证后重试。")
            }
            val response = try {
                runInterruptible {
                    val connection = session.newRequest().url(target.toString())
                    if (hop == 0 && form != null) connection.method(Connection.Method.POST).data(form)
                    connection.execute()
                }
            } catch (e: HttpStatusException) {
                val message = when (e.statusCode) {
                    401 -> "学习通登录已失效，请重新登录。"
                    403 -> "学习通拒绝访问，请确认账号拥有课程自测权限。"
                    else -> "学习通请求失败（HTTP ${e.statusCode}），请稍后重试。"
                }
                throw XuexitongException(message, e.statusCode)
            } catch (_: IOException) {
                throw XuexitongException("无法连接学习通，请检查网络后重试。")
            }
            if (response.statusCode() !in 300..399) {
                if (!streamBody && response.bodyAsBytes().size >= maxResponseBytes) {
                    throw XuexitongException("学习通返回的页面过大，无法完整导入。")
                }
                return response
            }
            val location = response.header("Location")
                ?: throw XuexitongException("学习通返回了无法识别的跳转。")
            target = resolveXuexitongRedirect(target, location)
        }
        throw XuexitongException("学习通跳转次数过多，请重新登录。")
    }
}

internal fun resolveXuexitongRedirect(current: URI, location: String): URI {
    val invalid = "学习通返回了无法访问的跳转地址。"
    val target = try {
        current.resolve(location)
    } catch (_: IllegalArgumentException) {
        throw XuexitongException(invalid)
    }
    if (target.host?.endsWith(".chaoxing.com", ignoreCase = true) != true || target.rawUserInfo != null) {
        throw XuexitongException(invalid)
    }
    if (target.scheme.equals("https", ignoreCase = true)) return target
    if (!target.scheme.equals("http", ignoreCase = true) || target.port !in listOf(-1, 80)) {
        throw XuexitongException(invalid)
    }
    // cacheUserOrg can return an HTTP Location even when served over HTTPS.
    return URI(buildString {
        append("https://").append(target.host).append(target.rawPath)
        target.rawQuery?.let { append('?').append(it) }
        target.rawFragment?.let { append('#').append(it) }
    })
}

private fun Connection.Response.jsonObject(message: String): JsonObject =
    (runCatching { Json.parseToJsonElement(body()) }.getOrNull() as? JsonObject)
        ?: throw XuexitongException(message)

private fun JsonObject.field(key: String) =
    (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

private fun queryUrl(url: String, query: Map<String, String>): String {
    val prefix = when {
        url.endsWith('?') || url.endsWith('&') -> url
        '?' in url -> "$url&"
        else -> "$url?"
    }
    return query.entries.joinToString("&", prefix = prefix) { (key, value) ->
        "$key=${URLEncoder.encode(value, "UTF-8")}"
    }
}

private fun loginPassword(password: String): String {
    val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec("u2oh6Vu^".toByteArray(Charsets.UTF_8), "DES"))
    return cipher.doFinal(password.toByteArray(Charsets.UTF_8)).toHexString()
}
