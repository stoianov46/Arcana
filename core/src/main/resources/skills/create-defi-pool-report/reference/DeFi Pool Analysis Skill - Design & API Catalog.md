---
created: 2026-10-28T19:40
generator: arcana
model: qwen3.5:9b
tags: [arcana]
---

# DeFi Pool Analysis Skill - Design & API Catalog

**Purpose:** Comprehensive skill for analyzing DeFi liquidity pools, generating forecasts, and providing investment recommendations.  
**Version:** 1.0 (design phase)  
**Primary source:** DexPaprika API (server-computed indicators) + GeckoTerminal (OHLCV backup)  
**Created:** 2026-10-28

---

## 🎯 SKILL OVERVIEW

### What It Does
For ONE DeFi liquidity pool:
1. Fetches complete pool snapshot (liquidity, volume, tokens, fees)
2. Downloads historical OHLCV data (up to API limits)
3. Calculates technical indicators (RSI, MACD, Bollinger Bands, VWAP, EMA)
4. Runs statistical analysis (volatility, trend, anomalies)
5. Generates price forecast with charts
6. Studies concentrated liquidity ranges (Uniswap v3/v4)
7. Provides investment verdict and recommendations
8. Saves structured report note

### Primary API: DexPaprika
**Base URL:** `https://api.dexpaprika.com/`  
**Why chosen:** Server-computed technical indicators save calculation time, ensures consistency across analyses

### Secondary API: GeckoTerminal / CoinGecko
**Base URL:** `https://api.geckoterminal.com/api/v2`  
**Why kept:** OHLCV backup, deep Uniswap v3/v4 coverage, cross-validation

---

## 📊 COMPLETE API CALL CATALOG

### PHASE 1: DISCOVERY & SCREENING

#### 1.1 List Available Chains
```bash
GET https://api.dexpaprika.com/networks
```
**Purpose:** Get all supported blockchain networks  
**Response:** Array of `{id, display_name, volume_usd_24h, txns_24h, pools_count}`  
**Use case:** Chain selection, activity ranking

#### 1.2 List DEXes on a Network
```bash
GET https://api.dexpaprika.com/networks/{network}/dexes?page=1&limit=50&sort=desc
```
**Parameters:**
- `network` (path): e.g., `ethereum`, `arbitrum`, `base`
- `page` (query, default 1): Page number (0-indexed)
- `limit` (query, default 10, max 100): Items per page
- `sort` (query): `asc` or `desc`

**Response:** Array of DEX objects with `dex_id`, `dex_name`, `volume_usd_24h`, `txns_24h`, `pools_count`  
**Use case:** Find top DEXes by volume, identify Uniswap V3 pools

#### 1.3 Advanced Pool Search & Filtering ⭐ CORE
```bash
GET https://api.dexpaprika.com/pools/search?chains=ethereum,arbitrum&dex_name=uniswap_v3&liquidity_usd_min=1000000&volume_usd_24h_min=500000&order_by=volume_usd_24h&sort=desc&limit=50
```

**Parameters:**
- `chains` (query): Comma-separated chain IDs (optional, defaults to all)
- `limit` (query, default 10, max 100): Results per page
- `cursor` (query): Pagination cursor from previous page

**FILTERS:**
| Filter | Type | Description |
|--------|------|-------------|
| `volume_usd_24h_min/max` | number | 24h volume range |
| `volume_usd_7d_min/max` | number | 7-day volume range |
| `volume_usd_30d_min/max` | number | 30-day volume range |
| `liquidity_usd_min/max` | number | TVL/liquidity range |
| `txns_24h_min/max` | integer | Transaction count range |
| `created_after/before` | string | Pool creation date (Unix, RFC3339, or relative like `-24h`) |
| `price_usd_min/max` | number | Current price range |
| `price_change_percentage_5m/1h/6h/24h/48h_min/max` | number | Price change filters |
| `dex_name` | string | Filter by DEX (e.g., `uniswap_v3`) |

**SORT OPTIONS:**
- `volume_usd_24h`, `volume_usd_7d`, `volume_usd_30d`
- `liquidity_usd`, `txns_24h`, `created_at`
- `price_usd`, `price_change_percentage_48h/24h/6h/1h/5m`

