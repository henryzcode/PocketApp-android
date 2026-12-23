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
    val payloadJson: String
)

class PhoneToolExecutor(private val context: Context) {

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
            "open_app",
            "打开手机上的指定应用（支持中文名如微信、高德地图、抖音、设置，或英文包名）。",
            mapOf("app_name" to Pair("string", "要打开的应用名称或包名")),
            listOf("app_name")
        ))
        arr.put(toolDef(
            "get_screen_elements",
            "读取当前手机屏幕上的可见文字、按钮、输入框和坐标，操作界面前优先调用。",
            emptyMap(),
            emptyList()
        ))
        arr.put(toolDef(
            "click_element",
            "根据文字或描述点击当前屏幕上的按钮或条目。",
            mapOf("text" to Pair("string", "按钮或元素上的文字")),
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
            "在屏幕上滑动（例如向上滑翻页、向下滑刷新）。",
            mapOf("direction" to Pair("string", "方向: up, down, left, right")),
            listOf("direction")
        ))
        arr.put(toolDef(
            "input_text",
            "在当前聚焦或指定提示词的输入框中填入文字。",
            mapOf(
                "text" to Pair("string", "要输入的文字"),
                "target_hint" to Pair("string", "可选：输入框提示词或名称")
            ),
            listOf("text")
        ))
        arr.put(toolDef(
            "press_navigation",
            "执行系统导航操作：返回(back)、回桌面(home)、最近任务(recents)、下拉通知栏(notifications)。",
            mapOf("action" to Pair("string", "back / home / recents / notifications")),
            listOf("action")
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

    fun execute(name: String, argsJson: String): ToolResult {
        val args = runCatching { JSONObject(argsJson) }.getOrDefault(JSONObject())
        return when (name) {
            "open_app" -> openApp(args.optString("app_name"))
            "get_screen_elements" -> getScreenElements()
            "click_element" -> clickElement(args.optString("text"))
            "click_xy" -> clickXy(args.optInt("x", -1), args.optInt("y", -1))
            "swipe_screen" -> swipeScreen(args.optString("direction", "up"))
            "input_text" -> inputText(args.optString("text"), args.optString("target_hint", ""))
            "press_navigation" -> pressNavigation(args.optString("action", "back"))
            "open_url" -> openUrl(args.optString("url"))
            "dial_phone" -> dialPhone(args.optString("number"))
            "set_volume" -> setVolume(args.optString("level"))
            "set_alarm" -> setAlarm(args.optInt("hour", 8), args.optInt("minute", 0), args.optString("label", "小智闹钟"))
            else -> ToolResult(false, "未知工具: $name", "{\"error\":\"unknown tool\"}")
        }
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

        // 1) Direct package or curated alias
        val directPkg = commonAppPackages[query.lowercase()] ?: query
        pm.getLaunchIntentForPackage(directPkg)?.let { intent ->
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return ToolResult(true, "已打开 $query", "{\"ok\":true,\"package\":\"$directPkg\"}")
        }

        // 2) Fuzzy match installed launcher apps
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
        return ToolResult(true, "已读取当前屏幕", json)
    }

    private fun clickElement(text: String): ToolResult {
        val svc = PocketAccessibilityService.instance
            ?: return ToolResult(false, "请先在手机开启无障碍服务", "{\"error\":\"accessibility service disabled\"}")
        val ok = svc.clickByText(text)
        return ToolResult(ok, if (ok) "已点击「$text」" else "未找到「$text」", "{\"ok\":$ok}")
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

    private fun inputText(text: String, hint: String): ToolResult {
        val svc = PocketAccessibilityService.instance
            ?: return ToolResult(false, "请先开启无障碍服务", "{\"error\":\"accessibility service disabled\"}")
        val ok = svc.inputText(text, hint.ifBlank { null })
        return ToolResult(ok, if (ok) "已输入文字" else "未找到输入框", "{\"ok\":$ok}")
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
