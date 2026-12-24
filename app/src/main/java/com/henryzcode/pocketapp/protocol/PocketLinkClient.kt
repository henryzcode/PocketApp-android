package com.henryzcode.pocketapp.protocol

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.henryzcode.pocketapp.config.AppConfig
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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class LinkStatus(
    val connected: Boolean = false,
    val esp32Ip: String = "",
    val esp32Port: Int = 8765,
    val esp32Device: String = "",
    val esp32Mac: String = "",
    val esp32WifiSsid: String = "",
    val esp32IntHeap: Int = 0,
    val statusText: String = "正在搜索 PocketAI..."
)

interface PocketLinkListener {
    fun onWake(word: String, source: String)
    fun onAudioComplete(pcm16k: ByteArray, sampleRate: Int, durationMs: Int)
    fun onBargeIn(word: String)
    fun onConnectionChanged(connected: Boolean)
    fun onEnvPushAck(ok: Boolean, message: String)
    fun onEnvPullResp(ok: Boolean, saltB64: String, ivB64: String, dataB64: String, message: String)
    fun onWifiSetAck(ok: Boolean, ssid: String, message: String)
}

class PocketLinkClient(
    private val context: Context,
    private val configProvider: () -> AppConfig,
    private val listener: PocketLinkListener
) {
    companion object {
        private const val TAG = "PocketLinkClient"
        private const val SERVICE_TYPE = "_pocketai._tcp."
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val _status = MutableStateFlow(LinkStatus())
    val status: StateFlow<LinkStatus> = _status.asStateFlow()

    @Volatile private var webSocket: WebSocket? = null
    @Volatile private var connecting = false
    @Volatile private var targetIp: String = ""
    @Volatile private var targetPort: Int = 8765
    @Volatile private var audioSampleRate: Int = 16000
    private val audioLock = Any()
    private val audioBuffer = ByteArrayOutputStream(65536)
    private val ttsSeq = AtomicInteger(0)
    private val running = AtomicBoolean(false)

    private var udpJob: Job? = null
    private var reconnectJob: Job? = null
    private var udpSocket: DatagramSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var nsdManager: NsdManager? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        startUdpBeaconListener()
        startMdnsDiscovery()
        startReconnectLoop()
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        udpJob?.cancel()
        reconnectJob?.cancel()
        runCatching { udpSocket?.close() }
        udpSocket = null
        stopMdnsDiscovery()
        runCatching { multicastLock?.release() }
        multicastLock = null
        disconnectSocket()
    }

    fun reconnectNow() {
        val manual = configProvider().manualEsp32Ip.trim()
        if (manual.isNotEmpty()) {
            targetIp = manual
            targetPort = configProvider().wsPort
        }
        disconnectSocket()
        if (targetIp.isNotEmpty()) {
            connectTo(targetIp, targetPort)
        }
    }

    fun isConnected(): Boolean = _status.value.connected

    fun sendState(face: String, statusText: String) {
        sendJson(JSONObject().apply {
            put("type", "state")
            put("face", face)
            put("status", statusText)
        })
    }

    fun sendSubtitle(text: String, clear: Boolean = false) {
        sendJson(JSONObject().apply {
            put("type", "subtitle")
            put("text", text)
            put("clear", clear)
        })
    }

    fun sendToolStatus(tool: String, status: String, summary: String) {
        sendJson(JSONObject().apply {
            put("type", "tool_status")
            put("tool", tool)
            put("status", status)
            put("summary", summary)
        })
    }

    fun sendTtsStart(sampleRate: Int = 16000, initialText: String = "") {
        ttsSeq.set(0)
        sendJson(JSONObject().apply {
            put("type", "tts_start")
            put("sample_rate", sampleRate)
            if (initialText.isNotEmpty()) put("text", initialText)
        })
    }

    fun sendTextDelta(delta: String) {
        if (delta.isEmpty()) return
        sendJson(JSONObject().apply {
            put("type", "text_delta")
            put("text", delta)
        })
    }

    fun sendTtsPcmChunk(pcm: ByteArray, offset: Int, length: Int, isFinal: Boolean = false): Boolean {
        val ws = webSocket ?: return false
        val frame = ByteArray(4 + length)
        val seq = ttsSeq.getAndIncrement()
        frame[0] = 0x02 // TTS downlink
        frame[1] = if (isFinal) 0x01 else 0x00
        frame[2] = (seq and 0xFF).toByte()
        frame[3] = ((seq shr 8) and 0xFF).toByte()
        System.arraycopy(pcm, offset, frame, 4, length)
        return ws.send(frame.toByteString(0, frame.size))
    }

    fun sendTtsEnd(face: String = "happy", statusText: String = "手机已连", keepTurn: Boolean = false) {
        sendJson(JSONObject().apply {
            put("type", "tts_end")
            put("face", face)
            put("status", statusText)
            if (keepTurn) put("keep_turn", true)
        })
    }

    suspend fun sendArtworkRgb565(rgb565: ByteArray, width: Int, height: Int, caption: String) {
        val ws = webSocket ?: return
        sendJson(JSONObject().apply {
            put("type", "img_start")
            put("width", width)
            put("height", height)
            put("caption", caption.take(40))
        })
        val chunkSize = 4096
        var offset = 0
        var seq = 0
        while (offset < rgb565.size) {
            val len = minOf(chunkSize, rgb565.size - offset)
            val isLast = (offset + len >= rgb565.size)
            val frame = ByteArray(4 + len)
            frame[0] = 0x03 // RGB565 artwork downlink
            frame[1] = if (isLast) 0x01 else 0x00
            frame[2] = (seq and 0xFF).toByte()
            frame[3] = ((seq shr 8) and 0xFF).toByte()
            System.arraycopy(rgb565, offset, frame, 4, len)
            ws.send(frame.toByteString(0, frame.size))
            offset += len
            seq++
            delay(8)
        }
        sendJson(JSONObject().apply { put("type", "img_end") })
    }

    fun sendTtsCancel() {
        sendJson(JSONObject().apply { put("type", "tts_cancel") })
    }

    fun sendError(message: String, speak: Boolean = true) {
        sendJson(JSONObject().apply {
            put("type", "error")
            put("message", message)
            put("speak", speak)
        })
    }

    fun sendEnvPush(packet: EncryptedEnvPacket) {
        sendJson(JSONObject().apply {
            put("type", "env_push")
            put("alg", "aes-256-gcm")
            put("salt", packet.saltB64)
            put("iv", packet.ivB64)
            put("data", packet.dataB64)
        })
    }

    fun sendEnvPull(challenge: EncryptedEnvPacket) {
        sendJson(JSONObject().apply {
            put("type", "env_pull")
            put("alg", "aes-256-gcm")
            put("salt", challenge.saltB64)
            put("iv", challenge.ivB64)
            put("data", challenge.dataB64)
        })
    }

    fun sendShowPin() {
        sendJson(JSONObject().apply { put("type", "show_pin") })
    }

    fun sendWifiSet(packet: EncryptedEnvPacket) {
        sendJson(JSONObject().apply {
            put("type", "wifi_set")
            put("alg", "aes-256-gcm")
            put("salt", packet.saltB64)
            put("iv", packet.ivB64)
            put("data", packet.dataB64)
        })
    }

    private fun sendJson(obj: JSONObject) {
        webSocket?.send(obj.toString())
    }

    private fun startUdpBeaconListener() {
        udpJob = scope.launch {
            try {
                val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                multicastLock = wifi?.createMulticastLock("pocketlink_udp")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (e: Exception) {
                Log.w(TAG, "MulticastLock unavailable: ${e.message}")
            }

            while (isActive && running.get()) {
                try {
                    val port = configProvider().beaconPort
                    val sock = DatagramSocket(null).apply {
                        reuseAddress = true
                        soTimeout = 3000
                        bind(InetSocketAddress(port))
                    }
                    udpSocket = sock
                    val buf = ByteArray(1024)
                    val pkt = DatagramPacket(buf, buf.size)
                    while (isActive && running.get()) {
                        try {
                            sock.receive(pkt)
                            val text = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                            val obj = JSONObject(text)
                            if (obj.optString("type") == "pocketai_beacon") {
                                val ip = obj.optString("ip").ifBlank { pkt.address?.hostAddress ?: "" }
                                val wsPort = obj.optInt("ws_port", configProvider().wsPort)
                                if (ip.isNotBlank() && configProvider().manualEsp32Ip.isBlank()) {
                                    onDiscovered(ip, wsPort)
                                }
                            }
                        } catch (_: java.net.SocketTimeoutException) {
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "UDP beacon listener retry: ${e.message}")
                    delay(2000)
                }
            }
        }
    }

    private fun startMdnsDiscovery() {
        try {
            val mgr = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            nsdManager = mgr
            val dl = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(service: NsdServiceInfo) {
                    if (service.serviceType.contains("pocketai")) {
                        @Suppress("DEPRECATION")
                        mgr.resolveService(service, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                            override fun onServiceResolved(info: NsdServiceInfo) {
                                @Suppress("DEPRECATION")
                                val host = info.host?.hostAddress ?: return
                                if (configProvider().manualEsp32Ip.isBlank()) {
                                    onDiscovered(host, info.port)
                                }
                            }
                        })
                    }
                }
                override fun onServiceLost(service: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            discoveryListener = dl
            mgr.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, dl)
        } catch (e: Exception) {
            Log.w(TAG, "NSD unavailable: ${e.message}")
        }
    }

    private fun stopMdnsDiscovery() {
        try {
            discoveryListener?.let { nsdManager?.stopServiceDiscovery(it) }
        } catch (_: Exception) {
        }
        discoveryListener = null
    }

    private fun startReconnectLoop() {
        reconnectJob = scope.launch {
            while (isActive && running.get()) {
                val cfg = configProvider()
                val manual = cfg.manualEsp32Ip.trim()
                if (manual.isNotEmpty() && manual != targetIp) {
                    targetIp = manual
                    targetPort = cfg.wsPort
                    disconnectSocket()
                }
                if (!_status.value.connected && !connecting && targetIp.isNotBlank()) {
                    connectTo(targetIp, targetPort)
                }
                delay(2500)
            }
        }
    }

    private fun onDiscovered(ip: String, port: Int) {
        targetIp = ip
        targetPort = port
        if (!_status.value.connected && !connecting) {
            connectTo(ip, port)
        }
    }

    private fun connectTo(ip: String, port: Int) {
        if (connecting) return
        connecting = true
        val url = "ws://$ip:$port/ws"
        _status.value = _status.value.copy(
            esp32Ip = ip,
            esp32Port = port,
            statusText = "正在连接 $ip..."
        )
        val req = Request.Builder().url(url).build()
        webSocket = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                connecting = false
                val hello = JSONObject().apply {
                    put("type", "hello")
                    put("app", "PocketApp-android")
                    put("proto", 1)
                    put("device", Build.MODEL ?: "Android")
                }
                ws.send(hello.toString())
            }

            override fun onMessage(ws: WebSocket, text: String) {
                handleJsonMessage(text)
            }

            override fun onMessage(ws: WebSocket, bytes: ByteString) {
                val raw = bytes.toByteArray()
                if (raw.size > 4 && raw[0] == 0x01.toByte()) {
                    synchronized(audioLock) {
                        audioBuffer.write(raw, 4, raw.size - 4)
                    }
                }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                connecting = false
                handleDisconnect("连接中断，等待重连...")
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                connecting = false
                handleDisconnect("已断开，等待 PocketAI...")
            }
        })
    }

    private fun handleJsonMessage(text: String) {
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (obj.optString("type")) {
            "hello_ack" -> {
                val dev = obj.optString("device", "PocketAI-ESP32S3")
                val mac = obj.optString("mac", "").lowercase()
                val wifiSsid = obj.optString("wifi_ssid", "")
                val heap = obj.optInt("int_heap", 0)
                _status.value = LinkStatus(
                    connected = true,
                    esp32Ip = targetIp,
                    esp32Port = targetPort,
                    esp32Device = dev,
                    esp32Mac = mac,
                    esp32WifiSsid = wifiSsid,
                    esp32IntHeap = heap,
                    statusText = "已连接 $dev ($targetIp)"
                )
                listener.onConnectionChanged(true)
            }
            "env_push_ack" -> {
                listener.onEnvPushAck(
                    obj.optBoolean("ok", false),
                    obj.optString("message", "")
                )
            }
            "env_pull_resp" -> {
                listener.onEnvPullResp(
                    obj.optBoolean("ok", false),
                    obj.optString("salt", ""),
                    obj.optString("iv", ""),
                    obj.optString("data", ""),
                    obj.optString("message", "")
                )
            }
            "wifi_set_ack" -> {
                listener.onWifiSetAck(
                    obj.optBoolean("ok", false),
                    obj.optString("ssid", ""),
                    obj.optString("message", "")
                )
            }
            "wake" -> {
                listener.onWake(
                    obj.optString("word", ""),
                    obj.optString("source", "")
                )
            }
            "audio_start" -> {
                audioSampleRate = obj.optInt("sample_rate", 16000)
                synchronized(audioLock) { audioBuffer.reset() }
            }
            "audio_end" -> {
                val pcm = synchronized(audioLock) {
                    val data = audioBuffer.toByteArray()
                    audioBuffer.reset()
                    data
                }
                val durMs = obj.optInt("duration_ms", 0)
                if (pcm.isNotEmpty()) {
                    listener.onAudioComplete(pcm, audioSampleRate, durMs)
                }
            }
            "audio_cancel" -> {
                synchronized(audioLock) { audioBuffer.reset() }
            }
            "barge_in" -> {
                synchronized(audioLock) { audioBuffer.reset() }
                listener.onBargeIn(obj.optString("word", ""))
            }
        }
    }

    private fun handleDisconnect(msg: String) {
        val wasConnected = _status.value.connected
        webSocket = null
        _status.value = _status.value.copy(connected = false, statusText = msg)
        if (wasConnected) {
            listener.onConnectionChanged(false)
        }
    }

    private fun disconnectSocket() {
        connecting = false
        val ws = webSocket
        webSocket = null
        ws?.close(1000, "reconnect")
        handleDisconnect("已断开")
    }
}
