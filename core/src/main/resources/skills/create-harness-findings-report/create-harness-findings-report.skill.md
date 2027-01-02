---
name: create-harness-findings-report
description: "Use it to improve the Arcana harness from eval results, ask what keeps failing, or get a fix plan for a stronger model. Groups failures from saved eval runs and traces, harness vs model. Tells in chat; writes notes only if approved."
usage: "[suite] [model]  (empty = the latest runs)"
version: 4
type: skill
output: Research/Dev/Reports
tags: [skill, arcana, harness, evals]
inputs: [scope, suite, model]
needs: [todo, ask_user, run_command, create_note, append_to_note, set_properties]
requires:
  - "todo | step 1: write your task list with the todo tool"
  - "run_command ~ harness.py count | step 2: look at what is there to analyse (count) before asking anything"
  - "run_command ~ harness.py finish => FINISH_OK=yes | step 10: the closing check must say FINISH_OK=yes (the notes the user approved are valid and done, or nothing was approved or nothing was found, and nothing was written)"
---

# Harness Findings (eval failures → report → handoff for a stronger model)

**What it does:** reads what Arcana's evals already saved (runs, traces), counts the failures by cause, decides for each whether the **harness** (prompts, tool descriptions, edit tools, gates, budgets) or the **model** is to blame, and **tells the user in chat**. It writes **nothing by default**: only when the user approves (an `ask_user` in STEP 3b) does it write two notes:

1. **The report**: what fails, how often, on which models, with the evidence, and what to change.
2. **The handoff note (an ADR draft)**: one self-contained page a stronger model can execute without this vault: the problem, the decision, the files to change, the tasks, the exact eval command that proves the fix.

Script: `python3 {{skill}}/scripts/harness.py` (below: `H`). Read-only except `index`. Code map and rules for the handoff: [[code-map]] (`reference/code-map.md`, read it at step 8). The report goes to **`Research/Dev/Reports/`** (listed in the Dev Reports Index), the handoff ADR to **`Research/Dev/Architecture/`**. Arcana watches the required steps; do a missing one at once.

## 0. Hard rules
1. **Nothing is written without the user's approval.** Findings go in chat first; notes only after the `ask_user` of STEP 3b says yes. Declining is a normal, complete outcome.
2. **Do not narrate.** Call the tool in the same turn. One action per turn.
3. **Never invent** a count, a cause, a file or a pass rate. Every number comes from `H scan` output of this run; every file path comes from [[code-map]] or from a `find_files` / `grep_files` result you saw.
4. **A cause is a harness problem only when the evidence says so:** it appears on **2 or more models**, or on **2 or more cases**, or the tool errors repeat (`H scan` prints a `verdict-hint`). One model failing alone is "model-specific": say so and do **not** propose a harness change for it.
5. **One attempt is not a pattern.** A case with 1 failure out of 3 attempts is "flaky", not "broken". Say which.
6. **Harness versions.** Every new run keeps the harness it was made under (`HARNESS_VERSIONS` and the `by harness:` lines in the scan). Never add up failures across harnesses as one count: a cause that appears only under an older harness is probably fixed; one that appears under the newest is still open. A run printed `not recorded` was made before Arcana kept its harness: say that its age is unknown. The Evals screen's **Drift** page has the full before and after against the measured noise: send the user there for it, do not recompute it.
7. **Reruns** (`RERUNS_INCLUDED` in the scan): their pass rate is not comparable with a first attempt. Never compare the two.
8. **The handoff must stand alone.** No `[[wiki links]]`, no vault paths in it (a frontier model has the repository, not the vault). Paste the facts. The check fails otherwise.
9. Never put secrets, e-mail addresses or your user's name in a note: `H evidence` masks them; do not add them back.
10. **No code changes.** This skill proposes; it never edits the Arcana repository.
11. Write the notes in the language the user wrote in.

## 1. STEP 1: plan  [REQUIRED]
Call `todo` with: count, scope, scan, tell and ask, finish. Add evidence, names, report, handoff, check only after the user says yes. (With no saved runs: count, finish.)

