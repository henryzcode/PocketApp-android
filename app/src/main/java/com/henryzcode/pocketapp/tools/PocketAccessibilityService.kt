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

class PocketAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: PocketAccessibilityService? = null
            private set

        private val _isEnabled = MutableStateFlow(false)
        val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()
    }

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

    fun dumpScreenElements(maxNodes: Int = 45): String {
        val root = rootInActiveWindow ?: return "{\"error\":\"无法获取当前窗口，请确认无障碍服务已开启\"}"
        val arr = JSONArray()
        val rect = Rect()

        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null || arr.length() >= maxNodes) return
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val clickable = node.isClickable
            val editable = node.isEditable
            if (text.isNotEmpty() || desc.isNotEmpty() || editable) {
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0) {
                    val obj = JSONObject().apply {
                        if (text.isNotEmpty()) put("text", text.take(40))
                        if (desc.isNotEmpty()) put("desc", desc.take(40))
                        put("x", rect.centerX())
                        put("y", rect.centerY())
                        if (clickable) put("clickable", true)
                        if (editable) put("editable", true)
                    }
                    arr.put(obj)
                }
            }
            for (i in 0 until node.childCount) {
                if (arr.length() >= maxNodes) break
                visit(node.getChild(i))
            }
        }

        visit(root)
        val result = JSONObject().apply {
            put("package", root.packageName?.toString().orEmpty())
            put("count", arr.length())
            put("elements", arr)
        }
        return result.toString()
    }

    fun clickByText(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = findMatchingNode(root, query.trim()) ?: return false

        // Prefer native accessibility click on node or its clickable parent
        var cur: AccessibilityNodeInfo? = target
        while (cur != null) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            cur = cur.parent
        }

        // Fallback: dispatch tap gesture at node center
        val rect = Rect()
        target.getBoundsInScreen(rect)
        if (rect.width() > 0 && rect.height() > 0) {
            return tapAt(rect.centerX().toFloat(), rect.centerY().toFloat())
        }
        return false
    }

    fun inputText(text: String, targetHint: String? = null): Boolean {
        val root = rootInActiveWindow ?: return false
        var field: AccessibilityNodeInfo? = null

        if (!targetHint.isNullOrBlank()) {
            field = findEditableNode(root, targetHint.trim())
        }
        if (field == null) {
            field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        }
        if (field == null) {
            field = findEditableNode(root, null)
        }
        if (field == null) return false

        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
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

    private fun findMatchingNode(node: AccessibilityNodeInfo, query: String): AccessibilityNodeInfo? {
        val t = node.text?.toString().orEmpty()
        val d = node.contentDescription?.toString().orEmpty()
        if (t.equals(query, ignoreCase = true) || d.equals(query, ignoreCase = true)) {
            return node
        }
        var partial: AccessibilityNodeInfo? = null
        if (t.contains(query, ignoreCase = true) || d.contains(query, ignoreCase = true)) {
            partial = node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val hit = findMatchingNode(child, query)
            if (hit != null) return hit
        }
        return partial
    }

    private fun findEditableNode(node: AccessibilityNodeInfo, hint: String?): AccessibilityNodeInfo? {
        if (node.isEditable) {
            if (hint.isNullOrBlank()) return node
            val t = node.text?.toString().orEmpty()
            val d = node.contentDescription?.toString().orEmpty()
            val h = node.hintText?.toString().orEmpty()
            if (t.contains(hint, true) || d.contains(hint, true) || h.contains(hint, true)) {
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
