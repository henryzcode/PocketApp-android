package com.henryzcode.pocketapp.protocol

import android.util.Base64
import com.henryzcode.pocketapp.config.AppConfig
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class EncryptedEnvPacket(
    val saltB64: String,
    val ivB64: String,
    val dataB64: String
)

object EnvCrypto {
    private val AAD = "pocketlink-env-v1".toByteArray(Charsets.US_ASCII)
    private val random = SecureRandom()

    fun deriveAes256Key(pin: String, macLower: String, salt: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        val prefix = "PocketLink-ENV-v1:$pin:${macLower.lowercase()}:".toByteArray(Charsets.UTF_8)
        md.update(prefix)
        md.update(salt)
        var key = md.digest()

        for (i in 0 until 63) {
            md.reset()
            md.update(key)
            md.update(salt)
            key = md.digest()
        }
        return key
    }

    fun encrypt(pin: String, macLower: String, plaintext: String): EncryptedEnvPacket {
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val key = deriveAes256Key(pin, macLower, salt)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD(AAD)
            val ctAndTag = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            return EncryptedEnvPacket(
                saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP),
                ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP),
                dataB64 = Base64.encodeToString(ctAndTag, Base64.NO_WRAP)
            )
        } finally {
            key.fill(0)
        }
    }

    fun decrypt(pin: String, macLower: String, saltB64: String, ivB64: String, dataB64: String): String? {
        return try {
            val salt = Base64.decode(saltB64, Base64.DEFAULT)
            val iv = Base64.decode(ivB64, Base64.DEFAULT)
            val ctAndTag = Base64.decode(dataB64, Base64.DEFAULT)
            if (salt.size != 16 || iv.size != 12 || ctAndTag.size < 16) return null
            val key = deriveAes256Key(pin, macLower, salt)
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
                cipher.updateAAD(AAD)
                val pt = cipher.doFinal(ctAndTag)
                String(pt, Charsets.UTF_8)
            } finally {
                key.fill(0)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun buildEnvJson(cfg: AppConfig, wifiSsid: String = "", wifiPassword: String = ""): String {
        val obj = JSONObject()
        fun putIfNotBlank(k: String, v: String) {
            if (v.isNotBlank()) obj.put(k, v.trim())
        }

        putIfNotBlank("WIFI_SSID", wifiSsid)
        putIfNotBlank("WIFI_PASSWORD", wifiPassword)

        // Volcengine
        putIfNotBlank("VOLC_LLM_API_URL", cfg.volcLlmUrl)
        putIfNotBlank("VOLC_LLM_API_KEY", cfg.volcLlmApiKey)
        putIfNotBlank("VOLC_LLM_MODEL", cfg.volcLlmModel)
        putIfNotBlank("VOLC_APP_ID", cfg.volcAppId)
        putIfNotBlank("VOLC_ACCESS_TOKEN", cfg.volcAccessToken)
        putIfNotBlank("VOLC_STT_API_URL", cfg.volcSttUrl)
        putIfNotBlank("VOLC_STT_RESOURCE_ID", cfg.volcSttResourceId)
        putIfNotBlank("VOLC_TTS_API_URL", cfg.volcTtsUrl)
        putIfNotBlank("VOLC_TTS_RESOURCE_ID", cfg.volcTtsResourceId)
        putIfNotBlank("VOLC_TTS_VOICE", cfg.volcTtsVoice)
        putIfNotBlank("VOLC_TTS_CLUSTER", cfg.volcTtsCluster)

        // Default LLM (Gemini or OpenAI-compatible)
        if (cfg.hasGemini()) {
            putIfNotBlank("LLM_API_URL", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions")
            putIfNotBlank("LLM_API_KEY", cfg.geminiApiKey)
            putIfNotBlank("LLM_MODEL", cfg.geminiModel)
            putIfNotBlank("TTS_API_KEY", cfg.geminiApiKey)
            putIfNotBlank("TTS_MODEL", cfg.geminiTtsModel)
            putIfNotBlank("TTS_VOICE", cfg.geminiTtsVoice)
        } else if (cfg.hasOpenAi()) {
            putIfNotBlank("LLM_API_URL", "${cfg.openaiBaseUrl.trimEnd('/')}/chat/completions")
            putIfNotBlank("LLM_API_KEY", cfg.openaiApiKey)
            putIfNotBlank("LLM_MODEL", cfg.openaiModel)
        }

        // Default STT (Groq or OpenAI)
        if (cfg.hasGroq()) {
            putIfNotBlank("STT_API_URL", cfg.groqSttUrl)
            putIfNotBlank("STT_API_KEY", cfg.groqApiKey)
            putIfNotBlank("STT_MODEL", cfg.groqSttModel)
        } else if (cfg.hasOpenAi()) {
            putIfNotBlank("STT_API_URL", "${cfg.openaiBaseUrl.trimEnd('/')}/audio/transcriptions")
            putIfNotBlank("STT_API_KEY", cfg.openaiApiKey)
            putIfNotBlank("STT_MODEL", "whisper-1")
        }

        return obj.toString()
    }

    fun applyEnvJsonToConfig(jsonStr: String, current: AppConfig): Pair<AppConfig, Int> {
        val obj = JSONObject(jsonStr)
        var c = current
        var count = 0

        fun read(k: String): String? = obj.optString(k, "").takeIf { it.isNotBlank() }

        read("VOLC_LLM_API_URL")?.let { c = c.copy(volcLlmUrl = it); count++ }
        read("VOLC_LLM_API_KEY")?.let { c = c.copy(volcLlmApiKey = it); count++ }
        read("VOLC_LLM_MODEL")?.let { c = c.copy(volcLlmModel = it); count++ }
        read("VOLC_APP_ID")?.let { c = c.copy(volcAppId = it); count++ }
        read("VOLC_ACCESS_TOKEN")?.let { c = c.copy(volcAccessToken = it); count++ }
        read("VOLC_STT_API_URL")?.let { c = c.copy(volcSttUrl = it); count++ }
        read("VOLC_STT_RESOURCE_ID")?.let { c = c.copy(volcSttResourceId = it); count++ }
        read("VOLC_TTS_API_URL")?.let { c = c.copy(volcTtsUrl = it); count++ }
        read("VOLC_TTS_RESOURCE_ID")?.let { c = c.copy(volcTtsResourceId = it); count++ }
        read("VOLC_TTS_VOICE")?.let { c = c.copy(volcTtsVoice = it); count++ }
        read("VOLC_TTS_CLUSTER")?.let { c = c.copy(volcTtsCluster = it); count++ }

        val llmUrl = read("LLM_API_URL").orEmpty()
        val llmKey = read("LLM_API_KEY")
        val llmModel = read("LLM_MODEL")
        if (llmKey != null) {
            if (llmUrl.contains("generativelanguage.googleapis.com")) {
                c = c.copy(geminiApiKey = llmKey, geminiModel = llmModel ?: c.geminiModel)
            } else {
                val base = llmUrl.removeSuffix("/chat/completions").ifBlank { c.openaiBaseUrl }
                c = c.copy(openaiBaseUrl = base, openaiApiKey = llmKey, openaiModel = llmModel ?: c.openaiModel)
            }
            count++
        }

        val sttUrl = read("STT_API_URL").orEmpty()
        val sttKey = read("STT_API_KEY")
        val sttModel = read("STT_MODEL")
        if (sttKey != null) {
            if (sttUrl.contains("groq.com") || sttUrl.isBlank()) {
                c = c.copy(
                    groqApiKey = sttKey,
                    groqSttUrl = sttUrl.ifBlank { c.groqSttUrl },
                    groqSttModel = sttModel ?: c.groqSttModel
                )
            } else if (c.openaiApiKey.isBlank()) {
                c = c.copy(openaiApiKey = sttKey)
            }
            count++
        }

        return Pair(c, count)
    }
}
