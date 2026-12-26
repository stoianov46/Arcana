# 0027 · Evals: what is left to build

Status: **proposed** (26 December 2026). Collects the open parts of the eval proposals 0012 and 0017 to 0021 and 0025, and of two vault ADRs (eval climb support, speed bench). Those files were removed; their built parts are described in [docs/testing.md](../docs/testing.md), their full text is in git history before this change. The order of work is in [0028](0028-roadmap.md).

## 1 · Read a change: keep or revert

Checked on 26 December: `EvalCheck.compare` takes `holdoutIds` and prints a separate verdict for the held-out cases, but `Cli.check` (`app/src/main/kotlin/Cli.kt`) calls it without them, so that verdict never appears.

- `Cli.check` collects the held-out ids of the headline cases it runs, keyed `suite/caseId` as `EvalCheck` builds them (bare case ids would compare nothing).
- `EvalCheck.Report` gains a one-line suggestion, printed next to the exit code and never a gate:
  - overall better, held-out not worse: keep;
  - overall better, held-out worse: revert (the gain is on the cases it was tuned on);
  - overall not better, held-out better: keep;
  - an interval spanning 0 with a mean near 0, or too few cases: undecided, with the number of paired cases.
- Before the reference runs, say what the headline set can resolve: paired cases in common, the width of the 95% interval at that number, the smallest change worth detecting. Reuses `EvalInsight.pairedOf`.

Not built on purpose: a loop that edits prompts by itself, climbing harness code, generating cases.

## 2 · Prompt history, and the prompt as a variant

One text per prompt exists today (`PromptCatalog`, `AppConfig.promptOverrides`); editing replaces it. `EvalSetup.describe` already writes a short prompt hash into a run, and Drift and rerun read it, but `EvalStats` does not split variants by it.

- **Phase 1, history.** `PromptStore`: `<arcana>/prompts/<id>/v0003.md` plus an index (time, note); `config.json` keeps only the active version per id; the built-in default is version 0; `PromptCatalog.text(id)` stays the one reader. Existing overrides become version 1. A version is written when the editor closes with a changed text; all versions are kept. Settings → Prompts gets a History row: newest first, diff to the active one, one key to activate. Atomic, private writes.
- **Phase 2, eval identity.** A different prompt hash is a different variant, as sampling is; the hash covers the template, not the filled text; Compare shows the changed ids only when two runs differ; older runs say "prompt not recorded".
- **Later.** Flag a built-in default that changed with an Arcana update (never replace an edited prompt); named sets per model.

## 3 · Speed benchmark (`arcana --eval-speed`)

Speed stays a measurement, never a graded case. Runs already give generation tok/s; prompt reading speed is parsed by `WireChunk` and dropped by `OllamaEvalModel`.

- `SpeedBench.kt` (pure, testable): prompts of 0, 1k, 4k, 16k and 64k tokens, replies of 64, 256 and 1024 tokens, 3 repeats, a warm-up not recorded.
- Filler is unique word-indexed sentences: repeated text would hit the cache.
- `OllamaClient.chat` gets an optional `maxTokens` (`num_predict`).
- Results in their own folder `<data>/evals/speed/`, so they never enter the tok/s of capability runs. Output is a table; no screen in the first version.

## 4 · Keep the set able to tell models apart

- **Recalibrate** after the real-task cases (`coding-agent`). Last recorded Range (20 December): *narrowing*, top model 82%.
- **Balance audit** of `tools-core` and `answers` from saved runs: a list of proposed edits; nothing is removed without the owner's approval.
- **Sentinel set:** a few regression cases chosen by the part of the harness that changed, so a recheck need not ask every case; the code part of a build matched to the files a case uses; a chart of a case's pass rate over harness versions.
- **A harder rung** per headline family when Health says NEW LEVEL or on request: a new id, held out, never renaming a shipped one; headline only if it separates the baseline models.
- **Fresh seeds** (on request only): 6 attempts per rung; flag a model at Fisher p < 0.05 with a lower rate than on the shipped seeds. Stored apart, never counted in the headline.
- **Guard candidates** of the `abilities` suite: promote by Recalibrate after baseline runs.
- A new case is added only by removing equal eval time.

## 5 · Later, smaller

- **AI analysis in Evals → Custom.** The tab has only the rule-based verdict. A panel where an analyst (any model or the Oracul, chosen effort) explains it, labelled *AI opinion*, never overruling it; sent in layers that fit its context (scores, then failed cases, then traces, saying what was left out); ask before traces leave the computer; kept in the data folder.
- **Judge changes** (an "unknown" answer, one item per call, a human check). They change what an answer scores, so every saved run goes.
- **Compare screen:** cost per success and rows per ability.
- **Attempts decided from history** instead of a fixed number.