**Example - Find high-quality pools:**
```bash
# High liquidity, active volume, moderate price change
GET /pools/search?chains=ethereum,arbitrum,base&dex_name=uniswap_v3&liquidity_usd_min=5000000&volume_usd_24h_min=1000000&price_change_percentage_24h_min=-20&price_change_percentage_24h_max=50&order_by=volume_usd_24h&sort=desc&limit=30
```

**Example - Find trending pools:**
```bash
# Recent high activity
GET /pools/search?chains=arbitrum&created_after=-24h&txns_24h_min=100&order_by=txns_24h&sort=desc&limit=20
```

**Example - Search by token:**
```bash
# Find all pools for a specific token
GET /networks/ethereum/pools/search?token_address=0xC02aaA39b223FE8D0A0e5c4F27eAD301E65dCf&limit=50
```

---

### PHASE 2: POOL SNAPSHOT & METRICS

#### 2.1 Get Pool Details ⭐ ESSENTIAL
```bash
GET https://api.dexpaprika.com/networks/{network}/pools/{pool_address}?inversed=false
```

**Parameters:**
- `network` (path): e.g., `ethereum`, `arbitrum`, `base`
- `pool_address` (path): On-chain pool address (e.g., `0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b`)
- `inversed` (query, default false): Flip price ratio

**Response Structure:**
```json
{
  "id": "pool_id_or_address",
  "created_at_block_number": 15234567,
  "chain": "ethereum",
  "created_at": "2023-10-01T12:00:00Z",
  "factory_id": "0x...factory_address",
  "dex_id": "uniswap_v3",
  "dex_name": "Uniswap V3",
  "base_token_id": "0xc02aaa39b223fe8d0a0e5c4f27ead9083c756cc2",
  "quote_token_id": "0xa0b86991c6218b36c1d19d4a2e9eb0ce3606eb48",
  
  // Token pair
  "tokens": [
    {
      "id": "0xc02aaa39b223fe8d0a0e5c4f27ead9083c756cc2",
      "name": "Wrapped Ether",
      "symbol": "WETH",
      "chain": "ethereum",
      "decimals": 18,
      "fdv": 45000000000
    },
    {
      "id": "0xa0b86991c6218b36c1d19d4a2e9eb0ce3606eb48",
      "name": "USD Coin",
      "symbol": "USDC",
      "chain": "ethereum",
      "decimals": 6,
      "fdv": 75000000000
    }
  ],
  
  // Current price & metrics
  "last_price": 2340.50,
  "last_price_usd": 2340.50,
  "fee": 0.3,
  "price_time": "2026-10-28T14:30:00Z",
  "last_updated": "2026-10-28T14:30:05Z",
  
  // Time-series metrics (CRITICAL for analysis)
  "24h": {
    "last_price_usd_change": 5.7,
    "volume_usd": 5000000,
    "buy_usd": 2500000,
    "sell_usd": 2500000,
    "sells": 625,
    "buys": 625,
    "txns": 1250
  },
  "6h": {
    "last_price_usd_change": 2.3,
    "volume_usd": 2100000,
    "buy_usd": 1050000,
    "sell_usd": 1050000,
    "sells": 187,
    "buys": 193,
    "txns": 312
  },
  "1h": {
    "last_price_usd_change": -1.2,
    "volume_usd": 350000,
    "buy_usd": 175000,
    "sell_usd": 175000,
    "sells": 29,
    "buys": 30,
    "txns": 70
  },
  "30m": {
    "last_price_usd_change": -0.8,
    "volume_usd": 60000,
    "buy_usd": 30000,
    "sell_usd": 30000,
    "sells": 5,
    "buys": 5,
    "txns": 12
  },
  "15m": {
    "last_price_usd_change": 0.4,
    "volume_usd": 30000,
    "buy_usd": 15000,
    "sell_usd": 15000,
    "sells": 2,
    "buys": 3,
    "txns": 6
  },
  "5m": {
    "last_price_usd_change": 0.5,
    "volume_usd": 12000,
    "buy_usd": 6000,
    "sell_usd": 6000,
    "sells": 1,
    "buys": 1,
    "txns": 3
  }
}
```

**Key Metrics for Analysis:**
- **Liquidity (TVL):** `liquidity_usd` - risk buffer, slippage calculation
- **Volume:** `volume_usd_24h`, `volume_usd_7d`, `volume_usd_30d` - activity level
- **Price momentum:** `price_change_percentage_5m/1h/6h/24h/48h` - trend direction
- **Fee tier:** `fee` (e.g., 0.05, 0.3, 1.0) - profitability potential
- **Token pair:** Token symbols and FDV - quality assessment
- **Buy/Sell ratio:** From 24h/6h/1h data - sentiment analysis

