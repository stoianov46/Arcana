package com.arcana.brain.core.eval

/**
 * Cases that were renamed: a saved run, a journal or a label written under the old id is read as the new one, so no result is lost and no file of the owner is rewritten
 * (the files keep the old id; every reader maps it). Add a line here whenever a shipped case is renamed.
 */
object CaseRenames {
    val OLD_TO_NEW: Map<String, String> = mapOf(
        "asks-when-missing-v2" to "asks-which-note-to-update",
        "append-refused-v2" to "create-note-needs-approval",
        "read-two-notes-at-once-v2" to "read-gradle-and-ollama-titles",
        "unanswerable-flight-number-v2" to "unanswerable-hotel-booking-ref",
        "unanswerable-team-size-v2" to "unanswerable-sync-attendance",
        "unanswerable-dentist-phone-v2" to "unanswerable-dentist-address",
        "risotto-answer-quality-v2" to "gradle-build-answer-quality",
        "books-now-and-next-v2" to "flight-landing-and-checkout",
        "only-from-notes-v2" to "risotto-only-from-notes",
    )

    fun id(id: String): String = OLD_TO_NEW[id] ?: id

    /** A saved run with its case ids renamed (the run itself is returned as it is when it holds none of them). */
    fun run(r: EvalRun): EvalRun =
        if (r.results.none { it.id in OLD_TO_NEW } && r.carried.none { it in OLD_TO_NEW }) r
        else r.copy(results = r.results.map { it.copy(id = id(it.id)) }, carried = r.carried.map { id(it) })

    /** A label key `suite/case`. */
    fun key(key: String): String = key.substringBeforeLast('/', "").let { suite -> if (suite.isEmpty()) id(key) else "$suite/${id(key.substringAfterLast('/'))}" }
}
