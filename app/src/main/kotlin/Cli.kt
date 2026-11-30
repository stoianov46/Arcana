package com.arcana.brain.app

import com.arcana.brain.core.Bootstrap
import com.arcana.brain.core.ConfigStore
import com.arcana.brain.core.Layout
import com.arcana.brain.core.Vault
import com.arcana.brain.core.OllamaClient
import com.arcana.brain.core.eval.EvalLevel
import com.arcana.brain.core.eval.EvalRun
import com.arcana.brain.core.eval.EvalRunner
import com.arcana.brain.core.eval.EvalStore
import com.arcana.brain.core.eval.EvalSuite
import com.arcana.brain.core.eval.OllamaEvalModel
import java.nio.file.Files

/**
 * The command line of `arcana`, for what needs no screen: `arcana --init <vault>` sets a vault up (the same as the first-run wizard) and
 * remembers it, so a script or a new machine can be ready before the first start. [run] returns the exit code, or null when the arguments
 * ask for nothing special and the app should start.
 */
object Cli {
    const val HELP = """arcana: a terminal research system for your second brain (local Ollama models researching over your Obsidian vault)

Usage:
  arcana                         start the app (the first start walks you through the setup)
  arcana --init <vault>          choose <vault> as the vault and create what is missing in it:
                                 the memory file (ARCANA.md), the Skills folder with its guide and the
                                 starter skills, and the output folder. Existing files are never touched.
      --skip memory,skills,output   leave some of that out (comma separated)
  arcana --migrate               move the chosen vault's Skills/ and root ARCANA.md into its hidden .arcana/ folder
                                 (.arcana/skills, .arcana/ARCANA.md), so the vault shows only content. Nothing is
                                 overwritten; a link to a moved note is not rewritten.
  arcana --eval <suite.json>     run an eval suite (proposal 0010) and print a table; the run is kept in the vault's
                                 .arcana/evals/runs. Cases of the tools level need a model: --model <name> (the settings'
                                 model when left out).
      --level retrieval|tools|answer   run one level only
      --judge <name>             the model that judges the answer level (the --model one when left out; the result says so)
      --compare                  also show what got better or worse than the last run of this suite and model
  arcana --mcp                   start the MCP servers listed in config.json (mcpServers) and print their tools or why they fail
  arcana --help                  this text
"""

    /** What `--skip` may name, and the setup items each one covers. */
    private val groups = mapOf(
        "memory" to setOf(Bootstrap.MEMORY),
        "skills" to setOf(Bootstrap.SKILLS_FOLDER, Bootstrap.SKILLS_GUIDE, Bootstrap.STARTER_SKILLS),
        "output" to setOf(Bootstrap.OUTPUT),
    )

    /** `--migrate`: [Layout.migrate] on the vault in the settings. */
    private fun migrate(store: ConfigStore, out: (String) -> Unit): Int {
        val config = store.load()
        val dir = AppContext.expandHome(config.vaultPath.trim().ifEmpty { out("No vault is chosen yet: start Arcana once, or run arcana --init <vault>."); return 1 })
        if (!Files.isDirectory(dir)) { out("$dir is not a folder."); return 1 }
        val result = runCatching { Layout.migrate(dir.toAbsolutePath().normalize(), config) }.getOrElse { out("Could not move: ${it.message}"); return 1 }
        store.save(result.config)
        result.lines.forEach { out(it) }
        return 0
    }

    /** `--mcp`: starts each enabled server of the settings, lists its tools, stops them: a way to test a server before the chat uses it. */
    private fun mcp(store: ConfigStore, out: (String) -> Unit): Int {
        val servers = store.load().mcpServers
        if (servers.isEmpty()) { out("No MCP servers are set up. Add them to config.json under \"mcpServers\": [{\"name\": \"files\", \"command\": \"npx\", \"args\": [\"-y\", \"@modelcontextprotocol/server-filesystem\", \"/some/folder\"]}]."); return 1 }
        val registry = com.arcana.brain.core.mcp.McpRegistry()
        try {
            registry.tools(servers, web = store.load().toolWeb)
            var failed = false
            registry.status(servers).forEach { s ->
                out(if (!s.enabled) "${s.name}: switched off" else if (s.error != null) "${s.name}: FAILED: ${s.error}".also { failed = true } else "${s.name}: ${s.info.ifEmpty { "ok" }}, ${s.tools.size} tools")
                s.tools.forEach { out("  ${it}") }
            }
            return if (failed) 1 else 0
        } finally { registry.stopAll() }
    }

