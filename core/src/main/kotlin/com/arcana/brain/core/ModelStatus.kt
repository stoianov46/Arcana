package com.arcana.brain.core

/** What the machine's memory is doing, for the "waiting for the model" line: macOS reports swap through `sysctl`; elsewhere (or on any failure) it is simply unknown. */
object SystemMemory {
    /** Memory the machine really has in use (apps, system and loaded models; caches that are given back are not counted), in bytes; null when it cannot be read. */
    fun usedBytes(): Long? = runCatching {
        val os = System.getProperty("os.name").lowercase()
        val total = ModelFit.physicalMemory()
        when {
            "mac" in os -> {
                val p = ProcessBuilder("vm_stat").redirectErrorStream(true).start()
                val text = p.inputStream.bufferedReader().readText()
                p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
                usedFromVmStat(text)
            }
            "linux" in os -> java.io.File("/proc/meminfo").readLines().firstOrNull { it.startsWith("MemAvailable:") }
                ?.filter { it.isDigit() }?.toLongOrNull()?.let { total - it * 1024 }
            else -> (java.lang.management.ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean).freeMemorySize.let { total - it }
        }?.takeIf { it > 0 }
    }.getOrNull()

    /** What `vm_stat` (macOS) says is in use: active, wired and compressed pages, times the page size. */
    fun usedFromVmStat(text: String): Long? {
        val page = Regex("page size of (\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: return null
        fun pages(label: String) = Regex(Regex.escape(label) + ":\\s+(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val used = pages("Pages active") + pages("Pages wired down") + pages("Pages occupied by compressor")
        return if (used > 0) used * page else null
    }

    /** How full the swap file is, in percent, or null when unknown or when there is no swap in use. */
    fun swapPercent(): Int? = runCatching {
        val process = ProcessBuilder("sysctl", "-n", "vm.swapusage").redirectErrorStream(true).start()
        val text = process.inputStream.bufferedReader().readText()
        process.waitFor()
        parseSwap(text)
    }.getOrNull()

    /** `total = 12288.00M  used = 10872.44M  free = 1415.56M  (encrypted)` -> 88. */
    fun parseSwap(text: String): Int? {
        fun mb(key: String) = Regex("$key = ([0-9.]+)M").find(text)?.groupValues?.get(1)?.toDoubleOrNull()
        val total = mb("total") ?: return null
        val used = mb("used") ?: return null
        return if (total <= 0) null else (used * 100 / total).toInt()
    }
}

/** How busy the machine's processor is, the figure htop's bars show (all cores together). */
object SystemCpu {
    /** The share of the processor in use over the last moments, 0 to 100, or null when the system does not say (the first reading of a run may be empty). */
    fun percent(): Int? = runCatching {
        val bean = java.lang.management.ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
        bean.cpuLoad.takeIf { it >= 0 }?.let { (it * 100).toInt().coerceIn(0, 100) }
    }.getOrNull()
}

/**
 * How busy the graphics processor is, and the memory it holds, as macOS reports it to anyone (`ioreg`, no admin rights): `Device Utilization %` and `In use system memory` of the
 * accelerator. On Apple silicon this is where Ollama runs a model, so it is the real load of a run. Null on other systems, or when `ioreg` does not say.
 */
object SystemGpu {
    data class Reading(val percent: Int, val memoryBytes: Long)

    fun read(): Reading? = runCatching {
        if (!System.getProperty("os.name").orEmpty().lowercase().contains("mac")) return null
        val p = ProcessBuilder("ioreg", "-r", "-d", "1", "-c", "IOAccelerator").redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) { p.destroy(); return null }
        parse(text)
    }.getOrNull()

    /** The busiest accelerator in `ioreg` output, with its memory; null when none reports a utilization. */
    fun parse(text: String): Reading? {
        val percents = Regex("\"Device Utilization %\"=(\\d+)").findAll(text).map { it.groupValues[1].toInt() }.toList()
        if (percents.isEmpty()) return null
        val memory = Regex("\"In use system memory\"=(\\d+)").findAll(text).map { it.groupValues[1].toLong() }.maxOrNull() ?: 0L
        return Reading(percents.max().coerceIn(0, 100), memory)
    }
}

/**
 * One sentence on why a request has not produced a word yet, from what Ollama and the machine say (the *Waiting for the model…* line): the model is not loaded yet (and what
 * else is, which Ollama has to make room for), or it is loaded and reading the prompt (with how much of it runs on the CPU, which is slow), and whether the memory is tight.
 * Ollama does not report the progress of reading a prompt, so the size of the prompt is an estimate and no time is promised.
 */
object ModelStatus {
    /** A swap file this full means the machine is short of memory. */
    const val TIGHT_SWAP = 80

