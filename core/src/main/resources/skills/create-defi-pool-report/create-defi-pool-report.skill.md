---
name: create-defi-pool-report
description: "Use it when asked which pool to use for a token pair (ETH/USD, WBTC:WETH), where to provide liquidity, or to compare a pair's pools. Finds the best pools across chains and writes one report with ASCII charts and a pick."
version: 3
type: skill
output: Research/DeFi/Reports
usage: "<token pair, e.g. ETH/USD or USDT-BTC>  [horizon: 1d | 7d | 30d | 90d]"
created: 2026-10-28
updated: 2026-11-02
generator: claude-code
tags: [skill, defi, dexpaprika, geckoterminal]
inputs: [pair, horizon]
needs: [todo, ask_user, run_command, wait, create_note, append_to_note, set_properties, read_note, edit_file]
requires:
  - "todo | step 1: write your task list with the todo tool"
  - "run_command ~ dp_pool.py compare | step 3: compare the pools of the pair"
  - "run_command ~ rpt.py new | step 4: get the unique title"
  - "create_note | step 5: create the report note"
  - "append_to_note ~ ## TL;DR | step 6: append part 1 (starts with ## TL;DR)"
  - "append_to_note ~ ## Pools compared | step 6: append part 2 (starts with ## Pools compared)"
  - "append_to_note ~ ## Market and forecast | step 6: append part 3 (starts with ## Market and forecast)"
  - "append_to_note ~ ## Liquidity ranges | step 6: append part 4 (starts with ## Liquidity ranges)"
  - "run_command ~ dp_pool.py verify => DATA_MATCH=yes | step 7: the numbers in the note must match the data"
  - "run_command ~ --kind pool => REPORT_VALID=yes | step 8: the report check must say REPORT_VALID=yes"
  - "set_properties | step 9: close the properties"
  - "run_command ~ --final => FINAL_OK=yes | step 9: the final check must say FINAL_OK=yes"
  - "run_command ~ rpt.py index => INDEX_OK=yes | step 10: rebuild the topic index"
---

# DeFi Pool Report (one token pair)

**What it does:** you give a token pair; the report answers: which pool, what it pays (APR now and its 90-day history), what to expect over your horizon (fees, impermanent loss, net result in a bad, typical and good case) and **how far to trust it (a Confidence score with reasons)**. A script finds EVERY pool of that pair on the big chains (DexPaprika), scores and ranks them, reads the pair's price history (GeckoTerminal), computes the market picture, a calibrated price range and liquidity ranges, and prints the report in four parts that end with **which pool to use and why**. You run the script and copy what it prints.

Standard: [[Report Standard]] · folders: [[Where Things Go]] · research behind it: [[API Notes (verified)]] · [[DeFi Pools API Reference - Complete Guide]] · [[DeFi Pool Analysis Skill - Design & API Catalog]].

- `DP` = `python3 {{skill}}/scripts/dp_pool.py` (all HTTP and maths). `RPT` = `python3 {{kit}}/rpt.py` (names, structure check, index). Python 3 standard library only.
- Results go to **`Research/DeFi/Reports/`** (always `folder="Research/DeFi/Reports"`), never inside the skill.
- Arcana watches the required steps: if you try to finish with one missing, it sends you back with a STOP message naming it. Do that step at once.
- Use only the tools in your tool list. A shell (`run_command`) is needed: without it say so and stop.

