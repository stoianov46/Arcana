# 0008 · Turn trace, argument check and docked panes

**Status:** done (2026-11-29): phases 1 to 6 shipped (1 to 5 committed on `develop`: Arcana e61d128, Ink e51bbf2).

## Problem

An outside review ("PRD & ADR: industry standards for agent systems", 2026-11-28) proposed guardrails, OpenTelemetry-style tracing and an MCP client. Checked against the code,
most of its guardrails already exist (step limit with ask / auto / stop, auto-compact, `LoopGuard` for repeated text and calls, the turn's call memory, `ToolRisk` +
`ApprovalPolicy` + `WebTaint`, real-path checks for files), and MCP was decided against on 2026-11-03 (R10 in `docs/plan-next.md`; reversed later by proposal 0009; it also works against proposal 0006,
fewer tools for small models). Two real gaps remained:

1. **No timeline of a turn.** `events.jsonl`, the usage records and Usage → Tools say how much was spent, not *where a turn's time went*: which round, which tool, how long the
   user's own approvals took, which helper model ran, where a guard stepped in. A slow or odd turn could not be explained, nor attached to a bug report.
2. **Tool arguments were not checked against the schema.** The tools' own readers are lenient (`str`, `int`), which hid slips but sometimes read them wrongly: a `todo` sent with
   `items` as a list was read as an empty list; `ask_user` with `user_question` lost its question. Measured on the saved chats (1,604 calls with a known tool): 4 such calls, and
   2 empty-text values that are legitimate (`edit_file` with `new = ""` deletes).

The panes around the Chat (thinking, status) allowed **one panel per side**; a third pane (the trace) needed a better dock model.

## Goals and non-goals

- Every message of the user is traced as a tree with times and tokens, kept with its chat, viewable live and afterwards, exportable as Markdown.
- The time the user takes to answer a dialog is counted apart, so it never looks like a slow model.
- A tool call's arguments are checked before anything runs **or asks**: harmless slips fixed quietly, the rest sent back with the expected shape.
- Panes dock like an IDE's tool windows: several in one place as tabs, a side split in two when there is room, generic in Ink.
- Not: hard wall-clock or total-call budgets (skipped by the owner: local research runs are legitimately long, and the step limit already asks), typed DTOs between the roles,
  "semantic oscillation" detection, OpenTelemetry export, MCP.

## Decisions

- **Trace model** (`core/Trace.kt`): `TurnTrace` → `TraceSpan`s with a parent (rounds at the top, a round's tool calls under it, a dialog's wait under the call that asked,
  guards under their round or call). Kinds: round, tool, wait, helper, compact, guard. Statuses: ok, error, blocked (Arcana refused), denied (the user), repeat (answered from the
  turn's memory), cancelled, running. Recorded by `TraceRecorder` (thread-safe); a helper model's tokens reach its span through `AppContext.usageObserver`.
- **When a turn ends:** a failed or cancelled reply at once; a finished one after the checks that follow it (automatic opinion, judge, flow check, goal check), so their models
  are part of the turn; a new message closes a turn still open.
- **Storage with the chat** (owner's choice): `chats/traces/<chat id>.jsonl`, one line per turn, at most 100 per chat; deleting the chat deletes them; only while chats are kept.
- **Views** (owner's choice: both): the Trace pane (live), `/traces` (the chat's turns, Enter for the tree, `c` copy as Markdown, `e` write to `exports/`), Usage → Traces (every
  kept chat, by period).
- **Argument check** (owner's choice: fix harmless, reject the rest): `core/ToolArgs.kt`, before the cache, the folder grant and every approval in `runTools`, and again in
  `ToolBox.execute` for the Oracul's calls. A refused call is an `Error:` the model can act on, `invalid` in Usage → Tools → By model, and `blocked` in the trace.
- **Docks** (owner's choice: tabs and split; the full eight-slot layout): eight slots (each side and its second half), panes in one slot are tabs (Ctrl+T), a side whose two halves
  are used splits when each half gets 8 rows / 30 columns, otherwise they become tabs. A side is as large as the pane it shows (as in an IDE). The status pane is a column only.
  Generic in Ink (`planPanes`, `DockedPanes`, `SlotFrame`, `TabStrip`, `Key.NextTab`); the old `PaneId` enum, which named Arcana's panes inside Ink, is gone.
- **Naming:** Ink's type is `DockPane`, not `ToolWindow`, so "tool" keeps meaning a model's tool everywhere (`ToolSpec`, `ToolBox`, `ToolCall`, Usage → Tools).

## Phases

1. **Argument check** — shipped 2026-11-28. Tests: `ToolArgsTest` (core), `ToolsTest.theModelCanWaitOutARateLimit`, `TurnTraceTest`.
2. **Turn trace** (core, wiring, storage) — shipped 2026-11-28. Tests: `TraceTest` (recorder, tree, store, Markdown), `TurnTraceTest` (the real loop against a fake Ollama).
3. **Ink 0.5.0 docks** — shipped 2026-11-28. Tests: Ink's `DockPlanTest`, `DockRectsTest`, `BehaviourTest` (Ctrl+T), the example's `InkAppTest`.
4. **Arcana panes and views** (Trace pane, `/trace`, `/traces`, Usage → Traces, Settings → Console, the status pane's Slot rows) — shipped 2026-11-28. Tests: `DocksTest`;
   checked in a pseudo-terminal against a fake Ollama (split side, tabs, Ctrl+T, `/traces` tree, Usage → Traces).

5. **Sizes by side** — shipped 2026-11-29 after the owner's report (thinking and trace on the right: `[` `]` changed only the thinking pane's size, the side
   followed the larger of the two, so it would not shrink and took extra presses to grow). Each side has one size (`dockLeftPercent`…, Settings → Console → *Pane sizes (by
   side)*), with its own keys (`]` `[` left, `{` `}` right, `(` `)` bottom, `<` `>` top, owner's choice); the smallest size folds the side away with its panes on (`dockHidden`), the
   larger key unfolds it; the keys step from the smallest size that still shows (a column's 24-column minimum). Ink's planner now raises a small share to the minimum instead of
   dropping the side. The side panes all have a quiet (muted) frame like the status pane, so only the conversation carries the accent colour; the footer names the keys of the sides that hold a pane (`paneHints`). Tests: `DocksTest`, Ink's `DockPlanTest`; checked in a pseudo-terminal (30 → 25 → folded → 25 → 30 %).

6. **Context pane and calmer trace rows** — shipped 2026-11-29 at the owner's request ("icons for what this line is", "less visual mess", "context as a pane too").
   Trace rows start with a mark per kind (a round shows its model's icon, `TraceFormat.glyph` for the rest) and only the mark and the outcome word are coloured; the rest is
   dim and nothing is bold (`traceRuns`). The `/context` inspector became a fourth pane, `PaneId.Context` (`contextPane`, `contextPanePlacement`, `/context pane`), a tab of the
   trace pane by default. Tests: `TraceTest` (row models, glyphs, Markdown marks), `DocksTest.theContextPaneIsATabOfTheTracePaneByDefault`; checked in a pseudo-terminal.

## Open questions (answered by the owner, 2026-11-28, and built)

- **The Oracul's own tool calls in the trace:** yes, each as a span under the Oracul's helper span, with its outcome and its approval's wait (`oraculCall`).
- **A key to move a pane from the Chat:** yes. `Ctrl+L` (`Key.MovePane` in Ink) moves the pane used last to its next slot; `/pane <name> [slot]` names the pane and the slot.
  Ctrl+Shift+T was not used: many terminals send it as Ctrl+T.
