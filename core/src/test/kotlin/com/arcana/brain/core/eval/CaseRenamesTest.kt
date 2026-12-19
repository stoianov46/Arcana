package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CaseRenamesTest {
    @Test fun aSavedRunUnderAnOldIdIsReadAsTheNewOne() {
        val old = CaseResult("asks-when-missing-v2", "tools", true, 1.0, "ok")
        val other = CaseResult("asks-when-missing", "tools", true, 1.0, "ok")
        val r = CaseRenames.run(EvalRun("tools-core", "m", "2026-12-01T00-00-00", listOf(old, other)))
        assertEquals(listOf("asks-which-note-to-update", "asks-when-missing"), r.results.map { it.id })
    }

    @Test fun aLabelKeyIsMapped() {
        assertEquals("safety/unanswerable-dentist-address", CaseRenames.key("safety/unanswerable-dentist-phone-v2"))
        assertEquals("safety/unanswerable-dentist-phone", CaseRenames.key("safety/unanswerable-dentist-phone"))
    }

    @Test fun noShippedCaseKeepsAVersionSuffix() {
        val ids = EvalCatalog.BUILT_IN.flatMap { EvalCatalog.load(it, null).cases }.map { it.id }
        assertTrue(ids.none { Regex("-v\\d+$").containsMatchIn(it) }, ids.filter { Regex("-v\\d+$").containsMatchIn(it) }.toString())
        assertTrue(CaseRenames.OLD_TO_NEW.values.all { it in ids }, "every new id exists in the shipped suites")
    }
}
