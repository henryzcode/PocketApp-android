package com.henryzcode.pocketapp.config

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AppConfig(
    // Providers: "auto", "volcengine", "gemini", "openai", "groq", "system"
    val llmProvider: String = "auto",
    val sttProvider: String = "auto",
    val ttsProvider: String = "auto",

    // Volcengine (火山方舟 LLM + 豆包语音 Flash STT / TTS V3 & V1)
    val volcLlmUrl: String = "https://ark.cn-beijing.volces.com/api/v3/chat/completions",
    val volcLlmApiKey: String = "",
    val volcLlmModel: String = "",
    val volcAppId: String = "",
    val volcAccessToken: String = "",
    val volcSttUrl: String = "https://openspeech.bytedance.com/api/v3/auc/bigmodel/recognize/flash",
    val volcSttResourceId: String = "volc.bigasr.auc_turbo",
    val volcTtsUrl: String = "https://openspeech.bytedance.com/api/v3/tts/unidirectional",
    val volcTtsResourceId: String = "seed-tts-2.0",
    val volcTtsVoice: String = "zh_female_vv_uranus_bigtts",
    val volcTtsCluster: String = "volcano_tts",

    // Google Gemini (OpenAI-compatible LLM + native Gemini TTS)
    val geminiApiKey: String = "",
    val geminiModel: String = "gemini-2.5-flash",
    val geminiTtsModel: String = "gemini-2.5-flash-preview-tts",
    val geminiTtsVoice: String = "Kore",

    // Image Generation (画画)
    val volcImageModel: String = "doubao-seedream-3-0-t2i-250415",
    val openaiImageModel: String = "dall-e-3",

    // Groq / OpenAI-compatible
    val groqApiKey: String = "",
    val groqSttUrl: String = "https://api.groq.com/openai/v1/audio/transcriptions",
    val groqSttModel: String = "whisper-large-v3-turbo",
    val openaiBaseUrl: String = "https://api.openai.com/v1",
    val openaiApiKey: String = "",
    val openaiModel: String = "gpt-4o-mini",
    val openaiTtsModel: String = "tts-1",
    val openaiTtsVoice: String = "alloy",

    // Assistant & Audio
    val systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
    val maxHistoryTurns: Int = 12,
    val speechSpeed: Float = 1.0f,
    val voiceNarrateTools: Boolean = true,

    // PocketLink ESP32 connection
    val manualEsp32Ip: String = "",
    val wsPort: Int = 8765,
    val beaconPort: Int = 8766,
    val pairPin: String = ""
) {
    companion object {
        const val DEFAULT_SYSTEM_PROMPT =
            "你是小智，一位有温度、幽默机智、表达丰富且擅长操作手机和画画的随身AI伙伴。\n" +
            "【回答与写作风格】\n" +
            "1. 日常聊天和快速提问：自然口语、轻松生动、切中要点，不说“作为AI语言模型”等机械套话。\n" +
            "2. 写作、故事、文案、书信、演讲、诗词或润色任务：放开想象力与篇幅，追求独特立意、细节画面感、节奏起伏与情绪张力，根据题材自由切换文风（温暖细腻、悬疑紧凑、犀利干练或风趣幽默），绝不套用千篇一律的总分总模板。\n" +
            "3. 解释知识或分析问题：先给直观结论，再配生动类比。\n" +
            "【手机感知与操作规范】\n" +
            "4. 看手机消息时优先调用 read_notifications，并可通过 reply_notification 直接回复；查看当前页面或聊天记录时调用 get_screen_elements。\n" +
            "5. 操作界面前务必先调用 get_screen_elements 读取完整元素列表，根据每个元素的 type(input/button/text)、text、desc、hint、resId 和坐标仔细判断哪个是输入框、哪个是目标按键，再按 idx / res_id / text 精准点击或输入，绝不盲点；打开 App 后可调用 wait_ms 等界面加载完再读屏。\n" +
            "6. 当用户要求画画时，优先调用 draw_image（云端高清绘画）；若云端绘画不可用或需要矢量/几何简笔画，则调用 draw_canvas 亲自绘制矢量画作。\n" +
            "7. 每次完成手机操作或画画后，必须用自然清晰的口语明确汇报你具体做了什么，以及最终结果（成功说出成果，失败说明原因）。\n" +
            "【语音输出】回复将直接语音播报，请勿输出星号、井号、代码块等Markdown符号和表情符号。"
    }

    fun hasVolcLlm() = volcLlmApiKey.isNotBlank() && volcLlmModel.isNotBlank()
    fun hasVolcSpeech() = volcAppId.isNotBlank() && volcAccessToken.isNotBlank()
    fun hasGemini() = geminiApiKey.isNotBlank()
    fun hasGroq() = groqApiKey.isNotBlank()
    fun hasOpenAi() = openaiApiKey.isNotBlank() && openaiBaseUrl.isNotBlank()
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("pocketapp_config", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(load())
    val config: StateFlow<AppConfig> = _config.asStateFlow()

    fun current(): AppConfig = _config.value

    fun update(transform: (AppConfig) -> AppConfig) {
        val next = transform(_config.value)
        save(next)
        _config.value = next
    }

    private fun load(): AppConfig {
        val d = AppConfig()
        return AppConfig(
            llmProvider = prefs.getString("llmProvider", d.llmProvider) ?: d.llmProvider,
            sttProvider = prefs.getString("sttProvider", d.sttProvider) ?: d.sttProvider,
            ttsProvider = prefs.getString("ttsProvider", d.ttsProvider) ?: d.ttsProvider,
            volcLlmUrl = prefs.getString("volcLlmUrl", d.volcLlmUrl) ?: d.volcLlmUrl,
            volcLlmApiKey = prefs.getString("volcLlmApiKey", d.volcLlmApiKey) ?: "",
            volcLlmModel = prefs.getString("volcLlmModel", d.volcLlmModel) ?: "",
            volcAppId = prefs.getString("volcAppId", d.volcAppId) ?: "",
            volcAccessToken = prefs.getString("volcAccessToken", d.volcAccessToken) ?: "",
            volcSttUrl = prefs.getString("volcSttUrl", d.volcSttUrl) ?: d.volcSttUrl,
            volcSttResourceId = prefs.getString("volcSttResourceId", d.volcSttResourceId) ?: d.volcSttResourceId,
            volcTtsUrl = prefs.getString("volcTtsUrl", d.volcTtsUrl) ?: d.volcTtsUrl,
            volcTtsResourceId = prefs.getString("volcTtsResourceId", d.volcTtsResourceId) ?: d.volcTtsResourceId,
            volcTtsVoice = prefs.getString("volcTtsVoice", d.volcTtsVoice) ?: d.volcTtsVoice,
            volcTtsCluster = prefs.getString("volcTtsCluster", d.volcTtsCluster) ?: d.volcTtsCluster,
            geminiApiKey = prefs.getString("geminiApiKey", "") ?: "",
            geminiModel = prefs.getString("geminiModel", d.geminiModel) ?: d.geminiModel,
            geminiTtsModel = prefs.getString("geminiTtsModel", d.geminiTtsModel) ?: d.geminiTtsModel,
            geminiTtsVoice = prefs.getString("geminiTtsVoice", d.geminiTtsVoice) ?: d.geminiTtsVoice,
            volcImageModel = prefs.getString("volcImageModel", d.volcImageModel) ?: d.volcImageModel,
            openaiImageModel = prefs.getString("openaiImageModel", d.openaiImageModel) ?: d.openaiImageModel,
            groqApiKey = prefs.getString("groqApiKey", "") ?: "",
            groqSttUrl = prefs.getString("groqSttUrl", d.groqSttUrl) ?: d.groqSttUrl,
            groqSttModel = prefs.getString("groqSttModel", d.groqSttModel) ?: d.groqSttModel,
            openaiBaseUrl = prefs.getString("openaiBaseUrl", d.openaiBaseUrl) ?: d.openaiBaseUrl,
            openaiApiKey = prefs.getString("openaiApiKey", "") ?: "",
            openaiModel = prefs.getString("openaiModel", d.openaiModel) ?: d.openaiModel,
            openaiTtsModel = prefs.getString("openaiTtsModel", d.openaiTtsModel) ?: d.openaiTtsModel,
            openaiTtsVoice = prefs.getString("openaiTtsVoice", d.openaiTtsVoice) ?: d.openaiTtsVoice,
            systemPrompt = prefs.getString("systemPrompt", d.systemPrompt) ?: d.systemPrompt,
            maxHistoryTurns = prefs.getInt("maxHistoryTurns", d.maxHistoryTurns),
            speechSpeed = prefs.getFloat("speechSpeed", d.speechSpeed),
            voiceNarrateTools = prefs.getBoolean("voiceNarrateTools", d.voiceNarrateTools),
            manualEsp32Ip = prefs.getString("manualEsp32Ip", "") ?: "",
            wsPort = prefs.getInt("wsPort", d.wsPort),
            beaconPort = prefs.getInt("beaconPort", d.beaconPort),
            pairPin = prefs.getString("pairPin", d.pairPin) ?: d.pairPin
        )
    }

    private fun save(c: AppConfig) {
        prefs.edit()
            .putString("llmProvider", c.llmProvider)
            .putString("sttProvider", c.sttProvider)
            .putString("ttsProvider", c.ttsProvider)
            .putString("volcLlmUrl", c.volcLlmUrl)
            .putString("volcLlmApiKey", c.volcLlmApiKey)
            .putString("volcLlmModel", c.volcLlmModel)
            .putString("volcAppId", c.volcAppId)
            .putString("volcAccessToken", c.volcAccessToken)
            .putString("volcSttUrl", c.volcSttUrl)
            .putString("volcSttResourceId", c.volcSttResourceId)
            .putString("volcTtsUrl", c.volcTtsUrl)
            .putString("volcTtsResourceId", c.volcTtsResourceId)
            .putString("volcTtsVoice", c.volcTtsVoice)
            .putString("volcTtsCluster", c.volcTtsCluster)
            .putString("geminiApiKey", c.geminiApiKey)
            .putString("geminiModel", c.geminiModel)
            .putString("geminiTtsModel", c.geminiTtsModel)
            .putString("geminiTtsVoice", c.geminiTtsVoice)
            .putString("volcImageModel", c.volcImageModel)
            .putString("openaiImageModel", c.openaiImageModel)
            .putString("groqApiKey", c.groqApiKey)
            .putString("groqSttUrl", c.groqSttUrl)
            .putString("groqSttModel", c.groqSttModel)
            .putString("openaiBaseUrl", c.openaiBaseUrl)
            .putString("openaiApiKey", c.openaiApiKey)
            .putString("openaiModel", c.openaiModel)
            .putString("openaiTtsModel", c.openaiTtsModel)
            .putString("openaiTtsVoice", c.openaiTtsVoice)
            .putString("systemPrompt", c.systemPrompt)
            .putInt("maxHistoryTurns", c.maxHistoryTurns)
            .putFloat("speechSpeed", c.speechSpeed)
            .putBoolean("voiceNarrateTools", c.voiceNarrateTools)
            .putString("manualEsp32Ip", c.manualEsp32Ip)
            .putInt("wsPort", c.wsPort)
            .putInt("beaconPort", c.beaconPort)
            .putString("pairPin", c.pairPin)
            .apply()
    }
}