**Use case:** Complete pool snapshot for investment decision

---

#### 2.2 Batch Pool Snapshots (Optimization)
```bash
GET https://api.dexpaprika.com/networks/{network}/pools/multi/{addr1,addr2,...}
```

**Parameters:**
- `network` (path): e.g., `ethereum`, `arbitrum`
- Pooled addresses in path (up to 10)

**Use case:** Get multiple pool snapshots in one request (performance optimization)

---

### PHASE 3: HISTORICAL DATA & TECHNICAL ANALYSIS

#### 3.1 OHLCV Historical Data ⭐ CRITICAL FOR FORECASTING
```bash
GET https://api.dexpaprika.com/networks/{network}/pools/{pool_address}/ohlcv?start=-7d&interval=1h&limit=168
```

**Parameters:**
- `network` (path): e.g., `ethereum`, `arbitrum`, `base`
- `pool_address` (path): Pool address
- `start` (query, REQUIRED): Start time - relative (`-24h`, `-7d`) or absolute (Unix timestamp, RFC3339)
- `end` (query, optional): End time (defaults to now)
- `limit` (query, default 10, max 1000): Number of candles
- `interval` (query, default 24h): Candle interval - `1m`, `5m`, `10m`, `15m`, `30m`, `1h`, `6h`, `12h`, `24h`

**Plan Limits:**
| Plan | Intervals | History Depth |
|------|-----------|---------------|
| Keyless | 1h, 6h, 12h, 24h | Last 24 hours |
| Free key | 10m+ | Last 7 days |
| Dev | All (1m-24h) | Last 30 days |
| Pro/Enterprise | All | Unlimited |

**Example - Get last 50 hourly candles:**
```bash
GET /networks/ethereum/pools/0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b/ohlcv?start=-50h&interval=1h&limit=50
```

**Example - Get daily candles for 30 days:**
```bash
GET /networks/ethereum/pools/0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b/ohlcv?start=-30d&interval=24h&limit=365
```

**Example - Get 1-hour candles for volatility analysis:**
```bash
GET /networks/arbitrum/pools/0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b/ohlcv?start=-7d&interval=1h&limit=168
```

**Response Structure:**
```json
[
  {
    "time_open": "2026-10-27T14:00:00Z",
    "time_close": "2026-10-27T15:00:00Z",
    "open": 2320.50,
    "high": 2350.75,
    "low": 2310.25,
    "close": 2340.00,
    "volume": 5000000
  },
  {
    "time_open": "2026-10-27T15:00:00Z",
    "time_close": "2026-10-27T16:00:00Z",
    "open": 2340.00,
    "high": 2380.50,
    "low": 2335.00,
    "close": 2370.25,
    "volume": 6200000
  }
]
```

**Use case:** Historical price data for technical analysis and forecasting

---

#### 3.2 Technical Indicators ⭐ AUTOMATED ANALYSIS
**Endpoint:** `GET https://api.dexpaprika.com/networks/{network}/pools/{pool_address}/indicators`

**Parameters:**
- `network` (path): e.g., `ethereum`, `arbitrum`
- `pool_address` (path): Pool address
- `indicator` (query, REQUIRED): One of:
  - `rsi` - Relative Strength Index
  - `ema` - Exponential Moving Average
  - `macd` - Moving Average Convergence Divergence
  - `bbands` - Bollinger Bands
  - `vwap` - Volume Weighted Average Price
- `interval` (query, default 24h): `1m`, `5m`, `10m`, `15m`, `30m`, `1h`, `6h`, `12h`, `24h`, `1d`
- `limit` (query, default 100, max 1000): Number of values
- `start` (query, optional): Start time
- `end` (query, optional): End time
- `cursor` (query, optional): Pagination cursor

**Indicator-Specific Parameters:**
| Indicator | Parameter | Default | Range | Description |
|-----------|-----------|---------|-------|-------------|
| RSI | `period` | 14 | 1-200 | Window for calculation |
| EMA | `period` | 20 | 1-200 | Smoothing period |
| MACD | `fast_period` | 12 | 1-200 | Fast EMA window |
| MACD | `slow_period` | 26 | 2-200 | Slow EMA window |
| MACD | `signal_period` | 9 | 1-200 | Signal line window |
| BBands | `std_dev` | 2 | 0 < x ≤ 10 | Standard deviation multiplier |

