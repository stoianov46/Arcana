package com.arcana.brain.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Compacting a long chat: the older part is summarized into one message, and from then on the model sees that summary plus what
 * came after it instead of everything. Nothing is deleted: the summary is inserted into the chat where the cut is, so the messages
 * above it stay on screen and in saved notes; only [forModel] hides them from the model.
 */
object Compaction {
    /** The first line of a summary message; it is how a summary is told from a message of the user. */
    const val MARK = "[Summary of the earlier conversation]"

    /** How many of the user's latest turns stay word for word after a compaction. */
    const val KEEP_USER_TURNS = 2

    /** At least this many messages must be before the cut, or a summary would save nothing. */
    const val MIN_MESSAGES = 4

    /** The most transcript text given to the model to summarize (a longer one keeps its start and its end). */
    private const val MAX_TRANSCRIPT = 30_000

    private const val TOOL_RESULT_CHARS = 400

    fun isSummary(message: ChatMessage): Boolean = message.role == "user" && message.content.startsWith(MARK)

    /** The text of a summary message without its mark. */
    fun summaryText(message: ChatMessage): String = message.content.removePrefix(MARK).trim()

    fun summaryMessage(summary: String): ChatMessage = ChatMessage.user("$MARK\n\n${summary.trim()}")

    /** Starts the list Arcana writes under a summary (see [withFiles]). */
    private const val FILES_MARK = "Files used before this summary (listed by Arcana, not from memory):"
    private const val READ_LINE = "- read: "
    private const val CHANGED_LINE = "- changed: "

    /** The most files of each kind a summary lists: the latest ones. */
    private const val MAX_FILES = 40

