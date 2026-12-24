package com.henryzcode.pocketapp.tools

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.hypot

data class IndexedUiElement(
    val idx: Int,
    val type: String, // "I" = input, "B" = clickable button/item, "T" = text/message
    val text: String,
    val desc: String,
    val hint: String,
    val resId: String,
    val bounds: Rect,
    val centerX: Int,
    val centerY: Int,
    val clickable: Boolean,
    val editable: Boolean,
    val focused: Boolean,
    val nodeRef: AccessibilityNodeInfo? = null,
    val clickableRef: AccessibilityNodeInfo? = null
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

    /** True physical screen dimensions matching AccessibilityNodeInfo.getBoundsInScreen & dispatchGesture. */
    fun getScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as? WindowManager
        if (wm != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val b = wm.maximumWindowMetrics.bounds
                if (b.width() > 0 && b.height() > 0) return Pair(b.width(), b.height())
            } else {
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay?.getRealMetrics(dm)
                if (dm.widthPixels > 0 && dm.heightPixels > 0) return Pair(dm.widthPixels, dm.heightPixels)
            }
        }
        val dm = resources.displayMetrics
        return Pair(dm.widthPixels, dm.heightPixels)
    }

    /**
     * Fast, accurate screen reader:
     * - Uses true physical screen bounds (never drops bottom bars/inputs on edge-to-edge devices).
     * - Collapses leaf clickable containers (e.g. chat rows, settings items, tabs) into single
     *   labeled `B` entries so visible targets are clearly recognized as clickable.
     * - Propagates clickability from composite clickable cards to their text labels.
     * - Retains live AccessibilityNodeInfo references for pixel-perfect ACTION_CLICK & fresh bounds.
     */
    fun dumpScreenElements(maxNodes: Int = 72): String {
        val root = getActiveAppRoot()
            ?: return "error: 无法获取当前窗口，请确认无障碍服务已开启"

        val (screenW, screenH) = getScreenSize()
        val maxRawNodes = 220
        val elements = ArrayList<IndexedUiElement>(128)
        val rect = Rect()
        val seenKeys = HashSet<Long>(256)

        fun shortResId(full: String?): String {
            if (full.isNullOrEmpty()) return ""
            val slash = full.lastIndexOf('/')
            return if (slash >= 0 && slash + 1 < full.length) full.substring(slash + 1) else full
        }

        fun isHugeBackdrop(vis: Rect): Boolean {
            return vis.width() >= (screenW * 0.85f).toInt() &&
                vis.height() >= (screenH * 0.72f).toInt()
        }

        fun addElement(
            type: String,
            text: String,
            desc: String,
            hint: String,
            resId: String,
            vis: Rect,
            clickable: Boolean,
            editable: Boolean,
            focused: Boolean,
            nodeRef: AccessibilityNodeInfo,
            clickableRef: AccessibilityNodeInfo?
        ) {
            if (elements.size >= maxRawNodes) return
            if (vis.width() < 8 || vis.height() < 8) return
            val cx = vis.centerX()
            val cy = vis.centerY()
            val labelHash = (text.take(20) + "|" + desc.take(16) + "|" + resId.take(16)).hashCode().toLong()
            val key = ((cx / 8).toLong() shl 42) xor ((cy / 8).toLong() shl 22) xor
                (labelHash and 0x3FFFFFL) xor (if (editable) 1L else 0L)
            if (!seenKeys.add(key)) return

            elements.add(
                IndexedUiElement(
                    idx = elements.size,
                    type = type,
                    text = text.replace('\n', ' ').take(64),
                    desc = desc.replace('\n', ' ').take(36),
                    hint = hint.replace('\n', ' ').take(32),
                    resId = resId.take(22),
                    bounds = Rect(vis),
                    centerX = cx,
                    centerY = cy,
                    clickable = clickable,
                    editable = editable,
                    focused = focused,
                    nodeRef = nodeRef,
                    clickableRef = clickableRef
                )
            )
        }

        fun visit(node: AccessibilityNodeInfo?, depth: Int, clickableAncestor: AccessibilityNodeInfo?) {
            if (node == null || elements.size >= maxRawNodes || depth > 28) return
            if (!node.isVisibleToUser) return

            node.getBoundsInScreen(rect)
            val vis = Rect(rect)
            val hasBounds = rect.width() > 0 && rect.height() > 0
            val onScreen = hasBounds && vis.intersect(0, 0, screenW, screenH)
            if (hasBounds && !onScreen) return

            val cls = node.className?.toString().orEmpty()
            val editable = isNodeEditable(node)
            val selfClickable = isNodeClickable(node)
            val huge = onScreen && isHugeBackdrop(vis)
            val childCount = node.childCount

            // 1. Editable input field: always emit directly as "I"
            if (editable && onScreen) {
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val hint = node.hintText?.toString()?.trim().orEmpty()
                val resId = shortResId(node.viewIdResourceName)
                addElement(
                    type = "I",
                    text = text,
                    desc = desc,
                    hint = hint,
                    resId = resId,
                    vis = vis,
                    clickable = true,
                    editable = true,
                    focused = node.isFocused,
                    nodeRef = node,
                    clickableRef = node
                )
                return
            }

            // 2. Clickable leaf container (e.g., list row, tab, menu item, card without sub-buttons):
            //    Merge descendant labels into ONE clean `B` item so targets are unmistakably clickable.
            if (selfClickable && !huge && !node.isScrollable && childCount in 1..16 && onScreen) {
                val merged = tryCollectLeafContainerLabels(node, vis, screenW, screenH)
                if (merged != null) {
                    val resId = shortResId(node.viewIdResourceName)
                    val isCompactIcon = vis.width() in 28..260 && vis.height() in 28..260
                    if (merged.isNotEmpty() ||
                        (resId.isNotEmpty() && vis.width() < (screenW * 0.65f).toInt() && vis.height() < (screenH * 0.35f).toInt()) ||
                        isCompactIcon
                    ) {
                        addElement(
                            type = "B",
                            text = merged,
                            desc = if (merged.isEmpty() && resId.isEmpty()) "icon" else "",
                            hint = "",
                            resId = resId,
                            vis = vis,
                            clickable = true,
                            editable = false,
                            focused = node.isFocused,
                            nodeRef = node,
                            clickableRef = node
                        )
                    }
                    return
                }
            }

            // 3. Regular node (leaf button, composite container own text, or text/message)
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val effectiveClickable = (selfClickable && !huge) || (clickableAncestor != null)
            val resId = if (selfClickable && !huge) shortResId(node.viewIdResourceName) else ""
            val isUnlabeledIcon = selfClickable && !huge && !node.isScrollable && childCount == 0 &&
                vis.width() in 28..260 && vis.height() in 28..260

            val useful = onScreen && (
                text.isNotEmpty() ||
                    desc.isNotEmpty() ||
                    (selfClickable && !huge && !node.isScrollable && childCount == 0 && resId.isNotEmpty()) ||
                    isUnlabeledIcon
                )

            if (useful) {
                val isBtnClass = cls.endsWith("Button") || cls.endsWith("CheckBox") ||
                    cls.endsWith("Switch") || cls.endsWith("RadioButton") || cls.endsWith("ToggleButton")
                val kind = if (effectiveClickable || isBtnClass) "B" else "T"
                val clickTarget = when {
                    selfClickable && !huge -> node
                    clickableAncestor != null -> clickableAncestor
                    else -> null
                }
                addElement(
                    type = kind,
                    text = text,
                    desc = if (desc.isEmpty() && text.isEmpty() && resId.isEmpty() && isUnlabeledIcon) "icon" else desc,
                    hint = "",
                    resId = resId,
                    vis = vis,
                    clickable = effectiveClickable || isBtnClass,
                    editable = false,
                    focused = node.isFocused,
                    nodeRef = node,
                    clickableRef = clickTarget
                )
            }

            val nextAncestor = when {
                selfClickable && !huge && !node.isScrollable -> node
                else -> clickableAncestor
            }
            for (i in 0 until childCount) {
                if (elements.size >= maxRawNodes) break
                visit(node.getChild(i), depth + 1, nextAncestor)
            }
        }

        visit(root, 0, null)

        // Sort naturally top-to-bottom, left-to-right BEFORE trimming so bottom bars are never dropped
        val ordered = elements.sortedWith(
            compareBy<IndexedUiElement> { it.centerY / 32 }.thenBy { it.centerX }
        )

        val selected = if (ordered.size <= maxNodes) {
            ordered
        } else {
            val inputs = ordered.filter { it.type == "I" }
            val buttons = ordered.filter { it.type == "B" }
            val texts = ordered.filter { it.type == "T" }
            val picked = ArrayList<IndexedUiElement>(maxNodes)
            picked.addAll(inputs)
            val btnBudget = (maxNodes - picked.size).coerceAtLeast(0).coerceAtMost(76)
            if (buttons.size <= btnBudget) {
                picked.addAll(buttons)
            } else {
                // Keep top bar, bottom nav bar, and middle entries evenly
                val topKeep = 16.coerceAtMost(btnBudget / 3)
                val bottomKeep = 14.coerceAtMost(btnBudget / 3)
                val midBudget = (btnBudget - topKeep - bottomKeep).coerceAtLeast(0)
                if (topKeep > 0) picked.addAll(buttons.take(topKeep))
                val midEnd = (topKeep + midBudget).coerceAtMost((buttons.size - bottomKeep).coerceAtLeast(topKeep))
                if (midEnd > topKeep) {
                    picked.addAll(buttons.subList(topKeep, midEnd))
                }
                if (bottomKeep > 0) picked.addAll(buttons.takeLast(bottomKeep))
            }
            val textBudget = (maxNodes - picked.size).coerceAtLeast(0)
            if (textBudget > 0) picked.addAll(texts.take(textBudget))
            picked.sortedWith(compareBy<IndexedUiElement> { it.centerY / 32 }.thenBy { it.centerX })
        }

        val finalSnapshot = selected.mapIndexed { i, e -> e.copy(idx = i) }
        lastSnapshot = finalSnapshot

        val pkg = root.packageName?.toString().orEmpty()
        val sb = StringBuilder(finalSnapshot.size * 38 + 64)
        sb.append("app=").append(pkg).append(' ').append(screenW).append('x').append(screenH)
            .append(" (I=输入 B=可点 T=文本; 在屏上直接点idx)\n")
        for (e in finalSnapshot) {
            sb.append('[').append(e.idx).append("]").append(e.type)
            if (e.text.isNotEmpty()) sb.append(" \"").append(e.text).append('"')
            if (e.desc.isNotEmpty() && e.desc != e.text) sb.append(" d=\"").append(e.desc).append('"')
            if (e.hint.isNotEmpty()) sb.append(" h=\"").append(e.hint).append('"')
            // Only print id when helpful (inputs or unlabeled icons) to save LLM tokens
            if (e.resId.isNotEmpty() && (e.type == "I" || (e.text.isEmpty() && (e.desc.isEmpty() || e.desc == "icon")))) {
                sb.append(" id=").append(e.resId)
            }
            if (e.focused) sb.append("*")
            sb.append(" (").append(e.centerX).append(',').append(e.centerY).append(")\n")
        }
        return sb.toString()
    }

    fun currentPackageName(): String {
        return getActiveAppRoot()?.packageName?.toString().orEmpty()
    }

    /**
     * Android 11+ real visual screenshot (no MediaProjection popup needed).
     * Returns Triple(base64Jpeg, realScreenWidth, realScreenHeight) or null on failure / API < 30.
     */
    fun captureScreenJpegBase64(maxHeight: Int = 768): Triple<String, Int, Int>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        if (Looper.myLooper() == Looper.getMainLooper()) return null

        val (screenW, screenH) = getScreenSize()
        val latch = CountDownLatch(1)
        val resultBmp = AtomicReference<Bitmap?>(null)

        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val hb = screenshot.hardwareBuffer
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                            if (hw != null) {
                                resultBmp.set(hw.copy(Bitmap.Config.ARGB_8888, false))
                                hw.recycle()
                            }
                        } catch (_: Exception) {
                        } finally {
                            runCatching { hb.close() }
                            latch.countDown()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                }
            )
        } catch (_: Exception) {
            return null
        }

        latch.await(2500, TimeUnit.MILLISECONDS)
        val bmp = resultBmp.get() ?: return null
        return try {
            val srcW = bmp.width.coerceAtLeast(1)
            val srcH = bmp.height.coerceAtLeast(1)
            val scale = if (srcH > maxHeight) maxHeight.toFloat() / srcH.toFloat() else 1f
            val dstW = (srcW * scale).toInt().coerceAtLeast(1)
            val dstH = (srcH * scale).toInt().coerceAtLeast(1)
            val scaled = if (scale < 0.99f) Bitmap.createScaledBitmap(bmp, dstW, dstH, true) else bmp
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 68, baos)
            if (scaled !== bmp) scaled.recycle()
            val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
            Triple(b64, screenW, screenH)
        } catch (_: Exception) {
            null
        } finally {
            bmp.recycle()
        }
    }

    fun elementLabelByIndex(idx: Int): String? {
        val el = lastSnapshot.firstOrNull { it.idx == idx } ?: return null
        return el.text.ifEmpty { el.desc.ifEmpty { el.resId } }.ifEmpty { null }
    }

    /** Verifies whether snapshot[idx] matches the LLM's intended text (prevents off-by-one idx misclicks). */
    fun snapshotElementMatchesText(idx: Int, expectedText: String): Boolean {
        val q = expectedText.trim()
        if (q.isEmpty()) return true
        val el = lastSnapshot.firstOrNull { it.idx == idx } ?: return false
        return el.text.contains(q, ignoreCase = true) ||
            el.desc.contains(q, ignoreCase = true) ||
            el.resId.contains(q, ignoreCase = true) ||
            (el.text.length >= 2 && q.contains(el.text, ignoreCase = true))
    }

    fun clickByIndex(idx: Int): Pair<Boolean, String> {
        val el = lastSnapshot.firstOrNull { it.idx == idx }
            ?: return Pair(false, "未找到编号 $idx，请重新读屏")
        val label = el.text.ifEmpty { el.desc.ifEmpty { el.resId.ifEmpty { "#$idx" } } }

        // 1. Live node refresh + semantic ACTION_CLICK or fresh screen-clamped tap
        val liveNode = el.nodeRef
        if (liveNode != null && runCatching { liveNode.refresh() }.getOrDefault(false) && liveNode.isVisibleToUser) {
            if (clickNodeSmart(liveNode, el.clickableRef)) {
                return Pair(true, "点击了「$label」")
            }
        }

        // 2. If cached node became stale (page shifted/recycled), re-locate live node near old position
        val root = getActiveAppRoot()
        if (root != null && (el.text.isNotEmpty() || el.desc.isNotEmpty() || el.resId.isNotEmpty())) {
            val relocated = relocateLiveNode(root, el)
            if (relocated != null && clickNodeSmart(relocated, null)) {
                return Pair(true, "点击了「$label」")
            }
        }

        // 3. Fallback: tap clamped center coordinates
        val ok = tapAt(el.centerX.toFloat(), el.centerY.toFloat())
        return Pair(ok, if (ok) "点击了「$label」" else "点击「$label」失败")
    }

    fun clickByResId(resIdQuery: String): Pair<Boolean, String> {
        val q = resIdQuery.trim()
        if (q.isEmpty()) return Pair(false, "res_id 为空")
        val root = getActiveAppRoot()
        if (root != null) {
            val hit = findBestNodeByResId(root, q)
            if (hit != null && clickNodeSmart(hit, null)) {
                val lbl = hit.text?.toString()?.trim().orEmpty()
                    .ifEmpty { hit.contentDescription?.toString()?.trim().orEmpty() }
                    .ifEmpty { q }
                return Pair(true, "点击了「$lbl」")
            }
        }
        val cached = lastSnapshot.firstOrNull { it.resId.contains(q, ignoreCase = true) }
        if (cached != null) {
            val ok = tapAt(cached.centerX.toFloat(), cached.centerY.toFloat())
            val lbl = cached.text.ifEmpty { cached.desc.ifEmpty { q } }
            return Pair(ok, if (ok) "点击了「$lbl」" else "点击「$lbl」失败")
        }
        return Pair(false, "未找到按钮($q)")
    }

    fun clickByText(query: String): Pair<Boolean, String> {
        val q = query.trim()
        if (q.isEmpty()) return Pair(false, "文字为空")

        // 1. Live tree scored search (strongly prefers clickable exact matches over plain titles/bubbles)
        val root = getActiveAppRoot()
        if (root != null) {
            val best = findBestMatchingNode(root, q)
            if (best != null && clickNodeSmart(best, null)) {
                val lbl = best.text?.toString()?.trim().orEmpty()
                    .ifEmpty { best.contentDescription?.toString()?.trim().orEmpty() }
                    .ifEmpty { q }
                return Pair(true, "点击了「${lbl.take(24)}」")
            }
        }

        // 2. Fallback to snapshot match (handles merged container labels like "张三 | 晚上吃啥")
        val snapHit = lastSnapshot
            .filter {
                it.text.equals(q, true) || it.desc.equals(q, true) ||
                    it.text.contains(q, true) || it.desc.contains(q, true)
            }
            .maxByOrNull { e ->
                var s = 0
                if (e.text.equals(q, true) || e.desc.equals(q, true)) s += 100
                else if (e.text.startsWith(q, true) || e.desc.startsWith(q, true)) s += 60
                else s += 25
                if (e.clickable) s += 40
                if (e.type == "I") s -= 20
                s
            }
        if (snapHit != null) {
            return clickByIndex(snapHit.idx)
        }
        return Pair(false, "未找到「$q」")
    }

    fun inputText(
        text: String,
        targetHint: String? = null,
        targetIdx: Int = -1,
        autoClickSend: Boolean = false
    ): Pair<Boolean, String> {
        val root = getActiveAppRoot()
            ?: return Pair(false, "无法获取当前窗口")
        var field: AccessibilityNodeInfo? = null

        if (targetIdx >= 0) {
            val cached = lastSnapshot.firstOrNull { it.idx == targetIdx }
            if (cached != null) {
                val live = cached.nodeRef
                if (live != null && runCatching { live.refresh() }.getOrDefault(false) && isNodeEditable(live)) {
                    field = live
                } else {
                    // Could be a fake clickable search bar that reveals an EditText when clicked
                    clickByIndex(targetIdx)
                    Thread.sleep(240)
                    val newRoot = getActiveAppRoot()
                    field = newRoot?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                        ?: newRoot?.let { findEditableNode(it, null) }
                }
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
            Thread.sleep(160)
            val sent = clickByText("发送").first ||
                clickByText("Send").first ||
                clickByText("搜索").first ||
                clickByResId("send").first ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id))
            return if (sent) Pair(true, "已输入「$text」并提交")
            else Pair(true, "已输入「$text」，未自动找到发送键")
        }
        return Pair(true, "已输入「$text」")
    }

    /** Synchronous, physical-bounds-clamped touch tap (waits for OS gesture completion). */
    fun tapAt(x: Float, y: Float): Boolean {
        val (screenW, screenH) = getScreenSize()
        val safeX = x.coerceIn(2f, (screenW - 2).coerceAtLeast(2).toFloat())
        val safeY = y.coerceIn(2f, (screenH - 2).coerceAtLeast(2).toFloat())
        val path = Path().apply { moveTo(safeX, safeY) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 80)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureSync(gesture, 600L)
    }

    /** Synchronous swipe gesture clamped to true physical screen bounds. */
    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 300): Boolean {
        val (screenW, screenH) = getScreenSize()
        val maxX = (screenW - 2).coerceAtLeast(2).toFloat()
        val maxY = (screenH - 2).coerceAtLeast(2).toFloat()
        val dur = durationMs.coerceIn(120, 1200)
        val path = Path().apply {
            moveTo(x1.coerceIn(2f, maxX), y1.coerceIn(2f, maxY))
            lineTo(x2.coerceIn(2f, maxX), y2.coerceIn(2f, maxY))
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, dur)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureSync(gesture, dur + 500L)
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

    private fun dispatchGestureSync(gesture: GestureDescription, timeoutMs: Long): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return dispatchGesture(gesture, null, null)
        }
        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    completed.set(true)
                    latch.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    completed.set(false)
                    latch.countDown()
                }
            },
            Handler(Looper.getMainLooper())
        )
        if (!dispatched) return false
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return completed.get()
    }

    private fun getActiveAppRoot(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        val activeType = runCatching { active?.window?.type }.getOrNull()
        if (active != null && activeType != AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
            return active
        }
        return runCatching {
            val appWins = windows.orEmpty()
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root != null }
            appWins.sortedByDescending { it.layer }.firstOrNull { it.isFocused }?.root
                ?: appWins.maxByOrNull { it.layer }?.root
        }.getOrNull() ?: active
    }

    private fun isNodeClickable(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable) return true
        val actions = node.actionList ?: return false
        for (a in actions) {
            if (a.id == AccessibilityNodeInfo.ACTION_CLICK) return true
        }
        return false
    }

    private fun isNodeEditable(node: AccessibilityNodeInfo): Boolean {
        if (node.isEditable) return true
        val cls = node.className?.toString().orEmpty()
        return cls.endsWith("EditText") || cls.endsWith("AutoCompleteTextView")
    }

    /**
     * Collects text/desc inside a clickable container ONLY if it contains no distinct interactive
     * sub-controls (sub-buttons or inputs). Returns null if the container should NOT be collapsed.
     */
    private fun tryCollectLeafContainerLabels(
        container: AccessibilityNodeInfo,
        containerVis: Rect,
        screenW: Int,
        screenH: Int
    ): String? {
        val parts = LinkedHashSet<String>()
        val childRect = Rect()
        val containerArea = containerVis.width().toLong() * containerVis.height().toLong()
        var visited = 0

        fun scan(node: AccessibilityNodeInfo, depth: Int): Boolean {
            if (depth > 6 || visited > 32) return true
            val count = node.childCount
            for (i in 0 until count) {
                val c = node.getChild(i) ?: continue
                visited++
                if (!c.isVisibleToUser) continue
                if (isNodeEditable(c) || c.isScrollable) return false

                c.getBoundsInScreen(childRect)
                val vis = Rect(childRect)
                if (childRect.width() > 0 && childRect.height() > 0 && !vis.intersect(0, 0, screenW, screenH)) {
                    continue
                }
                if (isNodeClickable(c) && childRect.width() > 0 && childRect.height() > 0) {
                    val childArea = vis.width().toLong() * vis.height().toLong()
                    val isSameWrapper = containerArea > 0 && (childArea * 100L / containerArea) >= 72L
                    if (!isSameWrapper) return false
                }

                val t = c.text?.toString()?.trim().orEmpty().replace('\n', ' ')
                val d = c.contentDescription?.toString()?.trim().orEmpty().replace('\n', ' ')
                if (t.isNotEmpty()) parts.add(t.take(48))
                if (d.isNotEmpty() && d != t) parts.add(d.take(40))

                if (!scan(c, depth + 1)) return false
            }
            return true
        }

        val ownT = container.text?.toString()?.trim().orEmpty().replace('\n', ' ')
        val ownD = container.contentDescription?.toString()?.trim().orEmpty().replace('\n', ' ')
        if (ownT.isNotEmpty()) parts.add(ownT.take(48))
        if (ownD.isNotEmpty() && ownD != ownT) parts.add(ownD.take(40))

        if (!scan(container, 0)) return null
        return if (parts.isEmpty()) "" else parts.joinToString(" | ").take(95)
    }

    /**
     * Pixel-perfect click:
     * 1) Semantic ACTION_CLICK on target or non-huge clickable ancestor (immune to drift/scroll).
     * 2) Fresh, screen-clamped center tap fallback for WebViews/Flutter/custom touch views.
     */
    private fun clickNodeSmart(
        target: AccessibilityNodeInfo,
        preferredClickable: AccessibilityNodeInfo?
    ): Boolean {
        val (screenW, screenH) = getScreenSize()
        val rect = Rect()

        fun isNotHuge(n: AccessibilityNodeInfo): Boolean {
            n.getBoundsInScreen(rect)
            val vis = Rect(rect)
            if (!vis.intersect(0, 0, screenW, screenH)) return false
            return !(vis.width() >= (screenW * 0.85f).toInt() && vis.height() >= (screenH * 0.78f).toInt())
        }

        // 1. If target itself is clickable and not huge, perform ACTION_CLICK directly
        if (isNodeClickable(target) && isNotHuge(target)) {
            if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }

        // 2. Try preferred clickable ancestor (e.g. list item container)
        if (preferredClickable != null && preferredClickable !== target) {
            if (runCatching { preferredClickable.refresh() }.getOrDefault(false) &&
                preferredClickable.isVisibleToUser &&
                isNodeClickable(preferredClickable) &&
                isNotHuge(preferredClickable) &&
                preferredClickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            ) {
                return true
            }
        }

        // 3. Walk up to 5 parents looking for a non-huge clickable ancestor
        var cur = target.parent
        var hops = 0
        while (cur != null && hops < 5) {
            if (isNodeClickable(cur) && isNotHuge(cur)) {
                if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                break
            }
            cur = cur.parent
            hops++
        }

        // 4. Fallback: tap freshly refreshed screen-clamped center of target
        runCatching { target.refresh() }
        target.getBoundsInScreen(rect)
        val vis = Rect(rect)
        if (vis.intersect(0, 0, screenW, screenH) && vis.width() > 4 && vis.height() > 4) {
            return tapAt(vis.centerX().toFloat(), vis.centerY().toFloat())
        }
        return false
    }

    /** Re-finds a snapshot element in the live tree (handles slight layout shifts or view recycling). */
    private fun relocateLiveNode(root: AccessibilityNodeInfo, el: IndexedUiElement): AccessibilityNodeInfo? {
        val primaryText = el.text.split(" | ").firstOrNull()?.trim().orEmpty()
        val (screenW, screenH) = getScreenSize()
        val rect = Rect()
        var best: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE

        fun scan(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 28 || !node.isVisibleToUser) return
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            val id = node.viewIdResourceName.orEmpty()

            var score = 0
            if (primaryText.isNotEmpty() && (t.equals(primaryText, true) || d.equals(primaryText, true))) score += 100
            else if (primaryText.isNotEmpty() && (t.contains(primaryText, true) || d.contains(primaryText, true))) score += 50
            if (el.desc.isNotEmpty() && d.equals(el.desc, true)) score += 90
            if (el.resId.isNotEmpty() && id.endsWith("/${el.resId}")) score += 60

            if (score > 0) {
                node.getBoundsInScreen(rect)
                val vis = Rect(rect)
                if (vis.intersect(0, 0, screenW, screenH)) {
                    val dist = hypot((vis.centerX() - el.centerX).toDouble(), (vis.centerY() - el.centerY).toDouble())
                    score -= (dist / 20.0).toInt().coerceAtMost(80)
                    if (isNodeClickable(node)) score += 20
                    if (score > bestScore) {
                        bestScore = score
                        best = node
                    }
                }
            }
            for (i in 0 until node.childCount) {
                val c = node.getChild(i) ?: continue
                scan(c, depth + 1)
            }
        }

        scan(root, 0)
        return best
    }

    private fun findBestNodeByResId(root: AccessibilityNodeInfo, query: String): AccessibilityNodeInfo? {
        val (screenW, screenH) = getScreenSize()
        val rect = Rect()
        var best: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE

        fun scan(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 28 || !node.isVisibleToUser) return
            val id = node.viewIdResourceName.orEmpty()
            if (id.contains(query, ignoreCase = true)) {
                node.getBoundsInScreen(rect)
                val vis = Rect(rect)
                if (vis.intersect(0, 0, screenW, screenH) && vis.width() > 6 && vis.height() > 6) {
                    var s = if (id.endsWith("/$query", ignoreCase = true)) 100 else 50
                    if (isNodeClickable(node)) s += 40
                    if (s > bestScore) {
                        bestScore = s
                        best = node
                    }
                }
            }
            for (i in 0 until node.childCount) {
                val c = node.getChild(i) ?: continue
                scan(c, depth + 1)
            }
        }

        scan(root, 0)
        return best
    }

    /** Scored live-tree text search: prefers exact, clickable buttons/items over titles or EditTexts. */
    private fun findBestMatchingNode(root: AccessibilityNodeInfo, query: String): AccessibilityNodeInfo? {
        val (screenW, screenH) = getScreenSize()
        val rect = Rect()
        var best: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE

        fun hasClickableAncestor(node: AccessibilityNodeInfo): Boolean {
            val pRect = Rect()
            var cur = node.parent
            var hops = 0
            while (cur != null && hops < 4) {
                if (isNodeClickable(cur)) {
                    cur.getBoundsInScreen(pRect)
                    if (pRect.height() < (screenH * 0.75f).toInt()) return true
                }
                cur = cur.parent
                hops++
            }
            return false
        }

        fun scan(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 28 || !node.isVisibleToUser) return
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            val h = node.hintText?.toString()?.trim().orEmpty()

            var s = 0
            when {
                t.equals(query, true) || d.equals(query, true) -> s = 120
                t.startsWith(query, true) || d.startsWith(query, true) -> s = 75
                t.contains(query, true) || d.contains(query, true) -> s = 45
                h.equals(query, true) -> s = 35
                h.contains(query, true) -> s = 20
            }

            if (s > 0) {
                node.getBoundsInScreen(rect)
                val vis = Rect(rect)
                if (vis.intersect(0, 0, screenW, screenH) && vis.width() > 6 && vis.height() > 6) {
                    if (isNodeClickable(node)) s += 50
                    else if (hasClickableAncestor(node)) s += 35
                    val cls = node.className?.toString().orEmpty()
                    if (cls.endsWith("Button")) s += 20
                    if (isNodeEditable(node) && t.equals(query, true)) s -= 30
                    if (vis.height() >= (screenH * 0.75f).toInt()) s -= 40
                    if (s > bestScore) {
                        bestScore = s
                        best = node
                    }
                }
            }

            for (i in 0 until node.childCount) {
                val c = node.getChild(i) ?: continue
                scan(c, depth + 1)
            }
        }

        scan(root, 0)
        return best
    }

    private fun findEditableNode(node: AccessibilityNodeInfo, hint: String?): AccessibilityNodeInfo? {
        if (isNodeEditable(node) && node.isVisibleToUser) {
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
