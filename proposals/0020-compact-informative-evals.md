# 0020 · A compact eval set that still tells you something

Status: **draft** (2026-12-11), for the owner to verify. Built so far (uncommitted code, 2026-12-11): phase 2b (the `skills-hard` suite, five cases, proof tests, not calibrated on a real model) and the part of phase 1 that keeps the first passing attempt of a skill or coding case as a trace and shows `calls N (the case needs M)`. Everything else is not built. Phase 6 of [0019](0019-eval-isolation-and-skill-cases.md) (the balance audit) turned into this proposal after a deeper look at the saved runs and at published practice.

## Problem

The owner wants **few cases that are very informative**. 113 cases (104 + the 9 of the `skills` suite) take about 70 minutes per model, and most of them no longer say anything about the models.

Checked on the 165 saved runs in the owner's vault (latest run per suite, model and reasoning level; 12 configurations, about 5 distinct models; `EvalRun.results`, read-only analysis, 2026-12-11):

| Finding | Numbers |
|---|---|
| Saturation | 57 of 104 cases passed for every one of the 12 configurations; none failed for all. The best configuration scores 1.00 on 10 of 11 suites. `conversation`: 7 of 7 cases always pass |
| Time | tools-core 18.2 min per model, coding-hard 12.4, coding 12.2, the other nine suites 0.8 to 5.2; about 70 in all. The 20 always-passing tools-core cases are about 10 of its 18 minutes |
| Noise | cases that passed some attempts but not all: tool-choice 7 of 24 (29%), coding-hard 9 of 60 (15%), basic 5 of 65 (8%), tools-core 14 of 384 (4%). With 3 attempts a pass rate can only be 0, 33, 67 or 100%; gaps of 0.03 to 0.07 between models are inside that noise |
| Duplicates | cases with the same failure pattern across models: `append-approved` + `search-two-topics` + `edit-approved`; `search-before-read` + `no-guessed-paths` + `no-web-when-off`; `no-shell-for-reading` + `move-asks`; `risotto-answer-quality` + `only-from-notes` |
| Few cases carry the ranking | a greedy pick of 5 cases reproduces the model ranking of all 96 at rank correlation 0.97, 10 cases at 0.995. First picks: `octopus-benchmark`, `needle-near-the-end`, `write-approved`, `find-the-fault-by-running`, `read-two-notes-at-once`. **In-sample, on about 5 distinct models: a hint, not a proof** |
| What real use showed | the failures of the 70-minute `mxhxzk681ynb` run (thinking-heavy rounds, an empty reply after 14 minutes, a 22-call loop, a write over an edited file) and the skill gate loop (60 messages) are **not measured**: the suites are short (8 to 25 steps), pass/fail only (time and tokens are recorded but never scored), with clean inputs |
| Coverage gaps (as far as known, not re-audited case by case) | long-horizon work (> 25 steps), context compaction, loop handling, web research and report quality, the memory tool, `todo` and `ask_user` flows, images, efficiency |

### First run of the `skills` suite (2026-12-11, qwen4:35b-a3b-iq3_xxs, default reasoning, `isolation: os-sandbox`)

