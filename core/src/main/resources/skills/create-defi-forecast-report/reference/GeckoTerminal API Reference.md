---
created: 2026-10-26
updated: 2026-10-26
generator: claude-code
tags: [defi, reference, coingecko, geckoterminal, api]
type: reference
---

# GeckoTerminal API Reference

Endpoints checked against the live API on 2026-10-26. Used by [[create-defi-forecast-report.skill]]; the math is in [[Forecast Math Reference]]. Reports: [[DeFi Reports Index]].

## Basics
- **Base URL:** `https://api.geckoterminal.com/api/v2` · no key · header `accept: application/json;version=20230302`.
- **Rate limit: only about 5–7 requests per minute** on the free tier (in practice the 7th–8th call in a minute returns **HTTP 429** `You've exceeded the Rate Limit`). On 429: `wait(65)` then repeat the same call. The helper script spaces its calls 12.5 s apart.
- **History limit:** the free API only serves the **last 180 days** of OHLCV via `before_timestamp`; an older request gives **HTTP 401** `You can only access data from the past 180 days`. In practice: about 365 daily candles (2 pages) or about 4,300–5,000 hourly candles (5 pages).
- Numbers are mostly **strings**. Pool lists and details are JSON:API (`data`, `included`, `relationships`).
- Pools with more than 2 tokens are not supported for OHLCV. Uniswap v4 pool ids are 66-character hashes (`0x` + 64 hex).
- Network id is the `id` (`eth`, `arbitrum`, `base`, `bsc`, `polygon_pos`, `optimism`, `avax`, `solana`, …), not the display name. DEX ids come as `uniswap_v3_arbitrum`.

## Endpoints

| # | Purpose | Request | Notes |
|---|---|---|---|
| 1 | Networks | `GET /networks?page=1` | `data[].id`, `attributes.name`; follow `links.next` |
| 2 | DEXes of a network | `GET /networks/{network}/dexes?page=1` | ids like `uniswap_v3_arbitrum` |
| 3 | Trending pools (all) | `GET /networks/trending_pools?page&duration=5m\|1h\|6h\|24h&include=base_token,quote_token,dex,network` | |
| 4 | Trending (one network) | `GET /networks/{network}/trending_pools?...` | same params |
| 5 | **Pool snapshot** | `GET /networks/{network}/pools/{pool}?include=base_token,quote_token,dex,network&include_volume_breakdown=true&include_composition=true` | see fields below |
| 6 | Several pools | `GET /networks/{network}/pools/multi/{addr1,addr2,...}` | same params, comma-separated |
| 7 | Top pools of a network | `GET /networks/{network}/pools?page&sort=h24_volume_usd_desc\|h24_tx_count_desc` | |
| 8 | Top pools of a DEX | `GET /networks/{network}/dexes/{dex}/pools?page&sort=...` | `dex` = id from #2 |
| 9 | New pools | `GET /networks/{network}/new_pools?page` and `GET /networks/new_pools?page` | |
| 10 | Search pools | `GET /search/pools?query=<pool address / token address / symbol>&network=<id>&page` | |
| 11 | **OHLCV candles** | `GET /networks/{network}/pools/{pool}/ohlcv/{timeframe}?aggregate=1&limit=1000&currency=usd&token=base\|quote&before_timestamp=<unix>` | see below |
| 12 | Token USD prices | `GET /simple/networks/{network}/token_price/{addr1,addr2,...}` | up to 30 addresses; unknown ones are skipped |

## Pool snapshot (#5): fields in `data.attributes`
`name` (`USDC / WETH 0.05%`), `pool_name`, `pool_fee_percentage` (`0.05`), `address`, `pool_created_at`, `base_token_price_usd`, `quote_token_price_usd`, `base_token_liquidity_usd`, `quote_token_liquidity_usd`, `reserve_in_usd` (**TVL**), `fdv_usd`, `market_cap_usd`, `locked_liquidity_percentage`, `price_change_percentage.{m5,m15,m30,h1,h6,h24}`, `volume_usd.{m5…h24}`, `buy_volume_usd`, `sell_volume_usd`, `net_buy_volume_usd`, `transactions.{m5…h24}.{buys,sells,buyers,sellers}`.
`relationships.base_token / quote_token / dex.data.id`; token symbols are in `included[]` (`type: token`, `attributes.symbol`).

## OHLCV (#11)
- `timeframe`: `day` · `hour` · `minute`. `aggregate`: day `1`; hour `1`, `4`, `12`; minute `1`, `5`, `15`.
- `limit`: max **1000** per call (a day request may return fewer, about 183, because of the 180-day window).
- `currency`: `usd` (default) or `token`. `token`: `base` (default), `quote`, or a token address.
- **Which token to chart:** `token=base` gives the base token's price. If the base is a **stablecoin** (USDC, USDT, DAI…) that line is flat $1.00, so use **`token=quote`** (for `USDC / WETH` this returns WETH at about $2,300). The skill's script chooses this automatically.
- Response: `data.attributes.ohlcv_list` = array of `[timestamp, open, high, low, close, volume]`, **newest first**; volume is in USD when `currency=usd`. `meta.base/quote` describe the chart orientation (they swap with `token=quote`; do not use them to name the token).
- **Pagination (largest history):** repeat the call with `before_timestamp` = the oldest timestamp of the previous page until the page is empty or HTTP 401 appears. Consecutive pages overlap by one candle: drop duplicates by timestamp. Missing candles mean no trades in that period.

## Errors
| Code | Meaning | Action |
|---|---|---|
| 404 | network/pool not found or not indexed | check ids with #1 and #10 |
| 401 | history older than 180 days | stop paging, use what you have |
| 429 | rate limit (5–7 requests/min) | `wait(65)` and retry the same call |

Docs: <https://apiguide.geckoterminal.com/> · <https://docs.coingecko.com/reference/endpoint-overview>
