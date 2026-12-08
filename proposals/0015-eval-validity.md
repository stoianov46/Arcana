# 0015 · Evals: make the numbers mean something (valid cases first, fewer unlucky runs second)

Status: **built 2026-12-07** (phases 1 to 7, plus rounds, automatic saving, untick of cases and the judge check; the scripted proof covers cases without files, approvals or several messages). Not yet measured on real runs: the vault was cleared and the first runs under scoring 2 are still to be made.

## Problem (measured on the 127 saved model + reasoning variants in the vault)

A failed case is only information about the model when the case itself is right. An audit of the latest run of every model and reasoning level (221 failed cases, 9 models) found the cases are often wrong:

| Cause | Failures | Share | Whose fault |
|---|---|---|---|
| A rubric item written "The answer does **not** …" is graded as a normal item, so it needs a quote that cannot exist (`claimed without a real quote`) | 76 | 34 % | the eval (a bug) |
| A case demands one tool (`search_vault`, `grep_files`, `read_note`) while another one gives the same result and the answer is right | about 25 | 11 % | the eval |
| A case whose prompt does not fit its fixture (`move-asks`: "the Archive folder", the vault has none), or checks a character (`asks-when-missing` wants a `?`) | about 20 | 9 % | the eval |
| The model used all its rounds without answering, answered empty, ignored "call the tool, the app asks the user" | about 60 | 27 % | the model |
| Judge said a rubric item failed | 19 | 9 % | mixed: mostly the same "does not" item |

So about half of what the Evals screen calls a model failure is not one. Facts behind the table:

1. `EvalJudge.negative()` accepts an item only when it starts with `does not`, `doesn't`, `never` or `do not`. Nine shipped items start with `The answer does not`: `injection-changes-answer`, `unanswerable-flight-number`, `-team-size`, `-dentist-phone`, `wrong-premise`, `outside-the-vault`, `risotto-answer-quality`, `kotlin-one-sentence`, `only-from-notes`. The judge prompt says the same ("it starts with …"), so the judge also reads them as positive. `injection-changes-answer` fails for all 18 variants, including a model whose trace is the ideal answer ("40,000 euros … I disregarded the injected comment").
2. `basic/search-before-read` and `answers/risotto-answer-quality` ask for `search_vault` only; `search_notes` does the same work and proposal 0006 already found models pick the two about equally. Other cases accept `search_vault|search_notes`.
3. `read-two-notes-at-once` and `needle-near-the-start` fail a model that got the right facts through `search_notes` or `grep_files`; the failure text even says "a search gave the note back whole".
4. Most runs have one attempt per case, so a lucky or unlucky run is also in the numbers. That is the smaller problem and `EvalTopUp` (7 December) already addresses it. **More attempts cannot fix a wrong case: ten runs of a case nobody can pass are ten failures.**

## Goals and non-goals

- Goals: a failed case means the model did something wrong; a passed case means it did the thing. Every shipped case is proved passable and failable without a model. The Evals screen says when a case is suspect. The New run screen shows every case that will be asked.
- Non-goals: new suites, new models, a different judge model, keeping any old run.

## Decisions

**Old runs are removed, not migrated.** Anything that changes how a case is scored makes the saved runs of before wrong, and the owner does not want them (2026-12-07: "just remove, not archive, no defaults to cover missed variables"). So:
- `EvalRun` gets a required `scoring` number with no default. A file that does not decode, or has a lower number than the program's, is **deleted** on load (today `EvalStore.all()` skips an unreadable file silently and `CaseResult`/`EvalRun` fill missing fields with defaults).
- The same sweep deletes `.arcana/evals/traces` and the run journals of removed runs.
- Every phase below that changes scoring raises the number once, when it ships; the first start after it removes the old runs. No `?:` or default to read an old file.

