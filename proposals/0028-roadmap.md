# 0028 · Roadmap: the next steps in order

Status: **accepted order** (26 December 2026, with the owner): speed and context first, then agent ability, then evals. The details of each step are in the proposal it names.

Each step ships alone: tests, then `docs/`, the Guide, the Changelog and the vault's reference notes. **The owner runs the evals**; no step starts a model run by itself.

## Before step 1 (owner, no code)

- Set *Keep alive* to more than the blank default (Ollama unloads after 5 idle minutes).
- Consider *Auto-compact* 80% instead of 90%: at 90% little of the window is left for tool results and the answer.

## Before step 4

- Build step 13 (the held-out verdict), then run the headline set once: the baseline. Steps 1 to 3 change nothing the model is asked to do, so they need no evals.
- Check that some eval case reaches 60% of the window; if none does, a passing run says nothing about the clearing.

## Owner decisions (26 December)

Only what the owner approves is built; everything else waits for a talk.

- **Built:** the cached-token count in the trace; *Keep earlier thoughts* (on by default since 26 December: on a long chat a new message reused all 125k tokens, the thoughts were about 1.7k; answer quality is not judged, evals run with it off).
- **Not wanted:** a second model kept in memory (one model, a lost cache is named in the trace and Chat); any new cutting of tool output.
- **Built:** the list of files read and changed, and the todo list, under each summary. The other half of step 5 (sending loaded skill instructions again) is not approved.
- **Stays blocked:** clearing (step 4).

## A · Speed and context ([0026](0026-context-management.md))

| Step | What | Where | Done when |
|---|---|---|---|
| 1 | **Built 26 December.** Say why the prompt cache was lost: model loaded again, prompt start changed (at which message), prompt smaller, idle, unknown | a pure function in `core` beside `ModelStatus.cacheLost`; `ChatSession` keeps the previous request's message hashes; a line per request in the trace | unit tests of each reason; the line shows in a real chat |
| 2 | **Built 26 December (test only).** Replay saved chats through a clearing rule, without a model | `ContextReplayCheck` in the tests; the rule is not in the app | it prints how often the rule fires, what it frees, what is read again |
| 3 | Fix the causes step 1 shows | likely keep-alive, a changing `num_ctx`, a helper model pushing the chat model out, room left for the answer | a test per cause; fewer "cache lost" lines in real chats |
| 4 | **Blocked** (see below). One clearing pass at 60% of the window, off by default | a pure function in `core` replacing `ReadStubs` and the trigger of `WriteStubs`; one setting; a `/context` row | unit tests; the replay; the owner's evals off and on |
| 5 | The summary lists what was read and changed; loaded skill instructions are sent again | `Compaction.kt` | unit tests on the list and the skill; a long fixture chat |

### Step 4 is blocked

It changes what the model is sent in long chats: answer quality, coding tasks, cache reuse and eval results can all move. The owner unblocks it when **all** of these hold:

1. The replay (step 2) shows it frees clearly more than it makes Ollama read again.
2. The held-out verdict is fixed (step 13).
3. There is a baseline eval run, and at least one case is long enough to reach the gate.
4. Every place the change touches is listed, and the owner has approved the list.
5. It ships **off by default** (off = today's behaviour), and evals are compared with it off and on.

**Replay (26 December, 50 saved chats).** A chat lived again in each window, summarized at 80%, without → with clearing. Chats of 100+ requests (6):

| Window | Summaries | Tokens read again |
|---|---|---|
| 64k | 50 → 30 | 4.0M → 3.2M (−22%) |
| 128k | 16 → 8 | 2.2M → 1.9M (−16%) |
| 256k | 5 → 3 | 1.3M → 1.4M (+8%) |

The other 44: 21 → 2 summaries at 64k, hardly any summaries above. 32k is not usable: the simulation summarizes almost every round of the longest chat. So clearing pays at 64k and 128k, not at 256k. A simulation: message sizes are estimates, a summary is taken as 3k keeping the newest 10%, and answer quality is not measured. A first version without summaries said the opposite and was wrong to judge by.

## B · Agent ability ([0024](0024-tool-families.md), [0016](0016-coding-harness.md))

| Step | What | Done when |
|---|---|---|
| 6 | Measure: does changing the tool set re-read the chat; tool-choice score and definition tokens per model | numbers written into 0024 |
| 7 | Tool families as a table, the set fixed at the start of a chat | a test that every tool is in one family; no model worse than step 6 |
| 8 | System tools (`traces`, `usage`, one `chat_stats`, `work`) | the trace skill uses `traces` |
| 9 | Command groups (allow / ask / never) and `run_tests` | the approval dialog names the group |
| 10 | `job_watch` | a Gradle build watched to its end in under 1k tokens |
| 11 | Settings → Tools rebuilt around families; skills name their families | old settings map to the same behaviour (test) |
| 12 | Coding harness rest: final-report check, parallel reads, a worktree per task | the `coding-agent` suite no worse |

## C · Evals ([0027](0027-evals-next.md))

| Step | What | Done when |
|---|---|---|
| 13 | Held-out verdict in `--eval-check`, a keep-or-revert line, what the set can resolve | `EvalCheckTest`; the lines appear in the job screen |
| 14 | Prompt history, then prompt as an eval variant | restore works; two wordings show as two rows in Compare |
| 15 | `--eval-speed` | a table of read and write speed by context size |
| 16 | Keep the set sharp: Recalibrate, balance audit, sentinel set, harder rungs when Health asks | Range not *little room* |

Step 13 is about 30 lines and can be pulled forward at any point.

## Later, not ordered

[0001](0001-retrieval-and-rag.md) retrieval over chats and web pages · [0004](0004-steady-status-bars.md) steady status bars · [0011](0011-storage-layout.md) secrets file and safe writes (`config.json` is world-readable and written in place) · [0013](0013-router-and-orchestrator.md) router · [0023](0023-vault-as-a-tree.md) a readable vault graph · the vault graph screen (ADR in the vault) · AI analysis in Evals → Custom (0027).