## 0. Hard rules
1. **ALL STEPS ARE REQUIRED**, in this order. Until the last step every reply of yours is a tool call. **Do not narrate** ("I will now…"): call the tool.
2. **Saving:** write the report ONLY with `create_note`, `append_to_note`, `set_properties` (and `read_note` to look). Never `write_file`. `edit_file` only to replace ONE wrong line that `verify` names with the script's text, never in the properties block.
3. **Never stop to complain about a missing input.** Ask with `ask_user` (2 to 5 short options, or an open question).
4. **Never invent numbers.** Every number in the report and in your answer comes from the script output. **Copy script text exactly**, character for character: tables, charts, headings. The charts are drawings of spaces and blocks: never retype or shorten them.
5. **A failed check is never ignored and the status never lies.** `DATA_MATCH=no` or `REPORT_VALID=no` with `FIX:` lines is normal ("not complete yet", not a crash): fixing the note is your only next action, and you run the checks again after EVERY fix. `status: done` only when the last check said `REPORT_VALID=yes`.
6. **Script errors have a meaning:** `RATE_LIMIT:` → `wait` 65 seconds, then run the SAME command again. `PLAN_LIMIT:` → do not retry, tell the user. `NETWORK_ERROR:` → `wait` 10 seconds, retry once. `NO_POOLS:` → tell the user and offer other chains or another pair with `ask_user`. `TOO_LITTLE_HISTORY:` → say the pair is too young, do not make up a forecast. `BAD_PAIR:` → ask for the pair again.
7. **No advice.** It is a screening aid. Never write "buy" or "sell"; the closing pick is about which pool fits the pair best.
8. **Refresh:** a message that starts `Refresh [[X]]` (from the Library's refresh key, then usually `: <the old question>`) asks for a new version of the report X. Do the whole run again; for anything the message does not say, `read_note` X and take it from its properties (`pair`, `horizon`). In the `create_note` properties add `supersedes: "[[X]]"` and make the first TL;DR bullet ``Replaces `X`.``. When the report checks have passed, ALSO call `set_properties(path=<path of X>, properties="status: superseded\nsuperseded_by: \"[[<new title>]]\"")`, then run the final check: it says what is still missing.

## 1. Inputs
| Name | Example | If missing |
|---|---|---|
| `pair` | `ETH/USD`, `usdt-btc`, `WBTC:WETH`, `ETHUSDC`, or two token addresses | `ask_user("Which token pair? For example ETH/USD or USDT-BTC")` (open question, no options) |
| `horizon` | `7d` | `ask_user("Forecast horizon?", ["1d","7d","30d","90d"])` |
| chains | default: ethereum, arbitrum, base, optimism, polygon, bsc, avalanche | not asked; if the user names chains pass `--chains ethereum,base` |

Pass the pair to the script exactly as the user wrote it. ETH means WETH, BTC means WBTC/cbBTC/BTCB, USD means USDC/USDT/DAI.

## 2. STEP 1: plan  [REQUIRED]
Call `todo`: inputs, compare, name, create, four parts, verify, check, close, index, answer (first `[~]`). Update it after steps 3, 6, 8 and 9. Then get the inputs (section 1), one question at a time.

## 3. STEP 3: compare the pools  [REQUIRED]
`run_command` with `timeout_seconds` 600 (it reads one volume history per pool and waits out rate limits): `DP compare --query "<pair as written>" --horizon <horizon>`.
It takes a minute to several minutes and ends with `COMPARE_DONE`, `PAIR=A / B` and `SUMMARY=…`. Keep `PAIR` (for the title) and `SUMMARY` (for step 9). On `RATE_LIMIT:` do what rule 6 says.

## 4. STEP 4: the name  [REQUIRED]
`RPT new --folder Research/DeFi/Reports --title "<A>-<B> pools"` (for example `ETH-USD pools`). Use the printed `TITLE`, `DATE`, `YEAR` exactly.

## 5. STEP 5: create the note  [REQUIRED]
`create_note(title=<TITLE>, folder="Research/DeFi/Reports", content=…)`; fill the angle brackets, no `<…>` may stay:
```
---
type: report
topic: defi-pool
kind: pool
skill: create-defi-pool-report
date: <DATE>
year: <YEAR>
folder: Research/DeFi/Reports
status: incomplete
summary: ""
pair: "<pair as written>"
horizon: <horizon>
tags: [report, defi-pool]
---

# <TITLE>
```
The path is `NOTE` = `Research/DeFi/Reports/<TITLE>.md`.

## 6. STEP 6: four parts, one at a time  [REQUIRED]
For N = 1, 2, 3, 4 in this order:
1. `run_command`: `DP part --n N --query "<pair as written>" --note "NOTE"` (for N = 1 you may leave `--note` out).
2. `append_to_note(path=NOTE, content=…)`: the printed text from its `## …` heading to its last line, WITHOUT the final `NEXT:` line. Copy exactly. Part 1 starts with `## TL;DR`; part 4 ends with `## Sources` and `## Method and gaps`.
The script refuses part N while part N-1 is not in the note (`STOP:`): do the missing one first.

## 7. STEP 7: do the numbers match?  [REQUIRED]
`DP verify --query "<pair as written>" --note "NOTE"`. `DATA_MATCH=yes` → go on. `FIX:` lines → do what each says (append a missing part with `append_to_note`; for a wrong line run `part --n N` again, `read_note` the note, and `edit_file` that exact line), then run it again.

## 8. STEP 8: is the report complete?  [REQUIRED]
`RPT check "NOTE" --kind pool`. `REPORT_VALID=yes` → go on. `FIX:` lines → fix and **run it again after EVERY fix**.

## 9. STEP 9: close  [REQUIRED]
Only after `REPORT_VALID=yes`: `set_properties(path=NOTE, properties="status: done\nsummary: <the SUMMARY line from step 3>\npick: <DEX> <pool name> <chain>")` (the pick as printed in the report's pick line). Then `RPT check "NOTE" --kind pool --final` → `FINAL_OK=yes`. If it says `FINAL_OK=no`, do its `FIX:` line and run it again. If you cannot make the report valid: `status: incomplete` and say what is missing.

## 10. STEP 10: index  [REQUIRED]
`RPT index --folder Research/DeFi/Reports` → `INDEX_OK=yes`.

**Then, last and optional (not a required step):** call `ask_user` with the question `Rate this report (1-5), or skip` and the options `1`, `2`, `3`, `4`, `5`, `Skip`. On a number call `set_properties(path=<the report's path>, properties="rating: N")`; on `Skip` do nothing.

## 11. The answer
One short message: the pick line (pool, chain, DEX, score), the three reasons from "Why this pool", the expected return over the horizon (fees, expected impermanent loss, net bad / typical / good, as printed), the **Confidence** line, the runner-up and any pool to avoid, the market in one line, the range to use, the `Score` chart copied from part 2, the note as `[[TITLE]]`, and "Screening aid, not financial advice." Call `todo` with every item `[x]` first.

## 12. How to read it (for your answer, never to change the report)
- **Pool score** (0-100): fee yield 30%, depth (TVL) 25%, steady volume (7-day against 30-day) 20%, age 10%, venue (a known DEX on a main chain) 15%. Yield = 24h volume × fee ÷ TVL, per year. Pools of the same pair share the same price, so the score is about the POOL; the market part (trend, RSI, volatility) is about the PAIR.
- **Forecast** is a random walk with 30-day volatility and no drift: the P10-P90 band is where the price stayed about 80% of the time; the calibration line says whether that held. It shows how far the price can move, not which way.
- **Ranges:** the ±1 sigma range earns more per dollar but is left more often; ±2 sigma needs less upkeep. "Fee yield ceiling" is theory; "Rule of thumb" is a rough guide. A pair in a clear trend punishes narrow ranges (impermanent loss): the report says so under "Watch out".

## 13. If something breaks
| Symptom | Do |
|---|---|
| `NOTE_NOT_FOUND` | pass the vault path of the note (`Research/DeFi/Reports/<TITLE>.md`) |
| `NO_COMPARE` | run step 3 first, with exactly the same `--query` text |
| `BAD_PAIR` | ask for two tokens |
| `NETWORK_UNSUPPORTED` | name the supported chains: ethereum, arbitrum, base, optimism, polygon, bsc, avalanche, solana |
| the note differs from the script | `verify` names the line: replace it with the script's text (run `part --n N` again) |