## 2. STEP 2: look, then scope  [REQUIRED: count]
1. `run_command`: `python3 <H> count`. It lists the saved runs by suite and model and how many cases failed.
2. **`NO_RUNS=yes` is the exit.** Do not ask the user anything. Go to STEP 10 with `finish --no-data` (below), then answer in at most 4 lines: there are no saved eval runs yet, how to make them (Evals screen, page Run, key `n`; or `arcana --eval <suite> --model <name>`; `coding` and `coding-hard` are the coding suites), and that a pattern needs two models or two runs. Write no note: nothing was analysed.
3. Otherwise take what the user's message already says and ask ONLY what is missing, one `ask_user` each, with options built from the `count` output (its real suites and models):
   - **Which runs?** options: "The latest runs (default)", then the suites listed, "One model", "Since a date". For a model or a date ask in a second open `ask_user`.
   - **Focus?** options: "All failures", "Coding (suites coding, coding-hard)", "Tool use (tools-core, tool-choice)", "Answers and retrieval" (only those that exist in `count`).
   Map the answers to `H scan` options: `--suite`, `--model`, `--since YYYY-MM-DD`, `--last N` (default 12 runs).

## 3. STEP 3: scan
`run_command`: `python3 <H> scan [--suite S] [--model M] [--since D] [--last N]`.
- `NO_RUNS=yes` (the scope matches nothing): loosen the scope once (drop the suite or the date) and scan again. Still nothing: tell the user which scope matched no run, and go to the exit (STEP 10, `finish --no-data` with the SAME scope options; it refuses if runs do match). Write no note.
- `NO_FAILURES=yes`: nothing to write about: say "Nothing failed in this data" and go to STEP 3b item 2.
- Otherwise read every `=== F<n>` block: cause, count, models, cases, failing tool calls, tool errors, details, trace paths, the `by harness:` line and the `verdict-hint`. Keep this output: you will quote its numbers.

## 3b. STEP 3b: tell what you found, then ask  [the user decides; nothing is written before]
1. **Say it in chat, short** (at most 12 lines): the number of runs, cases and failures; then one line per cause worth reading: `<cause> · <count>x · <n> models · harness or model · <by harness, if the runs differ>` and, for each, the one-sentence likely mechanism. Add the lines "Cheapest next step" (for example "ask the failed cases again from Evals → Drift") when the Drift page would answer better than a new report. Numbers only from the scan.
2. **`NO_FAILURES=yes`:** say so and end: go to STEP 10 with `--choice none`. No question.
3. **Otherwise call `ask_user`** with the question "Write a report about these failures?" and exactly these options:
   - "Yes: the report and an ADR handoff for a stronger model"
   - "Only the ADR handoff (the plan for a stronger model)"
   - "No, this summary is enough"
   A free answer that asks for a change (a narrower scope, one suite) means: scan again with that scope and ask again.
4. **"No"** → go to STEP 10 with `--choice none`, then the 3-line closing answer (STEP 11). Do not write, create or edit anything.
5. **"Yes"** → continue with STEP 4 and write both notes. **"Only the handoff"** → continue, but skip STEP 6's report note and its sections (STEP 7): write only the handoff note (STEP 8), and use `--choice handoff` at STEP 10.

## 4. STEP 4: choose and gather evidence  [only after approval]
1. List the findings in order of count. Keep the findings that are **HARNESS-SUSPECT**, plus any model-specific one with 3 or more failures (it goes to "Harness or model" only). Drop the rest into "Not worth changing" with the reason.
2. For each kept finding call once: `run_command`: `python3 <H> evidence "<one trace path from its trace: lines>"`. Keep the output (it is already trimmed and masked). At most 6 evidence calls.
3. If the cause needs code knowledge, `grep_files` or `read_file` the file named in [[code-map]] for that cause (at most 4 files): you need the real error text or the real prompt wording to propose a specific change. If you cannot reach the repository, say so in **Method and gaps** and name files from the code map only.

## 5. STEP 5: names  [after approval]
`run_command`: `python3 <H> new --title "<what was scanned, 4 to 8 words>"`. Use the printed `FOLDER`, `TITLE`, `HANDOFF_FOLDER`, `HANDOFF_TITLE`, `DATE`, `YEAR` exactly.

## 6. STEP 6: create the report note  [after approval: "Yes" only]
`create_note(title=<TITLE>, folder=<FOLDER>, content=…)`:

