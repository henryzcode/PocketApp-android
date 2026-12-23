package com.henryzcode.pocketapp.ai

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID

data class PcmAudio(
    val pcm16Mono: ByteArray,
    val sampleRate: Int
)

object AudioHelper {

    fun wrapPcmAsWav(pcm: ByteArray, sampleRate: Int = 16000, channels: Int = 1, bits: Int = 16): ByteArray {
        val byteRate = sampleRate * channels * (bits / 8)
        val blockAlign = channels * (bits / 8)
        val out = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray(Charsets.US_ASCII))
        out.putInt(36 + pcm.size)
        out.put("WAVE".toByteArray(Charsets.US_ASCII))
        out.put("fmt ".toByteArray(Charsets.US_ASCII))
        out.putInt(16)
        out.putShort(1) // PCM
        out.putShort(channels.toShort())
        out.putInt(sampleRate)
        out.putInt(byteRate)
        out.putShort(blockAlign.toShort())
        out.putShort(bits.toShort())
        out.put("data".toByteArray(Charsets.US_ASCII))
        out.putInt(pcm.size)
        out.put(pcm)
        return out.array()
    }

    fun parseWavToPcm16Mono(wavBytes: ByteArray): PcmAudio? {
        if (wavBytes.size < 44) return null
        val buf = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
        var channels = 1
        var sampleRate = 16000
        var bits = 16
        var pos = 12
        var dataOffset = -1
        var dataLen = 0

        while (pos + 8 <= wavBytes.size) {
            val id = String(wavBytes, pos, 4, Charsets.US_ASCII)
            val size = buf.getInt(pos + 4)
            pos += 8
            if (id == "fmt " && pos + 16 <= wavBytes.size) {
                channels = buf.getShort(pos + 2).toInt()
                sampleRate = buf.getInt(pos + 4)
                bits = buf.getShort(pos + 14).toInt()
            } else if (id == "data") {
                dataOffset = pos
                dataLen = size.coerceAtMost(wavBytes.size - pos)
                break
            }
            pos += size + (size and 1)
        }
        if (dataOffset < 0 || dataLen <= 0 || bits != 16) return null

        val raw = wavBytes.copyOfRange(dataOffset, dataOffset + dataLen)
        val mono = if (channels == 2) stereoToMono16(raw) else raw
        return PcmAudio(mono, sampleRate)
    }

    fun resamplePcm16Mono(pcm: ByteArray, srcRate: Int, dstRate: Int): ByteArray {
        if (srcRate == dstRate || pcm.size < 4) return pcm
        val srcSamples = pcm.size / 2
        val dstSamples = ((srcSamples.toLong() * dstRate) / srcRate).toInt().coerceAtLeast(1)
        val srcBuf = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        val dstBuf = ByteBuffer.allocate(dstSamples * 2).order(ByteOrder.LITTLE_ENDIAN)
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        for (i in 0 until dstSamples) {
            val srcPos = i * ratio
            val idx = srcPos.toInt().coerceIn(0, srcSamples - 1)
            val next = (idx + 1).coerceAtMost(srcSamples - 1)
            val frac = srcPos - idx
            val s0 = srcBuf.getShort(idx * 2).toInt()
            val s1 = srcBuf.getShort(next * 2).toInt()
            val interp = (s0 + (s1 - s0) * frac).toInt().coerceIn(-32768, 32767)
            dstBuf.putShort(interp.toShort())
        }
        return dstBuf.array()
    }

    private fun stereoToMono16(stereo: ByteArray): ByteArray {
        val frames = stereo.size / 4
        val src = ByteBuffer.wrap(stereo).order(ByteOrder.LITTLE_ENDIAN)
        val dst = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val l = src.getShort(i * 4).toInt()
            val r = src.getShort(i * 4 + 2).toInt()
            dst.putShort(((l + r) / 2).toShort())
        }
        return dst.array()
    }
}

class SystemTtsSynthesizer(private val context: Context) {
    private var tts: TextToSpeech? = null
    private val ready = CompletableDeferred<Boolean>()

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.SIMPLIFIED_CHINESE
                ready.complete(true)
            } else {
                ready.complete(false)
            }
        }
    }

    suspend fun synthesizePcm16k(text: String, speechSpeed: Float): PcmAudio? {
        val ok = withTimeoutOrNull(4000) { ready.await() } ?: false
        val engine = tts ?: return null
        if (!ok) return null

        val outFile = File(context.cacheDir, "tts_${UUID.randomUUID()}.wav")
        val done = CompletableDeferred<Boolean>()
        val uttId = UUID.randomUUID().toString()

        engine.setSpeechRate(speechSpeed.coerceIn(0.5f, 2.0f))
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == uttId) done.complete(true)
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == uttId) done.complete(false)
            }
        })

        val res = engine.synthesizeToFile(text, Bundle(), outFile, uttId)
        if (res != TextToSpeech.SUCCESS) {
            outFile.delete()
            return null
        }

        val finished = withTimeoutOrNull(15000) { done.await() } ?: false
        return try {
            if (!finished || !outFile.exists()) return null
            val parsed = AudioHelper.parseWavToPcm16Mono(outFile.readBytes()) ?: return null
            val resampled = AudioHelper.resamplePcm16Mono(parsed.pcm16Mono, parsed.sampleRate, 16000)
            PcmAudio(resampled, 16000)
        } finally {
            outFile.delete()
        }
    }

    fun shutdown() {
        runCatching { tts?.shutdown() }
        tts = null
    }
}