    /** `--eval <suite.json>`: [EvalRunner] on the suite, the table printed, the run saved next to the vault's other Arcana files; `--compare` shows the change since the last run. */
    private fun eval(args: Array<String>, store: ConfigStore, out: (String) -> Unit): Int {
        fun option(name: String) = args.indexOf(name).let { i -> if (i < 0) null else args.getOrNull(i + 1)?.takeIf { !it.startsWith("--") } }
        val path = option("--eval") ?: run { out("--eval needs a suite file: arcana --eval evals/tools-basic.json"); return 2 }
        val file = AppContext.expandHome(path)
        val suite = runCatching { EvalSuite.parse(Files.readString(file)) }.getOrElse { out("Cannot read the suite $file: ${it.message}"); return 1 }
        val level = option("--level")?.also { if (it !in listOf(EvalLevel.RETRIEVAL, EvalLevel.TOOLS, EvalLevel.ANSWER)) { out("--level knows retrieval, tools and answer, not \"$it\"."); return 2 } }
        val config = store.load().let { c -> option("--model")?.let { c.copy(model = it) } ?: c }
        val wantsModel = suite.cases.any { it.level != EvalLevel.RETRIEVAL && (level == null || level == it.level) }
        val model = if (wantsModel) OllamaEvalModel(OllamaClient { config }) else null
        out("Running ${suite.name}${if (wantsModel) " with ${config.model}" else ""}…")
        val judge = option("--judge")?.let { OllamaEvalModel(OllamaClient { config.copy(model = it) }) } ?: model
        val results = runCatching { EvalRunner.run(suite, model, level, judge) { out("  ${if (it.passed) "pass" else "FAIL"}  ${it.id}") } }.getOrElse { out("The run failed: ${it.message}"); return 1 }
        val run = EvalRun(suite.name, if (wantsModel) config.model else "none", EvalStore.now(), results)
        val vault = config.vaultPath.trim().takeIf { it.isNotEmpty() }?.let { AppContext.expandHome(it) }?.takeIf { Files.isDirectory(it) }
        val runs = vault?.let { EvalStore(it.resolve(".arcana/evals/runs")) }
        val last = runs?.runs(suite.name, run.model)?.lastOrNull()
        EvalStore.table(run).forEach(out)
        if ("--compare" in args) { if (last == null) out("No earlier run of this suite to compare with.") else { out("Compared with ${last.at}:"); EvalStore.compare(last, run).forEach(out) } }
        out(if (runs == null) "No vault is chosen, so the run is not saved." else "Saved: " + runs.save(run))
        return if (results.all { it.passed }) 0 else 1
    }

    fun run(args: Array<String>, store: ConfigStore = ConfigStore(), out: (String) -> Unit = ::println): Int? {
        if (args.isEmpty()) return null
        if ("--help" in args || "-h" in args) { out(HELP.trimEnd()); return 0 }
        if ("--migrate" in args) return migrate(store, out)
        if ("--eval" in args) return eval(args, store, out)
        if ("--mcp" in args) return mcp(store, out)
        val at = args.indexOf("--init")
        if (at < 0) { out("Unknown option ${args.first()}.\n\n" + HELP.trimEnd()); return 2 }
        val path = args.getOrNull(at + 1)?.takeIf { !it.startsWith("--") } ?: run { out("--init needs the vault folder: arcana --init ~/Obsidian/Vault"); return 2 }
        val skipped = args.indexOf("--skip").let { i -> if (i < 0) emptyList() else args.getOrNull(i + 1).orEmpty().split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() } }
        skipped.firstOrNull { it !in groups }?.let { out("--skip knows memory, skills and output, not \"$it\"."); return 2 }
        val dir = AppContext.expandHome(path)
        if (!Files.isDirectory(dir)) { out("$dir is not a folder."); return 1 }
        val config = store.load().copy(vaultPath = dir.toAbsolutePath().normalize().toString(), setupDone = true)
        val vault = runCatching { Vault(dir, config.memoryPath) }.getOrElse { out(it.message ?: "Cannot open $dir."); return 1 }
        val wanted = groups.filterKeys { it !in skipped }.values.flatten().toSet()
        val made = runCatching { Bootstrap.create(vault, config, wanted) }.getOrElse { out("Could not set the vault up: ${it.message}"); return 1 }
        store.save(config)
        out("Vault: ${config.vaultPath}")
        out(if (made.isEmpty()) "Nothing to create: everything was already there." else "Created:\n" + made.joinToString("\n") { "  $it" })
        out("Start Arcana with: arcana")
        return 0
    }
}
