package com.henryzcode.pocketapp.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.henryzcode.pocketapp.config.AppConfig
import com.henryzcode.pocketapp.memory.ChatEntry
import com.henryzcode.pocketapp.service.PocketOrchestrator
import com.henryzcode.pocketapp.tools.PocketAccessibilityService
import com.henryzcode.pocketapp.tools.PocketNotificationListener
import kotlinx.coroutines.launch

private val PocketDarkColors = darkColorScheme(
    primary = Color(0xFF38BDF8),
    secondary = Color(0xFF34D399),
    background = Color(0xFF0B1120),
    surface = Color(0xFF111827),
    surfaceVariant = Color(0xFF1F2937)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PocketAppRoot(orchestrator: PocketOrchestrator) {
    MaterialTheme(colorScheme = PocketDarkColors) {
        var tabIndex by remember { mutableIntStateOf(0) }
        val link by orchestrator.linkStatus.collectAsState()
        val activity by orchestrator.activityStatus.collectAsState()

        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("PocketApp", fontWeight = FontWeight.Bold)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(if (link.connected) Color(0xFF22C55E) else Color(0xFFF59E0B))
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (link.connected) "${link.statusText} · $activity" else link.statusText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF94A3B8)
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { orchestrator.linkClient.reconnectNow() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "重连")
                        }
                        if (tabIndex == 0) {
                            IconButton(onClick = { orchestrator.memory.clear() }) {
                                Icon(Icons.Default.Delete, contentDescription = "清空记忆")
                            }
                        }
                    }
                )
            },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(
                        selected = tabIndex == 0,
                        onClick = { tabIndex = 0 },
                        icon = { Icon(Icons.Default.Chat, null) },
                        label = { Text("对话") }
                    )
                    NavigationBarItem(
                        selected = tabIndex == 1,
                        onClick = { tabIndex = 1 },
                        icon = { Icon(Icons.Default.Build, null) },
                        label = { Text("手机控制") }
                    )
                    NavigationBarItem(
                        selected = tabIndex == 2,
                        onClick = { tabIndex = 2 },
                        icon = { Icon(Icons.Default.Settings, null) },
                        label = { Text("设置") }
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding()
            ) {
                when (tabIndex) {
                    0 -> ChatTab(orchestrator)
                    1 -> ControlTab(orchestrator)
                    2 -> SettingsTab(orchestrator)
                }
            }
        }
    }
}

