package com.arcana.brain.core.eval

import com.arcana.brain.core.CODING_TOOL_STEPS
import com.arcana.brain.core.DEFAULT_TOOL_STEPS
import com.arcana.brain.core.Explorer
import com.arcana.brain.core.PromptCatalog
import com.arcana.brain.core.ShellPolicy
import com.arcana.brain.core.ToolBox
import com.arcana.brain.core.Vault
import java.nio.file.Files
import java.security.MessageDigest

/**
 * What Arcana put between the model and the task when a run was made: the **harness**. The system prompt already has its own print in a run's setup; this is the rest, in four parts so
 * a change can be named: [tools] (the names, descriptions and argument schemas of every tool the model is offered), [prompts] (every text of the prompt catalog: nudges, notes, rules),
 * [limits] (the step budgets and output limits) and [build] (the code that ran: the commit, and a mark when the tree was changed). A run that kept this can later be told apart from one
 * made under a different harness, which is what makes a before and after comparison honest (see [EvalDrift]).
 */
data class HarnessPrint(val tools: String, val prompts: String, val limits: String, val build: String) {
    /** The text saved in [EvalRun.harness]: `tools 1a2b3c · prompts 4d5e6f · limits 7a8b9c · build d4e5f6a`. */
    fun encode(): String = "tools $tools · prompts $prompts · limits $limits · build $build"

    /** The names of the parts that differ between this print and [other], in the order they are written; the build counts only when nothing else changed (it changes with every commit). */
    fun changed(other: HarnessPrint): List<String> {
        val strong = listOfNotNull("tools".takeIf { tools != other.tools }, "prompts".takeIf { prompts != other.prompts }, "limits".takeIf { limits != other.limits })
        return strong.ifEmpty { listOfNotNull("build".takeIf { build != other.build }) }
    }

    companion object {
        /** What [EvalRun.harness] says of a run continued after Arcana changed: its cases were asked under two harnesses, so it is left out of every before and after comparison. */
        const val MIXED = "mixed"

        /** The print saved in a run, or null for a run saved before Arcana kept one (or a text that is not one). */
        fun parse(text: String): HarnessPrint? {
            val p = EvalSetup.parts(text)
            val tools = p["tools"]?.trim() ?: return null
            return HarnessPrint(tools, p["prompts"]?.trim() ?: return null, p["limits"]?.trim() ?: return null, p["build"]?.trim() ?: return null)
        }

        private fun sha(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(3).joinToString("") { "%02x".format(it) }

        /** The print of what is running now. A made-up vault in a temporary folder gives the tools the way an eval run has them (a notes box, and the box of a coding case). */
        fun current(): HarnessPrint {
            val dir = Files.createTempDirectory("arcana-harness")
            try {
                val vault = Vault(dir.resolve("vault").also { Files.createDirectories(it) })
                val backups = dir.resolve("backups")
                val boxes = listOf(ToolBox(vault, emptyList(), backups, evalRun = true), ToolBox(vault, emptyList(), backups, shell = true, project = dir, evalRun = true))
                val tools = boxes.joinToString("\n") { b -> b.specs.sortedBy { it.name }.joinToString("\n") { "${it.name}|${it.description}|${it.parameters}" } }
                val prompts = PromptCatalog.entries.joinToString("\n") { "${it.id}|${PromptCatalog.overrides[it.id] ?: it.default}" }
                val limits = "steps $DEFAULT_TOOL_STEPS/$CODING_TOOL_STEPS output ${ShellPolicy.OUTPUT_LIMIT} explorer ${Explorer.MAX_STEPS}"
                return HarnessPrint(sha(tools), sha(prompts), sha(limits), build())
            } finally { runCatching { dir.toFile().deleteRecursively() } }
        }

        /** The code that ran: the commit and, when the tree had changes, a short print of them (written by the build into `arcana-build.properties`); `dev` when the build did not say. */
        fun build(): String = runCatching {
            HarnessPrint::class.java.getResourceAsStream("/arcana-build.properties")?.use { s -> java.util.Properties().apply { load(s) }.getProperty("build")?.trim()?.ifEmpty { null } }
        }.getOrNull() ?: "dev"
    }
}