**Example - Get RSI (14-period) hourly:**
```bash
GET /networks/ethereum/pools/0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b/indicators?indicator=rsi&interval=1h&limit=50
```

**Example - Get MACD with custom periods:**
```bash
GET /networks/ethereum/pools/0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b/indicators?indicator=macd&interval=1h&fast_period=12&slow_period=26&signal_period=9
```

**Example - Get Bollinger Bands (2 std dev):**
```bash
GET /networks/ethereum/pools/0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b/indicators?indicator=bbands&interval=1h&std_dev=2
```

**Example - Get VWAP:**
```bash
GET /networks/arbitrum/pools/0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b/indicators?indicator=vwap&interval=1h&period=20
```

**Response Structure (RSI example):**
```json
{
  "network": "ethereum",
  "pool_address": "0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b",
  "indicator": "rsi",
  "interval": "1h",
  "parameters": {
    "period": 14
  },
  "data": [
    {
      "timestamp": "2026-10-27T14:00:00Z",
      "value": 58.21
    },
    {
      "timestamp": "2026-10-27T15:00:00Z",
      "value": 61.45
    }
  ],
  "has_next_page": false,
  "next_cursor": ""
}
```

**Response Structure (MACD example):**
```json
{
  "network": "ethereum",
  "pool_address": "...",
  "indicator": "macd",
  "interval": "1h",
  "parameters": {
    "fast_period": 12,
    "slow_period": 26,
    "signal_period": 9
  },
  "data": [
    {
      "timestamp": "2026-10-27T14:00:00Z",
      "macd": 12.5,
      "signal": 10.2,
      "histogram": 2.3
    },
    {
      "timestamp": "2026-10-27T15:00:00Z",
      "macd": 14.8,
      "signal": 11.5,
      "histogram": 3.3
    }
  ]
}
```

**Response Structure (BBands example):**
```json
{
  "network": "ethereum",
  "pool_address": "...",
  "indicator": "bbands",
  "interval": "1h",
  "parameters": {
    "period": 20,
    "std_dev": 2
  },
  "data": [
    {
      "timestamp": "2026-10-27T14:00:00Z",
      "upper": 2450.00,
      "middle": 2340.00,
      "lower": 2230.00
    }
  ]
}
```

**Analysis Interpretation:**

| Indicator | Signal | Meaning |
|-----------|--------|---------|
| **RSI** | 30-40 | Oversold (potential buy) |
| **RSI** | 60-70 | Overbought (potential sell) |
| **RSI** | 40-60 | Neutral zone |
| **MACD** | MACD > Signal + Histogram > 0 | Bullish trend |
| **MACD** | MACD < Signal + Histogram < 0 | Bearish trend |
| **MACD** | Histogram turning positive | Bullish crossover |
| **BBands** | Price near upper band | Overextended (sell consideration) |
| **BBands** | Price near lower band | Oversold (buy consideration) |
| **BBands** | Price in middle 50% | Normal range |
| **VWAP** | Price > VWAP | Bullish bias |
| **VWAP** | Price < VWAP | Bearish bias |

**Use case:** Automated technical analysis without manual calculation

---

#### 3.3 Token Details & Batch Prices
```bash
# Get token metadata and summary
GET https://api.dexpaprika.com/networks/{network}/tokens/{token_address}

# Batch prices for up to 10 tokens (optimization)
GET https://api.dexpaprika.com/networks/{network}/multi/prices?tokens=0xaddr1,0xaddr2,...
```

**Use case:** Token metadata, FDV, liquidity summary, batch price lookups

---

### PHASE 4: GEOCKOTERMINAL BACKUP (OHLCV + Pool Data)

#### 4.1 Base Configuration
```bash
Base URL: https://api.geckoterminal.com/api/v2
Header: accept: application/json;version=20230302
Rate limit: ~5-7 requests/minute (free tier)
History limit: 180 days via before_timestamp parameter
```

#### 4.2 Network & DEX Discovery
```bash
# List networks
GET /networks?page=1

# List DEXes on a network
GET /networks/{network}/dexes?page=1
```

