package com.henryzcode.pocketapp.memory

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class AppKnowledge(
    val packageName: String,
    val appName: String,
    val summary: String,
    val tabsAndMenus: String = "",
    val commonFlows: String = "",
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Persistent knowledge base of phone apps Xiaozhi has explored and learned.
 * Automatically recalled whenever Xiaozhi opens or reads screens in that app.
 */
class AppKnowledgeStore(context: Context) {
    private val file = File(context.filesDir, "pocket_app_knowledge.json")
    private val gson = Gson()
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<AppKnowledge>> = _items.asStateFlow()

    @Synchronized
    fun save(
        appName: String,
        packageName: String,
        summary: String,
        tabsAndMenus: String = "",
        commonFlows: String = ""
    ): AppKnowledge {
        val cleanPkg = packageName.trim()
        val cleanName = appName.trim().ifEmpty { cleanPkg }
        val existing = _items.value.firstOrNull {
            (cleanPkg.isNotEmpty() && it.packageName.equals(cleanPkg, ignoreCase = true)) ||
                it.appName.equals(cleanName, ignoreCase = true)
        }
        val merged = AppKnowledge(
            packageName = cleanPkg.ifEmpty { existing?.packageName.orEmpty() },
            appName = cleanName,
            summary = summary.trim().ifEmpty { existing?.summary.orEmpty() }.take(320),
            tabsAndMenus = tabsAndMenus.trim().ifEmpty { existing?.tabsAndMenus.orEmpty() }.take(400),
            commonFlows = commonFlows.trim().ifEmpty { existing?.commonFlows.orEmpty() }.take(480),
            updatedAtMs = System.currentTimeMillis()
        )
        val filtered = _items.value.filterNot {
            (merged.packageName.isNotEmpty() && it.packageName.equals(merged.packageName, ignoreCase = true)) ||
                it.appName.equals(merged.appName, ignoreCase = true)
        }
        val next = (listOf(merged) + filtered).take(60)
        _items.value = next
        persist(next)
        return merged
    }

    @Synchronized
    fun findByPackageOrName(query: String): AppKnowledge? {
        val q = query.trim()
        if (q.isEmpty()) return null
        val list = _items.value
        return list.firstOrNull { it.packageName.equals(q, ignoreCase = true) }
            ?: list.firstOrNull { it.appName.equals(q, ignoreCase = true) }
            ?: list.firstOrNull {
                it.appName.contains(q, ignoreCase = true) ||
                    (it.packageName.isNotEmpty() && it.packageName.contains(q, ignoreCase = true))
            }
    }

    @Synchronized
    fun hasLearned(packageName: String, appName: String): Boolean {
        return _items.value.any {
            (packageName.isNotEmpty() && it.packageName.equals(packageName, ignoreCase = true)) ||
                it.appName.equals(appName, ignoreCase = true)
        }
    }

    @Synchronized
    fun delete(key: String) {
        val next = _items.value.filterNot {
            it.packageName.equals(key, ignoreCase = true) || it.appName.equals(key, ignoreCase = true)
        }
        _items.value = next
        persist(next)
    }

    @Synchronized
    fun all(): List<AppKnowledge> = _items.value

    fun formatCompact(k: AppKnowledge): String {
        val sb = StringBuilder(220)
        sb.append("[已学App指南·").append(k.appName).append("] ").append(k.summary)
        if (k.tabsAndMenus.isNotEmpty()) sb.append(" | 导航/图标: ").append(k.tabsAndMenus)
        if (k.commonFlows.isNotEmpty()) sb.append(" | 路径: ").append(k.commonFlows)
        return sb.toString()
    }

    private fun load(): List<AppKnowledge> {
        return try {
            if (!file.exists()) return emptyList()
            val type = object : TypeToken<List<AppKnowledge>>() {}.type
            gson.fromJson<List<AppKnowledge>>(file.readText(), type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun persist(list: List<AppKnowledge>) {
        try {
            file.writeText(gson.toJson(list))
        } catch (_: Exception) {
        }
    }
}
