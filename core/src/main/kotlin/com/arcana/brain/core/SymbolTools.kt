package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.JsonObject
import com.arcana.brain.core.ToolBox.Companion.schema
import com.arcana.brain.core.ToolBox.Companion.str
import com.arcana.brain.core.ToolBox.Companion.int

/**
 * `find_symbol` (proposal 0016, phase 4): where a class, function, interface, type or variable is DEFINED, by name, in Kotlin/Java, TypeScript/JavaScript and Python files. Patterns, not a parser: they
 * find the usual declarations in one round instead of grep + read, and an odd declaration is still found by `grep_files`. [definitions] is the pure part.
 */
object SymbolIndex {
    class Hit(val file: Path, val line: Int, val kind: String, val text: String)

    private val KOTLIN_JAVA = setOf("kt", "kts", "java")
    private val TS_JS = setOf("ts", "tsx", "js", "jsx", "mjs", "cjs")
    private val PYTHON = setOf("py")
    val EXTENSIONS = KOTLIN_JAVA + TS_JS + PYTHON

    private fun patterns(ext: String, name: String): List<Pair<String, Regex>> {
        val n = Regex.escape(name)
        return when (ext) {
            in KOTLIN_JAVA -> listOf(
                "type" to Regex("""\b(?:class|interface|object|enum\s+class|annotation\s+class|typealias|record|enum)\s+(?:<[^>]*>\s*)?$n\b"""),
                "function" to Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.<>?]+\.)?$n\s*\("""),
                "property" to Regex("""\b(?:val|var|const\s+val)\s+(?:[\w.<>?]+\.)?$n\b"""),
                "method" to Regex("""^(?!\s*(?:return|new|else|throw|yield|case|await|if|while|for)\b)\s*(?:(?:public|private|protected|static|final|abstract|synchronized|default|native)\s+)*[\w<>\[\],.? ]+\s+$n\s*\([^;]*\)?\s*(?:throws [\w., ]+)?\s*[{;]?\s*$"""),
            )
            in TS_JS -> listOf(
                "type" to Regex("""\b(?:class|interface|type|enum|abstract\s+class)\s+$n\b"""),
                "function" to Regex("""\bfunction\*?\s+$n\s*[(<]"""),
                "variable" to Regex("""\b(?:const|let|var)\s+$n\b"""),
                "method" to Regex("""^\s*(?:(?:public|private|protected|static|async|readonly|get|set)\s+)*$n\s*(?:<[^>]*>)?\s*\([^)]*\)\s*(?::\s*[^{=]+)?\{"""),
                "property" to Regex("""^\s*$n\s*[:=]\s*(?:async\s*)?(?:function\b|\([^)]*\)\s*=>|\w+\s*=>)"""),
            )
            in PYTHON -> listOf(
                "type" to Regex("""^\s*class\s+$n\b"""),
                "function" to Regex("""^\s*(?:async\s+)?def\s+$n\s*\("""),
                "variable" to Regex("""^$n\s*(?::[^=]+)?=[^=]"""),
            )
            else -> emptyList()
        }
    }

    /** The definitions of [name] in [lines] of a file with extension [ext] (one hit per line, the first kind that matches). */
    fun definitions(file: Path, ext: String, lines: List<String>, name: String): List<Hit> {
        val ps = patterns(ext, name)
        if (ps.isEmpty()) return emptyList()
        val out = ArrayList<Hit>()
        for ((i, line) in lines.withIndex()) {
            if (name !in line) continue
            val kind = ps.firstOrNull { it.second.containsMatchIn(line) }?.first ?: continue
            out += Hit(file, i + 1, kind, line.trim().take(200))
        }
        return out
    }
}

internal fun ToolBox.findSymbolTool() = ToolSpec(
    "find_symbol", "Find where a class, interface, function, method, type or variable is DEFINED, by its name, in Kotlin/Java, TypeScript/JavaScript and Python files: path, line, kind and the declaration. " +
        "One call instead of grep_files + read_file. Example: find_symbol(name: \"UserService\"). Use grep_files for the places where it is USED. Files ignored by .gitignore are not searched.",
    schema(
        "name" to ("string" to "The exact name (Class.method is read as method)"),
        "path" to ("string" to "Directory to search in: absolute, ~/…, or relative to $relativeTo. Leave empty for the working folder and every folder you may use"),
        "limit" to ("integer" to "At most this many definitions (default 20)"),
        required = listOf("name"),
    ),
    ToolRisk.Read, { listOf(it.str("name"), it.str("path")).filter { s -> s.isNotBlank() }.joinToString("  ") },
) { a ->
    val name = a.str("name").trim().substringAfterLast('.').trim()
    require(name.isNotEmpty() && name.all { it.isLetterOrDigit() || it == '_' || it == '$' }) { "Give a plain name (letters, digits, _), for example UserService or parse_args." }
    val limit = (a.int("limit") ?: 20).coerceIn(1, 100)
    val roots = searchRoots(a.str("path").ifBlank { project?.toString().orEmpty() })
    val hits = ArrayList<SymbolIndex.Hit>()
    for (root in roots) scan(root) { file, isDir ->
        val ext = file.fileName.toString().substringAfterLast('.', "").lowercase()
        if (!isDir && ext in SymbolIndex.EXTENSIONS && Files.isRegularFile(file) && runCatching { Files.size(file) }.getOrDefault(Long.MAX_VALUE) <= TextFiles.MAX_FILE_BYTES) {
            runCatching { Files.readAllLines(file) }.getOrNull()?.let { hits += SymbolIndex.definitions(file, ext, it, name) }
        }
        hits.size <= limit
    }
    when {
        hits.isEmpty() -> "No definition of \"$name\" found in ${roots.joinToString(", ")} (Kotlin, Java, TypeScript, JavaScript and Python files). It may be generated, defined in another language, or spelled differently: try grep_files with the name."
        else -> hits.take(limit).joinToString("\n") { "${it.file}:${it.line}: ${it.kind}: ${it.text}" } + if (hits.size > limit) "\n… more definitions; give a path to narrow it" else ""
    }
}
