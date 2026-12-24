package com.henryzcode.pocketapp.tools

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class IndexedUiElement(
    val idx: Int,
    val type: String,
    val text: String,
    val desc: String,
    val hint: String,
    val resId: String,
    val centerX: Int,
    val centerY: Int,
    val bounds: Rect,
    val clickable: Boolean,
    val editable: Boolean,
    val focused: Boolean,
    val scrollable: Boolean
)

class PocketAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: PocketAccessibilityService? = null
            private set

        private val _isEnabled = MutableStateFlow(false)
        val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()
    }

    @Volatile
    private var lastSnapshot: List<IndexedUiElement> = emptyList()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isEnabled.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On-demand tree inspection keeps CPU usage near zero
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
        }
        _isEnabled.value = false
    }

    fun dumpScreenElements(maxNodes: Int = 120): String {
        val roots = collectActiveRoots()
        if (roots.isEmpty()) {
            return "{\"error\":\"无法获取当前窗口，请确认无障碍服务已开启\"}"
        }

        val dm = resources.displayMetrics
        val elements = mutableListOf<IndexedUiElement>()
        val rect = Rect()
        val seenKeys = HashSet<String>()

        fun shortResId(full: String?): String {
            if (full.isNullOrBlank()) return ""
            val slash = full.lastIndexOf('/')
            return if (slash >= 0 && slash + 1 < full.length) full.substring(slash + 1) else full
        }

        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || elements.size >= maxNodes || depth > 28) return
            if (!node.isVisibleToUser) return

            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val hint = node.hintText?.toString()?.trim().orEmpty()
            val resId = shortResId(node.viewIdResourceName)
            val cls = node.className?.toString().orEmpty()
            val clickable = node.isClickable
            val editable = node.isEditable || cls.contains("EditText", ignoreCase = true)
            val scrollable = node.isScrollable
            val focused = node.isFocused

            val useful = text.isNotEmpty() || desc.isNotEmpty() || hint.isNotEmpty() ||
                editable || (clickable && resId.isNotEmpty())

            if (useful) {
                node.getBoundsInScreen(rect)
                if (rect.width() > 4 && rect.height() > 4 &&
                    rect.right > 0 && rect.bottom > 0 &&
                    rect.left < dm.widthPixels && rect.top < dm.heightPixels
                ) {
                    val dedupKey = "${rect.centerX() / 8}_${rect.centerY() / 8}_${text.take(20)}_${desc.take(20)}_$editable"
                    if (seenKeys.add(dedupKey)) {
                        val kind = when {
                            editable -> "input"
                            clickable || cls.contains("Button", true) -> "button"
                            scrollable -> "list"
                            else -> "text"
                        }
                        elements.add(
                            IndexedUiElement(
                                idx = elements.size,
                                type = kind,
                                text = text.take(120),
                                desc = desc.take(80),
                                hint = hint.take(60),
                                resId = resId.take(40),
                                centerX = rect.centerX(),
                                centerY = rect.centerY(),
                                bounds = Rect(rect),
                                clickable = clickable,
                                editable = editable,
                                focused = focused,
                                scrollable = scrollable
                            )
                        )
                    }
                }
            }
            for (i in 0 until node.childCount) {
                if (elements.size >= maxNodes) break
                visit(node.getChild(i), depth + 1)
            }
        }

        for (r in roots) {
            visit(r, 0)
        }

        // Sort naturally top-to-bottom, left-to-right so chat messages & inputs read in order
        val sorted = elements.sortedWith(compareBy<IndexedUiElement> { it.centerY / 24 }.thenBy { it.centerX })
            .mapIndexed { i, e -> e.copy(idx = i) }
        lastSnapshot = sorted

        val arr = JSONArray()
        for (e in sorted) {
            arr.put(JSONObject().apply {
                put("idx", e.idx)
                put("type", e.type)
                if (e.text.isNotEmpty()) put("text", e.text)
                if (e.desc.isNotEmpty()) put("desc", e.desc)
                if (e.hint.isNotEmpty()) put("hint", e.hint)
                if (e.resId.isNotEmpty()) put("resId", e.resId)
                put("x", e.centerX)
                put("y", e.centerY)
                if (e.clickable) put("clickable", true)
                if (e.editable) put("editable", true)
                if (e.focused) put("focused", true)
            })
        }

        val activePkg = rootInActiveWindow?.packageName?.toString()
            ?: roots.firstOrNull()?.packageName?.toString().orEmpty()
        return JSONObject().apply {
            put("package", activePkg)
            put("screen", "${dm.widthPixels}x${dm.heightPixels}")
            put("count", arr.length())
            put("elements", arr)
        }.toString()
    }

    fun clickByIndex(idx: Int): Pair<Boolean, String> {
        val el = lastSnapshot.firstOrNull { it.idx == idx }
            ?: return Pair(false, "未找到编号 $idx，请先重新读取屏幕")
        val ok = tapAt(el.centerX.toFloat(), el.centerY.toFloat())
        val label = el.text.ifEmpty { el.desc.ifEmpty { el.resId.ifEmpty { "#$idx" } } }
        return Pair(ok, if (ok) "已点击「$label」" else "点击「$label」失败")
    }

    fun clickByResId(resIdQuery: String): Boolean {
        val q = resIdQuery.trim()
        if (q.isEmpty()) return false
        for (root in collectActiveRoots()) {
            val hit = findNodeByResId(root, q)
            if (hit != null && clickNodeOrTap(hit)) return true
        }
        val cached = lastSnapshot.firstOrNull { it.resId.contains(q, ignoreCase = true) }
        if (cached != null) {
            return tapAt(cached.centerX.toFloat(), cached.centerY.toFloat())
        }
        return false
    }

    fun clickByText(query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return false
        val roots = collectActiveRoots()
        // 1) Exact match across active windows first
        for (root in roots) {
            val exact = findMatchingNode(root, q, exactOnly = true)
            if (exact != null && clickNodeOrTap(exact)) return true
        }
        // 2) Partial substring match
        for (root in roots) {
            val partial = findMatchingNode(root, q, exactOnly = false)
            if (partial != null && clickNodeOrTap(partial)) return true
        }
        return false
    }

    fun inputText(
        text: String,
        targetHint: String? = null,
        targetIdx: Int = -1,
        autoClickSend: Boolean = false
    ): Pair<Boolean, String> {
        val roots = collectActiveRoots()
        var field: AccessibilityNodeInfo? = null

        if (targetIdx >= 0) {
            val cached = lastSnapshot.firstOrNull { it.idx == targetIdx }
            if (cached != null) {
                tapAt(cached.centerX.toFloat(), cached.centerY.toFloat())
                Thread.sleep(180)
                field = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            }
        }
        if (field == null && !targetHint.isNullOrBlank()) {
            for (r in roots) {
                field = findEditableNode(r, targetHint.trim())
                if (field != null) break
            }
        }
        if (field == null) {
            field = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        }
        if (field == null) {
            for (r in roots) {
                field = findEditableNode(r, null)
                if (field != null) break
            }
        }
        if (field == null) return Pair(false, "未找到可用的输入框")

        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val typed = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!typed) return Pair(false, "输入框拒绝写入文字")

        if (autoClickSend) {
            Thread.sleep(160)
            val sent = clickByText("发送") || clickByText("Send") ||
                clickByText("搜索") || clickByResId("send")
            return if (sent) Pair(true, "已输入「$text」并点击发送")
            else Pair(true, "已输入「$text」，但未自动找到发送键，请读取屏幕确认按钮")
        }
        return Pair(true, "已输入「$text」")
    }

    fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 60)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 320): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(100, 1500))
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun navigate(action: String): Boolean {
        return when (action.lowercase()) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            else -> false
        }
    }

    private fun collectActiveRoots(): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        rootInActiveWindow?.let { list.add(it) }
        runCatching {
            for (w in windows.orEmpty()) {
                val r = w.root ?: continue
                if (list.none { it == r }) list.add(r)
            }
        }
        return list
    }

    private fun clickNodeOrTap(target: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = target
        while (cur != null) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            cur = cur.parent
        }
        val rect = Rect()
        target.getBoundsInScreen(rect)
        if (rect.width() > 0 && rect.height() > 0) {
            return tapAt(rect.centerX().toFloat(), rect.centerY().toFloat())
        }
        return false
    }

    private fun findNodeByResId(node: AccessibilityNodeInfo, query: String): AccessibilityNodeInfo? {
        val id = node.viewIdResourceName.orEmpty()
        if (id.contains(query, ignoreCase = true) && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val hit = findNodeByResId(child, query)
            if (hit != null) return hit
        }
        return null
    }

    private fun findMatchingNode(
        node: AccessibilityNodeInfo,
        query: String,
        exactOnly: Boolean
    ): AccessibilityNodeInfo? {
        if (node.isVisibleToUser) {
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            val h = node.hintText?.toString()?.trim().orEmpty()
            if (exactOnly) {
                if (t.equals(query, true) || d.equals(query, true)) return node
            } else {
                if (t.contains(query, true) || d.contains(query, true) || h.contains(query, true)) {
                    return node
                }
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val hit = findMatchingNode(child, query, exactOnly)
            if (hit != null) return hit
        }
        return null
    }

    private fun findEditableNode(node: AccessibilityNodeInfo, hint: String?): AccessibilityNodeInfo? {
        val cls = node.className?.toString().orEmpty()
        if ((node.isEditable || cls.contains("EditText", true)) && node.isVisibleToUser) {
            if (hint.isNullOrBlank()) return node
            val t = node.text?.toString().orEmpty()
            val d = node.contentDescription?.toString().orEmpty()
            val h = node.hintText?.toString().orEmpty()
            val id = node.viewIdResourceName.orEmpty()
            if (t.contains(hint, true) || d.contains(hint, true) ||
                h.contains(hint, true) || id.contains(hint, true)
            ) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val hit = findEditableNode(child, hint)
            if (hit != null) return hit
        }
        return null
    }
}
