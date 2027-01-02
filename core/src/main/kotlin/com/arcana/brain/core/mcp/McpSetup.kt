package com.arcana.brain.core.mcp

/** How the user sets a server's tool: ask each time (the default), run without asking, or hide it from the model. */
enum class McpToolState(val label: String, val about: String) {
    Ask("asks", "asks each time"),
    Allow("allowed", "runs without asking"),
    Off("hidden", "not offered to the model");
    fun next(): McpToolState = entries[(ordinal + 1) % entries.size]
}

/** Editing the list of servers from the screens: a typed line becomes a server, and a tool's state is kept in the server's `allow` and `off` lists. */
object McpSetup {
    /** Words split like a shell would: spaces separate, `"…"` and `'…'` group, a backslash escapes the next character. */
    fun words(line: String): List<String> {
        val out = ArrayList<String>(); val cur = StringBuilder(); var quote = ' '; var started = false; var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '\\' && i + 1 < line.length && quote != '\'' -> { cur.append(line[++i]); started = true }
                quote != ' ' -> if (c == quote) quote = ' ' else cur.append(c)
                c == '"' || c == '\'' -> { quote = c; started = true }
                c.isWhitespace() -> if (started) { out += cur.toString(); cur.clear(); started = false }
                else -> { cur.append(c); started = true }
            }
            i++
        }
        require(quote == ' ') { "a quote is not closed" }
        if (started) out += cur.toString()
        return out
    }

    /**
     * A server from one typed line: `name command arg…` (a program to start) or `name https://address` (a server reached over HTTP). The name is letters, digits, `-` and `_`,
     * and must be new among [existing]. Throws [IllegalArgumentException] with a message for the user.
     */
    fun parse(line: String, existing: List<McpServerConfig>): McpServerConfig {
        val parts = words(line)
        require(parts.size >= 2) { "Write: name command arguments…   or:  name https://address" }
        val name = parts[0]
        require(Regex("[A-Za-z0-9_-]{1,24}").matches(name)) { "The name \"$name\" must be 1 to 24 letters, digits, - or _" }
        require(existing.none { it.name.equals(name, ignoreCase = true) }) { "There is already a server called $name" }
        val second = parts[1]
        if (second.startsWith("http://") || second.startsWith("https://")) {
            require(parts.size == 2) { "An address takes no arguments; a key goes into headers in config.json" }
            return McpServerConfig(name, url = second)
        }
        return McpServerConfig(name, command = second, args = parts.drop(2))
    }

    /** The result of `/mcp on` / `/mcp off`: the new settings and what to tell the user. */
    class Control(val servers: List<McpServerConfig>, val enabled: Boolean, val message: String)

    /**
     * `on` / `off` for all MCP (the master switch, [enabled]) or for one server by name (its own switch); the servers' settings are never lost by the master switch. Null when [args] is
     * not an on/off request (the caller shows the status). Names match in any case; an unknown name says which exist.
     */
    fun control(servers: List<McpServerConfig>, enabled: Boolean, args: String): Control? {
        val parts = words(args.trim())
        val action = parts.firstOrNull()?.lowercase()?.takeIf { it == "on" || it == "off" } ?: return null
        val on = action == "on"
        val name = parts.getOrNull(1)
        if (parts.size > 2) return Control(servers, enabled, "/mcp $action takes one server name, or nothing for all of MCP.")
        if (name == null || name.equals("all", ignoreCase = true)) return Control(servers, on,
            if (on) "MCP tools are on${if (servers.isEmpty()) " (no server is set up yet)" else ": ${servers.count { it.enabled }} of ${servers.size} server(s) are used"}." else "MCP tools are off: no outside tool is offered and no server runs, so they cost no context. /mcp on brings them back.")
        val server = servers.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: return Control(servers, enabled, "No MCP server called $name. You have: ${servers.joinToString { it.name }.ifEmpty { "none" }}.")
        val changed = servers.map { if (it === server) it.copy(enabled = on) else it }
        return Control(changed, enabled, "${server.name} is ${if (on) "on" else "off"}" + (if (on && !enabled) ", but MCP tools are off as a whole: /mcp on turns them on" else if (!on) ": its tools are no longer offered and it is stopped" else "") + ".")
    }

    /** The longest note: it goes to the model with every tool of the server, so it is kept short. */
    const val MAX_NOTE = 160

    /** [server] with the note typed in [line]: words that start with `#` are its tags, the rest says what it is for; a blank line clears both. */
    fun withNote(server: McpServerConfig, line: String): McpServerConfig {
        val (tags, about) = line.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.partition { it.length > 1 && it.startsWith("#") }
        val text = about.joinToString(" ")
        require(text.length <= MAX_NOTE) { "Keep the note to $MAX_NOTE characters (this is ${text.length}): the model reads it with every tool of the server" }
        return server.copy(about = text, tags = tags.map { it.trimStart('#').trimEnd(',', ';') }.filter { it.isNotEmpty() }.distinct())
    }

    fun stateOf(server: McpServerConfig, tool: String): McpToolState = when { tool in server.off -> McpToolState.Off; tool in server.allow -> McpToolState.Allow; else -> McpToolState.Ask }

    /** [server] with [tool] set to [state]: it is in exactly the list that state names (or in neither, for Ask). */
    fun withState(server: McpServerConfig, tool: String, state: McpToolState): McpServerConfig =
        server.copy(allow = server.allow.filter { it != tool } + listOfNotNull(tool.takeIf { state == McpToolState.Allow }), off = server.off.filter { it != tool } + listOfNotNull(tool.takeIf { state == McpToolState.Off }))
}
