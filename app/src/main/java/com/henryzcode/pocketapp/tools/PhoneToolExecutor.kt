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

    @Volatile
    private var lastInjectedGuidePkg: String = ""

    fun resetTurnState() {
        lastInjectedGuidePkg = ""
    }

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
        "可选简短播报(≤12字,如'点了张三,进聊天';多数留空)"
    )

    fun toolDefinitionsJson(): JSONArray {
        val arr = JSONArray()
        arr.put(toolDef(
            "read_notifications",
            "静默读通知栏新消息(微信/QQ/短信)",
            mapOf(
                "app_filter" to Pair("string", "应用或联系人过滤"),
                "limit" to Pair("integer", "最多条数,默认15")
            ),
            emptyList()
        ))
        arr.put(toolDef(
            "reply_notification",
            "从通知栏直接回复消息",
            mapOf(
                "target" to Pair("string", "通知key/发件人/应用名"),
                "reply_text" to Pair("string", "回复内容"),
                "speak" to speakParam
            ),
            listOf("target", "reply_text")
        ))
        arr.put(toolDef(
            "get_screen_elements",
            "静默读当前屏元素(I输入 B可点 T文本,含[idx]坐标)。目标在屏上直接点,禁播报。",
            emptyMap(),
            emptyList()
        ))
        arr.put(toolDef(
            "look_at_screen",
            "视觉截屏看图识无文字图标/画布并返回坐标(x,y)。控件树找不到按键或学新App时用。",
            mapOf(
                "question" to Pair("string", "要找的按钮/图标或布局问题")
            ),
            listOf("question")
        ))
        arr.put(toolDef(
            "list_installed_apps",
            "列出手机已装可启动App及[已学]标记",
            mapOf("query" to Pair("string", "关键词过滤,留空查全部")),
            emptyList()
        ))
        arr.put(toolDef(
            "save_app_knowledge",
            "永久保存学到的App布局、图标与路径笔记",
            mapOf(
                "app_name" to Pair("string", "应用名"),
                "package_name" to Pair("string", "包名,留空自动取当前前台"),
                "summary" to Pair("string", "首页结构简述"),
                "tabs_and_menus" to Pair("string", "标签页与图标含义"),
                "common_flows" to Pair("string", "常用入口路径")
            ),
            listOf("app_name", "summary")
        ))
        arr.put(toolDef(
            "get_app_knowledge",
            "查阅已保存的App学习笔记",
            mapOf("query" to Pair("string", "应用名或包名,留空列全部")),
            emptyList()
        ))
        arr.put(toolDef(
            "click_element",
            "点屏幕目标(B或T均可)。建议同时传idx与text防误点。",
            mapOf(
                "idx" to Pair("integer", "元素编号idx"),
                "res_id" to Pair("string", "资源ID"),
                "text" to Pair("string", "可见文字或描述"),
                "speak" to speakParam
            ),
            emptyList()
        ))
        arr.put(toolDef(
            "input_text",
            "向输入框填文字(auto_send=true自动提交)",
            mapOf(
                "text" to Pair("string", "输入内容"),
                "idx" to Pair("integer", "输入框idx"),
                "target_hint" to Pair("string", "输入框提示词/resId"),
                "auto_send" to Pair("boolean", "自动点发送/搜索"),
                "speak" to speakParam
            ),
            listOf("text")
        ))
        arr.put(toolDef(
            "click_xy",
            "点击像素坐标(x,y)",
            mapOf(
                "x" to Pair("integer", "x"),
                "y" to Pair("integer", "y"),
                "speak" to speakParam
            ),
            listOf("x", "y")
        ))
        arr.put(toolDef(
            "swipe_screen",
            "滑动屏幕(up/down/left/right)",
            mapOf(
                "direction" to Pair("string", "up/down/left/right"),
                "speak" to speakParam
            ),
            listOf("direction")
        ))
        arr.put(toolDef(
            "press_navigation",
            "系统键: back/home/recents/notifications",
            mapOf(
                "action" to Pair("string", "back/home/recents/notifications"),
                "speak" to speakParam
            ),
            listOf("action")
        ))
        arr.put(toolDef(
            "open_app",
            "打开手机App(中文名或包名)",
            mapOf(
                "app_name" to Pair("string", "应用名或包名"),
                "speak" to speakParam
            ),
            listOf("app_name")
        ))
        arr.put(toolDef(
            "wait_ms",
            "静默等待毫秒(200~2000)",
            mapOf("ms" to Pair("integer", "毫秒")),
            listOf("ms")
        ))
        arr.put(toolDef(
            "draw_image",
            "云端AI画画并投屏保存",
            mapOf(
                "prompt" to Pair("string", "画面描述"),
                "title" to Pair("string", "短标题"),
                "speak" to speakParam
            ),
            listOf("prompt", "title")
        ))
        arr.put(toolDef(
            "draw_canvas",
            "内置1024x1024矢量画板作画(云端不可用时)",
            mapOf(
                "title" to Pair("string", "标题"),
                "background" to Pair("string", "背景色如#0F172A"),
                "shapes" to Pair("array", "图形数组(circle/oval/rect/round_rect/line/arc/polygon/text)"),
                "speak" to speakParam
            ),
            listOf("title", "background", "shapes")
        ))
        arr.put(toolDef(
            "open_url",
            "打开网址",
            mapOf("url" to Pair("string", "URL"), "speak" to speakParam),
            listOf("url")
        ))
        arr.put(toolDef(
            "dial_phone",
            "调起拨号",
            mapOf("number" to Pair("string", "号码"), "speak" to speakParam),
            listOf("number")
        ))
        arr.put(toolDef(
            "set_volume",
            "调媒体音量(0-100/up/down/mute)",
            mapOf("level" to Pair("string", "0-100/up/down/mute"), "speak" to speakParam),
            listOf("level")
        ))
        arr.put(toolDef(
            "set_alarm",
            "设闹钟",
            mapOf(
                "hour" to Pair("integer", "时0-23"),
                "minute" to Pair("integer", "分0-59"),
                "label" to Pair("string", "备注"),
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
        if (pkg.isNotEmpty() && pkg != lastInjectedGuidePkg) {
            val learned = appKnowledge.findByPackageOrName(pkg)
            if (learned != null) {
                lastInjectedGuidePkg = pkg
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
