# Proposals

Plans for things that **do not exist yet** (or only partly): the problem, the options, the decision, the phases. They are not documentation: `docs/` describes what Arcana does today, and a proposal moves its facts into `docs/` when a phase ships (see "When a phase ships" below).

One file per proposal, numbered in the order they were written: `NNNN-short-name.md`.

| # | Proposal | Status | Summary |
|---|---|---|---|
| [0001](0001-retrieval-and-rag.md) | Retrieval and RAG | phases 1, 3 and 4 shipped | One retrieval layer for notes, project code, documents, chats and saved web pages: keywords + meaning fused, explicit modes, measured quality |
| [0002](0002-work-items-and-provenance.md) | Work items and provenance | phases 1 and 2 shipped | Backlog questions, tasks and thoughts as items with an immutable id and an event log (state is derived); every note a run writes carries where it came from; the app links and suggests (never the model); the Markdown note becomes a generated view. |
| [0003](0003-strata-and-openai-compatible-providers.md) | Strata and OpenAI-compatible providers | shelved (the owner does not plan to use Strata, 2026-11-24) | A client interface, then an OpenAI-compatible client, so Arcana can run Qwen3.8-Flash-Next (125B MoE) through Strata on a 32 GB Mac with real tool calls and thinking; one engine at a time (helpers and semantic search off in Strata mode, pinned v0.2.12); neutral wording and an engine indicator; local only (hosted providers not planned). Phases 0 to 5, 6 not planned. Phase 0 partly measured (tool calls work, about 9 tok/s); waiting for the owner's Ollama comparison. |
| [0004](0004-steady-status-bars.md) | Steady status bars | proposed | The block under the conversation keeps one height and never wraps: fixed slots and padded numbers, one transient slot, every fact shown in one place, priority-based shrinking on narrow terminals. |
| [0005](0005-adopt-ink.md) | Adopt Ink | shipped (open questions remain) | Arcana's design and input layers come from the Ink library (`com.idea:ink`): fill Ink's gaps first, publish it locally, then attach it and delete Arcana's copies. |
| [0006](0006-task-based-tool-sets.md) | Task-based tool sets | proposed | Offer a smaller tool set that fits the task (skill-declared sets, short descriptions for small models, profiles or merged overlaps), judged by a tool-call eval and Usage → Tools → By model; switched-off tools and the duplicate tool list already removed. |
| [0007](0007-architecture-cleanup.md) | Architecture cleanup | done | Smaller units with one job each and no behaviour change: logic out of screens, `Prompts` out of `Vault.kt`, split tests, `ToolSettings` and split tool files, one chat tool registry, one approval policy, one tool loop, `ChatSession` and `Chat.kt` split. No DI, no engine abstraction. |
| [0008](0008-turn-trace-and-docked-panes.md) | Turn trace, argument check and docked panes | done | Every message traced as a tree (rounds, tool calls, waits for you, helpers, guards) with times and tokens, kept with the chat, shown live in a Trace pane, in `/traces` and Usage → Traces; tool arguments checked against the schema before anything runs or asks; panes dock in eight slots with tabs and split sides, sized per side with their own keys (Ink 0.5.0). From a review of an outside ADR: wall-clock budgets, typed role DTOs and MCP not taken. |
| [0009](0009-mcp-client.md) | MCP client | done (OAuth for HTTP servers not built) | Connect MCP servers (stdio first) in Settings; their tools join the same tool loop as `ToolSpec`s with a new `Outside` risk that always asks, untrusted marked results, lazy start and kill on exit, per-tool switches for small models. Would reverse the earlier skips (R10, 0008) if accepted; judged by the evals of 0010. Optional: Arcana as an MCP server, HTTP transport. |
| [0010](0010-evals.md) | Evals | done (live run view on the Evals screen; hardened 2026-12-02: journal, fair judge, traces, cases at once) | One runner and case files for three levels: retrieval (no model; wraps `RealVaultBench`), tool use (real tool loop, temporary vault, scored from the turn trace), answers (judge with rubric and quoted evidence); `/eval` with `--compare`, runs kept as files. The baseline that 0006 and 0009 are judged by. |
| [0011](0011-storage-layout.md) | Storage layout and secrets | proposed | A refactor of Arcana's own files, no new feature: one `ArcanaPaths` class, atomic and private writes, secrets out of `config.json` into a `0600` file, versions and cleanup of leftovers (`config.json.before-*`, an unowned `sessions/`), then the XDG split (config / data / state / cache) with a verified migration and an `ARCANA_HOME` override; a README in the vault's `.arcana/`. Phases 0 to 3 are useful alone. |
| [0012](0012-evals-custom-compare.md) | Evals: a custom comparison tab | phases 1 and 2 shipped (tab, bars, rule-based verdict); AI analysis next | Evals → Custom: tick models and aspects (suites, later tags), see bars per aspect with ties and missing runs marked, a rule-based verdict ("A is better at tools, B at long context") and an AI analysis (any model or the Oracul, chosen effort, all the data that fits, inline or in a Chat, kept as a file); only what a suite measures is judged (no coding or agentic suite yet). |
| [0013](0013-router-and-orchestrator.md) | Router and orchestrator | draft | One place that chooses the model (seats, a route with a visible reason, evidence from Evals, the machine's memory) and the pattern (review, plan-execute-review, cascade, compare, goal); the Oracul, Flow, skill roles, goal and the vision and code routes become parts of it; suggest first, automatic only on request. |
| [0014](0014-long-runs-on-local-models.md) | Long runs on local models | phases 1, 2 (totals), 3, 5 built; 4 parked | Measured on one real run: 83 % of 12.5 h was re-reading a history that is mostly the model's own file writes. Stubs for stale writes, per-round timing and cache numbers, `edit_file` over rewrites, a fence round the run folder; compaction by time is parked |
| [0015](0015-eval-validity.md) | Eval validity | built | About half of the failures on the Evals screen are the cases' fault, not the models': a rubric wording bug (34 %), over-strict tool requirements, prompts that do not fit their fixture. Explicit must-not rubric items, outcome-first cases, every case proved with a scripted ideal and wrong run, suspect-case flags, old runs removed (no migration), a New run screen that lists every case. |
| [0016](0016-coding-harness.md) | A coding harness | in progress: phases 0 and 1 built, 2 to 7 in part (see the file) (branch `dev-coding`) | A Code profile on the one tool loop, not a second engine: tolerant and atomic edits, running and verifying (streamed output, digests, background jobs, project checks, a completion gate), a repository map, undo and isolation, a coding prompt and tool set, context stubs for old reads, screens for changes; a coding eval first to measure each phase. |
| [0017](0017-prompt-versioning.md) | Versioning of the harness prompts | draft | Every prompt edit recorded as an immutable version (restore any, not only the default), the prompt hash named in every eval run so changed prompts make their own variant, built-in default changes flagged instead of silently applied, named sets later |
| [0018](0018-eval-drift.md) | Drift: what changed in the eval results when Arcana changed | built, merged into `develop` (phases 1 to 4) | Every run keeps the harness print (tools, prompt texts, limits, build); the Drift page compares runs of the same test across harnesses against measured noise, says what is out of date and the cheapest recheck |
| [0019](0019-eval-isolation-and-skill-cases.md) | Evals that cannot touch your machine, and a skills suite | phases 1–5 built | Checked 2026-12-11: file tools are fenced, but `run_command` in code cases runs in the login shell with the whole environment behind a text heuristic, and a skill case would load your global skills. Layers: a clean profile, a fake home and allow-listed environment, an OS sandbox (`sandbox-exec`, refuse without one), a tripwire, the isolation recorded on every run; then a 9-case synthetic skills suite (steps done/skipped, verbatim copy, quoted path, error fix) and a balance audit of the suites |
| [0020](0020-compact-informative-evals.md) | A compact eval set that still tells you something | built (phase 6 in part) | 57 of 104 cases pass for every model and the suites take about 70 minutes per model, yet real failures (long runs, loops, empty replies) are not measured. Headline tier (about 35, hard, from real failures) plus a guard tier, pass^k, steps and minutes, partial credit, paired comparison with ties, a validity gate. Nothing built; for the owner to verify |

## Status values

- **draft**: a first write-up to discuss; the decisions in it are recommendations, nothing is agreed.
- **proposed**: written, not decided.
- **accepted**: decided, not started.
- **phase N in progress**: at least one phase is being built or has shipped; the file says which.
- **done**: every phase shipped.
- **dropped**: decided against; the file says why (kept so the question is not asked again).

## A proposal has

1. **Problem**: what is wrong or missing today, with facts checked in the code.
2. **Goals and non-goals.**
3. **Options** with their trade-offs, and the **decision** with its reason.
4. **Phases**: each one releasable on its own, each with how it is tested.
5. **Open questions.**

## When a phase ships

The facts go to the right file in `docs/` (and the Guide, the Changelog and the vault's reference notes, as for any change); the proposal keeps the *why* and ticks the phase.
