package com.arcana.brain.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * One part of a request as the inspector lists it: a [title], about how many [tokens] it takes, the exact [text] the model is sent for it (opened with Enter), an optional
 * [detail] (what it is made of), and [depth] 1 for a piece of the part above it (the memory file inside the system prompt). [reused] is true when the same text was sent at
 * the same place in the request before, so Ollama can take it from its cache instead of reading it again.
 */
@Serializable
data class ContextPart(val title: String, val tokens: Int, val text: String, val detail: String = "", val depth: Int = 0, val reused: Boolean = false)

/**
 * What the model was sent with the latest request of a chat, part by part ([parts]), with the sum ([total]), the context [window] (0 = unknown), and [cachedTokens]:
 * the start of the request that matches the request before it word for word, which Ollama can reuse (it re-reads from the first difference on).
 */
@Serializable
data class ContextSnapshot(val model: String, val at: Long, val parts: List<ContextPart>, val total: Int, val window: Int, val cachedTokens: Int, val toolCount: Int) {
    /** The share of the window this request fills, 0 when the window is not known. */
    val share: Double get() = if (window > 0) (total.toDouble() / window).coerceIn(0.0, 1.0) else 0.0

    /**
     * The same request with every count multiplied by [ratio]: what Ollama really counted for a request divided by Arcana's estimate of it (4 characters a token is too few for code and JSON),
     * so the pane agrees with the bar at the bottom. A ratio near 1, or one that cannot be right, changes nothing.
     */
    fun calibrated(ratio: Double): ContextSnapshot =
        if (ratio !in 1.05..4.0) this
        else copy(parts = parts.map { it.copy(tokens = (it.tokens * ratio).toInt()) }, total = (total * ratio).toInt(), cachedTokens = (cachedTokens * ratio).toInt())

    companion object {
        /** Ollama's prompt count over the estimate of the same request, or 1.0 when it cannot be told (no count, or a count of only the part its cache did not have: far below the estimate). */
        fun ratio(counted: Int, estimated: Int): Double = if (counted <= 0 || estimated <= 0) 1.0 else (counted.toDouble() / estimated).takeIf { it in 0.9..4.0 } ?: 1.0
    }
}

/**
 * The last [ContextSnapshot] of each chat, one JSON file `chats/context/<chat id>.json` next to the chat and its traces (deleted with the chat, [ChatStore.delete]), so `/context` still shows
 * what the model was sent after the app was closed and the chat opened again. What Ollama had cached is not kept: after a restart nothing is loaded, so a loaded snapshot says everything is read anew.
 */
class ContextStore(val dir: java.nio.file.Path) {
    private val json = Json { ignoreUnknownKeys = true }
    fun file(chat: String): java.nio.file.Path = dir.resolve("$chat.json")