@Composable
private fun ChatTab(orchestrator: PocketOrchestrator) {
    val entries by orchestrator.memory.entries.collectAsState()
    val listState = rememberLazyListState()
    var inputText by remember { mutableStateOf("") }

    LaunchedEffect(entries.size) {
        if (entries.isNotEmpty()) {
            listState.animateScrollToItem(entries.size - 1)
        }
    }

    fun submitInput() {
        val t = inputText.trim()
        if (t.isNotEmpty()) {
            inputText = ""
            orchestrator.sendManualText(t)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (entries.isEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text("无缝协同已就绪", fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "1. 开启手机热点或让 ESP32 与手机连在同一 Wi-Fi，App 会自动发现并接管小智。\n" +
                                    "2. 喊出「你好小智 / 小智小智」说话，或在下方直接输入文字，回复会自动同步到 ESP32 屏幕与扬声器。",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFCBD5E1)
                            )
                        }
                    }
                }
            }
            items(entries, key = { "${it.id}_${it.role}_${it.content.hashCode()}" }) { item ->
                ChatBubble(item)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("发消息给小智（如：帮我打开微信）") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submitInput() })
            )
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = { submitInput() }) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "发送", tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun ChatBubble(entry: ChatEntry) {
    val isUser = entry.role == "user"
    val isTool = entry.role == "tool"
    val bg = when {
        isUser -> Color(0xFF0369A1)
        isTool -> Color(0xFF1E293B)
        else -> Color(0xFF1F2937)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = bg)
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (isTool && !entry.toolName.isNullOrBlank()) {
                    Text(
                        text = "工具 · ${entry.toolName}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF34D399)
                    )
                }
                Text(entry.content, style = MaterialTheme.typography.bodyMedium)
                if (!entry.imagePath.isNullOrBlank()) {
                    val bmp = remember(entry.imagePath) {
                        runCatching { BitmapFactory.decodeFile(entry.imagePath) }.getOrNull()
                    }
                    if (bmp != null) {
                        Spacer(Modifier.height(8.dp))
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = entry.content,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(220.dp)
                                .clip(RoundedCornerShape(10.dp))
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ControlTab(orchestrator: PocketOrchestrator) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val a11yEnabled by PocketAccessibilityService.isEnabled.collectAsState()
    val notifEnabled by PocketNotificationListener.isEnabled.collectAsState()
    val learnedApps by orchestrator.appKnowledge.items.collectAsState()
    var appToLearn by remember { mutableStateOf("") }
    var lastTestOutput by remember { mutableStateOf("尚未测试") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("1. Android 无障碍读屏与操控权限", fontWeight = FontWeight.Bold)
                Text(
                    text = if (a11yEnabled) "状态：已开启（AI 可读取屏幕内容、识别输入框/按键并精准点击）"
                    else "状态：未开启（开启后 AI 才能读屏、找输入框并点击按键）",
                    color = if (a11yEnabled) Color(0xFF34D399) else Color(0xFFFBBF24),
                    style = MaterialTheme.typography.bodySmall
                )
                Button(onClick = {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }) {
                    Text(if (a11yEnabled) "管理无障碍权限" else "前往开启「PocketAI 手机控制服务」")
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("2. 手机消息与通知读取权限", fontWeight = FontWeight.Bold)
                Text(
                    text = if (notifEnabled) "状态：已开启（AI 可直接看到微信/QQ/短信新消息并快捷回复）"
                    else "状态：未开启（开启后可让小智播报并直接回复手机收到的消息）",
                    color = if (notifEnabled) Color(0xFF34D399) else Color(0xFFFBBF24),
                    style = MaterialTheme.typography.bodySmall
                )
                Button(onClick = {
                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }) {
                    Text(if (notifEnabled) "管理通知读取权限" else "前往开启「PocketAI 消息通知读取服务」")
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("3. 让小智提前学习手机上的任何 App", fontWeight = FontWeight.Bold)
                Text(
                    "输入手机里任意 App 名称（或直接语音说「小智，学习一下小红书」），小智会自己打开探索界面、结合视觉识图记住按钮和路径，以后操作更快更准。",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFCBD5E1)
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = appToLearn,
                        onValueChange = { appToLearn = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("输入 App 名（如：微信、小红书、淘宝）") },
                        singleLine = true
                    )
                    Button(
                        onClick = {
                            val name = appToLearn.trim()
                            if (name.isNotEmpty()) {
                                orchestrator.learnApp(name)
                                lastTestOutput = "已派出小智去学习「$name」，请等待小智自主探索并保存笔记"
                                appToLearn = ""
                            }
                        }
                    ) { Text("去学习") }
                }
                if (learnedApps.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "已学会的 App 笔记（${learnedApps.size} 个，打开时自动回忆）",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF34D399)
                    )
                    for (item in learnedApps) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.appName, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        item.summary,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFFCBD5E1)
                                    )
                                    if (item.tabsAndMenus.isNotBlank()) {
                                        Text(
                                            "导航/图标：${item.tabsAndMenus}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFF94A3B8)
                                        )
                                    }
                                    if (item.commonFlows.isNotBlank()) {
                                        Text(
                                            "路径：${item.commonFlows}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFF94A3B8)
                                        )
                                    }
                                }
                                IconButton(onClick = {
                                    orchestrator.appKnowledge.delete(item.packageName.ifEmpty { item.appName })
                                }) {
                                    Icon(Icons.Default.Delete, contentDescription = "删除笔记")
                                }
                            }
                        }
                    }
                }
            }
        }

        Text("快速本地工具自测", fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                modifier = Modifier.weight(1f),
                onClick = {
                    scope.launch {
                        val r = orchestrator.toolExecutor.execute("get_screen_elements", "{}")
                        lastTestOutput = "${r.summary}\n${r.payloadJson.take(360)}"
                    }
                }
            ) { Text("读取屏幕") }
            OutlinedButton(
                modifier = Modifier.weight(1f),
                onClick = {
                    scope.launch {
                        val r = orchestrator.toolExecutor.execute("read_notifications", "{}")
                        lastTestOutput = "${r.summary}\n${r.payloadJson.take(360)}"
                    }
                }
            ) { Text("读取消息") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                modifier = Modifier.weight(1f),
                onClick = {
                    orchestrator.sendManualText("帮我画一幅可爱的日落海边帆船画")
                    lastTestOutput = "已发送画画指令，请切回「对话」页和小智屏幕查看画作"
                }
            ) { Text("测试画画") }
            OutlinedButton(
                modifier = Modifier.weight(1f),
                onClick = {
                    scope.launch {
                        val r = orchestrator.toolExecutor.execute("open_app", "{\"app_name\":\"微信\"}")
                        lastTestOutput = r.summary
                    }
                }
            ) { Text("打开微信") }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = lastTestOutput,
                modifier = Modifier.padding(12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFCBD5E1)
            )
        }
    }
}

