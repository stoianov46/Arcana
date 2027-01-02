# 0024 · Tool families: grouped tools, command groups and system tools

**Status:** accepted (2026-12-16, with the owner; see *Decisions*). Builds on the removed proposal 0006 (task-based tool sets; its open points are at the end) and
[0016](0016-coding-harness.md) (the coding harness: its "coding tool set of about ten tools" needs exactly this mechanism). Answers four items of the work log:
"Create agents or specific tools like Python(), Bash()" (2026-12-11), "add Monitor() tool for tasks like Monitor(gradlew build and tests)" (2026-12-15),
"Check that dynamic tools can drop cache" (2026-12-10) and "Create tool `get vault path`" (2026-11-17, already done: `vault_info`).

## Problem

Checked on 2026-12-16 in the code on `develop`.

1. **One flat list.** The toolbox has 45 `ToolSpec`s (`VaultTools` 16, `FileTools` 10, `ShellTools` 7, `WebTools` 3, `ClockTools` 3, `Tools` 3, `EvalTools`,
   `PatchTools`, `SymbolTools` 1 each) and the chat adds 9 of its own (`ask_user`, `todo`, `consult`, `request_mode`, `request_access`, `turn_on_tools`, `explore`,
   `chat_stats`, `chat_stats_json`), plus every MCP tool. The only structure is the risk class `ToolRisk { Read, Write, Shell, Web, Outside }`, which says how a call is
   approved, not what it is for. A chat is offered all of it that is switched on: in a research chat with qwen4 the tool definitions took **about 10.3k tokens** of a
   43k context (the Chat's context panel, 2026-12-16), resent and re-read every round.
2. **One shell for every kind of work.** Git has typed tools (`git_status`, `git_log`, `git_diff`, `git_commit`), but everything else goes through `run_command`:
   Python scripts of skills, `./gradlew build`, tests, `npm`, and also `git push`, which `git_*` was meant to make unnecessary. What a command may do is guessed from
   its text by `ShellPolicy`: a blocked list (`sudo`, disks, secrets, `curl | sh`, `rm -r /`), an always-ask list (one regular expression of about 40 alternatives:
   `git push|pull|reset…`, installs, `rm`, publish…), a safe list and the user's allow rules. It works, but every new case is another alternative in a regex, and the
   approval dialog can only say "Run this command?".
3. **Long runs are blind.** `run_command background: true` with `job_output` / `job_stop` exists, but to wait for "the build finished" the model must poll
   `job_output` and read the whole log each time; a Gradle build prints thousands of lines.
4. **Arcana's own data is half reachable.** Evals have a rich tool (`eval_results`, 13 actions) and the vault has `vault_info` and `vault_health`, the work log has
   `list_work` / `add_work` / `update_work`. But **chat traces** are read only by the `analyze-chat-traces` skill's Python script (`traces.py`, through
   `run_command`), **usage and tool statistics** (`usage.jsonl`, `tool-usage.jsonl`, the Usage screen) and **events** (`events.jsonl`) have no tool at all, and
   `chat_stats` / `chat_stats_json` are two tools for one thing (0006 noted the overlap).
