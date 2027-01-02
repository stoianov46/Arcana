---
name: analyze-chat-traces
description: "Use it when asked what went wrong or slow in a chat, or to improve the harness from a real run ('analyze the last chat traces'). Reads the turn traces: loops, errors, slow steps, context growth. Suggests fixes; writes only if approved."
usage: "[chat id | latest] [turn N]"
version: 1
type: skill
output: Projects/Arcana/Trace Findings
tags: [skill, arcana, harness, traces]
inputs: [chat, turn]
needs: [todo, ask_user, run_command, grep_files, create_note, append_to_note, set_properties]
requires:
  - "todo | step 1: write your task list with the todo tool"
  - "run_command ~ traces.py scan | step 3: scan the chat before you say anything about it"
  - "run_command ~ traces.py finish => FINISH_OK=yes | step 7: the closing check must say FINISH_OK=yes (nothing written, or the approved note is valid and done)"
---

# Analyze chat traces (a real run → where it lost time → short list of fixes)

**What it does:** reads what Arcana saved for a chat (`~/.config/arcana/chats/traces/<id>.jsonl`, one trace per turn, and the chat itself), finds the places where the **harness** (prompts, guards, budgets, tool texts, nudges) cost time or let the model go wrong, and says so in chat, with a **short list of suggested fixes**. It is the sibling of [[create-harness-findings-report]]: that one reads eval runs (many cases), this one reads **one real run** in depth. Writes **nothing by default**.

Script: `python3 {{skill}}/scripts/traces.py` (below: `T`). Read-only.

## 0. Hard rules
1. **Nothing is written without the user's approval.** Findings and the fix list go in chat. A note only after the `ask_user` of STEP 5 says yes.
2. **Do not narrate.** Call the tool in the same turn. One action per turn.
3. **Never invent** a number, a span, a file or a cause. Every number comes from the `T scan` of this run. A file path comes from the lead table below only after a `grep_files` or `find_files` result you saw confirms it (the table names symbols, not paths).
4. **One run is a lead, not a proof.** Say "in this run". A fix that rests on one run is "worth measuring", not "fixed": name the eval that would show it (`coding` or `coding-hard`, then the Drift page).
5. **Harness or model.** Say for each finding which it is. A long think is the model's habit but the missing cap is the harness's gap; a repeated command is the model's loop but the missing guard is the harness's gap. Propose a fix only for the harness part.
6. **No code changes.** This skill proposes; it never edits the Arcana repository.
7. Never put secrets, e-mail addresses or the user's name in a note. Quote commands and prompts short (at most 120 characters).
8. Answer in the language the user wrote in.

## 1. STEP 1: plan  [REQUIRED]
Call `todo`: pick chat, scan, tell and fix list, ask, finish. Add names, note, check only after the user says yes.

## 2. STEP 2: pick the chat
The user named a chat id or "latest": use it. Otherwise run `T list` and take the newest unless the user's words point to another (title, time). Ask only if two chats fit equally (`ask_user` with the listed chats as options). A turn number in the request becomes `--turn N`. `NO_TRACES=yes`: say there are no traces (they are kept only while *Keep chats* is on, at most 100 turns a chat) and finish with `finish --choice none`.

## 3. STEP 3: scan  [REQUIRED]
`run_command`: `python3 <T> scan <chat|latest> [--turn N]`. Read every section. `FOUND=` lists the codes that fired; a section that says `none` is fine.

## 4. STEP 4: tell what you found, then the fix list
**In chat, short.** First line: chat, turns, total time, model. Then one line per fired code, worst first (by time lost), in this form: `T<n> <what> · <number> · <time or tokens lost> · harness or model`. Then **"Suggested fixes"**: a numbered list, **at most 6**, smallest and cheapest first, each one line: `<fix> → <where to look> → <how to know it worked>`. Mark each `prompt text`, `setting`, `code + test`.

Lead table (what to suggest for each code; check every symbol with `grep_files` before you name a file):

