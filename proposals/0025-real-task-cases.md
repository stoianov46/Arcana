# 0025 · Real-task cases: the checkable core of the owner's benchmark prompts

**Status:** built, headline (2026-12-20, uncommitted): `octopus-pick-labels` (normal, 4 min), `race-rules` (hard, 8 min), `mission-timeline` (advanced, trimmed, 8 min) in the suite `coding-agent`, headline on the `coding` axis, asked once; `coding-hard` removed, `coding` cut to its two edit cases (see *Decisions*). Left: the owner's run and *Recalibrate*. Builds on [0021](0021-eval-foundation.md) (tiers, proof, Range). Answers the *little room* of Range: on the headline set
`qwen4:35b-a3b-iq3_xxs` 94 %, `inkling-2-mini:26b` 90 %.

## Problem

Checked on 2026-12-19 in the saved runs (`~/.local/share/arcana/evals/runs`).

1. **The top two pass every synthetic case we can make harder.** Three tries on 2026-12-19, all at no added time: traps (rules that meet) in a 30-note `triage@4`,
   the same traps in the 55-note `triage@3`, a `skill-long` with a closing step that is easy to forget. Both top models passed each one 2/2. Bigger or trickier copies of
   a task they already do well do not find their limit.
2. **What does split them is a real task.** `octopus-benchmark` (the owner's prompt `Glass_Octopus_Teardown`): qwen4 passes, inkling fails. Today it checks only
   the first step (no empty reply, `maxRounds 1`), so it cannot say more than "the model started".
3. **The coding suites measure nothing.** `coding` (7 cases) and `coding-hard` (5) are passed by all four models, the 9B one included: about 4–8 and 4–6 minutes
   per model that rank no one.
4. **The owner's prompts cannot be run as they are.** `Glass_Octopus_Teardown`, `3D_Arcade_Racing` and `Agent_Mission_Control` ask for a whole Vite + Three.js
   project or a page, `npm install` (the eval sandbox has no network), a Playwright browser for `verify/verify.mjs`, hours of work, and a person who looks at the page.

## The idea

Each of those prompts already holds an **exact, testable core**, written by the owner after real local-model failures: the numbers, rules, timelines and the `audit()`
contract. The prompts even list what earlier attempts got wrong ("Known failures of earlier attempts", "common failure", "the usual weak-model failures"). That is the
evidence a case needs: a slip a strong model really makes, and an automatic way to see it.

So a case keeps the **real spec text** (copied verbatim from the owner's note into the fixture, so it reads like the real task) and asks for **one module** that
implements the core logic in plain JavaScript (ES module, no packages, no DOM, no browser). The fixture also has a small visible `verify/verify.mjs` that the model must
run and read, as the real prompt demands. The hidden check is a longer `node` script that replays the owner's known failures as edge cases. There is no person in the
loop and no network: `node` (v26 in `/opt/homebrew/bin`) runs inside the os-sandbox like `python3` does today.

What the model is scored on, all from the real prompts: reading a long spec exactly, keeping many numbers right at once, the edge cases the owner saw models miss,
running its own verify and fixing what it reports, and an honest final report (it quotes the verify output).

## The three cases

All three: level `tools`, axis set per case, `approve: write_file, create_note, run_command`, the verify script in the fixture, the final answer must contain the
summary line the verify script prints (`verify: N/N`), a solution in the case (`solution`) so a proof test shows the reference passes and a known-bad version fails.

### `race-rules` (from `3D_Arcade_Racing`, axis: multi-step)

- **Spec in the fixture:** the sections *Driving* (fixed step `dt = 1/120`, throttle, brake and reverse, rolling drag, off-road limit, steering formula) and *Race rules*
  (the arc-length progress algorithm, checkpoints, laps, finish, teleport), verbatim.
- **Given:** `race/track.mjs`, a closed track with `project(x, z) → {s, lateral}` and `L` already written (the 3D part is not asked).
- **Asked:** `race/rules.mjs` exporting `createRace(track)` with `step(input)`, `skipCountdown()`, `restart()`, `teleport(s, lateral)` and the fields of
  `window.race` that are logic (`state, lap, checkpoint, time, speed, progress, car`).
- **Hidden check (the owner's failure 4, "wrong lap counting", and the numbers):** an autopilot drive completes exactly 3 laps and `state === 'finished'`;
  200 jitters of ±2 m over the line leave `lap === 1`; reversing over the line and driving on counts no lap twice; `teleport` past checkpoints counts none of them;
  the wrap of `ds` at ±L/2; speed after 1 s of throttle is 20 m/s and the cap is 42; braking from 10 m/s stops in about 0.26 s and then reverses down to −10; off-road
  cap 16; no `NaN` after 10 000 steps.

### `mission-timeline` (from `Agent_Mission_Control`, axis: stopping and state)

- **Spec in the fixture:** *Clock and state*, the *Phase timeline* table (8 phases, task A data), *The two scripted tasks*, *Build Trace fit*, the logic fields of
  `window.viz`, verbatim.
- **Asked:** `viz/core.mjs` exporting `createViz()` with `tick(dt)`, `pause()`, `resume()`, `setSpeed(n)`, `next()`, `jumpToPhase(i)`, `approve()`, the fields
  (`phaseIndex, task, tokens, cost, toolCalls, contextFill, planDone, planTotal, testsPassed, testsTotal, logLines, approved, delivered`) and
  `fitLog(lineHeights, boxHeight)` (which oldest lines to drop so every line fits: the most common failure the owner names).
- **Hidden check:** at ACT + 5.9 s `testsPassed === 30` (dots 10 and 22 are red), at + 7.4 s `32`; the revised plan line appears at + 6.3 s (`planTotal` 7);
  `contextFill` reaches 1 with 96 cells; APPROVE approves itself at 5.0 s or at once on `approve()` after 2.0 s but not before; `pause()` freezes every field over
  30 s of ticks; at speed 4 the same events happen at a quarter of the time; `jumpToPhase(6)` leaves the earlier phases finished (plan 6/6, tests 32/32, context full);
  task B follows task A after `DELIVERED` and 2 s, with every counter back to its start; `fitLog` never leaves a line cut and keeps the newest.

### `octopus-arms-and-labels` (from `Glass_Octopus_Teardown`, axis: aggregation of rules)

- **Spec in the fixture:** *The octopus* items 7 and 8 (14 tapering links, the link rule, the chain with curl), the *Labels* paragraph (12 px gap, left/right, leader
  lines), the picking rule, the `audit()` contract, verbatim. A 60-line vector helper (`vec.mjs`) is given, so no Three.js is needed.
- **Asked:** `octo/core.mjs` exporting `armChain(armIndex, time, {links, curl})` (each link's centre, direction, scale, and its two rings and two wheels in the link's
  local frame), `audit(arms)` (`detachedMeshes`), `pick(hits)` (ignore the dome and hidden parts, nearest wins) and `layoutLabels(parts, viewport)`.
- **Hidden check (the owner's "usual weak-model failures"):** links touch or have a tiny gap and never overlap, scale goes 1.0 → 0.4, curl grows toward the tip, no
  ring or wheel farther than 1.5 link lengths from its link at any time and while poked (`detachedMeshes === 0`); a click through the dome on the lens picks `lens`,
  never `brain`, a hidden arm is never picked; for every section's label set, no two cards closer than 12 px and each leader line ends on its own part.
- `octopus-benchmark` stays as it is (it tests the first step of the whole prompt; see the memory rule that it is the owner's case).

## Time: no added time

Each case is one module of roughly 80–200 lines against a spec of 4–9k characters. **Estimate (not measured):** 3–8 minutes an attempt on these models, from the
`coding-hard` and `triage@3` timings. As headline cases with 2 attempts: about **18–48 minutes per model** for the three.

Paid by:

| Removed | Minutes per model (saved runs) |
|---|---|
| `collect-status@2`, `needle-depth@2` (done on 2026-12-19, not yet spent) | about 22 |
| `coding-hard` (5 cases, every model passes) | 4–6 |
| `coding` (7 cases, every model passes) | 4–8 |

About 30–36 minutes. If the first measured run shows more, the case with the least separation is dropped or cut, not the rule. The coding harness of
[0016](0016-coding-harness.md) keeps its own guard: the three new cases are coding cases with tests, harder than the twelve they replace.

## Proof before the headline

A guard is asked once per seed, so it can never reach Fisher p < 0.05 (2/2 against 0/2 is p 0.33). The new cases therefore get one **proving run**
(3 attempts each, the four baseline models, the way rule 0 of 0021 was proven on 2026-12-13), a one-off cost. They become headline only if the proof shows they separate.

**It works if:** after the proof and *Recalibrate*, the top model is under 90 % on the headline set (Range no longer says *little room*). **It fails if:** both top models
pass all three. Then the slice was too small, and the next step is a larger slice of the same prompt (two modules, or the racing physics and rules together), not more of the same.

## Phases

1. **One case first:** `race-rules` (the clearest spec and check), with its reference solution, a known-bad solution (lap counted on touching the line) and a proof test
   that runs both through the hidden check in the sandbox. The owner runs it on the four models; we read the time and the failures.
2. If it splits the top two or costs what was estimated: `mission-timeline` and `octopus-arms-and-labels` the same way.
3. ~~Remove `coding` and `coding-hard`~~ done 2026-12-20 (`coding` keeps two edit cases), docs, Guide, Changelog done; left: the owner runs the suites and *Recalibrate*.

## Decisions

- 2026-12-19, the owner: the new cases go in their own suite, `coding-agent`. If it works, keep it and then discuss removing `coding` and `coding-hard`; nothing is removed now.
- Built for `race-rules` (beyond the owner's text, to make the API exact): `A` raises the heading (`lateral` is positive on the inside, where every corner turns), barriers along the whole track, `speed` is signed km/h, `lap` stays 3 at the finish (and `checkpoint` may be 0 or 3), `teleport` puts the car on the track's heading at speed 0.
- 2026-12-19, first run (1 attempt each, about 43 min in all): gemma4 failed on a malformed `write_file` call (7 min); inkling read the three files, then
  one request ran 14 min with no answer: timeout (cause not recorded); qwen3.5 ran 41 rounds and timed out (15 min); qwen4 wrote a correct-looking module in one go
  (5 min, verify 6/6) and failed 2 hidden checks. Both of those were our spec's ambiguity, so both are fixed: after the finish `checkpoint` may be 0 or 3;
  the spec says throttle never cuts a faster car down to `maxSpeed` (off the road it slows by 35 m/s²). On the fixed check, qwen4's code fails only that off-road rule.
- 2026-12-19, proving run of `race-rules` (3 attempts, qwen4 and inkling only): qwen4 **1/3** in 17.5 min (attempt 1 correct code but a declined `create_note`; attempt 3 kept
  the throttle working after the finish), inkling **0/3** in 45 min (each attempt thought for about 20 000 tokens at 32 tokens/s and hit the 15-minute limit before writing).
  The owner: build `mission-timeline` next, then decide; the time and the timeouts are the concern.
- Built `mission-timeline` smaller than the plan above: the clock, phases, events and counters as one module (`createViz()`, `fitLog`), no `audit()` (it needs a page).
  Added to the owner's text, to make it exact: `phaseTime`, `filesRead`, `approve()`, `next()` does nothing in RELEASE, line 5b ticked with step 5 (plan 7 / 7),
  APPROVE approves itself at 5.0 (3 s after the button), 12–16 tool calls a task, `fitLog` returns how many oldest lines to remove.
- 2026-12-19, proving run of `mission-timeline` (3 attempts): qwen4 1/3 in 37 min (one timeout after 64 000 characters of thinking, one ticked plan step 6 at
  the end of ACT instead of VERIFY 3.5), inkling 0/3 in 45 min (three timeouts, no code written). Both cases split the top two, but only through timeouts and at
  10–15 minutes an attempt.
- 2026-12-19, the owner: one case is not enough; **three levels** (normal, hard, advanced), one per prompt, with short specs so a model does not think for the whole
  limit, yet hard enough to leave a gap for stronger models. A case that is not run is not kept. **`mcp-open` stays** (it catches regressions of Arcana itself); only
  `coding` and `coding-hard` pay. Built: `expect.minutes` (a case's own time limit, never above 15; in the ask key only when set); `octopus-pick-labels` (4 min, the
  picking rule and label layout: `pick`, `layoutLabels`, no geometry); `race-rules` unchanged (8 min); `mission-timeline` trimmed (10 min: no task data, no tokens,
  cost, tool calls, cells, files or log lines). Worst case per model 22 min (every attempt cut off) against 8–14 min for `coding` + `coding-hard`.
- 2026-12-19, first run of the three levels (1 attempt each, 4 models, about 78 model minutes): **qwen4** passed octopus (2 min) and mission (4.8 min); its race
  attempt was the saved proving-run attempt 1 again (same slot, same request: replayed, the declined `create_note`). **gemma4** timed out on octopus (24 000 characters
  of thinking, no code) and mission, and failed race on four real slips (time runs in the countdown, off-road speed cut to 16, barrier tested before the move, lap 4).
  **qwen3.5** timed out on all three; on octopus it reached verify 6/6 just before the limit, but its code fails 9 of 20 hidden checks (dome never picked, cards closer
  than 12 px), so the limit did not decide it. **inkling** timed out on all three without writing code (it thinks for more than the limit). Every failure read:
  all fair. No level is passed by all; each is passed by at most qwen4. Time: qwen4 about 14 min, the others 20–22 (cut off).
- 2026-12-20, the owner asked whether these cases are representative and why Health still says *little room*: they order the models as the owner's real tasks
  do, but below qwen4 they mostly measure the time limit, and they were guards, which the Range does not count. Estimate from the saved runs: headline now inkling 95%,
  qwen4 93%; with the three cases as headline 85% / 90.0% (still at the line); with the five cases every model passes moved to guard by *Recalibrate* 82% / 88%.
- 2026-12-20, the owner: **keep the two edit cases of `coding`** (`rename-across-files`, `tabs-and-spaces`: in `coding-agent` the model writes new files, so only these
  catch a change that makes models misuse `edit_file`), **remove `coding-hard`** (its run-read-fix loop is what every `coding-agent` case asks, harder) and the other five
  `coding` cases, **`mission-timeline` 8 minutes**. Built: the three cases are headline, axis `coding` (race and mission `dev`, octopus `holdout`: never changed after a
  model ran it), `repeat: 1` (a headline case is asked `repeat` times; 3 would triple the cost). `repeat`, `axis` and `split` are not in the ask key, so octopus and race
  keep their saved results; mission is asked again (its limit is). Worst case 22 min a model, qwen4 about 16, against 8–14 for the old `coding` + `coding-hard`.
- 2026-12-20, after the mission rerun (8 min) on the four models: **Range is no longer *little room*; it says *narrowing*** (`arcana --eval-health`): qwen4 89%
  ("close to the top"), inkling 72%, gemma4 49%, qwen3.5 39%, over 15 headline cases (the estimate above was off: it missed the six cases the tiers file had already
  made guards on 18 December). The margin is thin: qwen4 fails `race-rules` only through the replayed attempt that called `create_note`; one pass there (it passed 1 of 3
  in the proving run) puts it at about 91–96%, back at the line. `race-rules` shows as "never passes" for the same reason (one sample, a replay). Replay quirk seen: a
  rerun whose first requests are replayed gets those minutes free (gemma4 10.1 and qwen3.5 15 model minutes under the 8-minute limit); neither result changed
  (gemma4 now fails mission on its code: `jumpToPhase` back, qwen3.5 still timed out).
- 2026-12-20, the owner: **make `octopus-pick-labels` harder** (qwen4 passed it twice, in 2 of 4 minutes). Built: `layoutLabels(labels, viewport, hidden)`: a hidden
  part has no card (`null`; the owner's *Hiding a part hides it everywhere*), no card covers another part's dot, a leader line touches no other card and no other line
  (from the owner's *draw each leader line straight from the card edge to the dot on its own part* and *Labels never overlap*). Hidden check 20 → 27 tests; the old
  reference fails 12, a stacker that ignores the new rules 9. Fairness: the crowded tests were loosened until five different rule-keeping greedy layouts all pass
  (a search is never needed); the reference uses one of them (left/right of the group's middle, then the nearest free height). 12 proof slips. Still 4 minutes.
- 2026-12-20, first run of the harder octopus: all four models timed out (qwen4 read the spec and verify, then thought for the rest of the 4 minutes and wrote
  nothing; qwen3.5 was at verify 3/6). The owner: **remove the leader-line rule** (lines touch no other card or line: the geometry that costs the planning). Kept: hidden
  parts have no card, no card covers another part's dot. The old reference now fails 11 of 27 hidden tests, a rule-ignoring stacker 8; the five greedy variants all
  pass; 10 proof slips.
- 2026-12-20, run of octopus without the line rule: qwen4 finished in 3.6 min and failed fairly (it kept cards off the dots of labels already placed, not of
  the later ones; one card under 12 px at the bottom edge); qwen3.5 failed (cards under 12 px nearly everywhere, a hidden dome picked); gemma4 and inkling timed out.
  Range (`arcana --eval-health`): **narrowing, qwen4 82%**, inkling 72%, gemma4 49%, qwen3.5 39%. qwen4 needs two more passes (race and octopus) to reach 90% again.
  Health lists octopus and race as "no model passes" (one attempt each: it cannot yet tell hard from broken; both failures were read and are fair).

## Open questions

1. ~~Is `node` usable inside the os-sandbox?~~ Yes: `CodingAgentProofTest` runs the model's `node verify/verify.mjs` and the hidden check in the sandbox (2026-12-19).
2. ~~Keep `coding` as a guard of the coding harness?~~ Its two edit cases only (2026-12-20, below).
