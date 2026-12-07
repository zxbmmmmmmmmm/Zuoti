package com.zuoti.app.transfer

import android.content.Context
import com.zuoti.app.data.Chapter
import com.zuoti.app.data.Course
import com.zuoti.app.data.Question
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import org.jsoup.Connection
import org.jsoup.HttpStatusException
import org.jsoup.Jsoup

internal enum class YuketangServer(val id: String, val displayName: String, val baseUrl: String) {
    YUKETANG("yuketang", "雨课堂", "https://www.yuketang.cn"),
    PRO("pro", "荷塘雨课堂", "https://pro.yuketang.cn"),
    CHANGJIANG("changjiang", "长江雨课堂", "https://changjiang.yuketang.cn"),
    HUANGHE("huanghe", "黄河雨课堂", "https://huanghe.yuketang.cn")
}

internal data class YuketangCourse(
    val classroomId: String,
    val courseId: String,
    val title: String,
    val classroomName: String,
    val teacher: String,
    val school: String,
    val universityId: String
)

internal data class YuketangHomework(
    val leafId: String,
    val chapterId: String,
    val chapterTitle: String,
    val sectionTitle: String,
    val title: String,
    val doneCount: Int,
    val totalCount: Int,
    val completed: Boolean,
    val leafTypeId: String? = null
)

internal data class YuketangHomeworkCatalog(
    val server: YuketangServer,
    val course: YuketangCourse,
    val uvId: String,
    val courseSign: String,
    val homeworks: List<YuketangHomework>
) {
    val completedHomeworks: List<YuketangHomework> get() = homeworks.filter { it.completed }
    val uncompletedCount: Int get() = homeworks.count { !it.completed }
}

internal data class YuketangBank(
    val file: TransferFile,
    val skippedHomeworks: Int,
    val skippedQuestions: Int,
    val notice: String? = null
)

internal data class YuketangQrLogin(
    val token: String,
    val qrImageUrl: String,
    val qrBytes: ByteArray?
)

internal data class YuketangProgress(val stage: String, val detail: String = "", val fraction: Float? = null)

internal class YuketangException(message: String, val httpStatus: Int? = null) : Exception(message)

private const val MAX_YKT_RESPONSE_BYTES = 12 * 1024 * 1024
private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"

internal class YuketangClient(private val context: Context) {
    @Volatile
    var server: YuketangServer = YuketangServer.CHANGJIANG
        private set

    private val cookies = ConcurrentHashMap<String, String>()
    private val fontCache = ConcurrentHashMap<String, Map<Char, Char>>()
    private val fontDecoder by lazy { YuketangFontDecoder.fromAssets(context) }

    fun setServer(next: YuketangServer) {
        if (server != next) {
            server = next
            cookies.clear()
        }
    }

    fun clearSession() {
        cookies.clear()
    }

    fun applyCookieHeader(targetServer: YuketangServer, cookieHeader: String) {
        server = targetServer
        cookies.clear()
        for (part in cookieHeader.split(';')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val name = part.substring(0, eq).trim()
            val value = part.substring(eq + 1).trim()
            if (name.isNotEmpty()) cookies[name] = value
        }
    }

    suspend fun requestQrLogin(targetServer: YuketangServer): YuketangQrLogin = withContext(Dispatchers.IO) {
        setServer(targetServer)
        val res = requestJson(
            url = "${server.baseUrl}/api/v3/user/login/pre-info",
            headers = mapOf("x-client" to "app", "xtua" to "client=app&tag=1.3.3&platform=Android")
        )
        if (res.intField("code") != 0) {
            throw YuketangException(res.stringField("msg") ?: "无法获取雨课堂登录二维码，请改用网页登录。")
        }
        val data = res["data"] as? JsonObject ?: throw YuketangException("雨课堂未返回二维码数据。")
        val token = data.stringField("token") ?: throw YuketangException("雨课堂未返回登录令牌。")
        val qrImage = data.stringField("qrImage") ?: throw YuketangException("雨课堂未返回二维码图片。")
        val bytes = runCatching { downloadBytes(qrImage, withAuth = false).first }.getOrNull()
        YuketangQrLogin(token, qrImage, bytes)
    }

