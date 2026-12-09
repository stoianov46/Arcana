# 0018 · Drift: what changed in the eval results when Arcana changed

Status: **built and merged into `develop`** (2026-12-09, squashed from `dev-drift`), phases 1 to 4; phase 5 is open. The facts are in `docs/testing.md` (Drift), `docs/core-module.md`, `docs/data-and-config.md`, `docs/functionality.md`.

## Problem

An eval run costs minutes to hours, so runs are rare, and after every change to Arcana (a tool description, a nudge, a limit, an edit tool) the question is the same: did it help, and what is out of date now? Before this:

- A run recorded the **system prompt print** (`prompt <hash>` in its setup) and the suite fingerprint, nothing else. A change to a tool description, a prompt-catalog text, a step budget or the edit code left older and newer runs looking comparable when they were not.
- A rerun of the failed cases (0016, part 3) asked only some cases and carried the others over, so a run could hold cases from two Arcana versions without saying so.
- Nothing measured how much results move **with nothing changed** (3 attempts per case is noisy), so a one-case move was either ignored or over-read.
- Nothing said which saved results are still valid, so the only safe answer was "run everything again".

## Goal

Get everything the runs already saved can tell, so a new run is needed rarely and only for the cases that matter: say what changed, what it did against the noise, what is out of date, and the cheapest way to bring it up to date. Non-goal: a model asks nothing; no run starts by itself.

## Design

1. **The harness print** (`core/eval/HarnessPrint.kt`): four hashes, kept in `EvalRun.harness` as `tools · prompts · limits · build`. `tools`: names, descriptions and argument schemas of the tools of an eval box (notes box and the coding box). `prompts`: every text of the prompt catalog as in force. `limits`: step budgets and output limits. `build`: the commit, plus a short print of the diff when the tree is not clean (written by the Gradle task `buildInfo` into `arcana-build.properties`). The system prompt keeps its own print in the setup. `build` alone is the weakest signal (every commit changes it). A run continued after Arcana changed is marked `mixed` and left out. Runs made before are `not recorded`, never guessed.
2. **Provenance of carried cases.** `EvalRun.carried` lists the cases a rerun or recheck carried over, so they are not counted again under the new harness.
3. **The analysis** (`core/eval/EvalDrift.kt`, pure and tested): runs of the same test (suite, base model, reasoning, sampling, context, suite fingerprint) fall into *versions*, one per harness. Per change between consecutive versions: the parts that changed, each common case as fixed, broken, better or worse (an exact Fisher test on its attempts, "decisive" at p <= 0.10), McNemar on the cases that flipped, and a verdict: better, worse, both, within the noise, moved but not proven, not comparable. The **noise** is measured on pairs of runs under the same harness (reruns excluded: they were picked because they failed); a change needs more clear moves than the noise predicts, or 2 when no noise is measured yet. Search cases are left out (they do not depend on the harness).
4. **Staleness and the cheapest recheck.** Per test, the cases whose newest result was not made under the harness of now (`stale`); the failed or flaky ones are the cheap recheck, all of them the full verify. Both use the rerun machinery (`EvalRerun.recheck`): the model, reasoning, sampling and context are restored from the saved run, the other cases are carried over, and the result is a new whole run. It is not refused when the system prompt changed (that is the reason to check).
5. **The screen**: Evals → **Drift** (`screens/EvalDriftView.kt`): the harness now and the noise; the status of every test (current, outdated and since what, not recorded); what each change did, with the cases and the cases to top up (`--eval-topup`); the flaky cases; the cost of `f` (failed and flaky) and `v` (verify) against running the suites again. The skill `create-harness-findings-report` splits its findings by harness.

## Decisions

- A hash of what the model is *offered* (tools, texts, limits) rather than of the code: it is stable across commits that do not touch the harness, and it names the part that changed. The build part is there for what the other three cannot see (an `EditMatch` change), and is labelled weak.
- Unrecorded runs stay `not recorded`: attributing them to a harness by date would be a guess.
- No automatic run: the screen says what to run and what it costs.

## Phases

1. Harness print and provenance: built, tested (`HarnessPrintTest`, `EvalStoreSafetyTest`).
2. Analysis: built, tested (`EvalDriftTest`).
3. Drift page and the recheck: built, tested (`DriftPageTest`, `EvalRerunTest`), seen on screen.
4. Skill split by harness: built.
5. Open: a regression suite of sentinel cases chosen per changed part (so `v` need not ask every case); the code part of the build matched to the files a case uses; a chart of a case's pass rate over harness versions.

## Open questions

- Should a change of the harness print also be noted in the chat (so a prompt edit made in Settings says "older eval results are now out of date")? Related: 0017 (versioned prompts) records each prompt edit; the two should share the prompt print.
