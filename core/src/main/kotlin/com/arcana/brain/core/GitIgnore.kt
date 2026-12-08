package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path

/**
 * A small reader of `.gitignore` for the search tools (proposal 0016, phase 4): the folders a project ignores (`dist/`, `.next/`, `coverage/`, `*.log`) are not walked, so a search of a code project does not
 * fill up with generated files. Handles comments, `!` negation (the last matching line wins), a trailing `/` (folders only), a leading `/` or a `/` inside the pattern (anchored to the folder of the file), `*`, `?`
 * and `**`. Not handled (rare in practice): character classes, escapes of `#` and `!`, nested `.gitignore` files below the search start, `.git/info/exclude`.
 */
class GitIgnore private constructor(private val base: Path, private val rules: List<Rule>) {
    private class Rule(val negate: Boolean, val dirOnly: Boolean, val anchored: Boolean, val regex: Regex)

    /** True when [path] (inside the folder this file belongs to) is ignored. */
    fun ignores(path: Path, isDir: Boolean): Boolean {
        val rel = runCatching { base.relativize(path).toString().replace('\\', '/') }.getOrNull() ?: return false
        if (rel.isEmpty() || rel.startsWith("..")) return false
        var ignored = false
        for (r in rules) {
            if (r.dirOnly && !isDir) continue
            val hit = if (r.anchored) r.regex.matches(rel) else r.regex.matches(rel.substringAfterLast('/')) || r.regex.matches(rel)
            if (hit) ignored = !r.negate
        }
        return ignored
    }

    val isEmpty: Boolean get() = rules.isEmpty()

    companion object {
        val NONE = GitIgnore(Path.of("/"), emptyList())

        fun parse(base: Path, text: String): GitIgnore {
            val rules = text.lineSequence().map { it.trimEnd() }.filter { it.isNotBlank() && !it.startsWith("#") }.map { line ->
                var p = line
                val negate = p.startsWith("!")
                if (negate) p = p.substring(1)
                val dirOnly = p.endsWith("/")
                p = p.trimEnd('/')
                val anchored = p.startsWith("/") || p.contains('/')
                p = p.trimStart('/')
                Rule(negate, dirOnly, anchored, Regex(toRegex(p)))
            }.toList()
            return GitIgnore(base, rules)
        }

        private fun toRegex(glob: String): String {
            val sb = StringBuilder()
            var i = 0
            while (i < glob.length) {
                val c = glob[i]
                when {
                    c == '*' && glob.startsWith("**/", i) -> { sb.append("(?:.*/)?"); i += 2 }
                    c == '*' && glob.startsWith("**", i) -> { sb.append(".*"); i += 1 }
                    c == '*' -> sb.append("[^/]*")
                    c == '?' -> sb.append("[^/]")
                    c in ".+()[]{}^$|\\" -> sb.append('\\').append(c)
                    else -> sb.append(c)
                }
                i++
            }
            return sb.toString()
        }

        /** The `.gitignore` that applies to a search that starts in [start]: the one in [start] or in a folder above it, up to the repository's top (a folder with `.git`), at most 6 levels. */
        fun forFolder(start: Path): GitIgnore {
            var dir: Path? = start.toAbsolutePath().normalize()
            var levels = 0
            while (dir != null && levels < 6) {
                val file = dir.resolve(".gitignore")
                if (Files.isRegularFile(file)) return runCatching { parse(dir, Files.readString(file)) }.getOrDefault(NONE)
                if (Files.exists(dir.resolve(".git"))) return NONE
                dir = dir.parent
                levels++
            }
            return NONE
        }
    }
}
