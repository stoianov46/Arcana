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

    fun stateOf(server: McpServerConfig, tool: String): McpToolState = when { tool in server.off -> McpToolState.Off; tool in server.allow -> McpToolState.Allow; else -> McpToolState.Ask }

    /** [server] with [tool] set to [state]: it is in exactly the list that state names (or in neither, for Ask). */
    fun withState(server: McpServerConfig, tool: String, state: McpToolState): McpServerConfig =
        server.copy(allow = server.allow.filter { it != tool } + listOfNotNull(tool.takeIf { state == McpToolState.Allow }), off = server.off.filter { it != tool } + listOfNotNull(tool.takeIf { state == McpToolState.Off }))
}
