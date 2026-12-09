package com.arcana.brain.core

/**
 * The text side of `edit_file` (proposal 0016, phase 1), pure so it can be tested without files: where does the model's `old` text stand in the file?
 *
 * The match goes in steps and the first that finds exactly one place wins: exact; line ends told apart (CRLF file, LF text or the other way round); trailing spaces ignored; indentation ignored
 * (the replacement is shifted to the file's indentation). What was needed is reported (`matched after ignoring indentation`), so nothing is quietly guessed. When nothing matches, the error shows the
 * nearest text of the file with its line numbers, which is what lets a small model retry in one round. Several edits are applied one after another to the text in memory and are all or nothing.
 */
object EditMatch {
    class Edit(val old: String, val new: String)

    /** [text] after the edits, what was needed to match ([notes], empty = every edit matched exactly) and a numbered view of each changed place ([snippet]). */
    class Applied(val text: String, val notes: List<String>, val snippet: String, val changes: Int)

    /** The most lines of one changed place that [snippet] shows (plus a line above and below). */
    const val SNIPPET_LINES = 10

    private class Hit(val start: Int, val end: Int, val replacement: String, val how: String)

    /**
     * Applies [edits] to [text], one after another. Throws IllegalArgumentException (the message is for the model) when an edit is empty, matches nothing, or matches several places and [replaceAll] is off.
     * With [replaceAll] every exact occurrence of an edit's `old` is replaced.
     */
    fun apply(text: String, edits: List<Edit>, replaceAll: Boolean = false): Applied {
        require(edits.isNotEmpty()) { "Give the text to replace (old) and its replacement (new), or a list of edits." }
        var current = text
        val notes = ArrayList<String>()
        // the places changed so far, as ranges of the current text, kept in step with later edits
        val spots = ArrayList<IntArray>()
        var changes = 0
        edits.forEachIndexed { i, edit ->
            val who = if (edits.size > 1) "Edit ${i + 1} of ${edits.size}: " else ""
            require(edit.old.isNotEmpty()) { "${who}The text to replace is empty." }
            if (replaceAll) {
                val exact = occurrences(current, edit.old, overlapping = false)
                if (exact.isNotEmpty()) {
                    val sb = StringBuilder(current.length)
                    var from = 0
                    var shift = 0
                    for (at in exact) {
                        sb.append(current, from, at).append(edit.new)
                        from = at + edit.old.length
                        spots += intArrayOf(at + shift, at + shift + edit.new.length)
                        shift += edit.new.length - edit.old.length
                    }
                    sb.append(current, from, current.length)
                    current = sb.toString()
                    changes += exact.size
                    if (exact.size > 1) notes += "${who}replaced ${exact.size} places"
                    return@forEachIndexed
                }
            }
            val hit = locate(current, edit.old, edit.new, who)
            current = current.substring(0, hit.start) + hit.replacement + current.substring(hit.end)
            val delta = hit.replacement.length - (hit.end - hit.start)
            for (s in spots) if (s[0] >= hit.end) { s[0] += delta; s[1] += delta }
            spots += intArrayOf(hit.start, hit.start + hit.replacement.length)
            changes++
            if (hit.how.isNotEmpty()) notes += "${who}matched after ${hit.how}"
        }
        return Applied(current, notes, snippet(current, spots), changes)
    }

    private fun occurrences(text: String, needle: String, overlapping: Boolean): List<Int> {
        val out = ArrayList<Int>()
        var at = text.indexOf(needle)
        while (at >= 0) {
            out += at
            at = text.indexOf(needle, at + if (overlapping) 1 else needle.length)
        }
        return out
    }

    private fun lineOf(text: String, offset: Int): Int = 1 + text.substring(0, offset.coerceIn(0, text.length)).count { it == '\n' }

    private fun locate(text: String, old: String, new: String, who: String): Hit {
        // 1. exact
        val exact = occurrences(text, old, overlapping = true)
        if (exact.size == 1) return Hit(exact[0], exact[0] + old.length, new, "")
        if (exact.size > 1) throw IllegalArgumentException(
            "${who}The text to replace occurs ${exact.size} times (lines ${exact.take(5).joinToString(", ") { lineOf(text, it).toString() }}${if (exact.size > 5) ", …" else ""}). " +
                "Add a line or two around it so it is unique, or set replace_all: true to change every one.",
        )
        // 2. line ends: a CRLF file with an LF text, or the other way round
        val crlf = "\r\n" in text
        if (crlf && "\r\n" !in old) {
            val o = old.replace("\n", "\r\n")
            val at = occurrences(text, o, overlapping = true)
            if (at.size == 1) return Hit(at[0], at[0] + o.length, new.replace("\r\n", "\n").replace("\n", "\r\n"), "ignoring line endings")
        } else if (!crlf && "\r\n" in old) {
            val o = old.replace("\r\n", "\n")
            val at = occurrences(text, o, overlapping = true)
            if (at.size == 1) return Hit(at[0], at[0] + o.length, new.replace("\r\n", "\n"), "ignoring line endings")
        }
        // 3 and 4. whole lines compared without trailing spaces, then without indentation
        for ((how, norm) in listOf<Pair<String, (String) -> String>>("ignoring trailing spaces" to { it.trimEnd() }, "ignoring indentation" to { it.trim() })) {
            val found = byLines(text, old, new, norm)
            if (found.size == 1) return Hit(found[0].start, found[0].end, found[0].replacement, how)
            if (found.size > 1) throw IllegalArgumentException(
                "${who}The text to replace matches $how in ${found.size} places (lines ${found.take(5).joinToString(", ") { lineOf(text, it.start).toString() }}). Add a line or two around it so it is unique.",
            )
        }
        throw IllegalArgumentException("${who}The text to replace was not found." + nearest(text, old))
    }

