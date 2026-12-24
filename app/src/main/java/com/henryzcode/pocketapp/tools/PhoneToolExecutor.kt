package com.henryzcode.pocketapp.tools

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

data class ToolResult(
    val ok: Boolean,
    val summary: String,
    val payloadJson: String,
    val artwork: RenderedArtwork? = null
)

class PhoneToolExecutor(private val context: Context) {

    /** Optional hook injected by CloudAiEngine to invoke cloud image generation from draw_image. */
    var cloudImageGenerator: (suspend (prompt: String, title: String) -> RenderedArtwork?)? = null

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

    fun toolDefinitionsJson(): JSONArray {
        val arr = JSONArray()
        arr.put(toolDef(
            "read_notifications",
            "读取手机通知栏和近期收到的消息（如微信、QQ、短信、钉钉等），返回发送者、消息内容、时间以及是否支持快捷回复。",
            mapOf(
                "app_filter" to Pair("string", "可选：按应用名或联系人过滤，例如 微信、短信、张三"),
                "limit" to Pair("integer", "可选：最多返回条数，默认 15")
            ),
            emptyList()
        ))
        arr.put(toolDef(
            "reply_notification",
            "通过通知栏快捷回复入口直接回复某条消息（无需切换界面，适合微信/短信/QQ等支持直接回复的通知）。",
            mapOf(
                "target" to Pair("string", "通知的 key、发送者姓名或应用名"),
                "reply_text" to Pair("string", "要发送的回复内容")
            ),
            listOf("target", "reply_text")
        ))
        arr.put(toolDef(
            "get_screen_elements",
            "深度读取当前手机屏幕上的所有可见元素（含消息文字、输入框 type=input、按钮 type=button、编号 idx、资源ID resId、提示词 hint 和中心坐标 x/y）。找输入框、看屏幕消息或判断按哪个键前务必先调用。",
            emptyMap(),
            emptyList()
        ))
        arr.put(toolDef(
            "click_element",
            "精准点击屏幕上的目标按钮或条目。支持传编号 idx（最精准，适合无文字图标按钮）、资源ID res_id 或按钮文字 text。",
            mapOf(
                "idx" to Pair("integer", "可选：get_screen_elements 返回的元素编号 idx"),
                "res_id" to Pair("string", "可选：按钮资源 ID 关键词，如 send、search、back"),
                "text" to Pair("string", "可选：按钮上的可见文字或描述")
            ),
            emptyList()
        ))
        arr.put(toolDef(
            "input_text",
            "向屏幕上的输入框填入文字。可指定 get_screen_elements 返回的输入框编号 idx 或提示词 target_hint，并可设 auto_send=true 自动点击发送/搜索键。",
            mapOf(
                "text" to Pair("string", "要输入的文字内容"),
                "idx" to Pair("integer", "可选：输入框的 idx 编号"),
                "target_hint" to Pair("string", "可选：输入框的提示词、文字或 resId"),
                "auto_send" to Pair("boolean", "可选：输入完成后是否自动点击发送/搜索按钮，默认 false")
            ),
            listOf("text")
        ))
        arr.put(toolDef(
            "click_xy",
            "点击屏幕上指定的像素坐标 (x, y)。",
            mapOf(
                "x" to Pair("integer", "横坐标像素"),
                "y" to Pair("integer", "纵坐标像素")
            ),
            listOf("x", "y")
        ))
        arr.put(toolDef(
            "swipe_screen",
            "在屏幕上滑动（up 上滑翻页 / down 下滑刷新 / left / right）。",
            mapOf("direction" to Pair("string", "方向: up, down, left, right")),
            listOf("direction")
        ))
        arr.put(toolDef(
            "press_navigation",
            "执行系统导航键：返回(back)、回桌面(home)、最近任务(recents)、下拉通知栏(notifications)。",
            mapOf("action" to Pair("string", "back / home / recents / notifications")),
            listOf("action")
        ))
        arr.put(toolDef(
            "open_app",
            "打开手机上的指定应用（支持中文名如微信、高德地图、抖音、短信、设置，或英文包名）。",
            mapOf("app_name" to Pair("string", "要打开的应用名称或包名")),
            listOf("app_name")
        ))
        arr.put(toolDef(
            "wait_ms",
            "等待若干毫秒（例如打开 App 后等 800~1200 毫秒让界面加载完成，再读取屏幕）。",
            mapOf("ms" to Pair("integer", "等待毫秒数，范围 200~3000")),
            listOf("ms")
        ))
        arr.put(toolDef(
            "draw_image",
            "使用云端 AI 绘画模型（火山引擎 Seedream / Gemini / OpenAI）生成精美高清画作，自动保存到手机相册并在小智屏幕展示。",
            mapOf(
                "prompt" to Pair("string", "详细的画面描述提示词（含主体、构图、光影、画风）"),
                "title" to Pair("string", "简短中文画作标题（8字以内）")
            ),
            listOf("prompt", "title")
        ))
        arr.put(toolDef(
            "draw_canvas",
            "使用内置 1024x1024 矢量画布亲自作画（零额外费用，云端绘画不可用时或画简笔画/插画/图标时调用）。画作自动保存相册并投屏到小智屏幕。",
            mapOf(
                "title" to Pair("string", "画作中文标题"),
                "background" to Pair("string", "十六进制背景色，例如 #0F172A 或 #FFF8E7"),
                "shapes" to Pair("array", "图形数组，每项为对象：type(circle/oval/rect/round_rect/line/arc/polygon/text), color(#RRGGBB), fill(bool), stroke_width, x, y, r, w, h, x1, y1, x2, y2, start_angle, sweep_angle, points([[x,y],...]), text, size")
            ),
            listOf("title", "background", "shapes")
        ))
        arr.put(toolDef(
            "open_url",
            "用手机浏览器或关联应用打开网址或链接。",
            mapOf("url" to Pair("string", "完整 URL，如 https://www.baidu.com")),
            listOf("url")
        ))
        arr.put(toolDef(
            "dial_phone",
            "打开拨号盘并填入电话号码。",
            mapOf("number" to Pair("string", "电话号码")),
            listOf("number")
        ))
        arr.put(toolDef(
            "set_volume",
            "调节手机媒体音量（0~100 百分比，或 up/down/mute）。",
            mapOf("level" to Pair("string", "0-100 数字，或 up / down / mute")),
            listOf("level")
        ))
        arr.put(toolDef(
            "set_alarm",
            "在系统时钟中设置闹钟。",
            mapOf(
                "hour" to Pair("integer", "小时 0-23"),
                "minute" to Pair("integer", "分钟 0-59"),
                "label" to Pair("string", "可选：闹钟备注")
            ),
            listOf("hour", "minute")
        ))
        return arr
    }

