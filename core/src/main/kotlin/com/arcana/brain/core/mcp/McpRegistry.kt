package com.arcana.brain.core.mcp

import com.arcana.brain.core.ToolSpec
import java.nio.file.Path

/**
 * The MCP servers of a session: started the first time their tools are wanted (not at app start), kept while their settings stay the same, restarted when one died (a server that
 * failed to start is not tried again for [RETRY_MILLIS]), and stopped when Arcana quits. [tools] is what a toolbox adds to its own list.
 */
class McpRegistry(private val logDir: Path? = null, private val startMillis: Long = 15_000, private val callMillis: Long = 60_000, private val retryMillis: Long = RETRY_MILLIS) {
    private class Entry(val config: McpServerConfig, val client: McpClient?, val specs: List<ToolSpec>, val error: String?, val at: Long, val listed: List<McpTool> = emptyList(), /** Failed starts in a row: each one waits longer before the next try. */ val failures: Int = 0)

    private val entries = LinkedHashMap<String, Entry>()

    /** What each server said last: its tools, or why it is not working (for `arcana --mcp` and the settings page). */
    data class Status(val name: String, val enabled: Boolean, val running: Boolean, val tools: List<String>, val error: String?, val info: String, val listed: List<McpTool> = emptyList(), /** What the tools offered now cost in the context of every request (estimated tokens). */ val tokens: Int = 0)

    /** [web]: *Settings → Tools → Web pages* is on; a server on another computer is not used without it (a call to it sends data out). */
    @Synchronized fun tools(configs: List<McpServerConfig>, taken: Set<String> = emptySet(), web: Boolean = true): List<ToolSpec> {
        val names = configs.map { it.name }.toSet()
        // a server taken out of the settings, or switched off, is stopped: it costs nothing while it is off
        val active = configs.filter { it.enabled }.map { it.name }.toSet()
        entries.keys.filter { it !in names || it !in active }.toList().forEach { entries.remove(it)?.client?.close() }
        val wanted = configs.filter { it.enabled && it.name.isNotBlank() && (it.command.isNotBlank() || it.remote) }
        // the servers that must be started are started together: three slow servers cost the time of the slowest, not the sum
        val starting = wanted.filter { needsStart(it, web) }
        if (starting.size > 1) {
            starting.map { c -> c to java.util.concurrent.CompletableFuture.supplyAsync { start(c, taken, entries[c.name]) } }.forEach { (c, f) ->
                val fresh = f.join(); entries[c.name]?.client?.close(); entries[c.name] = fresh
            }
        }
        return wanted.flatMap { entryFor(it, taken, web).specs }
    }

    /** True when [entryFor] would start [config] now (not running, or its launch changed, and not waiting after a failure). */
    private fun needsStart(config: McpServerConfig, web: Boolean): Boolean {
        val old = entries[config.name]
        if (config.remote && !config.local && !web) return false
        if (old == null) return true
        if (old.config != config) return !(old.config.sameLaunch(config) && old.client?.alive == true)
        if (old.client?.alive == true) return false
        return !(old.client == null && System.currentTimeMillis() - old.at < waitAfter(old.failures))
    }

    /** How long a server that failed [failures] times in a row waits before it is tried again: [retryMillis], doubled each time, at most 15 minutes. */
    private fun waitAfter(failures: Int): Long = (retryMillis shl (failures - 1).coerceIn(0, 10)).coerceAtMost(15 * 60_000L).coerceAtLeast(retryMillis)

    private fun entryFor(config: McpServerConfig, taken: Set<String>, web: Boolean): Entry {
        val old = entries[config.name]
        // only the allow / off lists changed: the server stays, its tools are wrapped again
        if (old != null && old.config != config && old.config.sameLaunch(config) && old.client?.alive == true) {
            entries[config.name] = Entry(config, old.client, McpTools.wrap(old.client, old.listed, taken, config), null, old.at, old.listed)
            return entries.getValue(config.name)
        }
        if (config.remote && !config.local && !web) { // not started, and not remembered as a failure: turning the web on makes it work at once
            old?.client?.close(); entries[config.name] = Entry(config, null, emptyList(), "${config.url} is on another computer: turn on Settings → Tools → Web pages to use it", 0L)
            return entries.getValue(config.name)
        }
        if (old != null && old.config == config) {
            if (old.client?.alive == true) return old
            if (old.client == null && System.currentTimeMillis() - old.at < waitAfter(old.failures)) return old // failed a moment ago: not again yet
        }
        old?.client?.close()
        val fresh = start(config, taken, old)
        entries[config.name] = fresh
        return fresh
    }

    private fun start(config: McpServerConfig, taken: Set<String>, old: Entry? = null): Entry {
        val client = McpClient(config, logDir?.resolve("mcp-${config.name.replace(Regex("[^A-Za-z0-9_-]+"), "_")}.log"), startMillis, callMillis)
        return try {
            client.start()
            val listed = client.listTools()
            Entry(config, client, McpTools.wrap(client, listed, taken), null, System.currentTimeMillis(), listed)
        } catch (e: Exception) {
            client.close()
            Entry(config, null, emptyList(), e.message ?: e.javaClass.simpleName, System.currentTimeMillis(), failures = if (old != null && old.client == null && old.config.sameLaunch(config)) old.failures + 1 else 1)
        }
    }

    @Synchronized fun status(configs: List<McpServerConfig>): List<Status> = configs.map { c ->
        val e = if (c.enabled) entries[c.name]?.takeIf { it.config.sameLaunch(c) } else null
        Status(c.name, c.enabled, e?.client?.alive == true, e?.specs?.map { it.name }.orEmpty(), e?.error, e?.client?.serverInfo.orEmpty(), e?.listed.orEmpty(), e?.specs?.sumOf { McpTools.tokens(it) } ?: 0)
    }

    /** Where a started server's own messages (its stderr) are kept, for the screens that say where to look when it fails. */
    fun logFileFor(name: String): Path? = logDir?.resolve("mcp-${name.replace(Regex("[^A-Za-z0-9_-]+"), "_")}.log")

    @Synchronized fun stopAll() { entries.values.forEach { it.client?.close() }; entries.clear() }

    companion object {
        const val RETRY_MILLIS = 60_000L

        /** The registry the app shares; its servers die with the app. */
        val shared: McpRegistry by lazy { McpRegistry(com.arcana.brain.core.Layout.globalDir().resolve("logs")).also { r -> Runtime.getRuntime().addShutdownHook(Thread { r.stopAll() }) } }
    }
}
