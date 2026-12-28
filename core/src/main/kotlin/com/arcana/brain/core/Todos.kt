package com.arcana.brain.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** The chat tool for a model's own task list; the chat answers it (see [Todos]) and shows the list's progress in the status bar. */
const val TODO = "todo"

val TODO_DEFINITION: JsonObject = buildJsonObject {
    put("type", "function")
    putJsonObject("function") {
        put("name", TODO)
        put(
            "description",
            "Keep a short task list for a job with three or more steps, so you and the user can see the plan and what is done. Call it with the WHOLE list each time " +
                "(it replaces the old one): one item per line, plain text (not a JSON array), starting with [ ] (to do), [~] (doing now, at most one) or [x] (done); no other symbols. Call it first to plan, then again after each step to " +
                "tick it off, and carry on with the next item. Do not use it for a one-step question. An empty list clears it. It changes nothing in the vault and asks nothing.",
        )
        putJsonObject("parameters") {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("items") {
                    put("type", "string")
                    put("description", "The whole list, one item per line, for example: [x] read the note\n[~] write the summary\n[ ] save it to Reports")
                }
            }
            putJsonArray("required") { add(JsonPrimitive("items")) }
        }
    }
}

/** One line of the list: [state] is ' ' (to do), '~' (doing now) or 'x' (done). */
data class TodoItem(val state: Char, val text: String) {
    val done: Boolean get() = state == 'x'
}

object Todos {
    const val MAX_ITEMS = 20
    private const val MAX_TEXT = 120
    private val BODY_KEYS = listOf("text", "task", "title", "item", "step", "content")
    private val line = Regex("""^\s*(?:[-*]|\d+[.)])?\s*(?:\[\s*([^\]]?)\s*\]|\(\s*([^)]?)\s*\)|([□☐◻○⬜▸▶►☑✓✔✅■▪●◉]))?\s*(.+?)\s*$""")

    /**
     * The list text out of the `items` argument, whatever shape the model sent: the string asked for (one item per line), a JSON array of strings (a model that thinks of a list as an
     * array), a string that holds such an array (`["▸ first", "□ second"]`), or an array of objects with a `text` (and a `status` or `done`).
     */
    fun text(argument: JsonElement?): String {
        fun one(e: JsonElement): String = when (e) {
            is JsonObject -> {
                val body = BODY_KEYS.firstNotNullOfOrNull { k -> (e[k] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } }.orEmpty()
                if (body.isEmpty()) "" else "[${state(e)}] $body"
            }
            is JsonPrimitive -> e.content
            else -> ""
        }
        return when (argument) {
            null -> ""
            is JsonArray -> argument.joinToString("\n") { one(it) }
            is JsonPrimitive -> {
                val t = argument.content.trim()
                val parsed = if (t.startsWith("[") && t.endsWith("]")) runCatching { Json.parseToJsonElement(t) }.getOrNull() as? JsonArray else null
                // `[ ] task` is a one-item list, not an array: only a text that really is a JSON array is unpacked
                when {
                    parsed != null && parsed.isNotEmpty() && parsed.all { it is JsonPrimitive && it.isString || it is JsonObject } -> parsed.joinToString("\n") { one(it) }
                    parsed == null && BROKEN_START.containsMatchIn(t) -> salvage(t)
                    else -> argument.content
                }
            }
            else -> ""
        }
    }

    /** A string that opens like an array of strings or objects (`["`, `[{"`); `[ ]`, `[~]` and `[x]` do not. */
    private val BROKEN_START = Regex("""^\[\s*[{"]""")
    private val BROKEN_ENDS = Regex("""^\[[\s{"]*|["}\s]*]$""")

