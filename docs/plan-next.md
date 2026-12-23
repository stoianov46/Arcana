# Plan: next TODOs (draft for decision)

Status: **proposal**. Nothing here is built except the pipeline option below. The numbers `N3`–`N11` are the numbers of the new TODO list;
`N` keeps them apart from the old numbers in [roadmap.md](roadmap.md) (which has its own #9 and #11). When a task is agreed it moves to the
roadmap table.

Facts below that come from reading the code are marked *(checked)*. Everything else is an estimate or an assumption.

## Already done in this round

| What | Where |
|---|---|
| **Roles apply to → Every message**: the planner, worker and reviewer of the role table run for every message, not only skills. A message under 60 characters gets no plan. Default stays *Skills only*. | Settings → Helpers; `rolesScope`; `ChatSession.applyRoles(null)`; test in `OraculTest` |

## Decisions made

| # | Decision |
|---|---|
| Orchestration | **One flow core**: roles + an optional router (selector) + an optional controller loop, built once. N9 (judge), N10 (selector, controller, presets) and N5 (`goal`) become configurations of it, not separate builds. `oracul.md`'s "a global orchestration layer was not needed" is revisited when it lands. |
| N7 | `Esc` opens the confirm dialog (Enter = cancel the reply, `Esc` = dismiss). The double-`Esc` timer goes. |
| N9 | The judge gives an advisory **verdict on each automatic opinion** (one extra run per opinion), as a stage of the flow. |
| N4 | **Postponed.** Local Ollama stays the priority; the question stays open for later. When it comes back, cloud models are one more backend a role can point to. |
| N6 | An unknown note path is **always refused** (no guessing). A one-off cleanup command lists duplicates and entries with missing paths and **asks before changing** anything. |
| N3 | Artifacts are **files and notes written or edited** by the tools, counted per session. |
| N5 | `/goal <condition>` is a **chat command, as in Claude Code**: it sets a condition, Arcana keeps working after each turn until a check says it is met, then stops with a short note; `/goal` shows it, `/goal clear` removes it. A hard limit on automatic turns and Cancel always stop it. Built on the flow core's controller loop. |

| N8 | All the suggested Library options: default tab (`All`), list/content width split, default sort order, note previews, tag counts. |
| N11 | The **main chat** sends everything until the context limit, then compacts; no fixed message count. See N11 below. |
| N10 | Reworked: five small building blocks (stage, sequence, router, loop, check) as in other agents. The five-stage flow is one preset, not the design. See N10 below. |

One open question: N10, fixed sequence first or delegation from the start.

## Summary and suggested order

| Order | # | Task | Size | Risk | Needs your decision |
|---|---|---|---|---|---|
| 1 | N7 | Confirm dialog for cancelling a job instead of double `Esc` | S | low | which key opens it |
| 2 | N9 | Judge reviews every automatic opinion | S | low | which of the two options |
| 3 | N8 | Library: default tab `All`, a Library settings page | S–M | low | the list of options |
| 4 | N6 | Memory: no duplicates, no missing paths | M | medium | strictness |
| 5 | N3 | Indicator of generated artifacts in Chat | M | low | what counts as "generated" |
| 6 | N11 | Oracul context: look and defaults | S | low | what you want to see |
| 7 | N10 | Predefined oraculs, controller and selector models | L | medium | a concrete example |
| 8 | N5 | `goal` concept like Claude Code | L | medium | semantics |
| 9 | N4 | ChatGPT and Gemini support | XL | high | policy change |

Size: S under half a day, M about a day, L several days, XL a week or more (rough guesses).

---

## N7. Confirm dialog for cancelling a job

**Status: done.** Built as `ChatMode.ConfirmCancel` (Enter or `y` cancels, any other key keeps going; the reply keeps streaming while it is open) and the setting `confirmCancel`. Checked by driving the real app in a pty against a fake Ollama; there is no unit test, because the Chat screen is a composable with no key-level test harness.

**Problem.** Roadmap #9 made `Esc` twice cancel a reply. You use `Esc` a lot in the terminal, so a double press cancels by accident.

**Proposal.**
- `Esc` while a reply runs does nothing destructive. It opens a small dialog: *Cancel this reply? Enter = yes, Esc = no*.
- The same dialog guards cancelling the Oracul, comparison and takeover (`ChatSession.cancelOracul`).
- Add a setting *Confirm before cancelling* (on by default) so the old quick behaviour is available.
- Remove the double-`Esc` timer logic and its hint text.

**Open questions.** Is `Esc` the right opener, or do you want another key (for example `Ctrl+C`) so `Esc` never touches a running reply?

**Where.** `ChatSession` (cancel path), `Chat.kt` (dialog, hints), `Settings.kt`, `docs/functionality.md`, key lists in the Guide, roadmap #9 note.

**Tests.** `Esc` opens the dialog and does not cancel; `Enter` cancels; `Esc` again dismisses; the setting off restores a single press.

## N9. The judge ran once

**What happened** *(checked)*. The judge is only used by `/compare` and by automatic opinions when *Judge automatically* (`oraculJudgeAuto`) is on, and that is **off by default**. Your usage shows 92 Oracul calls (single opinions) and 1 judge call (one `/compare`). So arcana worked as designed; the design does not match what you expect.

**Two options.**
1. **Turn on *Judge automatically*.** Zero code. Each automatic opinion becomes a comparison: the Oracul answers the question too and the judge compares it with the chat model's answer. Three model runs per opinion, slow.
2. **Judge reviews the opinion (recommended).** After an opinion, the judge reads the question, the answer and the opinion and says whether the opinion is right (a verdict line under the opinion block). It runs once per opinion, with the judge model, and is recorded as `Judge` usage. Cheaper than a full comparison and it checks the Oracul, which is what you described.

**Open questions.** Option 2 for every opinion, or only the automatic ones? Does the judge's verdict stay advisory (shown, never applied)? I would keep it advisory, as the Oracul docs require.

**Where.** `Oracul` (new `verdictRequest`), `ChatSession.secondOpinion`, `oracul.md`, Usage panel text.

**Tests.** The fake Ollama gets one more asked model per opinion; usage under `Judge`; a failing judge never breaks the chat.

## N8. Library: default tab and settings

**Status: done.** The "default tab Tags" was a bug, not a default: the Library kept the filter a Brain link had set, so after one such link every sidebar visit opened on it. Now the link names its view once and the sidebar opens on *Settings → Library → Opens on* (All).

**Proposal.**
- The default tab is **All** instead of **Tags**.
- A *Library* group in Settings with options such as: default tab, list/content width split (now fixed 30 % / 70 %, roadmap #33), default sort order, show note previews, show the tag count.

**Decided.** All of them.

**Where.** Library screen, `Settings.kt` (new `Group.Library`), `AppConfig`, `docs/functionality.md`, `docs/data-and-config.md`.

**Tests.** Defaults; the width setting changes the split; invalid values fall back to the default.

## N6. Memory: duplicates and missing paths

**Status: done.** The check is on `remember` (the tool), and `/memory check` for what is already in the file. A line is refused only when it *names* a note that does not exist; there is no way to tell that a plain sentence "should" have carried a path.

**Problem.** The memory file collects entries that repeat, and some lack the file path that is later used as the note path in the vault.

**Proposal.**
- On write, normalise the entry (trim, collapse spaces, case-insensitive compare) and skip or merge it when an equal or near-equal entry exists.
- An entry that refers to a note must carry a path that exists in the vault; otherwise the write is refused with a message the model can act on, or the path is looked up by title when there is exactly one match.
- A one-off cleanup command that lists duplicates and entries with missing paths and asks before changing anything.

**Open questions.** Refuse or repair? I would refuse when the path is unknown and repair only when the title matches exactly one note. Should the cleanup command exist, or only the check on write?

**Where.** Memory code in `core` (I have not read it yet), the memory tool, `docs/data-and-config.md`.

**Tests.** Duplicate added twice gives one entry; missing path refused; one match repaired; two matches refused.

## N3. Indicator of generated artifacts

**Status: done** (per chat, in memory; files and notes written or edited by tools, as decided).

**Proposal.** A compact strip or a counter in the Chat status bar: *N files written · M notes created · K edits*, built from what the tools actually did in this session. A key (or `/artifacts`) opens a list: path, what happened, in which message. Selecting one opens it in the Library or shows the diff.

**Open questions.** What counts as generated: files and notes only, or also command outputs and saved comparisons? Per session or per chat?

**Where.** Tool-result hooks in `ChatSession` (the tool loop already records a `ToolUseRecord`), a new small model class, `Chat.kt`.

**Tests.** A write and an edit show up once each; a denied change shows nothing; the list survives a chat reload only if you want it to.

## N11. Context: send everything, compact at the limit

**Status: done.** `chatHistory` and `oraculContextMessages` default to 0 = everything (Oracul background capped at 30,000 characters). Decided in the follow-up questions: compact at 80 %; keep the latest turns that fit in 30 % of the window (`compactKeepPercent`); the chat model writes the summary; a context window larger than the model supports gets a warning (Settings and status bar), not a silent change. "Quiz mode" was an instruction to me to ask you clarifying questions, not a feature, so nothing was built for it.

**What is wrong** *(checked)*. The main chat sends only the latest `chatHistory` messages (default **20**, Settings → Console → *Chat history*, `Prompts.window`). Older messages are silently dropped from the request even when the model's window has plenty of room. The Oracul, judge and planner have their own cap (6 messages × 1500 characters, `oraculContextMessages` / `oraculContextChars`).

**Decision.** Send the whole chat until the context limit is near, then compact the older part. Arcana already has the second half: `autoCompactDue` compacts at `autoCompactPercent` (default 80 %) of the window.

**Proposal.**
- `chatHistory` default becomes **0 = everything** (compaction keeps it within the window); a number stays available for people who want a hard cap. The current turn is always sent whole, as today.
- The Oracul, judge and planner get the same rule: the whole chat (shortened in the middle per message only when it alone would not fit), instead of 6 × 1500. The two settings stay as optional caps, default off.
- The Settings rows say what they limit and show the real size sent.
- Risk: a long chat makes every request slower on a local model, and the first request after a change re-reads the whole prompt. Auto-compact at 80 % limits it; the percent stays adjustable.

**Where.** `Prompts.window`, `AppConfig` defaults, `Oracul.background`, `Settings.kt`, `docs/functionality.md`, `docs/data-and-config.md`, the Guide, `oracul.md`.

**Tests.** A 60-message chat is sent whole with the default; a set cap still cuts; the current turn survives a cap; the Oracul sees the whole chat; auto-compact still triggers at the percent.

## N10. Orchestration: the flow core (reworked to industry practice)

**Status: steps 1–5 done, including the command-based check.** 1 `Flow`, the analyst and the *Careful* preset; 2 the controller, the redo loop and the objective check command; 3 `/flow`, stage names in the reply line, `⇉` in the status bars; 4 the judge verdict (N9) and `/goal` (N5); 5 the rule-based router. **Step 6, stages as callable tools (the `consult` tool, Settings → Flow → *Specialists as tools*), is built too.** Nothing here has been measured on real models yet: how much a flow or a specialist improves answers is not known.

**Correction.** The first draft of this section turned your example (analyse prompt → plan → execute → analyse result → control) into one fixed five-stage pipeline with gating rules. That was my invention. Your list is **one possible flow**, not the design. The design is a small set of building blocks that can express that flow and others, as other agents do.

**What other agents do** (general knowledge, not a current survey; to be checked before building):
- **A single agent loop is the default.** Claude Code is one main model in a tool loop. Anthropic's own guidance on agents is to start with the simplest thing and add workflow structure only where it measurably helps.
- **Specialists are subagents.** The main loop hands a task to a subagent that has its **own model, own prompt, own tool set and own context**, and gets back only a short result. Claude Code ships ones for exploring and planning, and users define their own; the exploring one is typically a small fast model.
- **Plan mode.** Plan first, read-only, then the user approves, then execute.
- **Verification is grounded.** The strongest check is an objective one (tests pass, the file exists, a command succeeds), run by a hook or a goal condition, not only a second model's opinion.
- **Google's agent framework (ADK) and Gemini CLI** use the same few parts: a *sequential* agent (steps in order), a *parallel* agent, a *loop* agent (repeat until a condition or a limit), and a coordinator that routes to sub-agents. Anthropic names the same patterns: prompt chaining, routing, parallelization, orchestrator–workers, evaluator–optimizer.

**So the core is five small blocks, not one pipeline.**

| Block | Meaning | Already in Arcana |
|---|---|---|
| **Stage** | one role with its own model, server, prompt, tools on/off and context rule | roles: planner, worker, reviewer; the Oracul; the judge |
| **Sequence** | stages in order, each sees the earlier output | skill roles; *Every message* pipeline |
| **Router** | picks the stage or flow for a message (image → vision model, code → coder) | no |
| **Loop** | repeat a stage or sequence until a check passes or a limit is hit | stuck detection and the skill completion gate, not as a general block |
| **Check** | decides *done or redo*: a model, or an objective test (command exit code, file exists) | the completion gate; the Oracul opinion |

A **preset** is a named combination of these. Your five stages are one preset (analyst → planner → worker → reviewer → controller with a redo loop). `/goal` (N5) is a Loop with a user-written Check. The judge verdict (N9) is a Check stage. A selector is a Router.

**What changes compared with the first draft.**
- **Default stays the single agent.** No flow runs unless a preset is selected. I removed the "skip short messages" and "only with `/flow`" rules I invented; they were my guesses. Whether any gate is needed is decided after the first preset is tried.
- **Subagent-style delegation is a candidate addition:** the main model could call a stage as a tool (for example *ask the planner*) instead of a fixed order. That is how Claude Code does it. It is a second way to use the same stages; I would build the fixed sequence first because it is simpler to see and test.
- **Checks can be objective.** A Check may run a command and use its result, not only a model's opinion.
- The memory-swap cost on local machines is a fact of running several large models, so the Settings warning stays as information (`ModelFit` per stage). It is not a restriction on the design.

**Build order.**
1. `Flow` / `Stage` as data and the Sequence block, mapped onto the existing roles; the analyst and controller are two more stage kinds. One built-in preset: your five stages.
2. Loop and Check (model-based and command-based).
3. Settings and `/flow <name>`; stage blocks in the chat, bottom-bar status, usage per role, cancel (N7).
4. N9 (judge verdict) and N5 (`/goal`) as presets on the core.
5. Router, rules first.
6. Stages as callable tools (subagent style), if step 1–5 show it is worth it.

**Open question (one).** Is a fixed sequence enough for the first version, or do you want delegation (the main model calls a stage as a tool, like Claude Code subagents) from the start?

**Where.** `core` (new `Flow.kt`, `AppConfig`), `ChatSession`, `Oracul`, Settings, `oracul.md` (rewrite "a global orchestration layer was not needed"), `functionality.md`, `data-and-config.md`, Guide, Changelog.

**Tests.** The fake Ollama answers per model, as `OraculTest` does: stages run in order with the right models; a redo goes back and stops at the limit; a command-based Check uses the exit code; a failing stage is skipped with a note; usage per role; cancel stops the flow.

## N5. `goal` concept

**What Claude Code does.** You set a goal as a condition ("all tests pass"). After each turn a check decides whether it is met. If not, the assistant continues instead of stopping.

**Proposal for Arcana.**
- `/goal <condition>` sets the goal for the chat; `/goal` shows it; `/goal clear` removes it. The goal shows in the status bar.
- After each finished reply, a check (the Oracul model, or the chat model when no Oracul is set) reads the goal and the last answer plus tool results and returns *met* or *not met, because ...*.
- *Not met* starts another turn automatically, up to a limit (default 5 turns), and always stops when the user presses cancel or when a step is stuck.
- It reuses the skill completion gate and stuck detection.

**Risks.** Endless loops and token cost, so a hard turn limit and a visible counter are required. The check can be wrong, as the Oracul docs warn.

**Open questions.** Is the goal per chat or per session? Does a met goal stop silently or ask?

## N4. ChatGPT and Gemini support

**Situation.** `oracul.md` fixes the rule "Local Ollama only". Every client is `OllamaClient`. Supporting OpenAI and Google models changes that rule.

**What it needs.**
- A provider setting and an API key store. Keys must not be written to logs, usage files or the vault.
- A client abstraction (chat, streaming, tools, images, model list) with an Ollama and a cloud implementation. Arcana's tool calling, thinking, usage and capability checks all assume Ollama's API today.
- Privacy wording: the vault content then leaves the machine.
- Usage records money, not only tokens, which the Usage screen does not do yet.
- "Google Angular" is read here as **Gemini**; please confirm.

**Alternative that costs far less.** Ollama can use cloud-hosted models through its own interface, and many tools expose an OpenAI-compatible API. A client for the **OpenAI-compatible API** would cover OpenAI and, through gateways, many others, without a separate integration for each. I have not checked what Gemini offers in this respect.

**Update 2026-11-07.** The local part (an OpenAI-compatible client, first for Strata and Qwen3.8-Flash-Next, with the client abstraction as its first phase) is now planned in [proposals/0003](../proposals/0003-strata-and-openai-compatible-providers.md); the hosted part (OpenAI, Gemini) is not planned: the owner decided on 2026-11-07 to stay local (Ollama and Strata) for now.

**Open questions.** Do you accept that Arcana is no longer local-only? Which provider first? I recommend postponing this until N10 and the client abstraction are settled.

---

## Research system (R1 to R10)

Status 2026-11-03. R1 to R4 are built (see [roadmap.md](roadmap.md) Phase R; each has a feature page with a *How to verify (manual)* list) and wait for the owner's verification. R6 to R9 were built on 2026-11-03/04 and wait for the owner's verification (the text under each heading is the original proposal). R5 and R10 were skipped on 2026-11-03. Sizes are rough (S under half a day, M about a day, L several days).

| Order | # | Task | Size | Risk | Needs your decision |
|---|---|---|---|---|---|
| 1 | R7 | Report metadata | S | low | which fields, and whether a rating is asked at the end |
| 2 | R8 | Stale-report nudges | S | low | the age limits per kind (the Reports view already uses 90 days for landscape and compare, 365 for the rest) |
| 3 | R6 | Research backlog from Capture | S | low | the marker (`? `), where the backlog lives |
| 4 | R9 | Reviewer pass on reports | S | medium | whether it may edit the report or only append a `## Review` section |
| - | R5 | Headless runs and scheduling | M | medium | **skipped** (2026-11-03) |
| - | R10 | MCP client | L | high | **skipped** (2026-11-03), then taken up as proposal 0009 (built 2026-11-30; OAuth for HTTP servers built 2026-12-21) |

### R5. Headless runs and scheduling
**Status: skipped (2026-11-03); superseded by [proposal 0009](../proposals/0009-mcp-client.md), which is built (2026-11-30; OAuth for HTTP servers built 2026-12-21).** The text below is the original write-up.

**Problem.** Research that should happen on a schedule (a daily dev digest, a weekly landscape refresh) needs the terminal UI open and a person at the approvals.
**Proposal.** `arcana run <skill> "<text>" [--vault P] [--yes-folders A,B]`: starts the same `ChatSession` and tool loop without Mosaic, prints progress to stdout, exits 0/1 with the report path. Unattended approvals follow an explicit allow-list: write only inside the skill's `output:` folder, `run_command` only for scripts inside the skill's own folder and the report kit; everything else is refused (never auto-approved). A plain `cron`/`launchd` line then runs it; Hermes or another agent can call it as a tool.
**Risks.** Unattended file writes and shell: the allow-list must be strict and logged (a run log in the session store). Long runs need timeouts and a lock so two runs do not load two models at once.
**Verify later.** Run it for the dev-digest skill with a pasted text file, check that the report appears and passes `rpt.py check`, that a write outside `output:` is refused and logged, and that cron can start it.

### R6. Research backlog from Capture
**Status: built (2026-11-03/04), waiting for your verification; what was built and how to check it: [research-backlog.md](research-backlog.md).**

**Problem.** Questions occur while you do other things; `Ctrl+N` only stores a thought.
**Proposal.** A thought that starts with `? ` (or `research: `) is also appended to a vault note `Research Backlog` (a checklist line `- [ ] question`, with the day). Brain shows the open count; a key on Brain or a `/backlog` command lists them and runs `/create-dev-research-report <question>` for the chosen one, ticking it when its report is `done` (the report's `question` property links back).
**Risks.** Matching a backlog line to its report: use the `question:` property text, not a fuzzy match. Keep the backlog note under `Research/` and linked from Home (the Thoughts Index pattern in `listThoughtDay` is the model).
**Verify later.** Capture `? what is the outbox pattern`, see it in the backlog and the Brain count, run it, confirm the box is ticked after the report.

### R7. Report metadata
**Status: built (2026-11-03/04), waiting for your verification; what was built and how to check it: [report-lifecycle.md](report-lifecycle.md).**

**Problem.** A report does not say which model made it, what it cost or how good it was, so `llm-compare` and Usage cannot learn from real runs.
**Proposal.** The closing `set_properties` step of every report skill also sets `model` (already added by `create_note`), `tokens` and `work_time` (from `chat_stats` / `elapsed_time`), and an optional `rating: 1-5` that the skill asks with `ask_user` at the very end (skippable). The Reports view (R2) and Usage → Orchestration can then show cost and rating per model. Mostly skill text plus a small reader in `Reports.kt`.
**Risks.** The model may copy numbers wrongly: have `rpt.py` print a ready `PROPERTY=` line from `chat_stats` output instead of asking the model to compose it. A rating asked after every report may annoy: it is one skippable question.
**Verify later.** Run a skill, check the three properties on the note, and see them in the Reports view.

### R8. Stale-report nudges
**Status: built (2026-11-03/04), waiting for your verification; what was built and how to check it: [report-lifecycle.md](report-lifecycle.md).**

**Problem.** A landscape report ages in weeks; nothing says so.
**Proposal.** Brain (and the Reports view) mark reports past their age (landscape and compare 90 days, digests never, others 365) and offer *refresh*: Chat opens with the report's skill attached and its `question`/topic prefilled, and the new report links the old one (`supersedes: [[old]]`). R3's hygiene check already counts stale reports; this adds the action.
**Verify later.** Backdate a report's `date`, see the mark, run the refresh, check the `supersedes` link.

### R9. Reviewer pass on reports
**Status: built (2026-11-03/04), waiting for your verification; what was built and how to check it: [report-lifecycle.md](report-lifecycle.md).**

**Problem.** `rpt.py check` verifies structure and R1 verifies that sources exist, but not that a claim is supported by its source.
**Proposal.** After the checks, the skill's `reviewer:` model (the role already exists) reads the report and each cited page excerpt and writes a `## Review` section: claims without a source, claims the source does not support, overconfidence. Optional per skill via the `reviewer:` property; it never edits the body.
**Risks.** Cost (one more model run with the sources) and a small reviewer rubber-stamping: give it a fixed checklist and require it to quote the supporting sentence for each claim it accepts.
**Verify later.** Seed a report with a claim its source does not support and check that the review flags it.

### R10. MCP client
**Status: skipped (2026-11-03).** Kept here in case it comes back; nothing is built.

**Problem.** Every external capability (a browser, a database, another agent such as Hermes) needs hand-written glue.
**Proposal.** An MCP client in `core` that starts configured servers (stdio first), lists their tools and offers them in the same tool loop with the same permission layer (every MCP tool is at least *ask* by default; per-server allow lists in Settings). Already listed in [tools-and-agent.md](tools-and-agent.md) as future work.
**Risks.** Security (untrusted servers, prompt injection in tool results: treat results as untrusted text like web pages), process lifecycle, protocol churn. Large.
**Verify later.** Connect a trivial local MCP server (echo), then a filesystem server limited to one folder, and confirm the approval dialog shows its tool calls.

## What happens next

Decided, except one N10 question. Proposed order, with N10 first because N9 and N5 sit on it:

1. N7 cancel dialog (small, independent, can go first).
2. N10 steps 1–3 (flow core, built-in preset, Settings, `/flow`).
3. N9 judge verdict and N5 `/goal` on the flow core.
4. N11 context (small, but touches every request, so it is tested on its own).
5. N8 Library, N6 memory, N3 artifact indicator.
6. N10 step 5 (rule-based selector).
7. N4 stays postponed.
