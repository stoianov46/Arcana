# Research backlog (R6)

> **Superseded by proposal 0022 (16 December 2026).** The backlog note, `Tasks/Todos.md` and `Questions/Questions.md` are gone: every kind lives only in
> the work log in Arcana's data folder (`<data>/work/items.jsonl`), shown on the Brain screen; the model adds with `add_work` and closes with
> `update_work`; a report names its item with `work_item: <id>` (`WorkLinks`). `ResearchBacklog`, `WorkNotes` and `WorkMigration` only read an
> older vault's notes once, for `arcana --migrate` (`DataMove`). The rest of this page is history.

Questions occur while you do something else. A thought captured with a `? ` or `research: ` prefix is also put on a checklist in the vault, the Brain screen shows it, one key starts the research, and a finished report ticks the line by itself.

Code: `core/.../ResearchBacklog.kt` (everything pure, tested in `ResearchBacklogTest`), the capture hook in `AppContext.capture`, the Brain section and list in `screens/Home.kt`, the hint line in `navigation/Overlays.kt` (`CaptureOverlay`). Test of the hook: `app/src/test/kotlin/ResearchBacklogCaptureTest.kt`.

## The work log (mirror, phase 1 of proposals/0002)

Every time the Brain screen reads the backlog it also brings a second record in line with the note: `.arcana/work/question.jsonl` in the vault, an append-only log of events (`Captured`, `Edited`, `Aliased`, `ArtifactLinked`, `Closed`, `Reopened`, one JSON object per line, each with its own id). `WorkMigration.sync` writes it from the note and never writes to the note; every event id is made from what it describes, so running it again writes nothing. What an item is (text, state, linked reports) is the fold of its events (`WorkItems.fold`, `WorkItem.state`); it is the same however the events are read, read twice or merged from two machines. Nothing reads the log for behaviour yet: the note is still what you see and what `ResearchBacklog` edits. A line is the same item when it has the same marker, or the same text and date; a marker given later is recorded as an alias, so it is not a second item. `WorkMigration.discrepancies` says where log and note disagree (an item gone from the note, a tick the log has not seen). Code: `core/.../Work.kt` (model and fold), `WorkStore.kt` (`WorkLog` port, `JsonlWorkLog`, `WorkStore`), `WorkMigration.kt`; tests: `WorkTest`.

### Kinds, commands and generated notes

`WorkKind` is `Thought`, `Question`, `Research` and `Todo`. The log is one file, `.arcana/work/items.jsonl`, for every kind (the earlier `question.jsonl` is copied into it once, as research, and renamed `question.jsonl.migrated`). `WorkService` is what a screen calls: `capture(kind, text)`, `edit`, `retype` (the same item with another kind: id, runs and notes stay), `pinSkill`, `linkRun`, `linkNote(note, role)` (roles `report`, `answer`, `source`, `draft`; several may be linked), `close` and `reopen`; each appends one event and a command that would change nothing writes nothing. A research item is answered by a done report, a question by a done answer note. `WorkNotes.sync` writes one generated note per kind that lives in the log first (`Tasks/Todos.md`, `Questions/Questions.md`), rewritten only when its text changes. Before it writes, `WorkNotes.readBack` applies the boxes ticked by hand (by you in Obsidian or by another agent): `[x]` closes the item as answered, `[-]` as given up, `[ ]` / `[~]` reopens a closed one. A box counts only when it differs from what the item's state would show and the note's file time is later than the item's last event, so a note not yet rewritten after a change in the Brain never undoes it; any other hand edit is still overwritten. Capture's dialog has a **kind switcher** (↑↓, `Navigator.captureKind`, `CAPTURE_KINDS`: Thought is the default and it is reset when the dialog opens); a chosen kind other than Thought puts its prefix in front of the text (`captureText`), so the same parse below makes the item, and a prefix typed by hand is never doubled. `WorkCapture.parse` reads the kind from a captured thought (`todo:`/`task:`, `question:`/`q:`, `research:` or `? `, `thought:`; no prefix = a plain thought, not an item): research goes to the backlog note as before, the other kinds through `WorkService.capture` and `WorkNotes.sync` (`AppContext.capture`). On the Brain dashboard itself (`Home.kt`, `buildRows`) the work has three sections between *Needs attention* and *Vault hygiene*: `QUESTIONS · n open`, `RESEARCH · n open`, `TODOS · n open`, up to five open items each (`… n more` after that), a dim row with the prefix to type when a section is empty. On a selected row `Enter` acts (research: start it; question: open a chat with it; todo: done / not done), `x` marks it done, `t` turns a question into a todo and back (`BrainRow.Item.actions`, keys per row). The generated notes link to each other and to the research backlog so the vault's own checks do not call them islands. `b` opens the **Work list**, the same items in one list: a header `Questions · Research · Todos` with the counts of open items, `Tab`/`←→` switch the kind, `↑↓` choose, `Enter` starts the research (research) / opens a chat for the item (question: its text, todo: "Do this task: …") linked to it, `x` or Space marks done or not done, `t` turns a question into a todo and back. Not yet: retyping a research line, the skill picker, linking a chat to a question, thoughts in the list.