    /**
     * [summary] with an exact list of the files and notes [part] read and changed, taken from the tool calls themselves: the model then knows what it has seen without
     * reading it again. The list of an earlier summary in [part] is carried on, and a list the model copied into its own text is dropped. Failed calls are left out, and
     * so is what a command did (`run_command` names no file).
     */
    fun withFiles(summary: String, part: List<ChatMessage>): String {
        val read = LinkedHashSet<String>()
        val changed = LinkedHashSet<String>()
        // the latest use goes to the end, so the cap drops the oldest
        fun note(set: LinkedHashSet<String>, path: String) { if (path.isNotBlank()) { set.remove(path); set.add(path) } }
        for ((i, m) in part.withIndex()) {
            if (isSummary(m)) summaryText(m).substringAfter(FILES_MARK, "").lineSequence().forEach {
                if (it.startsWith(READ_LINE)) note(read, it.removePrefix(READ_LINE)) else if (it.startsWith(CHANGED_LINE)) note(changed, it.removePrefix(CHANGED_LINE))
            }
            for ((k, call) in m.toolCalls.withIndex()) {
                val result = part.getOrNull(i + 1 + k)?.takeIf { it.role == "tool" } ?: continue
                if (result.content.startsWith("Error")) continue
                fun arg(name: String) = (call.arguments[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
                when (call.name) {
                    "read_file", "cat", "read_note" -> note(read, arg("path"))
                    "write_file", "edit_file", "append_to_note" -> note(changed, arg("path"))
                    "create_note" -> note(changed, listOf(arg("folder"), arg("title")).filter { it.isNotBlank() }.joinToString("/"))
                    "delete_path" -> note(changed, arg("path").let { if (it.isBlank()) "" else "$it (deleted)" })
                    "move_path" -> note(changed, if (arg("from").isBlank()) "" else "${arg("from")} → ${arg("to")}")
                }
            }
        }
        val own = summary.substringBefore(FILES_MARK).trim()
        if (read.isEmpty() && changed.isEmpty()) return own
        fun lines(set: Set<String>, mark: String) = set.toList().takeLast(MAX_FILES).joinToString("") { "\n$mark$it" } +
            if (set.size > MAX_FILES) "\n(${set.size - MAX_FILES} earlier ones not listed)" else ""
        return "$own\n\n$FILES_MARK" + lines(changed, CHANGED_LINE) + lines(read, READ_LINE)
    }

    private const val JOBS_MARK = "Background jobs running at the time of this summary (kept by Arcana; read with job_output, end with job_stop):"

    /** [summary] with the running background jobs ([jobs]: id and command) under it: the calls that started them are summarized away, and the model needs the ids. */
    fun withJobs(summary: String, jobs: List<Pair<Int, String>>): String {
        val own = summary.replace(Regex(Regex.escape(JOBS_MARK) + "(\\n- [^\\n]*)*"), "").trim()
        return if (jobs.isEmpty()) own else "$own\n\n$JOBS_MARK" + jobs.joinToString("") { (id, command) -> "\n- job $id: ${command.replace('\n', ' ').take(120)}" }
    }

    /** The answer of `add_session_rule`, followed by the rule: the chat itself is where these rules are kept. */
    const val SESSION_RULE_MARK = "Kept for this chat: "
    /** The tools whose answer may carry [SESSION_RULE_MARK], the earlier names included: chats hold them. */
    val SESSION_RULE_TOOLS = setOf("add_session_rule", "remember", "remember_session")

    private const val RULES_MARK = "Rules for this chat, as saved (kept by Arcana; follow them):"
    private const val MAX_RULES = 20

    /** The rules `add_session_rule` kept for this chat among [messages], oldest first, each once. */
    fun sessionRules(messages: List<ChatMessage>): List<String> = messages
        .filter { it.role == "tool" && it.toolName in SESSION_RULE_TOOLS && it.content.startsWith(SESSION_RULE_MARK) }
        .map { it.content.removePrefix(SESSION_RULE_MARK).trim() }.distinct().takeLast(MAX_RULES)

    /** The list of rules as it stands under [summary] (see [withRules]), with its heading; null when it has none. */
    fun rulesUnder(summary: String): String? = Regex(Regex.escape(RULES_MARK) + "(\\n- [^\\n]*)+").find(summary)?.value

    /** [summary] with the chat's [rules] word for word under it; a copy of an earlier list in the model's text is taken out first. */
    fun withRules(summary: String, rules: List<String>): String {
        val own = summary.replace(Regex(Regex.escape(RULES_MARK) + "(\n- [^\n]*)*"), "").trim()
        return if (rules.isEmpty()) own else "$own\n\n$RULES_MARK" + rules.joinToString("") { "\n- $it" }
    }

    /** The name a `run_command` call was given with `tag`, on one line; empty when it has none. */
    fun tagOf(arguments: JsonObject): String = (arguments["tag"] as? JsonPrimitive)?.contentOrNull.orEmpty().replace(Regex("\\s+"), " ").trim().take(60)

    /** What a call is compared by when it is asked whether it was made before: a `tag` only names a try, so the same command under a new one is still the same call. */
    fun callKey(name: String, arguments: JsonObject): String = name + " " + if (name == "run_command" && "tag" in arguments) JsonObject(arguments - "tag") else arguments

    private const val TRIES_MARK = "Tries so far, the commands you tagged (kept by Arcana; do not repeat what failed without a change):"
    private const val MAX_TRIES = 10

    /** The tagged `run_command` calls among [messages] with how each ended, oldest first, numbered; the last [MAX_TRIES]. */
    fun tries(messages: List<ChatMessage>): List<String> {
        val out = ArrayList<String>()
        messages.forEachIndexed { at, m ->
            if (m.toolCalls.isEmpty()) return@forEachIndexed
            // the results follow their calls in order
            val results = messages.asSequence().drop(at + 1).takeWhile { it.toolCalls.isEmpty() && it.role != "assistant" }.filter { it.role == "tool" }.toList()
            m.toolCalls.forEachIndexed { i, call ->
                val tag = tagOf(call.function.arguments)
                val result = results.getOrNull(i)
                if (call.function.name != "run_command" || tag.isEmpty() || result == null) return@forEachIndexed
                val command = (call.function.arguments["command"] as? JsonPrimitive)?.contentOrNull.orEmpty().replace(Regex("\\s+"), " ").trim().take(80)
                out += "${out.size + 1}. $tag · $command · ${outcome(result.content)}"
            }
        }
        return out.takeLast(MAX_TRIES)
    }

    private fun outcome(result: String): String {
        val code = Regex("^exit code (-?\\d+)").find(result)?.groupValues?.get(1)
        return when {
            code == "0" -> "ok"
            code != null -> "failed (exit $code)"
            result.startsWith("Started job ") -> "started as " + result.removePrefix("Started ").substringBefore(':')
            result.startsWith("Timed out") -> "timed out"
            else -> "not run"
        }
    }

    /** [summary] with the tries ([tries]) under it; a copy of an earlier list in the model's text is taken out first. */
    fun withTries(summary: String, tries: List<String>): String {
        val own = summary.replace(Regex(Regex.escape(TRIES_MARK) + "(\n\\d+\\. [^\n]*)*"), "").trim()
        return if (tries.isEmpty()) own else "$own\n\n$TRIES_MARK\n" + tries.joinToString("\n")
    }

    /** Starts the todo list Arcana writes under a summary (see [withTodos]). */
    private const val TODO_MARK = "Todo list at the time of this summary (kept by Arcana; [x] done, [~] in progress, [ ] to do):"

    /**
     * [summary] with the todo list as it stood ([todos], from [Todos.last] on the chat up to the cut): the calls that wrote it are summarized away, and without this the model
     * loses track of what is done. A list the model copied into its own text is replaced; nothing is added when there is no list. The items earlier lists had ([dropped], from
     * [Todos.dropped]) follow as history, only while both together stay short.
     */
    fun withTodos(summary: String, todos: List<TodoItem>, dropped: List<TodoItem> = emptyList()): String {
        val own = summary.substringBefore(TODO_MARK).trim()
        val history = dropped.takeIf { todos.size + it.size <= Todos.MAX_ITEMS }.orEmpty()
        if (todos.isEmpty() && history.isEmpty()) return own
        fun lines(items: List<TodoItem>) = items.joinToString("") { "\n- [${it.state}] ${it.text}" }
        return "$own\n\n$TODO_MARK" + lines(todos) + if (history.isEmpty()) "" else "\nOn earlier lists, since removed:" + lines(history)
    }

    /** What the model is sent: everything from the latest summary on (the summary included), or the whole chat when there is none. */
    fun forModel(messages: List<ChatMessage>): List<ChatMessage> {
        val last = messages.indexOfLast { isSummary(it) }
        return (if (last < 0) messages else messages.subList(last, messages.size)).filter { !it.displayOnly }
    }

    /**
     * Where a new summary would go: the index in [messages] of the oldest of the user's last [KEEP_USER_TURNS] turns (which stay as they are; with [keepTokens] the latest turns that fit in that many tokens stay instead),
     * or null when there is too little before it to be worth a summary.
     */
    fun cutPoint(messages: List<ChatMessage>, keepTokens: Int = 0): Int? {
        val from = messages.indexOfLast { isSummary(it) }.coerceAtLeast(0)
        val turns = messages.indices.filter { it >= from && messages[it].role == "user" && !isSummary(messages[it]) && !Oracul.isOpinion(messages[it]) }
        val keep = if (keepTokens > 0) keptTurns(messages, turns, keepTokens) else KEEP_USER_TURNS
        if (keep >= 1 && turns.size >= keep) {
            val cut = turns[turns.size - keep]
            if (cut - from >= MIN_MESSAGES) return cut
        }
        return insideTurn(messages, from, keepTokens)
    }

    /**
     * A chat that is one long turn (a request and a long run of tool rounds) has no earlier turn to summarize: cut between two rounds instead, at an assistant message,
     * so the latest rounds that fit in [keepTokens] (a quarter of nothing is not kept: at least the last round) stay and the rounds before them become the summary.
     */
    private fun insideTurn(messages: List<ChatMessage>, from: Int, keepTokens: Int): Int? {
        var tokens = 0
        var cut = -1
        for (i in messages.indices.reversed()) {
            if (i <= from) break
            val m = messages[i]
            tokens += messageTokens(m)
            if (m.role == "assistant" && !isSummary(m) && tokens >= keepTokens.coerceAtLeast(1)) { cut = i; break }
        }
        // the latest round always stays, so the cut is never the last message's round start when it is the only one
        return if (cut > 0 && cut - from >= MIN_MESSAGES) cut else null
    }

    /**
     * How many of the latest turns fit in [keepTokens] (a turn runs from a message of the user to the next one; text counts about 4 characters per token): as many as fit, and
     * always at least the latest turn, which is the one being worked on.
     */
    private fun keptTurns(messages: List<ChatMessage>, turns: List<Int>, keepTokens: Int): Int {
        var tokens = 0
        var kept = 0
        for (i in turns.indices.reversed()) {
            val end = if (i == turns.lastIndex) messages.size else turns[i + 1]
            val size = messages.subList(turns[i], end).sumOf { messageTokens(it) }
            if (kept >= 1 && tokens + size > keepTokens) break
            tokens += size
            kept++
        }
        return kept
    }

    /** The part of [messages] a summary made at [cut] would replace for the model: from the latest summary (kept, so summaries chain) up to [cut]. */
    fun toSummarize(messages: List<ChatMessage>, cut: Int): List<ChatMessage> = forModel(messages.subList(0, cut))

    /**
     * About how many tokens [text] is: 4 characters a token for plain ASCII (English, code), 2.5 for everything else (Cyrillic, accents, CJK take more tokens per character
     * in the Qwen and Gemma tokenizers). An estimate for when Ollama has not counted yet.
     */
    fun tokens(text: String): Int {
        var ascii = 0
        for (c in text) if (c.code < 128) ascii++
        return ascii / 4 + ((text.length - ascii) * 2 / 5)
    }

    /** About how many tokens [m] takes in a request: what the model is really sent for it ([ChatMessage.sent] when frozen) and its tool calls. */
    fun messageTokens(m: ChatMessage): Int = tokens(m.sent.ifEmpty { m.content }) + m.toolCalls.sumOf { tokens(it.function.arguments.toString()) } + 1

    /** One message as the summarizer reads it: who said it, the text, the tools called with their arguments (paths and queries matter), tool results shortened. */
    private fun entry(m: ChatMessage): String = when {
        isSummary(m) -> "EARLIER SUMMARY:\n${summaryText(m)}"
        m.role == "user" -> "USER:\n${m.content}" + m.noteNames.joinToString("") { "\n(attached note: $it)" } + m.files.joinToString("") { "\n(attached file: ${it.name})" }
        m.role == "tool" -> "TOOL RESULT (${m.toolName ?: "tool"}):\n" + m.content.take(TOOL_RESULT_CHARS) + if (m.content.length > TOOL_RESULT_CHARS) "\n… (${m.content.length} characters in all)" else ""
        else -> "ASSISTANT:\n${m.content}" + m.toolCalls.joinToString("") { "\n(called ${it.function.name}(${it.function.arguments.toString().let { a -> if (a.length > CALL_ARGS_CHARS) a.take(CALL_ARGS_CHARS) + "…" else a }}))" }
    }

    /** [part] as one plain text for the summarizer; a very long text keeps its start and its end (see [pieces] for the whole of it). */
    fun transcript(part: List<ChatMessage>): String {
        val text = part.joinToString("\n\n") { entry(it) }
        return if (text.length <= MAX_TRANSCRIPT) text else text.take(MAX_TRANSCRIPT / 2) + "\n\n… (the middle is left out) …\n\n" + text.takeLast(MAX_TRANSCRIPT / 2)
    }

    /**
     * [part] as texts of at most [MAX_TRANSCRIPT] characters each, split between messages (a single longer message is split inside it), so all of it can be summarized:
     * the first piece alone, each next one with the summary so far ([pieceRequest]). Nothing in the middle is left out.
     */
    fun pieces(part: List<ChatMessage>): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        for (text in part.map { entry(it) }) {
            if (current.isNotEmpty() && current.length + 2 + text.length > MAX_TRANSCRIPT) { out += current.toString(); current.clear() }
            var rest = text
            while (rest.length > MAX_TRANSCRIPT) { if (current.isNotEmpty()) { out += current.toString(); current.clear() }; out += rest.take(MAX_TRANSCRIPT); rest = rest.drop(MAX_TRANSCRIPT) }
            if (current.isNotEmpty()) current.append("\n\n")
            current.append(rest)
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    /** The request that summarizes one of the [pieces]: with the summary of the pieces before it ([earlier]), so the result covers everything up to the end of this piece. */
    fun pieceRequest(piece: String, earlier: String, coding: Boolean = false): List<ChatMessage> = listOf(
        ChatMessage.system(if (coding) INSTRUCTIONS + "\n\n" + CODE_INSTRUCTIONS else INSTRUCTIONS),
        ChatMessage.user(if (earlier.isBlank()) piece else "EARLIER SUMMARY (of the conversation before this part; keep what still matters from it):\n$earlier\n\nTHE CONVERSATION GOES ON:\n\n$piece"),
    )

    private const val CALL_ARGS_CHARS = 200

    /** What a summary of a coding session must keep (proposal 0016), added to [INSTRUCTIONS] while a Working folder is set: the next round needs paths, results and open failures, not the story. */
    val CODE_INSTRUCTIONS: String get() = PromptCatalog.text("compaction-code", CODE_INSTRUCTIONS_DEFAULT)
    const val CODE_INSTRUCTIONS_DEFAULT = "This conversation is a coding session in a project, so the summary is a handover to an engineer who must go on without seeing it. Use these headings, leave a heading out when it is empty: " +
        "GOAL (what the user asked for, with their constraints, word for word where short); " +
        "FILES CHANGED (every path, and in one line what was changed in it; copy names of functions and classes exactly); " +
        "FILES READ THAT MATTER (path, and the fact learned from it that the work depends on); " +
        "COMMANDS AND RESULTS (the build, test and lint commands that were run, the last result of each: passed, or the failing test names and the first error line); " +
        "OPEN FAILURES (what still fails and what is known about the cause); " +
        "DECISIONS (what was chosen and why, what was tried and did not work, so it is not tried again); " +
        "NEXT STEPS (what remains, in order). Do not copy code or long output; keep paths, names, numbers and error messages exact. " +
        "Keep every rule the user gave about what to do or never do, word for word."

    val INSTRUCTIONS: String get() = PromptCatalog.text("compaction", INSTRUCTIONS_DEFAULT)
    const val INSTRUCTIONS_DEFAULT = "You compress a conversation between a user and an assistant so the work can go on from a short text. " +
        "Write a concise but complete summary: what the user wants, what was decided, the facts, numbers, names, file and note paths that matter (copy them exactly), " +
        "what was done and with what result, and what is still open. Keep every rule the user gave about what to do or never do, word for word. " +
        "Keep the language of the conversation. Write only the summary, no introduction."
}
