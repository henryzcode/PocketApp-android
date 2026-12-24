package com.henryzcode.pocketapp.tools

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

data class CapturedMessage(
    val key: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val timestampMs: Long,
    val canReply: Boolean
)

class PocketNotificationListener : NotificationListenerService() {

    companion object {
        @Volatile
        var instance: PocketNotificationListener? = null
            private set

        private val _isEnabled = MutableStateFlow(false)
        val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

        private val recentMessages = CopyOnWriteArrayList<CapturedMessage>()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        _isEnabled.value = true
        refreshActiveNotifications()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (instance === this) instance = null
        _isEnabled.value = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val msg = extractMessage(sbn) ?: return
        recentMessages.removeAll { it.key == msg.key && it.text == msg.text }
        recentMessages.add(0, msg)
        while (recentMessages.size > 40) {
            recentMessages.removeAt(recentMessages.lastIndex)
        }
    }

    fun readNotificationsJson(appFilter: String = "", limit: Int = 15): String {
        refreshActiveNotifications()
        val filter = appFilter.trim().lowercase()
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        val arr = JSONArray()
        val list = recentMessages.filter { m ->
            filter.isEmpty() ||
                m.appName.lowercase().contains(filter) ||
                m.packageName.lowercase().contains(filter) ||
                m.title.lowercase().contains(filter)
        }.take(limit.coerceIn(1, 30))

        for (m in list) {
            arr.put(JSONObject().apply {
                put("key", m.key)
                put("app", m.appName)
                put("sender", m.title)
                put("message", m.text)
                put("time", fmt.format(Date(m.timestampMs)))
                put("can_reply", m.canReply)
            })
        }
        return JSONObject().apply {
            put("count", arr.length())
            put("messages", arr)
        }.toString()
    }

    fun replyToNotification(query: String, replyText: String): Pair<Boolean, String> {
        val q = query.trim().lowercase()
        val active = runCatching { activeNotifications }.getOrNull().orEmpty()
        val target = active.firstOrNull { sbn ->
            val msg = extractMessage(sbn) ?: return@firstOrNull false
            msg.canReply && (
                msg.key.equals(query, ignoreCase = true) ||
                    msg.title.lowercase().contains(q) ||
                    msg.appName.lowercase().contains(q)
                )
        } ?: return Pair(false, "未找到支持直接回复的通知（$query），可尝试打开对应App回复")

        val action = target.notification.actions?.firstOrNull { act ->
            !act.remoteInputs.isNullOrEmpty() && act.actionIntent != null
        } ?: return Pair(false, "该通知没有快捷回复入口")

        val remoteInputs = action.remoteInputs ?: return Pair(false, "缺少 RemoteInput")
        val bundle = Bundle()
        for (ri in remoteInputs) {
            bundle.putCharSequence(ri.resultKey, replyText)
        }
        val fillIntent = Intent()
        RemoteInput.addResultsToIntent(remoteInputs, fillIntent, bundle)
        return try {
            action.actionIntent.send(this, 0, fillIntent)
            val sender = target.notification.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            Pair(true, "已直接回复「$sender」：$replyText")
        } catch (e: Exception) {
            Pair(false, "快捷回复失败：${e.message}")
        }
    }

    private fun refreshActiveNotifications() {
        val active = runCatching { activeNotifications }.getOrNull() ?: return
        for (sbn in active.sortedByDescending { it.postTime }) {
            val msg = extractMessage(sbn) ?: continue
            if (recentMessages.none { it.key == msg.key && it.text == msg.text }) {
                recentMessages.add(0, msg)
            }
        }
        recentMessages.sortByDescending { it.timestampMs }
        while (recentMessages.size > 40) {
            recentMessages.removeAt(recentMessages.lastIndex)
        }
    }

    private fun extractMessage(sbn: StatusBarNotification): CapturedMessage? {
        val pkg = sbn.packageName ?: return null
        if (pkg == packageName || pkg == "android" || pkg == "com.android.systemui") return null
        val notif = sbn.notification ?: return null
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return null

        val extras = notif.extras ?: return null
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val text = bigText.ifEmpty {
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        }
        if (title.isEmpty() && text.isEmpty()) return null

        val appLabel = runCatching {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(pkg)

        val canReply = notif.actions?.any { !it.remoteInputs.isNullOrEmpty() && it.actionIntent != null } == true
        return CapturedMessage(
            key = sbn.key,
            packageName = pkg,
            appName = appLabel,
            title = title.take(60),
            text = text.take(180),
            timestampMs = sbn.postTime,
            canReply = canReply
        )
    }
}
