package com.arcana.brain.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * The arguments of a tool call checked against the tool's JSON schema before anything runs or asks: what is harmless is fixed quietly, the rest is sent back to the
 * model as one `Error:` line that names each problem and the expected shape, so it can make the call again (and the user is never asked to approve a broken call).
 *
 * Fixed: a number or `true` where text is wanted (`5` → `"5"`), a list of lines where text is wanted (`todo` items sent as a list → one item per line), `"5"` or `5.0` for an
 * integer, `"true"` / `"false"` / `1` / `0` for a yes/no, one text where a list is wanted (a JSON list written as text is read as the list; several lines become several
 * items), an enum value in another case (`Keywords` → `keywords`), a missing required argument written under one other likely name (`user_question` → `question`,
 * `file` → `path`, a close misspelling), and an argument the tool does not have (dropped: the tool would ignore it).
 * Rejected: a required argument that is left out (an empty text is a value: `edit_file` with `new = ""` deletes), a value of the wrong kind that cannot be fixed (a list where a number is wanted, `abc` for an integer), and an enum value
 * that is not one of the allowed ones. Measured on the saved chats (1,604 calls with a known tool, 2026-11-28): 4 would be fixed (todo items as a list, ask_user options as text and its question as user_question, an unknown argument), none rejected; the tools' own lenient readers had hidden them, sometimes wrongly (a todo list sent as a list was read as empty).
 * See docs/tools-and-agent.md ("Argument check").
 */
object ToolArgs {
    /** The outcome: the arguments to run with ([args], fixed), what was fixed (for the trace), and the problems that stop the call (empty = it may go on). */
    class Checked(val args: JsonObject, val fixes: List<String>, val problems: List<String>) {
        val ok: Boolean get() = problems.isEmpty()
    }

