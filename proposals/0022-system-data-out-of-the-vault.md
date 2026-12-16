# 0022 · Arcana's own files out of the vault, and the work log as core data

**Status:** built (2026-12-16; accepted 2026-12-15 with the owner). All phases are built in one change and the owner's vault is migrated; see *As built* at the end. Builds on [0011](0011-storage-layout.md) (answers its last open question and brings its phase 0 forward) and finishes [0002](0002-work-items-and-provenance.md) phase 5 in a different shape: the log becomes the only truth and the vault gets **no** generated view.

## Problem

Checked on 2026-12-15 in the code and in the owner's vault (`~/Obsidian/Master`).

1. **The vault holds Arcana's working files.** `<vault>/.arcana/` is 13 MB in 1,301 files: `evals/` (attempts 7.4 MB, replay 4.2 MB, traces 0.9 MB, runs, journal, scoring), `work/` (`items.jsonl`, `runs.jsonl`, a leftover `question.jsonl.migrated`), `skills/`, `reference/` and `ARCANA.md`. Obsidian hides the folder, but the vault is a git repository: about half of the last 20 commits are "Commit evals" / "Save evals", one of them 106 files, and the working tree is full of deleted eval runs. Traces hold whole conversations (tool results, note text), so they leave with the vault wherever it is pushed or synced.
2. **Paths are built in many places.** `.arcana/evals` is spelled in `EvalCatalog.FOLDER`, again in `Storage.kt:51` and skipped by hand in `EvalIsolation.kt:82`; `.arcana/work` in `WorkStore.kt:100` and `Provenance.kt:56`; `.arcana/skills` in `EvalRunner.SKILLS_FOLDER` and `Layout`; `ConfigStore.defaultPath().resolveSibling(…)` in `ChatStore`, `UsageStore`, `ToolUsage`, `Events`, `Embeddings`, `ChatSession` (backups), `AppContext` (model profiles), `Traces.kt` (exports) and `Settings.kt` (storage root); `Layout.globalDir()` for skills, memory, MCP logs and pins. The CLI help repeats the vault paths. Moving one area means finding all of them; a forgotten one is invisible (0011, problem 4).
3. **Part of the second brain is parsed out of notes.** The work log (`JsonlEventLog`: append-only, an id per event, unreadable lines skipped, union-merge) is solid, but:
   - research items still have `Research/Research Backlog.md` (35 lines) as their truth: lines are matched by a regex and by their **line number** (`BacklogItem.line`, "valid until the note changes"), and mirrored into the log;
   - a finished report closes its item by **text**: its `question:` (or `backlog:`) property must equal the backlog line;
   - todos and questions live in the log but are also generated into `Tasks/Todos.md` and `Questions/Questions.md`, whose ticked boxes are read back (the one edit channel from Obsidian into the log);
   - a capture with a prefix also leaves a one-line note (`Tasks/todo Add skill obsidian-doctor.md`, `Research/research Arcana sub-agents posibilities.md`, …);
   - links from an item to its notes are vault paths in the events, so a rename in Obsidian breaks them.
   One edit in the wrong format, a reordered line or a changed word and an item is lost, doubled or never closed.
4. **Generated notes crowd the graph.** The work views, the one-line capture notes and the index links between them are a large part of the knot in the owner's graph view.

## Goals and non-goals

Goals:

1. **The vault holds only notes the user reads and writes.** No `.arcana/` folder at all.
2. **Two system folders by default**: a *config* folder for what the user writes (settings, memory, skills, reference notes for the model) and a *data* folder for what Arcana writes (evals, the work log, chats, backups, trash, logs, usage, caches).
3. **The user can point both at one folder** (for example `~/.config/arcana`) and everything works: the names inside never collide.
4. **One class (`ArcanaPaths`) builds every path Arcana writes or reads of its own**, so the next move is one change.
5. **Evals keep working through the move**: the inside of `evals/` stays exactly as it is, only its root changes; saved runs, attempts and replays are not lost.
6. **The work log is core data and the only truth** for todos, questions and research; the model reaches it through tools; a report is tied to its item by an id, never by text or path.

