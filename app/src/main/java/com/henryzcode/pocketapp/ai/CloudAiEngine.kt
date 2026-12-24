package com.henryzcode.pocketapp.ai

import android.content.Context
import android.util.Base64
import com.henryzcode.pocketapp.config.AppConfig
import com.henryzcode.pocketapp.memory.ChatEntry
import com.henryzcode.pocketapp.tools.CanvasPainter
import com.henryzcode.pocketapp.tools.PhoneToolExecutor
import com.henryzcode.pocketapp.tools.RenderedArtwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class LlmTurnResult(
    val replyText: String,
    val toolsUsed: List<String> = emptyList()
)

private data class LlmEndpoint(
    val provider: String, // "volcengine", "gemini", "openai"
    val url: String,
    val apiKey: String,
    val model: String
) {
    val key: String get() = "$provider:$model"
    val isGemini: Boolean get() = provider == "gemini"
}

class CloudAiEngine(
    private val context: Context,
    private val toolExecutor: PhoneToolExecutor
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val systemTts = SystemTtsSynthesizer(context)
    private val endpointCooldownUntilMs = ConcurrentHashMap<String, Long>()
    @Volatile
    private var lastLlmCallMs: Long = 0L

    fun shutdown() {
        systemTts.shutdown()
    }

    // ==================== 1. Speech-to-Text (STT) ====================

    suspend fun transcribe(pcm16Mono: ByteArray, sampleRate: Int, cfg: AppConfig): Result<String> =
        withContext(Dispatchers.IO) {
            val wav = AudioHelper.wrapPcmAsWav(pcm16Mono, sampleRate)
            val useVolc = when (cfg.sttProvider) {
                "volcengine" -> true
                "groq", "openai" -> false
                else -> cfg.hasVolcSpeech()
            }
            if (useVolc && cfg.hasVolcSpeech()) {
                var r = transcribeVolcengine(wav, cfg)
                if (r.isSuccess) return@withContext r
                if (r.exceptionOrNull()?.message?.let { it.contains("429") || it.contains("503") } == true) {
                    delay(1000)
                    r = transcribeVolcengine(wav, cfg)
                    if (r.isSuccess) return@withContext r
                }
                if (cfg.hasGroq() || cfg.hasOpenAi()) {
                    val alt = transcribeWhisper(wav, cfg)
                    if (alt.isSuccess) return@withContext alt
                }
                return@withContext r
            }
            if (cfg.hasGroq() || cfg.hasOpenAi()) {
                var r = transcribeWhisper(wav, cfg)
                if (r.isSuccess) return@withContext r
                if (r.exceptionOrNull()?.message?.let { it.contains("429") || it.contains("503") } == true) {
                    delay(1200)
                    r = transcribeWhisper(wav, cfg)
                    if (r.isSuccess) return@withContext r
                }
                if (cfg.hasVolcSpeech()) {
                    val alt = transcribeVolcengine(wav, cfg)
                    if (alt.isSuccess) return@withContext alt
                }
                return@withContext r
            }
            Result.failure(IllegalStateException("请先在手机 App 设置页配置火山引擎、Groq 或 OpenAI STT 密钥"))
        }

    private fun transcribeVolcengine(wav: ByteArray, cfg: AppConfig): Result<String> {
        return try {
            val b64 = Base64.encodeToString(wav, Base64.NO_WRAP)
            val body = JSONObject().apply {
                put("user", JSONObject().put("uid", "pocketapp_android"))
                put("audio", JSONObject().put("data", b64))
                put("request", JSONObject().apply {
                    put("model_name", "bigmodel")
                    put("enable_itn", true)
                    put("enable_punc", true)
                })
            }
            val req = Request.Builder()
                .url(cfg.volcSttUrl)
                .header("Content-Type", "application/json")
                .header("X-Api-App-Key", cfg.volcAppId)
                .header("X-Api-Access-Key", cfg.volcAccessToken)
                .header("X-Api-Resource-Id", cfg.volcSttResourceId)
                .header("X-Api-Request-Id", UUID.randomUUID().toString())
                .header("X-Api-Sequence", "-1")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()

            http.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                val apiCode = resp.header("X-Api-Status-Code")
                if (!resp.isSuccessful || (apiCode != null && apiCode != "20000000")) {
                    return Result.failure(RuntimeException("火山 STT 失败 (${resp.code}/$apiCode)"))
                }
                val root = JSONObject(text)
                val transcript = root.optJSONObject("result")?.optString("text").orEmpty().trim()
                Result.success(transcript)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun transcribeWhisper(wav: ByteArray, cfg: AppConfig): Result<String> {
        return try {
            val useGroq = cfg.sttProvider == "groq" || (cfg.sttProvider == "auto" && cfg.hasGroq())
            val url = if (useGroq) cfg.groqSttUrl else "${cfg.openaiBaseUrl.trimEnd('/')}/audio/transcriptions"
            val key = if (useGroq) cfg.groqApiKey else cfg.openaiApiKey
            val model = if (useGroq) cfg.groqSttModel else "whisper-1"

            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("model", model)
                .addFormDataPart("language", "zh")
                .addFormDataPart("file", "speech.wav", wav.toRequestBody("audio/wav".toMediaType()))
                .build()

            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $key")
                .post(multipart)
                .build()

            http.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return Result.failure(RuntimeException("STT 失败 HTTP ${resp.code}"))
                }
                val transcript = JSONObject(text).optString("text").trim()
                Result.success(transcript)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ==================== 2. LLM + Native Tool-Calling Loop ====================

    suspend fun chatWithTools(
        userText: String,
        history: List<ChatEntry>,
        cfg: AppConfig,
        onToolEvent: suspend (tool: String, status: String, statusLabel: String, spoken: String, artwork: RenderedArtwork?) -> Unit
    ): Result<LlmTurnResult> = withContext(Dispatchers.IO) {
        if (resolveLlmCandidates(cfg).isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("请先在手机 App 设置页配置火山方舟 / Gemini / OpenAI 密钥")
            )
        }

        toolExecutor.resetTurnState()
        toolExecutor.cloudImageGenerator = { prompt, title ->
            generateCloudImage(prompt, title, cfg)
        }
        toolExecutor.visualScreenAnalyzer = { b64, w, h, q ->
            analyzeScreenScreenshot(b64, w, h, q, cfg)
        }

        val (msgList, currentUserMsg, olderSummary) = buildInitialMessages(cfg.systemPrompt, history, userText)
        val collapsedSteps = mutableListOf<String>()

        val tools = toolExecutor.toolDefinitionsJson()
        val toolsUsed = mutableListOf<String>()
        val uiNavTools = setOf(
            "open_app", "get_screen_elements", "look_at_screen",
            "click_element", "click_xy", "swipe_screen", "input_text", "press_navigation"
        )
        var usedUiNav = false
        var lastToolFailed = false
        var nudgeCount = 0

        try {
            for (round in 0 until 24) {
                compactMessagesForRound(
                    msgList = msgList,
                    baseSystemPrompt = cfg.systemPrompt,
                    olderHistorySummary = olderSummary,
                    currentUserMsg = currentUserMsg,
                    collapsedSteps = collapsedSteps,
                    round = round
                )
                val messagesJson = JSONArray().apply { msgList.forEach { put(it) } }
                val candidates = resolveLlmCandidates(cfg)
                if (round > 0) {
                    val paceMs = if (candidates.firstOrNull()?.isGemini == true) 950L else 450L
                    val elapsed = System.currentTimeMillis() - lastLlmCallMs
                    if (elapsed in 0 until paceMs) {
                        delay(paceMs - elapsed)
                    }
                }

                val respResult = callLlmWithFailover(
                    messages = messagesJson,
                    tools = tools,
                    candidates = candidates,
                    onStatus = { note ->
                        onToolEvent("llm_retry", "running", note, "", null)
                    }
                )
                val respJson = respResult.getOrElse { err ->
                    return@withContext Result.failure(err)
                }

                val choice = respJson.optJSONArray("choices")?.optJSONObject(0)
                    ?: return@withContext Result.failure(RuntimeException("LLM 返回为空"))
                val msg = choice.optJSONObject("message")
                    ?: return@withContext Result.failure(RuntimeException("LLM 缺少 message"))

                val toolCalls = msg.optJSONArray("tool_calls")
                if (toolCalls != null && toolCalls.length() > 0) {
                    msgList.add(msg)
                    for (i in 0 until toolCalls.length()) {
                        val tc = toolCalls.getJSONObject(i)
                        val callId = tc.optString("id", "call_$i")
                        val fn = tc.getJSONObject("function")
                        val fnName = fn.optString("name")
                        val fnArgs = fn.optString("arguments", "{}")

                        if (fnName in uiNavTools) usedUiNav = true

                        val label = toolExecutor.statusBarLabel(fnName, fnArgs)
                        val spoken = toolExecutor.extractSpokenNarration(fnName, fnArgs)
                        val isSlowArt = (fnName == "draw_image" || fnName == "draw_canvas")
                        onToolEvent(fnName, "running", label, if (isSlowArt) spoken else "", null)
                        val result = toolExecutor.execute(fnName, fnArgs)
                        lastToolFailed = !result.ok
                        toolsUsed.add("$fnName: ${result.summary}")
                        onToolEvent(
                            fnName,
                            if (result.ok) "done" else "error",
                            result.summary,
                            if (!isSlowArt && result.ok) spoken else "",
                            result.artwork
                        )

                        msgList.add(JSONObject().apply {
                            put("role", "tool")
                            put("tool_call_id", callId)
                            put("name", fnName)
                            put("content", result.payloadJson)
                        })
                    }
                    continue
                }

                val reply = msg.optString("content").trim()
                if (reply.isNotEmpty()) {
                    // Persistence guard: don't let Xiaozhi quit halfway just because one button wasn't found!
                    if (usedUiNav && nudgeCount < 2 && round < 20 && isPrematureQuitReply(reply, lastToolFailed)) {
                        nudgeCount++
                        msgList.add(msg)
                        msgList.add(
                            JSONObject().put("role", "user").put(
                                "content",
                                "任务还没真正做完，不要因为一次找不到按键就停止！立刻换办法坚持做到底：" +
                                    "1) 试试 swipe_screen 上下滑动找被遮挡的内容；" +
                                    "2) 调用 look_at_screen 截屏看图，识别无文字图标或图片按钮的准确坐标后用 click_xy 点击；" +
                                    "3) 重新 get_screen_elements 看看有没有同义词、d=\"icon\" 图标或其它菜单入口；" +
                                    "4) 必要时按 back 返回换一条路径。继续执行直到完成！"
                            )
                        )
                        continue
                    }
                    return@withContext Result.success(LlmTurnResult(reply, toolsUsed))
                }
            }
            Result.success(LlmTurnResult("已经尝试多步操作但暂未彻底完成，请告诉我当前界面或继续指挥。", toolsUsed))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Calls LLM with automatic retry/backoff on transient 429/500/502/503/504 & network glitches,
     * plus seamless failover to fallback Gemini models (e.g. 2.5-flash-lite) and backup providers.
     */
    private suspend fun callLlmWithFailover(
        messages: JSONArray,
        tools: JSONArray,
        candidates: List<LlmEndpoint>,
        onStatus: suspend (String) -> Unit
    ): Result<JSONObject> {
        var lastErr = "无可用大模型通道"
        val multiCandidate = candidates.size > 1

        for ((idx, ep) in candidates.withIndex()) {
            val attempts = if (multiCandidate) 2 else 3
            val safeMsgs = sanitizeMessagesForEndpoint(messages, ep.isGemini)

            for (attempt in 0 until attempts) {
                lastLlmCallMs = System.currentTimeMillis()
                try {
                    val payload = JSONObject().apply {
                        put("model", ep.model)
                        put("messages", safeMsgs)
                        put("tools", tools)
                        put("tool_choice", "auto")
                        put("temperature", 0.7)
                    }
                    val req = Request.Builder()
                        .url(ep.url)
                        .header("Authorization", "Bearer ${ep.apiKey}")
                        .header("Content-Type", "application/json")
                        .post(payload.toString().toRequestBody("application/json".toMediaType()))
                        .build()

                    val outcome = http.newCall(req).execute().use { resp ->
                        val bodyStr = resp.body?.string().orEmpty()
                        val retryAfterSec = resp.header("Retry-After")?.trim()?.toLongOrNull()
                        Triple(resp.code, bodyStr, retryAfterSec)
                    }
                    val (code, bodyStr, retryAfterSec) = outcome

                    if (code in 200..299) {
                        endpointCooldownUntilMs.remove(ep.key)
                        return Result.success(JSONObject(bodyStr))
                    }

                    lastErr = "LLM HTTP $code (${ep.model}): ${bodyStr.take(120)}"
                    val isRateLimit = (code == 429)
                    val isServerBusy = (code == 500 || code == 502 || code == 503 || code == 504)

                    if (isRateLimit || isServerBusy) {
                        if (attempt + 1 < attempts) {
                            val waitMs = when {
                                retryAfterSec != null -> (retryAfterSec * 1000L).coerceIn(1200L, 7000L)
                                isRateLimit -> 1800L * (attempt + 1)
                                else -> 1200L * (attempt + 1)
                            }
                            onStatus(if (isRateLimit) "触发限流(429)，等待重试..." else "模型繁忙($code)，自动重试...")
                            delay(waitMs)
                            continue
                        }
                        // Cooldown this overloaded/rate-limited endpoint and fail over to next candidate
                        val cooldownMs = if (isRateLimit) 45_000L else 20_000L
                        endpointCooldownUntilMs[ep.key] = System.currentTimeMillis() + cooldownMs
                        if (idx + 1 < candidates.size) {
                            onStatus("主模型繁忙($code)，自动切换备用模型...")
                        }
                        break
                    }

                    // Non-retriable 4xx (e.g. model unavailable 404 on a fallback): cooldown & try next
                    if (idx + 1 < candidates.size) {
                        endpointCooldownUntilMs[ep.key] = System.currentTimeMillis() + 300_000L
                        break
                    }
                    return Result.failure(RuntimeException(lastErr))
                } catch (e: IOException) {
                    lastErr = "网络波动 (${ep.model}): ${e.message ?: "连接中断"}"
                    if (attempt + 1 < attempts) {
                        onStatus("网络波动，自动重试...")
                        delay(1200L)
                    } else if (idx + 1 < candidates.size) {
                        onStatus("切换备用通道继续...")
                    }
                } catch (e: Exception) {
                    lastErr = e.message ?: "LLM 调用异常"
                    if (idx + 1 >= candidates.size) return Result.failure(e)
                    break
                }
            }
        }
        return Result.failure(RuntimeException(lastErr))
    }

    /** Strips Gemini-specific fields (like extra_content) before failing over to Volcengine/OpenAI mid-turn. */
    private fun sanitizeMessagesForEndpoint(messages: JSONArray, isGemini: Boolean): JSONArray {
        if (isGemini) return messages
        val out = JSONArray()
        for (i in 0 until messages.length()) {
            val orig = messages.optJSONObject(i) ?: continue
            val role = orig.optString("role")
            if (role == "assistant") {
                val clean = JSONObject().put("role", "assistant")
                if (orig.has("content") && !orig.isNull("content")) {
                    clean.put("content", orig.opt("content"))
                } else {
                    clean.put("content", "")
                }
                orig.optJSONArray("tool_calls")?.let { clean.put("tool_calls", it) }
                out.put(clean)
            } else {
                out.put(orig)
            }
        }
        return out
    }

    /**
     * Builds compact initial conversation messages:
     * - Keeps the latest 2 turns verbatim (capped at 420 chars each so old essays don't explode TPM).
     * - Folds older turns (up to 6 turns) into a single terse summary appended to the system prompt.
     */
    private fun buildInitialMessages(
        baseSystemPrompt: String,
        history: List<ChatEntry>,
        userText: String
    ): Triple<MutableList<JSONObject>, JSONObject, String> {
        val recent = history.takeLast(4)
        val older = history.dropLast(recent.size).takeLast(12)
        val olderSummary = if (older.isNotEmpty()) {
            older.joinToString(" / ") { h ->
                val tag = if (h.role == "user") "U" else "A"
                val snippet = h.content.replace('\n', ' ').trim().take(65)
                "$tag:$snippet"
            }.take(650)
        } else {
            ""
        }

        val list = ArrayList<JSONObject>(recent.size + 2)
        val sysContent = if (olderSummary.isNotEmpty()) {
            "$baseSystemPrompt\n[较早对话摘要] $olderSummary"
        } else {
            baseSystemPrompt
        }
        list.add(JSONObject().put("role", "system").put("content", sysContent))

        for (h in recent) {
            val clean = h.content.trim().let { if (it.length > 420) it.take(410) + "…" else it }
            list.add(JSONObject().put("role", h.role).put("content", clean))
        }
        val currentUserMsg = JSONObject().put("role", "user").put("content", userText)
        list.add(currentUserMsg)
        return Triple(list, currentUserMsg, olderSummary)
    }

    /**
     * 4-layer automatic context compressor (drastically cuts TPM & latency during multi-step tasks):
     * 1. Sheds older chit-chat history once inside a multi-step tool loop (round >= 2).
     * 2. Keeps ONLY the latest 1 full `get_screen_elements` dump; collapses all older screens to 1 line.
     * 3. Compresses older tool outputs (strips retry hints, truncates old vision/app-list/notification payloads).
     * 4. Enforces a hard ~11.5K char budget by atomically evicting oldest (assistant+tools) rounds into a 1-line log.
     */
    private fun compactMessagesForRound(
        msgList: MutableList<JSONObject>,
        baseSystemPrompt: String,
        olderHistorySummary: String,
        currentUserMsg: JSONObject,
        collapsedSteps: MutableList<String>,
        round: Int
    ) {
        // 1. Shed older pre-turn chat history once actively operating tools (round >= 2)
        var userIdx = msgList.indexOfFirst { it === currentUserMsg }
        if (round >= 2 && userIdx > 1) {
            val canKeepLastPair = userIdx >= 3 &&
                msgList[userIdx - 2].optString("role") == "user" &&
                msgList[userIdx - 1].optString("role") == "assistant"
            val dropEnd = if (canKeepLastPair) userIdx - 2 else userIdx
            for (k in (dropEnd - 1) downTo 1) {
                msgList.removeAt(k)
            }
            userIdx = msgList.indexOfFirst { it === currentUserMsg }
            for (k in 1 until userIdx) {
                val c = msgList[k].optString("content")
                if (c.length > 160) msgList[k].put("content", c.take(150) + "…")
            }
        }

        // 2. Keep ONLY the latest 1 full screen dump; collapse all earlier screens to 1 line
        val screenIndices = ArrayList<Int>()
        for (i in msgList.indices) {
            val m = msgList[i]
            if (m.optString("role") == "tool" && m.optString("name") == "get_screen_elements") {
                screenIndices.add(i)
            }
        }
        for (k in 0 until (screenIndices.size - 1)) {
            val m = msgList[screenIndices[k]]
            val content = m.optString("content")
            if (content.length > 90) {
                val firstLine = content.lineSequence().firstOrNull().orEmpty().take(72)
                m.put("content", "$firstLine (旧屏已压缩)")
            }
        }

        // 3. Compress older non-screen tool outputs (keep latest 2 tool-call rounds intact)
        val assistantToolIndices = ArrayList<Int>()
        for (i in msgList.indices) {
            val m = msgList[i]
            if (m.optString("role") == "assistant" && (m.optJSONArray("tool_calls")?.length() ?: 0) > 0) {
                assistantToolIndices.add(i)
            }
        }
        val recentBoundary = if (assistantToolIndices.size >= 2) {
            assistantToolIndices[assistantToolIndices.size - 2]
        } else {
            -1
        }
        val compactActionTools = setOf(
            "click_element", "input_text", "open_app", "swipe_screen",
            "click_xy", "press_navigation", "wait_ms"
        )
        if (recentBoundary > 0) {
            for (i in 0 until recentBoundary) {
                val m = msgList[i]
                if (m.optString("role") != "tool") continue
                val toolName = m.optString("name")
                if (toolName == "get_screen_elements") continue
                val content = m.optString("content")
                if (toolName in compactActionTools && content.length > 60) {
                    val obj = runCatching { JSONObject(content) }.getOrNull()
                    if (obj != null) {
                        val ok = obj.optBoolean("ok", false)
                        val msg = obj.optString("message").ifBlank { obj.optString("error") }.take(44)
                        m.put("content", if (ok) "ok:$msg" else "err:$msg")
                    } else {
                        m.put("content", content.take(50) + "…")
                    }
                } else if (content.length > 130) {
                    m.put("content", content.replace('\n', ' ').take(95) + "…(已压缩)")
                }
            }
        }

        // 4. Hard total context char budget (~11.5K chars) via atomic round eviction
        fun totalChars(): Int {
            var sum = 0
            for (m in msgList) sum += m.toString().length
            return sum
        }

        val maxContextChars = 11_500
        var guard = 0
        while (totalChars() > maxContextChars && guard < 16) {
            guard++
            userIdx = msgList.indexOfFirst { it === currentUserMsg }
            // First drop all remaining pre-turn history cleanly (preserves system -> user alternation)
            if (userIdx > 1) {
                for (k in (userIdx - 1) downTo 1) {
                    msgList.removeAt(k)
                }
                continue
            }
            // Collect atomic (assistant_with_tool_calls + its following tool responses) groups after userIdx
            val groups = ArrayList<IntRange>()
            var p = userIdx + 1
            while (p < msgList.size) {
                val m = msgList[p]
                if (m.optString("role") == "assistant" && (m.optJSONArray("tool_calls")?.length() ?: 0) > 0) {
                    var end = p
                    while (end + 1 < msgList.size && msgList[end + 1].optString("role") == "tool") {
                        end++
                    }
                    groups.add(p..end)
                    p = end + 1
                } else {
                    p++
                }
            }
            // Always preserve at least the latest 2 tool rounds
            if (groups.size < 3) break
            val oldest = groups.first()
            val names = ArrayList<String>()
            val tcs = msgList[oldest.first].optJSONArray("tool_calls")
            if (tcs != null) {
                for (j in 0 until tcs.length()) {
                    val fn = tcs.optJSONObject(j)?.optJSONObject("function")?.optString("name").orEmpty()
                    if (fn.isNotEmpty() && fn != "get_screen_elements" && fn != "wait_ms") names.add(fn)
                }
            }
            if (names.isNotEmpty()) collapsedSteps.add(names.joinToString("+"))
            for (k in oldest.last downTo oldest.first) {
                msgList.removeAt(k)
            }
        }

        // Rebuild single system message at index 0 cleanly (never adds a second system message)
        val sysSb = StringBuilder(baseSystemPrompt)
        if (round < 2 && olderHistorySummary.isNotEmpty()) {
            sysSb.append("\n[较早对话摘要] ").append(olderHistorySummary)
        }
        if (collapsedSteps.isNotEmpty()) {
            sysSb.append("\n[较早已完成步骤] ").append(collapsedSteps.takeLast(12).joinToString(" -> "))
        }
        if (msgList.isNotEmpty()) {
            msgList[0].put("content", sysSb.toString())
        }
    }

    private fun isPrematureQuitReply(reply: String, lastToolFailed: Boolean): Boolean {
        val genuineBlockers = listOf(
            "密码", "支付", "付款", "转账", "验证码", "指纹", "人脸", "扫码",
            "请先登录", "请先开启无障碍", "没有新消息", "暂无新消息", "无新消息"
        )
        if (genuineBlockers.any { reply.contains(it) }) return false
        val quitSignals = listOf(
            "找不到", "未找到", "没找到", "没有找到", "无法找到",
            "请手动", "请自行", "你自己", "无法点击", "点击失败",
            "没能找到", "未发现", "无法定位", "没看到"
        )
        return lastToolFailed || quitSignals.any { reply.contains(it) }
    }

    // ==================== 2.3 On-Demand Multimodal Screen Vision (看图识屏) ====================

    suspend fun analyzeScreenScreenshot(
        base64Jpeg: String,
        screenW: Int,
        screenH: Int,
        question: String,
        cfg: AppConfig
    ): String = withContext(Dispatchers.IO) {
        val candidates = resolveLlmCandidates(cfg)

        val prompt =
            "这是手机当前实时截屏，真实屏幕分辨率为 ${screenW}x${screenH}（左上角为 0,0，右下角为 ${screenW},${screenH}）。\n" +
                "请针对以下需求精准分析：$question\n" +
                "要求：1) 用1句话说清当前是什么页面；" +
                "2) 重点标出目标按钮、无文字图标或主要导航入口的位置，并直接换算成真实像素坐标 (x,y)；" +
                "3) 总字数控制在180字内，纯文本不带Markdown。"

        val userContent = JSONArray().apply {
            put(JSONObject().put("type", "text").put("text", prompt))
            put(
                JSONObject().put("type", "image_url").put(
                    "image_url",
                    JSONObject().put("url", "data:image/jpeg;base64,$base64Jpeg")
                )
            )
        }

        for (ep in candidates) {
            try {
                val payload = JSONObject().apply {
                    put("model", ep.model)
                    put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", userContent)))
                    put("temperature", 0.2)
                    put("max_tokens", 320)
                }
                val req = Request.Builder()
                    .url(ep.url)
                    .header("Authorization", "Bearer ${ep.apiKey}")
                    .header("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (resp.code == 429 || resp.code == 503) {
                        endpointCooldownUntilMs[ep.key] = System.currentTimeMillis() + 20_000L
                        return@use
                    }
                    if (!resp.isSuccessful) return@use
                    val root = JSONObject(resp.body?.string().orEmpty())
                    val text = root.optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optString("content")
                        .orEmpty()
                        .trim()
                    if (text.isNotEmpty()) return@withContext text
                }
            } catch (_: Exception) {
                // Try next vision-capable provider
            }
        }
        "ERROR:当前配置的文字模型不支持看图或暂不可用（可在设置页切换支持视觉的模型，如 doubao-seed-1-6 或配置 Gemini Key）。请继续用 get_screen_elements、滑动和 d=\"icon\" 按钮完成操作。"
    }

    // ==================== 2.5 Cloud AI Image Generation (画画) ====================

    suspend fun generateCloudImage(prompt: String, title: String, cfg: AppConfig): RenderedArtwork? =
        withContext(Dispatchers.IO) {
            if (cfg.volcLlmApiKey.isNotBlank() && cfg.volcImageModel.isNotBlank()) {
                generateOpenAiStyleImage(
                    url = "https://ark.cn-beijing.volces.com/api/v3/images/generations",
                    apiKey = cfg.volcLlmApiKey,
                    model = cfg.volcImageModel,
                    prompt = prompt,
                    title = title
                )?.let { return@withContext it }
            }
            if (cfg.hasGemini()) {
                generateGeminiImage(prompt, title, cfg)?.let { return@withContext it }
            }
            if (cfg.hasOpenAi() && cfg.openaiImageModel.isNotBlank()) {
                generateOpenAiStyleImage(
                    url = "${cfg.openaiBaseUrl.trimEnd('/')}/images/generations",
                    apiKey = cfg.openaiApiKey,
                    model = cfg.openaiImageModel,
                    prompt = prompt,
                    title = title
                )?.let { return@withContext it }
            }
            null
        }

    private fun generateOpenAiStyleImage(
        url: String,
        apiKey: String,
        model: String,
        prompt: String,
        title: String
    ): RenderedArtwork? {
        return try {
            val body = JSONObject().apply {
                put("model", model)
                put("prompt", prompt)
                put("size", "1024x1024")
                put("response_format", "b64_json")
            }
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val root = JSONObject(resp.body?.string().orEmpty())
                val first = root.optJSONArray("data")?.optJSONObject(0) ?: return null
                val b64 = first.optString("b64_json")
                val rawBytes = if (b64.isNotEmpty()) {
                    Base64.decode(b64, Base64.DEFAULT)
                } else {
                    val imgUrl = first.optString("url")
                    if (imgUrl.isBlank()) return null
                    http.newCall(Request.Builder().url(imgUrl).get().build()).execute().use { r ->
                        if (r.isSuccessful) r.body?.bytes() else null
                    }
                } ?: return null
                CanvasPainter.decodeImageBytesAndSave(context, rawBytes, title)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun generateGeminiImage(prompt: String, title: String, cfg: AppConfig): RenderedArtwork? {
        return try {
            val url =
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash-preview-image-generation:generateContent?key=${cfg.geminiApiKey}"
            val body = JSONObject().apply {
                put("contents", JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                ))
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
                })
            }
            val req = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val root = JSONObject(resp.body?.string().orEmpty())
                val parts = root.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts") ?: return null
                for (i in 0 until parts.length()) {
                    val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                    val b64 = inline.optString("data")
                    if (b64.isNotEmpty()) {
                        val bytes = Base64.decode(b64, Base64.DEFAULT)
                        return CanvasPainter.decodeImageBytesAndSave(context, bytes, title)
                    }
                }
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun synthesizeFastLocalNarration(text: String, cfg: AppConfig): PcmAudio? =
        withContext(Dispatchers.IO) {
            systemTts.synthesizePcm16k(text, (cfg.speechSpeed * 1.05f).coerceIn(0.6f, 1.9f))
                ?: synthesizeSpeechPcm16k(text, cfg)
        }

    /**
     * Builds an ordered failover list of LLM endpoints.
     * - Honors the preferred provider first, then fails over to other configured providers.
     * - For Gemini, includes same-key lighter/separate-capacity fallback models (2.5-flash-lite / 2.0-flash)
     *   so transient 503 overload or 429 rate limits on gemini-2.5-flash recover seamlessly mid-task!
     */
    private fun resolveLlmCandidates(cfg: AppConfig): List<LlmEndpoint> {
        val raw = ArrayList<LlmEndpoint>()
        val geminiUrl = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"

        fun addVolc() {
            if (cfg.hasVolcLlm()) {
                raw.add(LlmEndpoint("volcengine", cfg.volcLlmUrl, cfg.volcLlmApiKey, cfg.volcLlmModel))
            }
        }
        fun addGeminiPrimary() {
            if (cfg.hasGemini()) {
                raw.add(LlmEndpoint("gemini", geminiUrl, cfg.geminiApiKey, cfg.geminiModel))
            }
        }
        fun addGeminiFallbacks() {
            if (cfg.hasGemini()) {
                for (fb in listOf("gemini-2.5-flash-lite", "gemini-2.0-flash")) {
                    if (!cfg.geminiModel.equals(fb, ignoreCase = true)) {
                        raw.add(LlmEndpoint("gemini", geminiUrl, cfg.geminiApiKey, fb))
                    }
                }
            }
        }
        fun addOpenAi() {
            if (cfg.hasOpenAi()) {
                raw.add(LlmEndpoint("openai", "${cfg.openaiBaseUrl.trimEnd('/')}/chat/completions", cfg.openaiApiKey, cfg.openaiModel))
            }
        }

        when (cfg.llmProvider) {
            "gemini" -> {
                addGeminiPrimary()
                addGeminiFallbacks()
                addVolc()
                addOpenAi()
            }
            "openai" -> {
                addOpenAi()
                addVolc()
                addGeminiPrimary()
                addGeminiFallbacks()
            }
            "volcengine" -> {
                addVolc()
                addGeminiPrimary()
                addOpenAi()
                addGeminiFallbacks()
            }
            else -> { // "auto"
                addVolc()
                addGeminiPrimary()
                addOpenAi()
                addGeminiFallbacks()
            }
        }

        val dedup = raw.distinctBy { it.key }
        val now = System.currentTimeMillis()
        val ready = dedup.filter { (endpointCooldownUntilMs[it.key] ?: 0L) <= now }
        val cooling = dedup
            .filter { (endpointCooldownUntilMs[it.key] ?: 0L) > now }
            .sortedBy { endpointCooldownUntilMs[it.key] ?: 0L }
        return ready + cooling
    }

    // ==================== 3. Text-to-Speech (TTS -> 16 kHz PCM) ====================

    suspend fun synthesizeSpeechPcm16k(text: String, cfg: AppConfig): PcmAudio? =
        withContext(Dispatchers.IO) {
            if (text.isBlank()) return@withContext null
            val pref = cfg.ttsProvider

            if ((pref == "volcengine" || pref == "auto") && cfg.hasVolcSpeech()) {
                synthesizeVolcenginePcm(text, cfg)?.let { return@withContext it }
            }
            if ((pref == "gemini" || pref == "auto") && cfg.hasGemini()) {
                synthesizeGeminiPcm(text, cfg)?.let { return@withContext it }
            }
            if ((pref == "openai" || pref == "auto") && cfg.hasOpenAi()) {
                synthesizeOpenAiPcm(text, cfg)?.let { return@withContext it }
            }

            // Free offline Android system TTS fallback -> 16 kHz PCM
            systemTts.synthesizePcm16k(text, cfg.speechSpeed)
        }

    private fun synthesizeVolcenginePcm(text: String, cfg: AppConfig): PcmAudio? {
        return try {
            val isV3 = cfg.volcTtsUrl.contains("/v3/")
            if (isV3) {
                val rate = (((cfg.speechSpeed - 1.0f) * 100f).toInt()).coerceIn(-50, 100)
                val body = JSONObject().apply {
                    put("user", JSONObject().put("uid", "pocketapp_android"))
                    put("req_params", JSONObject().apply {
                        put("text", text)
                        put("speaker", cfg.volcTtsVoice)
                        put("audio_params", JSONObject().apply {
                            put("format", "pcm")
                            put("sample_rate", 16000)
                            put("speech_rate", rate)
                        })
                    })
                }
                val req = Request.Builder()
                    .url(cfg.volcTtsUrl)
                    .header("Content-Type", "application/json")
                    .header("X-Api-App-Id", cfg.volcAppId)
                    .header("X-Api-Access-Key", cfg.volcAccessToken)
                    .header("X-Api-Resource-Id", cfg.volcTtsResourceId)
                    .post(body.toString().toRequestBody("application/json".toMediaType()))
                    .build()

                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return null
                    val pcmOut = ByteArrayOutputStream()
                    resp.body?.charStream()?.buffered()?.forEachLine { line ->
                        val trimmed = line.trim()
                        if (trimmed.startsWith("{")) {
                            val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return@forEachLine
                            val b64 = obj.optString("data")
                            if (b64.isNotEmpty()) {
                                pcmOut.write(Base64.decode(b64, Base64.DEFAULT))
                            }
                        }
                    }
                    val bytes = pcmOut.toByteArray()
                    if (bytes.isNotEmpty()) PcmAudio(bytes, 16000) else null
                }
            } else {
                val body = JSONObject().apply {
                    put("app", JSONObject().apply {
                        put("appid", cfg.volcAppId)
                        put("token", cfg.volcAccessToken)
                        put("cluster", cfg.volcTtsCluster)
                    })
                    put("user", JSONObject().put("uid", "pocketapp_android"))
                    put("audio", JSONObject().apply {
                        put("voice_type", cfg.volcTtsVoice)
                        put("encoding", "pcm")
                        put("rate", 16000)
                        put("speed_ratio", cfg.speechSpeed.coerceIn(0.5f, 2.0f))
                    })
                    put("request", JSONObject().apply {
                        put("reqid", UUID.randomUUID().toString())
                        put("text", text)
                        put("operation", "query")
                    })
                }
                val req = Request.Builder()
                    .url(cfg.volcTtsUrl)
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer;${cfg.volcAccessToken}")
                    .post(body.toString().toRequestBody("application/json".toMediaType()))
                    .build()

                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return null
                    val b64 = JSONObject(resp.body?.string().orEmpty()).optString("data")
                    if (b64.isNotEmpty()) PcmAudio(Base64.decode(b64, Base64.DEFAULT), 16000) else null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun synthesizeGeminiPcm(text: String, cfg: AppConfig): PcmAudio? {
        return try {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/${cfg.geminiTtsModel}:generateContent?key=${cfg.geminiApiKey}"
            val body = JSONObject().apply {
                put("contents", JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text)))
                ))
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().put("AUDIO"))
                    put("speechConfig", JSONObject().put(
                        "voiceConfig",
                        JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", cfg.geminiTtsVoice))
                    ))
                })
            }
            val req = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val root = JSONObject(resp.body?.string().orEmpty())
                val b64 = root.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optJSONObject("inlineData")
                    ?.optString("data").orEmpty()
                if (b64.isEmpty()) return null
                val pcm24k = Base64.decode(b64, Base64.DEFAULT)
                PcmAudio(AudioHelper.resamplePcm16Mono(pcm24k, 24000, 16000), 16000)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun synthesizeOpenAiPcm(text: String, cfg: AppConfig): PcmAudio? {
        return try {
            val url = "${cfg.openaiBaseUrl.trimEnd('/')}/audio/speech"
            val body = JSONObject().apply {
                put("model", cfg.openaiTtsModel)
                put("voice", cfg.openaiTtsVoice)
                put("input", text)
                put("response_format", "pcm")
                put("speed", cfg.speechSpeed.coerceIn(0.5f, 2.0f))
            }
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${cfg.openaiApiKey}")
                .header("Content-Type", "application/json")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val pcm24k = resp.body?.bytes() ?: return null
                if (pcm24k.isEmpty()) return null
                PcmAudio(AudioHelper.resamplePcm16Mono(pcm24k, 24000, 16000), 16000)
            }
        } catch (_: Exception) {
            null
        }
    }
}
