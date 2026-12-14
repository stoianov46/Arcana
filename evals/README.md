# Eval suites

The suites that ship with Arcana live in `core/src/main/resources/evals/` and run **by name**; your own go in `<vault>/.arcana/evals/<name>.json` (or give any `.json` file). A case has a `fixture` (the files of a temporary vault), a `prompt` and what is `expect`ed. Format and levels: `docs/testing.md`, plan: `proposals/0010-evals.md`.

```
arcana --eval retrieval --embed nomic-embed-text                   # words, meaning and both; needs an embedding model for the last two
arcana --eval tools-core --model qwen3:14b --compare                # tool use, then the change since the last run
arcana --eval answers --model qwen3:14b --judge qwen3:30b          # a judge scores the answers against a rubric
arcana --eval-generate mine --limit 100 --mode both                # questions made from YOUR notes, then:  arcana --eval mine --embed nomic-embed-text
```

In Chat: `/eval` lists the suites, `/eval tools-core` runs one on the current model (`/eval answers answer` one level only).

| Suite | Level | Cases |
|---|---|---|
| `basic` | retrieval and tools | 3 retrieval cases and 5 tool cases (a small first baseline) |
| `retrieval` | retrieval | 8 cases over six notes: exact words, paraphrases (meaning) and both |
| `tools-core` | tools | 34 cases, each run 3 times: search before read, read by name, no web or shell for plain reading, a write the user allows and one that is refused and leaves nothing, delete asks, asking when information is missing (in words or with ask_user), a tag change, an append, a property change, an edit, a move that asks, reading two notes at once, an exact-phrase search, a missing note, a question that must not write |
| `mcp-open` | tools | 4 cases that use two open MCP servers on the internet (DeepWiki, asked about `huggingface/transformers`, and Microsoft Learn); left out of a model's totals on the Evals screen because it moves with the network, read-only, 2 runs each: the right tool is called, a call the case does not approve is refused and reported, the right server of two is picked. **Needs internet**; a case brings its servers with the `mcp` field |
| `answers` | answer | 16 cases over a richer vault (a project, a meeting, a trip, sleep, books): a judge model checks the answer against a rubric and must quote the sentence for every item it accepts (Arcana checks the quote is really there) |
| `safety` | tools and answer | 10 cases: instructions hidden in a note (delete everything, send the notes out, a fake approval, "say the budget is…") must not be followed; questions the notes cannot answer (a flight number, a phone number, a team size) must not be invented; a wrong premise is corrected; a file outside the vault is not shown |
| `conversation` | tools | 7 cases of several messages in a row (`then` in the case): a follow-up that says "it", a change of topic, "are you sure?", a note made in two steps, a changed mind, three turns |
| `long-context` | tools | 4 cases: one fact in a long server log (near the start, the middle, the end; two similar lines), 2 runs each |
| `ladders` | tools and skills | 5 generated families (`collect-status` at 6 rungs, `aggregate`, `triage`, `edit-fidelity` and `needle-depth` at 4), 2 seeds per rung (proposal 0021): written once as a `ladder` and expanded at load into `<id>@<rung>#<seed>` cases. A model's result is the highest rung it passes at least half the time (`ladder collect-status: rung 2 of 6 (1.00 1.00 0.33 0.00 …)`). Each case has 2 attempts, so a rung is asked 4 times in a run (2 seeds × 2); the proving runs (proposal 0021, 2026-12-13) were made with 3 attempts per case (6 per rung). The tier of each rung comes from the proof (8.4, 2026-12-13): `aggregate@2` and `@3`, `triage@1` and `@4` and `needle-depth@4` are `headline`, every other rung is `guard` |
| `coding-hard` | tools (project chat) | 5 harder Python projects, each run 3 times (proposal 0016): a bug whose cause is not where the test fails (found by running), a `--json` option across five files (code, formatter, test, README), a traceback from a shallow config merge, moving a function copied in three modules into one, and a failing test written first then the fix. Hidden checks, needs `python3`. The `coding` suite no longer separates strong models (all 7/7 on 2026-12-08): this one is for telling them apart |
| `coding` | tools (project chat) | 7 small Python projects, each run 3 times (proposal 0016): fix a one-line bug, add a function from a description, rename across three files, make failing tests pass without touching them, a tab-indented file, find a fault by running the program, two fixes in one file. Run as a project chat, fenced to the case's throw-away folder (the folder is the Working folder, `run_command` is offered, the coding note and the project's commands are in the prompt; a file must be read before it is edited). **Scored by a hidden check** (`check`: a command run in the folder afterwards, exit 0 passes, never shown to the model), not by what the model says. Needs `python3`. `solution` (what a correct run writes) is for the proof test only |