Non-goals:

- **Per-vault data folders.** Almost everything in `evals/` is about models, not the vault (cases run in temporary vaults); chats are already global and that works. Revisit only if a second vault appears (then record the vault on the few vault-bound records, the retrieval suite and work items, rather than adding folder levels).
- **Git for the config folder, and the secrets split.** Later and separately (0011 phases 1 to 3); a config folder must not go into git while `config.json` still holds keys.
- **The full XDG split** (state and cache apart from data, 0011 phase 4). The data folder holds them for now; `ArcanaPaths` makes the split a later change of one class.
- **Generated work notes in the vault.** Items are shown by Arcana (the Brain screen) only.
- **The Obsidian linking cleanup** (`up:` properties, Home links only hubs, graph filters). Separate work, easier after this one removes the generated notes.

## Options

| Option | Trade-off |
|---|---|
| A. **Only git-ignore** `.arcana/evals/*` and `work/` | One minute, stops the git noise; the vault still carries 13 MB of Arcana's files, traces still travel with it, nothing else improves. |
| B. **Move evals and work only**, keep memory, skills and reference in the vault | Smaller move, but two rules ("these in the vault, those outside") and the vault still holds Arcana's files. |
| C. **Everything of Arcana's out of the vault**, config/data split, configurable roots | One rule: the vault is notes, the system folders are Arcana. Global skills and memory already work (`Layout.globalSkills()`, `Layout.globalMemory()`), so most of it is moving files and fixing paths. |
| D. C with **per-vault data folders** (`vaults/<id>/`) | Separates the data of several vaults; the owner has one, and most data is not vault-bound. Overhead now. |

**Decision: C.** For the work log: the log is the only truth, the vault gets no view of it, and the model gets tools (adding is free, changing state asks).

## Target layout

```
<vault>/                                  notes only; no .arcana/
  Thoughts/thought-YYYY-MM-DD.md          plain captured thoughts stay notes (the user's writing)

~/.config/arcana/            CONFIG       what the user writes; small
  config.json  mcp.json  mcp-pins.json
  ARCANA.md                               memory (the global one already exists; the vault's is merged into it)
  skills/<name>/…                         every skill and its scripts
  reference/                              only the reference notes the model or a skill reads (the LLM reference;
                                          report-kit/: rpt.py and the Report Standard, used by the report skills)

~/.local/share/arcana/       DATA         what Arcana writes
  evals/                                  exactly today's <vault>/.arcana/evals: suites (*.json, regressions.json),
                                          tiers, baseline, scoring, runs/, journal/, traces/, attempts/, replay/
  work/                                   items.jsonl, runs.jsonl (the work log and the run record)
  chats/  backups/  trash/  exports/  sessions/
  usage.jsonl  tool-usage.jsonl  events.jsonl  logs/  embeddings/  model-profiles.json
```

**Where the roots come from**, strongest first:

- Config: `ARCANA_CONFIG` (the settings file, as today), else `~/.config/arcana/config.json`. It cannot be a setting, because Arcana needs it to find the settings.
- Data: `ARCANA_DATA`, else the setting *Settings → Storage → Data folder* (`dataFolder` in `config.json`, blank by default), else `~/.local/share/arcana` (`$XDG_DATA_HOME/arcana` when that is set).

Setting the data folder to the config folder is allowed and tested: the config names (`config.json`, `mcp*.json`, `ARCANA.md`, `skills/`, `reference/`) and the data names never overlap. Changing the setting offers to move the files (the same verified move as the migration); Arcana never silently starts with an empty data folder.

## Design

### `ArcanaPaths`

