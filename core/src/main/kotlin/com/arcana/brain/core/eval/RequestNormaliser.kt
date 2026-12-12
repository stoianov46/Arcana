package com.arcana.brain.core.eval

/**
 * Replaces the text of a request that changes between two identical runs with a fixed placeholder, so [ReplayModel] gives the same key for the same request (proposal 0021, 4.0).
 * The attempt's folders are replaced in every message (the system prompt names the vault's folder, a result names a path, the model copies a path into its calls): they are random, so replacing
 * them cannot hide a real change. Times and durations are replaced only in tool results ("tool" messages): a time in the prompt or in the model's own words is a real change.
 * [folders] are the run's temporary folders with the placeholder each becomes (the case folder, the jail's home and temp folders), longest first so a folder inside another is not cut.
 */
class RequestNormaliser(folders: List<Pair<String, String>> = emptyList()) {
    private val ordered = folders.filter { it.first.isNotBlank() }.sortedByDescending { it.first.length }

    fun text(role: String, content: String): String {
        val out = keep(content)
        return if (role == "tool") out.replace(TIME, "<time>").replace(DURATION, "<duration>") else out
    }

    /** The reverse for a kept reply: the placeholders become this run's folders again, so a call that names a path points at today's folder. Times and durations are not given back (a call does not repeat them). */
    fun restore(content: String): String = ordered.fold(content) { acc, (folder, name) -> acc.replace(name, folder) }

    /** The same for a text the model wrote (a reply or a call's arguments) before it is kept. */
    fun keep(content: String): String = ordered.fold(content) { acc, (folder, name) -> acc.replace(folder, name) }

    companion object {
        /** An ISO date and time, with or without seconds, fraction and zone: `2026-12-12T14:03:55.123+02:00`. A date alone is a fixture's fact and is left. */
        private val TIME = Regex("""\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}(:\d{2}(\.\d+)?)?(Z|[+-]\d{2}:?\d{2})?""")
        /** A run time printed by a command: `0.42s`, `120 ms`, `took 3 seconds`. */
        private val DURATION = Regex("""\b\d+(\.\d+)?\s?(ms|s|sec|secs|seconds)\b""")
    }
}
