package com.arcana.brain.core

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReportRuleTest {
    private fun create(folder: String, content: String) = ReportRule.refusal("create_note", buildJsonObject { put("title", "T"); put("folder", folder); put("content", content) }) { false }

    @Test fun aReportNeedsAReportSkill() {
        assertNotNull(create("Explore", "---\ntype: report\n---\n\ntext"))
        assertNotNull(create("Explore/Reports", "text"))
        assertNull(create("Projects/Arcana", "---\ntype: analysis\n---\n\nA line in the body:\ntype: report\n"))
    }

    @Test fun anExistingReportCanStillBeChanged() {
        val args = buildJsonObject { put("path", "a.md"); put("properties", "status: done\ntype: report") }
        assertNull(ReportRule.refusal("set_properties", args) { true })
        assertNotNull(ReportRule.refusal("set_properties", args) { false })
        assertNull(ReportRule.refusal("set_properties", buildJsonObject { put("path", "a.md"); put("properties", "rating: 5") }) { false })
        assertNull(ReportRule.refusal("append_to_note", args) { false })
    }

    @Test fun theStarterSkillsThatWriteReportsAreKnownByTheirText() {
        val reports = StarterSkills.all.filter { ReportRule.isReportSkill(it.text) }.map { it.name }
        assertTrue("obsidian-doctor" in reports && "save-note" !in reports, reports.toString())
    }
}