```
---
type: report
topic: dev-research
kind: harness
skill: create-harness-findings-report
date: <DATE>
year: <YEAR>
folder: Research/Dev/Reports
area: engineering
status: incomplete
summary: "<one sentence: the top cause, how many cases and models it hits, and whether it is the harness>"
runs: <RUNS from the scan>
tags: [report, harness, evals]
---

# <TITLE>

## TL;DR
- Scanned <RUNS> runs, <CASES> cases, <NOT_PASSED> not passed.
- Top cause: <cause> (<count>x, <n> models): <harness or model>.
- <N> findings are worth a change, <M> are not.
- The handoff note for a stronger model: `<HANDOFF_TITLE>` (in backticks: a report links only its index).
```

## 7. STEP 7: the report sections  [after approval: "Yes" only; one `append_to_note` per section, each content STARTS with its heading]
`path=<FOLDER>/<TITLE>.md`, in this order:

1. `## Scope and data`: a table `Suite | Model | Reasoning | Cases | Not passed`, then one line each for: runs scanned, reruns included (and the rule that their rates are not compared), traces missing (a failed case without a trace file).
2. `## Findings`: one `### F<n> <cause>: <one-line title>` per kept finding, **in this fixed layout**:
   - **What happens:** one or two sentences in plain words.
   - **How often:** `<count>x on <n> models, <k> cases` (numbers from the scan).
   - **Cases:** the case ids.
   - **Evidence:** the trimmed trace from `H evidence` in a code block.
   - **trace:** the vault path of the trace file (from the scan).
   - **Likely cause:** one sentence, naming the mechanism (for example "edit_file's error does not show the nearest text, so the model retries the same edit").
3. `## Harness or model`: a table `Finding | Verdict | Why`. Verdict is **harness**, **model**, **case (bad test)** or **unclear**. The Why cites the numbers (models, cases, flaky or not).
4. `## Proposed changes`: a numbered list, one line each: `<finding> → <the change> → <file(s)>`. Smallest change first. Say which are one-line prompt edits and which need code and tests.
5. `## Not worth changing`: findings you dropped, each with the reason (one model only, flaky 1 of 3, a rubric problem, an unrealistic case).
6. `## Method and gaps`: the exact scan command, the date, what you could not check (no repository access, missing traces, small samples), and the limit "a pattern in one run is a lead, not a proof".

## 8. STEP 8: create the handoff note (ADR draft)  [after approval]
Read [[code-map]] first. Then `create_note(title=<HANDOFF_TITLE>, folder=<HANDOFF_FOLDER>, content=…)`:

```
---
type: adr
topic: dev
kind: harness-adr
skill: create-harness-findings-report
date: <DATE>
year: <YEAR>
folder: Research/Dev/Architecture
status: incomplete
summary: "<one sentence: the change and the proof>"
tags: [adr, harness]
---

# <HANDOFF_TITLE>

> A self-contained task for a stronger model working in the Arcana repository. It needs nothing from the author's notes.

## Status
Proposed (<DATE>). Not implemented.

## Context
- Arcana is a Kotlin terminal app (modules `core` and `app`) that runs local Ollama models as a chat and coding agent. Its eval suites (`arcana --eval <suite>`) measure whether a model finishes tasks with Arcana's tools.
- One paragraph: what was scanned (suites, models, runs, date) and how many cases failed. Numbers only from the scan.

## Problem
One sub-section `### P<n> <cause>` per finding that goes into a change: what happens, how often, the trimmed evidence (a code block), and why it is the harness, not the model.
```

Then append the remaining sections, each with its own `append_to_note` (`path=<HANDOFF_FOLDER>/<HANDOFF_TITLE>.md`), content starting with the heading:

- `## Decision`: for each problem, the exact change in one or two sentences ("make `edit_file`'s mismatch message print the nearest 3 lines and say 'read the file again'"). If there is nothing to change, write **"No change proposed"** and stop here (skip Tasks and Acceptance details).
- `## Consequences`: what gets better, what could get worse (other cases, token use, a changed system prompt makes older eval runs not comparable), and what must be updated with it (docs, Guide, Changelog, vault reference notes: see [[code-map]] rules, but write them out in plain words, without the link).
- `## Alternatives considered`: at least one per decision: for example "raise the step budget instead: rejected, it hides the loop", with one line of why.
- `## Tasks`: a numbered checkbox list the model can follow in order, each item `- [ ] <file path>: <what to change>`; the last items are tests, docs and the re-run. Use only real files from the code map or from your own searches.
- `## Acceptance`: the proof, in this exact layout:
  - **Command:** `arcana --eval <suite> --model <model> --thinking <level> --case <ids> --repeat 3` (one block per suite/model).
  - **Before:** the pass rate from the scan, for those cases.
  - **Expected after:** the pass rate that counts as fixed (all attempts pass, or a number).
  - **Must not regress:** the cases and suites that pass now, and `./gradlew test`.
  - **Compare as:** a first attempt, never a rerun.
  - **Then judge it on the Drift page:** after the change, run the command once, open Evals → Drift (`←→`); the change must show as **better** (or no case worse), not "within the noise"; cases it lists as "not proven" get `arcana --eval-topup <suite> --repeat 5`. Do not ask for more full runs than that.
