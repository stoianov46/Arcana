---
name: create-defi-forecast-report
description: "Use it for a forecast, risk check or LP range for ONE specific DeFi pool (network + pool address). Downloads candle history from the free GeckoTerminal API and writes a report: statistics, anomalies, backtest, forecast charts, verdict."
usage: "<network> <pool address or token pair>  [horizon: 1d | 7d | 30d | 90d]"
version: 8
type: skill
output: Research/DeFi/Reports
created: 2026-10-25
updated: 2026-11-02
generator: claude-code
tags: [skill, defi, geckoterminal, forecast]
inputs: [networkId, poolAddress, horizon]
needs: [todo, current_time, ask_user, run_command, create_note, append_to_note, set_properties, elapsed_time, wait]
requires:
  - "todo | step 1: write your task list with the todo tool"
  - "run_command ~ gt_forecast.py snapshot | step 4: the pool snapshot"
  - "run_command ~ rpt.py new | step 5: get the unique title"
  - "create_note | step 6: create the report note"
  - "run_command ~ gt_forecast.py analyze | step 7: run the analysis"
  - "append_to_note ~ ## TL;DR | step 8: append part 1 (starts with ## TL;DR)"
  - "run_command ~ part --n 2 | step 8: fetch part 2"
  - "append_to_note ~ ## LP economics | step 8: append part 2 (starts with ## LP economics)"
  - "run_command ~ part --n 3 | step 8: fetch part 3"
  - "append_to_note ~ ## Concentrated-liquidity | step 8: append part 3 (starts with ## Concentrated-liquidity)"
  - "run_command ~ --kind forecast => REPORT_VALID=yes | step 9: the check must say REPORT_VALID=yes"
  - "set_properties | step 10: close the properties"
  - "run_command ~ --final => FINAL_OK=yes | step 10: the final check must say FINAL_OK=yes"
  - "run_command ~ rpt.py index => INDEX_OK=yes | step 11: rebuild the topic index"
---

# DeFi Forecast Report (one pool)

**What it does:** for ONE pool it downloads up to about 365 daily (or hourly) candles from the free GeckoTerminal API, runs statistics, an anomaly scan, a walk-forward backtest, a Monte-Carlo price forecast with charts, a concentrated-liquidity range study and a screening verdict, and saves one report in the standard layout: [[Report Standard]] · folders: [[Where Things Go]] · reference: [[GeckoTerminal API Reference]], [[Forecast Math Reference]], [[Report Example]] (what the report looks like).

- Scripts: `GT` = `python3 {{skill}}/scripts/gt_forecast.py` (all HTTP and maths, writes no file) and `RPT` = `python3 {{kit}}/rpt.py` (name, check, index). Always write the full path in the command.
- Results go to **`Research/DeFi/Reports/`** (always `folder="Research/DeFi/Reports"`), never inside the skill.
- Arcana watches the required steps: if you try to finish with one missing, it sends you back with a STOP message naming it. Do that step at once.
- Use only the tools in your tool list. A shell (`run_command`) is needed: without it say so and stop.

---

## 0. Hard rules (read twice)