    /** Checks [args] of tool [name] against its [schema] (`type: object` with `properties` and `required`); a schema without properties accepts anything. */
    fun check(name: String, schema: JsonObject, args: JsonObject): Checked {
        val props = schema["properties"] as? JsonObject ?: return Checked(args, emptyList(), emptyList())
        val required = (schema["required"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        val fixes = ArrayList<String>()
        val problems = ArrayList<String>()
        val out = LinkedHashMap<String, JsonElement>()
        // a required argument under another name (user_question for question, file for path): taken as that one when exactly one unknown name fits
        val renamed = LinkedHashMap<String, String>()
        for (key in required) {
            if (key in args) continue
            val fits = args.keys.filter { it !in props && it !in renamed && similar(it, key) }
            if (fits.size == 1) renamed[fits[0]] = key
        }
        val given = args.entries.map { (k, v) -> (renamed[k] ?: k) to v }
        renamed.forEach { (from, to) -> fixes += "$from read as $to" }
        val unknown = given.map { it.first }.filter { it !in props }
        for ((key, value) in given) {
            if (key !in props) continue
            if (value is JsonNull) continue // the same as leaving it out
            val prop = props[key] as? JsonObject ?: JsonObject(emptyMap())
            when (val r = coerce(key, prop, value)) {
                is Coerced.Same -> out[key] = value
                is Coerced.Fixed -> { out[key] = r.value; fixes += r.note }
                is Coerced.Wrong -> problems += r.problem
            }
        }
        for (key in required) {
            // only an argument left out counts: an empty text is a value (edit_file's new = "" deletes the old text)
            if (key in out || problems.any { it.startsWith("$key ") }) continue
            val guesses = unknown.filter { similar(it, key) }
            problems += if (guesses.isNotEmpty()) "$key is missing (you wrote ${guesses.joinToString(" and ")}: did you mean $key?)" else "$key is missing"
        }
        // an argument the tool does not have: dropped (the tool would ignore it)
        for (key in unknown) fixes += "dropped unknown argument $key"
        return Checked(JsonObject(out), fixes, problems)
    }

    /** The error the model gets for a [checked] call of tool [name] with [schema]: every problem, then the expected shape. */
    fun error(name: String, schema: JsonObject, checked: Checked): String =
        "Error: the arguments of $name do not fit: ${checked.problems.joinToString("; ")}. Nothing ran. Call it again as ${signature(name, schema)}."

    /** `read_file(path: string, start_line?: integer)`: the names, which are optional, and their kinds (an enum lists its values). */
    fun signature(name: String, schema: JsonObject): String {
        val props = schema["properties"] as? JsonObject ?: return "$name(…)"
        val required = (schema["required"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        return "$name(" + props.entries.joinToString(", ") { (key, p) ->
            val prop = p as? JsonObject
            val enum = (prop?.get("enum") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            val kind = if (!enum.isNullOrEmpty()) enum.joinToString("|") else typeOf(prop) ?: "any"
            (if (key in required) key else "$key?") + ": " + kind
        } + ")"
    }

    private sealed interface Coerced {
        object Same : Coerced
        class Fixed(val value: JsonElement, val note: String) : Coerced
        class Wrong(val problem: String) : Coerced
    }

    private fun typeOf(prop: JsonObject?): String? = (prop?.get("type") as? JsonPrimitive)?.contentOrNull

    private fun coerce(key: String, prop: JsonObject, value: JsonElement): Coerced {
        val enum = (prop["enum"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        val base = when (typeOf(prop)) {
            "string" -> toText(key, value)
            "integer" -> toInteger(key, value)
            "number" -> toNumber(key, value)
            "boolean" -> toBoolean(key, value)
            "array" -> toArray(key, prop, value)
            "object" -> if (value is JsonObject) Coerced.Same else Coerced.Wrong("$key must be an object")
            else -> Coerced.Same
        }
        if (enum.isNullOrEmpty() || base is Coerced.Wrong) return base
        val now = (if (base is Coerced.Fixed) base.value else value) as? JsonPrimitive ?: return base
        val text = now.contentOrNull ?: return base
        if (text in enum) return base
        val match = enum.firstOrNull { it.equals(text.trim(), ignoreCase = true) }
            ?: return Coerced.Wrong("$key must be one of ${enum.joinToString(", ")} (not \"${text.take(40)}\")")
        return Coerced.Fixed(JsonPrimitive(match), "$key \"$text\" read as \"$match\"")
    }

    private fun toText(key: String, value: JsonElement): Coerced = when {
        value is JsonPrimitive && value.isString -> Coerced.Same
        value is JsonPrimitive -> Coerced.Fixed(JsonPrimitive(value.content), "$key ${value.content} read as text")
        // a list of lines where one text is wanted (todo items, a note's lines): one per line
        value is JsonArray && value.all { it is JsonPrimitive } -> Coerced.Fixed(JsonPrimitive(value.joinToString("\n") { (it as JsonPrimitive).content }), "$key list joined into lines")
        else -> Coerced.Wrong("$key must be text, not ${kindOf(value)}")
    }

    private fun toInteger(key: String, value: JsonElement): Coerced {
        val p = value as? JsonPrimitive ?: return Coerced.Wrong("$key must be a whole number, not ${kindOf(value)}")
        if (!p.isString && p.longOrNull != null) return Coerced.Same
        val d = p.content.trim().toDoubleOrNull()
        if (d == null || d != Math.floor(d) || d.isInfinite()) return Coerced.Wrong("$key must be a whole number, not \"${p.content.take(40)}\"")
        return Coerced.Fixed(JsonPrimitive(d.toLong()), "$key \"${p.content}\" read as ${d.toLong()}")
    }

    private fun toNumber(key: String, value: JsonElement): Coerced {
        val p = value as? JsonPrimitive ?: return Coerced.Wrong("$key must be a number, not ${kindOf(value)}")
        if (!p.isString && p.doubleOrNull != null) return Coerced.Same
        val d = p.content.trim().toDoubleOrNull() ?: return Coerced.Wrong("$key must be a number, not \"${p.content.take(40)}\"")
        return Coerced.Fixed(JsonPrimitive(d), "$key \"${p.content}\" read as $d")
    }

    private fun toBoolean(key: String, value: JsonElement): Coerced {
        val p = value as? JsonPrimitive ?: return Coerced.Wrong("$key must be true or false, not ${kindOf(value)}")
        if (!p.isString && p.booleanOrNull != null) return Coerced.Same
        val b = when (p.content.trim().lowercase()) { "true", "yes", "1" -> true; "false", "no", "0" -> false; else -> null }
            ?: return Coerced.Wrong("$key must be true or false, not \"${p.content.take(40)}\"")
        return Coerced.Fixed(JsonPrimitive(b), "$key \"${p.content}\" read as $b")
    }

    private fun toArray(key: String, prop: JsonObject, value: JsonElement): Coerced {
        val itemType = typeOf(prop["items"] as? JsonObject)
        fun items(list: List<JsonElement>): Coerced {
            if (itemType != "string") return if (list === value) Coerced.Same else Coerced.Fixed(JsonArray(list), "$key read as a list")
            if (list.any { it !is JsonPrimitive }) return Coerced.Wrong("$key must be a list of texts")
            val texts = list.map { p -> (p as JsonPrimitive).let { if (it.isString) it else JsonPrimitive(it.content) } }
            return if (list === value && texts.zip(list).all { (a, b) -> a == b }) Coerced.Same else Coerced.Fixed(JsonArray(texts), "$key read as a list of texts")
        }
        if (value is JsonArray) return items(value)
        val p = value as? JsonPrimitive ?: return Coerced.Wrong("$key must be a list, not ${kindOf(value)}")
        val text = p.content.trim()
        // a JSON list written as text
        if (text.startsWith("[")) runCatching { kotlinx.serialization.json.Json.parseToJsonElement(text) }.getOrNull()?.let { if (it is JsonArray) return items(it).let { r -> if (r is Coerced.Same) Coerced.Fixed(it, "$key read as a list") else r } }
        val parts = when {
            '\n' in text -> text.lines()
            ';' in text -> text.split(';')
            '|' in text -> text.split('|')
            else -> listOf(text)
        }.map { it.trim() }.filter { it.isNotEmpty() }
        return Coerced.Fixed(JsonArray(parts.map { JsonPrimitive(it) }), "$key text read as a list of ${parts.size}")
    }

    private fun kindOf(value: JsonElement): String = when (value) {
        is JsonArray -> "a list"
        is JsonObject -> "an object"
        is JsonPrimitive -> if (value.isString) "text" else "\"${value.content}\""
        else -> "something else"
    }

    /** A likely misspelling or synonym of [wanted]: the same word in another case, close spelling, or a common other name. */
    internal fun similar(written: String, wanted: String): Boolean {
        val a = written.lowercase().replace("-", "_")
        val b = wanted.lowercase()
        if (a == b) return true
        if (SYNONYMS[b]?.contains(a) == true) return true
        if (a.endsWith("_$b") || a.startsWith("${b}_") || b.endsWith("_$a")) return true
        return a.length >= 3 && distance(a, b) <= (if (b.length <= 4) 1 else 2)
    }

    private val SYNONYMS = mapOf(
        "path" to setOf("file", "filename", "file_path", "filepath", "note", "note_path", "dir", "directory", "folder"),
        "query" to setOf("q", "search", "text", "term", "terms", "keywords", "question"),
        "question" to setOf("user_question", "prompt", "text", "message", "ask"),
        "command" to setOf("cmd", "shell", "script"),
        "url" to setOf("link", "address", "href", "uri"),
        "content" to setOf("text", "body", "markdown"),
        "items" to setOf("list", "todos", "tasks"),
        "name" to setOf("skill", "skill_name"),
    )

    private fun distance(a: String, b: String): Int {
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        return d[a.length][b.length]
    }
}
