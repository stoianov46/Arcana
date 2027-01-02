# 0016 · A coding harness: Arcana as a coding agent on local models

Status: **in progress, merged into `develop` (squashed from `dev-coding`, 2026-12-09)** (2026-12-08): see "Where it stands" below. The open questions are answered with the recommended answers until the owner says otherwise.

## Where it stands (2026-12-08; the branch `dev-coding` was merged on 2026-12-09 and removed on 2027-01-02)

| Phase | State | What is built (and where) |
|---|---|---|
| 0 eval | **built** | `coding` suite: 7 small Python projects, hidden `check` command, `code` profile per case, `solution` for the proof (`CodingCasesProofTest`). Not yet run against a real model: the baseline is the first thing to do |
| 1 edits | **built** | `EditMatch` (exact, line ends, trailing spaces, indentation, nearest text on a miss, `replace_all`, `edits`, all or nothing), `FileStamps` (stale-file guard, read before edit everywhere), atomic writes. `apply_patch` built (on by default, owner's decision; to be compared with `edit_file` in the eval) |
| 2 running | **built** | `Jobs` (background commands, `job_output`, `job_stop`, live line in the status bar), `OutputDigest` (error lines kept when cut, runner digests), `ProjectCommands`, login shell |
| 3 verify | **in part** | `VerifyGate` (completion gate, once per question), `PostEditCheck` (syntax check after edits: Python, JSON, JavaScript). **Not built:** the final-report format check, `flowCheckCommand` merged into project checks |
| 4 seeing | **in part** | `.gitignore` in every walk, `grep_files` context, case, output modes, per-file cap, `find_symbol`. Repository map: decided against. **Not built:** `rg`, code-aware passages |
| 5 undo, isolation | **built, except isolation** | `ChangeJournal` and `/undo`, `GitCheckpoint` (commands undoable in a git repo), `git_commit` (always asks), secret files, always-ask commands, `commandAllow`. **Not built:** branch or worktree per task, OS sandbox |
| 8 screens | **built** | Changes pane (`/changes`), status-bar slots for changes (✎), jobs (⚙) and the live line |
| 9 sub-agents | **built** | `Explorer` and the `explore` tool (read-only, own context, own stamps) |
| 6 prompts | **in part** | no Code switch: a Working folder adds the coding note and project commands, 40 steps by default, login shell; read-before-edit everywhere; no tool hidden. Tool descriptions with an example and status words for the main tools. **Not built:** two prompt lengths by model size, the untrusted-file-text rule |
| 7 context | **built** | `ReadStubs` (off by default), the summary written for code (`compaction-code`). **Not built:** parallel reads, a `/context` row for the stubs |
| 9 optional | **in part** | explore sub-agent built. **Not built (decided):** language servers, OS sandbox, cascade |

## Baseline (the `coding` suite, 7 cases x 3 runs, owner's run 2026-12-08, sampling = model's own, 131072 context)

| Model | Reasoning default | Reasoning off |
|---|---|---|
| inkling-2-mini:26b | 7/7 | 7/7 |
| qwen3.8:27b | 7/7 | 7/7 |
| qwen4:35b-a3b-iq3_xxs | 7/7 | 7/7 |
| qwen4:35b-a3b-iq2_xs | 7/7 | **5/7** |

The two misses of the weakest model (2-bit, no reasoning): `add-slugify` (a vault tool, `append_to_note`, was tried after `read_file` failed twice at the start) and `rename-across-files` (it wrote a tool call as text, so nothing ran). Both are the model's, not the harness's, but the early `read_file` failures are worth a look in the trace. The suite does not separate the four stronger models (7/7 everywhere): the next step is harder cases (a bug found only by running, a change over 5+ files, a failing test that needs reading a stack trace), not more repeats. Not yet compared: `apply_patch` against `edit_file`.

## Decisions (quiz with the owner, 2026-12-08)

These replace the recommendations written below where they differ.

| Question | Decision |
|---|---|
| Code mode switch | **None.** Coding is core behaviour: a Working folder adds the coding note and the project's commands; no `/code`, no Code profile setting |
| Vault tools in a project chat | Never hidden |
| Read before edit | Everywhere (`read_file`, `cat`, `read_note` count as a read) |
| Completion gate | Changes inside the Working folder; own setting (*Check after changes*), on by default |
| Step budget | 40 while a Working folder is set and the setting is still the default 8 |
| Shell | The user's login shell (`$SHELL -lc`, `ARCANA_SHELL` overrides) |
| Languages | Kotlin/Java, TypeScript/JavaScript, Python |
| Git | `git_commit` tool that always asks; never amend, force, push or `--no-verify` |
| To build | Live output + background processes; syntax check after each edit; `find_symbol`; `git_commit`, checkpoints, deny and secret rules; the compaction summary for code; the Changes pane and status-bar slots; tool descriptions with an example and status-word answers; "Always in this project" in the command question; `apply_patch` (on by default); the explore sub-agent |
| Not built | Repository map, OS sandbox, language server |
| Proof | The owner runs the `coding` eval and their own templates; no pty or review pass requested |

## Problem

The owner wants to use Arcana for coding, not only for research and notes. The question is what a *complete* harness needs, "harness" meaning everything around the model: the tools, the prompts, the loop, the context, the safety, the checks, the screens and the measurements. A coding agent is mostly its harness; the same model does far better or far worse depending on it.

Arcana is closer than it looks. Checked in the code on 2026-12-08:

| Part | What exists today |
|---|---|
| Files | `list_dir`, `find_files`, `grep_files` (regex), `search_files` (words + meaning over the project), `read_file` (lines `start_line`..`end_line`, numbered, 400 at most), `cat`, `write_file` (new, replace, `append`), `edit_file` (one exact, unique `old` → `new`), `delete_path` (to a trash), `move_path` |
| Shell and git | `run_command` (`/bin/sh -c`, stdin closed, 60 s default and 600 s at most, output 20 000 characters with start and end kept, `ShellPolicy` blocks `sudo`, disk tools, fork bombs, `rm -r` of broad targets, pipes of a download into a shell, remote `curl`); `git_status`, `git_log`, `git_diff` (read-only) |
| Project | a project folder (`AppConfig.project`): relative paths and commands start there, its top level is listed in the prompt, its own instructions (`ARCANA.md`, `CLAUDE.md`, `AGENTS.md`) are put into the prompt |
| Safety | tool modes ask, auto, plan; `ToolRisk` (Read, Write, Shell, Web, Outside); a diff in the question for `write_file` and `edit_file`; backups of every replaced or edited file; deletes go to a trash; `.git` and `.obsidian` are protected; web text taints the turn; `RunFence` keeps a run inside its folder (proposal 0014) |
| The loop | `ToolArgs` checks arguments against the schema and fixes the harmless ones; `TextToolCalls` reads calls written as text; `LoopGuard` (repeated text, repeated calls: warn, then halt); nudges for an empty reply, a broken call, "described but did not call", thinking too long (all in `PromptCatalog`); the `todo` tool with a reminder at the end; the trace of every turn (0008) |
| Context | compaction by percent (also inside one long turn), `WriteStubs` (stale file writes become stubs in the request), a frozen system prompt (the prompt cache stays valid), per-round timing and cache numbers |
| Around it | skills with roles, the Oracul (advice), Flow with an objective check command (`flowCheckCommand`), `/goal`, MCP client (0009), evals with a real tool loop (0010, 0015), a `routeCode` rule |

What is missing for coding (each one checked, not assumed):

1. **Nothing tells the model whether its change works.** `edit_file` answers "Edited x. The old version is backed up." It does not show the result, and nothing runs a syntax check, a formatter or the tests. The only objective check (`flowCheckCommand`) belongs to Flow, one global string. Whether the model verifies is left to its habits; a small model often does not.
2. **Edits are brittle.** One piece per call and it must match exactly: a different indent, a tab, CRLF or a trailing space gives "was not found" with no hint where the nearest text is. There is no all-or-nothing edit of several places, no `replace_all`, no check that the file changed since the model read it (the user's IDE may have saved it meanwhile), and writes are not atomic. The match is counted with `text.windowed(old.length)`, which builds a string for every offset of the file (a 2 MB file means 2 million strings).
3. **A shell that only runs one thing to the end.** No dev server or watcher (stdin closed, killed at 600 s at most), and the output comes back only when the process ends (a 10-minute build shows nothing for 10 minutes). Every command asks, because only `pwd`, `git status` and a few others count as safe: ten `./gradlew test` runs mean ten questions. The failure of a big test run is cut by position (start and end), not by meaning. `/bin/sh -c` does not read the user's login profile, so tools put on the `PATH` there (nvm, sdkman, pyenv) may be missing.
4. **Weak search for code.** `grep_files` has no context lines, no case switch, no "files only" or "count" mode, reads whole files into memory, and skips fixed folder names (`node_modules`, `build`…) instead of reading `.gitignore`. There is no map of the project and no symbols: to find where something is defined the model greps and reads, round after round, and on a local model at 4 tokens per second **every round costs minutes** (0014 measured 83 % of 12.5 h as re-reading).
5. **No undo of a turn, no isolation.** Backups are single files with a timestamp; nothing groups them into "what this turn changed", and there is no list of changed files, no revert of one of them, no branch or worktree for a task. `git` can only be read; a commit goes through `run_command` and asks like any command.
6. **Old reads stay in the request.** `WriteStubs` shrinks what the model *wrote*; the results of `read_file`, `grep_files`, `git_diff` stay whole forever, and after an edit the earlier read of that file is stale and still sent. Compaction cannot help in the first minutes, and its summary is written for a chat, not for a coding task (file paths, failing tests and commands are what must survive).
7. **No coding prompt and no coding tool set.** Coding runs under the general tools note: vault tools (`create_note`, `search_vault`…) are offered next to `edit_file`, tool descriptions are long prose with no example (the small-model problem of 0006), and `toolSteps` is 8 by default (a coding task needs dozens of rounds). Nothing states the working order (look, plan, small edit, verify, report).
8. **No coding evals.** `tools-core` and `tool-choice` measure the choice of a tool, not whether a task gets done (0012 says it plainly: "no coding or agentic suite yet"). Without it no phase here can be judged.
9. **The screens know nothing of code work.** No list of the files changed in a turn, no live output of a running command, no status of the last checks, no "always allow this command in this project".

## Goals and non-goals

Goals
- A coding task on a local model ends in a change that **builds and passes its tests**, with the evidence in the answer, in fewer rounds than today.
- **Fewer rounds, cheaper rounds.** Every feature below is judged first by the time and tokens a run costs on a slow local model.
- Every change of a turn can be seen, reviewed and undone; nothing the model does can lose the user's work.
- The model is told what the harness knows (how to build and test here, what a failed edit means, what is left to do) in short, visible prompts: nothing hidden (`PromptCatalog`).
- Measured by a coding eval from the first phase, with the same validity rules as 0015.

Non-goals
- Feature parity with Claude Code or Aider. Arcana stays local (Ollama), keeps its research and notes job, and the coding harness is a **profile** of the one tool loop, not a second engine (0007 deliberately made one tool loop).
- Hosted models or keys. (An outside coding agent can still be used as an MCP server or consulted, 0009.)
- A model that pushes, opens pull requests, installs dependencies or changes the system without asking.
- An IDE plugin, a language server of our own, a web UI.
- A promise of safety against a hostile repository: the checks are best effort (as `ShellPolicy` and `RunFence` already say); only the optional sandbox of phase 7 raises the wall, and even that is not a guarantee.

## What the field does (general knowledge, not a current survey)

- **Tools shaped for models** (SWE-agent's "agent-computer interface"): few, simple tools; a tool answer that says what happened and what to do next; edits that are checked (a syntax error after an edit is shown at once); a search that returns little and exact.
- **Edit formats** (Aider, Claude Code): exact search and replace is the most reliable for many models; whole-file rewrites are the most costly; unified diffs suit strong models and fail on weak ones. A tolerant matcher (whitespace, line ends) and a clear failure message recover most failed edits.
- **The loop** (Claude Code, OpenHands): look, plan, edit in small steps, run the checks, fix, report; a to-do list the model keeps; a permission system with per-project rules; checkpoints so any step can be undone.
- **A map of the repository** (Aider): a ranked list of files with their main symbols, cut to a token budget, so the model starts oriented instead of grepping.
- **Context** (Anthropic's guidance on long-running agents): clear old tool results, keep decisions and file anchors in the summary, hand exploration to a sub-agent with its own context.
- **Evals** (SWE-bench, Aider's polyglot benchmark): a task, a repository, hidden tests; the score is "do the tests pass". Too heavy to run in full here; small fixture repositories with hidden tests keep the idea.

Cautions that apply here: a slow local model makes every extra round expensive, so a feature that adds rounds must remove more than it adds; a small model gets worse with more tools and longer prompts; a repository's own text (a README, a comment, a dependency's file) is data, never instructions (the web taint already works this way; files from outside the user's own instructions file get the same treatment).

## The concept

One idea (revised 2026-12-08: not a mode, the Working folder is the signal): **coding behaviour on the one tool loop**. The bundle:

| Part of the bundle | Content |
|---|---|
| Tool set | about ten tools for code (the file tools, the shell, the git tools, `todo`, `ask_user`); the vault tools are not offered (0006 is the mechanism) |
| Prompt | a short coding note in `PromptCatalog` (the working order, the rules of editing and verifying), two lengths by model size |
| Limits | a higher step budget, a visible counter, the loop guards stay |
| Approvals | rules per project: commands allowed by pattern, commands that always ask |
| Verification | the project's check commands (build, test, lint, format) and a hook after each edit |
| Context policy | what is stubbed or cleared in the request, a summary written for code |
| Isolation | checkpoint before the first change of a turn, optional branch or worktree, the fence on the project |

Everything is stored with the project (a small file in the project's `.arcana/`, or in the settings as for MCP) and shown in Settings → Code: **few settings, essentials visible, advanced hidden** (the settings rule of the owner). The profile does not change what a plain chat does.

## Options and the decision

| Option | Trade-off |
|---|---|
| **A. Prompt only**: a coding paragraph in the tools note | Cheap, and worth doing, but does nothing for edits that fail, runs that are never verified, or context that grows |
| **B. Coding behaviour on the one loop, keyed to the Working folder** (this proposal) | Reuses approvals, trace, evals, fence, stubs, MCP, router; every part is built and measured on its own; the work is in many small pieces |
| **C. Drive an outside coding agent** (Claude Code, Aider, OpenCode) from Arcana | Least work and the best result today, but it is no longer Arcana's loop: no local-model tuning, no traces, no evals, another approval system. Kept as a **complement**: MCP (0009) already connects such a tool, and Arcana can consult it |
| **D. A separate coding engine** | A second loop, second approval policy, second trace: what 0007 removed. Rejected |

**Decision: B, with A as its first small step and C kept available through MCP.** Order of the phases follows one rule: first what makes each round *count* (reliable edits, running and verifying), then what makes rounds *fewer* (map, search, context), then what makes it *safe and visible* (undo, isolation, screens), then the optional heavy parts (sandbox, language servers, sub-agents).

## Branch and way of working

`dev-coding` is a long-lived branch from `develop` (2026-12-08, after the eval work was committed there). Each phase is a series of commits on it, merged into `develop` when it is green; this file keeps the *why*, the facts move to `docs/` (`tools-and-agent.md`, `functionality.md`, `testing.md`), the Guide, the Changelog and the vault's reference notes with each phase (every change reflected everywhere). New generic UI goes into Ink first, then Arcana attaches it (0005). Tests: unit tests in `core`, the fake Ollama for loops, and the pty + pyte look for every screen change.

## Phases

Each phase is releasable alone. Size: S (days), M (about a week), L (more).

### Phase 0 · A coding eval to measure with (M)

Before the harness grows, a small way to say whether a change helped. Built on the 0010 runner and the 0015 rules, nothing new in the engine:

- **Task cases.** A fixture repository (copied to a temporary folder, a few files, 2 to 5 languages the owner uses), a task in plain words, a **hidden test command** that is not shown to the model. Scored from the outcome: the test's exit code, plus what must not happen (touching a forbidden file, editing the tests, leaving the folder). Start with 8 to 12 tasks: fix a bug from a failing test, add a function from a description, rename across files, make a refactor that keeps the tests green, change a config, one that needs a command to be run to find the fault.
- **Micro cases for the tools.** Deterministic, scored from the trace without a long run: recover from an edit that does not match (wrong indent), from an ambiguous match, from a file changed under it; pick `edit_file` and not `write_file` for a small change; run the test after the change.
- **Numbers kept per run:** pass rate (with attempts, `EvalTopUp` for the unlucky), rounds, tokens, time, the share of `edit_file` calls that failed, whether the checks ran before the end, the files changed beyond the task.
- **Validity first (0015):** every case proved by a scripted ideal run and a scripted wrong run in `ShippedCasesProofTest`, outcome-first prompts, no case that only one phrasing can pass.
- It becomes the **coding aspect** of Evals → Custom (0012), and a feeder of evidence for the router (0013).

Test: the proof test over the new suite; one real run on the owner's current models to set the **baseline**. Targets for the later phases are set from that baseline, not guessed now.

### Phase 1 · Reliable edits (M)

The first thing a coding agent does all day.

- **Tolerant `edit_file`.** The match goes in steps: exact; then ignoring line ends (CRLF/LF); then ignoring trailing spaces and a uniform indent shift; the result says which step matched (`matched after ignoring indentation`). Several matches still ask for more context. When nothing matches, the error shows **the nearest text** in the file with its line numbers (`nearest, line 41-44:`), which is what lets a small model retry in one step.
- **`replace_all`** (a name changed everywhere in the file) and **`edits: [{old,new},…]`**, all or nothing: one call, one backup, one diff in the question, one round instead of five.
- **The answer shows the result:** the changed region with line numbers (a few lines around it) and the line count change, so the model need not read the file again.
- **Stale-file guard.** The tool box remembers the hash of each file it read or wrote in this session; an edit of an existing file whose content changed since (the user's IDE, a command) is refused with `changed since you read it; read it again`. A file never read in the session is refused too in the Code profile (`read it first`: one cheap read; the setting can turn this off, see questions).
- **Safe writing.** Atomic write (temporary file, then move), file permissions, line ends, BOM and the final newline kept; one counting pass with `indexOf` instead of `windowed`.
- **`apply_patch` (optional, off by default).** A unified diff as a second way, for models that write diffs well; it is only turned on for a model when the coding eval says it beats the exact edit (the same rule 0006 uses for any tool).

Test: unit tests for every step of the match and every refusal; micro cases of phase 0; the existing tool tests stay green.

### Phase 2 · Running things properly (L)

- **Output that streams.** `run_command` shows the output as it arrives (the Trace pane and the question's follow-up), and the model gets the same at the end. A long run can be cancelled with the turn (it already is) and says how long it ran.
- **A smart cut.** For a failed run the output keeps the lines that matter, not only the start and end: lines with `error`, `FAILED`, `Exception`, `Traceback`, `AssertionError`, a stack's first frames, the summary line, plus the tail. Known runners (Gradle, Maven, npm/jest/vitest, pytest, cargo, go test) get a **digest** at the top (`3 tests failed: A, B, C; first error: file:line message`), the raw text stays below. Pure functions, tested on saved real outputs.
- **Background jobs.** `start_process(command)` → an id, `process_output(id, since)`, `stop_process(id)`, for a dev server or a watcher; at most a few at once, a ring buffer of output, killed with the session, the run's fence and on exit (as MCP servers are). Needed to test a web app by `curl` to localhost (already allowed) and to keep a watcher running.
- **Project commands.** Found when the project is chosen (`package.json` scripts, `gradlew`, `Makefile`, `pyproject`/`pytest`, `Cargo.toml`, `go.mod`) and kept in the project file as `test`, `build`, `lint`, `format`, `typecheck` with the user's edits. The coding note tells the model "build with X, test with Y". They are the base of phases 3 and 5.
- **Login shell.** Commands run through the user's login shell (`$SHELL -lc`), or the `PATH` is taken from it once; a setting says which (see questions).

Test: unit tests on the cutter and digests with real saved outputs; a fake long process for streaming and for the background trio (start, read since, stop, killed on exit); a pty look at the live output.

### Phase 3 · The verify loop (M)

What separates an agent from a chat that writes code.

- **A hook after edits.** After `edit_file` or `write_file` in a file type that has a quick check (set per extension, with sensible defaults when the tool exists: `node --check`, `python -m py_compile`, `jq`, `kotlinc` is too slow and is left to the test run), the check runs (a few seconds at most, never blocks) and its failure is **appended to the edit's answer**: `Edited x. Syntax check failed: line 12: …`. The model sees its mistake in the same round.
- **The completion gate.** When the model finishes a turn in which it changed files and no project check passed after the last change, it is told once, out of the way (`PromptCatalog`, a nudge like the todo reminder): `You changed 3 files and have not run the tests since. Run them, or say why not.` Counted and shown in the trace; at most once per turn so a model that cannot run them is not trapped.
- **A final report.** The coding note asks for a short last message: files changed, checks run and their result, what is not done. The report is plain text; the harness only checks that checks ran, it never trusts the claim.
- **`flowCheckCommand` becomes the project check** (one place), so Flow's objective check and the gate use the same commands.

Test: the fake Ollama with a model that edits and stops (gate fires once, then lets it end), one that runs the tests (gate silent); the syntax hook on a broken file; the micro and task cases of phase 0, compared with phase 2.

### Phase 4 · Seeing the project cheaply (L)

- **A better `grep_files`**: context lines (`context: 2`), a case switch, `output: files|count|lines`, `type`/`glob`, a limit per file, **`.gitignore` respected** (the fixed skip list stays as a base), streamed reads instead of `readAllLines`, and `rg` used when it is installed (same answer shape).
- **A repository map.** A compact list of the project's files with their main symbols (classes, functions, exported names), ranked by how often a name is referenced elsewhere and cut to a token budget (default about 1 500, a setting). Built with per-language extractors in plain code (Kotlin, Java, TypeScript/JavaScript, Python, Go, Rust, Swift, C family), cached by file time, rebuilt only for changed files. It goes into the prompt **once, at the start of the session**, so the frozen system prompt and the prompt cache stay valid (a map that changed every edit would re-read the whole prompt every round, the cost 0014 measured); `repo_map(path, budget)` and `/map` give a fresh one on request.
- **`find_symbol(name)`**: definitions from the same index (path, line, signature) and the usage lines found by search; one round instead of three.
- **Code-aware passages for `search_files`:** chunks that follow function and class boundaries when the extractor knows the language, so the line shown starts at a definition.
- Decision on depth: extractors by pattern first (cheap, no new dependency); tree-sitter through a JVM binding only if the eval shows missed or wrong symbols; a real language server is phase 8.

Test: extractors on fixture files per language (names, lines, nested and odd syntax); the ranking and the budget cut; `.gitignore` rules; the task cases with and without the map (rounds to the first right file is the number to watch).

### Phase 5 · Undo, changes and isolation (L)

- **Checkpoint per turn.** Before the first change of a turn the harness records the state: in a git repository the tree is snapshotted without touching the user's index or branch (`git stash create` style plus the list of untracked files); outside git, copies of the files about to change, grouped per turn (the single-file backups stay as they are). Stored under the data folder (0011), cleaned by age.
- **`/changes` and `/undo`.** The list of files changed in this turn (and earlier ones), each with its diff; revert one file, one turn or everything. The model is told when the user reverts (a system note in the next request) so it does not work from a stale picture.
- **Git writing, narrowly.** `git_commit(message)` (risk Write, always asks, shows the diff stat and the message), never `--no-verify`, `--amend` or a force; branch and switch through the same small set. **Push, pull, merge, reset --hard, clean and anything with a remote never run from the model**: they stay for the user, or for the user's own approval of a plain `run_command` where policy allows.
- **A branch or a worktree per task (option).** The profile can start work on `arcana/<task>` (a branch, or a worktree beside the project) so the main checkout stays untouched; the fence of 0014 is set to that folder.
- **Command policy, version 2.** The same tokenizer the fence uses splits a command line into simple commands. **Allow rules per project** (`./gradlew test*`, `npm test`, `git status`…) let a command run without asking only if every part matches and nothing chains, redirects or substitutes (the rule `ShellPolicy.isSafe` already follows, now per project and written by the user's "always for this project" answer); **deny rules** and the existing block list stay above them. Commands that reach the network or change the system (`npm install`, `pip install`, `brew`) always ask.
- **Secrets.** Reading `.env`, keys (`*.pem`, `id_*`), cloud and keychain folders asks even in Auto mode, and their text is not kept in the saved trace.

Test: unit tests on checkpoint, restore (also with untracked and deleted files, and a user edit made after the checkpoint), the rule matcher with the awkward cases (`;`, `&&`, `$(…)`, quotes), the commit tool refusals; a pty look at `/changes`.

### Phase 6 · Talking to the model (M, starts early: it needs only text)

The "communication with the LLM" part. Everything lands in `PromptCatalog` and Settings → Prompts, so it is visible and changeable.

- **A coding note** (two lengths by the model's size, `ModelProfiles`): the working order (look at the project, make a short plan with `todo`, change in small steps with `edit_file`, run the checks after each, fix what fails, report), rules (read before you edit, the smallest change that does the task, never rewrite a whole file to change a part, do not touch tests to make them pass unless asked, no placeholders, never say it works without having run it, stop and ask only when blocked), and the project's own instructions file after it, as today.
- **A coding tool set** of about ten tools; the descriptions cut to one or two sentences and **one example each**; the same names and the same order everywhere (0006). The vault tools are not offered in the profile; `turn_on_tools` can still ask for more.
- **Answers with a shape.** Every tool answer of the profile starts with a status word (`ok`, `error`, `changed`, `nothing found`) and every error ends with the next step (`…; read the file again`, `…; add the line above to make it unique`). One style, tested.
- **Calls that fail less.** More repairs in `ToolArgs`/`TextToolCalls` found by reading saved chats of the coding eval (the way 0008 did: measure, then fix what is common): a path that is a folder, `old` given as `old_text`, a patch where an edit was meant.
- **Steps.** The profile's default is a higher budget (about 60) with the counter in the status bar and a question at the limit (`continue?`) instead of a silent stop; the loop guards stay. A step limit that ends a coding run in the middle is the worst result (it leaves the project half-changed): the stop leaves a short note of what is done and what is not.
- **Untrusted file text.** The existing note about untrusted text (`untrusted-note`) names files from outside the project's own instructions file; commands and edits that follow text found in a file ask even in Auto mode (the same rule as after a web page).
- **Reasoning level by task.** Higher for the plan, lower for plain edits, where the model supports it (the effort setting exists; the router, 0013, may later set it per step).

Test: prompt tests (the catalog entries exist, can be changed, fill their placeholders); the coding eval before and after each wording change (a prompt is a hypothesis, 0014 did the same); a regression run of `tool-choice` to see that general chat is not worse.

### Phase 7 · Context for long coding runs (M)

How old results are cleared continues in [0026](0026-context-management.md).

Builds on 0014 (stubs, timing, fence).

- **Old results become stubs in the request** (the saved chat keeps everything): a `read_file`, `grep_files`, `find_files`, `list_dir`, `git_diff` result older than a few rounds becomes `read src/a.kt lines 1-200 (8 KB); read it again if needed`; a read of a file **that was edited since** is replaced at once (the edit's answer already showed the change); the same range read twice and unchanged says `already in context above`. One mechanism with `WriteStubs`, one row in `/context` (`Earlier reads: 23 stubbed, ~70k tokens saved`), a setting that starts off and is turned on after the eval says it helps.
- **A summary written for code.** A second compaction text (`PromptCatalog`) used when a Working folder is set: the goal, the files changed and why, the commands run and their result, the failing tests by name, the open to-do items, the decisions and what was ruled out, with `path:line` anchors. The trigger stays by percent; 0014's phase 4 (by time) is looked at again with the new numbers.
- **The prefix stays still.** The map, the notes and the tool list are fixed for the session; what changes goes through tools. Checked with the cache numbers of 0014 phase 2.
- **Parallel reads (option).** When a model asks for several read-only calls in one message, they run together (the order of the answers kept). Writes and commands stay in order.

Test: stubbing is a pure function over messages (like `WriteStubs`): kept newest, an edited file, a duplicate range, tool answers never reordered; a long fixture run with and without it, time and result compared.

### Phase 8 · Screens for coding (M)

Mirrors CosmoCLI's design and keys, Ink first for anything generic.

- **A Changes pane** (a docked pane, 0008): files changed this turn and before, each with its diff, revert one, open in the editor (`SystemOpen`), the checkpoint in use.
- **Live output** of a running command in the Trace pane, and the background jobs listed with stop.
- **Status bar slots** (steady, 0004): branch, files changed, last check (`tests ✓ 2m ago` / `✗`), steps used, fence.
- **The question of a command** offers `Always in this project` next to `Yes` and `No` (writes an allow rule), and shows what the rule would be before saving it.
- **Settings → Code**: the project, the checks, the allow rules, the profile's few switches; advanced ones behind a key.
- Chat opens unfocused (Enter to type) as everywhere; the new keys follow the pane-key rule (right key enlarges, left shrinks).

Test: pty + pyte snapshots of each screen, `DesignTest` entries for each new command (`/code`, `/changes`, `/undo`, `/map`), the Guide and Changelog updated.

### Phase 9 · Optional and later (each only when the eval says the earlier phases are not enough)

- **Language intelligence.** Diagnostics after an edit, go to definition, references. First try an **MCP language-server bridge** (0009 is built, so this may need no Arcana code); a native client only if that fails. Cost to weigh: per-language setup and memory next to a loaded model on a 32 GB Mac.
- **Explore sub-agent.** `explore(question)` runs a read-only inner loop with its own context and returns a short answer with `path:line` anchors, so the main context does not fill with reading. Worth it on small windows, costs a prompt read per delegation on slow models; may use a smaller helper model (router, 0013).
- **An OS sandbox.** macOS `sandbox-exec` (deprecated but working) or a container: writes only in the project and temp, network off except localhost. Behind a setting, the honest limit stated next to it.
- **Cascade.** A small model for looking, a larger one for editing, chosen by the router (0013); only when the evidence says the swap price pays.
- **Pictures** (a screenshot of a UI bug through the vision route), **notebooks**, **dependency-aware test selection**: not planned.

## Order, dependencies and what each saves

| Phase | Needs | Main gain (to be measured against the phase 0 baseline) |
|---|---|---|
| 0 eval | 0010, 0015 | a number to judge everything else by |
| 1 edits | none | fewer failed edits and fewer re-reads after an edit |
| 2 running | none | output the model can use; a server it can test; fewer approval questions with 5 |
| 3 verify | 2 (commands) | changes that are checked before the model says "done" |
| 4 seeing | none | fewer rounds to find the right place |
| 5 undo, isolation | 2 (rules) | trust: any run can be undone, the main checkout is not at risk |
| 6 prompts | none (start early) | a coding order and a tool set a small model follows |
| 7 context | **built** | `ReadStubs` (off by default), the summary written for code (`compaction-code`). **Not built:** parallel reads, a `/context` row for the stubs |
| 8 screens | 1 to 5 | the user sees and controls it |
| 9 optional | **in part** | explore sub-agent built. **Not built (decided):** language servers, OS sandbox, cascade |

A useful first release: **0, 1, 6 and the allow rules of 5**. It makes the loop that exists today much more reliable without new machinery; the rest follows by what the eval shows.

## Risks

- **A small local model may not be good enough, whatever the harness does.** Phase 0 shows it early; the router (0013) and the outside-agent option (C) are the answer for those tasks.
- **Speed.** Features that add rounds (the hook after edits, a gate, a map) are kept only if the eval shows they remove more rounds than they add; each has a setting.
- **Safety is best effort.** The shell runs with the user's rights. Approvals, rules, checkpoints and the fence reduce the damage; they do not make a malicious repository safe, and the Guide says so.
- **Too many settings.** Everything is part of one profile with a few visible switches; defaults come from the eval, not from taste.
- **Doing too much at once.** Each phase is releasable alone and measured; phases 8 and 9 are not started until 1 to 7 show where the time still goes.

## Open questions

1. **How is the profile switched on?** Per project (a "Code mode" in the project setting), by `/code` for one chat, or both (recommended: per project, `/code` overrides for the chat; a skill may request it)?
2. **Read before edit** as a rule in the profile (recommended), or only the changed-since-read check?
3. **`apply_patch`**: build it in phase 1 to measure, or wait until the micro cases show a model that needs it?
4. **Login shell** for commands, or take the `PATH` once from it? Either can surprise with a slow profile.
5. **Which languages first?** The extractors, the fixture repositories and the default checks depend on it (TypeScript and Kotlin from the benchmark prompts and the repository itself?).
6. **Repository map in the first prompt** (recommended, frozen for the session) or only on request (`repo_map`)? The first costs prompt tokens on every round read without cache.
7. **`git_commit` by the model**: allowed with confirmation (proposed), or never?
8. **Step budget**: a high default with a question at the limit (proposed), or unlimited with only the guards?
9. **Language servers**: try an MCP bridge first (proposed), or never in this proposal?
10. **Fixture source for the eval**: tasks written by hand (proposed, small and proved), or a subset adapted from an open benchmark's style?

