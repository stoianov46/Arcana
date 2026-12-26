package com.arcana.brain.core

/**
 * What this app asked of Ollama lately, whoever asked: a chat, a helper model, a summary, the search index. [RequestCache] reads it to name what ran between two requests of a
 * chat. Kept in memory only; other programs using the same server are not seen.
 */
object OllamaLog {
    class Entry(val at: Long, val model: String, val purpose: String)

    private val entries = ArrayDeque<Entry>()

    @Synchronized
    fun record(model: String, purpose: String, at: Long = System.currentTimeMillis()) {
        entries.addLast(Entry(at, model, purpose))
        while (entries.size > 100) entries.removeFirst()
    }

    /** What started at or after [time], oldest first. */
    @Synchronized
    fun since(time: Long): List<Entry> = entries.filter { it.at >= time }
}
