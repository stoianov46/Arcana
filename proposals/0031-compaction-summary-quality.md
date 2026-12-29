# 0031 · Compaction: a faster summary that loses less

Status: **proposed** (29 December 2026). Nothing here is built. Compaction decides what the model knows for the rest of a chat, so no phase that changes it starts without the owner's approval. It extends phase 3 of [0026](0026-context-management.md), which is about what the summary lists.

## Problem

Checked in `Compaction.kt` and `ChatCompaction.kt`:

1. **The summary is made in parts of a fixed size.** The older messages are written out as text and cut into parts of 30,000 characters (`MAX_TRANSCRIPT`, about 7 to 8k tokens), whatever the context window is. Each part is one model call, and each call gets the summary of the parts before it.
2. **So early facts are rewritten again and again.** A fact from part 1 of 6 has to survive being summarized six times.
3. **The summarizer sees little of a tool result.** Only the first 400 characters of each result (`TOOL_RESULT_CHARS`) and 200 characters of a call's arguments. The end of a build log, where the error usually is, is cut.
4. **The chat waits.** A message cannot be sent while the summary is written, and auto-compact can also start between two tool rounds of a turn.
5. **A skill's instructions are lost.** Compaction has no handling for skills. Of a skill the model loaded with `use_skill` the summarizer reads 400 characters; of one attached to a message it reads the message, not the skill. Skills used in the latest turns stay, because those turns are kept word for word.
6. **You cannot say what matters.** `/compact` takes no text. The only way to steer is to edit the instructions in Settings → Prompts, which applies to every chat.

Seen once: a 256k window at 90 % (235k), a second compaction, 6 parts, more than 508 seconds and not finished. With that window all six parts would fit into one request.

Not measured: how many facts each weakness loses. The order below is a judgment.

**What already works, and stays:** the todo list, the session rules, the files read and changed, running jobs and tagged tries are written under the summary by Arcana, not by the model. The latest turns stay word for word. Nothing is removed from the chat on screen.

## What Claude Code and the Claude API publish

Read on 29 December 2026. A practice listed here is a reference, not proof that it works with a local model.

| Topic | What is published |
|---|---|
| Parts | the API [summarizes all messages once](https://platform.claude.com/docs/en/build-with-claude/compaction-on-demand); the Claude Code pages read do not say |
| Steering | [`/compact focus on …`](https://code.claude.com/docs/en/how-claude-code-works), or a "Compact Instructions" section in `CLAUDE.md` |
| Files | [paths of up to five recently changed files](https://code.claude.com/docs/en/context-window) come back, not their content |
| Skills | [the most recent use of each skill is attached again](https://code.claude.com/docs/en/skills), "keeping the first 5,000 tokens of each", within 25,000 tokens in all, newest first |
| Tuning the prompt | [recall first, then precision](https://www.anthropic.com/engineering/effective-context-engineering-for-ai-agents), on complex agent chats |

Not found in the pages read: Claude Code's threshold, its summary prompt, or any quality figure.

## Goals and non-goals

Goals: fewer facts lost; less waiting; a way to compare two versions on the same chat before one is chosen.

Non-goals: a second model in memory (one model only, the owner's rule); changing when compaction starts; clearing old tool results before compaction (0026 phase 2); removing anything from the saved chat.

## Options

### A. Part size (weaknesses 1 and 2)

| Option | For | Against |
|---|---|---|
| Keep 30,000 characters | known behaviour, works with any window | slow and lossy on a large window |
| **One pass as the normal case: a part may take up to a quarter of the window** | a large window needs one call; small windows still split | one long request: a weak model may skim its middle |
| One call for everything that fits | fewest calls | little room left for the summary if the estimate is wrong |

A quarter of 256k tokens is about 64k tokens. The size is computed with `Compaction.tokens`, never goes below today's 30,000 characters, and stays at 30,000 while the window is unknown.

### B. What the summarizer sees of a tool result (weakness 3)

| Option | For | Against |
|---|---|---|
| Keep the first 400 characters | smallest request | the end of a log is lost |
| **The start and the end, with a larger budget for a failed command** | the error and the result line survive | a longer transcript, so more to read |
| Whole results | nothing cut | results are most of a chat (76 % in the chats measured for 0026), so no gain from compacting |

### C. The waiting (weakness 4)

| Option | For | Against |
|---|---|---|
| **Do A first and measure again** | may be enough, no new mechanism | the chat still waits |
| Let a message be queued while compacting, as during a reply | no lost time for the user | the queue has to survive a failed compaction |
| Compact while the chat is idle | the wait is unseen | writes a summary nobody asked for, and the next request reads everything anew |

### D. Skills (weakness 5)

| Option | For | Against |
|---|---|---|
| Leave it to the model to load the skill again | nothing to build | it does not know what it has lost |
| **Arcana adds the used skills again under the summary** | the same way as the todo list and rules; no model call | takes room after every compaction |

Each skill once, the newest first, only its start, within a budget that is a share of the window. Claude Code's 25,000 tokens are about a tenth of a 256k window but most of a 32k one, so a fixed number does not fit here.

### E. Steering (weakness 6)

| Option | For | Against |
|---|---|---|
| Only the instructions in Settings → Prompts | exists | the same for every chat |
| **`/compact <what to keep>`, added to the instructions for that one summary** | says what matters now | not used by auto-compact |

**Decision (recommended, not agreed):** A one pass within a quarter of the window, B start and end, D add the skills again, E the focus text, and for C only measure after A.

## Phases

Each one is releasable on its own.

### Phase 0 · Compare before changing

- A way to run compaction on a saved chat without writing into it, with the part size and the result budget as arguments. It reports the parts, the seconds, the tokens read and written, and the summary itself.
- A short list of facts per chat that must survive (a decision, a path, an error line, a rule), written by the owner; the report says which of them the summary holds.
- **Recall first:** a version is judged by the facts it keeps; its length is compared only between versions that keep as many.
- The owner runs it, on the same chat, model, window and reasoning level, today's behaviour first.
- Tested by: unit tests that the chat file is unchanged and that the fact count is right.

### Phase 1 · Part size by the window

- Tested by: unit tests for the size with a known and an unknown window, and that no message is left out; then phase 0 on two or three long chats, against today's summary.
- Ships only if it holds at least as many of the listed facts.

### Phase 2 · Start and end of tool results

- Tested by: unit tests that the last lines of a failed command reach the transcript; then phase 0 again.

### Phase 3 · Skills come back

- Tested by: unit tests that a used skill is under the summary once, newest first, cut to its share, also after a second compaction.

### Phase 4 · `/compact <what to keep>`

- Tested by: unit tests that the text reaches the instructions of that summary only; `/compact` alone behaves as today.

### Phase 5 · Waiting, only if still a problem

- Decided from the times of phase 1.

## Open questions

1. A quarter of the window, or another share?
2. How much of a tool result is enough: 400 characters at each end, or more for errors?
3. Which saved chats should be the test ones? A long coding chat with failed builds says the most.
4. How large a share of the window may the skills take, and how much of each?