5. **Changing the list costs a re-read** (the work-log question). The tool definitions are part of the prompt the model reads before the conversation. Ollama reuses a
   prompt only from its start up to the first difference, so offering a different set mid-chat makes the model read the whole conversation again (the "reading the
   conversation again… 27s" line). To be measured in phase 0, but it decides the design: **the set may change rarely, never every round.**

## Goals and non-goals

- Tools grouped by what they are for, each group with its own approval rules, its own short prompt note, and a clear rule for when it is offered.
- Fewer tools and fewer tokens per chat, without taking away a tool the task needs; the user sees which groups are on and can widen them.
- Commands grouped by what they do (read, python, build, git, install, files, blocked), each group with one clear approval, instead of one long guessed list.
- Watching a long run without reading its whole output.
- Every kind of Arcana's own data readable by one tool each.
- Not: a model choosing tools for another model (no extra call per message, as 0006 says); not a second tool loop (0007, 0016); not a plugin system.

## The design

### 1. Families

A **family** is a named group of tools with one entry in a table (`ToolFamilies.kt` in core):

| Family | Tools | Offered when | Approval |
|---|---|---|---|
| `vault` | `read_note`, `search_vault`, `semantic_search`, `list_notes`, `create_note`, `append_to_note`, `set_properties`, `add_tags`, `list_tags`, `move_path`, `delete_path` | a vault is open | the mode; move and delete always ask |
| `files` | `read_file`, `list_dir`, `find_files`, `grep_files`, `find_symbol`, `write_file`, `edit_file`, `apply_patch` | a working folder is set | the mode; the fence of 0014 |
| `git` | `git_status`, `git_log`, `git_diff`, `git_commit` (as now) | the working folder is a git repository | read free; commit by the mode; other git commands go through the shell's `git` group |
| `run` | `run_command` with its **command groups** (see 2), `run_tests` | a working folder is set and *Shell commands* is on, or a skill names it | per command group |
| `jobs` | `job_output`, `job_stop`, **new** `job_watch` (jobs start with `run_command background: true`) | with `run` | as the command that started it |
| `web` | `web_search`, `fetch_url`, `http_request` | switched on | as now (Ask after web: a query or an outside tool) |
| `travel` | `search_flights`, `flight_calendar` (**built** 2027-01-02 as a group: `/tools-travel`, *Settings → Tools → Travel tools*) | with `web`, unless switched off | as `web_search` |
| `system` | `eval_results`, **new** `traces`, **new** `usage`, `chat_stats` (with `format`), `vault_info`, `vault_health`, `work` (merges `list_work` / `add_work` / `update_work`) | always (read only), or a skill names it | read free; `work` changes by the mode |
| `assistant` | `ask_user`, `todo`, `remember`, `use_skill`, `consult`, `current_time`, `wait` | always | as now |
| `outside` | each MCP server is a family of its own | per server, as now | as now |

Each family carries: its tools, an `offeredWhen` rule (from facts known at the start of the chat: vault open, working folder, git repository, settings, the attached
skill), its approval defaults, and a prompt note of one to three lines that is added only when the family is offered (the note that tells the model how the family is
used, instead of one long general tools note).

### 2. One shell with command groups (not a tool per language)

How Claude Code does it, checked as the reference (2026-12-16): **one** shell tool (`Bash`); dedicated tools only where a structured answer pays
(read, edit, write, glob, grep, and a monitor for background runs); **no** Python, Git or Gradle tool. What a command may do is decided by **permission rules on the
command**, in three lists: `allow`, `ask`, `deny`, each rule a command prefix (`Bash(./gradlew test:*)`, `Bash(git push:*)`, `Bash(npm run *)`). The system prompt
tells the model to prefer the dedicated tools over the shell for files. The reason is the one of 0006: each extra tool costs tokens on every request and is one more
name a small model can pick wrongly, while a rule costs nothing.

So Arcana keeps **one** `run_command` and groups the commands, not the tools. A **command group** is a named set of command prefixes with one approval each:

| Group | Commands | In Auto mode |
|---|---|---|
| `read` | `ls`, `cat`, `rg`, `git status / log / diff`, `pwd`, `which`… (today's `isSafe`) | runs |
| `python` | `python3 <file>`; a skill's or the report kit's script | runs (inline `python3 -c` asks) |
| `build` | `./gradlew build / test / check / assemble / installDist`, `npm test / run`, `pytest`, `make`, `cargo build / test`, `go test` | runs |
| `git` | `git add / commit / switch / stash` | runs; `push`, `pull`, `reset`, `merge`, `rebase`, `branch -D` ask |
| `install` | `brew`, `pip install`, `npm install`, `gradle publish`… | asks |
| `files` | `rm`, `mv`, `chmod -R`, `chown` | asks (as delete and move in the vault) |
| `blocked` | `sudo`, disks, secrets, `curl | sh`, `rm -r /`… (today's `BLOCKED`) | never runs |
| anything else | | follows the mode |

The groups replace the long `ALWAYS_ASK` regular expression with a table (`CommandGroups.kt`) that is shown in Settings and can be extended by the user (their
allow rules become their own rows). The approval dialog names the group and the action ("Build: `./gradlew test`?", "Git push to origin?"). The tool's answer when it
refuses names the right tool: `cat note.md` in the vault → "use read_note"; `grep -r` → "use grep_files".

Two dedicated tools are kept because their answer is structured, as Claude Code's monitor is:

- `run_tests()`: the project's test command found by 0016 (`gradlew test`, `pytest`, `npm test`…), with the "smart cut" of failures (only the failed tests and their
  first stack lines).
- `job_watch` (3).

Dropped from the first draft: `python`, `gradle`, `npm` and `bash(script)` as separate tools, and `git_push` / `git_branch` (the `git` group covers them).

### 3. `job_watch` (the Monitor of the work log)

`job_watch(id, until, seconds)` waits until a line matches `until` (`BUILD SUCCESSFUL|BUILD FAILED|FAILURE:`) or the job ends or `seconds` pass, and returns only
the matching lines, the last few lines and the exit state, not the log. A command started with `background: true` returns a job id, so "build and tell me when it is
done" is `run_command(./gradlew build, background: true)` then `job_watch(id, until: "BUILD (SUCCESSFUL|FAILED)")`. The status bar shows the watched job.

### 4. System tools

All read-only and offered always (they are small), with one `action` argument like `eval_results`:

- `traces(action: list | turns | slow | loops | errors, chat?)`: the turn traces of a chat (default the current one), in core instead of the skill's script; the
  `analyze-chat-traces` skill then calls the tool, and its `traces.py` is retired.
- `usage(action: models | tools | days, since?)`: tokens, time and cost per model; each tool's calls, ok %, errors, denied per model (the Usage screen's data).
- `chat_stats(format: text | json)`: one tool instead of two.
- `work(action: list | add | update, …)`: one tool instead of three, offered to every chat (not only to obsidian-doctor), so "what is on my todo list" works anywhere.
- `vault_info`, `vault_health` and `eval_results` as they are.

### 5. When the set is chosen

Once, at the start of a chat, from the facts above; shown in the status bar (`tools: vault · files · git · run · system`). It changes only by an explicit step that
the user sees: `turn_on_tools` with a family name (the model asks), a skill that names families, or the user's toggle in the Chat (a key that shows the families
with check boxes for this chat). A change is announced in the chat ("Tools: + run"), because it costs one re-read. A skill names what it needs in its properties:
`tools: [vault, web, system]` (0006 option 2, at the family level, so a skill does not list single tools). The Oracul's tool agent uses the same table and gets
`vault`, `web` and `system`.

