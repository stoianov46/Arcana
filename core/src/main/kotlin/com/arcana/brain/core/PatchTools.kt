package com.arcana.brain.core

import java.nio.file.Files
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.arcana.brain.core.ToolBox.Companion.schema
import com.arcana.brain.core.ToolBox.Companion.str
import com.arcana.brain.core.ToolBox.Companion.MAX_DIFF_LINES
import com.arcana.brain.core.ToolBox.Companion.MAX_FILE_DIFF_LINES

/**
 * `apply_patch` (proposal 0016): edit one or more files with a unified diff, the way `git diff` writes it. Each hunk becomes an exact-text edit (the lines of its context and its `-` lines
 * become `old`, its context and `+` lines become `new`), so the tolerant matching of [EditMatch] applies (indentation, trailing spaces, line ends, the nearest text on a miss), the line numbers
 * in `@@` headers are not needed, and all files are changed or none. A new file is `--- /dev/null`; deleting and renaming are `delete_path` and `move_path`.
 */
object PatchParse {
    class Hunk(val old: String, val new: String)
    class FilePatch(val path: String, val create: Boolean, val hunks: List<Hunk>)

    /** The files and hunks of [patch]; throws IllegalArgumentException (for the model) when it is not a diff it can use. */
    fun parse(patch: String): List<FilePatch> {
        val lines = patch.replace("\r\n", "\n").split("\n")
        val out = ArrayList<FilePatch>()
        var i = 0
        fun cleanPath(raw: String): String = raw.trim().substringBefore('\t').removePrefix("a/").removePrefix("b/").trim('"')
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("--- ") && i + 1 < lines.size && lines[i + 1].startsWith("+++ ")) {
                val from = cleanPath(line.removePrefix("--- "))
                val to = cleanPath(lines[i + 1].removePrefix("+++ "))
                require(to != "/dev/null") { "$from: deleting a file is not done by a patch; use delete_path." }
                require(from == "/dev/null" || from == to) { "A patch that renames a file ($from → $to) is not supported; use move_path, then patch." }
                i += 2
                val hunks = ArrayList<Hunk>()
                while (i < lines.size && !(lines[i].startsWith("--- ") && i + 1 < lines.size && lines[i + 1].startsWith("+++ ")) && !lines[i].startsWith("diff ")) {
                    if (!lines[i].startsWith("@@")) { i++; continue }
                    i++
                    val old = ArrayList<String>(); val new = ArrayList<String>()
                    while (i < lines.size && !lines[i].startsWith("@@") && !lines[i].startsWith("diff ") && !(lines[i].startsWith("--- ") && i + 1 < lines.size && lines[i + 1].startsWith("+++ "))) {
                        val l = lines[i]
                        when {
                            l.startsWith("\\") -> {}
                            l.startsWith("+") -> new += l.substring(1)
                            l.startsWith("-") -> old += l.substring(1)
                            l.startsWith(" ") -> { old += l.substring(1); new += l.substring(1) }
                            l.isEmpty() -> { if (i < lines.size - 1) { old += ""; new += "" } } // an empty line inside a hunk is an empty context line
                            else -> throw IllegalArgumentException("A hunk line must start with a space, + or -: \"${l.take(60)}\".")
                        }
                        i++
                    }
                    // trailing empty context lines come from the blank line that ends the patch text
                    while (old.isNotEmpty() && new.isNotEmpty() && old.last().isEmpty() && new.last().isEmpty() && old.size > 1 && (i >= lines.size || !lines[i].startsWith(" "))) { old.removeLast(); new.removeLast() }
                    hunks += Hunk(old.joinToString("\n"), new.joinToString("\n"))
                }
                require(hunks.isNotEmpty()) { "$to has no hunk (@@ … @@ lines)." }
                out += FilePatch(to, from == "/dev/null", hunks)
            } else i++
        }
        require(out.isNotEmpty()) { "That is not a unified diff: it needs `--- path` and `+++ path` lines, then hunks that start with @@." }
        return out
    }
}

