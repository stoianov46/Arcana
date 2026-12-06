package com.arcana.brain.core

import java.nio.file.Path

/**
 * A fence round a run folder (proposal 0014, phase 5): while it is set, the file tools and `run_command` work inside that one folder, and a command that names a place
 * above it (its parents, `..`, the home folder) or another attempt's folder under the project folder is refused, so a benchmark run cannot look at the other runs.
 * Best effort, like [ShellPolicy]: it refuses the clear cases (a path in the command line, `cd ..`, `find ~`) and cannot see what a script does inside.
 */
object RunFence {
    /** The words of [command] as a shell would split them: quotes dropped, `;`, `&`, `|`, `<`, `>`, `(` and `)` separate. */
    internal fun words(command: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var quote = 0.toChar()
        fun flush() { if (cur.isNotEmpty()) { out += cur.toString(); cur.clear() } }
        for (c in command) {
            when {
                quote != 0.toChar() -> if (c == quote) quote = 0.toChar() else cur.append(c)
                c == '\'' || c == '"' -> quote = c
                c.isWhitespace() || c in ";&|<>()" -> flush()
                else -> cur.append(c)
            }
        }
        flush()
        return out
    }

    private val HEREDOC = Regex("""(<<-?\s*(['"]?)(\w+)\2[^\n]*)\n.*?\n[ \t]*\3[ \t]*(?=\n|$)""", RegexOption.DOT_MATCHES_ALL)

    /** True when [word] names a place (`/…`, `~`, `..`, `$HOME`), not an option or a plain name. */
    private fun placeLike(word: String) = word.startsWith("/") || word.startsWith("~") || word == ".." || word.startsWith("../") || "/../" in word || word.endsWith("/..") || word.startsWith("\$HOME") || word.startsWith("\${HOME}")

    /** The place [word] names, resolved from [folder] (the folder the command runs in); null when it is not a place or cannot be told (`$VAR`). */
    internal fun place(word: String, folder: Path): Path? {
        val w = word.substringAfter('=', word).takeIf { word.startsWith("-") } ?: word
        if (!placeLike(w)) return null
        val home = Path.of(System.getProperty("user.home"))
        val text = when {
            w.startsWith("\${HOME}") -> "~" + w.removePrefix("\${HOME}")
            w.startsWith("\$HOME") -> "~" + w.removePrefix("\$HOME")
            else -> w
        }
        if ('$' in text || '`' in text) return null
        val p = when {
            text == "~" || text.startsWith("~/") -> home.resolve(text.removePrefix("~").trimStart('/'))
            text.startsWith("/") -> Path.of(text)
            else -> folder.resolve(text)
        }
        return p.toAbsolutePath().normalize()
    }

    /**
     * Why [command] may not run in a run fenced to [folder], or null. [root] is the project folder that holds the attempts (a place inside it, but not inside [folder], is another attempt's).
     * A place that is a parent of [folder] is refused too: listing or searching it shows the others.
     */
    fun command(command: String, folder: Path, root: Path?): String? {
        val f = folder.toAbsolutePath().normalize()
        val r = root?.toAbsolutePath()?.normalize()
        // the text of a heredoc is a file's content (source code with `../lib` imports), not a place the command goes to
        for (w in words(HEREDOC.replace(command) { m -> m.groupValues[1] })) {
            val p = place(w, f) ?: continue
            if (p.startsWith(f)) continue
            if (f.startsWith(p)) return "“$w” is above the run folder $f. Work only inside it (relative paths such as src/main.ts start there); do not list, search or open its parents."
            if (r != null && p.startsWith(r)) return "“$w” is another attempt's folder. Work only inside $f."
        }
        return null
    }

    /** Why a file tool may not use [resolved] (the place a path argument points to) in a run fenced to [folder], or null. */
    fun path(raw: String, resolved: Path, folder: Path): String? {
        val f = FileAccess.realOf(folder.toAbsolutePath().normalize())
        return if (FileAccess.realOf(resolved).startsWith(f)) null else "$raw is outside the run folder $f. Work only inside it."
    }
}
