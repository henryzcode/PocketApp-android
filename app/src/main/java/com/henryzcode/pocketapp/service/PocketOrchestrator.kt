package com.henryzcode.pocketapp.service

import android.content.Context
import com.henryzcode.pocketapp.ai.CloudAiEngine
import com.henryzcode.pocketapp.config.SettingsStore
import com.henryzcode.pocketapp.memory.AppKnowledgeStore
import com.henryzcode.pocketapp.memory.ConversationMemory
import com.henryzcode.pocketapp.protocol.EnvCrypto
import com.henryzcode.pocketapp.protocol.LinkStatus
import com.henryzcode.pocketapp.protocol.PocketLinkClient
import com.henryzcode.pocketapp.protocol.PocketLinkListener
import com.henryzcode.pocketapp.tools.PhoneToolExecutor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class PocketOrchestrator private constructor(context: Context) : PocketLinkListener {

    companion object {
        @Volatile
        private var instance: PocketOrchestrator? = null

        fun get(context: Context): PocketOrchestrator {
            return instance ?: synchronized(this) {
                instance ?: PocketOrchestrator(context.applicationContext).also { instance = it }
            }
        }
    }

    val settings = SettingsStore(context)
    val memory = ConversationMemory(context)
    val appKnowledge = AppKnowledgeStore(context)
    val toolExecutor = PhoneToolExecutor(context, appKnowledge)
    val aiEngine = CloudAiEngine(context, toolExecutor)
    val linkClient = PocketLinkClient(context, { settings.current() }, this)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeTurnJob: Job? = null
    private var narrationJob: Job? = null
    private val ttsMutex = Mutex()
    @Volatile private var lastNarrationMs: Long = 0L

    private val _activityStatus = MutableStateFlow("待机中")
    val activityStatus: StateFlow<String> = _activityStatus.asStateFlow()

    private val _envSyncStatus = MutableStateFlow("连接后请查看小智屏幕上的 6 位配对码")
    val envSyncStatus: StateFlow<String> = _envSyncStatus.asStateFlow()

    private val _wifiSyncStatus = MutableStateFlow("未修改")
    val wifiSyncStatus: StateFlow<String> = _wifiSyncStatus.asStateFlow()

    val linkStatus: StateFlow<LinkStatus> = linkClient.status

    fun start() {
        linkClient.start()
    }

    fun stop() {
        activeTurnJob?.cancel()
        linkClient.stop()
    }

    override fun onWake(word: String, source: String) {
        _activityStatus.value = "已唤醒 ($word)"
    }

    override fun onBargeIn(word: String) {
        narrationJob?.cancel()
        activeTurnJob?.cancel()
        linkClient.sendTtsCancel()
        _activityStatus.value = "已打断，聆听中..."
    }

    override fun onConnectionChanged(connected: Boolean) {
        _activityStatus.value = if (connected) "ESP32 已接入（手机接管）" else "等待 ESP32 连接"
        if (connected) {
            _envSyncStatus.value = "小智屏幕已显示 6 位配对码，请输入后同步"
        }
    }

    override fun onWifiSetAck(ok: Boolean, ssid: String, message: String) {
        _wifiSyncStatus.value = if (ok) "成功：$message" else "失败：$message"
    }

    fun requestShowPinOnEsp32() {
        if (!linkClient.isConnected()) {
            _envSyncStatus.value = "ESP32 未连接"
            return
        }
        linkClient.sendShowPin()
        _envSyncStatus.value = "已唤醒小智屏幕显示 6 位配对码"
    }

    fun updateEsp32Wifi(ssid: String, password: String) {
        val cleanSsid = ssid.trim()
        if (cleanSsid.isEmpty()) {
            _wifiSyncStatus.value = "请输入新的 Wi-Fi 名称"
            return
        }
        val st = linkClient.status.value
        if (!st.connected || st.esp32Mac.isBlank()) {
            _wifiSyncStatus.value = "ESP32 未连接（请先连接后再修改 Wi-Fi）"
            return
        }
        val pin = settings.current().pairPin.trim()
        if (pin.length != 6) {
            _wifiSyncStatus.value = "请先输入小智屏幕上显示的 6 位数字配对码"
            return
        }
        val payload = org.json.JSONObject().apply {
            put("WIFI_SSID", cleanSsid)
            put("WIFI_PASSWORD", password)
        }.toString()
        val pkt = EnvCrypto.encrypt(pin, st.esp32Mac, payload)
        _wifiSyncStatus.value = "正在加密下发 Wi-Fi（$cleanSsid）..."
        linkClient.sendWifiSet(pkt)
    }

    override fun onEnvPushAck(ok: Boolean, message: String) {
        _envSyncStatus.value = if (ok) "推送成功：$message" else "推送失败：$message"
    }

    override fun onEnvPullResp(ok: Boolean, saltB64: String, ivB64: String, dataB64: String, message: String) {
        if (!ok) {
            _envSyncStatus.value = "拉取失败：${message.ifBlank { "配对密码错误" }}"
            return
        }
        val mac = linkClient.status.value.esp32Mac
        val pin = settings.current().pairPin.trim()
        val plaintext = EnvCrypto.decrypt(pin, mac, saltB64, ivB64, dataB64)
        if (plaintext == null) {
            _envSyncStatus.value = "解密失败：请检查配对密码是否与 ESP32 一致"
            return
        }
        var appliedCount = 0
        settings.update { cur ->
            val (next, cnt) = EnvCrypto.applyEnvJsonToConfig(plaintext, cur)
            appliedCount = cnt
            next
        }
        _envSyncStatus.value = "已从 ESP32 硬件 AES-256-GCM 解密并导入 $appliedCount 项配置"
    }

    fun pushEncryptedEnvToEsp32(wifiSsid: String = "", wifiPassword: String = "") {
        val st = linkClient.status.value
        if (!st.connected || st.esp32Mac.isBlank()) {
            _envSyncStatus.value = "ESP32 未连接（请先连接后再加密推送）"
            return
        }
        val cfg = settings.current()
        val envJson = EnvCrypto.buildEnvJson(cfg, wifiSsid, wifiPassword)
        val packet = EnvCrypto.encrypt(cfg.pairPin.trim(), st.esp32Mac, envJson)
        _envSyncStatus.value = "正在 AES-256-GCM 加密推送配置..."
        linkClient.sendEnvPush(packet)
    }

    fun pullEncryptedEnvFromEsp32() {
        val st = linkClient.status.value
        if (!st.connected || st.esp32Mac.isBlank()) {
            _envSyncStatus.value = "ESP32 未连接（请先连接后再拉取）"
            return
        }
        val cfg = settings.current()
        val challenge = """{"op":"pull","ts":${System.currentTimeMillis()}}"""
        val packet = EnvCrypto.encrypt(cfg.pairPin.trim(), st.esp32Mac, challenge)
        _envSyncStatus.value = "正在向 ESP32 发起加密拉取认证..."
        linkClient.sendEnvPull(packet)
    }

    override fun onAudioComplete(pcm16k: ByteArray, sampleRate: Int, durationMs: Int) {
        activeTurnJob?.cancel()
        activeTurnJob = scope.launch {
            handleVoiceTurn(pcm16k, sampleRate)
        }
    }

    fun sendManualText(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        activeTurnJob?.cancel()
        activeTurnJob = scope.launch {
            handleTextTurn(clean)
        }
    }

    /** Launches an autonomous exploration turn so Xiaozhi learns any installed phone app. */
    fun learnApp(appName: String) {
        val target = appName.trim()
        if (target.isEmpty()) return
        sendManualText(
            "请先打开并主动学习一下「$target」这款手机App：先看首页顶部栏、底部导航栏和核心入口，" +
                "依次点进2到3个主要标签页了解功能分布（遇到无文字图标可调用 look_at_screen 识别），" +
                "最后调用 save_app_knowledge 把布局、图标含义和常用操作路径保存下来，并用一句话告诉我你学会了什么。"
        )
    }

    private suspend fun handleVoiceTurn(pcm: ByteArray, sampleRate: Int) {
        val cfg = settings.current()
        try {
            _activityStatus.value = "正在语音识别..."
            linkClient.sendState("thinking", "识别中...")

            val stt = aiEngine.transcribe(pcm, sampleRate, cfg)
            val transcript = stt.getOrElse { err ->
                val msg = err.message ?: "语音识别失败"
                _activityStatus.value = msg
                linkClient.sendError(msg, speak = true)
                return
            }

            if (transcript.isBlank()) {
                _activityStatus.value = "未识别到有效语音"
                linkClient.sendState("neutral", "手机已连")
                linkClient.sendTtsCancel()
                return
            }

            linkClient.sendSubtitle(transcript)
            handleTextTurn(transcript)
        } catch (_: CancellationException) {
            // Interrupted cleanly by barge-in
        }
    }

    private suspend fun handleTextTurn(userText: String) {
        val cfg = settings.current()
        try {
            val historyBefore = memory.recentDialogueForLlm(cfg.maxHistoryTurns)
            memory.addUser(userText, cfg.maxHistoryTurns)

            _activityStatus.value = "思考中..."
            linkClient.sendState("thinking", "思考中...")

            narrationJob?.cancel()
            lastNarrationMs = 0L

            val llmRes = aiEngine.chatWithTools(userText, historyBefore, cfg) { tool, status, statusLabel, spoken, artwork ->
                if (statusLabel.isNotBlank()) {
                    _activityStatus.value = statusLabel
                    linkClient.sendToolStatus(tool, status, statusLabel)
                }

                // Non-blocking, anti-spam throttled narration: NEVER stalls screen reading or next tool!
                if (cfg.voiceNarrateTools && spoken.isNotBlank() && linkClient.isConnected()) {
                    val nowMs = System.currentTimeMillis()
                    if (!ttsMutex.isLocked && (nowMs - lastNarrationMs) >= 4500L) {
                        lastNarrationMs = nowMs
                        narrationJob = scope.launch {
                            val audio = aiEngine.synthesizeFastLocalNarration(spoken, cfg)
                            if (audio != null && audio.pcm16Mono.isNotEmpty()) {
                                streamAudioAndTextSynced(spoken, audio.pcm16Mono, audio.sampleRate, keepTurn = true)
                            }
                        }
                    }
                }

                if (status != "running") {
                    if (tool != "get_screen_elements" &&
                        tool != "wait_ms" &&
                        tool != "list_installed_apps" &&
                        tool != "get_app_knowledge"
                    ) {
                        memory.addToolLog(tool, statusLabel, cfg.maxHistoryTurns, artwork?.localPngPath)
                    }
                    if (artwork != null && linkClient.isConnected()) {
                        linkClient.sendArtworkRgb565(
                            artwork.esp32Rgb565,
                            artwork.previewWidth,
                            artwork.previewHeight,
                            artwork.title
                        )
                    }
                }
            }

            // Let any in-flight short progress narration finish cleanly before speaking the final result
            narrationJob?.join()

            val reply = llmRes.getOrElse { err ->
                val msg = err.message ?: "AI 请求失败"
                _activityStatus.value = msg
                memory.addAssistant("错误：$msg", cfg.maxHistoryTurns)
                linkClient.sendError(msg, speak = true)
                return
            }.replyText

            memory.addAssistant(reply, cfg.maxHistoryTurns)

            if (!linkClient.isConnected()) {
                _activityStatus.value = "完成（ESP32 未连接）"
                return
            }

            _activityStatus.value = "合成语音中..."
            linkClient.sendState("thinking", "合成语音...")
            val audio = aiEngine.synthesizeSpeechPcm16k(reply, cfg)
            if (audio == null || audio.pcm16Mono.isEmpty()) {
                linkClient.sendTtsStart(16000, reply)
                linkClient.sendTtsEnd("happy", "手机已连", keepTurn = false)
                _activityStatus.value = "已发送文本回复"
                return
            }

            streamAudioAndTextSynced(reply, audio.pcm16Mono, audio.sampleRate, keepTurn = false)
            _activityStatus.value = "待机中"
        } catch (_: CancellationException) {
            narrationJob?.cancel()
            linkClient.sendTtsCancel()
        }
    }

    private suspend fun streamAudioAndTextSynced(
        reply: String,
        pcm: ByteArray,
        sampleRate: Int,
        keepTurn: Boolean = false
    ) = ttsMutex.withLock {
        _activityStatus.value = if (keepTurn) reply else "播报中..."
        linkClient.sendTtsStart(sampleRate)

        val chunkBytes = 2048 // 64 ms @ 16 kHz 16-bit mono
        val totalChunks = (pcm.size + chunkBytes - 1) / chunkBytes
        val chars = reply.toCharArray()
        var charCursor = 0

        val startMs = System.currentTimeMillis()
        val bytesPerMs = (sampleRate * 2) / 1000.0

        for (idx in 0 until totalChunks) {
            if (!scope.isActive) return@withLock
            val offset = idx * chunkBytes
            val len = minOf(chunkBytes, pcm.size - offset)
            val isLast = (idx == totalChunks - 1)

            // Sync subtitle slightly ahead of spoken audio progress
            val progress = ((offset + len).toDouble() / pcm.size.toDouble()).coerceIn(0.0, 1.0)
            val targetChars = if (isLast) chars.size else (chars.size * progress).toInt().coerceIn(0, chars.size)
            if (targetChars > charCursor) {
                val delta = String(chars, charCursor, targetChars - charCursor)
                charCursor = targetChars
                linkClient.sendTextDelta(delta)
            }

            linkClient.sendTtsPcmChunk(pcm, offset, len, isLast)

            // Pace ahead of real-time playback so ESP32's 128 KB ring buffer stays ~500 ms cushioned against Wi-Fi jitter
            val targetElapsedMs = ((offset + len) / bytesPerMs).toLong() - 500L
            val actualElapsedMs = System.currentTimeMillis() - startMs
            if (targetElapsedMs > actualElapsedMs) {
                delay(targetElapsedMs - actualElapsedMs)
            }
        }

        if (charCursor < chars.size) {
            linkClient.sendTextDelta(String(chars, charCursor, chars.size - charCursor))
        }
        if (keepTurn) {
            val totalAudioMs = (pcm.size / bytesPerMs).toLong()
            val remainMs = (totalAudioMs - (System.currentTimeMillis() - startMs)).coerceIn(0L, 1200L)
            if (remainMs > 0) delay(remainMs)
            linkClient.sendTtsEnd("thinking", "执行中...", keepTurn = true)
        } else {
            linkClient.sendTtsEnd("happy", "手机已连", keepTurn = false)
        }
    }
}