One class, two roots, a named function per area (`evals()`, `evalRuns()`, `work()`, `chats()`, `backups()`, `memory()`, `skills()`, `reference()`, `mcpLogs()`, …). `Layout`, `Storage` (its list is derived from it, so an area cannot be forgotten), the stores, `EvalCatalog`, `EvalIsolation`, the CLI help and Settings read paths only from it. A test fails when a `*.kt` file outside `ArcanaPaths` builds `.arcana/…` or calls `ConfigStore.defaultPath().resolveSibling(…)`.

### Evals

Only `EvalCatalog.userFolder()` changes: it returns `ArcanaPaths.evals()` instead of `<vault>/.arcana/evals`. Runs, journal, traces, attempts, replay, scoring, baseline and tiers already go through it. The other spots: `Storage.kt:51` (derived from `ArcanaPaths`), `EvalIsolation.kt:82` (the snapshot of the real vault no longer needs to skip `.arcana/evals`, because evals are not in the vault), the CLI help, and the jail's protect list, which gets the data root next to `Layout.globalDir()` (it is under the home folder by default and already unreadable from a jailed command, but a data folder on another disk would not be). `EvalRunner.SKILLS_FOLDER` stays: it is the skills folder *inside the temporary vault* of a skill case, a fixture, not the user's skills.

`sweepOld` and the `scoring` marker move with the folder, so a moved store is not swept as an old one. For one release, reading falls back to `<vault>/.arcana/evals` when the new folder has no store and the old one has, and says so on the Evals screen.

### Memory, skills and reference

- **Memory**: `~/.config/arcana/ARCANA.md` already exists and is read first. The vault's `.arcana/ARCANA.md` is merged into it once (the vault part appended under a heading, the user sees the result) and then removed. `memoryPath` keeps working as an override.
- **Skills**: global skills already work, and `use_skill` already gives the model the skill's absolute folder ("run a script with run_command using its full path"). The vault's skills move to `~/.config/arcana/skills/`; the skills folder setting stays as an override (and is how the eval fixtures and an older vault keep working). To fix: skill texts that spell `.arcana/skills/…` or `.arcana/reference/…` (the harness skill, the six report skills through `rpt.py`); scripts find their folder from an `ARCANA_SKILL_DIR` (and `ARCANA_DATA`, `ARCANA_CONFIG_DIR`) variable that `run_command` sets when a skill is running, not from a path in the text. To check in phase 3: `read_note` on a file of a global skill (`Skills.load` says "read a note with read_note"), which today may refuse a path outside the vault.
- **Reference**: only what a model or a skill reads moves (`Arcana LLM Reference.md`, named in `ARCANA.md`; `Arcana Reference Documentation.md`, named by the harness skill; the report kit). Notes nothing reads (`Arcana Distribution and Setup.md`) are removed; the facts are in `docs/`.

### Tools

- `vault_info` keeps its name and gains the system folders (config, data, evals, work, the global skills folder), so a model that needs an absolute path still has one call.
- `eval_results` (read only, already exists) gains a `trace` action (the trace of one failed case), so the harness skill reads runs, failures, attempts and traces through the tool and needs no path; `harness.py` keeps only the grouping.
- `list_work` / `update_work` (exist today, used by obsidian-doctor) become the model's way to the work log: **adding** an item, a note to it or a link is free (an append to an append-only log; nothing is overwritten); **changing state** (close, abandon, reopen, retype, merge) asks the user, as every other change does.

### The work log as core data

1. The log (`items.jsonl`) and the run record (`runs.jsonl`) live in the data folder.
2. **Every kind lives in the log first**, research too: a capture with a prefix (`todo:`, `question:`, `research:`, `? `) appends an event and writes nothing in the vault. A plain thought stays a line in the daily thought note, as today.
3. **No view in the vault.** `WorkNotes` stops writing `Tasks/Todos.md` and `Questions/Questions.md`; the read-back of ticked boxes goes; `ResearchBacklog` becomes an import used by the migration only. The Brain screen shows and changes items.
4. **A report is tied to its item by id.** A skill started for an item (Brain → research) is told the item id and writes `work_item: <id>` in the report's properties; Arcana closes the item when a report with that id is done. Text matching on `question:` is used once, by the migration, for the reports that exist. Answer notes of questions get the same property.
5. **Other links** (source, draft) stay paths; on start `WorkCheck` (which already compares the log with the vault) finds a note whose path is gone by its `work_item` property or by its name and appends a relink event, or lists it for the user when it cannot tell.
6. Durability: an `fsync` after an append, and a copy of the log in `backups/` once a day (cheap: the whole log is small).

