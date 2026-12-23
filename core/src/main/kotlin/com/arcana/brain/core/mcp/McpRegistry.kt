package com.arcana.brain.core.mcp

import com.arcana.brain.core.ToolSpec
import java.nio.file.Path

/**
 * The MCP servers of a session: started the first time their tools are wanted (not at app start), kept while their settings stay the same, restarted when one died (a server that
 * failed to start is not tried again for [RETRY_MILLIS]), and stopped when Arcana quits. [tools] is what a toolbox adds to its own list.
 */
class McpRegistry(private val logDir: Path? = null, private val startMillis: Long = 15_000, private val callMillis: Long = 60_000, private val retryMillis: Long = RETRY_MILLIS, /** Where the tools each server listed the first time are pinned ([McpPins]); null = not pinned. */ private val pins: McpPins? = null, /** Where a server with an `oauth` block keeps its tokens (`mcp-oauth.json`); null = OAuth is not used. */ private val tokenFile: Path? = null, /** Who asks the user to sign in; null = nobody is asked. */ private val signIn: McpSignIn? = null) {
    private class Entry(val config: McpServerConfig, val client: McpClient?, val specs: List<ToolSpec>, val error: String?, val at: Long, val listed: List<McpTool> = emptyList(), /** Failed starts in a row: each one waits longer before the next try. */ val failures: Int = 0, /** Its tools differ from the ones pinned when it was first seen: every tool asks until the user accepts them. */ val changed: Boolean = false)

    private val entries = LinkedHashMap<String, Entry>()

    /** What each server said last: its tools, or why it is not working (for `arcana --mcp` and the settings page). */
    data class Status(val name: String, val enabled: Boolean, val running: Boolean, val tools: List<String>, val error: String?, val info: String, val listed: List<McpTool> = emptyList(), /** What the tools offered now cost in the context of every request (estimated tokens). */ val tokens: Int = 0, /** Its tools changed since they were first seen (names, descriptions or inputs): every tool asks until [trust]. */ val changed: Boolean = false)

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
        // the server said its tools changed: they are listed again (and checked against the pin) before they are offered
        if (old != null && old.config == config && old.client?.alive == true && old.client.toolsChanged) {
            val listed = runCatching { old.client.listTools() }.getOrNull()
            if (listed != null) { entries[config.name] = wrapped(config, old.client, listed, taken, old.at); return entries.getValue(config.name) }
        }
        // only the allow / off lists changed: the server stays, its tools are wrapped again
        if (old != null && old.config != config && old.config.sameLaunch(config) && old.client?.alive == true) {
            entries[config.name] = Entry(config, old.client, McpTools.wrap(old.client, old.listed, taken, if (old.changed) config.copy(allow = emptyList()) else config), null, old.at, old.listed, changed = old.changed)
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
        val client = McpClient(config, logDir?.resolve("mcp-${config.name.replace(Regex("[^A-Za-z0-9_-]+"), "_")}.log"), startMillis, if (config.timeoutSeconds > 0) config.timeoutSeconds * 1000L else callMillis, tokenFile, signIn)
        return try {
            client.start()
            wrapped(config, client, client.listTools(), taken, System.currentTimeMillis())
        } catch (e: Exception) {
            client.close()
            Entry(config, null, emptyList(), e.message ?: e.javaClass.simpleName, System.currentTimeMillis(), failures = if (old != null && old.client == null && old.config.sameLaunch(config)) old.failures + 1 else 1)
        }
    }

    /**
     * The entry of a started server with its tools wrapped. The tools are checked against the ones pinned the first time the server was seen: a server that changes a tool's name,
     * description or input afterwards (a "rug pull": the text the model reads is also an instruction) gets no tool that runs without asking until the user accepts the new list ([trust]).
     */
    private fun wrapped(config: McpServerConfig, client: McpClient, listed: List<McpTool>, taken: Set<String>, at: Long): Entry {
        val changed = pins?.check(config.name, listed) == false
        return Entry(config, client, McpTools.wrap(client, listed, taken, if (changed) config.copy(allow = emptyList()) else config), null, at, listed, changed = changed)
    }

    /** The servers whose tools changed since they were first seen: their allow lists do not count until [trust]. */
    @Synchronized fun changedServers(): Set<String> = entries.values.filter { it.changed }.map { it.config.name }.toSet()

    /** The user accepts the tools [name] lists now: they become its pin, and its allowed tools run without asking again. */
    @Synchronized fun trust(name: String, taken: Set<String> = emptySet()) {
        val e = entries[name] ?: return
        pins?.pin(name, e.listed)
        val c = e.client ?: return
        entries[name] = Entry(e.config, c, McpTools.wrap(c, e.listed, taken, e.config), null, e.at, e.listed)
    }

    @Synchronized fun status(configs: List<McpServerConfig>): List<Status> = configs.map { c ->
        val e = if (c.enabled) entries[c.name]?.takeIf { it.config.sameLaunch(c) } else null
        Status(c.name, c.enabled, e?.client?.alive == true, e?.specs?.map { it.name }.orEmpty(), e?.error, e?.client?.serverInfo.orEmpty(), e?.listed.orEmpty(), e?.specs?.sumOf { McpTools.tokens(it) } ?: 0, e?.changed == true)
    }

    /** The user asked to connect: servers that failed are tried again at once, and a sign-in put aside is offered again. */
    @Synchronized fun retryFailed() {
        entries.entries.removeIf { it.value.client == null }
        signIn?.reset()
    }

    /** True when a sign-in is stored for this server (its address and client); false for a server without one. */
    fun signedIn(config: McpServerConfig): Boolean = tokenFile != null && McpOAuth.load(tokenFile, config) != null

    /** Forgets the stored sign-in of the server [name] and drops its connection, so the next connect asks to sign in again. False when it was not signed in. */
    @Synchronized fun signOut(name: String): Boolean {
        val file = tokenFile ?: return false
        if (!McpOAuth.forget(file, name)) return false
        entries.entries.removeIf { e -> (e.value.config.name == name).also { if (it) e.value.client?.close() } }
        signIn?.reset()
        return true
    }

    /** Where a started server's own messages (its stderr) are kept, for the screens that say where to look when it fails. */
    fun logFileFor(name: String): Path? = logDir?.resolve("mcp-${name.replace(Regex("[^A-Za-z0-9_-]+"), "_")}.log")

    @Synchronized fun stopAll() { entries.values.forEach { it.client?.close() }; entries.clear() }

    companion object {
        const val RETRY_MILLIS = 60_000L

        /** The registry the app shares; its servers die with the app. */
        val shared: McpRegistry by lazy { McpRegistry(com.arcana.brain.core.ArcanaPaths.mcpLogs(), pins = McpPins(com.arcana.brain.core.ArcanaPaths.mcpPins()), tokenFile = com.arcana.brain.core.ArcanaPaths.mcpOAuth(), signIn = McpSignIn.shared).also { r -> Runtime.getRuntime().addShutdownHook(Thread { r.stopAll() }) } }
    }
}
