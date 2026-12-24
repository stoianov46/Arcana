package com.arcana.brain.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Only a report skill makes a report: a note with `type: report`, or a new note in a `Reports/` folder. A model asked to "save this" otherwise files a chat's
 * analysis as a report that fails the report checks and sits in an index of dated snapshots. A skill counts as a report skill when its own text asks for
 * `type: report`, so no names are listed here.
 */
object ReportRule {
    private val TYPE_REPORT = Regex("(?m)^\\s*type:\\s*[\"']?report[\"']?\\s*$")

    fun isReportSkill(skillText: String): Boolean = TYPE_REPORT.containsMatchIn(skillText)

    /**
     * Why [tool] may not run with [args] in a chat that used no report skill, or null when it may. [isReport] says whether the note at a path already is a report:
     * changing the properties of an existing report stays allowed.
     */
    fun refusal(tool: String, args: JsonObject, isReport: (String) -> Boolean): String? {
        fun text(key: String) = (args[key] as? JsonPrimitive)?.content.orEmpty()
        val refused = when (tool) {
            "create_note" -> TYPE_REPORT.containsMatchIn(Vault.splitFrontmatter(text("content").trimStart()).first) ||
                text("folder").trim().trim('/').substringAfterLast('/').equals("Reports", ignoreCase = true)
            "set_properties" -> TYPE_REPORT.containsMatchIn((args["properties"] as? JsonObject)?.entries?.joinToString("\n") { (k, v) -> "$k: ${(v as? JsonPrimitive)?.content.orEmpty()}" } ?: text("properties")) &&
                !isReport(text("path"))
            else -> false
        }
        return if (!refused) null else "Error: only a report skill makes a report (`type: report`, or a note in a `Reports/` folder). Nothing was written. Save what you found as an ordinary note: " +
            "`type: exploration`, `analysis`, `comparison`, `adr`, `plan`, `guide`, `checklist`, `reference` or `article`, in the folder of its subject, outside `Reports/`. The save-note skill does this. " +
            "If the user wants a real report, tell them to run a report skill such as /create-explore-report."
    }
}