internal fun ToolBox.patchTool() = ToolSpec(
    "apply_patch", "Change one or more files with a unified diff, as `git diff` writes it: `--- a/path`, `+++ b/path`, then hunks (`@@ … @@`) whose lines start with a space (unchanged), - (removed) or + (added). " +
        "Give 2 or 3 unchanged lines around every change so it can be found; line numbers are not needed. A new file is `--- /dev/null`. All files are changed or none. " +
        "Example:\n--- a/src/app.py\n+++ b/src/app.py\n@@\n def greet(name):\n-    return 'hi ' + name\n+    return f'hi {name}'\n \n" +
        "For one small change edit_file is simpler. Deleting or renaming a file: delete_path, move_path.",
    schema("patch" to ("string" to "The unified diff text"), required = listOf("patch")),
    ToolRisk.Write, { a -> runCatching { PatchParse.parse(a.str("patch")).joinToString(", ") { it.path } }.getOrDefault("(patch)") },
    { a ->
        val files = runCatching { PatchParse.parse(a.str("patch")) }.getOrNull()
        val lines = ArrayList<String>()
        for (f in files.orEmpty()) {
            val text = if (f.create) "" else currentText(f.path)
            val applied = if (text == null) null else runCatching { EditMatch.apply(text, f.hunks.map { EditMatch.Edit(it.old, it.new) }) }.getOrNull()
            val diff = if (applied != null && text != null) Diff.unified(text, applied.text) else null
            lines += (if (f.create) "Create " else "Patch ") + f.path
            if (diff != null) lines += diff.take(MAX_FILE_DIFF_LINES) else lines += f.hunks.flatMap { h -> h.old.lines().take(6).map { "- $it" } + h.new.lines().take(6).map { "+ $it" } }
        }
        lines.ifEmpty { a.str("patch").lines().take(MAX_DIFF_LINES) }
    },
) { a ->
    val files = PatchParse.parse(a.str("patch"))
    // all files first, in memory; nothing is written unless every hunk of every file fits
    class Plan(val raw: String, val file: java.nio.file.Path, val before: String?, val after: String, val applied: EditMatch.Applied?)
    val plans = files.map { f ->
        fenceReason(ToolCall(ToolFunction("write_file", buildJsonObject { put("path", JsonPrimitive(f.path)) })))?.let { throw IllegalArgumentException("blocked: the run is fenced to $fence: $it") }
        val file = writable(f.path)
        if (f.create) {
            require(!Files.exists(file)) { "${f.path} already exists; patch it without --- /dev/null, or use edit_file." }
            Plan(f.path, file, null, f.hunks.joinToString("\n") { it.new }.let { if (it.endsWith("\n")) it else it + "\n" }, null)
        } else {
            requireExists(f.path, file)
            require(Files.isRegularFile(file)) { "${f.path} is a folder, not a file." }
            val text = Files.readString(file)
            stamps.refusal(file, text, f.path, mustHaveRead = true)?.let { throw IllegalArgumentException(it) }
            val applied = try { EditMatch.apply(text, f.hunks.map { EditMatch.Edit(it.old, it.new) }) } catch (e: IllegalArgumentException) { throw IllegalArgumentException("${f.path}: ${e.message} Nothing was changed.") }
            Plan(f.path, file, text, applied.text, applied)
        }
    }
    val notes = ArrayList<String>()
    for (p in plans) {
        val saved = if (p.before != null) backup(p.file) else null
        val after = if (p.before == null) signed(p.file, p.after, "apply_patch") else p.after
        FileStamps.writeAtomic(p.file, after)
        stamps.saw(p.file, after)
        runCatching { journal.record(p.file, if (p.before == null) ChangeJournal.Kind.Created else ChangeJournal.Kind.Replaced, "apply_patch", backup = saved) }
        notes += (if (p.before == null) "Created ${p.raw}" else "Patched ${p.raw}: ${p.applied!!.changes} change${if (p.applied.changes == 1) "" else "s"}" + (if (p.applied.notes.isEmpty()) "" else " (" + p.applied.notes.joinToString("; ") + ")")) + syntaxNote(p.file, jail)
    }
    "Patched ${plans.size} file${if (plans.size == 1) "" else "s"}. The old versions are backed up.\n" + notes.joinToString("\n")
}