27 of 27 attempts passed, every one with all required steps done and **no step sent back by the gate**. Every attempt used exactly the minimum number of calls (linear 8, long 20, verbatim 4: the case's steps and nothing else), including `skill-error-fix` (2 more calls: the folder it had to create and the second `analyze`). Cost: about 23 minutes and 2.7 million tokens for one model (`skill-long` alone 295 s, 688k tokens). So for the best model the suite is a ceiling, as the rest of the suites are: it says nothing until a weaker model (qwen3.5 9b, gemma4 26b, a `think=false` run) is run on it. What it did show: the jail records `os-sandbox`, the cases run end to end in a real run, and the error-then-fix path was exercised. What could not be analysed: a **passing** attempt keeps no transcript (`trace` is empty), so the order of calls, the narration and the waste inside an attempt are not visible; only failed attempts keep their messages. That conflicts with "read the transcripts" and is decision 9.

**Second run (qwen3.5:9b, the weakest configuration in the vault, same day): also 27 of 27.** The only difference from the best model is `skill-quoted-path`: 10 calls instead of 8 in the attempts (its detail shows `10 calls`, so two extra calls, most likely the unquoted path failing once; not confirmed, the sequence is not kept). So the suite does not tell the best and the weakest model apart. The reason is in the cases, not in the models: every skill is a **scripted, checklist skill**, as real skills are written for weak models. The script prints each section and the next command, the skill lists exact commands, and the model only copies. That tests the harness (the gate, the jail, `create_note`/`append_to_note`, the quoted-path match: all of it works) and not the model's ability to follow a skill that needs judgment. By the Anthropic definition this is a **regression suite**, to go to the guard tier, not a capability suite. A capability version needs steps the script does not do for the model: choosing among files or values, a step the skill describes but gives no command for, a user request that changes a parameter midway, a wrong or missing input the skill tells it how to handle, text the model must write that a deterministic check can still verify (the numbers from the script must appear in its own summary), a longer context with distractor notes and a second skill that is similar. That is phase 2b.

## What good practice says (and where this plan goes beyond it)

The Anthropic article "Demystifying evals for AI agents" (read in full, 2026-12-11: anthropic.com/engineering/demystifying-evals-for-ai-agents) says, in short:

- Capability evals start at a **low** pass rate (a hill to climb); regression evals sit near 100%; high-pass capability evals **graduate** into the regression suite. An eval at 100% gives no signal for improvement.
- Start with **20 to 50** simple tasks **from real failures**; larger and harder suites later, to see smaller effects. No upper bound is given.
- Grade **what the agent produced, not the path**; build in **partial credit**; deterministic graders where possible, LLM graders where necessary; a judge should be able to say "Unknown", grade one rubric dimension per call, and be calibrated against humans.
- A **reference solution** proves a task is solvable; a 0% pass rate over many trials usually means a **broken task**; test both when a behaviour should and should not occur.
- **pass^k** (all k trials succeed) for agents where consistency matters; the article names no trial count.
- **Read the transcripts** to know whether graders are fair; each trial in a **clean environment**; track tokens, turns and latency.

Other sources used (secondary summaries, not read in full): Miller, "Adding Error Bars to Evals" (arXiv 2411.00640: compare models by **paired per-question differences** with a standard error, not by difference of means); tinyBenchmarks (arXiv 2402.14992: about 100 well-chosen items predict full-benchmark accuracy within about 2% using item response theory); the Agentic Benchmark Checklist (arXiv 2507.02825: outcome validity and task validity; flaws found in 7 of 10 well-known benchmarks); tau-bench (pass^k drops fast as k grows).

Not from Anthropic, added here: choosing cases by how well they reproduce a model ranking (tinyBenchmarks' goal, not Anthropic's), and calling gaps inside the noise a **tie** (Miller). The article says nothing on error bars and nothing on keeping a suite small.

## Decisions (recommended)

1. **Two tiers, nothing deleted.** *Headline* (capability, the default run, about 35 cases, about 25 to 30 minutes per model) and *guard* (regression, about 50 cases, run after a harness change or for a new model). A case that always passes graduates to guard; a guard case that starts failing is a regression.
2. **The headline tier must be hard.** At least a third of its cases are ones where today's best model passes about half of the attempts (long-horizon tasks and replays of real failures). Picking only by ranking power would give a comparison set, not a hill to climb.
3. **Partial credit** on cases that have parts: tests passed of total (coding), steps done of total (skills), rubric items met (answers).
4. **Efficiency is a result**: rounds, tokens and minutes next to each case and suite, and a budget (`strictRounds` exists) on some cases.
5. **Reliability and noise**: pass@1 and pass^k (k = attempts) side by side; a model comparison is paired per case with a confidence interval, and a gap inside it is shown as a tie. Attempts per case adapt: one for a case that passes for everyone, five or more for a flaky one.
6. **A validity gate in CI**: every case must fail for a model that does nothing and for one that acts wrongly (coding and skills already do); cases with a reference solution say so.
7. **Judge** (answers suite only): an "Unknown" option, one rubric item per call, and an occasional human check recorded in the run.
9. **Keep the call sequence of every attempt, passing ones too** (tool names and short arguments, results cut, no model text; a few kilobytes per case), and show "calls vs the minimum the case needs" as an efficiency number where the case has a known minimum (the skill cases do). Without it a passing run cannot be read, and a ceiling run cannot be told from a lucky one.
8. **A routine, not a project**: after each run the analysis skill lists cases that never fail, always fail or flip, and the failed transcripts of any new suite are read before its score is trusted.

## Phases

1. **Results first** (adds information, removes nothing): pass^k, steps and minutes, calls against the minimum, the kept call sequence of passing attempts, partial credit, paired comparison with ties, in the CLI table, the run page and Compare. Test: golden runs from the saved ones; a made-up pair of runs 0.03 apart is shown as a tie, a pair 0.3 apart is not.
2b. **A capability version of the skills suite** (4 to 5 cases, from the list in the second run above), calibrated so the weakest configuration in the vault fails about half of the attempts; the nine existing cases move to the guard tier. Built only after phase 1 (to see the difference), checked by running qwen3.5:9b and one stronger model.
2. **Replays of real failures** (4 to 6 cases, long-horizon): the thinking-heavy run, the repeated-calls loop, a write over an edited file, an empty reply after long thinking, the skill gate loop. Via `regressions.json` where it fits. Each has a reference solution and passes the validity gate. Baseline run on at least two models; failed transcripts read.
3. **Validity gate** in CI for every suite (do-nothing and wrong-action models).
4. **Tiers**: `tier` on a suite or case (`headline` / `guard`), the Run page and `--eval` default to headline, a switch for guard or both; the fingerprint ignores the new field while it has its default (as `skill` does), but moving cases between suites changes those suites' fingerprints **once**: Drift shows it as a new variant.
5. **Merge the duplicate groups** above into one case each (proof by the validity gate first; the cases' history is kept in the guard suite, not deleted).
6. **Adaptive attempts** and the judge changes.
7. **Review**: the owner verifies the list of cases per tier before anything moves; the analysis skill gets the "never fails / always fails / flips" step.

Each phase ships alone; phase 1 and 2 first (they add information).

## Open questions (for the owner)

1. The headline size: about 35 (this plan) or smaller? Five cases already carry most of the ranking, but they say nothing about *why* a model fails; the guard tier and the headline's hard cases do.
2. Is a run of the guard tier required before a release, or only on request?
3. Partial credit in the score (mean of parts) or only shown beside pass/fail? Showing it first is the safer start.
4. `conversation` (7 of 7 always pass): move the whole suite to guard?
5. Is the selection method (greedy by ranking power on 12 configurations) good enough, or should the cases be chosen by hand from the table above? Item response theory needs more distinct models than the 5 available.

## Not covered

- A small set ranks models; it does not tell which part of the harness broke. That diagnosis is the job of the guard tier and of Drift.
- No human calibration of the judge exists yet; phase 6 only adds a place to record one.
- Linux without a sandbox and `bwrap` stay as in 0019.