    /** The places where the lines of [old] stand one after another in [text] when each line is compared as [norm] says; the replacement is [new] shifted to the file's indentation. */
    private fun byLines(text: String, old: String, new: String, norm: (String) -> String): List<Hit> {
        val oldLines = old.removeSuffix("\n").split("\n").map { it.removeSuffix("\r") }
        if (oldLines.all { it.isBlank() }) return emptyList()
        val lines = text.split("\n")
        val starts = IntArray(lines.size)
        var pos = 0
        for (i in lines.indices) { starts[i] = pos; pos += lines[i].length + 1 }
        val want = oldLines.map(norm)
        val hits = ArrayList<Hit>()
        for (i in 0..lines.size - oldLines.size) {
            if ((oldLines.indices).all { norm(lines[i + it].removeSuffix("\r")) == want[it] }) {
                val last = i + oldLines.size - 1
                val end = starts[last] + lines[last].removeSuffix("\r").length
                val matchedIndent = indentOf(lines[i + oldLines.indexOfFirst { it.isNotBlank() }])
                val oldIndent = indentOf(oldLines.first { it.isNotBlank() })
                val eol = if (lines[i].endsWith("\r") || (lines.size > 1 && lines[0].endsWith("\r"))) "\r\n" else "\n"
                val body = new.removeSuffix("\n").split("\n").joinToString(eol) { l ->
                    val line = l.removeSuffix("\r")
                    if (line.isNotBlank() && matchedIndent != oldIndent && line.startsWith(oldIndent)) matchedIndent + line.removePrefix(oldIndent) else line
                }
                hits += Hit(starts[i], end, body, "")
            }
        }
        return hits
    }

    private fun indentOf(line: String): String = line.takeWhile { it == ' ' || it == '\t' }

    /** A hint for a failed match: the lines of [text] that look most like [old] (by the words they share), numbered, or "" when nothing is close. */
    internal fun nearest(text: String, old: String): String {
        val oldLines = old.removeSuffix("\n").split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        if (oldLines.isEmpty()) return ""
        val lines = text.split("\n")
        if (lines.size.toLong() * oldLines.size > 3_000_000L) return ""
        val words = { s: String -> Regex("""[A-Za-z0-9_]+""").findAll(s).map { it.value }.toSet() }
        val textWords = lines.map { words(it) }
        val oldWords = oldLines.map(words)
        fun sim(a: Set<String>, b: Set<String>): Double = if (a.isEmpty() || b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / a.union(b).size
        var best = -1.0
        var bestAt = -1
        val span = oldLines.size
        for (i in 0..(lines.size - span).coerceAtLeast(0)) {
            var score = 0.0
            for (k in 0 until span) score += sim(oldWords[k], textWords.getOrElse(i + k) { emptySet() })
            score /= span
            if (score > best) { best = score; bestAt = i }
        }
        if (best < 0.4 || bestAt < 0) return ""
        val to = (bestAt + span).coerceAtMost(lines.size)
        val shown = (bestAt until to).take(8)
        val width = to.toString().length
        return " The nearest text in the file (lines ${bestAt + 1}-$to):\n" + shown.joinToString("\n") { "${(it + 1).toString().padStart(width)} | ${lines[it].removeSuffix("\r")}" } +
            "\nCopy the text exactly as it stands (read_file shows it), then edit again."
    }

    /** A numbered view of every changed place of [text] (a line above and below, at most [SNIPPET_LINES] lines of each). */
    internal fun snippet(text: String, spots: List<IntArray>): String {
        if (spots.isEmpty()) return ""
        val lines = text.split("\n")
        val ranges = spots.sortedBy { it[0] }.take(3).map { s ->
            val first = lineOf(text, s[0])
            val last = lineOf(text, (s[1] - 1).coerceAtLeast(s[0]))
            (first - 1).coerceAtLeast(1)..minOf(last + 1, first + SNIPPET_LINES, lines.size)
        }
        val width = lines.size.toString().length
        return ranges.joinToString("\n…\n") { r -> r.joinToString("\n") { n -> "${n.toString().padStart(width)} | ${lines[n - 1].removeSuffix("\r")}" } }
    }
}
