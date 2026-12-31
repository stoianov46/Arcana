package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import com.arcana.brain.core.ToolBox.Companion.READ_LIMIT
import com.arcana.brain.core.ToolBox.Companion.LIST_LIMIT
import com.arcana.brain.core.ToolBox.Companion.FIND_LIMIT
import com.arcana.brain.core.ToolBox.Companion.GREP_LIMIT
import com.arcana.brain.core.ToolBox.Companion.GREP_LINE
import com.arcana.brain.core.ToolBox.Companion.RANGE_LINES
import com.arcana.brain.core.ToolBox.Companion.HIDDEN_SKIP
import com.arcana.brain.core.ToolBox.Companion.TREE_LIMIT
import com.arcana.brain.core.ToolBox.Companion.TREE_DEPTH
import com.arcana.brain.core.ToolBox.Companion.FIND_DEPTH
import com.arcana.brain.core.ToolBox.Companion.FIND_VISIT_LIMIT
import com.arcana.brain.core.ToolBox.Companion.FIND_SECONDS
import com.arcana.brain.core.ToolBox.Companion.FIND_SKIP
import com.arcana.brain.core.ToolBox.Companion.PREVIEW_LINES
import com.arcana.brain.core.ToolBox.Companion.PROJECT_FILES
import com.arcana.brain.core.ToolBox.Companion.PROJECT_NOTES_LIMIT
import com.arcana.brain.core.ToolBox.Companion.PROJECT_NOISE
import com.arcana.brain.core.ToolBox.Companion.MAX_DIFF_LINES
import com.arcana.brain.core.ToolBox.Companion.MAX_FILE_DIFF_LINES
import com.arcana.brain.core.ToolBox.Companion.MAX_DIFF_BYTES
import com.arcana.brain.core.ToolBox.Companion.PROTECTED
import com.arcana.brain.core.ToolBox.Companion.FILE_TOOLS
import com.arcana.brain.core.ToolBox.Companion.schema
import com.arcana.brain.core.ToolBox.Companion.bool
import com.arcana.brain.core.ToolBox.Companion.str
import com.arcana.brain.core.ToolBox.Companion.int

// The tools on files in the allowed folders (list, find, grep, read, write, edit, delete, move) and their helpers: backups, the trash, the walk over folders. Split out of Tools.kt (proposal 0007, phase 3): extension functions of ToolBox, which offers them in `specs`.

/** [file] must exist: says so (and how paths are read) instead of a vague "not a file/folder". */
/**
 * Breadth-first, so shallow matches come first. Unreadable folders are skipped (a plain walk dies on the first one, e.g. in ~/Library),
 * as are hidden folders and bulky ones that never hold what people look for.
 */
internal fun ToolBox.findByName(start: Path, needle: String): List<String> {
    val found = ArrayList<String>()
    scan(start) { child, isDir ->
        if (child.fileName.toString().lowercase().contains(needle)) found += if (isDir) "$child/" else child.toString()
        found.size <= FIND_LIMIT
    }
    return found
}

/**
 * Visits what is below [start], breadth-first, calling [visit] with each entry (and whether it is a folder) until it returns false
 * or a limit is hit (entries visited, time). Bulky and secret folders are not entered, unreadable ones are skipped.
 */