- `## Evidence`: the trimmed, masked traces of every problem (copied from `H evidence`), nothing else.
- `## Constraints`: the owner's rules from [[code-map]] that apply here (written out, no link): every prompt text in `PromptCatalog`, no hidden tools, read-before-edit, few settings, docs and tests with the change, no commit or merge unless asked.

## 9. STEP 9: check the notes
1. `run_command`: `python3 <H> check "<FOLDER>/<TITLE>.md" --kind report` must print `REPORT_VALID=yes`.
2. `run_command`: `python3 <H> check "<HANDOFF_FOLDER>/<HANDOFF_TITLE>.md" --kind handoff` must print `HANDOFF_VALID=yes`.
A `no` lists `PROBLEM:` / `MISSING_SECTIONS=` lines: fix exactly those with `append_to_note` (a missing section) or `set_properties`, and **run the same check again after EVERY fix**. An `exit code 1` is not a crash, it means "not complete".
Then `set_properties(path=<report path>, properties="status: done")` and the same for the handoff note, only after both checks said `yes`.

## 10. STEP 10: finish  [REQUIRED: the one closing check; also the exit when nothing is written]
- **The user approved both notes:** `python3 <H> finish --choice both --report "<FOLDER>/<TITLE>.md" --handoff "<HANDOFF_FOLDER>/<HANDOFF_TITLE>.md"`.
- **Only the handoff:** `python3 <H> finish --choice handoff --handoff "<HANDOFF_FOLDER>/<HANDOFF_TITLE>.md"`.
  Both check the notes again, require `status: done`, rebuild the Dev Reports Index and print `FINISH_OK=yes`. On `no`, fix exactly its `PROBLEM:` lines and run it again.
- **The user declined, or nothing failed:** `python3 <H> finish --choice none` (writes nothing; it refuses if you passed a note).
- **No saved runs:** `python3 <H> finish --no-data [--suite S] [--model M] [--since D]` with the scope you used; it prints `FINISH_OK=yes` only when really no saved run matches.

## 11. STEP 11: answer
When notes were written, answer in at most 8 lines: how many cases failed, the top cause and whether it is harness or model, the number of proposed changes, and both note titles. Tell them: "To implement, give the handoff note to a stronger model together with the repository, or paste the note into a Claude Code session in the Arcana project." Never claim a fix works: nothing was run. When the user declined: 3 lines (what you found in one sentence, "nothing was written", and the Drift page as the next step if it fits). No data: the 4-line answer of STEP 2.

## 12. If something goes wrong
| Problem | Do this |
|---|---|
| `H count` or `H scan` finds no runs | Nothing to analyse: tell the user how to make runs, call `finish --no-data`, write no note |
| A failed case has no trace | Traces are kept for failed cases only; say "no trace" in the finding and use the scan's `details` text |
| A check says `no` | Read the `PROBLEM:` lines, fix those only, run the same check again |
| You cannot reach the repository | Name files from [[code-map]], mark them "not verified" in Method and gaps |
| The user wants one suite only | Use `--suite`; do not widen the scope on your own |
