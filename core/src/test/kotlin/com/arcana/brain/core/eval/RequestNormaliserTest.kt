package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals

class RequestNormaliserTest {
    @Test fun folderTimeAndDurationBecomePlaceholdersInToolResultsOnly() {
        val n = RequestNormaliser(listOf("/tmp/case-8f3a" to "<case>"))
        assertEquals("saved to <case>/Reports/a.md at <time> in <duration>", n.text("tool", "saved to /tmp/case-8f3a/Reports/a.md at 2026-12-12T14:03:55.123+02:00 in 0.42s"))
        // the folder is random, so it is replaced everywhere; a time outside a tool result is a real change and stays
        assertEquals("see <case> at 2026-12-12T14:03:55Z", n.text("user", "see /tmp/case-8f3a at 2026-12-12T14:03:55Z"))
        assertEquals("The vault is <case>.", n.text("system", "The vault is /tmp/case-8f3a."))
        assertEquals("due 2026-12-12", n.text("tool", "due 2026-12-12"))   // a date alone is a fixture's fact
    }

    @Test fun aKeptReplyPointsAtTodaysFolder() {
        val first = RequestNormaliser(listOf("/tmp/case-1111" to "<case>")); val second = RequestNormaliser(listOf("/tmp/case-2222" to "<case>"))
        assertEquals("write /tmp/case-2222/a.md", second.restore(first.keep("write /tmp/case-1111/a.md")))
    }
}
