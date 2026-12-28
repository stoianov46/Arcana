# 0029 · Check the recent context and tool changes in real use

Status: **accepted** (2026-12-28). A check, not a feature: use Arcana normally for a few days, then compare.

## Problem

On 28 December several things that the model reads changed at once, and none was tried over real work:

- the memory file (`ARCANA.md`) was cut from about 7,200 to 1,900 characters;
- all 14 skill descriptions were shortened to fit the 240 characters the model is shown;
- paths are said correctly with a Working folder, and the `eval_results` description is shorter;
- the new `apis_wiki` tool with 39 worldwide free services.

Later the same day, also not tried with the real model:

- `remember` with `scope: session` keeps a rule for one chat, and compaction is told to keep such rules word for word;
- running background jobs are listed under the compaction summary;
- a new instruction sentence says when to use a background job;
- the *Changed, not checked* reminder is shorter and names no commands.

Unit tests cannot show whether `qwen4` behaves the same or better.

## Starting numbers

From the saved traces (`~/.local/share/arcana/chats/traces/`), 22 to 28 December, 49 chats, 305 turns, almost all before the changes:

| Measure | Before |
|---|---|
| Tool calls per turn | 15.6 |
| Calls that ended in an error | 189 of 4,748 (4.0 %) |
| Calls with a "does not exist" path | 19 |
| Turns cancelled | 14 of 305 |
| Most used | `run_command` 1557, `read_file` 843, `edit_file` 686, `grep_files` 308, `todo` 262 |
| `web_search` / `fetch_url` | 40 / 115 |
| Never used | `eval_results`, `add_work`, `update_work`, `find_symbol` |

`apis_wiki` has 7 calls, all tries on 28 December. The work differs from day to day, so a small change in these numbers means nothing.

## What to check

| # | Question | How | Bad sign |
|---|---|---|---|
| 1 | Does the model miss something the old memory file said? | read the chats; note each time you had to repeat a rule | the same correction twice: restore that line |
| 2 | Are paths right? | path errors and files written to the wrong place, in chats with a Working folder | more "does not exist" per call than before; folders such as `Research/` appearing in a project |
| 3 | Are skills still picked? | requests that match a skill: was `use_skill` called first | a matching skill ignored |
| 4 | Is `apis_wiki` used for live facts? | weather, rates, versions: `apis_wiki` or straight to `web_search`; was the answer right | ignored, or a wrong service used |
| 5 | Which tools are never used or picked wrongly? | tool counts and errors | decides whether rarely used tools are offered only when needed |
| 6 | Do the rules of a chat survive compaction? | state a rule ("don't commit without approval"), then after a compaction look under the summary and watch what the model does | the rule is not saved, is missing under the summary, or is broken |
| 7 | Are background jobs used, and not lost? | long commands (builds, servers): count `background`, `job_output`, `job_stop` calls; before there were none in about 1,540 `run_command` calls | a long command blocks the turn, or after compaction a job is forgotten or started twice |
| 8 | Does the shorter *Changed, not checked* reminder still work? | after a reminder: which command ran, or what reason was given | a guessed command instead of the project's own, or real code called unused to skip the check |

Add a row here for each later change that only real use can confirm; remove the row once it is checked.

**Method:** after the days of use, run the `analyze-chat-traces` skill or ask Claude Code to compute the same numbers for chats started after 28 December, and go through the questions.

## Already seen

The first real try (28 December) asked which APIs exist for flights. `apis_wiki` matched the word *price* in "flight prices and airport schedules API", returned money services, and the model concluded that the list covers only money. A weak match hides the full list, which is shown only when nothing matches.

Fixed the same day, before the days of use: every answer ends with the categories and says the list may have nothing for the question.

## Decisions that wait for the result

- Offer rarely used tools only when needed (see [0024](0024-tool-families.md)).
- Remove the overlap between the built-in tool rules and the coding rules.
- Narrow the allowed folder from the whole home folder.