@Composable
private fun SettingsTab(orchestrator: PocketOrchestrator) {
    val cfg by orchestrator.settings.config.collectAsState()
    val link by orchestrator.linkStatus.collectAsState()
    val envSyncStatus by orchestrator.envSyncStatus.collectAsState()
    val wifiSyncStatus by orchestrator.wifiSyncStatus.collectAsState()
    var wifiSsid by remember { mutableStateOf("") }
    var wifiPassword by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("屏幕 6 位配对码 & 加密 .env 同步", fontWeight = FontWeight.Bold)
                Text(
                    "小智连上手机后会在屏幕上自动显示 6 位随机数字配对码，输入后即可用硬件 AES-256-GCM 加密互传 .env 与修改 Wi-Fi。",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFCBD5E1)
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = cfg.pairPin,
                        onValueChange = { v ->
                            val digits = v.filter { it.isDigit() }.take(6)
                            orchestrator.settings.update { it.copy(pairPin = digits) }
                        },
                        label = { Text("输入屏幕 6 位数字配对码") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = { orchestrator.requestShowPinOnEsp32() }) {
                        Text("重显配对码")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = { orchestrator.pullEncryptedEnvFromEsp32() }
                    ) { Text("从 ESP32 拉取") }
                    Button(
                        modifier = Modifier.weight(1f),
                        onClick = { orchestrator.pushEncryptedEnvToEsp32() }
                    ) { Text("加密推送 .env") }
                }
                Text(
                    text = "同步状态：$envSyncStatus",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF34D399)
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("修改 ESP32 Wi-Fi 配置", fontWeight = FontWeight.Bold)
                Text(
                    text = if (link.connected && link.esp32WifiSsid.isNotBlank())
                        "ESP32 当前 Wi-Fi：${link.esp32WifiSsid}（${link.esp32Ip}）"
                    else if (link.connected)
                        "ESP32 已连接（${link.esp32Ip}）"
                    else
                        "ESP32 尚未连接（连上后即可远程修改其 Wi-Fi）",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF94A3B8)
                )
                ConfigField("新的 2.4GHz Wi-Fi 名称 (SSID)", wifiSsid) { wifiSsid = it }
                ConfigField("新的 Wi-Fi 密码", wifiPassword, secret = true) { wifiPassword = it }
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { orchestrator.updateEsp32Wifi(wifiSsid, wifiPassword) }
                ) {
                    Text("加密下发并立即切换 ESP32 Wi-Fi")
                }
                Text(
                    text = "Wi-Fi 状态：$wifiSyncStatus",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF38BDF8)
                )
            }
        }

        Text("通道选择", fontWeight = FontWeight.Bold)
        ProviderRow("LLM", cfg.llmProvider, listOf("auto", "volcengine", "gemini", "openai")) { v ->
            orchestrator.settings.update { it.copy(llmProvider = v) }
        }
        ProviderRow("STT", cfg.sttProvider, listOf("auto", "volcengine", "groq", "openai")) { v ->
            orchestrator.settings.update { it.copy(sttProvider = v) }
        }
        ProviderRow("TTS", cfg.ttsProvider, listOf("auto", "volcengine", "gemini", "openai", "system")) { v ->
            orchestrator.settings.update { it.copy(ttsProvider = v) }
        }

        Text("语速：${"%.2f".format(cfg.speechSpeed)}x", style = MaterialTheme.typography.bodySmall)
        Slider(
            value = cfg.speechSpeed,
            onValueChange = { v -> orchestrator.settings.update { it.copy(speechSpeed = v) } },
            valueRange = 0.6f..1.8f
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("操作手机/画画时实时语音播报进度", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = cfg.voiceNarrateTools,
                onCheckedChange = { v -> orchestrator.settings.update { it.copy(voiceNarrateTools = v) } }
            )
        }

        Text("小智人设与写作风格提示词", fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = cfg.systemPrompt,
            onValueChange = { v -> orchestrator.settings.update { it.copy(systemPrompt = v) } },
            label = { Text("System Prompt（控制说话风格与写作表现力）") },
            minLines = 4,
            maxLines = 8,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedButton(onClick = {
            orchestrator.settings.update { it.copy(systemPrompt = AppConfig.DEFAULT_SYSTEM_PROMPT) }
        }) {
            Text("一键恢复推荐高质量人设/写作提示词")
        }

        Text("火山引擎（方舟 LLM + 豆包语音 + 绘画）", fontWeight = FontWeight.Bold)
        ConfigField("VOLC_LLM_API_KEY", cfg.volcLlmApiKey, secret = true) { v ->
            orchestrator.settings.update { it.copy(volcLlmApiKey = v) }
        }
        ConfigField("VOLC_LLM_MODEL (如 doubao-seed-1-6-flash-250828)", cfg.volcLlmModel) { v ->
            orchestrator.settings.update { it.copy(volcLlmModel = v) }
        }
        ConfigField("火山绘画模型 (如 doubao-seedream-3-0-t2i-250415)", cfg.volcImageModel) { v ->
            orchestrator.settings.update { it.copy(volcImageModel = v) }
        }
        ConfigField("VOLC_APP_ID", cfg.volcAppId) { v ->
            orchestrator.settings.update { it.copy(volcAppId = v) }
        }
        ConfigField("VOLC_ACCESS_TOKEN", cfg.volcAccessToken, secret = true) { v ->
            orchestrator.settings.update { it.copy(volcAccessToken = v) }
        }
        ConfigField("VOLC_TTS_VOICE", cfg.volcTtsVoice) { v ->
            orchestrator.settings.update { it.copy(volcTtsVoice = v) }
        }

        Text("Google Gemini / Groq / OpenAI", fontWeight = FontWeight.Bold)
        ConfigField("Gemini API Key", cfg.geminiApiKey, secret = true) { v ->
            orchestrator.settings.update { it.copy(geminiApiKey = v) }
        }
        ConfigField("Gemini Model", cfg.geminiModel) { v ->
            orchestrator.settings.update { it.copy(geminiModel = v) }
        }
        ConfigField("Groq API Key (Whisper STT)", cfg.groqApiKey, secret = true) { v ->
            orchestrator.settings.update { it.copy(groqApiKey = v) }
        }
        ConfigField("OpenAI Compatible Base URL", cfg.openaiBaseUrl) { v ->
            orchestrator.settings.update { it.copy(openaiBaseUrl = v) }
        }
        ConfigField("OpenAI API Key", cfg.openaiApiKey, secret = true) { v ->
            orchestrator.settings.update { it.copy(openaiApiKey = v) }
        }

        Text("ESP32 连接（留空则自动发现）", fontWeight = FontWeight.Bold)
        ConfigField("手动指定 ESP32 IP（可选）", cfg.manualEsp32Ip) { v ->
            orchestrator.settings.update { it.copy(manualEsp32Ip = v) }
        }
        Button(onClick = { orchestrator.linkClient.reconnectNow() }) {
            Text("立即重新连接 ESP32")
        }
    }
}

@Composable
private fun ProviderRow(label: String, selected: String, options: List<String>, onSelect: (String) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Color(0xFF94A3B8))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { opt ->
                FilterChip(
                    selected = selected == opt,
                    onClick = { onSelect(opt) },
                    label = { Text(opt) }
                )
            }
        }
    }
}

@Composable
private fun ConfigField(
    label: String,
    value: String,
    secret: Boolean = false,
    onChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth()
    )
}
