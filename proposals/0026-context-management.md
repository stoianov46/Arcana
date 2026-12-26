# 0026 · Context management: see it, stop needless re-reading, clear rarely, keep what was summarized findable

Status: **proposed** (25 December 2026). Nothing here is built. It takes over the context work of the removed proposal 0014 (see the end) and of [0016](0016-coding-harness.md) (phase 7, old results). Tool definitions stay in [0024](0024-tool-families.md). Order of work: [0028](0028-roadmap.md).

## Problem

### What exists

| Layer | Today | Limit |
|---|---|---|
| Cap on arrival | file and note reads and web pages are cut near 20 000 characters a call; command output keeps head, tail and error lines (`OutputDigest`) | MCP results not checked |
| Stable prefix | frozen system prompt, a sent message goes again word for word (`ChatMessage.sent`) | nothing says when the cache was lost, or why |
| Stale file writes | `WriteStubs` (`stubOldWrites`, off), newest 2 kept | rewrites history each time another write ages out |
| Old reads | `ReadStubs` (`stubOldReads`, off), newest 4 kept | same; project tools only, no notes, web pages or MCP |
| Earlier questions | `oldToolOutput` = `whole` (default) or `shorten` to 1 200 characters | rewrites history at each new question |
| Compaction | summary at 80 % of the window (`compaction`, `compaction-code`) | no list of what was read; no rule that keeps a loaded skill's instructions (to confirm with a test) |

### Measured on the 50 saved chats (1 737 requests, 46 chats on `qwen4:35b`)

Window taken as 131 072 (the setting). Characters are turned into tokens at 4 a token, so the token shares of the simulations are estimates.

- **Tool results are 76 % of the characters in the chats**; tool-call arguments 15 %, the model's text 5 %, the user's 4 %.
- Largest tools: `read_file` 1.70 M characters, `fetch_url` 1.39 M (98 calls, median 20 k: nearly every page hits the cap), Gmail MCP tools 0.70 M, `grep_files` 0.58 M, `read_note` 0.40 M.
- **Window use:** 15 chats pass 60 %, 9 pass 70 %, 7 pass 80 %. Median peak 50 k tokens, highest 110 k. 14 summaries in 8 chats.
- **Identical re-reads with the same text:** 23 results, 47 k characters (under 1 %). Not worth a mechanism of its own.
- **Reads of a file that was edited afterwards:** 429 k characters (about 7 % of tool results). Those are out of date.
- **Time:** 3.9 h reading prompts, 5.3 h writing answers. Of 40 requests that spent over 60 s reading, **33 re-read text that was already sent**:

| Visible reason | Requests | Minutes |
|---|---|---|
| the model was loaded again | 16 | 54 |
| the prompt got smaller | 13 | 31 |
| over 5 minutes idle | 2 | 5 |
| none | 2 | 6 |

So a large part of the slowness is lost cache, which clearing old results does not fix. Reading speed on a first request is about 460 tokens/s (median).

## Goals and non-goals

Goals: know why a request was slow; fewer needless re-reads; long chats reach the summary later; nothing removed that the model cannot find again; one mechanism and one setting for clearing.

Non-goals: identical-read detection beyond today's 45 s memory; new retrieval (0001); tool definitions (0006, 0024); sub-agents for research; a new compaction trigger by time.

## What others do

Cap output as it enters history, keep the full text recoverable, clear old results in large batches if at all, summarize near the window limit.

