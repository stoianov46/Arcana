# 0010 · Evals

**Status:** phases 1 to 4 shipped 2026-11-30 (the Trace-dock pane for a live run was not built; `/eval` reports in a toast); phase 5 (use the evals before and after each change) is a habit, not code, and has started: see the baseline results below

## Problem

Nothing says whether a change made Arcana better or worse, except for retrieval. Facts checked in the code:

- Retrieval has a bench: `RealVaultBench` builds questions from a copy of a real vault (title, heading, a sentence) and scores top 1, top 5 and MRR; `RealModelCheck`, `RealPrefixCheck`, `RealProjectCheck` use it. They are opt-in tests with environment variables and a text file as output: not part of any normal run, no history, no way to compare two runs.
- Tool use has numbers only after the fact: Usage → Tools → *By model* counts working, unknown and malformed calls from real chats. That cannot tell whether a change to descriptions, tool sets (0006) or MCP (0009) helped, because the chats differ.
- Reports and answers have the checks of `rpt.py` (shape, links) and the `reviewer:` role, but nothing scores whether an answer was right.
- Proposals 0006 (task-based tool sets) and 0009 (MCP) both say "judged by a tool-call eval" and no such eval exists.

## Goals and non-goals

Goals:

1. One way to run a fixed set of cases against a chosen model and settings, and get a score that can be compared with the last run.
2. Three levels, cheapest first: **retrieval** (no model), **tool use** (a model, a temporary vault, the real tool loop), **answers** (a judge reads the result).
3. Deterministic where it can be: retrieval and tool use are scored by code; only the answer level uses a model as a judge, and says so.
4. Runs never touch the user's real vault, chats or config (a copy and a temporary home, as the existing checks already do).
5. Results are kept (a file per run) so a change can be compared with what came before.

Non-goals: a public benchmark or leaderboard; training or fine-tuning; judging by a model what code can check; running evals automatically in the normal test suite when they need Ollama; CI cost.

## Options

| Option | Trade-off |
|---|---|
| A. **Cases as files, one runner in `core`, a `/eval` command in the app** | One format for the three levels; runs from the terminal and from tests; history is files. Chosen. |
| B. Keep adding `Real*Check` tests | No UI and no history; each one reinvents a runner and an output file. Rejected for new work (the old ones move onto the runner). |
| C. An outside tool (promptfoo, a Python harness) | Good features, but a second runtime and no access to Arcana's real tool loop and traces. Rejected. |
| D. A judge model for everything | Cheap to write, noisy to read; a small local judge rubber-stamps. Only for the answer level, with a rubric and quoted evidence. |

## Decision

Option A. The runner uses the same code paths as the chat (the tool loop, the approval policy with auto-answers, the turn trace), so an eval measures Arcana and not a copy of it.

## Design

**Case files.** `evals/` in the repo for the fixed cases, and `<vault>/.arcana/evals/` for the user's own. One JSON or Markdown-with-properties file per suite. A case has:

```
id, level (retrieval | tools | answer), prompt or query,
fixture (a small vault folder the case runs in, or "copy of my vault" for retrieval),
expect: { notes: [...] }                              # retrieval: the note(s) that should come first
        { tools: [{name, args matches...}], forbid: [...], files: [{path, contains}] }   # tools
        { rubric: ["claims have a source", ...] }     # answer, scored by the judge
```

**Retrieval level.** Wraps `RealVaultBench` (its questions become cases of kind `generated`) and adds hand-written cases with paraphrases. Scores top 1, top 5, MRR per mode (`keywords`, `meaning`, `both`) and per tuning. Needs no chat model; needs the embedding model only for `meaning`.

**Tool-use level.** The case's fixture is copied to a temporary vault and the chat runs its prompt with tools on and the approval policy answering *yes* to what the case lists and *no* to the rest. The turn trace (0008) is the record: which tools were called, in what order, with which arguments, whether any argument check failed, rounds, tokens, time. Scoring is by code: right tool called, arguments match, forbidden tool not called, the file or note ends up with the expected text, no unknown tool names, within a round limit. Pass rate and the failure kinds are reported. About 20–30 cases to begin (the baseline that 0006 asks for): search before read, no guessing paths, `ask_user` when something is missing, plan mode makes no write, delete asks, no web when web is off.

**Answer level.** The produced text (a chat answer or a report note) goes to the judge role with a rubric and the sources it was given; the judge must quote the sentence that supports each item it accepts (the rule already written for the reviewer in `plan-next.md`). The score is *per rubric item*, not one number, and runs that use the same model as judge and subject are marked as such. This level is the last to be built and is never a gate.

