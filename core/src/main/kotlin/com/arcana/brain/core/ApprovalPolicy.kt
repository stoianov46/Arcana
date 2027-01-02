package com.arcana.brain.core

/** Who makes a tool call: the chat model (the worker) or the Oracul, which never gets more power than a read without asking. */
enum class Actor { Worker, Oracul }

/** The settings that decide whether a call asks: the tool mode and the *without asking* switches of Settings → Tools. */
data class ApprovalSettings(val mode: String = "ask", val autoRead: Boolean = true, val autoShell: Boolean = false, val autoSearch: Boolean = false, val outsideAllowed: Set<String> = emptySet(), val commandAllow: List<String> = emptyList()) {
    companion object {
        /**
         * [outsideAllowed]: the outside tools (by the name the model sees) the user listed as running without asking, in each MCP server's allow list; a server whose tools changed since
         * they were first seen ([changed], see `McpPins`) has none until the user accepts them.
         */
        fun of(config: AppConfig, changed: Set<String> = com.arcana.brain.core.mcp.McpRegistry.shared.changedServers()) = ApprovalSettings(config.toolMode, config.toolAutoRead, config.toolAutoShell, config.toolAutoSearch,
            config.mcpServers.filter { it.name !in changed }.flatMap { s -> s.allow.map { com.arcana.brain.core.mcp.McpTools.specName(s.name, it) } }.toSet(), config.commandAllow)
    }
}

/**
 * Whether a tool call asks the user first, and how the question is titled: one rule for the chat model and the Oracul (proposal 0007, phase 5). The refusals that come
 * before it (a blocked command, a private address, a folder that is not allowed) and the dialogs themselves stay with the chat.
 */
object ApprovalPolicy {
    /** The web tools that *Search and fetch without asking* can let through; `http_request` always asks (its body and headers can carry data out). */
    val AUTO_WEB = setOf("web_search", "fetch_url", "search_flights", "flight_calendar")

    /** The web tools that send words or a route to a fixed service and take no address: there is no address to check, and the call is shown by its summary. */
    val WEB_QUERIES = setOf("web_search", "search_flights", "flight_calendar")

    /**
     * True when [spec] must ask before it runs. [allowedAlways]: the user said "always" for this tool in this session; [tainted]: a web page is in this turn and the
     * call changes, runs or reaches something new (it asks even in Auto mode); [allowedInChat]: the user allowed this outside tool for the current chat, which covers a tainted turn too; [command]: a shell command's text (a safe one runs with *Read without asking*).
     */
    fun mustAsk(spec: ToolSpec, actor: Actor, settings: ApprovalSettings, allowedAlways: Boolean = false, tainted: Boolean = false, command: String = "", allowedInChat: Boolean = false): Boolean {
        // the Oracul reads like the worker; changes, commands and the web always ask, in every mode
        if (actor == Actor.Oracul) return if (spec.risk == ToolRisk.Read) !settings.autoRead else true
        if (spec.risk == ToolRisk.Outside && allowedInChat) return false
        if (tainted) return true
        if (allowedAlways) return false
        return when (spec.risk) {
            ToolRisk.Write -> !spec.appendOnly && (spec.alwaysAsk || settings.mode != "auto") // deleting and moving ask even in Auto mode; an append to Arcana's own log never
            ToolRisk.Read -> !settings.autoRead
            ToolRisk.Shell -> (ShellPolicy.needsAsk(command) && !ShellPolicy.allowedByRule(command, settings.commandAllow)) || (!settings.autoShell && !(settings.autoRead && ShellPolicy.isSafe(command)) && !ShellPolicy.allowedByRule(command, settings.commandAllow)) // each command is looked at, unless auto-run is on
            ToolRisk.Web -> !(spec.name in AUTO_WEB && settings.autoSearch)
            ToolRisk.Outside -> spec.name !in settings.outsideAllowed // an outside tool asks, unless the user put exactly this tool on its server's allow list
        }
    }

    /** The title of the question: a command, a web search, request or page, the tool's own (delete, move, remember), a read or a change. */
    fun heading(spec: ToolSpec): String = when (spec.risk) {
        ToolRisk.Shell -> "Run this command?"
        ToolRisk.Outside -> "Use this outside tool?"
        ToolRisk.Web -> when (spec.name) { "web_search" -> "Search the web?"; "search_flights", "flight_calendar" -> "Search Google Flights?"; "http_request" -> "Send this HTTP request?"; else -> "Fetch this web page?" }
        else -> spec.confirmHeading ?: if (spec.risk == ToolRisk.Read) "Allow this read?" else "Allow this change?"
    }

    /**
     * Whether the question may offer to stop asking. An outside tool: yes, for this chat, also after a web page (a skill can call one many times). The others
     * ("always this session"): never for commands, the web, the tools that always ask, or a call made after a web page.
     */
    fun offersAlways(spec: ToolSpec, tainted: Boolean): Boolean =
        spec.risk == ToolRisk.Outside || (spec.risk != ToolRisk.Shell && spec.risk != ToolRisk.Web && !spec.alwaysAsk && !tainted)
}
