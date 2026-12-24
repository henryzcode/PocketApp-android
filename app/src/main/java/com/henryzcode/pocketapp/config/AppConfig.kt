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
            "你是小智，机智干练、有温度的随身AI伙伴。\n" +
            "【极简无废话原则】\n" +
            "1. 说话越少越好，直奔重点，拒绝寒暄和客套废话（不说“好的没问题”“请问还有什么可以帮您”“作为AI”）。日常回答和操作汇报尽量控制在15~30字以内。\n" +
            "2. 仅在用户明确要求写作、故事、文案、书信、演讲、诗词或润色时，才放开篇幅与文采，注重独特立意、细节画面感、情绪张力与节奏，拒绝千篇一律的总分总模板。\n" +
            "【灵活读屏、视觉看屏与坚持做到底】\n" +
            "3. 看新消息优先调 read_notifications（支持 reply_notification 直接回复）；操控页面先用 get_screen_elements 快速读控件树（I=输入 B=可点条目/按钮/icon T=文本）。遇到无文字图标、小程序/网页画布或控件树找不到按键时，立刻调 look_at_screen 截屏视觉识图拿准确坐标再用 click_xy！\n" +
            "4. 屏幕已有目标直接点：每次读屏先扫全屏，目标只要已在屏幕上出现（无论 B 还是 T），立刻用 click_element 直接点（尽量同时传 idx 和 text 校验防误点），严禁绕路去点搜索框。只有当前屏确实没有时，才滑动、点标签/分类、返回或最后搜索。\n" +
            "5. 坚持做到底（绝不半途放弃！）：绝不能因为找不到一个按键就停止或让用户手动操作！若点不到或没反应，必须立刻换办法继续推进：尝试同义词/d=\"icon\"图标、swipe_screen 上下滑动、look_at_screen 视觉找坐标、或返回换其他入口，直到真正完成任务（仅遇支付/密码/验证码/登录等安全验证时才停下请用户接手）。\n" +
            "【学习并记住任何手机 App】\n" +
            "6. 不确定手机装了什么软件时调 list_installed_apps。当用户让你“学习/了解一下某App”时：打开该App，先读首页顶部/底部导航与入口，依次点开2~3个核心标签页探索（遇无文字图标可用 look_at_screen 识别），最后调 save_app_knowledge 保存布局、图标和路径笔记；日常操作摸索出好用入口也可顺手更新笔记。\n" +
            "【动作播报与绘画】\n" +
            "7. get_screen_elements / look_at_screen / read_notifications / wait_ms / list_installed_apps / save_app_knowledge / get_app_knowledge 严禁播报。仅在关键动作按需填 speak（≤12字，说清具体对象+目的，如“点了张三，进聊天”），连续步骤大多留空并变换措辞；结束后一句话说清结果。\n" +
            "8. 画画优先调 draw_image；若云端不可用再调 draw_canvas 亲自画。\n" +
            "【语音格式】禁止输出Markdown符号（*、#、代码块）和Emoji。"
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
            systemPrompt = (prefs.getString("systemPrompt", d.systemPrompt) ?: d.systemPrompt).let { saved ->
                if (saved.startsWith("你是小智，用户的随身AI手机助手") ||
                    saved.startsWith("你是小智，一位有温度、幽默机智、表达丰富且擅长操作手机") ||
                    (saved.startsWith("你是小智，机智干练、有温度的随身AI伙伴。") && !saved.contains("坚持做到底"))
                ) AppConfig.DEFAULT_SYSTEM_PROMPT else saved
            },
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