    /** The slowest speed new text is taken to be read at (tokens a second): a read that new text explains even at this speed is not a lost cache. */
    private const val SLOW_READ = 100

    /**
     * The [last] round read most of its prompt again instead of taking it from Ollama's cache (the cache is dropped when memory is tight, or when another request got in): a long
     * prompt (8k tokens or more) whose reading took 30 s or more, and longer than the text added since the round [before] it (same chat, same model) would take. Without a round
     * before, the prompt was never cached; a smaller prompt than before (compaction) is new text too: neither is a loss.
     */
    fun cacheLost(last: ReplyStats?, before: ReplyStats?): Boolean {
        if (last == null || before == null || last.promptTokens < 8_000 || last.promptMillis < 30_000) return false
        val added = last.promptTokens - before.promptTokens
        return added >= 0 && last.promptMillis > added * 1000L / SLOW_READ
    }

    /** ` (the model was loaded again)`, when [RequestCache] found why. */
    fun reason(stats: ReplyStats): String = if (stats.cache.startsWith(RequestCache.LOST)) " (${stats.cache.removePrefix(RequestCache.LOST)})" else ""

    fun describe(model: String, loaded: List<LoadedModel>?, promptTokens: Int, swapPercent: Int?, last: ReplyStats? = null, before: ReplyStats? = null, laterRound: Boolean = false): String {
        val parts = ArrayList<String>()
        if (loaded == null) parts += "Ollama does not answer the status question"
        else {
            val mine = loaded.firstOrNull { sameModel(it.name, model) }
            if (mine == null) {
                val others = loaded.map { it.name }
                parts += "loading $model into memory" + if (others.isEmpty()) "" else " (${others.joinToString(", ")} ${if (others.size == 1) "is" else "are"} loaded and may be unloaded first)"
            } else {
                // a later round of a tool loop: silent may mean reading or writing a tool call, so nothing is claimed about the prompt
                if (!laterRound) parts += if (cacheLost(last, before)) "loaded, cache lost${reason(last!!)}: reading all ~${UsageStats.compact(last!!.promptTokens.toLong())} tokens again (the last read took ${last.promptMillis / 1000} s)"
                    else if (promptTokens > 0) "loaded, reading about ${UsageStats.compact(promptTokens.toLong())} tokens of conversation" else "loaded, reading the prompt"
                if (mine.cpuPercent >= 10) parts += "${mine.cpuPercent}% of it runs on the CPU, so slowly"
                if (loaded.size > 1) parts += "${loaded.size - 1} other model${if (loaded.size == 2) "" else "s"} also in memory"
            }
        }
        if (swapPercent != null && swapPercent >= TIGHT_SWAP) parts += "memory is tight (swap $swapPercent% full)"
        return parts.joinToString("; ")
    }

    /** Ollama lists a model as `name:tag`; a name typed without `:latest` is the same model. */
    fun sameModel(loadedName: String, model: String) = loadedName == model || loadedName == "$model:latest" || loadedName == model.removeSuffix(":latest")

    /**
     * The embedding model of semantic search ([embedModel], Settings → Search) when Ollama holds it in memory next to the chat model, else null (none set, or not loaded).
     * It is loaded by a search by meaning or a reindex and takes memory of its own, which is why the bottom bar names it.
     */
    fun embedLoaded(loaded: List<LoadedModel>?, embedModel: String, chatModel: String): LoadedModel? {
        if (embedModel.isBlank() || sameModel(embedModel, chatModel) || sameModel(chatModel, embedModel)) return null
        return loaded?.firstOrNull { sameModel(it.name, embedModel) }
    }
}
