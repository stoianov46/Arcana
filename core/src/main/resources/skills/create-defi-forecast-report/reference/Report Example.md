---
created: 2026-10-26
updated: 2026-10-26
generator: claude-code
tags: [defi, reference, example]
type: reference
---

# Report Example

A real excerpt of what [[create-defi-forecast-report.skill]] produces (pool USDC / WETH 0.05% on arbitrum, horizon 30d, run on 2026-10-26). The script prints the whole report in 3 parts; the model appends each part to the report note exactly as printed. Formulas: [[Forecast Math Reference]]. Endpoints: [[GeckoTerminal API Reference]].

## The note's properties (standard, then the pool's own)

```
---
type: report
topic: defi-forecast
kind: forecast
skill: create-defi-forecast-report
date: 2026-10-26
year: 2026
folder: Research/DeFi/Reports
status: done                      # incomplete while the check fails
summary: "USDC / WETH on arbitrum, WETH over 30d: median $2331.49, 90% range $1768.72 - $3082.45, chance of a rise 50%; LP verdict WEAK (38/100) ..."
network: arbitrum
pool_name: "USDC / WETH 0.05%"
pool_address: "0xC6962004f452bE9203591991D15f6b388e09E8D0"
dex: uniswap_v3
horizon: 30d
forecast_token: WETH
started: 2026-10-26T18:05:12
work_time: 5 min 12 s
verdict: WEAK
verdict_score: 38
tags: [report, forecast, defi, arbitrum, usdc, weth, uniswap_v3]
---
```
The file is `<pool name> <network> forecast <horizon> <date>.md` in `Research/DeFi/Reports/` (made by `rpt.py new`); `model` and `generator` are added by Arcana.

## The report sections, in order (the standard headings; `rpt.py check --kind forecast` verifies them)
- TL;DR
- Pool snapshot (now)
- Statistics from the candle history (364 day candles)
- Pool state
- Anomaly scan
- LP economics (rough)
- Forecast - WETH over 30d
- Concentrated-liquidity range strategy (Uniswap v3 style, 30d)
- Investment verdict (screening score, not advice)
- Backtest - can the bands be trusted?
- Sources (the two API endpoints with the date fetched, plus [[GeckoTerminal API Reference]] and [[Forecast Math Reference]])
- Method and gaps (what was fetched, warnings, what the numbers cannot see)

## The ASCII fan chart (Part 2) - copy it character for character
It is drawn in a monospace font: `•` is the real price history, `◆` is now, `━` the forecast median, `▒` the 50% range (p25-p75), `░` the 90% range (p5-p95). The left axis is the price in USD; the bottom axis is time (days from now). The fan widens with the square root of time and is symmetric: it shows a range, not a direction.

```text
        WETH forecast, 30d ahead (USD)
3121.86 ┤                                ┆                                ░
        ┤                                ┆                          ░░░░░░░
        ┤                                ┆                    ░░░░░░░░░░░░░
        ┤                                ┆               ░░░░░░░░░░░░░░░░░░
2773.72 ┤                                ┆          ░░░░░░░░░░░░░░░░░░░░░░░
        ┤••••••••••••                    ┆       ░░░░░░░░░░░░░░░░░░░░░░░░░░
        ┤                                ┆   ░░░░░░░░░░░░░░░░░░░░░▒▒▒▒▒▒▒▒▒
        ┤            ••••• •             ┆ ░░░░░░░░░▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒
2425.58 ┤                 • ••••••••••   ┆░▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒
        ┤                             •••◆━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
        ┤                                ┆░▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒
        ┤                                ┆ ░░░░░░░▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒▒
2077.45 ┤                                ┆    ░░░░░░░░░░░░░░░░░░░▒▒▒▒▒▒▒▒▒▒
        ┤                                ┆        ░░░░░░░░░░░░░░░░░░░░░░░░░
        ┤                                ┆              ░░░░░░░░░░░░░░░░░░░
        ┤                                ┆                      ░░░░░░░░░░░
1729.31 ┤                                ┆                                ░
        └──────────────────────────────────────────────────────────────────
         -30d                           now                            +30d

• history   ◆ now   ━ median   ▒ 50% range (p25-p75)   ░ 90% range (p5-p95)
```

## The TL;DR at the top of the report (Part 1)

## TL;DR

- **USDC / WETH** on **arbitrum**, forecast token **WETH** (base token USDC is a stablecoin (flat price) - forecasting the quote token).
- Price now **$2333.94**; in **30d** the **median is $2331.49**, the **90% range is $1768.72 - $3082.45**, the 50% range $2087.84 - $2609.38.
- Chance it is higher than now at the horizon: **50%** (a coin flip is 50%; a number near 50% means no directional edge).
- State: trend **SIDEWAYS / MIXED** (moderate), volatility **LOW**, activity **STEADY**.
- **Verdict for a liquidity provider: WEAK (score 72/100)**; anomaly scan **CALM**; best range for 30d: **$1416.35 - $3845.99 (+-64.8%)** (P stays in range the whole time 100%, expected net vs holding -0.92% - LP is expected to lose to simply holding).
- Candles used: **364 day candles** (2025-10-28 00:00 -> 2026-10-26 00:00 UTC).

## The verdict block (Part 3)

## Investment verdict (screening score, not advice)

**WEAK - 72 / 100**

| Factor | Points |
|---|---|
| Liquidity depth (TVL) | 15 / 15 |
| Trading activity (30d volume / TVL = 1.09) | 15 / 15 |
| Fee yield (30d fee APR 20.0%) | 12 / 15 |
| Best range beats just holding (P=50%, mean -0.92%) | 0 / 25 |
| Calm market (anomaly score 0) | 15 / 15 |
| Pool history (1236 days old) | 10 / 10 |
| Volatility regime LOW | 5 / 5 |

- **Verdict capped: in every simulated range the expected fees fall short of impermanent loss versus simply holding.**
- **Reading:** the economics or the conditions are poor; fees probably do not pay for the impermanent loss and price risk.
- **Re-check or leave when:** the price leaves the range or nears an edge; the volatility percentile goes above 85%; the anomaly score reaches 50; TVL falls by a third or more; 24h turnover drops below 0.05.
- This is a mechanical screen built from public candle data and today's snapshot. It cannot see smart-contract risk, token risk, the liquidity map, MEV or news.