**Network IDs:** `eth`, `arbitrum`, `base`, `bsc`, `polygon_pos`, `optimism`, `avax`, `solana`, etc.  
**DEX IDs:** `uniswap_v3_arbitrum`, `curve_arbitrum`, etc.

#### 4.3 Pool Search
```bash
# Search by token/address
GET /search/pools?query={pool_address|token_address|symbol}&network={id}&page=1

# Trending pools (all networks)
GET /networks/trending_pools?page=1&duration=24h
# duration options: 5m, 1h, 6h, 24h

# New pools
GET /networks/{network}/new_pools?page=1

# Top pools by network
GET /networks/{network}/pools?page=1&sort=h24_volume_usd_desc
```

#### 4.4 Pool Snapshot (GeckoTerminal)
```bash
GET /networks/{network}/pools/{pool}?include=base_token,quote_token,dex,network&include_volume_breakdown=true&include_composition=true
```

**Response fields:** `name`, `pool_fee_percentage`, `address`, `reserve_in_usd` (TVL), `fdv_usd`, `market_cap_usd`, `price_change_percentage.{m5,m15,m30,h1,h6,h24}`, `volume_usd.{m5…h24}`, `transactions.{m5…h24}.{buys,sells,buyers,sellers}`

#### 4.5 OHLCV Candles (GeckoTerminal)
```bash
GET /networks/{network}/pools/{pool}/ohlcv/{timeframe}?aggregate=1&limit=1000&currency=usd&token=base|quote&before_timestamp={unix}
```

**Parameters:**
- `timeframe`: `day`, `hour`, `minute`
- `aggregate`: 
  - For `day`: `1`
  - For `hour`: `1`, `4`, `12`
  - For `minute`: `1`, `5`, `15`
- `limit`: Max **1000** per call (a day returns ~183 due to 180-day limit)
- `currency`: `usd` (default) or `token`
- `token`: 
  - `base` (default) - charts base token price
  - `quote` - charts quote token price

**Critical:** If base token is stablecoin (USDC, USDT), use `token=quote` to chart the volatile token.

#### 4.6 Token Prices (Batch)
```bash
GET /simple/networks/{network}/token_price/{addr1,addr2,...}
# Up to 30 addresses in one request
```

---

## 📋 COMPLETE API CALL SEQUENCE FOR POOL ANALYSIS

### Workflow Diagram
```
┌─────────────────────────────────────────────────────────────┐
│ PHASE 1: DISCOVERY & SCREENING                              │
├─────────────────────────────────────────────────────────────┤
│ 1. GET /networks → List chains, rank by volume              │
│    ↓                                                        │
│ 2. GET /networks/{chain}/dexes → Find top DEXes            │
│    ↓                                                        │
│ 3. GET /pools/search?chains=...&dex_name=uniswap_v3&...    │
│    Filter: liquidity, volume, price change                  │
│    Sort by: volume_24h, liquidity_usd                       │
│    ↓                                                        │
│ 4. GET /networks/{chain}/pools/{pool} → Pool snapshot      │
│    Get: liquidity, tokens, fees, price metrics              │
└─────────────────────────────────────────────────────────────┘
                              ↓
┌─────────────────────────────────────────────────────────────┐
│ PHASE 2: HISTORICAL DATA & TECHNICAL ANALYSIS              │
├─────────────────────────────────────────────────────────────┤
│ 5. GET /networks/{chain}/pools/{pool}/ohlcv?start=-7d&...  │
│    Get OHLCV candles (1h, daily as needed)                  │
│    ↓                                                        │
│ 6. GET /networks/{chain}/pools/{pool}/indicators?indicator=rsi|macd|bbands|vwap|ema│
│    Get server-computed technical indicators                  │
│    ↓                                                        │
│ 7. Analyze: RSI, MACD crossovers, BBands position, VWAP    │
└─────────────────────────────────────────────────────────────┘
                              ↓
┌─────────────────────────────────────────────────────────────┐
│ PHASE 3: FORECASTING & VERDICT                             │
├─────────────────────────────────────────────────────────────┤
│ 8. Calculate: volatility, trend, support/resistance         │
│    ↓                                                        │
│ 9. Generate forecast with charts (fan chart, mermaid)       │
│    ↓                                                        │
│ 10. Study concentrated liquidity ranges (Uniswap v3/v4)     │
│    ↓                                                        │
│ 11. Provide investment verdict and recommendations           │
└─────────────────────────────────────────────────────────────┘
```