| Code | What it means | Fix ideas | Where to look |
|---|---|---|---|
| T1 | rounds with thousands of output tokens, no or one tool call: the model thought for minutes | a default thinking cap for tool runs (`thinkingLimitK`, today 0 = none); after the cap, ask for the answer or the call without more thinking; show the cap in the Trace pane | `thinkingLimitK` in AppConfig, the chat tool runner, PromptCatalog |
| T2 | empty reply asked again: a whole long round thrown away | keep the useful part of a long thinking round; the retry says "answer or call a tool, do not think again"; `emptyRetries` | `emptyRetries`, the runner's empty-reply path, PromptCatalog |
| T3 | the same call again and again (a loop) with slightly different arguments | similarity-based loop detection (same tool, same start of the command, 5+ in a row) with a nudge that quotes the repeated call and asks for a different approach | the runner's loop guard (`LOOP` event), PromptCatalog |
| T4 | tool errors repeated (edit text not found, stale file) | richer error text (nearest text, "read again"), automatic re-read; check whether the same error repeats | `EditMatch`, edit tool texts |
| T5 | `write_file` over a file edited earlier in the same turn: the edits are gone, the model hunts for them | refuse or warn: "this replaces edits you made at <step>; read first or use edit_file" | file tools, read-before-edit rule |
| T6 | a slow command (over 20 s) repeated 3+ times: fix, rerun, fix, rerun | tell the model to batch fixes before a slow verify; a nudge after the third slow run; `OutputDigest` shows less per run | `VerifyGate`, `OutputDigest`, PromptCatalog |
| T7 | the prompt grew a lot; no compaction | `stubOldReads` / `stubOldWrites` (off by default), `autoCompactPercent`; only if the window is close to full | `ReadStubs`, `WriteStubs`, Compaction |
| T8 | Arcana started a follow-up turn itself (open todo steps, no check passed) | tick todo steps as part of the rule text; check whether the nudge was right (the work was really unfinished) or a false alarm | the todo tool, the completion gate, PromptCatalog |
| T9 | much time waiting for an approval | a fence or an allow rule for the commands that were asked again and again | `/fence`, tool permissions |

If nothing fired: say "nothing stands out in this run" in one line; a clean run is a result. End the STEP with the question of STEP 5 (unless nothing fired: then go to STEP 7 with `--choice none`).

## 5. STEP 5: ask  [the user decides]
`ask_user`: "Save this as a note?" with options "Yes: a short note in the vault", "No, the chat summary is enough". **No** → STEP 7 with `--choice none`, then the 3-line answer (STEP 8). **Yes** → STEP 6.

## 6. STEP 6: the note  [only after Yes]
1. `run_command`: `python3 <T> new --title "<chat title, 3 to 6 words>"`. Use `FOLDER`, `TITLE`, `DATE`, `YEAR` exactly.
2. `create_note(title=<TITLE>, folder=<FOLDER>, content=…)`:
```
---
type: report
topic: trace-findings
kind: trace-findings
skill: analyze-chat-traces
date: <DATE>
year: <YEAR>
folder: Projects/Arcana/Trace Findings
status: incomplete
summary: "<one sentence: the biggest loss and the first fix>"
chat: <chat id>
tags: [report, harness, traces]
---

# <TITLE>

## TL;DR
- <chat, turns, time, model>.
- <the biggest loss in one line, with its number>.
- <the first fix>.
```
3. Then `append_to_note` once per section, each content starting with its heading: `## What the trace shows` (one `###` per fired code: what happens, the numbers, span ids, a short quote), `## Suggested fixes` (the same list as in chat, with "how to know it worked"), `## Method and gaps` (the scan command, the date, what one run cannot prove).
4. `run_command`: `python3 <T> check "<FOLDER>/<TITLE>.md"` must print `NOTE_VALID=yes`; fix only its `PROBLEM:` lines and run it again. Then `set_properties(path=…, properties="status: done")`.

## 7. STEP 7: finish  [REQUIRED]
- Approved note: `python3 <T> finish --choice note --note "<FOLDER>/<TITLE>.md"`.
- Declined, nothing fired, or no traces: `python3 <T> finish --choice none` (refuses if you pass a note).
On `FINISH_OK=no` fix exactly its `PROBLEM:` lines and run it again.

## 8. STEP 8: answer
With a note: at most 5 lines: the biggest loss, the number of fixes, the note title. Without: 3 lines (the one finding that matters, "nothing was written", and what to do next: pick fix 1, or run the `coding` eval to measure it). Never say a fix works: nothing was run.

## 9. If something goes wrong
| Problem | Do this |
|---|---|
| `scan` fails on a trace line | tell the user which chat file could not be read; try `--turn N` for the others |
| No chat json (only traces) | the thinking and empty-reply lines are missing: say so in the answer |
| The chat is huge (hundreds of spans) | trust the scan's numbers; do not read the raw trace |
| A symbol in the table is not found by `grep_files` | say "not verified" for that file; do not invent a path |
