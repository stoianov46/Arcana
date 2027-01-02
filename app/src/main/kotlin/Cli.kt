package com.arcana.brain.app

import com.arcana.brain.core.Bootstrap
import com.arcana.brain.core.ConfigStore
import com.arcana.brain.core.Layout
import com.arcana.brain.core.Vault
import com.arcana.brain.core.OllamaClient
import com.arcana.brain.core.eval.EvalCatalog
import com.arcana.brain.core.eval.EvalJudges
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
  arcana --migrate [--plan]      move Arcana's own files out of the vault, so it holds only your notes: its evals and
                                 work log to the data folder (~/.local/share/arcana, Settings → Storage → Data folder),
                                 its memory, skills and reference notes to ~/.config/arcana; an older research backlog and the
                                 todo and question notes are imported into the work log and put in the vault's .trash.
                                 Chats, backups and logs move from ~/.config/arcana to the data folder too. Every file is
                                 copied and compared before the old one is removed; nothing is overwritten. --plan only
                                 says what would move.
  arcana --eval <suite>          run an eval suite (proposal 0010: a built-in name such as tools-core, one of yours in
                                 <data folder>/evals, or a .json file) and print a table; the run is kept in
                                 <data folder>/evals/runs. Cases of the tools level need a model: --model <name> (the settings'
                                 model when left out).
      --level retrieval|tools|answer   run one level only
      --tier headline|guard|all  which cases of the suite (the Cases to run option of the Evals run setup; headline when left out): headline = the cases that
                                 tell models apart, guard = the ones every model passes (a regression check, asked once each), all = both
      --judge <name>             the model that judges the answer level (else Settings → Evals, else the --model one; the result says so)
      --thinking <value>         the reasoning for this run: default, off, on, low, medium or high (else default; the run keeps it)
      --sampling <choice>        model (the model's own), think, plain or greedy (else the model's last choice in the run setup; never the chat's)
      --context <tokens>         the context window, such as 131072 or 128k (else the model's last choice, 128k by default; never the chat's)
      --repeat <n>               at least n attempts of every tools and answer case (Settings → Evals → Attempts per case)
      --parallel <n>             ask n cases at the same time (Ollama must allow it: OLLAMA_NUM_PARALLEL); faster, but times per case are not comparable
  arcana --eval-topup <suite> --repeat <n>   add attempts to the latest saved run of the suite (by --model, at --thinking): every tools and answer case
                                 with fewer than n attempts is asked again and the new attempts are added to its pass rate (3/5 becomes 5/8).
                                 Only when the model, reasoning and cases are the same as the run's; the run is saved back in place.
                                 --case <id,id> tops up only these cases of the run (otherwise every case with fewer than n attempts)
  arcana --eval-settle <suite>   like --eval-topup, for the cases whose result luck left open: only a case that passed some attempts and failed
                                 others is asked again, up to --repeat n attempts (5 when left out); passing or failing every attempt is settled already
  arcana --eval-check [--model m] [--suite a,b]  did my change break anything? the headline cases twice with the reference model (kept replies are replayed), the cases that moved settled with more attempts, one verdict
  arcana --eval-replay-clear  deletes every kept model reply (the cache a rerun answers from); safe: attempts and runs stay
  arcana --eval-regrade          grade saved runs again with the current checks (no model is asked for tools cases; answer cases ask the judge: --judge <name>)
  arcana --eval-prune            deletes the kept attempts (<data folder>/evals/attempts) that no saved run and no unfinished run refers to; never by age
  arcana --eval-health [--runs <folder>]  what the saved runs say about the cases themselves: which always pass (guard), never pass (suspect the case), flip
                                 (need attempts) or tell models apart, which have the same pattern, and which few cases carry the ranking
      --eval-fresh               with --eval: do not reuse kept replies, ask the model again (new samples)
      --eval-keep-failures       copies the cases that failed in the latest runs into your regressions suite (<data folder>/evals/regressions.json)
      --embed <model>            the embedding model for meaning / both cases (the Settings one when left out)
      --case <id,id>             run only these cases
      --compare                  also show what got better or worse than the last run of this suite and model
  arcana --eval-generate [name]  write retrieval questions made from your vault's notes to <data folder>/evals/<name>.json
                                 (--limit 100, --mode keywords|meaning|both)
  arcana --mcp-serve             run Arcana as an MCP server on stdin/stdout: other programs can search and read your notes
                                 (read only; add it to their MCP settings as the command "arcana" with the argument --mcp-serve)
  arcana --mcp                   start the MCP servers of the settings (Settings → Tools → MCP servers) and print their tools or why they fail
  arcana --help                  this text
"""

    /** What `--skip` may name, and the setup items each one covers. */
    private val groups = mapOf(
        "memory" to setOf(Bootstrap.MEMORY),
        "skills" to setOf(Bootstrap.SKILLS_FOLDER, Bootstrap.SKILLS_GUIDE, Bootstrap.STARTER_SKILLS),
        "output" to setOf(Bootstrap.OUTPUT),
    )

    /** `--migrate`: [Layout.migrate] on the vault in the settings. */
    /**
     * `--migrate [--plan]`: an older vault's `Skills/` and root `ARCANA.md` into its `.arcana/` ([Layout.migrate]), then Arcana's own files out of the vault and out of
     * the settings folder ([com.arcana.brain.core.DataMove], proposal 0022). `--plan` says what would move and moves nothing. Never while Arcana runs a chat or an eval.
     */
    private fun migrate(store: ConfigStore, out: (String) -> Unit, plan: Boolean = false): Int {
        val config = store.load()
        val dir = config.vaultPath.trim().takeIf { it.isNotEmpty() }?.let { AppContext.expandHome(it).toAbsolutePath().normalize() }?.takeIf { Files.isDirectory(it) }
        if (dir == null) out("No vault is chosen (or it is not a folder): only the data beside the settings is moved.")
        if (dir != null && !plan) {
            val result = runCatching { Layout.migrate(dir, config) }.getOrElse { out("Could not move: ${it.message}"); return 1 }
            store.save(result.config)
            result.lines.filter { it != "Nothing to move." }.forEach { out(it) }
        }
        out(if (plan) "What arcana --migrate would move (nothing is moved now):" else "Moving Arcana's own files out of the vault (proposal 0022):")
        // the folders of this settings file only: a test's (or ARCANA_CONFIG's) settings never move the user's own files
        val configDir = com.arcana.brain.core.ArcanaPaths.configDir(store.path)
        val dataDir = com.arcana.brain.core.ArcanaPaths.intendedDataDirFor(store.path)
        out("  settings, memory, skills, reference: ${Layout.tilde(configDir)}")
        out("  data (evals, work log, chats, backups, logs, caches): ${Layout.tilde(dataDir)}")
        val report = runCatching { com.arcana.brain.core.DataMove.run(dir, dryRun = plan, configDir = configDir, oldData = configDir, dataDir = dataDir) }.getOrElse { out("Could not move: ${it.message}"); return 1 }
        out(report.text)
        return if (report.problems.isEmpty() && dir != null) 0 else 1
    }

    /** `--mcp-serve`: Arcana as an MCP server on stdin/stdout, read-only over the vault ([com.arcana.brain.core.mcp.McpServer]); [out] is only used for a failure, which goes to stderr. */
    private fun mcpServe(store: ConfigStore, out: (String) -> Unit): Int {
        val config = store.load()
        val root = config.vaultPath.trim().takeIf { it.isNotEmpty() }?.let { AppContext.expandHome(it) }?.takeIf { Files.isDirectory(it) } ?: run { System.err.println("No vault is chosen yet: run arcana --init <vault> first."); return 1 }
        val vault = Vault(root, config.memoryPath)
        val box = com.arcana.brain.core.ToolBox(vault, emptyList(), Files.createTempDirectory("arcana-mcp"), readOnly = true, searchMode = com.arcana.brain.core.RetrievalMode.of(config.searchBy), searchTuning = com.arcana.brain.core.SearchTuning.of(config))
        com.arcana.brain.core.mcp.McpServer(box).serve(System.`in`.bufferedReader(), System.out.let { java.io.PrintStream(it, true, "UTF-8") })
        return 0
    }

    /** `--mcp`: starts each enabled server of the settings, lists its tools, stops them: a way to test a server before the chat uses it. */
    private fun mcp(store: ConfigStore, out: (String) -> Unit): Int {
        val servers = store.load().mcpServers
        if (servers.isEmpty()) { out("No MCP servers are set up. Add them in Settings → Tools → MCP servers, or in mcp.json beside config.json: {\"mcpServers\": {\"files\": {\"command\": \"npx\", \"args\": [\"-y\", \"@modelcontextprotocol/server-filesystem\", \"/some/folder\"]}}}."); return 1 }
        // stored sign-ins are used and refreshed; a new one needs the app
        val registry = com.arcana.brain.core.mcp.McpRegistry(tokenFile = com.arcana.brain.core.ArcanaPaths.mcpOAuth())
        try {
            registry.tools(servers, web = store.load().toolWeb)
            var failed = false
            registry.status(servers).forEach { s ->
                out(if (!s.enabled) "${s.name}: switched off" else if (s.error != null) "${s.name}: FAILED: ${s.error}".also { failed = true } else "${s.name}: ${s.info.ifEmpty { "ok" }}, ${s.tools.size} tools")
                servers.firstOrNull { it.name == s.name }?.note?.takeIf { it.isNotBlank() }?.let { out("  $it") }
                s.tools.forEach { out("  ${it}") }
            }
            return if (failed) 1 else 0
        } finally { registry.stopAll() }
    }

    /** `--eval-topup <suite> --repeat <n>`: more attempts for the latest saved run of the suite by the model (see [com.arcana.brain.core.eval.EvalTopUp]); the run is saved back under its own name. */
    private fun topUp(args: Array<String>, store: ConfigStore, out: (String) -> Unit, settle: Boolean = false): Int {
        fun option(name: String) = args.indexOf(name).let { i -> if (i < 0) null else args.getOrNull(i + 1)?.takeIf { !it.startsWith("--") } }
        val flag = if (settle) "--eval-settle" else "--eval-topup"
        val path = option(flag) ?: run { out("$flag needs a suite: arcana $flag tools-core --repeat 5"); return 2 }
        val target = (option("--repeat")?.toIntOrNull() ?: if (settle) 5 else null)?.takeIf { it in 2..10 } ?: run { out("--repeat needs the attempts to end with, 2 to 10: arcana $flag $path --repeat 5"); return 2 }
        val config = evalConfig(store.load(), ::option, out) ?: return 2
        val vaultRoot = config.vaultPath.trim().takeIf { it.isNotEmpty() }?.let { AppContext.expandHome(it) }?.takeIf { Files.isDirectory(it) } ?: run { out("No vault is chosen, so there are no saved runs."); return 1 }
        val suite = runCatching { EvalCatalog.load(path, vaultRoot) }.getOrElse { out(it.message ?: "Cannot read the suite $path"); return 1 }
        val runs = EvalCatalog.store(vaultRoot) ?: run { out("No vault is chosen, so there are no saved runs."); return 1 }
        val setup = com.arcana.brain.core.eval.EvalSetup.describe(config)
        val saved = runs.runs(suite.name, config.model)
        val run = saved.lastOrNull { r -> com.arcana.brain.core.eval.EvalTopUp.sameConditions(r, config.model, setup, com.arcana.brain.core.eval.EvalSuite.fingerprint(suite.cases.filter { c -> r.results.any { it.id == c.id } }), com.arcana.brain.core.eval.HarnessPrint.current().encode()) }
            ?: run { out(if (saved.isEmpty()) "No saved run of ${suite.name} by ${config.model}. Run it first: arcana --eval ${suite.name}" else "No saved run of ${suite.name} by ${config.model} was made under the same conditions as now (reasoning, sampling, context, prompt, cases): adding attempts across conditions would mix them. Give --thinking as the run had, or run the suite again."); return 1 }
        // --case a,b: only these cases of the run (ids as the table shows them), so a top-up of two cases does not ask every case that has fewer attempts
        val only = option("--case")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
        val cases = suite.cases.filter { c -> run.results.any { it.id == c.id } && (only == null || c.id in only) }
        if (only != null && cases.isEmpty()) { out("None of ${only.joinToString()} is in the run ${run.at} of ${suite.name}."); return 1 }
        val need = if (settle) com.arcana.brain.core.eval.EvalTopUp.settle(run.results, cases, target) else com.arcana.brain.core.eval.EvalTopUp.missing(run.results, cases, target)
        if (need.isEmpty()) { out(if (settle) "No case of that run is left open by luck (none passed only some attempts, or each has $target attempts already)." else "Every case of that run already has $target attempts or more."); return 0 }
        out("Topping up ${need.size} case${if (need.size == 1) "" else "s"} of the run ${run.at} to $target attempts with ${config.model}…")
        val model = OllamaEvalModel(OllamaClient { config })
        val judgePick = option("--judge")?.let { EvalJudges.Pick(it, it == config.model) } ?: EvalJudges.pick(config.evalJudge, config.evalJudgeBackup, config.model)
        val judge = if (judgePick.self) model else OllamaEvalModel(OllamaClient { EvalJudges.config(config, judgePick.model) })
        com.arcana.brain.core.eval.EvalPrepare.warm(OllamaClient { config }, config.model, emptySet()) { out("  $it") }.also { model.contextLimit = it.context }
        // the attempts kept for this run's variant; refused when the weights are not the ones the run was made with
        val digest = runCatching { kotlinx.coroutines.runBlocking { OllamaClient { config }.installed() }.firstOrNull { it.name == config.model }?.digest }.getOrNull().orEmpty().removePrefix("sha256:").take(12)
        val ranWith = Regex("weights (\\w+)").find(run.applied)?.groupValues?.get(1).orEmpty()
        if (ranWith.isNotEmpty() && digest.isNotEmpty() && ranWith != digest) { out("The weights of ${config.model} changed since that run ($ranWith, now $digest): a top-up would mix two models."); return 1 }
        val harnessText = com.arcana.brain.core.eval.HarnessPrint.current().encode()
        val variant = com.arcana.brain.core.eval.EvalVariant.key(config.model, digest, setup, run.think)
        val recorder = if (variant != null) com.arcana.brain.core.eval.AttemptStore(com.arcana.brain.core.eval.AttemptStore.folder(vaultRoot), variant, com.arcana.brain.core.eval.AttemptStore.harnessKey(harnessText), suite.name) else null
        val replay = if (variant != null) com.arcana.brain.core.eval.ReplayModel(model, com.arcana.brain.core.eval.ReplayModel.folder(vaultRoot, variant)) else null
        val results = runCatching { com.arcana.brain.core.eval.EvalTopUp.apply(run.results, cases, target, replay ?: model, judge, config.systemPrompt, onlyFlaky = settle, recorder = recorder, onStart = { case, extra, n, total -> out("  [$n/$total] ${case.id}: asking $extra more attempt${if (extra == 1) "" else "s"}…") }) { val was = run.results.firstOrNull { r -> r.id == it.id }; out("  ${if (it.passes * 2 >= it.runs) "✓" else "✗"} ${it.id}: ${it.passes}/${it.runs} passed" + (was?.let { w -> " (before: ${w.passes}/${w.runs})" } ?: "")) } }.getOrElse { out("The top-up failed: ${it.message}"); return 1 }
        val topped = run.copy(results = results)
        EvalStore.table(topped).forEach(out)
        out("Saved: " + runs.save(topped))
        return 0
    }

    /**
     * `--eval-check` (proposal 0021, phase 6): the headline cases of the built-in suites with one fixed model, twice each; what the model already answered is replayed, so only what a change touched
     * costs model time. The runs before the change are the latest saved runs of the same variant made under another harness. Then [com.arcana.brain.core.eval.EvalTopUp.settle] asks the cases that
     * passed only some attempts again up to 5, and [com.arcana.brain.core.eval.EvalCheck] prints the cases that moved and one paired verdict. Exit code 1 when something got worse.
     */
    private fun check(args: Array<String>, store: ConfigStore, out: (String) -> Unit): Int {
        fun option(name: String) = args.indexOf(name).let { i -> if (i < 0) null else args.getOrNull(i + 1)?.takeIf { !it.startsWith("--") } }
        val config = store.load()
        val model = option("--model") ?: config.evalReference.trim().ifEmpty { config.model }
        val vaultRoot = config.vaultPath.trim().takeIf { it.isNotEmpty() }?.let { AppContext.expandHome(it) }?.takeIf { Files.isDirectory(it) } ?: run { out("No vault is chosen, so there are no saved runs to check against."); return 1 }
        val runs = EvalCatalog.store(vaultRoot) ?: return 1
        val names = option("--suite")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?: EvalCatalog.BUILT_IN.filter { n -> runCatching { com.arcana.brain.core.eval.EvalTier.select(EvalCatalog.load(n, vaultRoot).cases, "headline").isNotEmpty() }.getOrDefault(false) }
        val setup = com.arcana.brain.core.eval.EvalSetup.describe(config.copy(model = model))
        val harnessNow = com.arcana.brain.core.eval.HarnessPrint.current().encode()
        val started = EvalStore.now()
        // before: the latest saved run of this variant made under another harness, for each suite
        val before = names.mapNotNull { n -> com.arcana.brain.core.eval.EvalStats.sameVariant(runs.runs(n), n, model, setup).filter { it.harness != harnessNow }.maxByOrNull { it.at } }
        if (before.isEmpty()) out("No run before a change to compare with: this run is the baseline.")
        val passThrough = listOf("--judge", "--thinking").flatMap { f -> option(f)?.let { listOf(f, it) } ?: emptyList() }
        val newest = HashMap<String, String>()
        for ((i, n) in names.withIndex()) {
            // one step per suite, for the job screen (a bar, the step now, the time left); the steps the settling prints inside are shown as detail, not as steps of the check
            out("  [${i + 1}/${names.size}] $n: the headline cases twice with $model…")
            val code = eval(arrayOf("--eval", n, "--model", model, "--tier", "headline", "--repeat", "2") + passThrough, store, out)
            if (code == 2) return 2
            newest[n] = runs.runs(n, model).lastOrNull()?.at.orEmpty()
            if (com.arcana.brain.core.eval.EvalStats.sameVariant(runs.runs(n), n, model, setup).any { it.at == newest[n] }) {
                // the cases that passed only some attempts are asked up to 5 (a replayed attempt costs nothing)
                topUp(arrayOf("--eval-settle", n, "--model", model, "--repeat", "5") + passThrough, store, { out(asDetail(it)) }, settle = true)
            }
            out(if (code == 0) "  ✓ $n: done" else "  ✗ $n: done, some cases failed (details above)")
        }
        val now = names.mapNotNull { n -> runs.runs(n, model).lastOrNull { it.at >= started } }
        val report = com.arcana.brain.core.eval.EvalCheck.compare(before, now)
        out(""); com.arcana.brain.core.eval.EvalCheck.lines(report).forEach(out)
        return if (report.moved.any { !it.better } || report.all.call == com.arcana.brain.core.eval.EvalInsight.Call.SECOND) 1 else 0
    }

    /** A line of an inner command as detail of a bigger one: its `[n/total]` step and `✓`/`✗` markers would be read as steps of the outer command by the job screen. */
    internal fun asDetail(line: String): String =
        line.replace(Regex("""^(\s*)\[(\d+)/(\d+)] """), "$1  more attempts, case $2 of $3: ").replace(Regex("""^(\s*)✓ """), "$1  ok ").replace(Regex("""^(\s*)✗ """), "$1  no ")

    /** `--eval-replay-clear`: deletes the kept replies ([com.arcana.brain.core.eval.ReplayModel]); the attempts and runs stay. */
    private fun replayClear(args: Array<String>, store: ConfigStore, out: (String) -> Unit): Int {
        val config = store.load()
        val vaultRoot = config.vaultPath.trim().takeIf { it.isNotEmpty() }?.let { AppContext.expandHome(it) }?.takeIf { Files.isDirectory(it) } ?: run { out("No vault is chosen, so there are no kept replies."); return 1 }
        val (files, bytes) = com.arcana.brain.core.eval.ReplayModel.clear(vaultRoot)
        out("Removed $files kept repl${if (files == 1) "y" else "ies"} (${"%.1f".format(java.util.Locale.ROOT, bytes / 1_048_576.0)} MB freed).")
        return 0
    }

    /** `--eval-regrade`: saved runs graded again from their kept attempts ([com.arcana.brain.core.eval.EvalRegrade]): a fixed check costs no model time. */
    private fun regrade(args: Array<String>, store: ConfigStore, out: (String) -> Unit): Int {
        fun option(name: String) = args.indexOf(name).let { i -> if (i < 0) null else args.getOrNull(i + 1)?.takeIf { !it.startsWith("--") } }
        val config = store.load()
        val vaultRoot = config.vaultPath.trim().takeIf { it.isNotEmpty() }?.let { AppContext.expandHome(it) }?.takeIf { Files.isDirectory(it) } ?: run { out("No vault is chosen, so there are no saved runs."); return 1 }
        val judgePick = option("--judge")?.let { EvalJudges.Pick(it, it == config.model) } ?: EvalJudges.pick(config.evalJudge, config.evalJudgeBackup, config.model)
        val judge = OllamaEvalModel(OllamaClient { EvalJudges.config(config, judgePick.model) })
        com.arcana.brain.core.eval.EvalRegrade.all(vaultRoot, judge).lines().forEach(out)
        return 0
    }

    /** `--eval-prune`: removes the kept attempts that no run refers to ([com.arcana.brain.core.eval.AttemptStore.prune]). */
    private fun prune(store: ConfigStore, out: (String) -> Unit): Int {
        val config = store.load()
        val vaultRoot = config.vaultPath.trim().takeIf { it.isNotEmpty() }?.let { AppContext.expandHome(it) }?.takeIf { Files.isDirectory(it) } ?: run { out("No vault is chosen, so there are no kept attempts."); return 1 }
        val (files, bytes) = com.arcana.brain.core.eval.AttemptStore.prune(vaultRoot)
        out("Removed $files attempt${if (files == 1) "" else "s"} no run refers to (${"%.1f".format(java.util.Locale.ROOT, bytes / 1_048_576.0)} MB freed).")
        return 0
    }

    /** `--eval-health`: what the saved runs say about the cases themselves ([com.arcana.brain.core.eval.EvalInsight]): nothing is run and no model is asked. */
    private fun health(args: Array<String>, store: ConfigStore, out: (String) -> Unit): Int {
        val config = store.load()
        // --runs <folder>: read the runs of that folder (a copy made by step 0.0 of proposal 0021) instead of the vault's
        val runsFolder = args.indexOf("--runs").let { i -> if (i < 0) null else args.getOrNull(i + 1)?.takeIf { !it.startsWith("--") } }?.let { AppContext.expandHome(it) }
        val vaultRoot = config.vaultPath.trim().takeIf { it.isNotEmpty() }?.let { AppContext.expandHome(it) }?.takeIf { Files.isDirectory(it) } ?: run { out("No vault is chosen, so there are no saved runs."); return 1 }
        val runs = (if (runsFolder != null) EvalStore(runsFolder) else EvalCatalog.store(vaultRoot))?.all().orEmpty()
        if (runs.isEmpty()) { out("No saved runs yet: run a suite first (arcana --eval tools-core)."); return 0 }
        val suites = EvalCatalog.names(vaultRoot).mapNotNull { n -> runCatching { n to EvalCatalog.load(n, vaultRoot).cases }.getOrNull() }.toMap()
        com.arcana.brain.core.eval.EvalInsight.healthLines(runs, suites).forEach(out)
        return 0
    }

    /** `--eval-keep-failures`: the cases that failed in the latest saved runs are copied into the vault's `regressions` suite, so a problem that was fixed stays checked. */
    private fun keepFailures(store: ConfigStore, out: (String) -> Unit): Int {
        val config = store.load()
        val root = config.vaultPath.trim().takeIf { it.isNotEmpty() }?.let { AppContext.expandHome(it) }?.takeIf { Files.isDirectory(it) } ?: run { out("No vault is chosen, so there are no saved runs to read."); return 1 }
        val (suite, added) = EvalCatalog.keepFailures(root) ?: run { out("Nothing failed in the latest saved runs (or there are none)."); return 0 }
        out("$added new case${if (added == 1) "" else "s"} added; ${suite.cases.size} in all in ${EvalCatalog.userFolder(root).resolve("${EvalCatalog.REGRESSIONS}.json")}. Run them with: arcana --eval ${EvalCatalog.REGRESSIONS} --model <name>")
        return 0
    }

    /** `--eval-generate [name] [--limit n] [--mode keywords|meaning|both]`: retrieval cases made from the notes of the vault (title, a heading and a sentence of each), saved as `<data folder>/evals/<name>.json`. */
    private fun generate(args: Array<String>, store: ConfigStore, out: (String) -> Unit): Int {
        fun option(name: String) = args.indexOf(name).let { i -> if (i < 0) null else args.getOrNull(i + 1)?.takeIf { !it.startsWith("--") } }
        val config = store.load()
        val root = config.vaultPath.trim().takeIf { it.isNotEmpty() }?.let { AppContext.expandHome(it) }?.takeIf { Files.isDirectory(it) } ?: run { out("No vault is chosen yet."); return 1 }
        val name = option("--eval-generate") ?: "generated"
        require(Regex("[A-Za-z0-9_-]{1,40}").matches(name)) { "the name is letters, digits, - and _" }
        val mode = option("--mode") ?: "keywords"
        if (mode !in listOf("keywords", "meaning", "both")) { out("--mode is keywords, meaning or both."); return 2 }
        val copy = com.arcana.brain.core.eval.EvalGenerate.copyVault(root)
        val suite = try { com.arcana.brain.core.eval.EvalGenerate.suite(copy, name, option("--limit")?.toIntOrNull() ?: 100, mode) } finally { runCatching { copy.root.toFile().deleteRecursively() } }
        if (suite.cases.isEmpty()) { out("The vault has no note long enough to ask about."); return 1 }
        val file = EvalCatalog.userFolder(root).resolve("$name.json")
        Files.createDirectories(file.parent); Files.writeString(file, EvalSuite.toJson(suite))
        out("${suite.cases.size} questions written to $file. Run them with: arcana --eval $name${if (mode != "keywords") " --embed <model>" else ""}")
        return 0
    }

    /**
     * The settings an eval from the command line runs with: `--model`, `--thinking` (else `default`), `--sampling` and `--context` (`65536` or `64k`), else the model's last choice
     * in the run setup, or the defaults; the eval system prompt. Never the Chat's sampling, context, reasoning or system prompt. Null, with the reason said, when an option is wrong.
     */
    private fun evalConfig(loaded: com.arcana.brain.core.AppConfig, option: (String) -> String?, out: (String) -> Unit): com.arcana.brain.core.AppConfig? {
        val model = option("--model") ?: loaded.model
        var c = com.arcana.brain.core.eval.EvalProfile.choice(loaded, model)
        option("--sampling")?.let { s ->
            if (s !in com.arcana.brain.core.eval.EvalSampling.CHOICES) { out("--sampling knows ${com.arcana.brain.core.eval.EvalSampling.CHOICES.joinToString()}, not \"$s\"."); return null }
            c = c.copy(sampling = s)
        }
        option("--context")?.let { t ->
            val n = (if (t.endsWith("k")) t.dropLast(1).toIntOrNull()?.times(1024) else t.toIntOrNull())?.takeIf { it > 0 } ?: run { out("--context needs a number of tokens, such as 131072 or 128k, not \"$t\"."); return null }
            c = c.copy(context = n)
        }
        return com.arcana.brain.core.eval.EvalProfile.config(loaded, model, option("--thinking"), c)
    }

    /** `--eval <suite>`: [EvalRunner] on the suite, the table printed, the run saved next to the vault's other Arcana files; `--compare` shows the change since the last run. */
    private fun eval(args: Array<String>, store: ConfigStore, out: (String) -> Unit): Int {
        fun option(name: String) = args.indexOf(name).let { i -> if (i < 0) null else args.getOrNull(i + 1)?.takeIf { !it.startsWith("--") } }
        val path = option("--eval") ?: run { out("--eval needs a suite: a built-in name (${EvalCatalog.BUILT_IN.joinToString()}), one of yours in <data folder>/evals, or a file: arcana --eval tools-core"); return 2 }
        val config0 = store.load()
        val vaultRoot = config0.vaultPath.trim().takeIf { it.isNotEmpty() }?.let { AppContext.expandHome(it) }?.takeIf { Files.isDirectory(it) }
        val suite0 = runCatching { EvalCatalog.load(path, vaultRoot) }.getOrElse { out(it.message ?: "Cannot read the suite $path"); return 1 }
        val only = option("--case")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
        // a run of a whole suite asks one tier (headline unless --tier or Settings says otherwise); cases named with --case are always run
        val tier = option("--tier")?.also { if (it !in com.arcana.brain.core.eval.EvalTier.CHOICES) { out("--tier knows ${com.arcana.brain.core.eval.EvalTier.CHOICES.joinToString()}, not \"$it\"."); return 2 } } ?: config0.evalTier
        if (tier == com.arcana.brain.core.eval.EvalTier.MISSING) out("Tier missing is worked out on the Run page (each model asks only what it has no result for); here it asks every case.")
        val suite = if (only == null) suite0.copy(cases = com.arcana.brain.core.eval.EvalTier.select(suite0.cases, tier)).also { if (it.cases.isEmpty()) { out("${suite0.name} has no $tier cases (try --tier all)."); return 0 } }
            else suite0.copy(cases = suite0.cases.filter { it.id in only }).also { if (it.cases.isEmpty()) { out("No case of ${suite0.name} is called ${only.joinToString()}."); return 1 } }
        val level = option("--level")?.also { if (it !in listOf(EvalLevel.RETRIEVAL, EvalLevel.TOOLS, EvalLevel.ANSWER)) { out("--level knows retrieval, tools and answer, not \"$it\"."); return 2 } }
        val config = evalConfig(store.load(), ::option, out) ?: return 2
        val wantsModel = suite.cases.any { it.level != EvalLevel.RETRIEVAL && (level == null || level == it.level) }
        // the reasoning is checked against the model's own list first: a level it does not take would be dropped, and the saved run would still carry its name
        var thinkSent = ""
        var cliApplied = ""
        var variantDigest = ""
        if (wantsModel) {
            val values = runCatching { kotlinx.coroutines.runBlocking { OllamaClient { config }.show(config.model) }.thinkingValues }.getOrElse { out("Cannot ask Ollama about ${config.model}: ${it.message}"); return 1 }
            val level = config.thinking.ifBlank { "default" }
            thinkSent = com.arcana.brain.core.ThinkLevels.sent(level, values) ?: run { out("${config.model} does not take reasoning \"$level\" (it takes: ${com.arcana.brain.core.thinkOptions(values).joinToString()}). Nothing was run: the level would be left out and the run would only look as if it had it."); return 2 }
            out("Reasoning $level → sent to Ollama: $thinkSent")
        }
        val model = if (wantsModel) OllamaEvalModel(OllamaClient { config }) else null
        out("Running ${suite.name}${if (wantsModel) " with ${config.model}" else ""}…")
        // the judge: --judge, else Settings → Evals (never the tested model itself when another is set), else the tested model, which the result says
        val judgePick = option("--judge")?.let { EvalJudges.Pick(it, it == config.model) } ?: EvalJudges.pick(config.evalJudge, config.evalJudgeBackup, config.model)
        val judge = if (judgePick.self) model else OllamaEvalModel(OllamaClient { EvalJudges.config(config, judgePick.model) })
        if (wantsModel && suite.cases.any { it.level == EvalLevel.ANSWER }) out("Judge: ${if (judgePick.self) "${judgePick.model} (the tested model grades itself)" else EvalJudges.describe(judgePick.model)}")
        val minRepeat = option("--repeat")?.toIntOrNull() ?: config.evalRepeats
        val parallel = option("--parallel")?.toIntOrNull()?.coerceIn(1, 8) ?: 1
        val embedName = (option("--embed") ?: config.embedModel).trim()
        val embedding = embedName.takeIf { it.isNotEmpty() }?.let { n -> com.arcana.brain.core.Embedder { texts -> OllamaClient { config }.embedBlocking(n, texts) } to n }
        val ready = if (model != null) com.arcana.brain.core.eval.EvalPrepare.warm(OllamaClient { config }, config.model, setOfNotNull(config.embedModel.trim().takeIf { it.isNotEmpty() })) { out("  $it") }.also { model.contextLimit = it.context } else null
        if (wantsModel) {
            val shown = runCatching { kotlinx.coroutines.runBlocking { OllamaClient { config }.show(config.model) } }.getOrNull()
            val digest = runCatching { kotlinx.coroutines.runBlocking { OllamaClient { config }.installed() }.firstOrNull { it.name == config.model }?.digest }.getOrNull().orEmpty().removePrefix("sha256:").take(12)
            variantDigest = digest
            val profile = shown?.let { com.arcana.brain.core.ModelProfile(config.model, digest, shown.capabilities, shown.contextLength, shown.experts, shown.thinkingValues, shown.thinkingDefault, shown.onLevel, shown.parameters) }
            val sampling = if (config.samplingMode == com.arcana.brain.core.Sampling.MODEL) (profile?.samplingText() ?: "the model's own (not read)") else com.arcana.brain.core.Sampling.options(config).entries.joinToString(" ") { "${it.key} ${it.value}" }
            cliApplied = listOfNotNull(digest.takeIf { it.isNotEmpty() }?.let { "weights $it" }, "sampling $sampling", "context " + (if (config.contextTokens > 0) "${config.contextTokens} tokens asked" else ready?.context?.takeIf { it > 0 }?.let { "$it tokens loaded by Ollama" } ?: "the model's default")).joinToString(" · ")
        }
        // commands of a case run in a jail (fake home, OS sandbox): without a sandbox they do not run unless --eval-unsandboxed says so; what the tripwire watches is the real vault
        com.arcana.brain.core.eval.EvalIsolation.allowUnsandboxed = "--eval-unsandboxed" in args || config.evalUnsandboxed
        com.arcana.brain.core.eval.EvalIsolation.watchedVault = vaultRoot
        com.arcana.brain.core.eval.EvalIsolation.protect = listOfNotNull(vaultRoot)
        // every attempt is kept (proposal 0021): to be graded again and read; nothing is kept when the model's weights are not known
        val harnessText = if (wantsModel) com.arcana.brain.core.eval.HarnessPrint.current().encode() else ""
        val variant = if (wantsModel) com.arcana.brain.core.eval.EvalVariant.key(config.model, variantDigest, com.arcana.brain.core.eval.EvalSetup.describe(config), thinkSent) else null
        val recorder = if (variant != null && vaultRoot != null) com.arcana.brain.core.eval.AttemptStore(com.arcana.brain.core.eval.AttemptStore.folder(vaultRoot), variant, com.arcana.brain.core.eval.AttemptStore.harnessKey(harnessText), suite.name) else null
        if (wantsModel && variant == null) out("The weights of ${config.model} are not known (no digest): attempts are not kept for this run.")
        // a request the model has already answered (same variant, same attempt slot) is given back from disk; --eval-fresh asks again with new samples
        val fresh = "--eval-fresh" in args
        if (fresh && model != null) model.seedBase = (System.currentTimeMillis() % 100_000).toInt() * 10
        val replay = if (model != null && variant != null && vaultRoot != null) com.arcana.brain.core.eval.ReplayModel(model, com.arcana.brain.core.eval.ReplayModel.folder(vaultRoot, variant), read = !fresh) else null
        val results = runCatching { EvalRunner.run(suite, replay ?: model, level, judge, embedding, vaultRoot, minRepeat = minRepeat, recorder = recorder, systemPrompt = config.systemPrompt, parallel = parallel, traceDir = vaultRoot?.let { EvalCatalog.userFolder(it).resolve("traces").resolve("${EvalStore.now()}-${config.model.replace(Regex("[^A-Za-z0-9._-]+"), "_")}-${suite.name}") }, onCase = { out("  ${if (it.passed) "pass" else "FAIL"}  ${it.id}") }) }.getOrElse { out("The run failed: ${it.message}"); return 1 }
        val run0 = EvalRun(suite.name, if (wantsModel) config.model else "none", EvalStore.now(), results, setup = if (wantsModel) com.arcana.brain.core.eval.EvalSetup.describe(config) + (if (parallel > 1) " · parallel $parallel" else "") else "", think = if (wantsModel) thinkSent else "", applied = if (wantsModel) cliApplied else "", suiteHash = com.arcana.brain.core.eval.EvalSuite.fingerprint(suite.cases.filter { c -> level == null || c.level == level }), cpuPercent = ready?.cpuPercent ?: -1, judge = if (wantsModel && results.any { it.level == EvalLevel.ANSWER }) (if (judgePick.self) "${judgePick.model} (the tested model itself)" else EvalJudges.describe(judgePick.model)) else "", harness = harnessText, replayed = replay?.takeIf { it.asked.get() + it.replayed.get() > 0 }?.hitRate().orEmpty())
        val run = run0.copy(isolation = com.arcana.brain.core.eval.EvalIsolation.kindOf(suite.cases.filter { level == null || it.level == level }))
        val runs = EvalCatalog.store(vaultRoot)
        val last = runs?.runs(suite.name, run.model)?.lastOrNull()
        EvalStore.table(run).forEach(out)
        if (run.replayed.isNotEmpty()) out("Replayed ${run.replayed}.")
        if ("--compare" in args) { if (last == null) out("No earlier run of this suite to compare with.") else { out("Compared with ${last.at}:"); EvalStore.compare(last, run).forEach(out) } }
        out(if (runs == null) "No vault is chosen, so the run is not saved." else "Saved: " + runs.save(run))
        return if (results.all { it.passed }) 0 else 1
    }

    fun run(args: Array<String>, store: ConfigStore = ConfigStore(), out: (String) -> Unit = ::println): Int? {
        if (args.isEmpty()) return null
        if ("--help" in args || "-h" in args) { out(HELP.trimEnd()); return 0 }
        if ("--migrate" in args) return migrate(store, out, plan = "--plan" in args)
        if ("--eval-keep-failures" in args) return keepFailures(store, out)
        if ("--eval-generate" in args) return generate(args, store, out)
        if ("--eval-topup" in args) return topUp(args, store, out)
        if ("--eval-settle" in args) return topUp(args, store, out, settle = true)
        if ("--eval-check" in args) return check(args, store, out)
        if ("--eval-replay-clear" in args) return replayClear(args, store, out)
        if ("--eval-regrade" in args) return regrade(args, store, out)
        if ("--eval-prune" in args) return prune(store, out)
        if ("--eval-health" in args) return health(args, store, out)
        if ("--eval" in args) return eval(args, store, out)
        if ("--mcp-serve" in args) return mcpServe(store, out)
        if ("--mcp" in args) return mcp(store, out)
        val at = args.indexOf("--init")
        if (at < 0) { out("Unknown option ${args.first()}.\n\n" + HELP.trimEnd()); return 2 }
        val path = args.getOrNull(at + 1)?.takeIf { !it.startsWith("--") } ?: run { out("--init needs the vault folder: arcana --init ~/Obsidian/Vault"); return 2 }
        val skipped = args.indexOf("--skip").let { i -> if (i < 0) emptyList() else args.getOrNull(i + 1).orEmpty().split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() } }
        skipped.firstOrNull { it !in groups }?.let { out("--skip knows memory, skills and output, not \"$it\"."); return 2 }
        val dir = AppContext.expandHome(path)
        if (!Files.isDirectory(dir)) { out("$dir is not a folder."); return 1 }
        val config = store.load().copy(vaultPath = dir.toAbsolutePath().normalize().toString(), setupDone = true)
        // the chosen vault is the user's from now on: its memory and skills go beside the settings (only for the user's own settings file)
        com.arcana.brain.core.ArcanaPaths.configure(store.path, config.dataFolder, config.vaultPath)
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