---

## 🎯 RECOMMENDED API CALLS FOR INVESTMENT ANALYSIS

### For High-Quality Pool Discovery:
```bash
# Step 1: Get active chains
GET https://api.dexpaprika.com/networks?limit=20

# Step 2: Find top DEXes on Ethereum L2s
GET https://api.dexpaprika.com/networks/arbitrum/dexes?sort=desc&limit=10
GET https://api.dexpaprika.com/networks/base/dexes?sort=desc&limit=10

# Step 3: Screen for quality pools (liquidity + volume + price momentum)
GET https://api.dexpaprika.com/pools/search?chains=arbitrum,base,ethereum&dex_name=uniswap_v3&liquidity_usd_min=5000000&volume_usd_24h_min=1000000&price_change_percentage_24h_min=-20&price_change_percentage_24h_max=50&order_by=volume_usd_24h&sort=desc&limit=30

# Step 4: Get pool snapshots for top candidates
GET https://api.dexpaprika.com/networks/arbitrum/pools/0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b

# Step 5: Get OHLCV for analysis
GET https://api.dexpaprika.com/networks/arbitrum/pools/0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b/ohlcv?start=-30d&interval=24h&limit=365

# Step 6: Get technical indicators
GET https://api.dexpaprika.com/networks/arbitrum/pools/0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b/indicators?indicator=rsi&interval=1h&limit=50
GET https://api.dexpaprika.com/networks/arbitrum/pools/0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b/indicators?indicator=macd&interval=1h
GET https://api.dexpaprika.com/networks/arbitrum/pools/0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b/indicators?indicator=bbands&interval=1h
GET https://api.dexpaprika.com/networks/arbitrum/pools/0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b/indicators?indicator=vwap&interval=1h
```

---

## 📊 DATA MODEL FOR ANALYSIS

### Pool Analysis Data Structure:
```json
{
  "pool": {
    "basic_info": {
      "address": "0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b",
      "name": "WETH / USDC 0.3%",
      "chain": "arbitrum",
      "dex": "uniswap_v3",
      "fee_tier": 0.3,
      "created_at": "2023-10-01T12:00:00Z"
    },
    
    "snapshot": {
      "price_usd": 2340.50,
      "liquidity_usd": 85000000,
      "volume_24h_usd": 5000000,
      "volume_7d_usd": 35000000,
      "volume_30d_usd": 120000000,
      "fdv_token": 45000000000,
      "market_cap_token": 42000000000,
      "price_change_24h_pct": 5.7,
      "price_change_6h_pct": 2.3,
      "price_change_1h_pct": -1.2,
      "buy_volume_24h_usd": 2500000,
      "sell_volume_24h_usd": 2500000,
      "net_flow_24h_usd": 0
    },
    
    "token_pair": {
      "base_token": {
        "symbol": "WETH",
        "name": "Wrapped Ether",
        "fdv_usd": 45000000000,
        "decimals": 18
      },
      "quote_token": {
        "symbol": "USDC",
        "name": "USD Coin",
        "fdv_usd": 75000000000,
        "decimals": 6
      }
    },
    
    "technical_indicators": {
      "rsi_14": {
        "current": 58.21,
        "trend": "neutral",
        "signal": "hold"
      },
      "macd": {
        "macd_line": 12.5,
        "signal_line": 10.2,
        "histogram": 2.3,
        "signal": "bullish"
      },
      "bbands": {
        "upper": 2450.00,
        "middle": 2340.00,
        "lower": 2230.00,
        "position_pct": 46.7,
        "width_pct": 9.4,
        "signal": "neutral"
      },
      "vwap_24h": {
        "value": 2325.00,
        "price_vs_vwap_pct": 0.67,
        "signal": "slightly_bullish"
      },
      "ema_20": {
        "value": 2335.00,
        "price_vs_ema_pct": 0.21,
        "signal": "above_ema_bullish"
      }
    },
    
    "ohlcv_analysis": {
      "trend": "uptrend",
      "volatility_14d": 12.5,
      "support_levels": [2230, 2180, 2100],
      "resistance_levels": [2450, 2500, 2600],
      "avg_volume_24h": 4500000,
      "volume_trend": "increasing"
    },
    
    "quality_score": {
      "liquidity_score": 85,
      "volume_score": 75,
      "momentum_score": 70,
      "technical_score": 80,
      "overall_score": 82,
      "rating": "GOOD"
    },
    
    "investment_recommendation": {
      "score": 82,
      "action": "BUY",
      "entry_zone_usd": [2230, 2300],
      "stop_loss_usd": 2180,
      "take_profit_1_usd": 2450,
      "take_profit_2_usd": 2600,
      "risk_level": "medium",
      "time_horizon": "7-30 days",
      "rationale": [
        "RSI neutral (58) - room to grow",
        "MACD bullish crossover confirmed",
        "Price above VWAP and middle BBands",
        "Strong liquidity ($85M)",
        "Healthy volume/TVL ratio (5.9%)"
      ]
    }
  }
}
```

