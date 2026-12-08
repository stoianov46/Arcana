package com.arcana.brain.core

/**
 * What a model reads of a long command output (proposal 0016, phase 2). Cutting by position (the start and the end) throws away the middle, and the middle of a failed build or test run is where the
 * errors are. So a long output keeps its start, the lines that look like errors or failures (each with its line number in the full output), and its end; and a failed run of a known test runner gets a
 * one-line **digest** on top (`digest: 3 tests failed: …`) so the model need not dig for the failures. Pure functions, tested on text taken from real runs.
 */
object OutputDigest {
    private val ERROR_LINE = Regex(
        """(?i)\b(error|exception|failed|failure|fatal|traceback|panic|assertion|cannot find|not found|undefined|unresolved|segmentation fault)\b|^\s*at \S+\(.+:\d+\)|^\s*File ".+", line \d+|^\s*--- FAIL|^\s*FAIL\b|^\s*✗|^\s*×|^E\s{2,}""",
    )

    /** [text] cut to about [limit] characters: [head] of the start, the error lines of the middle, the rest of the budget from the end. A text that fits is returned as it is. */
    fun cut(text: String, limit: Int): String {
        if (text.length <= limit) return text.trimEnd()
        val head = limit / 5
        val tail = limit * 2 / 5
        val middleBudget = limit - head - tail
        val lines = text.split("\n")
        // line boundaries of the head and the tail
        var headEnd = 0; var used = 0
        while (headEnd < lines.size && used + lines[headEnd].length + 1 <= head) { used += lines[headEnd].length + 1; headEnd++ }
        var tailStart = lines.size; used = 0
        while (tailStart > headEnd && used + lines[tailStart - 1].length + 1 <= tail) { used += lines[tailStart - 1].length + 1; tailStart-- }
        val picked = ArrayList<String>()
        var spent = 0
        var firstSkipped = -1
        for (i in headEnd until tailStart) {
            val l = lines[i]
            if (ERROR_LINE.containsMatchIn(l) && spent + l.length + 8 <= middleBudget) {
                picked += "${i + 1}: ${l.take(300)}"
                spent += l.length.coerceAtMost(300) + 8
            } else if (firstSkipped < 0) firstSkipped = i
        }
        val leftOut = text.length - lines.subList(0, headEnd).sumOf { it.length + 1 } - lines.subList(tailStart, lines.size).sumOf { it.length + 1 } - picked.sumOf { it.length + 1 }
        val middle = if (picked.isEmpty()) "… ${text.length - limit} characters left out …"
        else "… ${leftOut.coerceAtLeast(0)} characters left out; the lines below are the ones that look like errors, with their line numbers …\n" + picked.joinToString("\n") + "\n… (end of the error lines)"
        return (lines.subList(0, headEnd).joinToString("\n") + "\n" + middle + "\n" + lines.subList(tailStart, lines.size).joinToString("\n")).trim()
    }

    /** One line about a failed run of a known runner, or null (nothing recognised, or the run passed). [output] is the full text. */
    fun digest(output: String): String? {
        val failed = LinkedHashSet<String>()
        var summary: String? = null
        for (raw in output.lineSequence()) {
            val l = raw.trim()
            // pytest: FAILED path::test - reason, and "2 failed, 5 passed in 1.2s"
            Regex("""^FAILED (\S+)""").find(l)?.let { failed += it.groupValues[1] }
            Regex("""^=+ (.*\d+ (failed|error).* in [\d.]+s.*?)=*$""").find(l)?.let { summary = it.groupValues[1].trim() }
            // go: --- FAIL: TestX
            Regex("""^--- FAIL: (\S+)""").find(l)?.let { failed += it.groupValues[1] }
            // jest / vitest: ✕ name, ● suite › test, "Tests:  2 failed, 5 passed"
            Regex("""^● (.+ › .+)$""").find(l)?.let { failed += it.groupValues[1] }
            Regex("""^Tests:\s+(\d+ failed.*)$""").find(l)?.let { summary = it.groupValues[1] }
            Regex("""^FAIL\s+(\S+\.(?:test|spec)\.\S+)""").find(l)?.let { failed += it.groupValues[1] }
            // cargo: test x ... FAILED, "test result: FAILED. 1 passed; 2 failed"
            Regex("""^test (\S+) \.\.\. FAILED""").find(l)?.let { failed += it.groupValues[1] }
            Regex("""^test result: FAILED\. (.*)$""").find(l)?.let { summary = it.groupValues[1] }
            // Gradle: "Class > test FAILED", "N tests completed, M failed", "> Task :x FAILED"
            Regex("""^(\S.* > \S.*) FAILED$""").find(l)?.let { failed += it.groupValues[1] }
            Regex("""^(\d+ tests? completed, \d+ failed.*)$""").find(l)?.let { summary = it.groupValues[1] }
            Regex("""^> Task (\S+) FAILED$""").find(l)?.let { failed += "task ${it.groupValues[1]}" }
            // Maven: [ERROR] Tests run: 5, Failures: 2 ; [ERROR]   FooTest.bar:12
            Regex("""Tests run: \d+, Failures: [1-9]\d*.*""").find(l)?.let { summary = it.value }
            Regex("""^\[ERROR\]\s+(\w+\.\w+:\d+)""").find(l)?.let { failed += it.groupValues[1] }
        }
        if (failed.isEmpty() && summary == null) return null
        val names = failed.take(6).joinToString(", ") + if (failed.size > 6) ", … (${failed.size} in all)" else ""
        val first = output.lineSequence().map { it.trim() }.firstOrNull { Regex("""(?i)(error:|assertionerror|expected .* but|\bat .*:\d+)""").containsMatchIn(it) && it.length in 8..220 }
        return "digest: " + listOfNotNull(summary, if (failed.isNotEmpty()) "failed: $names" else null, first?.let { "first error: $it" }).joinToString("; ")
    }
}
