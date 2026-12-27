package com.example.nexus.memory

import com.example.nexus.data.MemoryDao
import com.example.nexus.data.MemoryItemEntity
import kotlinx.coroutines.flow.Flow

enum class MemoryCategory(val key: String, val label: String) {
    USER_PREFERENCES("user_preferences", "User Preferences"),
    IMPORTANT_FACTS("important_facts", "Important Facts"),
    PROJECT_CONTEXT("project_context", "Project Context"),
    CONVERSATION_SUMMARIES("conversation_summaries", "Conversation Summaries"),
    TASK_HISTORY("task_history", "Task History"),
    TECHNICAL_CONFIGURATIONS("technical_configurations", "Technical Configs")
}

data class ScoredMemory(
    val item: MemoryItemEntity,
    val score: Int
)

class MemoryEngine(private val memoryDao: MemoryDao) {
    fun observeAll(): Flow<List<MemoryItemEntity>> = memoryDao.observeAll()

    suspend fun addMemory(
        category: MemoryCategory,
        title: String,
        content: String,
        tags: String = ""
    ): Long {
        val now = System.currentTimeMillis()
        return memoryDao.insert(
            MemoryItemEntity(
                category = category.key,
                title = title.trim(),
                content = content.trim(),
                tags = tags.trim(),
                createdAt = now,
                updatedAt = now
            )
        )
    }

    suspend fun updateMemory(item: MemoryItemEntity) {
        memoryDao.update(item.copy(updatedAt = System.currentTimeMillis()))
    }

    suspend fun deleteMemory(id: Long) {
        memoryDao.deleteById(id)
    }

    suspend fun search(query: String, category: MemoryCategory? = null): List<ScoredMemory> {
        val all = memoryDao.getAllOnce()
        val filtered = if (category != null) all.filter { it.category == category.key } else all
        return scoreItems(filtered, query)
    }

    suspend fun retrieveContextForPrompt(prompt: String, maxItems: Int = 5): String {
        val all = memoryDao.getAllOnce()
        if (all.isEmpty()) return ""
        val scored = scoreItems(all, prompt).take(maxItems)
        if (scored.isEmpty()) return ""
        return scored.joinToString("\n") { (item, _) ->
            "- [${item.category}] ${item.title}: ${item.content}"
        }
    }

    companion object {
        fun scoreItems(items: List<MemoryItemEntity>, query: String): List<ScoredMemory> {
            val tokens = query.lowercase()
                .split(Regex("[^a-z0-9_]+"))
                .filter { it.length >= 2 }
                .distinct()

            if (tokens.isEmpty()) {
                return items.map { ScoredMemory(it, 1) }
            }

            return items.mapNotNull { item ->
                val titleLower = item.title.lowercase()
                val contentLower = item.content.lowercase()
                val tagsLower = item.tags.lowercase()
                val catLower = item.category.lowercase()
                var score = 0
                for (tok in tokens) {
                    if (titleLower.contains(tok)) score += 4
                    if (tagsLower.contains(tok)) score += 3
                    if (contentLower.contains(tok)) score += 2
                    if (catLower.contains(tok)) score += 1
                }
                if (score > 0) ScoredMemory(item, score) else null
            }.sortedWith(compareByDescending<ScoredMemory> { it.score }.thenByDescending { it.item.updatedAt })
        }
    }
}
