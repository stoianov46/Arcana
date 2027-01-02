---
type: reference
tags: [skill, defi, reference]
created: 2026-10-28
---

# API notes, checked against the live APIs (28 October 2026)

What differs from the two research notes next to this one ([[DeFi Pools API Reference - Complete Guide]], [[DeFi Pool Analysis Skill - Design & API Catalog]]). `scripts/dp_pool.py` already handles each point.

| Finding | What the script does |
|---|---|
| **Keyless DexPaprika** serves candles only for the last 24 hours (`plan_required` otherwise); its indicators endpoint works keyless at `interval=1h` | history comes from GeckoTerminal (about 120 daily candles); DexPaprika supplies the pool snapshot and the hourly indicators |
| `fee` in the DexPaprika pool is `null` for Uniswap v3 | the fee comes from GeckoTerminal (`pool_fee_percentage`) |
| `/pools/search` results list tokens **without symbols** (only ids) | `screen` asks each pool for its symbols |
| the VWAP and EMA indicators use `period` 14 / 20 by default (the notes' example used 20 for VWAP) | defaults are kept; the report says what it shows |
| GeckoTerminal `token=base` is the FIRST token of the pool name: `WETH / USDC` → base is WETH, `USDC / WETH` → base is USDC | `snapshot` reads both token prices and picks the volatile side; the research notes' "always use `token=quote`" rule is only for a stablecoin BASE |
| network ids differ: DexPaprika `ethereum` ↔ GeckoTerminal `eth` | mapped in the script (`GT_NET`) |
| GeckoTerminal free tier: about 5–7 requests a minute (HTTP 429) | the script makes two GeckoTerminal calls per pool (snapshot, analyze) and prints `RATE_LIMIT:`; the model then uses `wait` 65 s and repeats |
| DexPaprika prices a pool in its own orientation | the hourly indicators are only used when that price matches the token being analysed; the daily ones are always computed from the right token |