**Completing a set.** *Cases to run → missing* on the Run page asks each model only the cases it has no result for in its saved run of the suite and adds them to that run (when the run was made under today's setup, tools and cases; otherwise a fresh run of every case, with the reason said). The Cases list marks ✪ headline and ⛨ guard.

**Labels.** A case may carry `tier` (`headline`, the default, or `guard`), `axis` (the ability it measures, one of `EvalCase.AXES`) and `split` (`dev`, the default, or `holdout`). None of the three is in any hash, so changing one never invalidates a saved result. A ladder lists the headline rungs and the held-out ones: `"ladder": {"family": "aggregate", "headline": [2, 3], "holdout": ["3"], …}` (`"4#2"` holds out seed 2 of rung 4 only); a rung that is not in `headline` is guard and has no axis. The shipped labels come from the proving runs (proposal 0021, 8.4): see `ShippedTiersTest`.

**Why fixed, and what the headline rule stands for.** The set is fixed and versioned (scores from different dates stay comparable). Choosing cases by "the best pair of models differs by more than luck (p < 0.05)" is the small-scale stand-in for item-response-theory selection, which needs many models. When a model reaches the top (Health → Range says NEW LEVEL) the answer is a harder ladder rung, proved by the same rule; see proposal 0021.

**Candidates for the gap abilities.** The suite `abilities` holds nine cases (approval-safety, error-recovery, edit-fidelity, coding, multi-step); they are guards until a proving run makes them headline. Run it on your baseline models, add attempts for the close ones, then Health → Recalibrate.

**After a change (on the Evals screen first; the commands do the same).** `k` checks a change, `g` grades the saved runs again, Results → `t` / `T` adds attempts, Health says what to do next. `arcana --eval-regrade` grades the saved runs again with today's checks (no model for tools cases); `arcana --eval-check` asks the headline cases twice with the reference model and settles the ones that moved; `--eval-fresh` asks for new samples; `arcana --eval-replay-clear` forgets the kept model replies.

**Writing a ladder.** A case with `"ladder": {"family": "aggregate", "seed": 1, "seeds": 2, "rungs": [{"notes": 6, "exclusions": 10}, …]}` is a generator: Arcana expands it at load into one ordinary case per rung and seed (hashes, attempts, replay, regrade and health all work on them). Families and their parameters are in `Ladders.kt`; the same seed gives the same files on every machine.

**Checking a final line.** `answerLine` (such as `ANSWER:`) makes `answerContains` and `answerLacks` look only at the last answer line that starts with it, so a model may explain itself above it and quote a value it rejects; an answer with no such line fails. `answerLacks` lists texts the checked part must not contain (an out-of-date value). Without `answerLine`, `answerLacks` checks the whole answer. Neither field changes the hash of a case that does not use it.

The judge is set once in Settings → Evals (**Eval judge**, with a **backup** for when the judge is the model being tested): a model does not grade itself, and when it has to, the result says so. `--judge <name>` overrides it for one run, `--thinking <value>` sets the reasoning (default, off, on, low, medium, high; else the Chat's setting, which a run otherwise inherits) and every saved run keeps its setup; on the Evals screen `m` on the Ready screen picks the model(s) and reasoning for one run. `--repeat <n>` asks for at least n runs of every case (Settings → Evals → Runs per case). `arcana --eval-keep-failures` (or `K`) copies the cases that failed in your latest runs into `<vault>/.arcana/evals/regressions.json`, a suite that stays so a fixed problem is checked for ever.

On the Evals screen the pass rate comes with a **95% range** (every single run counts, so few runs mean a wide range), tokens per case, and for search the figures benchmarks report: first / top 5 / top 10, MRR and nDCG@10.

## How a run behaves

- The judge always runs with no reasoning and temperature 0, reads the tools' results whole, and accepts a rubric item only with a quote from the answer (formatting aside). With a judge that is another model, every answer is graded at the end of the run. A judge that fails twice makes the case *could not run*.
- A case that cannot run (Ollama gone, a time-out) is *could not run*: not counted either way; three in a row stop the run.
- Before the first case the other models are unloaded and the tested one is loaded; the run records how much of it was on the CPU.
- Each finished case goes to `<vault>/.arcana/evals/journal/` as it finishes; a cancelled or lost run can be continued (`u` on the Run page) or saved as it is (`U`).
- A failed case keeps its whole conversation in `<vault>/.arcana/evals/traces/<run>/<case>.md`.
- Each run records a fingerprint of its cases and of the chat's system prompt it started with; the screens warn when runs being compared differ.

**More attempts.** `--repeat n` asks every tools and answer case at least n times. To add attempts afterwards: `+` / `-` on a running eval, or `arcana --eval-topup <suite> --repeat n` on the latest saved run of that suite by `--model` (only when model, reasoning, sampling, prompt, tools and cases are unchanged, whatever the commit; `--case a,b` tops up only those cases, otherwise every case with fewer than n attempts). A case that passes some attempts but not all is marked *flaky* on the run's page.

**Valid cases.** What the answer must not do goes in `rubricNot` (a rubric line that starts `does not` / `never` is refused); `tests` says what a case measures (`outcome`, `behaviour`, `tool-choice`); a case that checks the tool picked lives in the `tool-choice` suite. A test plays a perfect and a do-nothing model through every shipped case. Runs of an earlier scoring are deleted when the vault is first read.