1. **ALL 11 STEPS ARE REQUIRED**, in this order. Never skip, merge or reorder. A step is done when its tool call has been made and its result is in. Until step 11 every reply of yours is a tool call.
2. **Saving:** write the report ONLY with `create_note`, `append_to_note`, `set_properties` (and `read_note` to look). Never `write_file`; `edit_file` only to replace ONE wrong line the check names with the script's text, never in the properties block (use `set_properties` there).
3. **Never stop to complain about a missing input.** Ask with `ask_user` (2 to 5 short options, no `A)` or `1.` in front).
4. **Never invent numbers.** Every number in the report and in your answer comes from the script output.
5. **Copy script text exactly**, character for character. The charts are drawings made of spaces and symbols: never retype, shorten or replace them with a description.
6. **DO NOT NARRATE. Call the tool.** A reply without a tool call ends the run and the report stays unfinished. After each tool result call the next tool at once.
7. **A failed check is never ignored and the status never lies.** `REPORT_VALID=no` (a red `exit code 1`: "not complete yet", not a crash) means fixing the report is your only next action; run the check again after EVERY fix. `status: done` only when the LAST check said `REPORT_VALID=yes`.
8. **Stablecoin rule:** if the BASE token is a stablecoin (USDC, USDT, DAI…), its price is a flat $1.00 and a forecast of it is useless. The script then forecasts the QUOTE token (`forecast_token_side=quote` in `META`; for `USDC / WETH` that is WETH). From then on the quote token replaces the base token everywhere in what you write. Never mix the stable token's $1.00 into any number.
9. **No advice.** It is a screening aid; never write "buy" or "sell".
10. **Refresh:** a message that starts `Refresh [[X]]` (from the Library's refresh key, then usually `: <the old question>`) asks for a new version of the report X. Do the whole run again; for anything the message does not say, `read_note` X and take it from its properties (`network`, `pool_address`, `horizon`). In the `create_note` properties add `supersedes: "[[X]]"` and make the first TL;DR bullet ``Replaces `X`.``. When the report checks have passed, ALSO call `set_properties(path=<path of X>, properties="status: superseded\nsuperseded_by: \"[[<new title>]]\"")`, then run the final check: it says what is still missing.

---

## 1. Inputs

| Name | Example | If missing |
|---|---|---|
| `networkId` | `arbitrum` | `ask_user("Which network is the pool on?", ["arbitrum","eth","base","bsc","polygon_pos"])` (others: `optimism`, `avax`, `solana`; `GT networks` lists all) |
| `poolAddress` | `0xC6962004…E8D0` | run `GT top --network <networkId> --limit 5` (or `GT search --query <symbol> --network <networkId>` if the user named a token); put each printed line into the options of `ask_user("Which pool?", [...])`; take the `0x…` address from the chosen option |
| `horizon` | `30d` | `ask_user("Forecast horizon?", ["1d","7d","30d","90d"])` |

Ask one question at a time. The model name and the tokens spent are NOT inputs (Arcana records the model itself).

---

## 2. The workflow (every step is REQUIRED)

**STEP 1 [REQUIRED] - plan and clock.** Call `todo` with the steps (inputs, snapshot, name, note, analysis, parts, check, close, index, answer). Then call `current_time` and write down `START_ISO` = its ISO text without the `+02:00` part (like `2026-11-02T21:07:45`).

**STEP 2 [REQUIRED] - the inputs** `networkId`, `poolAddress`, `horizon` (section 1).

**STEP 3 [REQUIRED] - the way to run.** The scripts run through `run_command` (the app asks the user once). If it is refused or `python3` is missing, tell the user and stop.

**STEP 4 [REQUIRED] - pool snapshot.** Call `run_command` (`timeout_seconds` 200), with your values:
`GT snapshot --network arbitrum --pool 0xC6962004f452bE9203591991D15f6b388e09E8D0 --horizon 30d --started <START_ISO>`
Output blocks between `@@ NAME @@` lines: `META`, `TITLE_FOR_NEW`, `PROPERTIES`, `FACTS`.
- `ERROR: HTTP 404` -> `ask_user("Pool not found. What now?", ["Search by token symbol","Give another address","Give another network","Stop"])`, then repeat. No note exists yet.
- `ERROR: HTTP 429` -> section 3, then the same command again.

**STEP 5 [REQUIRED] - the name.** Call `run_command`: `RPT new --folder Research/DeFi/Reports --title "<the TITLE_FOR_NEW line>"`. Note the printed `TITLE`, `FOLDER` and `DATE`. If the snapshot's `PROPERTIES` block shows a different `date:` than this `DATE` (only after midnight), run the snapshot again with `--date <DATE>`.

**STEP 6 [REQUIRED] - create the note.** Call `create_note(title=<TITLE>, folder=<FOLDER>, content=...)`. The content is the `PROPERTIES` block (from `---` to `---`, exactly), an empty line, `# <TITLE>`, an empty line, and the `FACTS` lines (exactly). Arcana merges its own properties into the block, so the note ends with one. Keep the path `create_note` returns: `NOTE_PATH`.

**STEP 7 [REQUIRED] - the analysis.** Call `run_command` (`timeout_seconds` 600; one to three minutes because of the rate limit):
`GT analyze --network arbitrum --pool 0xC6962004f452bE9203591991D15f6b388e09E8D0 --horizon 30d --note "<NOTE_PATH>"`
It fetches as many candles as the free API allows (a `401` on a later page is normal: the free tier only serves 180 days back). The answer holds `@@ KEY_NUMBERS @@`, a `SUMMARY=` line and **part 1**.
- `ERROR: INSUFFICIENT_HISTORY` -> skip steps 8 and 9, in step 10 write `status: failed`, say why in the answer.
- `ERROR: HTTP 429` -> section 3, then the same command again.

**STEP 8 [REQUIRED] - the whole analysis into the note, 3 parts, one at a time.** The note has no analysis until you do this. For parts 1, 2, 3:
1. `append_to_note(path=<NOTE_PATH>, content=<the text between @@ PART n of 3 @@ and @@ END PART @@>)`: no `heading`, copied exactly, without the two marker lines.
2. Then `GT part --n <next number>` (the `NEXT:` line under each part says exactly what to do). **The script enforces the order:** it withholds part n+1 (red `exit code 1`, `STOP: part n is NOT in the report note yet`) until part n is really in the note, and prints part n again; append it and ask again.

Part 1 starts with `## TL;DR`. Part 2 starts with `## LP economics` and holds the two charts (an ASCII fan chart in a `text` block and a `mermaid` block: copy both exactly). Part 3 starts with `## Concentrated-liquidity range strategy` and ends with `## Sources` and `## Method and gaps`. The ASCII chart uses `•` history, `◆` now, `━` median, `▒` 50% range, `░` 90% range ([[Report Example]]).

**STEP 9 [REQUIRED] - the check.** Call `run_command`: `RPT check "<NOTE_PATH>" --kind forecast`. It must print `REPORT_VALID=yes`. On `REPORT_VALID=no` do each `FIX:` line (a missing part: `GT part --n <part>`, then `append_to_note` it exactly; a wrong line: `read_note`, then `edit_file` replacing exactly that line with the script's text), then run this step again. Never go to step 10 while it says no. After 3 failed checks go on: the status is then `incomplete`.

**STEP 10 [REQUIRED] - close the properties.** Call `elapsed_time(from="<START_ISO>")` and copy its `total_work_time` as it is. Then ONE `set_properties` call on `<NOTE_PATH>`, one `key: value` per line:
```
status: <done after REPORT_VALID=yes, else incomplete (or failed)>
summary: "<the SUMMARY= line, copied; no double quotes inside>"
work_time: <total_work_time>
verdict: <verdict from KEY_NUMBERS>
verdict_score: <score from KEY_NUMBERS>
```
Then `RPT check "<NOTE_PATH>" --kind forecast --final`. It must print `FINAL_OK=yes`. On `FINAL_OK=no` do what its `FIX:` line says (it gives the exact `set_properties` call) and run it again.

**STEP 11 [REQUIRED] - the index.** Call `run_command`: `RPT index --folder Research/DeFi/Reports` (it must print `INDEX_OK=yes`; it also refreshes the overview).

**Then, last and optional (not a required step):** call `ask_user` with the question `Rate this report (1-5), or skip` and the options `1`, `2`, `3`, `4`, `5`, `Skip`. On a number call `set_properties(path=<the report's path>, properties="rating: N")`; on `Skip` do nothing.

**ANSWER the user** in 4 to 6 lines. If `status` is `done`: the note as `[[TITLE]]`, total work time, verdict and score, the forecast median and 90% range, the suggested LP range (all from `KEY_NUMBERS` and `SUMMARY`), and that it is a screening tool, not advice. If `incomplete` or `failed`: say so first, name what is missing, give the note path; do not present numbers as a finished report.

---

## 3. Rate limit: 5 to 7 requests per minute

The script waits 12.5 s between calls and, on a 429, sleeps 65 s and retries 3 times (hence the 600 s timeout). If a run still ends with `ERROR: HTTP 429`: call `wait(seconds=65, reason="rate limit")` and run the **same command** again, at most 3 retries; then `ask_user("The API keeps refusing. What now?", ["Wait 2 more minutes and retry","Use fewer candles (add --max-pages 2)","Stop"])`.

## 4. How to read it (for your answer, never to change the report)

- **Forecast:** a Monte-Carlo walk with the pool's own volatility, calibrated by a walk-forward backtest; the 90% range is where the price stayed about nine times in ten. It shows how far the price can move, not which way; a "chance of a rise" near 50% means no edge.
- **Verdict (0 to 100):** a mechanical screen from fee yield, depth, volatility, the anomaly scan and the range model. It cannot see smart-contract risk, token risk, the liquidity map, MEV or news.
- **Ranges:** a narrow range earns more per dollar but is left more often; the report says which one beat simply holding in the simulation.

## 5. If something goes wrong

| Problem | Do this |
|---|---|
| `run_command` refused / `python3` missing | tell the user, stop |
| `ERROR: INSUFFICIENT_HISTORY` | `status: failed` (step 10), tell the user |
| `set_properties` complains | one `key: value` per line, separated by line breaks |
| `STOP: part n is NOT in the report note yet` | append the part the script printed, then ask for the next |
| `analyze --note` says the note is not found | pass the path `create_note` returned, or just the title |