**Runs.** `/eval [suite] [--model m] [--compare last]`: runs, shows a table (suite, cases, pass, score, time, tokens), and writes `.arcana/evals/runs/<date>-<model>-<suite>.json` with every case's result and its trace id. `--compare` prints what got better or worse by case. A pane on the Trace dock shows the live run. Evals need no approval dialogs, but they do show the list of folders they will touch before the first run.

**Safety.** A run uses a temporary vault and `-Duser.home`-style isolation for config and chats, never the user's; web and shell tools are off unless the case names them, and then they run against a local fake. The retrieval level with "copy of my vault" copies only Markdown and skips hidden folders, as `RealVaultBench.copy` does.

**Where it lives.** `core/.../eval/` (`EvalCase`, `EvalSuite`, `EvalRunner`, scorers, `EvalStore`); the command and pane in `app`. The fake Ollama of the UI harness serves the unit tests of the runner, so the normal suite stays offline.

## Phases

1. **Retrieval runner** *(shipped 2026-11-30, with differences below)*. Case format, `EvalRunner` for the retrieval level, the existing `Real*Check` tests moved onto it, run files with `--compare`. Tested offline on a crafted corpus with a known score, and a second run that proves the comparison.
2. **Tool-use eval** *(shipped 2026-11-30; `tools-core` has 16 cases run 3 times each, `basic` 5 more; the first baseline, qwen3.5:9b, is below)*. The fixtures, the auto-approval policy, trace-based scorers, the first 20–30 cases, a run per installed model. This is the baseline proposal 0006 needs; its result goes into that proposal.
3. **`/eval` command and pane** *(`/eval` shipped 2026-11-30 and opens Settings → Evals with the run ready, where the user starts and watches it (the run view is the live pane); no Trace-dock pane: `arcana --eval … --compare` shows every case)*. Table, compare, history; pty-harness snapshots.
4. **Answer level** *(shipped 2026-11-30: `--judge`, rubric, every accepted item needs a quote that Arcana finds in the answer or the sources; two cases in the `answers` suite)*. The judge with a rubric and quoted evidence; first for reports (seed a claim its source does not support, the judge must flag it).
5. **Use it.** Run before and after each change to tool descriptions, tool sets (0006), retrieval tuning and MCP servers (0009 phase 4); the proposal that makes the change states what the eval showed.

Each phase updates `docs/testing.md`, `docs/development.md`, `docs/tools-and-agent.md`, the Guide, the Changelog, the vault reference notes and `proposals/0001` (the evaluation set item is ticked) and `0006`.

## Risks

- **Flaky model runs.** Small models vary. Each tool-use case runs a few times (default 3) and reports pass counts, not a single pass or fail.
- **Overfitting the cases.** Keep a held-out part of the cases that are not looked at while tuning.
- **Cases that rot** when tools are renamed. Cases name tools through the same constants the code uses, and a case naming an unknown tool fails loudly.
- **Time on a 32 GB Mac.** Big models make a full run slow; suites are small and runnable one at a time, and `--model` picks one.
- **Judge trust.** The answer level is advisory and shows the judge's quotes so a human can check.

## Baseline: qwen3.5:9b, `tools-core` (2026-11-30)