## Where a note came from (provenance, phase 2 of proposals/0002)

Every request you send is a **run** (`ChatSession.beginRun`: a new `Origin` of `run-<time in base 36><3 random characters>` and the chat id; a cut-off skill run that your next message only continues keeps its run). The tools built for that run (`ToolBox(origin, provenance)`, so the worker, the Oracul and a skill all share it) stamp what they write, in code, never by the model:

- a note made with `create_note` gets `origin: run-…` and `chat: <chat id>` in its own properties (`Vault.create(origin)`; a key the model wrote itself in the note's properties wins), so the origin survives a rename or move;
- `.arcana/work/runs.jsonl` in the vault records each run (`Started`: chat, the first 200 characters of the request, the chat model) and each note it touched (`NoteTouched`: created, appended or properties, with the path), append-only (`JsonlEventLog`, the same engine as the work log). `Provenance.notesOf(run)` and `Provenance.runOf(note)` answer both directions, so a run can be linked to a question afterwards and take the notes it already wrote along (phase 3).

A note made by hand, by AI notes or by a save from the chat screen has no origin yet (unknown); only the tools of a chat run stamp. Recording is best effort and never fails a request. Code: `core/.../Provenance.kt`, `ToolBox`, `Vault.create`, `ChatSession`; tests: `ProvenanceTest`.

## The note

`Research/Research Backlog.md`, created on the first question (the folder is created too). Plain Markdown the user may edit:

```
---
type: backlog
tags: [index, research]
---

# Research Backlog

Questions to research, one per line. …

- [ ] what is the outbox pattern (2026-11-03)
- [x] Navigation 3 on KMP (2026-11-03) -> [[Nav report 2026-11-04]]

Back to [[Home]]
```

Only lines of the form `- [ ] question (YYYY-MM-DD)` and `- [x] question (YYYY-MM-DD)` with an optional ` -> …` and an optional ` ^marker` are read. After the arrow (`->` or `→`) any text is allowed: ` -> [[note]]`, or a free note such as ` → done 2026-11-24: shipped as /context` (how another agent or you may tick a line by hand); its first `[[link]]`, if any, is taken as the report. Before 30 November 2026 a line with a free note was skipped entirely, so its item stayed open in the work log and the Brain showed it as a bottleneck ("research questions never started") while the list said 0 open; everything else (the intro, your own text) is left alone. The type `backlog` is new: the vault note `Where Things Go` should list it among the allowed `type` values, and `Home` should link `[[Research Backlog]]` (vault side, not done by Arcana).

## Symbols (`ResearchBacklog`)

| Symbol | What it does |
|---|---|
| `capturedQuestion(thought)` | the question of a thought that starts with `? ` or `research: ` (any case, the prefix needs a space after it); null for an ordinary thought or an empty question |
| `normalize(q)` | how two questions are compared: lower case, spaces collapsed, a trailing `?` or `.` dropped |
| `items(vault)` / `open(vault)` | `BacklogItem(line, question, date, done, link, id)`: all lines / the unticked ones, in the order of the note |
| `add(vault, question, date)` | adds a line above `Back to [[Home]]`; creates the note when missing; false when the question is already there (open or done) or empty |
| `tick(vault, item, link?)` | `[ ]` to `[x]`, adds ` -> [[link]]`; finds the line by its index, else by its question (so a note edited meanwhile still works); false when it is gone or already ticked |
| `reconcile(vault)` | ticks every open item that a note with `type: report`, `status: done` and the same `question:` answers (`Reports.scan`; `normalize` decides "same"); links the newest such report; returns how many |

## Rules

- **Capture:** the thought is saved as always (thought file or folder note, prefix included); the backlog line is extra and best effort (`runCatching`: a failure never loses the thought). The prefix and the text after it become the question.
- **Markers, not only text.** Every line Arcana writes ends with a stable marker, an Obsidian block id made of the day, the month and the time (`- [ ] question (2026-11-04) ^q-0411-1548`; a clash in the same minute gets a letter, `…1548b`); a line typed by hand gets one when its research is started from the Brain screen (`ResearchBacklog.ensureId`). That run's chat remembers the line (`ChatSession.backlogQuestion` / `backlogId`), and every note it creates that is a `type: report` gets `backlog_id: q-0411-1548` and `backlog: "[[Research Backlog#^q-0411-1548]]"`, a link to the line (Obsidian opens that line and lists the report among its backlinks; `ReportMeta.stampBacklog`, after each reply, so it does not depend on the skill run ending cleanly). `reconcile` ticks by the marker first, so a report is linked to its line **even when the model worded its own `question:` differently** (the skills write it in one sentence; this was why finished research left lines open) **and when the line is edited later**. `→` (what a note editor makes of `->`) counts as the arrow. A research typed by hand in Chat (no Brain start) has no marker and still needs the same `question:` text.
- **No fuzzy matching.** A report answers a question only when its `question:` property is the same text after `normalize`. The research skills write `question:` from the user's wording; to have a backlog item ticked, start it from the Brain list (the question is prefilled unchanged).
- **Brain:** a RESEARCH BACKLOG section (after VAULT HYGIENE): the open count and the first three questions, or a dim line that teaches the prefix when there is none. `b` (or `Enter` on the count) opens the list; the palette has *Research backlog*. In the list: `↑↓` choose, `Enter` starts the research, `x` marks done by hand (no link), `Esc` back.
- **Start the research:** a new Chat (`chat.startNew()`), the first skill whose name ends with `research-report` attached as a chip (only when skills are enabled and one exists), the question in the message field, **not sent**: `Enter` starts typing, `Enter` again sends.
- **Reconcile** runs off the UI thread whenever the Brain's vault index is rebuilt (`r` re-reads the vault), then the open list is read again. The list is kept while you visit other tabs (`rememberKept`, see `ui-internals.md`).

## How to verify (manual)

1. Press `Ctrl+N`. The dialog has the line "Start with “? ” or “research: ” …". Type `? what is the outbox pattern`, `Enter`. Then capture `buy milk`, then `research: Navigation 3 on KMP`.
2. Open `Thoughts/thought-YYYY-MM-DD.md` in the vault: all three lines are there as typed.
3. Open `Research/Research Backlog.md`: two unticked lines (`what is the outbox pattern`, `Navigation 3 on KMP`), each with today's date, above `Back to [[Home]]`. `buy milk` is not there. Capture `? What is the outbox pattern?`: no third line.
4. Brain (`1`): a RESEARCH BACKLOG section with `2 open questions` and both questions (scroll down in a 24-row window).
5. Press `b`: a list of two. `↓`, `x`: the second is gone from the list (count 1); in the note its line is `- [x] …` without a link.
6. `b`, then `Enter`: Chat opens with `◆ skill create-dev-research-report` attached (when such a skill exists) and `what is the outbox pattern` in the field, not sent.
7. Make a report note by hand (or run the skill) with `type: report`, `status: done` and `question: "What is the outbox pattern?"`. On the Brain press `r`: the question leaves the backlog and its line in the note becomes `- [x] … -> [[the report's title]]`.
8. With no open question the section says `No open research questions · Ctrl+N, then “? your question”` and `b` shows "No open questions".

## Not verified / limits

- Checked in a real terminal (pty) at 40×120 and 24×80 with a scratch vault: capture, the Brain section, the list, `x`, `Enter` into Chat (chip and field), and the auto-tick. At 24×80 the new section sits below the first screen of the Brain list (it scrolls); the footer there shows only the first key hints.
- Not tried: a vault with hundreds of backlog lines or reports (reconcile scans reports once per vault re-read), Windows, a backlog note edited by hand while Arcana runs (a stale line index falls back to matching the question text).
- The backlog is vault-wide and not per project. Two questions that differ only in case or a final `?` count as one.
- A report skill that does not write `question:` never ticks its item; tick it by hand with `x`.
- Starting from the list does not remember which item started the research; the tick comes from the report's `question:` (or `x`).

### Which skill runs an item

`Enter` on an item opens a picker of the skills that may run its kind (`Skill.handles`, from `handles: [research, question]` in the skill's properties, opt-in), plus a plain chat, with the skill that would run preselected. The choice for an item is `WorkSkills.resolve`: the skill **pinned to the item** (`SkillPinned`, key `p` in the picker, `u` removes it), else the **default of its kind** (Settings → Skills → *Default skill: research / questions / todos*, or `d` in the picker; `none` is a plain chat), else **automatic** (research: the first skill that handles research, else the first `…research-report`; every other kind: a plain chat). A pin or default that names a skill that is gone falls through to the next level. While no skill has opted in for the kind, the picker lists every skill (`WorkSkills.pickable`, with a line saying so), so it is never a dead end; it is skipped only when there are no skills at all. The chosen skill's entry note is attached to the chat, as `/name` would. Tests: `WorkSkillsTest`.

### Starting an item (chat linked to the work item)

`Enter` on a question, a todo or a research line starts a fresh chat with `ChatSession.workItemId` set to the item (a research line passes its backlog marker, which the log knows as an alias). `beginRun` links each run of that chat to the item (`RunLinked`, so it is *in progress* from the first message) and rewrites the generated note; when a finished reply has created notes, `linkWorkItem` links each as a `report` (research), an `answer` (question) or a `draft` (todo). The item is *answered* only when a linked report or answer is done, or when you close it with `x`. The chat's state is cleared by a new chat.

## Checking the work log (`WorkCheck`)

`core/WorkCheck.kt` is what the model sees of the work log, for the `obsidian-doctor` skill: `issues(vault, store)` lists the items to look at, certain ones first (a research item whose backlog line is gone, a line ticked but the item open, a line open but the item closed as answered; the same three as `WorkMigration.discrepancies`), then the ones Arcana cannot judge (in progress with no finished answer; open for `WAITING_DAYS` = 14 days or more), each with a fix written as an instruction. `vault_health` with `kind: work` prints them; `list_work` lists items by kind and state; `update_work` closes (`answered`, `abandoned`, `merged`, with an optional `note` that answers it) or reopens one item, always with your consent. A research item goes through its backlog line first (`ResearchBacklog.tick` with a link or a remark such as `given up 2026-11-30`, `ResearchBacklog.untick`), then the log, then `WorkMigration.sync` and `WorkNotes.sync`, so the Brain agrees on its next visit instead of undoing the change. Tests: `WorkCheckTest`.