internal fun ToolBox.scan(start: Path, visit: (Path, Boolean) -> Boolean) {
    val queue = ArrayDeque<Pair<Path, Int>>().apply { add(start to 0) }
    val ignore = GitIgnore.forFolder(start)
    var visited = 0
    val deadline = System.nanoTime() + FIND_SECONDS * 1_000_000_000L
    while (queue.isNotEmpty() && visited < FIND_VISIT_LIMIT && System.nanoTime() < deadline) {
        val (dir, depth) = queue.removeFirst()
        val children = try { Files.newDirectoryStream(dir).use { it.toList() } } catch (e: Exception) { continue }
        for (child in children.sortedBy { it.fileName.toString().lowercase() }) {
            visited++
            val isDir = Files.isDirectory(child, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            if (!ignore.isEmpty && ignore.ignores(child, isDir)) continue
            if (!visit(child, isDir)) return
            val name = child.fileName.toString()
            if (isDir && depth + 1 < FIND_DEPTH && name !in FIND_SKIP && name !in HIDDEN_SKIP) queue.add(child to depth + 1)
        }
    }
}

/** The folders a search tool looks in: the one named by [raw], or every allowed folder when it is empty. */
internal fun ToolBox.searchRoots(raw: String): List<Path> =
    if (raw.isBlank()) access.roots else listOf(access.resolve(raw, base).also { dir ->
        requireExists(raw, dir)
        require(Files.isDirectory(dir)) { "$raw is a file, not a folder." }
    })

/** Where `grep_files` looks: like [searchRoots], but [raw] may also be one file. A file it could not search is refused with the reason, so that it does not read as "no match". */
internal fun ToolBox.grepRoots(raw: String): List<Path> {
    val file = if (raw.isBlank()) null else access.resolve(raw, base).takeIf { Files.isRegularFile(it) }
    if (file == null) return searchRoots(raw)
    require(!SecretFiles.isSecret(file)) { SecretFiles.refusal(raw) }
    require(!TextFiles.isPdf(file)) { "$raw is a PDF, which grep_files cannot search. Use read_file to read its text." }
    require(Files.size(file) <= TextFiles.MAX_FILE_BYTES) { "$raw is larger than ${TextFiles.MAX_FILE_BYTES / (1024 * 1024)} MB, too large to search." }
    require(runCatching { Files.readAllLines(file) }.isSuccess) { "$raw cannot be read as text (a binary file, or not UTF-8)." }
    return listOf(file)
}

// A glob (for example any .kt file anywhere, or Paywall in the name); without a slash it is matched against the file name only.
internal fun ToolBox.globMatcher(glob: String): (Path, Path) -> Boolean {
    val pattern = glob.trim()
    val matcher = try { java.nio.file.FileSystems.getDefault().getPathMatcher("glob:$pattern") } catch (e: Exception) { throw IllegalArgumentException("\"$glob\" is not a valid glob. Examples: *.kt, **/*.java, *Paywall*.{kt,java}") }
    val byName = '/' !in pattern
    return { root, file -> if (byName) matcher.matches(file.fileName) else matcher.matches(root.relativize(file)) }
}

/** How `grep_files` reports: the matching lines (with [context] lines around each, grep style), only the files, or the number of matching lines per file. */
internal enum class GrepOutput { Lines, Files, Count }

/**
 * The hits of [regex] below [start], or in [start] itself when it is a file ([glob] and .gitignore then do not apply: the file was named). [limit] counts the matching lines (context lines come on top); [perFile] caps the matches shown per file so one big file does not use up the answer.
 * Lines: `file:12: text` for a match and `file-11- text` for a context line, `--` between groups that do not touch. Files: one path each. Count: `file: 7`.
 */
internal fun ToolBox.grep(start: Path, regex: Regex, glob: String, limit: Int, context: Int = 0, perFile: Int = Int.MAX_VALUE, output: GrepOutput = GrepOutput.Lines): List<String> {
    val hits = ArrayList<String>()
    val accepts = if (glob.isBlank()) null else globMatcher(glob)
    var matches = 0
    val single = Files.isRegularFile(start)
    fun search(file: Path, isDir: Boolean): Boolean {
        if (!isDir && Files.isRegularFile(file) && (single || accepts == null || accepts(start, file)) && !TextFiles.isPdf(file) && !SecretFiles.isSecret(file)) {
            val size = runCatching { Files.size(file) }.getOrDefault(Long.MAX_VALUE)
            if (size <= TextFiles.MAX_FILE_BYTES) {
                val lines = runCatching { Files.readAllLines(file) }.getOrNull()
                if (lines != null) {
                    val at = ArrayList<Int>()
                    for ((i, line) in lines.withIndex()) if (regex.containsMatchIn(line)) at += i
                    if (at.isNotEmpty()) {
                        when (output) {
                            GrepOutput.Files -> { hits += file.toString(); matches++ }
                            GrepOutput.Count -> { hits += "$file: ${at.size}"; matches++ }
                            GrepOutput.Lines -> {
                                val shown = at.take(perFile)
                                var next = -1 // the first line not shown yet
                                for (i in shown) {
                                    val from = maxOf(i - context, 0, next)
                                    if (next >= 0 && from > next) hits += "--"
                                    for (k in from..minOf(i + context, lines.size - 1)) {
                                        hits += if (k in shown) "$file:${k + 1}: ${lines[k].trim().take(GREP_LINE)}" else "$file-${k + 1}- ${lines[k].trim().take(GREP_LINE)}"
                                    }
                                    next = minOf(i + context, lines.size - 1) + 1
                                }
                                if (at.size > shown.size) hits += "$file: … ${at.size - shown.size} more matches in this file"
                                matches += shown.size
                            }
                        }
                        if (matches > limit) return false
                    }
                }
            }
        }
        return true
    }
    if (single) search(start, false) else scan(start, ::search)
    return hits
}

/** Every file below [dir] as a path relative to it (folders end with /), skipping hidden and bulky folders and unreadable ones. */
internal fun ToolBox.walkTree(dir: Path): List<String> {
    val out = ArrayList<String>()
    fun visit(folder: Path, depth: Int) {
        if (out.size > TREE_LIMIT) return
        val children = try { Files.newDirectoryStream(folder).use { it.toList() } } catch (e: Exception) { return }
        for (child in children.sortedBy { it.fileName.toString().lowercase() }) {
            val name = child.fileName.toString()
            val isDir = Files.isDirectory(child, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            out += dir.relativize(child).toString() + if (isDir) "/" else ""
            if (isDir && depth < TREE_DEPTH && name !in FIND_SKIP && name !in HIDDEN_SKIP) visit(child, depth + 1)
        }
    }
    visit(dir, 1)
    return out
}

/** For a relative path that exists nowhere: the places in the allowed folders where such a path does exist, so the model can retry with it. */
internal fun ToolBox.didYouMean(raw: String): String {
    val tail = raw.trim().trim('/').takeIf { it.isNotEmpty() && !it.startsWith("~") && !Path.of(it).isAbsolute } ?: return ""
    val last = tail.substringAfterLast('/').lowercase()
    val found = access.roots.flatMap { findByName(it, last) }.map { it.trimEnd('/') }.distinct()
    // the path as written ends the real one (a folder was left off the front), else the same file name in another folder (a folder was dropped from the middle)
    val matches = found.filter { it.lowercase().endsWith(tail.lowercase()) }
        .ifEmpty { found.filter { it.substringAfterLast('/').lowercase() == last } }
    return if (matches.isEmpty()) "" else " Did you mean: " + matches.take(5).joinToString(" or ") + "?"
}

internal fun ToolBox.requireExists(raw: String, file: Path) {
    require(Files.exists(file)) {
        "$raw does not exist" + (vault?.let { " (a relative path is looked up inside the vault, ${it.root})" }.orEmpty()) +
            ". Use an absolute path or ~/… for anything outside the vault." + didYouMean(raw)
    }
}

/** The search of the user's files in the chosen folders (code, configuration, text, documents), by words and meaning, with the line or page of each hit; see [ProjectSearch]. */
internal fun ToolBox.searchProjectTool(search: ProjectSearch) = ToolSpec(
    "search_files", "Search the user's FILES in the folders chosen for search (the working folder and the \"also search\" folders): CODE, configuration, text and DOCUMENTS (PDF, Word, HTML), by WORDS and by MEANING together, and get the best passages with the file path and where in it (a line for code, a page for a PDF). " +
        "Use it to find where something is implemented or defined, how a part works, or which document talks about a topic; then read_file the best hit (start_line near the line given). For an exact regular expression use grep_files. " +
        "mode: both, keywords (exact names, identifiers) or meaning (paraphrases; needs an embedding model); leave it out and the user's setting is used, normally both. The answer says which method really ran. Notes of the vault are searched with search_vault, not with this.",
    schema(
        "query" to ("string" to "What you are looking for, in a few words or a sentence"),
        "limit" to ("integer" to "How many hits (default ${HybridSearch.DEFAULT_LIMIT}, at most ${HybridSearch.MAX_LIMIT})"),
        "mode" to ("string" to "both, keywords or meaning (leave it out to use the user's setting)"),
        required = listOf("query"),
    ),
    ToolRisk.Read, { it.str("query") },
) { a -> search.answer(a.str("query"), a.int("limit") ?: HybridSearch.DEFAULT_LIMIT, RetrievalMode.of(a.str("mode"), searchMode)) }

/** Reads the file named by `path` (whole, or `start_line`..`end_line` numbered); what `read_file` and `cat` return. */
internal fun ToolBox.readFile(a: JsonObject): String {
    val file = access.resolve(a.str("path"), base)
    requireExists(a.str("path"), file)
    require(Files.isRegularFile(file)) { "${a.str("path")} is a folder, not a file. Use list_dir for folders." }
    require(!SecretFiles.isSecret(file)) { SecretFiles.refusal(a.str("path")) }
    if (!TextFiles.isPdf(file) && runCatching { Files.size(file) }.getOrDefault(Long.MAX_VALUE) <= TextFiles.MAX_FILE_BYTES) runCatching { stamps.saw(file, Files.readString(file)) }
    val from = a.int("start_line")
    val to = a.int("end_line")
    return if (TextFiles.isPdf(file)) {
        require(Files.size(file) <= TextFiles.MAX_PDF_BYTES) { "The PDF is too large." }
        cut(TextFiles.load(file).text)
    } else if (from != null || to != null) {
        require(Files.size(file) <= TextFiles.MAX_FILE_BYTES) { "The file is larger than ${TextFiles.MAX_FILE_BYTES / (1024 * 1024)} MB." }
        val lines = Files.readAllLines(file)
        val first = (from ?: 1).coerceAtLeast(1)
        require(first <= lines.size) { "${a.str("path")} has only ${lines.size} lines." }
        val last = minOf(to ?: (first + RANGE_LINES - 1), first + RANGE_LINES - 1, lines.size)
        val width = last.toString().length
        lines.subList(first - 1, last).withIndex().joinToString("\n") { (i, l) -> "${(first + i).toString().padStart(width)} | $l" } +
            if (last < lines.size) "\n… (${lines.size - last} more lines; continue with start_line=${last + 1})" else "\n(end of file, ${lines.size} lines)"
    } else {
        require(Files.size(file) <= TextFiles.MAX_FILE_BYTES) { "The file is larger than ${TextFiles.MAX_FILE_BYTES / (1024 * 1024)} MB." }
        val text = TextFiles.load(file).text
        if (text.length > READ_LIMIT) {
            text.take(READ_LIMIT) + "\n… (cut after $READ_LIMIT characters; the file has more. Read the rest with start_line / end_line)"
        } else text
    }
}

internal fun ToolBox.fileTools(): List<ToolSpec> = listOf(
    ToolSpec(
        "list_dir", "List the files and folders in a directory. Folders end with /. With recursive=true it lists everything below it as a tree of paths, which is how to see a whole module or project.",
        schema(
            "path" to ("string" to "Directory: absolute, ~/…, or relative to $relativeTo"),
            "recursive" to ("boolean" to "true to include all subfolders (up to 10 levels, tooling and build folders skipped)"),
            required = listOf("path"),
        ),
        ToolRisk.Read, { listOf(it.str("path"), if (it.bool("recursive")) "(recursive)" else "").filter { s -> s.isNotEmpty() }.joinToString("  ") },
    ) { a ->
        val dir = access.resolve(a.str("path"), base)
        requireExists(a.str("path"), dir)
        require(Files.isDirectory(dir)) { "${a.str("path")} is a file, not a folder." }
        val names = if (a.bool("recursive")) walkTree(dir) else
            Files.list(dir).use { s -> s.map { (if (Files.isDirectory(it)) "${it.fileName}/" else it.fileName.toString()) }.sorted().toList() }
        val limit = if (a.bool("recursive")) TREE_LIMIT else LIST_LIMIT
        when {
            names.isEmpty() -> "(empty)"
            names.size > limit -> names.take(limit).joinToString("\n") + "\n… and ${names.size - limit} more; list a subfolder to see them"
            else -> names.joinToString("\n")
        }
    },
    ToolSpec(
        "find_files", "Find files and folders below a directory (up to 20 levels) by part of the name and/or a glob pattern such as **/*.kt or *Paywall*.{kt,java}.",
        schema(
            "name" to ("string" to "Part of the name, case-insensitive, for example Arcana"),
            "glob" to ("string" to "Glob pattern. Without a / it is matched against the file name, otherwise against the path inside the search folder, e.g. src/**/*.kt"),
            "path" to ("string" to "Directory to search in: absolute, ~/…, or relative to $relativeTo. Leave empty to search every folder you may use (the vault and the extra folders)"),
        ),
        ToolRisk.Read, { a -> listOf(a.str("name"), a.str("glob"), a.str("path")).filter { it.isNotBlank() }.joinToString("  ") },
    ) { a ->
        val needle = a.str("name").lowercase()
        val glob = a.str("glob")
        require(needle.isNotBlank() || glob.isNotBlank()) { "Give part of a name or a glob pattern to look for." }
        val raw = a.str("path")
        val dirs = searchRoots(raw)
        val accepts = if (glob.isBlank()) null else globMatcher(glob)
        val found = dirs.flatMap { dir ->
            val out = ArrayList<String>()
            scan(dir) { child, isDir ->
                if ((needle.isBlank() || child.fileName.toString().lowercase().contains(needle)) && (accepts == null || accepts(dir, child))) out += if (isDir) "$child/" else child.toString()
                out.size <= FIND_LIMIT
            }
            out
        }.distinct()
        when {
            found.isEmpty() -> "Nothing matched inside ${raw.ifBlank { dirs.joinToString(", ") }} (Library, build, media and tooling or secret folders like .git and .ssh are not searched). If you know the project folder, search in it with path."
            found.size > FIND_LIMIT -> found.take(FIND_LIMIT).joinToString("\n") + "\n… more matches; use a longer name, a narrower glob or a deeper folder"
            else -> found.joinToString("\n")
        }
    },
    ToolSpec(
        "grep_files", "Search INSIDE files for a regular expression, like grep: returns file:line: text for each match. Use it to find where a class, function, string or setting is used or defined. Files ignored by the project's .gitignore are not searched. Example: grep_files(pattern: \"def total\\(\", path: \"src\"). " +
            "context: N adds N lines around each match (read a hit without a second call); output: files lists only the files that match, count gives the number of matching lines per file.",
        schema(
            "pattern" to ("string" to "Regular expression (a plain word works too), case-insensitive unless case_sensitive is true. Escape special characters like ( or . with a backslash"),
            // An eval run keeps the older wording, so that saved scores stay comparable.
            "path" to ("string" to "${if (evalRun) "Directory" else "File or directory"} to search in: absolute, ~/…, or relative to $relativeTo. Leave empty for every folder you may use"),
            "glob" to ("string" to "Only search files matching this glob, e.g. *.kt or src/**/*.java"),
            "context" to ("integer" to "Lines to show before and after each match (0 to 5, default 0)"),
            "case_sensitive" to ("boolean" to "true: match the case exactly (default false)"),
            "output" to ("string" to "lines (default), files (only the names of the files) or count (matching lines per file)"),
            "max_per_file" to ("integer" to "At most this many matches shown per file (default 20)"),
            required = listOf("pattern"),
        ),
        ToolRisk.Read, { a -> listOf(a.str("pattern"), a.str("glob"), a.str("path")).filter { it.isNotBlank() }.joinToString("  ") },
    ) { a ->
        require(a.str("pattern").isNotEmpty()) { "Give a pattern to search for." }
        val regex = try { if (a.bool("case_sensitive")) Regex(a.str("pattern")) else Regex(a.str("pattern"), RegexOption.IGNORE_CASE) } catch (e: Exception) { throw IllegalArgumentException("\"${a.str("pattern")}\" is not a valid regular expression (${e.message?.lineSequence()?.firstOrNull()}). Escape ( ) [ ] . * + ? with a backslash, or search for a simpler word.") }
        val raw = a.str("path")
        val dirs = grepRoots(raw)
        val hits = ArrayList<String>()
        val output = when (val o = a.str("output").trim().lowercase()) { "", "lines" -> GrepOutput.Lines; "files" -> GrepOutput.Files; "count" -> GrepOutput.Count; else -> throw IllegalArgumentException("output must be lines, files or count, not \"$o\".") }
        val context = (a.int("context") ?: 0).coerceIn(0, 5)
        val perFile = (a.int("max_per_file") ?: 20).coerceIn(1, 200)
        val cap = GREP_LIMIT * (1 + 2 * context)
        for (dir in dirs) if (hits.size <= cap) hits += grep(dir, regex, a.str("glob"), GREP_LIMIT, context, perFile, output)
        when {
            hits.isEmpty() && dirs.singleOrNull()?.let { Files.isRegularFile(it) } == true -> "No line matches \"${a.str("pattern")}\" in $raw."
            hits.isEmpty() -> "No line matches \"${a.str("pattern")}\" inside ${raw.ifBlank { dirs.joinToString(", ") }}${if (a.str("glob").isBlank()) "" else " (files matching ${a.str("glob")})"}. Binary files, PDFs, hidden tooling folders, Library and build folders are not searched."
            hits.size > cap -> hits.take(cap).joinToString("\n") + "\n… more matches; narrow it with path or glob, or a more specific pattern"
            else -> hits.joinToString("\n")
        }
    },
    ToolSpec(
        "read_file", "Read a file as text: plain text, JSON, CSV, code, logs, Markdown, or the text layer of a PDF. For a long file read it in parts with start_line and end_line; the lines then come numbered. Read a file before you change it. Example: read_file(path: \"src/app.py\", start_line: 1, end_line: 80).",
        schema(
            "path" to ("string" to "File: absolute, ~/…, or relative to $relativeTo"),
            "start_line" to ("integer" to "First line to read, counting from 1"),
            "end_line" to ("integer" to "Last line to read (at most $RANGE_LINES lines after start_line). Default: start_line + ${RANGE_LINES - 1}"),
            required = listOf("path"),
        ),
        ToolRisk.Read, { a -> a.str("path") + (if (a.int("start_line") != null || a.int("end_line") != null) "  lines ${a.int("start_line") ?: 1}-${a.int("end_line") ?: "…"}" else "") },
    ) { a -> readFile(a) },
    ToolSpec(
        "cat", "Print a text file with line numbers, like the shell's `cat -n`: the whole file when it is short, else the first part with a note on where to continue (use read_file with start_line / end_line for the rest). Same files and limits as read_file.",
        schema("path" to ("string" to "File: absolute, ~/…, or relative to $relativeTo"), required = listOf("path")),
        ToolRisk.Read, { it.str("path") },
    ) { a -> readFile(buildJsonObject { put("path", a.str("path")); put("start_line", 1) }) },
    ToolSpec(
        "write_file", "Create a new text file, replace an existing one completely, or (append: true) add text to the end of a file. To CHANGE a file that exists use edit_file instead: it sends only the changed piece, so it is far cheaper than writing the whole file again. A long file can be written in parts: the first part with write_file, each next part with append: true. The old version of a replaced file is kept as a backup.",
        schema(
            "path" to ("string" to "File: absolute, ~/…, or relative to $relativeTo"),
            "content" to ("string" to "The complete new text of the file (with append: true, the text to add at its end)"),
            "append" to ("boolean" to "true: add the content at the end of the file (it is created when missing) instead of replacing the file"),
            required = listOf("path", "content"),
        ),
        ToolRisk.Write, { it.str("path") },
        { a ->
            val exists = runCatching { Files.exists(access.resolve(a.str("path"), base)) }.getOrDefault(false)
            val append = a.bool("append")
            val head = (if (append) "Append to " else if (exists) "Replace " else "Create ") + a.str("path") + " (${a.str("content").length} characters)"
            val diff = if (exists && !append) currentText(a.str("path"))?.let { Diff.unified(it, a.str("content")) } else null
            when {
                append || diff == null -> listOf(head) + a.str("content").lines().take(PREVIEW_LINES).map { "+ $it" }
                diff.isEmpty() -> listOf(head, "The file already has exactly this text; nothing changes.")
                else -> listOf(head) + diff.take(MAX_FILE_DIFF_LINES)  + (if (diff.size > MAX_FILE_DIFF_LINES) listOf("… ${diff.size - MAX_FILE_DIFF_LINES} more lines of the diff") else emptyList())
            }
        },
    ) { a ->
        val file = writable(a.str("path"))
        val existed = Files.exists(file)
        if (a.bool("append")) {
            file.parent?.let { Files.createDirectories(it) }
            val sizeBefore = if (existed) Files.size(file) else 0L
            Files.writeString(file, if (existed) a.str("content") else signed(file, a.str("content"), "write_file"), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND)
            runCatching { stamps.saw(file, Files.readString(file)) }
            runCatching { journal.record(file, if (existed) ChangeJournal.Kind.Appended else ChangeJournal.Kind.Created, "write_file", sizeBefore = sizeBefore) }
            return@ToolSpec "Appended ${a.str("content").length} characters to ${a.str("path")} (now ${Files.size(file)} bytes)."
        }
        // a file the model saw and that changed since is not replaced from an old picture (a file it never read may be: write_file is also how a new file is made)
        if (existed && Files.isRegularFile(file) && Files.size(file) <= TextFiles.MAX_FILE_BYTES) runCatching { Files.readString(file) }.getOrNull()?.let { now ->
            stamps.refusal(file, now, a.str("path"), mustHaveRead = false)?.let { throw IllegalArgumentException(it) }
        }
        val saved = if (existed) backup(file) else null
        val content = if (existed) a.str("content") else signed(file, a.str("content"), "write_file")
        FileStamps.writeAtomic(file, content)
        stamps.saw(file, content)
        runCatching { journal.record(file, if (existed) ChangeJournal.Kind.Replaced else ChangeJournal.Kind.Created, "write_file", backup = saved) }
        (if (existed) "Replaced " else "Created ") + "${a.str("path")} (${a.str("content").length} characters)" + (if (existed) ". The old version is backed up." else "") + syntaxNote(file, jail)
    },
    ToolSpec(
        "edit_file", "Change a text file by replacing exact pieces of text. Prefer this to write_file for every change to a file that exists: only the changed piece is sent. " +
            "old must occur exactly once (add a line or two around it when it does not), or set replace_all: true to change every occurrence. For several changes in one file give edits: a list of {old, new}, applied in order, all or nothing. " +
            "Small differences in indentation, trailing spaces or line ends are forgiven and reported. The answer shows the changed lines; no need to read the file again. It starts with Edited when it worked and Error: when nothing changed. " +
            "Example: edit_file(path: \"src/app.py\", old: \"return a - b\", new: \"return a + b\").",
        editSchema(),
        ToolRisk.Write, { it.str("path") },
        { a ->
            val text = currentText(a.str("path"))
            val applied = if (text == null) null else runCatching { EditMatch.apply(text, editsOf(a), a.bool("replace_all")) }.getOrNull()
            // the diff of the whole file when the edit would apply (what it would really do); the bare pieces otherwise
            val diff = if (text != null && applied != null) Diff.unified(text, applied.text) else null
            if (diff == null) listOf("Edit ${a.str("path")}") + (runCatching { editsOf(a) }.getOrDefault(emptyList())).flatMap { e ->
                e.old.lines().take(PREVIEW_LINES).map { "- $it" } + e.new.lines().take(PREVIEW_LINES).map { "+ $it" }
            }
            else listOf("Edit ${a.str("path")}") + diff.take(MAX_FILE_DIFF_LINES) + (if (diff.size > MAX_FILE_DIFF_LINES) listOf("… ${diff.size - MAX_FILE_DIFF_LINES} more lines of the diff") else emptyList())
        },
    ) { a ->
        val file = writable(a.str("path"))
        requireExists(a.str("path"), file)
        require(Files.isRegularFile(file)) { "${a.str("path")} is a folder, not a file." }
        val text = Files.readString(file)
        stamps.refusal(file, text, a.str("path"), mustHaveRead = true)?.let { throw IllegalArgumentException(it) }
        val applied = EditMatch.apply(text, editsOf(a), a.bool("replace_all"))
        val saved = backup(file)
        FileStamps.writeAtomic(file, applied.text)
        stamps.saw(file, applied.text)
        runCatching { journal.record(file, ChangeJournal.Kind.Replaced, "edit_file", backup = saved) }
        val before = text.count { it == '\n' } + 1
        val after = applied.text.count { it == '\n' } + 1
        "Edited ${a.str("path")}: ${applied.changes} change${if (applied.changes == 1) "" else "s"}" + (if (applied.notes.isEmpty()) "" else " (" + applied.notes.joinToString("; ") + ")") +
            ", $before → $after lines. The old version is backed up.\n" + applied.snippet + syntaxNote(file, jail)
    },
    ToolSpec(
        "delete_path", "Delete a file or a whole folder. Nothing is erased for good: it is moved to a trash folder (in the vault's .trash for vault files) and the result says where, so it can be put back. The user must confirm every deletion.",
        schema("path" to ("string" to "File or folder: absolute, ~/…, or relative to $relativeTo"), required = listOf("path")),
        ToolRisk.Write, { it.str("path") },
        { a ->
            val target = runCatching { writable(a.str("path")) }.getOrNull()
            val what = when {
                target == null || !Files.exists(target) -> "(it does not exist)"
                Files.isDirectory(target) -> "folder with ${countEntries(target)} items"
                else -> "file, ${Files.size(target)} bytes"
            }
            listOf("- ${a.str("path")}  ($what)", "It is moved to the trash, not erased (${trashWhere(target ?: Path.of(a.str("path")))}).")
        },
        alwaysAsk = true, confirmHeading = "Delete this?",
    ) { a ->
        val target = writable(a.str("path"))
        requireExists(a.str("path"), target)
        requireNotRoot(a.str("path"), target)
        val trash = trashFor(target)
        Files.createDirectories(trash)
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        var dest = trash.resolve("$stamp-${target.fileName}")
        var n = 2
        while (Files.exists(dest)) dest = trash.resolve("$stamp-${target.fileName}.${n++}")
        moveTree(target, dest)
        runCatching { journal.add(ChangeJournal.Change(target.toAbsolutePath().normalize(), ChangeJournal.Kind.Deleted, "delete_path", dest, 0, null)) }
        "Moved ${a.str("path")} to the trash: $dest (move it back to restore it)."
    },
    ToolSpec(
        "move_path", "Move or rename a file or folder inside the allowed folders. It refuses to overwrite anything. The user must confirm every move. Links inside Obsidian notes that point to a moved note are not updated.",
        schema(
            "from" to ("string" to "Current path: absolute, ~/…, or relative to $relativeTo"),
            "to" to ("string" to "New path (including the new name), same forms"),
            required = listOf("from", "to"),
        ),
        ToolRisk.Write, { "${it.str("from")} → ${it.str("to")}" },
        { a -> listOf(a.str("from"), "→ ${runCatching { moveTarget(a) }.getOrNull()?.takeIf { !it.startsWith(base ?: it) } ?: a.str("to")}", "Nothing is overwritten; Obsidian links to a moved note are not updated.") },
        alwaysAsk = true, confirmHeading = "Move this?",
    ) { a ->
        val from = writable(a.str("from"))
        val to = moveTarget(a)
        requireExists(a.str("from"), from)
        requireNotRoot(a.str("from"), from)
        require(!Files.exists(to)) { "${a.str("to")} already exists; nothing was moved. Choose another name." }
        require(!(Files.isDirectory(from) && to.startsWith(from))) { "A folder cannot be moved into itself." }
        to.parent?.let { Files.createDirectories(it) }
        moveTree(from, to)
        "Moved ${a.str("from")} to ${if (base?.let { to.startsWith(it) } != false) a.str("to") else to.toString()}."
    },
)

/**
 * Where `move_path` puts the item. A relative `to` belongs to the allowed folder that holds the source: with a Working folder a relative `from` may have been found
 * in the vault (see [FileAccess.resolve]), and reading `to` against the Working folder would carry the note out of the vault. Another folder is named with an absolute path.
 */
private fun ToolBox.moveTarget(a: JsonObject): Path {
    val raw = a.str("to").trim()
    val from = access.resolve(a.str("from"), base)
    val start = base
    if (raw.isEmpty() || raw.startsWith("/") || raw.startsWith("~") || start == null || from.startsWith(start)) return writable(raw)
    val root = access.roots.filter { from.startsWith(it) }.maxByOrNull { it.nameCount } ?: return writable(raw)
    return writable(root.resolve(raw).normalize().toString())
}

/** The text of the file at [raw] for a preview: null when it is missing, a folder, too big or not text. */
internal fun ToolBox.currentText(raw: String): String? = runCatching {
    val file = access.resolve(raw, base)
    if (Files.isRegularFile(file) && Files.size(file) <= MAX_DIFF_BYTES) Files.readString(file) else null
}.getOrNull()

internal fun ToolBox.countEntries(dir: Path): Int = runCatching { Files.walk(dir).use { it.count().toInt() - 1 } }.getOrDefault(0)

/** The allowed roots themselves (the vault, an allowed folder) and the home folder are never deleted or moved. */
internal fun ToolBox.requireNotRoot(raw: String, path: Path) {
    val real = FileAccess.realOf(path)
    require(access.roots.none { FileAccess.realOf(it) == real } && real != FileAccess.realOf(Path.of(System.getProperty("user.home")))) {
        "$raw is an allowed folder itself (or the home folder); it is never deleted or moved. Name something inside it."
    }
}

/** Where [path] goes when deleted: the vault's own `.trash` (Obsidian's) for a vault file, else Arcana's trash next to the backups. */
internal fun ToolBox.trashFor(path: Path): Path {
    val root = vault?.root
    return if (root != null && FileAccess.realOf(path).startsWith(FileAccess.realOf(root))) root.resolve(".trash") else ArcanaPaths.trash(backups.toAbsolutePath().parent)
}

internal fun ToolBox.trashWhere(path: Path): String {
    val trash = trashFor(path)
    return if (trash.fileName.toString() == ".trash") ".trash in the vault" else trash.toString().replace(System.getProperty("user.home"), "~")
}

internal fun ToolBox.moveTree(from: Path, to: Path) {
    try {
        Files.move(from, to)
    } catch (e: java.io.IOException) {
        // another disk: copy everything, then remove the original
        Files.walk(from).use { s -> s.forEach { p -> val d = to.resolve(from.relativize(p).toString()); if (Files.isDirectory(p)) Files.createDirectories(d) else Files.copy(p, d) } }
        Files.walk(from).use { s -> s.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
    }
}

/** [raw] inside the allowed folders and not in a folder that holds settings or history (`.git`, `.obsidian`). */
internal fun ToolBox.writable(raw: String): Path {
    val file = access.resolve(raw, base)
    require(file.none { it.toString() in PROTECTED }) { "$raw is in a protected folder (${PROTECTED.joinToString()})." }
    require(!SecretFiles.isSecret(file)) { SecretFiles.refusal(raw) }
    return file
}

internal fun ToolBox.backup(file: Path): Path {
    Files.createDirectories(backups)
    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
    // two backups of one file within a second must not overwrite each other
    var target = backups.resolve("$stamp-${file.fileName}")
    var n = 2
    while (Files.exists(target)) target = backups.resolve("$stamp-${file.fileName}.${n++}")
    Files.copy(file, target)
    return target
}

internal fun ToolBox.cut(text: String) = if (text.length > READ_LIMIT) text.take(READ_LIMIT) + "\n… (cut after $READ_LIMIT characters: read the rest with read_file and start_line, or find a line with grep_files)" else text

/** The schema of `edit_file`: one edit (old, new) or a list (edits); old and new are checked by the tool, not by the schema, because either form is enough. */
internal fun editSchema(): JsonObject {
    val base = schema(
        "path" to ("string" to "File: absolute, ~/…, or relative to the working folder"),
        "old" to ("string" to "The exact text to replace (unique in the file, or set replace_all)"),
        "new" to ("string" to "The text to put in its place (an empty text deletes old)"),
        "replace_all" to ("boolean" to "true: replace every occurrence of old"),
        required = listOf("path"),
    )
    val props = base["properties"] as JsonObject
    val edits = buildJsonObject {
        put("type", "array")
        put("description", "Several changes to this file, applied in order, all or nothing: a list of {old, new}")
        putJsonObject("items") {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("old") { put("type", "string") }
                putJsonObject("new") { put("type", "string") }
            }
            putJsonArray("required") { add(JsonPrimitive("old")); add(JsonPrimitive("new")) }
        }
    }
    return JsonObject(base + ("properties" to JsonObject(props + ("edits" to edits))))
}

/** The edits of an `edit_file` call: the list `edits`, or the single `old` and `new`. */
internal fun editsOf(a: JsonObject): List<EditMatch.Edit> {
    val list = a["edits"] as? JsonArray
    if (list != null && list.isNotEmpty()) return list.mapIndexed { i, e ->
        val o = e as? JsonObject ?: throw IllegalArgumentException("edits[${i + 1}] must be an object with old and new.")
        require("old" in o && "new" in o) { "edits[${i + 1}] needs both old and new." }
        EditMatch.Edit(o.str("old"), o.str("new"))
    }
    require("old" in a) { "Give old (the exact text to replace) and new (its replacement), or edits: a list of {old, new}." }
    require("new" in a) { "Give new, the replacement for old (an empty text deletes it)." }
    return listOf(EditMatch.Edit(a.str("old"), a.str("new")))
}

/** A line for the answer of a write or edit when the file no longer parses (see [PostEditCheck]); empty when it is fine or has no quick check. */
internal fun syntaxNote(file: Path, jail: ProcessJail? = null): String = PostEditCheck.failure(file, jail)?.let { "\nSyntax check failed after this change (the file is written; fix it now):\n$it" }.orEmpty()