    /** Between two items of such a string: a line break (real, or written as `\n`) or `", "` and `"}, {"`. */
    private val BROKEN_BREAK = Regex("""\\n|\n|"\s*}?\s*,\s*\{?\s*"""")

    /**
     * A list written half as a mark and half as JSON, which no JSON reader takes: `[{"~] first\n[ ] second"}]`, seen from qwen. The wrapping goes, the items are split,
     * and a mark that lost its `[` gets it back. Without this the whole text was one item, and the result quoted it back to the model, which then wrote it again.
     */
    private fun salvage(broken: String): String = broken.replace(BROKEN_ENDS, "").split(BROKEN_BREAK)
        .map { it.trim().trim('"', '{', '}').trim() }.filter { it.isNotEmpty() }
        .joinToString("\n") { if (it.startsWith("]") || it.startsWith("~]") || it.startsWith("x]")) "[$it" else it }

    /** The list in [text]: a line may start with `[ ]`, `[~]` or `[x]` (a bullet or number before it is fine); a line without a mark is an item still to do. */
    fun parse(text: String): List<TodoItem> = text.lineSequence().filter { it.isNotBlank() }.mapNotNull { raw ->
        val m = line.matchEntire(raw) ?: return@mapNotNull null
        val mark = (m.groupValues[1] + m.groupValues[2] + m.groupValues[3]).trim().lowercase()
        val body = m.groupValues[4].take(MAX_TEXT)
        TodoItem(when (mark) { "x", "✓", "✔", "done", "☑", "✅", "■" -> 'x'; "~", ">", "-", "*", "doing", "▸", "▶", "►" -> '~'; else -> ' ' }, body)
    }.take(MAX_ITEMS).toList()

    /** The list as the `todo` calls among [messages] leave it (empty when there was none, or when the last one cleared the list). */
    fun last(messages: List<ChatMessage>): List<TodoItem> =
        messages.flatMap { m -> m.toolCalls.filter { it.name == TODO } }.fold(emptyList()) { list, call -> apply(list, call.arguments["items"]) }

    /** The items earlier lists among [messages] had that the latest list no longer has, each as it was last seen. */
    fun dropped(messages: List<ChatMessage>): List<TodoItem> {
        var list = emptyList<TodoItem>()
        val seen = LinkedHashMap<String, TodoItem>()
        for (call in messages.flatMap { m -> m.toolCalls.filter { it.name == TODO } }) {
            list = apply(list, call.arguments["items"])
            list.forEach { seen[it.text] = it }
        }
        val now = list.map { it.text }.toSet()
        return seen.values.filter { it.text !in now }
    }

    /** The argument says "no list": nothing, an empty text or an empty array. Only this clears the list. */
    fun clears(argument: JsonElement?): Boolean =
        argument == null || array(argument)?.isEmpty() == true || (argument as? JsonPrimitive)?.content?.isBlank() == true

    /**
     * [previous] after one `todo` call. Usually the argument is the whole new list. A model may also send only what changed (`{"id": "3", "status": "done"}`, no text):
     * the text is then the one of the item with that number, and items not named stay as they are. Something that cannot be read leaves the list alone.
     */
    fun apply(previous: List<TodoItem>, argument: JsonElement?): List<TodoItem> {
        if (clears(argument)) return emptyList()
        val objects = array(argument)?.filterIsInstance<JsonObject>().orEmpty()
        fun body(o: JsonObject) = BODY_KEYS.firstNotNullOfOrNull { k -> (o[k] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } }
        fun number(o: JsonObject) = (o["id"] as? JsonPrimitive)?.content?.trim()?.toIntOrNull()?.takeIf { it in 1..previous.size }
        if (objects.isEmpty() || objects.all { body(it) != null }) return parse(text(argument)).ifEmpty { previous }
        val changed = objects.mapNotNull { o ->
            val n = number(o)
            val words = body(o)?.take(MAX_TEXT) ?: n?.let { previous[it - 1].text } ?: return@mapNotNull null
            val state = if (o["status"] == null && o["done"] == null && o["completed"] == null) n?.let { previous[it - 1].state } ?: ' ' else state(o)
            n to TodoItem(state, words)
        }
        // some text given: a new list; none: an update of the items named
        if (objects.any { body(it) != null }) return changed.map { it.second }.take(MAX_ITEMS).ifEmpty { previous }
        val byNumber = changed.mapNotNull { (n, item) -> n?.let { it to item } }.toMap()
        return previous.mapIndexed { i, item -> byNumber[i + 1] ?: item }
    }

    /** The argument as a JSON array, whether it came as one or as a string holding one. */
    private fun array(argument: JsonElement?): JsonArray? = argument as? JsonArray
        ?: (argument as? JsonPrimitive)?.content?.trim()?.takeIf { it.startsWith("[") && it.endsWith("]") }?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() as? JsonArray }

    private fun state(o: JsonObject): Char {
        val status = (o["status"] as? JsonPrimitive)?.content.orEmpty().lowercase()
        val done = (o["done"] as? JsonPrimitive)?.content == "true" || (o["completed"] as? JsonPrimitive)?.content == "true"
        return when { done || status in setOf("done", "completed", "x") -> 'x'; status in setOf("doing", "in_progress", "in progress", "active", "~") -> '~'; else -> ' ' }
    }

    fun doneCount(items: List<TodoItem>) = items.count { it.done }

    private fun mark(item: TodoItem) = when (item.state) { 'x' -> "[x]"; '~' -> "[~]"; else -> "[ ]" }

    /** The list as the chat shows it and as the model gets it back. */
    fun render(items: List<TodoItem>): String = items.mapIndexed { i, it -> "${i + 1}. ${mark(it)} ${it.text}" }.joinToString("\n")

    /** The result of a `todo` call: the list, how far it is, and what to do next. */
    fun describe(items: List<TodoItem>): String {
        if (items.isEmpty()) return "Todo list cleared."
        val done = doneCount(items)
        val doing = items.count { it.state == '~' }
        val next = items.firstOrNull { !it.done }
        val advice = when {
            next == null -> "Every item is done: give the final answer now."
            doing > 1 -> "More than one item is marked [~]: only one should be in progress. Carry on with: ${next.text}"
            doing == 0 -> "Nothing is marked [~] yet: start with \"${next.text}\" (call todo again with it marked) or just do it."
            else -> "Carry on with: ${items.first { it.state == '~' }.text}"
        }
        return render(items) + "\n$done of ${items.size} done. $advice"
    }
}
