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

data class IndexedUiElement(
    val idx: Int,
    val type: String, // "I" = input, "B" = button, "T" = text/message, "L" = list
    val text: String,
    val desc: String,
    val hint: String,
    val resId: String,
    val centerX: Int,
    val centerY: Int,
    val clickable: Boolean,
    val editable: Boolean,
    val focused: Boolean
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

    /**
     * Fast, ultra-compact screen reader (~25-40 ms capture, ~5x fewer LLM tokens).
     * Reads active foreground window directly and outputs concise indexed lines:
     *   [idx] I|B|T "text" desc="..." hint="..." id=... (x,y)
     */
    fun dumpScreenElements(maxNodes: Int = 55): String {
        val root = rootInActiveWindow ?: findFallbackAppRoot()
            ?: return "error: 无法获取当前窗口，请确认无障碍服务已开启"

        val dm = resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels
        val elements = ArrayList<IndexedUiElement>(maxNodes)
        val rect = Rect()
        val seenKeys = HashSet<Long>(maxNodes * 2)

        fun shortResId(full: String?): String {
            if (full.isNullOrEmpty()) return ""
            val slash = full.lastIndexOf('/')
            return if (slash >= 0 && slash + 1 < full.length) full.substring(slash + 1) else full
        }

        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || elements.size >= maxNodes || depth > 18) return
            if (!node.isVisibleToUser) return

            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val clickable = node.isClickable
            val cls = node.className?.toString().orEmpty()
            val editable = node.isEditable || cls.endsWith("EditText")
            val hint = if (editable) node.hintText?.toString()?.trim().orEmpty() else ""
            val resId = if (clickable || editable) shortResId(node.viewIdResourceName) else ""

            val useful = editable || text.isNotEmpty() || desc.isNotEmpty() ||
                (clickable && resId.isNotEmpty())

            if (useful) {
                node.getBoundsInScreen(rect)
                if (rect.width() > 6 && rect.height() > 6 &&
                    rect.right > 0 && rect.bottom > 0 &&
                    rect.left < screenW && rect.top < screenH
                ) {
                    val cx = rect.centerX()
                    val cy = rect.centerY()
                    val key = ((cx / 12).toLong() shl 40) xor ((cy / 12).toLong() shl 20) xor
                        text.take(16).hashCode().toLong() xor (if (editable) 1L else 0L)
                    if (seenKeys.add(key)) {
                        val kind = when {
                            editable -> "I"
                            clickable || cls.endsWith("Button") -> "B"
                            else -> "T"
                        }
                        elements.add(
                            IndexedUiElement(
                                idx = elements.size,
                                type = kind,
                                text = text.replace('\n', ' ').take(90),
                                desc = desc.replace('\n', ' ').take(50),
                                hint = hint.replace('\n', ' ').take(40),
                                resId = resId.take(32),
                                centerX = cx,
                                centerY = cy,
                                clickable = clickable,
                                editable = editable,
                                focused = node.isFocused
                            )
                        )
                    }
                }
            }

            val count = node.childCount
            for (i in 0 until count) {
                if (elements.size >= maxNodes) break
                visit(node.getChild(i), depth + 1)
            }
        }

        visit(root, 0)

        // Sort top-to-bottom, left-to-right so messages and inputs read naturally
        val sorted = elements.sortedWith(compareBy<IndexedUiElement> { it.centerY / 28 }.thenBy { it.centerX })
            .mapIndexed { i, e -> e.copy(idx = i) }
        lastSnapshot = sorted

        val pkg = root.packageName?.toString().orEmpty()
        val sb = StringBuilder(sorted.size * 42 + 48)
        sb.append("app=").append(pkg).append(' ').append(screenW).append('x').append(screenH)
            .append(" (I=输入框 B=按钮 T=文本)\n")
        for (e in sorted) {
            sb.append('[').append(e.idx).append("] ").append(e.type)
            if (e.text.isNotEmpty()) sb.append(" \"").append(e.text).append('"')
            if (e.desc.isNotEmpty() && e.desc != e.text) sb.append(" d=\"").append(e.desc).append('"')
            if (e.hint.isNotEmpty()) sb.append(" h=\"").append(e.hint).append('"')
            if (e.resId.isNotEmpty()) sb.append(" id=").append(e.resId)
            if (e.focused) sb.append(" *")
            sb.append(" (").append(e.centerX).append(',').append(e.centerY).append(")\n")
        }
        return sb.toString()
    }

    fun elementLabelByIndex(idx: Int): String? {
        val el = lastSnapshot.firstOrNull { it.idx == idx } ?: return null
        return el.text.ifEmpty { el.desc.ifEmpty { el.resId } }.ifEmpty { null }
    }

    fun clickByIndex(idx: Int): Pair<Boolean, String> {
        val el = lastSnapshot.firstOrNull { it.idx == idx }
            ?: return Pair(false, "未找到编号 $idx，请重新读屏")
        val ok = tapAt(el.centerX.toFloat(), el.centerY.toFloat())
        val label = el.text.ifEmpty { el.desc.ifEmpty { el.resId.ifEmpty { "#$idx" } } }
        return Pair(ok, if (ok) "点击了「$label」" else "点击「$label」失败")
    }

    fun clickByResId(resIdQuery: String): Boolean {
        val q = resIdQuery.trim()
        if (q.isEmpty()) return false
        val cached = lastSnapshot.firstOrNull { it.resId.contains(q, ignoreCase = true) }
        if (cached != null) {
            return tapAt(cached.centerX.toFloat(), cached.centerY.toFloat())
        }
        val root = rootInActiveWindow ?: return false
        val hit = findNodeByResId(root, q)
        return hit != null && clickNodeOrTap(hit)
    }

    fun clickByText(query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return false
        // Fast path: tap directly from cached snapshot if exact match exists
        val cachedExact = lastSnapshot.firstOrNull {
            it.text.equals(q, true) || it.desc.equals(q, true)
        }
        if (cachedExact != null) {
            return tapAt(cachedExact.centerX.toFloat(), cachedExact.centerY.toFloat())
        }
        val root = rootInActiveWindow ?: findFallbackAppRoot() ?: return false
        val exact = findMatchingNode(root, q, exactOnly = true)
        if (exact != null && clickNodeOrTap(exact)) return true
        val partial = findMatchingNode(root, q, exactOnly = false)
        if (partial != null && clickNodeOrTap(partial)) return true
        return false
    }

    fun inputText(
        text: String,
        targetHint: String? = null,
        targetIdx: Int = -1,
        autoClickSend: Boolean = false
    ): Pair<Boolean, String> {
        val root = rootInActiveWindow ?: findFallbackAppRoot()
            ?: return Pair(false, "无法获取当前窗口")
        var field: AccessibilityNodeInfo? = null

        if (targetIdx >= 0) {
            val cached = lastSnapshot.firstOrNull { it.idx == targetIdx }
            if (cached != null) {
                tapAt(cached.centerX.toFloat(), cached.centerY.toFloat())
                Thread.sleep(120)
                field = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            }
        }
        if (field == null && !targetHint.isNullOrBlank()) {
            field = findEditableNode(root, targetHint.trim())
        }
        if (field == null) {
            field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        }
        if (field == null) {
            field = findEditableNode(root, null)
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
            Thread.sleep(120)
            val sent = clickByText("发送") || clickByText("Send") ||
                clickByText("搜索") || clickByResId("send")
            return if (sent) Pair(true, "已输入「$text」并点击发送")
            else Pair(true, "已输入「$text」，未自动找到发送键")
        }
        return Pair(true, "已输入「$text」")
    }

    fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 50)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 280): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(100, 1200))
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

    private fun findFallbackAppRoot(): AccessibilityNodeInfo? {
        return runCatching {
            windows.orEmpty()
                .firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && it.root != null }
                ?.root
        }.getOrNull()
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
            if (exactOnly) {
                if (t.equals(query, true) || d.equals(query, true)) return node
            } else {
                val h = node.hintText?.toString()?.trim().orEmpty()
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
        if ((node.isEditable || cls.endsWith("EditText")) && node.isVisibleToUser) {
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