    /** Human-friendly spoken Chinese narration announced before executing each tool. */
    fun describeToolAction(name: String, argsJson: String): String {
        val args = runCatching { JSONObject(argsJson) }.getOrDefault(JSONObject())
        return when (name) {
            "read_notifications" -> {
                val f = args.optString("app_filter").trim()
                if (f.isNotEmpty()) "正在帮你查看${f}的新消息" else "正在帮你查看手机收到的消息"
            }
            "reply_notification" -> "正在直接回复${args.optString("target")}的消息"
            "get_screen_elements" -> "正在读取当前手机屏幕上的内容和按键"
            "click_element" -> {
                val t = args.optString("text").ifBlank { args.optString("res_id") }
                if (t.isNotBlank()) "正在点击${t}" else "正在点击目标按键"
            }
            "click_xy" -> "正在点击屏幕指定位置"
            "input_text" -> "正在往输入框填入文字"
            "swipe_screen" -> when (args.optString("direction").lowercase()) {
                "up" -> "正在向上滑动屏幕"
                "down" -> "正在向下滑动屏幕"
                "left" -> "正在向左滑动屏幕"
                "right" -> "正在向右滑动屏幕"
                else -> "正在滑动屏幕"
            }
            "press_navigation" -> when (args.optString("action").lowercase()) {
                "back" -> "正在返回上一页"
                "home" -> "正在回到手机桌面"
                "recents" -> "正在打开最近任务"
                "notifications" -> "正在下拉通知栏"
                else -> "正在执行导航操作"
            }
            "open_app" -> "正在帮你打开${args.optString("app_name")}"
            "wait_ms" -> "" // Silent brief wait
            "draw_image" -> {
                val title = args.optString("title").ifBlank { "画作" }
                "好的，正在为你绘制${title}，请稍等一下"
            }
            "draw_canvas" -> {
                val title = args.optString("title").ifBlank { "画作" }
                "好的，正在用画板为你绘制${title}"
            }
            "open_url" -> "正在为你打开网页"
            "dial_phone" -> "正在调起拨号盘"
            "set_volume" -> "正在调整手机音量"
            "set_alarm" -> "正在为你设置闹钟"
            else -> "正在执行操作"
        }
    }

    suspend fun execute(name: String, argsJson: String): ToolResult {
        val args = runCatching { JSONObject(argsJson) }.getOrDefault(JSONObject())
        return when (name) {
            "read_notifications" -> readNotifications(args.optString("app_filter", ""), args.optInt("limit", 15))
            "reply_notification" -> replyNotification(args.optString("target"), args.optString("reply_text"))
            "open_app" -> openApp(args.optString("app_name"))
            "get_screen_elements" -> getScreenElements()
            "click_element" -> clickElement(args)
            "click_xy" -> clickXy(args.optInt("x", -1), args.optInt("y", -1))
            "swipe_screen" -> swipeScreen(args.optString("direction", "up"))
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
            return ToolResult(true, "已打开 $query", "{\"ok\":true,\"package\":\"$directPkg\"}")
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
                return ToolResult(true, "已打开 $label", "{\"ok\":true,\"package\":\"$pkg\"}")
            }
        }
        return ToolResult(false, "未找到应用 $query", "{\"error\":\"app not found: $query\"}")
    }

    private fun getScreenElements(): ToolResult {
        val svc = PocketAccessibilityService.instance
            ?: return ToolResult(false, "请先在手机开启无障碍服务", "{\"error\":\"accessibility service disabled\"}")
        val json = svc.dumpScreenElements()
        return ToolResult(true, "已读取当前屏幕元素与消息", json)
    }

    private fun clickElement(args: JSONObject): ToolResult {
        val svc = PocketAccessibilityService.instance
            ?: return ToolResult(false, "请先在手机开启无障碍服务", "{\"error\":\"accessibility service disabled\"}")
        if (args.has("idx") && !args.isNull("idx")) {
            val idx = args.optInt("idx", -1)
            if (idx >= 0) {
                val (ok, msg) = svc.clickByIndex(idx)
                return ToolResult(ok, msg, JSONObject().put("ok", ok).put("message", msg).toString())
            }
        }
        val resId = args.optString("res_id").trim()
        if (resId.isNotEmpty()) {
            val ok = svc.clickByResId(resId)
            if (ok) return ToolResult(true, "已点击按钮($resId)", "{\"ok\":true}")
        }
        val text = args.optString("text").trim()
        if (text.isNotEmpty()) {
            val ok = svc.clickByText(text)
            return ToolResult(ok, if (ok) "已点击「$text」" else "未找到「$text」", "{\"ok\":$ok}")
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
        val dm = context.resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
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
        return ToolResult(ok, msg, JSONObject().put("ok", ok).put("message", msg).toString())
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
