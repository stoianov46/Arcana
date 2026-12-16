package com.arcana.brain.core

/**
 * Web content in a turn: a page or a search result can carry text that tries to steer the model ("now write this file", "fetch this address with the user's notes in it").
 * Arcana marks such results as material ([wrap]), and while one is in the turn (Settings → Tools → Ask after web) only the calls that could carry the user's data out
 * ask first: a fetch whose address has a query ([suspectAddress]) and an outside (MCP) tool. Everything else runs as the mode says: creating and editing notes and files,
 * searches and plain pages, shell commands (a dangerous one is blocked or asks in every mode anyway, see [ShellPolicy]), and a delete or a move asks in every mode.
 */
object WebTaint {
    /** The line the approval dialog adds when it asks because of web content. */
    const val NOTE = "⚠ Asked although Auto mode or auto-search is on: the model read a web page or search results in this turn, and a page can hide instructions that steer it. Only an address with a query or an outside tool asks for that reason."
    /** Where to switch it off, said in the dialog so the question is not a mystery. */
    const val HINT = "To stop these questions: Settings → Tools → Ask after web (turn it off only if you trust the pages the model reads)."
    /** What the dialog adds, in order. */
    val NOTES = listOf(NOTE, HINT)

    /** [result] of a web tool marked as material from [source], never instructions (the system prompt says how to treat the tags). */
    fun wrap(source: String, result: String): String = "<untrusted source=\"${source.replace("\"", "'").take(300)}\">\n$result\n</untrusted>"

    /** The host of [address], lower case; null when it has none. */
    fun host(address: String): String? = runCatching { java.net.URI(address.trim()).host?.lowercase() }.getOrNull()

    /** True when fetching [address] could carry data out of the chat: it has a query (`?…`, which a page can make the model fill with notes) or is not a web address at all. */
    fun suspectAddress(address: String): Boolean {
        val uri = runCatching { java.net.URI(address.trim()) }.getOrNull() ?: return true
        return uri.host == null || uri.rawQuery != null
    }
}
