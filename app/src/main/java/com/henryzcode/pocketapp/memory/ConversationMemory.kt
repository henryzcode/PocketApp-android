package com.henryzcode.pocketapp.memory

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class ChatEntry(
    val id: Long = System.currentTimeMillis(),
    val role: String, // "user", "assistant", "tool"
    val content: String,
    val toolName: String? = null,
    val imagePath: String? = null,
    val timestampMs: Long = System.currentTimeMillis()
)

class ConversationMemory(context: Context) {
    private val file = File(context.filesDir, "pocket_memory.json")
    private val gson = Gson()
    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<List<ChatEntry>> = _entries.asStateFlow()

    @Synchronized
    fun addUser(text: String, maxTurns: Int) {
        append(ChatEntry(role = "user", content = text), maxTurns)
    }

    @Synchronized
    fun addAssistant(text: String, maxTurns: Int) {
        append(ChatEntry(role = "assistant", content = text), maxTurns)
    }

    @Synchronized
    fun addToolLog(toolName: String, summary: String, maxTurns: Int, imagePath: String? = null) {
        append(ChatEntry(role = "tool", content = summary, toolName = toolName, imagePath = imagePath), maxTurns)
    }

    @Synchronized
    fun recentDialogueForLlm(maxTurns: Int): List<ChatEntry> {
        val dialogue = _entries.value.filter { it.role == "user" || it.role == "assistant" }
        val limit = (maxTurns.coerceAtLeast(1)) * 2
        return if (dialogue.size > limit) dialogue.takeLast(limit) else dialogue
    }

    @Synchronized
    fun clear() {
        _entries.value = emptyList()
        if (file.exists()) file.delete()
    }

    private fun append(entry: ChatEntry, maxTurns: Int) {
        val maxItems = (maxTurns.coerceAtLeast(2)) * 4
        val next = (_entries.value + entry).let { list ->
            if (list.size > maxItems) list.takeLast(maxItems) else list
        }
        _entries.value = next
        persist(next)
    }

    private fun load(): List<ChatEntry> {
        return try {
            if (!file.exists()) return emptyList()
            val type = object : TypeToken<List<ChatEntry>>() {}.type
            gson.fromJson<List<ChatEntry>>(file.readText(), type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun persist(list: List<ChatEntry>) {
        try {
            file.writeText(gson.toJson(list))
        } catch (_: Exception) {
        }
    }
}
