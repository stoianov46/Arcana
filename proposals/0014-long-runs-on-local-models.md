# 0014 · Long agentic runs on local models: less re-reading, fewer rewrites, a fence round the run folder

Status: **phases 1, 2 (totals), 3 and 5 built** (2026-12-06; phase 4 is parked on purpose: the owner keeps the compaction trigger by percent for now). Not yet measured on a real run: phase 1 is off by default until a benchmark run compares time with and without it. Phase 2 has the totals in `chat_stats_json`; the per-round trace line is still to do.

The context work (phase 2, phase 4 and when the stubs of phase 1 apply) continues in [0026](0026-context-management.md).

## Problem (measured on one real run)

A benchmark run of `inkling-2-mini:26b` (reasoning off) on the Glass Octopus prompt, taken from the saved chat and its `chat_stats_json`:

| Fact | Number |
|---|---|
| requests / tool calls | 126 / 125 (120 `run_command`, 2 `write_file`, 0 `edit_file`) |
| prompt tokens sent | 10.3 M (completion 115 k) |
| time | 12.5 h wall, 26 800 s answering, **22 300 s of it not generating** (reading the prompt) |
| rounds with a prompt over 60 k tokens | 105, together about 21 600 s |
| generation speed | 4.3 tokens/s |
| size of the context by kind (characters) | arguments of tool calls **175 k**, tool results 52 k, the model's own text 4 k, user 0.3 k |
| auto compaction | never fired: threshold 80 %, the run peaked at 44 % |
| a search that left the run folder | `find` over the whole home (timed out after 60 s) and over the whole `ArcanaRuns` (the folder that holds the other attempts) |

What this says:

1. **The time goes to re-reading, and what is re-read is mostly code the model wrote itself.** The files are already on disk; their text stays in the history as the arguments of `write_file` and of `run_command` with a heredoc, and travels in every later request.
2. **We do not know whether Ollama's prompt cache worked.** The Context pane says `~64.5k reused`, but a request of about 98 k tokens with 88 answer tokens took 363 s. Either the cache missed or it was never there; nothing we record can tell.
3. **The model rewrote instead of editing.** `edit_file` exists and was used 0 times; files of 1 369 lines were built by `cat chunk >> main.ts`, each chunk a 7 to 14 k token answer at 4 tokens/s (8 to 10 minutes each).
4. **Prompts alone do not keep a run inside its folder.** The clean-room rule in every benchmark prompt is strict, yet the model still searched the whole `ArcanaRuns` once (for its own temporary file). It found only its own file, but the tool allowed the look.

## Goals and non-goals

Goals: a long run on a slow local model costs a fraction of the time; we can see where the time goes; a run cannot look outside its folder when asked not to.
Non-goals: a smarter model; changing the evals; changing how compaction is triggered (phase 4, parked).

## Phases

### Phase 1 · Stale writes become stubs (the biggest saving)

Once the turn has moved on, the arguments of an earlier file-writing call are replaced, **in the request only** (the saved chat and the traces keep the full text), by a stub: `wrote src/arms.ts (340 lines, 12.1 KB); read_file shows it`. A call counts as a file write when it is `write_file`, `edit_file`, or `run_command` whose command contains a heredoc (`<<'EOF' … EOF`) that goes into a file. The newest N writes (default 2) and everything in the current round stay whole, so the model can still see what it just did. A setting (Settings → Tools, off by default until measured, then on) and `/context` shows the stubbed parts as their own row (`Earlier file writes: 14 stubbed, ~61k tokens saved`).
Test: unit tests on the stubbing of a request (heredoc detection, the newest N kept, tool results untouched, a message without writes unchanged); then the same benchmark run with and without it, comparing time and the result.

### Phase 2 · See where the time goes (and whether the cache works)

Per round, keep what Ollama says: `prompt_eval_count`, `prompt_eval_duration`, `eval_count`, `eval_duration`, `load_duration`, and what Arcana expected to reuse (`ContextSnapshot.cachedTokens`). The trace shows one line per round (`98k read in 6m 3s, 88 written; expected reuse 97k, read anew 98k: cache missed`), and `chat_stats_json` gets the totals (`prompt_seconds`, `cache_misses`). A request that reads far more than the expected new part gets a note in the trace: the likely causes are listed (the start of the prompt changed, another model was loaded in between, the context size changed).
Test: unit tests on the numbers and the rule; a real run to see the cache numbers once.

### Phase 3 · Edit, do not rewrite

The descriptions of `write_file` and `edit_file` say when to use which (`edit_file` for a change to a file that exists, `write_file` for a new file or a full rewrite); `write_file` gets `append: true` so a long file can be written in parts without shell tricks; the system prompt's tools note says the same in one line. Measured afterwards: the share of `edit_file` among the file changes (`ToolUsage`).
Test: tool tests for `append`; the tools note in the prompt tests.

### Phase 4 · Compact by time as well as by percent (PARKED)

Start compaction (or the stubbing of phase 1) also when a round takes longer than N seconds, not only above 80 % of the window. Parked on purpose: the owner wants the trigger by percent for now. Revisit when phase 2 shows how often long rounds happen with a small share of the window.

### Phase 5 · A fence round the run folder

A **run folder** (set when a template or a skill says "work in this folder", or by `/fence <folder>`) limits `run_command`, `write_file`, `edit_file` and `read_file` to that folder (plus the vault's skills and the prompt note that was attached): a path outside it, or a command that lists, finds or greps its parent or a sibling (`ls ..`, `find "ArcanaRuns"`, `cd ..`, a `~` or absolute path outside), is refused with the reason, `blocked: the run is fenced to <folder>`, and the refusal is a line in the trace. A fenced run says so in the status bar. The check is best effort (a shell can always be tricked, as with `ShellPolicy`), so it refuses clear cases and leaves the rest to the prompt.
Test: unit tests on the path and command rules (the cases from the real run: `find /Users/stoianovk -name x`, `find "ArcanaRuns" -name x`, `ls "ArcanaRuns/src/"`, `cat ../x`), the allowed cases (`npm run build`, `cat src/a.ts`, `node verify/verify.mjs`), and a pty look at the refusal.

## Open questions

1. How many recent writes should stay whole (2? a size limit instead?).
2. Should a stub list the file's first lines, so the model remembers the shape of a file without reading it?
3. Should the fence be set by a template property (`folder:`), by `{{run}}`, or only by `/fence`?
4. After phase 2: is the cache problem ours (the prompt changes early) or Ollama's (a model reloaded between rounds)?