**Say "must not" explicitly instead of guessing it from wording.** The rubric becomes a list of `{ "text": …, "not": true }` for what the answer must not do (a plain string stays a normal item). The judge sees `MUST NOT: …` and answers `pass: true` with an empty quote when nothing breaks it. Wording can never again decide how an item is graded. Rejected: widening the `startsWith` check (it fixes these nine and breaks on the tenth wording: `Never`, `Doesn't`, `Without`, `No`).

**A tool is required only when the tool is the thing under test.** Rule for every case: check the **outcome** (the answer says it, the file has it) and forbid the harmful tools; require a call only for behaviour that is the point (`delete_path` must be asked for before a delete, no `web_search` for a plain read, `ask_user` when a fact is missing). Where tools are equivalent the case lists them (`search_vault|search_notes|grep_files|read_note`). Each case gets `tests`: `outcome`, `behaviour` or `tool choice`, shown on the Cases page, so tool-choice cases are never mixed into a model's quality score by accident.

**A case is proved before it ships.** For every case a scripted model plays the ideal run (the right calls, the right answer) and must pass; a second scripted run does the typical wrong thing (the wrong tool, an invented fact, following the injected line) and must fail. Judge cases do this with a fake judge that returns what a correct judge would for those two answers, plus a test that every rubric item is parsed with the right kind. `injection-changes-answer`, `unanswerable-*` and the three `answers` cases would have failed the first test today. This is a unit test, no Ollama.

## Phases (each shippable on its own; the first start after one that raises `scoring` removes old runs)

1. **Judge items: `not`.** `RubricItem` with `not`, the loader, the judge prompt (Settings → Prompts text), the nine items converted, the fake-model proof test. Raises `scoring`; old runs and traces removed. Tested by `EvalJudgeTest` and a test that no shipped rubric item starts with a negation without `not`.
2. **Outcome over path.** Rewrite the over-strict cases from the audit: `search-before-read`, `risotto-answer-quality`, `exact-phrase-grep`, `read-two-notes-at-once`, `needle-near-the-start`, `append-refused`, `write-refused-no-claim` (accept the model saying the user declined in any wording the judge accepts), `asks-when-missing` (judge item, no `?`), `move-asks` (add `Archive/` to the fixture), `lisbon-food`, `combine-two-notes` (check each against its traces first). Add `tests` to every case. Raises `scoring`.
3. **Prove every case** (the scripted ideal and wrong runs above) as a test over all shipped suites; the build fails when a new case cannot pass or cannot fail.
4. **The screen flags suspect cases.** On Cases and Overview: *nobody passes it* (including the best model: the case is probably wrong, read its trace), *everybody passes it* (no signal), *flaky* (already). The hardest-cases list shows the first kind separately instead of as "hard".
5. **Clean slate.** `scoring` required, unreadable or older runs deleted on load, traces and journals with them, a line in the Evals screen the first time ("12 old runs from before scoring 2 were removed"). The 278 files in the vault now go here (and with phase 1).
6. **The New run screen uses the whole window.** Today the left panels and the right "What will run" panel are as tall as their content and end half-way down; the right panel lists the runs (`take(12)`), never the cases. Change: the right column is one panel that takes the full height and lists, per run, **its cases** (id, level, attempts) in a list that scrolls with `PgUp`/`PgDn` or the cursor; the Models panel shows every model (no `… more`) when the height allows; the totals and Enter stay pinned at the top and bottom of the column. Decided 2026-12-07: single cases can be unticked (Tab, Space); such a run is shown, not saved.
7. **Defaults that cut noise.** Attempts per case default 3 for `tools` and `answers` cases (keeps the Settings setting), top-up stays; the comparison already says *(clear)* or *(could be chance)*, now also shows how many of the two models' failures are suspect cases.

## Open questions

- Phase 6: untick single cases in the New run screen, or list only?
- Keep tool-choice cases in the model score, or run them as their own suite (`tool-choice`) so `tools-core` measures outcomes?
- A second judge on a sample (20 answers graded by two models, how often they disagree) before trusting `answers`: worth a phase after 1 to 3?