### Migration

`arcana --migrate --plan` prints what would move; `arcana --migrate` (and a one-time offer at start) does it. Per file: copy, read back and compare, then remove the old one; a marker per step makes a second run do nothing; an interrupted run continues. Never while an eval run or a chat run is going.

- `<vault>/.arcana/evals/` → `<data>/evals/`, `work/` → `<data>/work/` (the `question.jsonl.migrated` leftover is dropped after the import it records is verified).
- `<vault>/.arcana/skills/`, `reference/` (only what is read), `ARCANA.md` → the config folder (memory merged), skill texts rewritten where they spell the old paths (as `Layout.migrate` already does for `Skills/`).
- Chats, backups, trash, exports, sessions, usage, events, logs, embeddings and model profiles move from the config folder to the data folder (when the two differ).
- Work notes: every line of `Research/Research Backlog.md`, every item in `Tasks/` and `Questions/` and every one-line capture note (`todo …`, `research …` in `Tasks/` and `Research/`) is imported (already-known items are matched by id and alias, not doubled); the counts are compared; then those notes go to the vault's `.trash` (recoverable). Notes that link to them are listed. Answer notes and reports stay: they are the user's knowledge; they get `work_item:`.
- At the end `<vault>/.arcana/` is empty and removed, and a `.gitignore` line in the vault is suggested for a stray one.

## Phases

Each phase is releasable on its own; each updates `docs/data-and-config.md`, `docs/distribution.md`, the Guide, the Changelog, the CLI help, and the vault's or config's reference notes, as for any change.

0. **`ArcanaPaths`, no behaviour change.** Every path through it, the current layout reproduced exactly (data root = config folder, vault paths unchanged). *Test:* every store resolves through it; the guard test on path literals; `./gradlew test` green with no other change.
1. **Configurable data root.** `ARCANA_DATA` and the `dataFolder` setting (blank still means "the config folder" in this phase); `vault_info` lists the system folders; `run_command` sets `ARCANA_SKILL_DIR`, `ARCANA_DATA`, `ARCANA_CONFIG_DIR` while a skill runs. *Test:* data root = config root and data root elsewhere both run the store tests; a skill script sees the variables.
2. **Evals out of the vault.** `EvalCatalog.userFolder()` → `<data>/evals`, the fallback read, the migration of `evals/`, `eval_results trace`, the harness skill on the tool. *Test:* a fixture vault with saved runs, attempts and replays migrates and the Evals screen data (runs, compare, regrade, replay hit) is identical before and after; an interrupted migration resumes; after the move, `arcana --eval basic` saves into the new folder and nothing appears in the vault.
3. **Memory, skills and reference out of the vault.** Moves, the memory merge, the skill text rewrite, `read_note` on global skill files. *Test:* `SetupAndSkillsTest` with skills only in the global folder; every shipped skill and the owner's skills load and run their scripts; skill eval cases still use their fixture folder.
4. **The work log as core data.** Data-folder log, captures to the log, no work notes, `work_item:` ids, relink on start, the tool rules, the import of the old notes. *Test:* a golden import of a copy of the real backlog, `Tasks/` and `Questions/` (every item once, states kept, reports linked); a renamed report still closes its item; a capture writes no file in the vault; adding through `update_work` does not ask, closing does.
5. **The default data folder becomes `~/.local/share/arcana`**, and the rest of Arcana's files move there (chats, backups, …). *Test:* migration of a full old layout; both roots pointed at one folder work; `ARCANA_CONFIG` alone keeps today's single-folder behaviour for existing scripts.

