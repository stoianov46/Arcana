# 0012 · Evals: a custom comparison tab

Status: phases 1 and 2 shipped 2026-12-03 (`CustomCompare` in core, `EvalsCustom.kt`, tests); AI analysis next

## Problem

Compare ranks models by one total score. A model with the best total can be weak at one thing (long context, safety), and the total hides it. The user wants to pick the models and the aspects, see them side by side, and read a plain verdict ("A is better at tools, B at long context") with bars.

## What the data already gives

- A saved run is one suite, one model (with its reasoning level, so a "model" here is `model · level`), and one score per case, with time, tokens and speed.
- The suites are the aspects: `tools-core` and `basic` (tool use), `mcp-open` (outside tools), `safety`, `conversation`, `long-context`, `answers` (judged answers), `retrieval` (search quality).
- There is **no** suite for coding or agentic multi-step work. A verdict can only speak about what a suite measures; the tab must say "not measured" instead of guessing. New suites (an agentic one, a coding one) are separate work.
- Cases have no tags yet. Phase 1 works per suite; per-case tags (`tags: ["long-context", "tools"]` in a case file) would let one aspect cut across suites (phase 3).

## The tab: Evals → Custom

1. **Pick** (left): models as a ticked list (the Compare ticks are reused: one place to choose), and the aspects as a second ticked list (suites; later tags). Settings are remembered between visits.
2. **Compare** (right), for the ticked models x aspects:
   - a score bar per model per aspect, grouped by aspect, with the number (pass rate or score), runs behind it (`3 runs`), and the date of the run used (the latest run of that suite whose cases fingerprint matches, as Overview does);
   - a speed row (tok/s) and time per case when ticked as an aspect-like extra ("Speed", "Time", "Memory on CPU");
   - a gap marker: the best in each aspect is marked, and a difference smaller than the noise (one case of the suite, or runs that disagree) is shown as "about equal", not as a win.
3. **Verdict** (top, text from the data, no model involved): one sentence per aspect, then a summary line per model: `qwen3.6:35b · high is best at tools-core (94 %) and safety (90 %); gemma4:26b · off is best at long-context (81 %, +14 points)`. Rules:
   - a win needs at least a margin (default 5 points and not within the runs' spread);
   - the same suite at a different fingerprint is not compared (the same rule as everywhere in Evals);
   - a model with no run for an aspect says "no run", never zero.
4. **Keys**: `Space` ticks, `Tab` switches list, `a` all, `c` clears, `s` sorts by an aspect, `?` the key map, `y` copies the verdict as Markdown.

## Phases

1. **Tab and chart (per suite).** `EvalsPage.Custom`, a pure `CustomCompare` in core (inputs: runs, ticked models, ticked suites; output: cells, best per aspect, ties) with unit tests, bars drawn like the existing share bars. Help map, Guide, changelog.
2. **Verdict text.** A pure function over the cells (margins, ties, missing data), tested with fixed runs; copyable.
3. **Tags.** An optional `tags` list on a case; the aspect list offers tags next to suites; a score per tag is the pass rate of its cases over the latest run of each suite. Existing suites get tags (`long-context`, `tools`, `safety`, `conversation`, `retrieval`).
4. **AI analysis** (decided 2026-12-03, see below).
5. **New suites** for what is not measured (agentic multi-step, coding) so the verdict can cover them.

## AI analysis (decided)

- **Where:** both. A panel inside the tab (pick analyst, effort; `i` runs it; a follow-up can be typed there) and a key that moves the conversation into a new Chat with the same context attached.
- **Who:** any installed model or the Oracul, chosen with its own reasoning effort. The analyst is not one of the compared models by default; picking one shows a note (a model grading itself is biased). The result is labelled *AI opinion*, apart from the rule-based verdict, which the AI is given and may not overrule, only explain or question.
- **What it is sent: everything that helps, within the model's context.** The owner asked for the complete data; the payload is built in layers so nothing important is dropped and nothing is wasted:
  1. always: the ticked models (with setup, reasoning, judge, fingerprint, CPU share), aspects, pass rates, scores, run counts and dates, speed and times, the rule-based verdict and its margins;
  2. then, per model and aspect: every failed case with its id, what it checks, and the reason it failed;
  3. then, as far as the context allows: the condensed trace of failed cases (the tool calls and the answer, long results cut with a marker that says so), most informative first (the cases where models disagree before the ones all fail);
  4. a line at the top says what was left out and why (`traces of 12 of 30 failed cases omitted: context`), so the analyst never mistakes a cut for the full picture.
  The size is measured against the analyst's loaded context (`num_ctx`), not guessed. Layers 3 and below can hold note text from the temporary vaults of cases; when the analyst is the Oracul on another machine (`oraculUrl`) the tab asks before sending them, and says what leaves the computer.
- **Saving:** each analysis is kept next to the comparison (`.arcana/evals/analyses`: analyst, effort, ticked set, date, the text) so it can be reread, and `w` writes it as a vault note and `y` copies it as Markdown. Reason: an opinion that cannot be found again is hard to trust or compare with the next one, and a stored file costs little; nothing is written to the vault itself unless the user asks.

## Decisions to make

- Score shown: pass rate (cases passed / cases) or mean score. Proposed: pass rate, with the mean in the details, as Compare does today.
- With several runs of one suite for a model: the latest, or the mean of the last N. Proposed: the latest with a matching fingerprint, and a note when the earlier one differs.
- Verdict wording stays rule-based. A model-written summary would be less trustworthy for a benchmark and is not planned.

## Not planned

Averaging aspects into one new total (that brings back the problem), and comparing runs of different suite versions.