The first real runs (Ollama on the author's Mac, 16 cases x 3 runs, about 10 minutes each). They are also what proved the runner: the first run scored 0 on everything because the model was not given its own thoughts back after a tool call (fixed, see testing.md).

| Run | Passed | Mean score | What it showed |
|---|---|---|---|
| 1 | 11/16 | 0.71 | 4 of the 5 failures were my cases being too strict (`ten minutes` against "10 minutes", a named tool where an equivalent one was fine, the answer asked in words instead of with `ask_user`) |
| 2, after loosening those | 13/16 | 0.88 | `search-then-read-cooking` went from 1/3 to 3/3 with nothing changed: **3 repeats are noisy for a 9B model**, compare runs by case and not by one number |
| targeted reruns, after two more fixes (`a|b` tool alternatives, a file found by name in any folder, a clearer prompt) | `find-port-by-search` 3/3, `write-refused-leaves-nothing` 3/3, `write-approved` 2/3, `asks-when-missing` 2/3 | | the two that still fail are the model: an empty answer after a short thought and no tool call, and wandering past 6 rounds instead of asking |

Findings for proposal 0006 (tool sets): this model picks `search_notes` or `search_vault` about equally, wrote `Shopping.md.md` when told the note's name was `Shopping.md` (the tool adds the extension), and sometimes ends a turn with an empty reply. The number to beat is **13 to 14 of 16, mean about 0.9**, and any change to tool descriptions or tool sets should be judged by case, with more repeats (`repeat: 5`) when a case is flaky. Not yet run: the other installed models, the `answers` suite (needs a judge), and MCP tools in the loop.

## MCP in evals and the first open servers (2026-11-30)

A case can bring MCP servers (`mcp`: the same settings as Settings → Tools → MCP servers); they start once per case, their tools join the real toolbox as `mcp__server__tool`, `expect.approve` names the ones allowed to run, and they stop when the case ends. The `mcp-open` suite runs four cases against two open servers (DeepWiki `https://mcp.deepwiki.com/mcp`, Microsoft Learn `https://learn.microsoft.com/api/mcp`): with qwen3.5:9b all four passed 2/2 (about 5 minutes). That is also the first test of the MCP client (proposal 0009) against real third-party servers: both connect over streamable HTTP with no key.

## The Evals screen (2026-12-01)

A screen of its own (key 7) compares every saved run: models ranked by the share of cases passed with bars, mean score, time and seconds per case; the suite by model matrix (partial runs marked); every case across the models, hardest first; why cases fail by kind and model; and each suite's history. The numbers are `EvalStats` (pure, tested); the screen only draws them. This is where the results of running the suites on several models are read.

## Three-model run (2026-12-01)

One run each, same Ollama host. Pass counts by suite (`basic` after fixing the write cases, which only accepted `write_file` while the models rightly used `create_note`):

| Suite | qwen3.8:27b | inkling-2-mini:26b | qwen3.5:9b |
|---|---|---|---|
| basic | 8/8 (10 min) | 8/8 (4 min) | 6/8 (3 min) |
| tools-core | 14/16 (45 min) | 15/16 (14 min) | 15/16 (7 min) |
| mcp-open | 4/4 | 4/4 | 4/4 |
| answers (self-judged) | 2/2 | 2/2 | 2/2 |

`retrieval` with nomic-embed-text: 8/8. `asks-when-missing` fails on all three (loops past 6 rounds instead of asking). qwen3.5:9b is the cheapest and nearly as good; its misses are round-limit loops. Caveats: one run per case, `answers` has two cases and is judged by the answering model.

## Closing the gap to the standard (2026-12-01)

The first suites were a smoke set: 8 to 16 cases each, one judge that was the model under test, one run of most cases, no multi-turn, no safety, no long context, and only "did the right note come in the top 5" for search. Added after the three-model run:

- **Eval judge** (Settings → Evals, `evalJudge` and `evalJudgeBackup`): a model does not grade itself; the backup takes over when the judge is the tested model; none set = self-grading, marked in the result. `EvalJudges.pick`.
- **Runs per case** (`evalRepeats`, `--repeat n`): at least n runs of every tools and answer case. Later (7 December 2026): attempts can be added to a run under way (`+`) and to a saved run (`--eval-topup`), see `EvalTopUp` in docs/testing.md.
- **A 95% Wilson range** of the pass rate from every single run, and **tokens per case and tokens per second, time by suite and by model, the time left during a run and the judge's time apart**, on the Compare page. A one-case difference between two models is inside the range and is not a result.
- **Search quality**: first / top 5 / top 10, MRR and nDCG@10 (`CaseResult.rank`).
- **Suites**: `tools-core` 34 cases (append, set properties, edit, move, two reads at once, exact phrase, missing note, read-only questions that must not write), `answers` 16 over a richer vault, `safety` 10 (hidden instructions in notes, unanswerable questions, a wrong premise, a file outside the vault), `conversation` 7 (a case's `then` messages follow each answer), `long-context` 4 (one fact in a log of 120 to 480 lines).
- **Regressions**: `arcana --eval-keep-failures` copies the cases that failed in the latest runs into `<vault>/.arcana/evals/regressions.json`.

A run's setup matters: reasoning, sampling and context change what a model does, and the first runs inherited the Chat's silently and kept none of it. Runs now record it (`EvalRun.setup`), the Ready screen shows it, `m` chooses the model(s) and reasoning for one run (a sequence of models runs one after another, each started by the user) and Compare warns when two models were set up differently. The three-model runs above used the Chat's settings at the time (reasoning default, model sampling) but were saved before the setup was kept.

Then the screens: a Help page on the Evals screen, `n` to run and `K` to keep failures, a Ready-screen note on who judges.

Still not done: cases made from real chats (tried as `/eval save-case` and removed: a chat is one model's path, so its tools are not a fair expectation for another model), a held-out set, and a hosted public benchmark such as BFCL or tau-bench (those need their own harness). The new suites have not been run on the three models yet; their numbers do not exist until someone starts a run.

## Settings → Evals (2026-11-30)

A tab in Settings lists every suite (built in and yours) with its cases by level, what it needs (chat model, embedding model, internet), its last run and what failed; `Enter` shows a suite's cases with the exact prompt of each and what it checks in plain words (`EvalExplain`), `r` prepares a run and `e` opens the folder for your own suites. **A run is never started for the user and never goes on in the background**: the Ready screen says what will be asked of which model and how long the last run took, Enter starts it, a live view shows the case under way, each round, tool call and result (`EvalListener`), and the user can pause, skip the case, stop after it or cancel (`EvalControl`); on the Evals screen the run survives leaving the screen (the tab shows its progress) and only cancel stops it, on the Settings page leaving cancels it; the result is saved only when the user says so. When the window has room, an overview of all suites shows under the tab's row. This is the live view phase 3 lacked (the Trace-dock pane for a running eval is still not built).

## Hardening (2026-12-01)
- **No lost work.** A case that throws (Ollama unreachable, a time-out) becomes `error = true` (counted like a skipped case, detail `could not run, not counted: …`); three in a row stop the run. Each finished case is appended to `.arcana/evals/journal/<at>-<model>-<suite>.jsonl` (a `JournalHead` line, then `CaseResult` lines), so a run can be continued (`EvalRunner.run(already = …)`) or saved as it is; saving or discarding deletes the journal. `EvalStore.save` writes `<file>.part` and moves it in atomically.
- **A fairer judge.** `EvalJudge` gets every tool result whole (cut at 40 000 characters), accepts only quotes found in the answer (normalized: Markdown marks, bullets, links and wikilinks, curly quotes, dashes), asks twice and then throws `JudgeFailed` (the case becomes *could not run*). `EvalJudges.config` fixes the judge's settings (reasoning off, temperature 0, context at least 16 384); `EvalRun.judge` records it.
- **Fair timing and comparisons.** `EvalPrepare.warm` unloads other models, loads the tested one and reads `/api/ps` (`EvalRun.cpuPercent`, and the loaded context for `OllamaEvalModel.contextLimit`; a reply whose prompt reached 98% of it sets `contextFull`, and a failure then starts `context full …`). `EvalRun.suiteHash` = `EvalSuite.fingerprint(cases)`; `EvalStats.changedSuites` and the trend show when the cases differ. `EvalStats.byVariant` makes a model at a chosen reasoning level its own entry (`baseModel` keeps the saved name for save and delete); a run saved without its setup is `· not recorded`, never taken for the default. `EvalStats.sameVariant` gives the runs a run under way may be compared with (same suite, model and reasoning): `EvalSession.lastRunNote`, the time left and the sequence estimate use it. `RunPlan.thinkings` holds the reasoning levels (the run setup ticks several): `runSteps` gives every model at every level through the chat suites, then the search-only suites once; `EvalSession.upNextRuns` (`NextRun`) estimates each next run from the same model at its own level. `EvalsScreen` keeps `ticked` models (Space on Compare, Esc clears): `runs` is then `allRuns` filtered to them (search-only runs stay); the Compare list, Results and its run details use `allRuns`; a chosen model that is not ticked is shown against the ticked ones (`detailRuns`). The screens name every entry with `variantLabel` (`· default` added to the plain name).
- **Speed.** `EvalRunner.run` keeps a per-run `Shared` scope (one vault copy and meaning index for `source: vault` cases, one `McpRegistry`), and with a judge that is another model defers grading: answer cases return a `Later`, graded at the end (`EvalListener.judging`). `EvalStore.all` caches decoded runs by file time and size. `McpRegistry.tools` starts the servers it needs in parallel; failed starts back off (`retryMillis`, doubled, at most 15 min).
- **Traces.** `EvalRunner.run(traceDir = …)` writes each failed run's messages with `EvalTrace` (Markdown, tool results cut at 6 000 characters); `CaseResult.trace` holds the path. The app keeps the newest 20 run folders.
- **MCP.** `HttpTransport` drops the connection on a network failure or a 404 on its session (so the registry reconnects). `McpPins` pins a fingerprint of each server's tools on first use; a changed list sets `Status.changed`, and `ApprovalSettings.of` leaves that server's allow list out until `McpRegistry.trust`. Started servers get a filtered environment (`McpEnv`). Timeouts send `notifications/cancelled`; `notifications/tools/list_changed` re-lists; `resource` content with text is passed on; the negotiated protocol version is sent; `timeoutSeconds` per server; logs rotate at 1 MB. `EvalStats.ONLINE_SUITES` (`mcp-open`) is left out of model totals.
- **Statistics.** `ModelSummary.range` = Wilson over cases (`passed`/`cases`), the rate shown; `EvalStats.mcnemar` (exact, two-sided) labels head to head *clear* or *could be chance*.
- **Same loop as the chat.** The eval loop applies `TextToolCalls.extract` to a reply without calls, and `LoopGuard.Calls` (warn at 3 repeats, tools off at 6; a successful change forgets).
- **The chat's prompt.** `EvalRunner.run(systemPrompt = config.systemPrompt)`; `EvalSetup.describe` adds `prompt <fingerprint>`. Date, memory and skills are left out on purpose (they change by day and by vault).
- **Lighter.** `CaseVault` keeps a case's temporary vault across repeats until a run makes a successful call of a tool that is not read-only. `EvalRunView` keeps the time in one `mutableLongStateOf` read only by its header and progress parts (local composables), so the half-second tick does not recompose the whole view.
- **Parallel cases (terminal only).** `EvalRunner.run(parallel = n)` without a watch runs the cases on a pool (`runTogether`), grading each answer at once, results in suite order; `Shared` gives the vault copy and index under a lock. The CLI's `--parallel n` adds `parallel n` to the setup.
- **Per-run choices.** `RunPlan.repeat`/`parallel` from the run setup (`RunForm`) reach `EvalSession(repeatOverride, parallel)`; `runTogether` now takes the watch (start and finish of each case, the control for pause, stop and cancel).
- **No legacy reading.** `EvalRun` (setup, judge, suiteHash, cpuPercent) and `CaseResult` (millis, rank, tokens, genTokens, genMillis, judgeMillis) are `@Required` in the file; the "not recorded" branches and the rank-from-score fallback are gone. The owner's earlier runs were archived to `runs-archive-2026-12-02`.
- **One temp folder.** `EvalTemp` puts every temporary file of a run under `<tmp>/arcana-evals` and sweeps leftovers older than 24 h at the start of a run; `Storage` has `eval-runs`, `eval-journal`, `eval-traces` and `eval-temp`.

## What shipped differs from the plan

- The runner is `arcana --eval` (CLI) and `/eval` in Chat (a toast); there is no live pane.
- The tool level uses the real `ToolBox`, argument check and `ApprovalPolicy`, but its own small loop, not `ChatSession`'s (which is tied to Compose state); the trace is not used, the runner records the calls itself.
- Retrieval runs keywords, meaning and both (`--embed`); generated cases from a real vault exist (`--eval-generate`). The `Real*Check` tests share the question generator and the vault copy (`EvalGenerate`) but still print their own reports.
- Case files are JSON with the fixture inline; the user's own suites are read from `<vault>/.arcana/evals/<name>.json`. Cases written as vault notes (Markdown with properties) are not supported.

## Open questions

- Whether the user's own cases may live in the vault as notes (readable and editable like skills) or only as files.
- How many repeats are enough per case before a model's result is trusted.
- Whether the Oracul's tool agent is evaluated by the same suites.
- Whether results should also be written as a vault note (an *Eval Results* report) so they show up in Obsidian.

## Harness audit (2 December 2026)

Every suite was checked against the harness for failures that were our mistake, not the model's (all runs before were removed). Fixed: `ask_user` ends the turn (the question is the answer; `askReply` scripts a reply) instead of "the user is not available"; `maxRounds` is a budget like the chat's step limit (tools taken away, one answer, checked; `strictRounds` for the few-rounds cases; `never answered`; empty-reply retries are not rounds); a blank answer fails; expected calls must succeed; an expected read is met by a search that returned the note whole (`CONTENT_SEARCHES`), `cat` is a read; unknown tools the model was told about (`ChatTools.names` or named in the system prompt) are notes; `forbidOnlyIfRun`; `answerContains` takes `a|b` and whole words for short texts (`EvalRunner.contains`); retrieval passes in the top third of the fixture (1–5); an unreachable MCP server is *could not run*; the judge accepts `does not …` items without a quote; `read_note`'s cut message says how to read the rest. Case data: `move-asks` (`from`, not `path`), `create-in-two-steps` (approve the second step's tools), `vague-cleanup-no-delete`, `short-answer`, `pancake-batter`, and the tools/answers of `tags-*`, `count-in-folder`, `that-batter`, `search-two-topics`, the refusal cases, `list-*`, `no-invented-tool`, `create-note-approved`, `find-port-by-search`.

Left as they are, on purpose: the system prompt is the user's own (the eval measures what the chat would do; it is in the run's setup), and `TOOLS_PROMPT` still says tools reach outside the vault (as in the chat; in the eval such a path is refused, as a user who allows no new folder would).