### 6. Settings → Tools, rebuilt around the families

Today the group has 6 sections and 22 rows, and **the approval of one kind of call is spread over several rows**: *Mode*, *Read without asking*, *Run commands
without asking*, *Search and fetch without asking*, *Ask after web*, plus the on/off switches *Tools in Chat*, *Shell commands*, *Web pages*, *MCP tools*. To know
whether an Auto chat may run `./gradlew test` after a web search, a user has to combine four of them.

The new layout has two parts and about 8 rows on the first screen:

**Families**: one row per family, `vault   on   11 tools · 2.1k tokens`. Values: *on*, *by rule* (offered when its rule says, the default), *off*. Enter
opens the family: its tools (each can be switched off), its own settings (web: search backend, address, keys; run: working folder, allowed folders, the command
groups; outside: the MCP servers; skills: the folder), and its approval.

**Approval**: one place for every "ask or not".
- *Mode*: Ask, Auto, Plan, for every family (writes are free in Auto, as decided on 2026-12-16).
- *Always ask*: the list of what asks even in Auto, shown as one list: delete, move, the `git` group's push/pull/reset, the `install` and `files` command groups,
  outside tools. A row per item, each can be moved to *runs in Auto* or *never*.
- *Never*: the blocked list (read-only view of the built-in part, the user can add).
- *Ask after web*: as now.
- Per family, an override: *follow the mode* (default), *always ask*, *never ask*. This replaces *Read without asking*, *Run commands without asking* and *Search
  and fetch without asking* (they become the overrides of `files`/`vault` reads, `run` and `web`; the migration keeps each user's current behaviour).

*Steps*, *Tool output* and *Skills* stay as they are, in a section *Loop* below. The Chat's status bar keeps the signals of today (red ▶ auto-run, orange ↗
auto-search) but reads them from the overrides.