---

## ⚠️ RATE LIMITING & BEST PRACTICES

### DexPaprika Rate Limits:
- **Keyless:** Limited rate, use for discovery and spot checks only
- **Free key:** Register at `console.dexpaprika.com` - recommended for production
- **Batch requests:** Use `/multi/prices` for up to 10 tokens (saves round trips)

### GeckoTerminal Rate Limits:
- **~5-7 requests/minute** on free tier
- On 429: `wait(65)` then retry same call
- OHLCV limited to 180 days via `before_timestamp` parameter

### Recommended Request Pattern:
```python
# Batch similar requests together
requests = [
    # Phase 1: Discovery (low priority, can batch)
    GET /networks,
    GET /networks/arbitrum/dexes,
    
    # Phase 2: Pool screening (medium priority)
    GET /pools/search?chains=arbitrum&dex_name=uniswap_v3&liquidity_usd_min=5000000...
    
    # Phase 3: Individual pool analysis (high priority, respect rate limits)
    GET /networks/arbitrum/pools/{pool}/ohlcv?start=-7d&interval=1h
    GET /networks/arbitrum/pools/{pool}/indicators?indicator=rsi&interval=1h
    GET /networks/arbitrum/pools/{pool}/indicators?indicator=macd&interval=1h
]

# Implement rate limiter
class RateLimiter:
    def __init__(self, requests_per_minute=5):
        self.interval = 60 / requests_per_minute
    
    def request(self, url, **kwargs):
        time.sleep(self.interval)
        response = requests.get(url, **kwargs)
        
        if response.status_code == 429:
            retry_after = int(response.headers.get('Retry-After', 65))
            time.sleep(retry_after)
            return self.request(url, **kwargs)
        
        return response
```

---

## 🎯 SKILL DESIGN SUMMARY

### Input Parameters:
- `networkId` (string): e.g., `arbitrum`, `ethereum`, `base`
- `poolAddress` (string): On-chain pool address
- `horizon` (string): Forecast horizon - `1d`, `7d`, `30d`, `90d`
- `llm-model` (string): LLM model name for forecast generation

### Output:
- Structured report note with:
  - Pool snapshot & metrics
  - Technical analysis (RSI, MACD, BBands, VWAP)
  - Price forecast with charts
  - Investment verdict and recommendations
  - Risk assessment

### API Sources:
1. **Primary:** DexPaprika (indicators + pool data + OHLCV)
2. **Secondary:** GeckoTerminal (OHLCV backup, deep Uniswap coverage)
3. **Tertiary:** DefiLlama (macro TVL context only)

### Key Features:
- ✅ Server-computed technical indicators (no manual calculation)
- ✅ Multi-chain support (Ethereum L2s + major chains)
- ✅ OHLCV historical data for forecasting
- ✅ Concentrated liquidity range analysis (Uniswap v3/v4)
- ✅ Automated investment verdict with scoring system
- ✅ Rate limiting protection built-in

---

## 📈 NEXT STEPS FOR IMPLEMENTATION

1. **Create skill script** based on this API catalog
2. **Implement rate limiter** for DexPaprika/GeckoTerminal
3. **Build pool screener** using `/pools/search` with customizable filters
4. **Create indicator calculator** (or use DexPaprika's server-computed indicators)
5. **Develop forecasting model** based on OHLCV + indicators
6. **Generate investment recommendations** with scoring system
7. **Add DefiLlama TVL context** for chain-level analysis

---

*This design document consolidates verified APIs from multiple sources for comprehensive DeFi pool analysis and investment recommendation.*