    suspend fun pollQrLogin(token: String): Boolean = withContext(Dispatchers.IO) {
        val body = """{"token":"${token.replace("\"", "")}"}"""
        val res = requestJson(
            url = "${server.baseUrl}/api/v3/user/login",
            method = Connection.Method.POST,
            jsonBody = body,
            headers = mapOf("x-client" to "app", "xtua" to "client=app&tag=1.3.3&platform=Android"),
            timeoutMs = 35_000
        )
        res.intField("code") == 0
    }

    suspend fun courses(): List<YuketangCourse> = withContext(Dispatchers.IO) {
        val webList = runCatching {
            val res = requestJson("${server.baseUrl}/v2/api/web/courses/list?identity=2")
            if (res.intField("errcode") == 0) parseWebCourses(res) else null
        }.getOrNull()
        if (webList != null) return@withContext webList

        val meta = requestJson("${server.baseUrl}/v/course_meta/learning_list/")
        val data = meta["data"] as? JsonArray
            ?: throw YuketangException("雨课堂登录已失效或无法读取课程列表，请重新登录。")
        data.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val classroomId = obj.stringField("classroom_id") ?: return@mapNotNull null
            val courseId = obj.stringField("course_id") ?: classroomId
            val title = obj.stringField("course_name") ?: return@mapNotNull null
            val teacher = (obj["teacher"] as? JsonObject)?.stringField("name").orEmpty()
            YuketangCourse(
                classroomId = classroomId,
                courseId = courseId,
                title = title,
                classroomName = obj.stringField("classroom_name").orEmpty(),
                teacher = teacher,
                school = "",
                universityId = obj.stringField("university_id").orEmpty()
            )
        }.distinctBy { it.classroomId }
    }

    private fun parseWebCourses(root: JsonObject): List<YuketangCourse> {
        val list = (root["data"] as? JsonObject)?.get("list") as? JsonArray ?: return emptyList()
        return list.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val classroomId = obj.stringField("classroom_id") ?: return@mapNotNull null
            val courseObj = obj["course"] as? JsonObject
            val title = courseObj?.stringField("name") ?: obj.stringField("name") ?: return@mapNotNull null
            val courseId = courseObj?.stringField("id") ?: classroomId
            val teacher = (obj["teacher"] as? JsonObject)?.stringField("name").orEmpty()
            val school = courseObj?.stringField("university_name").orEmpty()
            val uvId = courseObj?.stringField("university_id").orEmpty()
            YuketangCourse(
                classroomId = classroomId,
                courseId = courseId,
                title = title,
                classroomName = obj.stringField("name").orEmpty(),
                teacher = teacher,
                school = school,
                universityId = uvId
            )
        }.distinctBy { it.classroomId }
    }

    suspend fun homeworkCatalog(course: YuketangCourse): YuketangHomeworkCatalog = withContext(Dispatchers.IO) {
        val classroomRes = requestJson("${server.baseUrl}/v2/api/web/classrooms/${course.classroomId}?role=5")
        val classroomData = classroomRes["data"] as? JsonObject
            ?: throw YuketangException("无法读取《${course.title}》的班级信息。")
        val uvId = classroomData.stringField("uv_id") ?: course.universityId
        val courseSign = classroomData.stringField("course_sign").orEmpty()
        val extraHeaders = buildMap {
            if (uvId.isNotBlank()) put("university-id", uvId)
            put("classroom-id", course.classroomId)
        }

        val homeworks = if (courseSign.isNotBlank()) {
            val chapterRes = requestJson(
                "${server.baseUrl}/mooc-api/v1/lms/learn/course/chapter?cid=${course.classroomId}&sign=$courseSign&term=latest&uv_id=$uvId&classroom_id=${course.classroomId}",
                headers = extraHeaders
            )
            val scheduleRes = requestJson(
                "${server.baseUrl}/mooc-api/v1/lms/learn/course/schedule?cid=${course.classroomId}&sign=$courseSign&term=latest&uv_id=$uvId&classroom_id=${course.classroomId}",
                headers = extraHeaders
            )
            parseChapterHomeworks(chapterRes, scheduleRes)
        } else emptyList()

        val resolved = homeworks.ifEmpty {
            fallbackLogsHomeworks(course.classroomId, extraHeaders)
        }

        YuketangHomeworkCatalog(server, course, uvId, courseSign, resolved)
    }

    private fun parseChapterHomeworks(chapterRes: JsonObject, scheduleRes: JsonObject): List<YuketangHomework> {
        val chapters = (chapterRes["data"] as? JsonObject)?.get("course_chapter") as? JsonArray ?: return emptyList()
        val schedules = (scheduleRes["data"] as? JsonObject)?.get("leaf_schedules") as? JsonObject ?: JsonObject(emptyMap())
        val items = mutableListOf<YuketangHomework>()
        val seenLeafIds = HashSet<String>()

        fun addLeaf(leaf: JsonObject, chapterId: String, chapterTitle: String, sectionTitle: String) {
            if (leaf.intField("leaf_type") != 6) return
            val leafId = leaf.stringField("id") ?: return
            if (!seenLeafIds.add(leafId)) return
            val title = leaf.stringField("name") ?: leaf.stringField("title") ?: "作业 $leafId"
            val status = parseLeafSchedule(schedules[leafId])
            items += YuketangHomework(
                leafId = leafId,
                chapterId = chapterId,
                chapterTitle = chapterTitle,
                sectionTitle = sectionTitle,
                title = title,
                doneCount = status.first,
                totalCount = status.second,
                completed = status.third,
                leafTypeId = leaf.stringField("leaf_type_id")
            )
        }

        val sortedChapters = chapters.filterIsInstance<JsonObject>()
            .sortedBy { it.intField("order") ?: Int.MAX_VALUE }
        for (ch in sortedChapters) {
            val chId = ch.stringField("id") ?: "unknown"
            val chName = ch.stringField("name") ?: "未分类"
            val sectionLeafList = ch["section_leaf_list"] as? JsonArray ?: continue
            for (secEl in sectionLeafList) {
                val sec = secEl as? JsonObject ?: continue
                if (sec.intField("leaf_type") == 6) {
                    addLeaf(sec, chId, chName, "")
                }
                val secName = sec.stringField("name").orEmpty()
                val leaves = sec["leaf_list"] as? JsonArray ?: continue
                for (leafEl in leaves) {
                    val leaf = leafEl as? JsonObject ?: continue
                    addLeaf(leaf, chId, chName, secName)
                }
            }
        }
        return items
    }

    private suspend fun fallbackLogsHomeworks(
        classroomId: String,
        extraHeaders: Map<String, String>
    ): List<YuketangHomework> {
        val logs = runCatching {
            requestJson(
                "${server.baseUrl}/v2/api/web/logs/learn/$classroomId?actype=15&page=0&offset=50&sort=-1",
                headers = extraHeaders
            )
        }.getOrNull() ?: return emptyList()
        val activities = (logs["data"] as? JsonObject)?.get("activities") as? JsonArray ?: return emptyList()
        val mooc = activities.filterIsInstance<JsonObject>().firstOrNull { it.intField("type") == 15 } ?: return emptyList()
        val coursewareId = mooc.stringField("courseware_id") ?: return emptyList()
        val skuId = (mooc["content"] as? JsonObject)?.stringField("sku_id") ?: return emptyList()

        val pubNews = runCatching {
            requestJson("${server.baseUrl}/c27/online_courseware/xty/kls/pub_news/$coursewareId/", headers = extraHeaders)
        }.getOrNull() ?: return emptyList()
        val scoreDetail = runCatching {
            requestJson("${server.baseUrl}/c27/online_courseware/schedule/score_detail/single/$skuId/0/", headers = extraHeaders)
        }.getOrNull()
        val scoreMap = ((scoreDetail?.get("data") as? JsonObject)?.get("leaf_level_infos") as? JsonArray)
            ?.filterIsInstance<JsonObject>()
            ?.mapNotNull { info -> info.stringField("id")?.let { it to info } }
            ?.toMap().orEmpty()

        val contentInfo = (pubNews["data"] as? JsonObject)?.get("content_info") as? JsonArray ?: return emptyList()
        val items = mutableListOf<YuketangHomework>()
        val seen = HashSet<String>()

        fun scan(list: JsonArray?, chId: String, chName: String, secName: String) {
            if (list == null) return
            for (el in list) {
                val obj = el as? JsonObject ?: continue
                if (obj.intField("leaf_type") == 6) {
                    val leafId = obj.stringField("id") ?: continue
                    if (!seen.add(leafId)) continue
                    val score = scoreMap[leafId]
                    val sched = (score?.get("schedule") as? JsonPrimitive)?.doubleOrNull ?: 0.0
                    items += YuketangHomework(
                        leafId = leafId,
                        chapterId = chId,
                        chapterTitle = chName,
                        sectionTitle = secName,
                        title = obj.stringField("title") ?: obj.stringField("name") ?: "作业 $leafId",
                        doneCount = if (sched >= 1.0) 1 else 0,
                        totalCount = 1,
                        completed = sched >= 1.0,
                        leafTypeId = score?.stringField("leaf_type_id")
                    )
                }
                scan(obj["leaf_list"] as? JsonArray, chId, chName, obj.stringField("name") ?: secName)
                scan(obj["section_list"] as? JsonArray, chId, chName, obj.stringField("name") ?: secName)
            }
        }

        for (chEl in contentInfo) {
            val ch = chEl as? JsonObject ?: continue
            val chId = ch.stringField("id") ?: "unknown"
            val chName = ch.stringField("name") ?: "未分类"
            scan(ch["leaf_list"] as? JsonArray, chId, chName, "")
            scan(ch["section_list"] as? JsonArray, chId, chName, "")
        }
        return items
    }

    private fun parseLeafSchedule(el: JsonElement?): Triple<Int, Int, Boolean> = when (el) {
        is JsonPrimitive -> {
            val v = el.doubleOrNull ?: 0.0
            if (v >= 1.0) Triple(1, 1, true) else Triple(0, 0, false)
        }
        is JsonObject -> {
            val done = el.intField("done") ?: 0
            val total = el.intField("total") ?: 0
            Triple(done, total, total > 0 && done >= total)
        }
        else -> Triple(0, 0, false)
    }

    suspend fun downloadHomeworks(
        catalog: YuketangHomeworkCatalog,
        selectedLeafIds: Set<String>,
        onProgress: (YuketangProgress) -> Unit
    ): YuketangBank = withContext(Dispatchers.IO) {
        // Strictly restrict import to completed homeworks within the user's chosen scope.
        val targets = catalog.homeworks.filter { it.completed && it.leafId in selectedLeafIds }
        if (targets.isEmpty()) {
            throw YuketangException("请至少勾选一份已完成的作业。")
        }

        val course = catalog.course
        val localCourseId = "ykt:${catalog.server.id}:${course.classroomId}"
        val localCourse = Course(localCourseId, course.title)
        val extraHeaders = buildMap {
            if (catalog.uvId.isNotBlank()) put("university-id", catalog.uvId)
            put("classroom-id", course.classroomId)
        }

        val chapterMap = LinkedHashMap<String, Chapter>()
        val rawQuestions = LinkedHashMap<String, Question>()
        var skippedHomeworks = 0
        var skippedQuestions = 0

        for ((index, hw) in targets.withIndex()) {
            coroutineContext.ensureActive()
            onProgress(
                YuketangProgress(
                    stage = "正在读取第 ${index + 1}/${targets.size} 份作业",
                    detail = "${hw.title}\n已识别 ${rawQuestions.size} 道题",
                    fraction = index.toFloat() / targets.size
                )
            )
            val exerciseId = hw.leafTypeId ?: run {
                val info = requestJson(
                    "${server.baseUrl}/mooc-api/v1/lms/learn/leaf_info/${course.classroomId}/${hw.leafId}/?term=latest&uv_id=${catalog.uvId}",
                    headers = extraHeaders
                )
                ((info["data"] as? JsonObject)?.get("content_info") as? JsonObject)?.stringField("leaf_type_id")
            }
            if (exerciseId.isNullOrBlank()) {
                skippedHomeworks++
                continue
            }

            val exRes = requestJson(
                "${server.baseUrl}/mooc-api/v1/lms/exercise/get_exercise_list/$exerciseId/?term=latest&uv_id=${catalog.uvId}",
                headers = extraHeaders
            )
            val exData = exRes["data"] as? JsonObject
            val problems = exData?.get("problems") as? JsonArray
            if (problems == null || problems.isEmpty()) {
                skippedHomeworks++
                continue
            }

            val fontUrl = exData.stringField("font")
            val fontMap = if (fontUrl != null) loadFontMap(fontUrl) else emptyMap()

            val useHomeworkAsChapter = hw.chapterTitle.isBlank() || hw.chapterTitle == "未分类教学活动"
            val chapterKey = if (useHomeworkAsChapter) "$localCourseId:hw:${hw.leafId}" else "$localCourseId:ch:${hw.chapterId}"
            val chapterTitle = if (useHomeworkAsChapter) hw.title else hw.chapterTitle

            val parsed = parseYuketangExerciseProblems(
                problems = problems,
                courseId = localCourseId,
                chapterId = chapterKey,
                leafId = hw.leafId,
                fontMap = fontMap,
                baseUrl = server.baseUrl
            )
            skippedQuestions += parsed.skipped
            if (parsed.questions.isEmpty()) {
                skippedHomeworks++
                continue
            }
            chapterMap.putIfAbsent(chapterKey, Chapter(chapterKey, localCourseId, chapterTitle, chapterMap.size))
            for (q in parsed.questions) {
                rawQuestions.putIfAbsent(q.id, q)
            }
        }

        if (rawQuestions.isEmpty()) {
            throw YuketangException("所选已完成作业中没有可导入且已公开答案的题目。")
        }

        // Download & embed remote images as offline base64 data URIs so exported JSON stays self-contained.
        val imageUrls = LinkedHashSet<String>()
        for (q in rawQuestions.values) {
            q.images.filterTo(imageUrls) { it.startsWith("http", true) }
            q.referenceAnswerImages.filterTo(imageUrls) { it.startsWith("http", true) }
            q.explanationImages.filterTo(imageUrls) { it.startsWith("http", true) }
            for (opt in q.options) {
                opt.images.filterTo(imageUrls) { it.startsWith("http", true) }
            }
        }

        val embeddedImages = HashMap<String, String>(imageUrls.size)
        if (imageUrls.isNotEmpty()) {
            val urlList = imageUrls.toList()
            for ((i, url) in urlList.withIndex()) {
                coroutineContext.ensureActive()
                onProgress(
                    YuketangProgress(
                        stage = "正在离线保存题目图片（${i + 1}/${urlList.size}）",
                        detail = "已获取 ${rawQuestions.size} 道题，正在内嵌图片到题库",
                        fraction = (i + 1).toFloat() / urlList.size
                    )
                )
                val dataUri = runCatching {
                    val (bytes, contentType) = downloadBytes(url, withAuth = false)
                    encodeImageBytesToDataUri(bytes, contentType)
                }.getOrNull()
                if (dataUri != null) embeddedImages[url] = dataUri
            }
        }

        fun mapImages(list: List<String>) = list.map { embeddedImages[it] ?: it }

        val finalChapters = chapterMap.values.toList()
        val grouped = rawQuestions.values.groupBy { it.chapterId }
        val finalQuestions = finalChapters.flatMap { ch ->
            grouped[ch.id].orEmpty().mapIndexed { pos, q ->
                q.copy(
                    position = pos,
                    images = mapImages(q.images),
                    referenceAnswerImages = mapImages(q.referenceAnswerImages),
                    explanationImages = mapImages(q.explanationImages),
                    options = q.options.map { opt -> opt.copy(images = mapImages(opt.images)) }
                )
            }
        }

        val notice = buildList {
            add("已读取 ${targets.size} 份已完成作业，获取 ${finalQuestions.size} 道题")
            if (imageUrls.isNotEmpty()) add("内嵌 ${embeddedImages.size}/${imageUrls.size} 张图片")
        }.joinToString("，")

        onProgress(YuketangProgress("已完成作业读取", "共获取 ${finalQuestions.size} 道题", 1f))
        YuketangBank(
            file = TransferFile(
                schemaVersion = 1,
                kind = FileKind.QUESTION_BANK,
                courses = listOf(localCourse),
                chapters = finalChapters.mapIndexed { idx, ch -> ch.copy(position = idx) },
                questions = finalQuestions
            ),
            skippedHomeworks = skippedHomeworks,
            skippedQuestions = skippedQuestions,
            notice = notice
        )
    }

    private suspend fun loadFontMap(fontUrl: String): Map<Char, Char> {
        fontCache[fontUrl]?.let { return it }
        val (bytes, _) = downloadBytes(fontUrl, withAuth = false)
        val map = fontDecoder.parseFontMap(bytes)
        if (map.isNotEmpty()) fontCache[fontUrl] = map
        return map
    }

    private suspend fun requestJson(
        url: String,
        method: Connection.Method = Connection.Method.GET,
        jsonBody: String? = null,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 15_000
    ): JsonObject {
        val response = try {
            runInterruptible {
                val conn = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .timeout(timeoutMs)
                    .maxBodySize(MAX_YKT_RESPONSE_BYTES)
                    .ignoreContentType(true)
                    .ignoreHttpErrors(false)
                    .method(method)
                    .header("Accept", "application/json, text/plain, */*")
                    .header("xtbz", "ykt")
                    .header("Referer", "${server.baseUrl}/v2/web/index")
                val csrf = cookies["csrftoken"]
                if (!csrf.isNullOrBlank()) conn.header("x-csrftoken", csrf)
                if (cookies.isNotEmpty()) {
                    conn.header("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
                }
                for ((k, v) in headers) {
                    conn.header(k, v)
                }
                if (jsonBody != null) {
                    conn.header("Content-Type", "application/json; charset=utf-8")
                    conn.requestBody(jsonBody)
                }
                conn.execute()
            }
        } catch (e: HttpStatusException) {
            val msg = when (e.statusCode) {
                401, 403 -> "雨课堂登录已失效或无权限访问，请重新登录。"
                else -> "雨课堂请求失败（HTTP ${e.statusCode}），请稍后重试。"
            }
            throw YuketangException(msg, e.statusCode)
        } catch (_: IOException) {
            throw YuketangException("无法连接雨课堂，请检查网络后重试。")
        }

        for ((name, value) in response.cookies()) {
            if (name.isNotBlank()) cookies[name] = value
        }
        return (runCatching { Json.parseToJsonElement(response.body()) }.getOrNull() as? JsonObject)
            ?: throw YuketangException("雨课堂返回了无法识别的响应，请确认登录状态。")
    }

    private suspend fun downloadBytes(url: String, withAuth: Boolean): Pair<ByteArray, String?> {
        val response = try {
            runInterruptible {
                val conn = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .timeout(20_000)
                    .maxBodySize(MAX_YKT_RESPONSE_BYTES)
                    .ignoreContentType(true)
                if (withAuth && cookies.isNotEmpty()) {
                    conn.header("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
                }
                conn.execute()
            }
        } catch (_: IOException) {
            throw YuketangException("下载雨课堂资源失败，请检查网络。")
        }
        return response.bodyAsBytes() to response.contentType()
    }
}
