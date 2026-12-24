package com.henryzcode.pocketapp.tools

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.Settings
import com.henryzcode.pocketapp.memory.AppKnowledgeStore
import org.json.JSONArray
import org.json.JSONObject

data class ToolResult(
    val ok: Boolean,
    val summary: String,
    val payloadJson: String,
    val artwork: RenderedArtwork? = null
)

class PhoneToolExecutor(
    private val context: Context,
    val appKnowledge: AppKnowledgeStore
) {

    /** Optional hook injected by CloudAiEngine to invoke cloud image generation from draw_image. */
    var cloudImageGenerator: (suspend (prompt: String, title: String) -> RenderedArtwork?)? = null

    /** Optional hook injected by CloudAiEngine to analyze real screen screenshots via Vision LLM. */
    var visualScreenAnalyzer: (suspend (base64Jpeg: String, screenW: Int, screenH: Int, question: String) -> String)? = null

    private val commonAppPackages = mapOf(
        "微信" to "com.tencent.mm",
        "wechat" to "com.tencent.mm",
        "支付宝" to "com.eg.android.AlipayGphone",
        "alipay" to "com.eg.android.AlipayGphone",
        "抖音" to "com.ss.android.ugc.aweme",
        "高德地图" to "com.autonavi.minimap",
        "高德" to "com.autonavi.minimap",
        "百度地图" to "com.baidu.BaiduMap",
        "淘宝" to "com.taobao.taobao",
        "京东" to "com.jingdong.app.mall",
        "小红书" to "com.xingin.xhs",
        "哔哩哔哩" to "tv.danmaku.bili",
        "b站" to "tv.danmaku.bili",
        "网易云音乐" to "com.netease.cloudmusic",
        "qq音乐" to "com.tencent.qqmusic",
        "qq" to "com.tencent.mobileqq",
        "美团" to "com.sankuai.meituan",
        "短信" to "com.samsung.android.messaging",
        "信息" to "com.samsung.android.messaging",
        "设置" to "com.android.settings",
        "settings" to "com.android.settings",
        "相机" to "com.sec.android.app.camera",
        "电话" to "com.samsung.android.dialer",
        "浏览器" to "com.android.chrome",
        "chrome" to "com.android.chrome"
    )

    private val speakParam = Pair(
        "string",
        "可选极简口头说明（≤12字，格式如'点了张三，进聊天'/'点了发送，发消息'，禁止说'正在点击按键'；连续步骤大多留空避免烦人）"
    )

    fun toolDefinitionsJson(): JSONArray {
        val arr = JSONArray()
        arr.put(toolDef(
            "read_notifications",
            "静默读取手机通知栏和近期收到的消息（微信/QQ/短信等），返回发送者、内容、时间和是否支持直接回复。",
            mapOf(
                "app_filter" to Pair("string", "可选：按应用名或联系人过滤"),
                "limit" to Pair("integer", "可选：最多返回条数，默认 15")
            ),
            emptyList()
        ))
        arr.put(toolDef(
            "reply_notification",
            "通过通知栏直接回复某条消息（无需切换界面）。",
            mapOf(
                "target" to Pair("string", "通知的 key、发送者姓名或应用名"),
                "reply_text" to Pair("string", "要发送的回复内容"),
                "speak" to speakParam
            ),
            listOf("target", "reply_text")
        ))
        arr.put(toolDef(
            "get_screen_elements",
            "快速静默读取当前屏幕可见元素（I=输入框 B=可点条目/按钮/icon T=文本，带[idx]、id和坐标）。若目标已在屏幕上，立刻用 click_element 直接点击，不要绕路点搜索框。此步骤严禁播报。",
            emptyMap(),
            emptyList()
        ))
        arr.put(toolDef(
            "look_at_screen",
            "【视觉截屏看图】截取真实手机画面并让视觉模型识别无文字图标、图片按钮、小程序/网页界面，并返回按钮含义及准确坐标 (x,y)。当 get_screen_elements 找不到按钮、遇到 icon 图标、或学习新 App 时调用！",
            mapOf(
                "question" to Pair("string", "想在画面中找什么按钮/图标或了解什么布局，例如'找右上角发布按钮坐标和底部图标含义'")
            ),
            listOf("question")
        ))
        arr.put(toolDef(
            "list_installed_apps",
            "静默列出手机上实际安装的可启动 App（附包名和[已学]标记），用于发现和学习任何手机应用。",
            mapOf(
                "query" to Pair("string", "可选：按关键词筛选应用名，留空返回全部常用应用")
            ),
            emptyList()
        ))
        arr.put(toolDef(
            "save_app_knowledge",
            "永久保存小智学习到的某个手机 App 界面结构、导航栏、图标含义和常用操作路径，以后打开该 App 会自动回忆。",
            mapOf(
                "app_name" to Pair("string", "应用中文名或常用名，如'小红书'、'微信'"),
                "package_name" to Pair("string", "可选：包名，留空自动使用当前前台 App 包名"),
                "summary" to Pair("string", "App 核心功能与首页整体布局简述"),
                "tabs_and_menus" to Pair("string", "底部标签页、顶部栏按钮和常见无文字图标的位置与含义"),
                "common_flows" to Pair("string", "常用功能怎么进去、关键按钮叫什么/在哪等实战技巧")
            ),
            listOf("app_name", "summary")
        ))
        arr.put(toolDef(
            "get_app_knowledge",
            "读取小智之前学习并记住的手机 App 指南（留空则列出所有已学习的 App）。",
            mapOf(
                "query" to Pair("string", "可选：应用名或包名")
            ),
            emptyList()
        ))
        arr.put(toolDef(
            "click_element",
            "精准点击屏幕上的按钮、列表条目或文本（支持直接点 B 或 T）。强烈建议同时传 idx 和对应 text（系统会自动校验防误点），也可单传 idx、res_id 或 text。",
            mapOf(
                "idx" to Pair("integer", "可选：get_screen_elements 返回的元素编号 idx"),
                "res_id" to Pair("string", "可选：按钮资源 ID 关键词"),
                "text" to Pair("string", "可选：目标元素的可见文字或描述（与 idx 同传可自动防误点）"),
                "speak" to speakParam
            ),
            emptyList()
        ))
        arr.put(toolDef(
            "input_text",
            "向屏幕输入框填入文字。可指定 idx 或 target_hint，设 auto_send=true 可输入后自动点发送/搜索。",
            mapOf(
                "text" to Pair("string", "要输入的文字"),
                "idx" to Pair("integer", "可选：输入框 idx 编号"),
                "target_hint" to Pair("string", "可选：输入框提示词或 resId"),
                "auto_send" to Pair("boolean", "可选：输入后是否自动点发送/搜索，默认 false"),
                "speak" to speakParam
            ),
            listOf("text")
        ))
        arr.put(toolDef(
            "click_xy",
            "点击指定像素坐标 (x, y)。",
            mapOf(
                "x" to Pair("integer", "横坐标"),
                "y" to Pair("integer", "纵坐标"),
                "speak" to speakParam
            ),
            listOf("x", "y")
        ))
        arr.put(toolDef(
            "swipe_screen",
            "在屏幕上滑动（up / down / left / right）。",
            mapOf(
                "direction" to Pair("string", "方向: up, down, left, right"),
                "speak" to speakParam
            ),
            listOf("direction")
        ))
        arr.put(toolDef(
            "press_navigation",
            "系统导航键：back / home / recents / notifications。",
            mapOf(
                "action" to Pair("string", "back / home / recents / notifications"),
                "speak" to speakParam
            ),
            listOf("action")
        ))
        arr.put(toolDef(
            "open_app",
            "打开手机应用（支持微信、高德地图、抖音、短信、设置等中文名或包名）。",
            mapOf(
                "app_name" to Pair("string", "应用名或包名"),
                "speak" to speakParam
            ),
            listOf("app_name")
        ))
        arr.put(toolDef(
            "wait_ms",
            "静默等待若干毫秒（例如打开 App 后等 600ms 加载再读屏）。",
            mapOf("ms" to Pair("integer", "等待毫秒数，200~2000")),
            listOf("ms")
        ))
        arr.put(toolDef(
            "draw_image",
            "使用云端 AI 绘画模型生成高清画作，自动存相册并投屏到小智屏幕。",
            mapOf(
                "prompt" to Pair("string", "画面描述提示词"),
                "title" to Pair("string", "简短中文标题"),
                "speak" to speakParam
            ),
            listOf("prompt", "title")
        ))
        arr.put(toolDef(
            "draw_canvas",
            "使用内置 1024x1024 矢量画布作画（云端不可用时调用），自动存相册并投屏小智屏幕。",
            mapOf(
                "title" to Pair("string", "画作中文标题"),
                "background" to Pair("string", "十六进制背景色，如 #0F172A"),
                "shapes" to Pair("array", "图形数组：type(circle/oval/rect/round_rect/line/arc/polygon/text), color, fill, stroke_width, x, y, r, w, h, x1, y1, x2, y2, points, text, size"),
                "speak" to speakParam
            ),
            listOf("title", "background", "shapes")
        ))
        arr.put(toolDef(
            "open_url",
            "打开网址链接。",
            mapOf("url" to Pair("string", "完整 URL"), "speak" to speakParam),
            listOf("url")
        ))
        arr.put(toolDef(
            "dial_phone",
            "打开拨号盘并填入号码。",
            mapOf("number" to Pair("string", "电话号码"), "speak" to speakParam),
            listOf("number")
        ))
        arr.put(toolDef(
            "set_volume",
            "调节媒体音量（0~100 或 up/down/mute）。",
            mapOf("level" to Pair("string", "0-100 或 up/down/mute"), "speak" to speakParam),
            listOf("level")
        ))
        arr.put(toolDef(
            "set_alarm",
            "设置系统闹钟。",
            mapOf(
                "hour" to Pair("integer", "小时 0-23"),
                "minute" to Pair("integer", "分钟 0-59"),
                "label" to Pair("string", "可选：备注"),
                "speak" to speakParam
            ),
            listOf("hour", "minute")
        ))
        return arr
    }

    /** Silent compact label for ESP32's status bar only (never spoken aloud). */
    fun statusBarLabel(name: String, argsJson: String): String {
        val args = runCatching { JSONObject(argsJson) }.getOrDefault(JSONObject())
        return when (name) {
            "get_screen_elements" -> "查看界面..."
            "look_at_screen" -> "视觉看屏..."
            "read_notifications" -> "查消息..."
            "list_installed_apps" -> "查已装应用..."
            "get_app_knowledge" -> "翻阅笔记..."
            "save_app_knowledge" -> "记住${args.optString("app_name").take(6)}..."
            "wait_ms" -> ""
            "open_app" -> "打开${args.optString("app_name").take(6)}"
            "click_element" -> {
                val lbl = args.optString("text").ifBlank {
                    val idx = args.optInt("idx", -1)
                    if (idx >= 0) PocketAccessibilityService.instance?.elementLabelByIndex(idx).orEmpty() else ""
                }
                if (lbl.isNotBlank()) "点击${lbl.take(6)}" else "点击中..."
            }
            "input_text" -> "输入中..."
            "draw_image", "draw_canvas" -> "画画中..."
            else -> "执行中..."
        }
    }

    /**
     * Returns concise, LLM-authored spoken narration ("点了xx，目的") ONLY when appropriate.
     * NEVER speaks on screen-reading, visual inspection, knowledge lookup, notification-checking, or waiting!
     */
    fun extractSpokenNarration(name: String, argsJson: String): String {
        if (name == "get_screen_elements" ||
            name == "look_at_screen" ||
            name == "wait_ms" ||
            name == "read_notifications" ||
            name == "list_installed_apps" ||
            name == "get_app_knowledge" ||
            name == "save_app_knowledge"
        ) {
            return ""
        }
        val args = runCatching { JSONObject(argsJson) }.getOrDefault(JSONObject())
        val llmSpeak = args.optString("speak").trim()
        if (llmSpeak.isNotEmpty()) {
            // Filter out robotic screen-reading phrases even if model accidentally emits one
            if (llmSpeak.contains("读取屏幕") || llmSpeak.contains("查看屏幕") || llmSpeak.contains("正在截屏")) return ""
            return llmSpeak.take(20)
        }
        // Only long-running drawing gets a minimal fallback if LLM omitted speak
        return when (name) {
            "draw_image", "draw_canvas" -> {
                val t = args.optString("title").trim()
                if (t.isNotEmpty()) "开始画$t" else "开始画了"
            }
            else -> ""
        }
    }

    suspend fun execute(name: String, argsJson: String): ToolResult {
        val args = runCatching { JSONObject(argsJson) }.getOrDefault(JSONObject())
        return when (name) {
            "read_notifications" -> readNotifications(args.optString("app_filter", ""), args.optInt("limit", 15))
            "reply_notification" -> replyNotification(args.optString("target"), args.optString("reply_text"))
            "open_app" -> openApp(args.optString("app_name")).also {
                if (it.ok) kotlinx.coroutines.delay(550)
            }
            "get_screen_elements" -> getScreenElements()
            "look_at_screen" -> lookAtScreen(args.optString("question", "描述当前页面布局并标出关键按钮坐标"))
            "list_installed_apps" -> listInstalledApps(args.optString("query", ""))
            "save_app_knowledge" -> saveAppKnowledge(args)
            "get_app_knowledge" -> getAppKnowledge(args.optString("query", ""))
            "click_element" -> clickElement(args).also {
                if (it.ok) kotlinx.coroutines.delay(220)
            }
            "click_xy" -> clickXy(args.optInt("x", -1), args.optInt("y", -1)).also {
                if (it.ok) kotlinx.coroutines.delay(220)
            }
            "swipe_screen" -> swipeScreen(args.optString("direction", "up")).also {
                if (it.ok) kotlinx.coroutines.delay(280)
            }
            "input_text" -> inputText(args)
            "press_navigation" -> pressNavigation(args.optString("action", "back"))
            "wait_ms" -> {
                val ms = args.optLong("ms", 800L).coerceIn(150L, 3000L)
                kotlinx.coroutines.delay(ms)
                ToolResult(true, "等待完成", "{\"ok\":true,\"waited_ms\":$ms}")
            }
            "draw_image" -> drawImage(args.optString("prompt"), args.optString("title", "小智画作"))
            "draw_canvas" -> drawCanvas(args)
            "open_url" -> openUrl(args.optString("url"))
            "dial_phone" -> dialPhone(args.optString("number"))
            "set_volume" -> setVolume(args.optString("level"))
            "set_alarm" -> setAlarm(args.optInt("hour", 8), args.optInt("minute", 0), args.optString("label", "小智闹钟"))
            else -> ToolResult(false, "未知工具: $name", "{\"error\":\"unknown tool\"}")
        }
    }

    private fun readNotifications(appFilter: String, limit: Int): ToolResult {
        val svc = PocketNotificationListener.instance
            ?: return ToolResult(
                false,
                "未开启通知读取权限，请在手机控制页开启「PocketAI 消息通知读取服务」",
                "{\"error\":\"notification listener disabled\"}"
            )
        val json = svc.readNotificationsJson(appFilter, limit)
        return ToolResult(true, "已读取手机消息通知", json)
    }

    private fun replyNotification(target: String, replyText: String): ToolResult {
        val svc = PocketNotificationListener.instance
            ?: return ToolResult(false, "未开启通知读取权限", "{\"error\":\"notification listener disabled\"}")
        val (ok, msg) = svc.replyToNotification(target, replyText)
        return ToolResult(ok, msg, JSONObject().put("ok", ok).put("message", msg).toString())
    }

    private suspend fun drawImage(prompt: String, title: String): ToolResult {
        val gen = cloudImageGenerator
        if (gen != null) {
            val art = gen(prompt, title)
            if (art != null) {
                val galleryNote = if (art.savedToGallery) "并保存到手机相册" else ""
                return ToolResult(
                    ok = true,
                    summary = "已绘制「${art.title}」$galleryNote",
                    payloadJson = JSONObject().apply {
                        put("ok", true)
                        put("title", art.title)
                        put("saved_to_gallery", art.savedToGallery)
                        put("shown_on_esp32", true)
                    }.toString(),
                    artwork = art
                )
            }
        }
        return ToolResult(
            ok = false,
            summary = "云端绘画通道未配置或不可用，请改用 draw_canvas 矢量画板亲自作画",
            payloadJson = "{\"error\":\"cloud_image_unavailable\",\"hint\":\"call draw_canvas tool with detailed vector shapes on a 1024x1024 canvas instead\"}"
        )
    }

    private fun drawCanvas(args: JSONObject): ToolResult {
        val title = args.optString("title", "小智画作")
        val bg = args.optString("background", "#0F172A")
        val shapes = args.optJSONArray("shapes") ?: JSONArray()
        if (shapes.length() == 0) {
            return ToolResult(false, "画板图形为空", "{\"error\":\"shapes array is empty\"}")
        }
        val art = CanvasPainter.renderVectorArtwork(context, title, bg, shapes)
        val galleryNote = if (art.savedToGallery) "并保存到相册" else ""
        return ToolResult(
            ok = true,
            summary = "已用画板绘制「${art.title}」$galleryNote",
            payloadJson = JSONObject().apply {
                put("ok", true)
                put("title", art.title)
                put("saved_to_gallery", art.savedToGallery)
                put("shown_on_esp32", true)
            }.toString(),
            artwork = art
        )
    }

    private fun openApp(appName: String): ToolResult {
        val query = appName.trim()
        if (query.isEmpty()) return ToolResult(false, "应用名为空", "{\"error\":\"empty app_name\"}")
        val pm = context.packageManager

        if (query.equals("设置", true) || query.equals("settings", true)) {
            val intent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return ToolResult(true, "已打开系统设置", "{\"ok\":true,\"app\":\"设置\"}")
        }

        val directPkg = commonAppPackages[query.lowercase()] ?: query
        pm.getLaunchIntentForPackage(directPkg)?.let { intent ->
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            val note = appKnowledge.findByPackageOrName(directPkg)
                ?: appKnowledge.findByPackageOrName(query)
            val payload = JSONObject().put("ok", true).put("package", directPkg).apply {
                if (note != null) put("learned_guide", appKnowledge.formatCompact(note))
            }.toString()
            return ToolResult(true, "已打开 $query", payload)
        }

        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)
        val matched = apps.firstOrNull { info ->
            val label = info.loadLabel(pm).toString()
            label.equals(query, ignoreCase = true) ||
                label.contains(query, ignoreCase = true) ||
                info.activityInfo.packageName.contains(query, ignoreCase = true)
        }
        if (matched != null) {
            val pkg = matched.activityInfo.packageName
            val launch = pm.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                val label = matched.loadLabel(pm).toString()
                val note = appKnowledge.findByPackageOrName(pkg)
                    ?: appKnowledge.findByPackageOrName(label)
                val payload = JSONObject().put("ok", true).put("package", pkg).put("app", label).apply {
                    if (note != null) put("learned_guide", appKnowledge.formatCompact(note))
                }.toString()
                return ToolResult(true, "已打开 $label", payload)
            }
        }
        return ToolResult(
            false,
            "未找到应用 $query",
            "{\"error\":\"app not found: $query\",\"hint\":\"可调用 list_installed_apps 查手机里实际安装的应用准确名称\"}"
        )
    }

    private fun getScreenElements(): ToolResult {
        val svc = PocketAccessibilityService.instance
            ?: return ToolResult(false, "请先在手机开启无障碍服务", "{\"error\":\"accessibility service disabled\"}")
        var dump = svc.dumpScreenElements()
        val pkg = svc.currentPackageName()
        if (pkg.isNotEmpty()) {
            val learned = appKnowledge.findByPackageOrName(pkg)
            if (learned != null) {
                dump = dump + appKnowledge.formatCompact(learned) + "\n"
            }
        }
        return ToolResult(true, "已读取当前屏幕元素与消息", dump)
    }

    private suspend fun lookAtScreen(question: String): ToolResult {
        val svc = PocketAccessibilityService.instance
            ?: return ToolResult(false, "请先在手机开启无障碍服务", "{\"error\":\"accessibility service disabled\"}")
        val analyzer = visualScreenAnalyzer
            ?: return ToolResult(false, "视觉识别引擎未就绪", "{\"error\":\"visual analyzer unavailable\"}")
        val shot = svc.captureScreenJpegBase64(maxHeight = 768)
            ?: return ToolResult(
                false,
                "截屏失败（需 Android 11+ 且重启一次无障碍权限以生效）",
                "{\"error\":\"screenshot_failed\",\"hint\":\"请继续用 get_screen_elements、滑动或点击 icon 坐标完成操作\"}"
            )
        val (b64, w, h) = shot
        val answer = analyzer(b64, w, h, question)
        return ToolResult(
            ok = !answer.startsWith("ERROR:"),
            summary = "已视觉识别当前画面",
            payloadJson = JSONObject().apply {
                put("ok", !answer.startsWith("ERROR:"))
                put("screen", "${w}x${h}")
                put("visual_analysis", answer.removePrefix("ERROR:"))
            }.toString()
        )
    }

    private fun listInstalledApps(query: String): ToolResult {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)
            .map { info ->
                val label = info.loadLabel(pm).toString().trim()
                val pkg = info.activityInfo.packageName
                Pair(label, pkg)
            }
            .distinctBy { it.second }
            .filter { (label, pkg) ->
                query.isBlank() || label.contains(query, true) || pkg.contains(query, true)
            }
            .sortedBy { it.first.lowercase() }

        val sb = StringBuilder(apps.size * 28 + 48)
        sb.append("共找到 ").append(apps.size).append(" 个可启动 App：\n")
        for ((label, pkg) in apps.take(80)) {
            val tag = if (appKnowledge.hasLearned(pkg, label)) "[已学] " else ""
            sb.append(tag).append(label).append(" (").append(pkg).append(")\n")
        }
        return ToolResult(true, "已列出 ${apps.size} 个手机应用", sb.toString())
    }

    private fun saveAppKnowledge(args: JSONObject): ToolResult {
        val appName = args.optString("app_name").trim()
        val summary = args.optString("summary").trim()
        if (appName.isEmpty() || summary.isEmpty()) {
            return ToolResult(false, "缺少 app_name 或 summary", "{\"error\":\"missing app_name or summary\"}")
        }
        var pkg = args.optString("package_name").trim()
        if (pkg.isEmpty()) {
            val fgPkg = PocketAccessibilityService.instance?.currentPackageName().orEmpty()
            pkg = if (fgPkg.isNotEmpty() && fgPkg != context.packageName) {
                fgPkg
            } else {
                commonAppPackages[appName.lowercase()].orEmpty()
            }
        }
        val saved = appKnowledge.save(
            appName = appName,
            packageName = pkg,
            summary = summary,
            tabsAndMenus = args.optString("tabs_and_menus"),
            commonFlows = args.optString("common_flows")
        )
        return ToolResult(
            true,
            "已学会并保存「${saved.appName}」的使用笔记",
            JSONObject().put("ok", true).put("saved", appKnowledge.formatCompact(saved)).toString()
        )
    }

    private fun getAppKnowledge(query: String): ToolResult {
        val q = query.trim()
        if (q.isNotEmpty()) {
            val found = appKnowledge.findByPackageOrName(q)
                ?: return ToolResult(true, "尚未学习「$q」", "{\"learned\":false,\"message\":\"尚未学习该App，可直接打开探索并用 save_app_knowledge 记录\"}")
            return ToolResult(true, "已回忆「${found.appName}」笔记", appKnowledge.formatCompact(found))
        }
        val all = appKnowledge.all()
        if (all.isEmpty()) {
            return ToolResult(true, "暂未学习过任何 App", "{\"learned_count\":0,\"message\":\"目前还没有保存任何App学习笔记\"}")
        }
        val text = all.joinToString("\n") { appKnowledge.formatCompact(it) }
        return ToolResult(true, "已学习 ${all.size} 个 App", text)
    }

    private fun clickElement(args: JSONObject): ToolResult {
        val svc = PocketAccessibilityService.instance
            ?: return ToolResult(false, "请先在手机开启无障碍服务", "{\"error\":\"accessibility service disabled\"}")
        val hasIdx = args.has("idx") && !args.isNull("idx")
        val idx = if (hasIdx) args.optInt("idx", -1) else -1
        val resId = args.optString("res_id").trim()
        val text = args.optString("text").trim()
        val retryHint = "不要放弃！立刻换办法做到底：1) 重新 get_screen_elements 找同义词或 d=\"icon\" 图标按钮；2) swipe_screen 上下滑动翻找；3) 调 look_at_screen 视觉截屏找目标坐标再用 click_xy；4) 返回或换其他入口。"

        // Cross-check idx against expected text to prevent off-by-one LLM misclicks
        if (idx >= 0 && text.isNotEmpty() && !svc.snapshotElementMatchesText(idx, text)) {
            val (tOk, tMsg) = svc.clickByText(text)
            if (tOk) {
                val calMsg = "已校准并$tMsg"
                return ToolResult(true, calMsg, JSONObject().put("ok", true).put("message", calMsg).toString())
            }
        }

        if (idx >= 0) {
            val (ok, msg) = svc.clickByIndex(idx)
            if (ok) {
                return ToolResult(true, msg, JSONObject().put("ok", true).put("message", msg).toString())
            }
            // Fall through to resId / text if idx became stale
        }
        if (resId.isNotEmpty()) {
            val (ok, msg) = svc.clickByResId(resId)
            if (ok) return ToolResult(true, msg, JSONObject().put("ok", true).put("message", msg).toString())
        }
        if (text.isNotEmpty()) {
            val (ok, msg) = svc.clickByText(text)
            val payload = JSONObject().put("ok", ok).put("message", msg).apply {
                if (!ok) put("hint", retryHint)
            }.toString()
            return ToolResult(ok, msg, payload)
        }
        if (idx >= 0) {
            return ToolResult(
                false,
                "编号 $idx 无效或已失效，请重新读屏",
                JSONObject().put("ok", false).put("error", "stale idx").put("hint", retryHint).toString()
            )
        }
        return ToolResult(false, "未提供 idx、res_id 或 text", "{\"error\":\"missing target\"}")
    }

    private fun clickXy(x: Int, y: Int): ToolResult {
        val svc = PocketAccessibilityService.instance
            ?: return ToolResult(false, "请先开启无障碍服务", "{\"error\":\"accessibility service disabled\"}")
        if (x < 0 || y < 0) return ToolResult(false, "坐标无效", "{\"error\":\"invalid xy\"}")
        val ok = svc.tapAt(x.toFloat(), y.toFloat())
        return ToolResult(ok, "点击 ($x,$y)", "{\"ok\":$ok}")
    }

    private fun swipeScreen(direction: String): ToolResult {
        val svc = PocketAccessibilityService.instance
            ?: return ToolResult(false, "请先开启无障碍服务", "{\"error\":\"accessibility service disabled\"}")
        val (sw, sh) = svc.getScreenSize()
        val w = sw.toFloat()
        val h = sh.toFloat()
        val ok = when (direction.lowercase()) {
            "up" -> svc.swipe(w * 0.5f, h * 0.72f, w * 0.5f, h * 0.28f)
            "down" -> svc.swipe(w * 0.5f, h * 0.28f, w * 0.5f, h * 0.72f)
            "left" -> svc.swipe(w * 0.80f, h * 0.5f, w * 0.20f, h * 0.5f)
            "right" -> svc.swipe(w * 0.20f, h * 0.5f, w * 0.80f, h * 0.5f)
            else -> false
        }
        return ToolResult(ok, "向 $direction 滑动", "{\"ok\":$ok}")
    }

    private fun inputText(args: JSONObject): ToolResult {
        val svc = PocketAccessibilityService.instance
            ?: return ToolResult(false, "请先开启无障碍服务", "{\"error\":\"accessibility service disabled\"}")
        val text = args.optString("text")
        val hint = args.optString("target_hint", "")
        val idx = if (args.has("idx") && !args.isNull("idx")) args.optInt("idx", -1) else -1
        val autoSend = args.optBoolean("auto_send", false)
        val (ok, msg) = svc.inputText(text, hint.ifBlank { null }, idx, autoSend)
        val payload = JSONObject().put("ok", ok).put("message", msg).apply {
            if (!ok) put("hint", "不要放弃！先用 click_element 或 look_at_screen+click_xy 点开真实输入框，再调 input_text。")
        }.toString()
        return ToolResult(ok, msg, payload)
    }

    private fun pressNavigation(action: String): ToolResult {
        val svc = PocketAccessibilityService.instance
            ?: return ToolResult(false, "请先开启无障碍服务", "{\"error\":\"accessibility service disabled\"}")
        val ok = svc.navigate(action)
        return ToolResult(ok, "导航操作: $action", "{\"ok\":$ok}")
    }

    private fun openUrl(url: String): ToolResult {
        val safe = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safe)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            ToolResult(true, "已打开网页", "{\"ok\":true,\"url\":\"$safe\"}")
        } catch (e: Exception) {
            ToolResult(false, "打开网址失败", "{\"error\":\"${e.message}\"}")
        }
    }

    private fun dialPhone(number: String): ToolResult {
        val clean = number.trim()
        if (clean.isEmpty()) return ToolResult(false, "号码为空", "{\"error\":\"empty number\"}")
        return try {
            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$clean"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            ToolResult(true, "已调起拨号 $clean", "{\"ok\":true}")
        } catch (e: Exception) {
            ToolResult(false, "拨号失败", "{\"error\":\"${e.message}\"}")
        }
    }

    private fun setVolume(level: String): ToolResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return ToolResult(false, "无法访问音频服务", "{\"error\":\"no audio manager\"}")
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val target = when (level.trim().lowercase()) {
            "up", "+" -> (cur + (max / 5).coerceAtLeast(1)).coerceAtMost(max)
            "down", "-" -> (cur - (max / 5).coerceAtLeast(1)).coerceAtLeast(0)
            "mute" -> 0
            else -> {
                val pct = level.trim().toIntOrNull()?.coerceIn(0, 100)
                    ?: return ToolResult(false, "音量参数无效", "{\"error\":\"invalid volume\"}")
                ((pct / 100.0) * max).toInt().coerceIn(0, max)
            }
        }
        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
        val pctOut = if (max > 0) (target * 100 / max) else 0
        return ToolResult(true, "媒体音量已调至 $pctOut%", "{\"ok\":true,\"percent\":$pctOut}")
    }

    private fun setAlarm(hour: Int, minute: Int, label: String): ToolResult {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
                putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ToolResult(true, "已设置 %02d:%02d 闹钟".format(hour, minute), "{\"ok\":true}")
        } catch (e: Exception) {
            ToolResult(false, "设置闹钟失败", "{\"error\":\"${e.message}\"}")
        }
    }

    private fun toolDef(
        name: String,
        description: String,
        params: Map<String, Pair<String, String>>,
        required: List<String>
    ): JSONObject {
        val props = JSONObject()
        for ((k, v) in params) {
            props.put(k, JSONObject().apply {
                put("type", v.first)
                put("description", v.second)
            })
        }
        return JSONObject().apply {
            put("type", "function")
            put("function", JSONObject().apply {
                put("name", name)
                put("description", description)
                put("parameters", JSONObject().apply {
                    put("type", "object")
                    put("properties", props)
                    if (required.isNotEmpty()) put("required", JSONArray(required))
                })
            })
        }
    }
}