- Cap and spill to a file: [Claude Code](https://code.claude.com/docs/en/tools-reference), [Codex](https://github.com/openai/codex/blob/f8cc658/codex-rs/core/src/context_manager/history.rs) (10 k tokens a result), [opencode](https://github.com/anomalyco/opencode/blob/16cf4bee/packages/core/src/tool-output.ts).
- Clear in batches with a minimum gain: [Anthropic context editing](https://platform.claude.com/docs/en/build-with-claude/context-editing) (100 k tokens, keep 3, `clear_at_least`), [Gemini CLI](https://github.com/google-gemini/gemini-cli/blob/6506765/packages/core/src/context/toolOutputMaskingService.ts) (only when 30 k can go), [Cline](https://github.com/cline/cline/blob/main/sdk/packages/core/src/session/services/message-builder.ts) (64 KB).
- Rewriting history eagerly costs: [Gemini CLI #30537](https://github.com/google-gemini/gemini-cli/issues/30537) (43 % of prompt tokens cached), [Goose #11764](https://github.com/aaif-goose/goose/issues/11764) (18 to 46 % dearer).
- Masking old results about halves cost and matches summarizing in [a SWE-bench study](https://arxiv.org/html/2508.21433v3); on local 24 to 35B models it [mostly matched full context](https://arxiv.org/html/2609.32961). Both are about coding, where a file can be read again. Nothing found covers research with web pages, or 8B models.
- Ollama re-reads everything [after the first changed message](https://github.com/ollama/ollama/blob/v0.40.26/llm/llama_server.go), and [drops the oldest messages](https://github.com/ollama/ollama/blob/v0.40.26/server/prompt.go) when a request is over `num_ctx` (from the source, not tried).

## Options

| Option | For | Against |
|---|---|---|
| A. Turn the existing stubs on | built | rewrites history again and again; misses web, notes, MCP; median gain 0 on the 15 long chats |
| B. Better compaction only | no new rewriting | the summary loses detail and costs a model call |
| **C. One clearing pass at a threshold, then compaction** | one cache break per pass; covers all large results; the saved chat keeps everything | quality unmeasured; the model may answer from memory |
| D. Suffix reuse in llama.cpp (`LLAMA_ARG_CACHE_REUSE`) | no history change needed | untried with Ollama; approximate; not for MLX or sliding-window models |

**Decision: C**, after measuring (phase 0) and after the cheap cache fixes (phase 1). D stays an experiment.

### Simulated gain of one pass (131 k window)

Results of 1 500 characters or more, of every tool, cleared at the first request past the gate. Median share of the window freed:

| Protected (newest results) | Gate 60 % (15 chats) | Gate 70 % (9 chats) |
|---|---|---|
| 5 % of the window | 24 % | 34 % |
| **10 %** | **19 %** | 30 % |
| 20 % | 11 % | 19 % |

Clearing only what `ReadStubs` covers frees a median of 0 %: most long chats are research (pages, mail, notes). With a 65 k window, protecting the whole current question leaves a median of 0 %, so protection is by size, not by question.

**Cost of one pass:** at 60 % about 55 k tokens are read again, one to two minutes at the measured speed. The gain is a later summary and more room, not faster rounds.

## The design

1. **Gate:** nothing happens below **60 %** of the window.
2. **One pass:** all eligible results at once; skipped when it would free **less than 10 %** of the window.
3. **Eligible:** tool results of 1 500 characters or more (files, search, notes, web, commands, MCP) and big file-write arguments. A read of a file edited later is cleared even when it is recent.
4. **Protected:** the newest results up to **10 %** of the window; loaded skill instructions; answers you gave to `ask_user`.
5. **Sticky:** a cleared message is marked in the chat and is sent cleared from then on. Only the request changes; screen, saved chat and traces keep the full text.
6. **Recoverable:** the stub names the call and its subject (path and lines, query, URL), and says to call it again. Fetched web pages are also saved as files, and the stub gives the path.
7. **Said out loud:** one line in Chat (`Cleared 14 old results, about 26k tokens`) and a row in `/context`.
8. **One setting:** *Clear old tool results* (Settings → Tools), off by default until evals. It replaces *Shorten old file reads*, and the stubbing of writes follows the same gate. The numbers are constants, not settings.
9. **Order:** clearing at 60 %, compaction at 80 % stays.

## Phases

### Phase 0 · See it

The first point is built (26 December, `RequestCache`); it also names thoughts dropped at a new question (`OllamaProtocol.wireMessages` sends them only for the current question), a likely cause to check in phase 1. The replay is built too (`ContextReplayCheck`, a test; the clearing rule in it is not in the app). Phase 2 is blocked until the conditions in [0028](0028-roadmap.md) hold.

- The trace keeps one line per request: tokens read, time, and **why the cache was lost** (model loaded again, start of the prompt changed and at which message, idle, unknown). This finishes 0014 phase 2.
- A replay over saved chats (no model): runs a clearing rule and prints how often it fires, what it frees and what must be read again. The tables above become a test run instead of a one-off script.

Test: unit tests of the reason rule and of the replay on a fixture chat.

### Phase 1 · Stop needless re-reads

Find the two large causes with phase 0, then fix them.

- **Model loaded again:** candidates are `keepAlive` left blank (Ollama's 5 minutes), a helper or embedding model pushing the chat model out, and a changed `num_ctx`.
- **Thoughts dropped at a new question:** built 26 December as the switch *Keep earlier thoughts*, on by default after a check on a real chat (cache reused, little space). Open: its effect on answer quality, which evals do not measure yet.
- **Prompt got smaller:** candidates are compaction (expected), the model's template dropping earlier thinking at a new question (a guess, not checked), and `oldToolOutput`.
- Never send more than the window less room for the answer, so Ollama never cuts the start.

Test: a test per fixed cause; the owner compares the trace lines before and after on real chats.

### Phase 2 · One clearing pass

The design above, as one pure function over messages that replaces `ReadStubs` and the trigger of `WriteStubs`.

Test: unit tests (gate, minimum, protection, edited files, skills never cleared, the same request prefix on the next round); the replay; then the owner's evals with it off and on. A research case whose answer needs several earlier sources is added only by removing equal eval time.

### Phase 3 · A summary that knows what was read

The compaction summary ends with a list made by Arcana, not the model: files, notes and URLs read, and files changed. A loaded skill's instructions are sent again after the summary.

Test: unit tests on the list and the skill; a long fixture chat.

## Open questions

1. Are 60 %, 10 % protected and 10 % minimum right? Only evals can say whether answers get worse.
2. Should `oldToolOutput = shorten` be removed once phase 2 ships? It rewrites history at every question.
3. Are MCP results capped on arrival? To check in phase 0.
4. Is `LLAMA_ARG_CACHE_REUSE` worth one measured try?

## Carried over from 0014 (long runs on local models, removed)

One measured run (`inkling-2-mini:26b`, 126 requests, 12.5 h): 22 300 s of 26 800 s of answering were reading the prompt; the arguments of tool calls were 175 k characters of the history (files the model wrote), tool results 52 k; `edit_file` was used 0 times; auto-compaction never fired (peak 44%).

Built there and described in `docs/`: stubs for stale writes (`stubOldWrites`, off, never measured on a real run), cache totals in the chat statistics, `write_file` with `append`, the run-folder fence.

Still open:
- The trace line per request with why the cache was lost: phase 0 above.
- Compaction also when a round takes longer than N seconds: **parked by the owner**, who keeps the trigger by percent; look again when phase 0 shows how often long rounds happen with a small share of the window.