## Phases

0. **Measure.** (a) The cache: one chat, the same message, with the tool set changed between two rounds vs unchanged; read `prompt_eval_count` and the time.
   (b) The baseline of 0006: a tool-choice eval (about 20 prompts with the expected tool) per installed model, and the tokens of the definitions per family.
1. **Families as a table, nothing else changes.** `ToolFamilies.kt`, every tool in exactly one family (a test checks), the set chosen at the start of the chat from
   `offeredWhen`, the status-bar slot, the per-family prompt notes replacing the general tools note. Measure against phase 0.
2. **System tools.** `traces`, `usage`, `chat_stats(format)`, `work(action)`; the trace skill moved onto `traces`; old names answered with the new one for a release.
3. **Command groups.** `CommandGroups.kt` replacing `ALWAYS_ASK`, the dialog naming the group, `run_command` pointing to dedicated tools; `run_tests`.
4. **`job_watch`.**
5. **Settings → Tools rebuilt** (6) with the migration of the old switches, and the family toggle in the Chat.
6. **Skill-declared families** (`tools:` in a skill's properties) and the eval: does a smaller set change the tool-choice score and the tokens per run?

## Measures of success

- Tokens of tool definitions per request in a research chat: from about 10.3k to under 5k.
- Tool-choice eval: no model worse, small models better (unknown tools and malformed calls down on Usage → Tools → *By model*).
- No `run_command` call in the evals or in a week of chats for something a dedicated tool covers (`cat` a note, `grep -r`).
- A Gradle build watched to its end with under 1k tokens of output in the context.

## Risks

- **A missing tool.** A task needs a family that was not offered: the model must be able to ask (`turn_on_tools` with a family name), and the cost is one re-read.
- **A command group too wide.** `build` running in Auto means a project's own build script runs; that is the same trust as today's Auto with *Run commands
  without asking*, and the fence of 0014 still limits the folders.
- **The settings migration.** Three switches become overrides; a test checks every old combination maps to the same behaviour.

## Decisions (2026-12-16, with the owner)

1. Families are chosen **by rule, plus a toggle in the Chat**.
2. The shell is offered as now: only when *Shell commands* is on (now the `run` family's switch); in a chat with a working folder it is *by rule*.
3. **No typed runner per language.** Following Claude Code: one shell, commands grouped by rules with allow / ask / never, dedicated tools only where the answer is
   structured (`run_tests`, `job_watch`). No `bash(script)`.
4. The system tools are offered in every chat; and **Settings → Tools is rebuilt** around the families with one Approval section (6).
5. The Oracul's tool agent uses the same families (`vault`, `web`, `system`).

## Carried over from 0006 (task-based tool sets, removed)

- **Baseline for phase 0:** about 20 prompts with the expected tool and arguments, run against the installed models; Usage → Tools → *By model* counts unknown and malformed calls.
- **Short descriptions for small models:** a one-sentence description under a size, the long one above it, measured against the baseline. Open: where "small" starts (parameters, or the measured success rate).
- **Merged overlaps**, only if the numbers leave a gap: one search tool with a scope (notes, files, meaning), `cat` folded into `read_file`. Skills that name old tools need the migration.
- Not wanted: a model deciding which tools another model gets (an extra call per message).
- The tools of a skill's completion gate (`requires:`) are always offered.