## Risks

- **An eval store lost or swept in the move.** Copy-verify-remove, the scoring marker moved with it, the fallback read for one release, and a dry run first. The owner's runs are hours of model time: the migration refuses to remove the old folder until the new one reads back the same runs.
- **Skills that spell old paths.** The rewrite covers the known spellings; `use_skill` already gives the absolute folder, and the variables make the scripts independent of where the folder is.
- **Losing the Obsidian side of the work log** (editing the backlog or ticking a todo in Obsidian). Accepted by the owner for reliability; the Brain screen and the tools replace it.
- **Backups.** The data folder is not in the vault's git any more; Time Machine (or the user's own backup) must cover `~/.local/share/arcana`. The Storage screen says so.

## Open questions

- Should the daily log backup of the work log also go to the config folder, so a later git of that folder keeps it? (Decide with the secrets split.)
- The full XDG split of state and cache (0011 phase 4): wanted later, or is one data folder enough?

## As built (2026-12-16)

- **One change, not five releases.** Phases 0–5 were built together on the branch `storage-0022`; the legacy fallbacks (`ArcanaPaths.dataDir`, `evals`, `work`, `Layout.defaultMemory`, `skillsDir`) keep an unmigrated install working, so the phasing was not needed for safety.
- **The user-vault rule.** Only the vault chosen in Settings uses the data folder and the settings folder's memory and skills (`ArcanaPaths.isUserVault`); any other vault (a test's, an eval's copy) keeps `.arcana/`. This came out of the first test run, which wrote starter skills and a memory file into the real `~/.config/arcana`: tests must never resolve to the user's folders, and `arcana --migrate` uses only the folders of the settings file it was given (`ArcanaPaths.intendedDataDirFor`).
- **Report kit** is `reference/report-kit/`, not `skills/_shared/` (it was already a reference folder; no skill text had to change for it beyond the path rewrite).
- **Variables:** `ARCANA_VAULT` was added to the list (the owner's scripts found the vault from their own place); `ARCANA_SKILL_DIR` was not built (`use_skill` already gives the folder, and `ARCANA_SKILLS` names the skills folder).
- **The model's work tools:** `add_work` (new, `appendOnly`: runs without asking: add an item, or link a note and stamp `work_item`) and `update_work` (close, reopen: always asks). Retype and merge stay on the Brain screen.
- **The import** (`DataMove.importWork`) also checks that every line of the backlog and of the generated notes is in the log before the notes go to the trash; a line it cannot find stops the trashing and is reported. One-line capture notes (`Tasks/todo …md`: only `created:` and one `todo: …` line) are imported and trashed too.
- **Reference notes:** `Arcana Reference Documentation.md` and `Arcana Distribution and Setup.md` were information only (no skill, rule or code read them) and were deleted; the repository's `docs/` hold that content.
- **Eval drift:** the tool cheat sheet's example text and the skills prompt's wording changed (`ToolDefinitions`, `PromptCatalog`), and `add_work` is a new tool, so `HarnessPrint` differs: runs before and after are under different harnesses.

### Follow-up: templates (2026-12-16)

The Templates screen's prompt templates were still notes in the vault's `Prompts/` folder (chosen before this proposal, "so Obsidian edits them too"). They are Arcana's own files, so they follow the rule of this proposal: `~/.config/arcana/templates` (`ArcanaPaths.templates`; the name is *templates*, not *prompts*, because a prompt can be anything and these are Arcana's run templates). `PromptTemplates` works on a folder (`dir`: the user's vault uses the config folder, an older vault's `Prompts/` until `arcana --migrate`, any other vault its own `Prompts/`); the screen reads, saves and trashes the files itself (trash: `<data>/trash/templates`). `DataMove` moves `Prompts/` file by file and drops the vault-only `up:` property (proposal 0023) of each template. A template's `notes:` still name vault notes, attached when it runs.