    fun save(chat: String, snap: ContextSnapshot) {
        java.nio.file.Files.createDirectories(dir)
        val tmp = dir.resolve("$chat.json.tmp")
        java.nio.file.Files.writeString(tmp, json.encodeToString(ContextSnapshot.serializer(), snap))
        java.nio.file.Files.move(tmp, file(chat), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    /** The snapshot of [chat] with the cache marks cleared, or null when there is none or it cannot be read. */
    fun load(chat: String): ContextSnapshot? {
        val f = file(chat)
        if (!java.nio.file.Files.isRegularFile(f)) return null
        return runCatching { json.decodeFromString(ContextSnapshot.serializer(), java.nio.file.Files.readString(f)) }.getOrNull()
            ?.let { it.copy(parts = it.parts.map { p -> p.copy(reused = false) }, cachedTokens = 0) }
    }

    companion object { const val FOLDER = "context" }
}

/** Where the text of a [ContextPart] is declared: a [tag] naming the place, short enough for a column, and [where] with the file or Settings page. */
data class ContextSource(val tag: String, val where: String)

/**
 * The context inspector: takes the request Arcana just built for the chat model (the messages and the tool definitions) and says what it is made of. It does not build
 * anything itself, so what it shows is what was sent: the system prompt with its pieces (memory file, what the tools are, the goal), the tool definitions, the summary of
 * a compaction, the earlier conversation, the message being answered with what Arcana added to it (vault excerpts, attached notes, what changed), and the tool rounds of
 * this turn. Token counts are estimates ([Compaction.tokens]); Ollama's own count is under each reply.
 */
object ContextInspector {
    /**
     * [request] is the request as sent (the system message first), [tools] the tool definitions offered with it (null = none); [memory], [toolsNote] and [goal] are the
     * pieces of the system prompt as Arcana has them now (a piece that is not in the frozen prompt any more is not listed), [typed] what the user typed for the message
     * being answered; [previous] the request before this one, to tell what Ollama can reuse.
     */
    fun inspect(
        request: List<ChatMessage>, tools: JsonArray?, model: String, window: Int,
        memory: String = "", toolsNote: String = "", goal: String = "", typed: String? = null,
        previous: List<ChatMessage>? = null, at: Long = System.currentTimeMillis(), noteParts: List<Pair<String, String>> = emptyList(),
    ): ContextSnapshot {
        val parts = ArrayList<ContextPart>()
        // how far this request is the same as the one before: Ollama keeps what it read and starts again at the first message that differs
        val same = sharedPrefix(request, previous)
        val system = request.firstOrNull()?.takeIf { it.role == "system" }
        if (system != null) {
            val text = system.content
            parts += ContextPart("System prompt", Compaction.tokens(text), text, "Arcana's instructions, the date, what the tools are, the memory file, the goal", reused = same > 0)
            // the tools note on rows of its own: the skills list and the project notes apart from the folders and the rules
            val inNote = noteParts.map { it.first to it.second.trim() }.filter { it.second.isNotEmpty() && it.second in toolsNote }
            val rules = inNote.fold(toolsNote.trim()) { note, (_, piece) -> note.replace(piece, "") }.trim()
            val notePieces = if (inNote.isEmpty()) listOf(Triple("Tools, folders and skills", toolsNote.trim(), "where things are, what is switched off, the skills catalog"))
                else inNote.map { Triple(it.first, it.second, "part of what the model is told about its tools") } + Triple("Folders and tool rules", rules, "where things are, what is switched off and how to work")
            val pieces = listOf(
                Triple("Memory file (ARCANA.md)", memory.trim(), "your standing instructions, sent with every message"),
            ).plus(notePieces.filter { toolsNote.trim() in text })
                .plus(Triple("Goal (/goal)", goal.trim(), "the goal of this chat"))
                .filter { it.second.isNotEmpty() && (it.second in text || it.first == "Folders and tool rules") }
            var rest = Compaction.tokens(text)
            for ((title, piece, detail) in pieces) {
                val tokens = Compaction.tokens(piece)
                rest -= tokens
                parts += ContextPart(title, tokens, piece, detail, depth = 1, reused = same > 0)
            }
            if (pieces.isNotEmpty()) parts += ContextPart("Instructions and the date", rest.coerceAtLeast(0), pieces.fold(if (toolsNote.isBlank()) text else text.replace(toolsNote.trim(), "[the tools note: the rows above]")) { t, p -> t.replace(p.second, "[${p.first} above]") }, "the base prompt (Settings → Console → System prompt) and Arcana's rules", depth = 1, reused = same > 0)
        }
        val toolList = tools?.mapNotNull { (it as? JsonObject)?.let(::toolName)?.let { name -> name to Compaction.tokens(it.toString()) } }.orEmpty()
        if (tools != null && tools.isNotEmpty()) {
            val text = toolList.sortedByDescending { it.second }.joinToString("\n") { (name, t) -> "${name.padEnd(22)} ~$t tokens" } + "\n\n" + tools.joinToString("\n\n") { it.toString() }
            parts += ContextPart("Tool definitions", Compaction.tokens(tools.toString()), text, "${toolList.size} tools: their names, what they do and their arguments", reused = same > 0)
        }
        val body = if (system != null) request.drop(1) else request
        val offset = if (system != null) 1 else 0
        val lastUser = body.indexOfLast { it.role == "user" && !Compaction.isSummary(it) }
        val summaryAt = body.indexOfFirst { Compaction.isSummary(it) }
        if (summaryAt >= 0) {
            val m = body[summaryAt]
            parts += ContextPart("Summary of the earlier chat", Compaction.messageTokens(m), m.content, "made by a compaction; the model is not sent what is above it", reused = same > summaryAt + offset)
            Compaction.rulesUnder(m.content)?.let { parts += rulesPart(it.lines().size - 1, Compaction.tokens(it), it, "copied word for word under the summary", same > summaryAt + offset) }
        }
        val earlierFrom = if (summaryAt >= 0) summaryAt + 1 else 0
        val earlier = if (lastUser > earlierFrom) body.subList(earlierFrom, lastUser) else emptyList()
        if (earlier.isNotEmpty()) {
            val yours = earlier.count { it.role == "user" }
            val replies = earlier.count { it.role == "assistant" }
            val results = earlier.count { it.role == "tool" }
            parts += ContextPart(
                "Earlier conversation", earlier.sumOf { Compaction.messageTokens(it) }, transcript(earlier),
                "${earlier.size} messages: $yours yours, $replies replies, $results tool results",
                reused = same >= earlierFrom + earlier.size + offset,
            )
            rulesAmong(earlier, same >= earlierFrom + earlier.size + offset)?.let { parts += it }
        }
        if (lastUser >= 0) {
            val m = body[lastUser]
            val tokens = Compaction.messageTokens(m)
            val reused = same > lastUser + offset
            parts += ContextPart("The message being answered", tokens, m.content, "what you wrote and what Arcana added to it", reused = reused)
            val own = typed?.trim().orEmpty()
            if (own.isNotEmpty() && m.content.length > own.length && own in m.content) {
                val typedTokens = Compaction.tokens(own)
                parts += ContextPart("What you typed", typedTokens, own, depth = 1, reused = reused)
                parts += ContextPart("Added by Arcana", (tokens - typedTokens).coerceAtLeast(0), m.content.replace(own, "[what you typed]"), addedDetail(m.content), depth = 1, reused = reused)
            }
            val turn = body.drop(lastUser + 1)
            if (turn.isNotEmpty()) {
                val calls = turn.flatMap { it.toolCalls }.size
                parts += ContextPart("This turn so far", turn.sumOf { Compaction.messageTokens(it) }, transcript(turn), "$calls tool call${if (calls == 1) "" else "s"} and ${turn.count { it.role == "tool" }} results since your message", reused = same >= request.size)
                rulesAmong(turn, same >= request.size)?.let { parts += it }
            }
        }
        val total = request.sumOf { Compaction.messageTokens(it) } + if (tools != null) Compaction.tokens(tools.toString()) else 0
        val cached = if (same <= 0) 0 else request.take(same).sumOf { Compaction.messageTokens(it) } + if (tools != null) Compaction.tokens(tools.toString()) else 0
        return ContextSnapshot(model, at, parts, total, window, cached.coerceAtMost(total), toolList.size)
    }

    /** What `add_session_rule` kept for this chat takes, as a row under the part of the request that holds it. */
    private fun rulesPart(count: Int, tokens: Int, content: String, where: String, reused: Boolean) =
        ContextPart("Rules for this chat ($count)", tokens, content, "saved by remember for this chat only; $where", depth = 1, reused = reused)

    /** The rules saved by calls among [messages], counted from the answers that carry them. */
    private fun rulesAmong(messages: List<ChatMessage>, reused: Boolean): ContextPart? {
        val results = messages.filter { it.role == "tool" && it.toolName in Compaction.SESSION_RULE_TOOLS && it.content.startsWith(Compaction.SESSION_RULE_MARK) }
        if (results.isEmpty()) return null
        return rulesPart(Compaction.sessionRules(results).size, results.sumOf { Compaction.messageTokens(it) }, Compaction.sessionRules(results).joinToString("\n") { "- $it" }, "in the answers of those calls", reused)
    }

    /**
     * Where the part titled [title] comes from, for `/context`: [memoryFile] and [skillsFolder] are the places as the user knows them, [edited] the ids of the prompts
     * the user changed, [ownSystemPrompt] whether the system prompt is theirs. A text Arcana adds itself says `(code)` while it is the built-in one and `(yours)` once
     * changed. Told from the title, so a request saved earlier has it too. A title that is not known has no source (null).
     */
    fun source(title: String, memoryFile: String, skillsFolder: String, edited: Set<String> = emptySet(), ownSystemPrompt: Boolean = false): ContextSource? {
        fun prompts(where: String, vararg ids: String): ContextSource {
            val yours = ids.any { id -> edited.any { it == id || (id.endsWith("*") && it.startsWith(id.dropLast(1))) } }
            return ContextSource(if (yours) "Prompts (yours)" else "Prompts (code)", "Settings → Prompts → $where · " + if (yours) "changed by you" else "built-in text, in PromptCatalog.kt")
        }
        return when {
            title == "System prompt" -> ContextSource("rows below", "made of the rows under it")
            title.startsWith("Memory file") -> ContextSource("file", "$memoryFile · /memory opens it")
            title.startsWith("Skills list") -> ContextSource("skill files", "each description: *.skill.md in $skillsFolder · the text around: Settings → Prompts → Skills")
            title.startsWith("Project instructions") -> ContextSource("project file", "${title.substringAfter('(').removeSuffix(")")} in the Working folder (its first 3,000 characters)")
            title == "Coding rules" -> prompts("Coding (Working folder set), Project commands", "tools-code", "tools-code-commands")
            title == "Folders and tool rules" -> prompts("Tools note; folders, shell, web and mode follow your settings", "tools-*")
            // the titles of requests saved before the rows were split
            title == "Project and coding notes" -> prompts("Project…, Coding…; with the project's instructions file", "tools-project", "tools-project-notes", "tools-code", "tools-code-commands")
            title == "Tools, folders and skills" -> prompts("Tools note; skill descriptions: *.skill.md in $skillsFolder", "tools-*")
            title.startsWith("Goal") -> ContextSource("/goal", "set in this chat with /goal")
            title == "Instructions and the date" -> ContextSource(if (ownSystemPrompt) "Console (yours)" else "Console (code)", "Settings → Console → System prompt" + (if (ownSystemPrompt) " (changed by you)" else " (the built-in one)") + " · Arcana's rules: Settings → Prompts")
            title == "Tool definitions" -> ContextSource("code", "Kotlin code, core/…/*Tools.kt (not editable in the app) · MCP tools: from their servers")
            title.startsWith("Rules for this chat") -> ContextSource("this chat", "add_session_rule · gone when the chat is")
            title.startsWith("Summary") -> ContextSource("model", "written by a compaction · its instructions: Settings → Prompts → Compaction")
            title == "Earlier conversation" || title == "This turn so far" -> ContextSource("this chat", "your messages, the replies and tool results")
            title == "The message being answered" -> ContextSource("you", "what you typed, and the rows under it")
            title == "What you typed" -> ContextSource("you", "the input line")
            title == "Added by Arcana" -> ContextSource("vault, files", "vault excerpts and attached notes or files · Settings → Search, Chat")
            else -> null
        }
    }

    /** How many messages at the start of [now] are the same as in [before] (role, text and tool calls): what Ollama can reuse. */
    fun sharedPrefix(now: List<ChatMessage>, before: List<ChatMessage>?): Int {
        if (before == null) return 0
        var i = 0
        while (i < now.size && i < before.size && same(now[i], before[i])) i++
        return i
    }

    private fun same(a: ChatMessage, b: ChatMessage) = a.role == b.role && a.content == b.content && a.toolCalls == b.toolCalls && a.toolName == b.toolName

    private fun toolName(definition: JsonObject): String? =
        (definition["function"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull

    /** What Arcana put around a message, in words: `vault excerpts (3 notes) · 1 attached note · what changed since the chat began`. */
    internal fun addedDetail(content: String): String = listOfNotNull(
        Regex("<note path=").findAll(content).count().takeIf { it > 0 }?.let { "vault excerpts ($it note${if (it == 1) "" else "s"})" }
            ?: "vault excerpts (none found)".takeIf { content.startsWith("Vault excerpts:") },
        Regex("\n---\nAttached note ").findAll(content).count().takeIf { it > 0 }?.let { "$it attached note${if (it == 1) "" else "s"}" },
        "a skill".takeIf { "\n---\nSKILL “" in content },
        "what changed since the chat began".takeIf { "changed; follow the new version" in content || "What you were told about your tools" in content || "The goal of this chat" in content },
    ).joinToString(" · ").ifEmpty { "notes, files or excerpts sent with it" }

    /** Messages as the inspector shows them when a part is opened: who, then exactly what was sent (tool calls with their arguments). */
    fun transcript(messages: List<ChatMessage>): String = messages.joinToString("\n\n") { m ->
        val who = when (m.role) {
            "user" -> if (Compaction.isSummary(m)) "SUMMARY" else "YOU"
            "assistant" -> "MODEL"
            "tool" -> "TOOL RESULT (${m.toolName ?: "tool"})"
            else -> m.role.uppercase()
        }
        val calls = m.toolCalls.joinToString("") { "\n→ ${it.name} ${it.arguments}" }
        "── $who · ~${Compaction.messageTokens(m)} tokens\n${m.content}$calls"
    }

    /**
     * The usage diagram of `/context`: the context window as [cells] equal cells, each holding the index (in [ContextSnapshot.parts]) of the top-level part that fills it, or -1
     * for free space, -2 for the auto-compact zone ([autoCompactPercent], 0 = off: no zone). A part takes its share of the window (of the request when the window is not known), at least one cell for anything above zero; the cells run in the order
     * of the request, then the free space. Sub-parts are inside their part and get no cells.
     */
    fun grid(snap: ContextSnapshot, cells: Int, autoCompactPercent: Int = 0): List<Int> {
        if (cells <= 0) return emptyList()
        val whole = (if (snap.window > 0) maxOf(snap.window, snap.total) else snap.total).coerceAtLeast(1)
        val out = ArrayList<Int>(cells)
        snap.parts.forEachIndexed { i, p ->
            if (p.depth > 0 || p.tokens <= 0) return@forEachIndexed
            val n = Math.round(p.tokens.toDouble() / whole * cells).toInt().coerceAtLeast(1)
            repeat(n) { if (out.size < cells) out += i }
        }
        // the auto-compact zone: the last cells of the window, from the line at which Arcana summarizes the chat (-2); the used cells win where they overlap it
        val zone = if (snap.window > 0 && autoCompactPercent in 1..99) Math.round((100 - autoCompactPercent) / 100.0 * cells).toInt().coerceIn(0, (cells - out.size).coerceAtLeast(0)) else 0
        while (out.size < cells - zone) out += -1
        while (out.size < cells) out += -2
        return out
    }

    /** `▰▰▰▱▱▱▱▱`: [tokens] as a share of [of], in [cells] cells (at least one filled cell for anything above zero). */
    fun bar(tokens: Int, of: Int, cells: Int, plain: Boolean = false): String {
        if (of <= 0 || cells <= 0) return ""
        val filled = (tokens.toDouble() / of * cells).toInt().coerceIn(0, cells).let { if (it == 0 && tokens > 0) 1 else it }
        return if (plain) "#".repeat(filled) + ".".repeat(cells - filled) else "▰".repeat(filled) + "▱".repeat(cells - filled)
    }

    /**
     * [tokens] as a share of the whole request (the parts add up to 100 %; the header gives the request's share of the window) in [cells] cells, rounded, with at least one
     * filled cell for anything above zero. Returns (filled, empty), `▰▰▰` and `▱▱▱▱▱`, so the two can be drawn in different colours; [plain]: `#` and `.`.
     */
    fun shareBar(snap: ContextSnapshot, tokens: Int, cells: Int, plain: Boolean = false): Pair<String, String> {
        if (snap.total <= 0 || cells <= 0) return "" to ""
        val filled = Math.round(tokens.toDouble() / snap.total * cells).toInt().let { if (it == 0 && tokens > 0) 1 else it }.coerceIn(0, cells)
        return if (plain) "#".repeat(filled) to ".".repeat(cells - filled) else "▰".repeat(filled) to "▱".repeat(cells - filled)
    }
}
