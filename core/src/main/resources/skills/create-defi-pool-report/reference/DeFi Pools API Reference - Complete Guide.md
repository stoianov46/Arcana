---
created: 2026-10-28T19:27
generator: arcana
model: qwen3.5:9b
tags: [arcana]
---

# DeFi Pools API Reference - Complete Guide

**Purpose:** Comprehensive catalog of verified APIs for analyzing DeFi liquidity pools, trading data, indicators, and investment recommendations.  
**Last updated:** 2026-10-28  
**Focus:** Uniswap (primary) + Curve (secondary) across Ethereum L2s and major chains.

---

## 📊 API Sources Overview

| Source | Base URL | Free Tier | Key Strength | Best For |
|--------|----------|-----------|--------------|----------|
| **GeckoTerminal** | `https://api.geckoterminal.com/api/v2` | ~5-7 req/min, 180d history | OHLCV candles, pool snapshots, Uniswap v3/v4 | Price charts, TVL, volume metrics |
| **DexPaprika** | `https://api.dexpaprika.com/` | Keyless (limited), Dev/Pro plans | Technical indicators (RSI/EMA/MACD/BB/VWAP), multi-chain | Indicators, pool filtering, token screener |
| **DefiLlama** | `https://api.llama.fi` | Limited endpoints | TVL by protocol, chain stats | Protocol-level TVL, yield context |

---

## 🎯 PRIMARY SOURCE: DexPaprika API (Recommended for Pool Analysis)

### Base URL
```
https://api.dexpaprika.com/
```

### Authentication
- **Keyless:** Works without API key (limited rate)
- **Free Key:** Register at `https://console.dexpaprika.com` → raises limits
- **Dev/Pro:** Paid plans for higher limits and finer intervals

### Rate Limits
| Plan | Intervals | History Depth |
|------|-----------|---------------|
| Keyless | 1h, 6h, 12h, 24h | Last 24 hours |
| Free key | 10m+ | Last 7 days |
| Dev | All (1m-24h) | Last 30 days |
| Pro/Enterprise | All | Unlimited |

---

### 🔍 CORE ENDPOINTS

#### 1. Networks List
**Purpose:** Get all supported blockchain networks with metrics  
**Endpoint:** `GET /networks`  
**Response:** Array of network objects

```json
{
  "id": "ethereum",
  "display_name": "Ethereum",
  "volume_usd_24h": 921653477.26,
  "txns_24h": 101546,
  "pools_count": 4583
}
```

**Use case:** Discover available chains, rank by activity

---

#### 2. DEXes on a Network
**Purpose:** List all DEXes on a specific blockchain  
**Endpoint:** `GET /networks/{network}/dexes?page={page}&limit={limit}&sort={asc|desc}`  

**Parameters:**
- `network` (path): e.g., `ethereum`, `arbitrum`, `solana`
- `page` (query, default 1): Page number (0-indexed)
- `limit` (query, default 10, max 100): Items per page
- `sort` (query): `asc` or `desc`

**Response:** Array of DEX objects

```json
{
  "dex_name": "Uniswap V3",
  "dex_id": "uniswap_v3",
  "chain": "ethereum",
  "protocol": "uniswapv3",
  "volume_usd_24h": 50000000,
  "txns_24h": 15000,
  "pools_count": 1200
}
```

**Use case:** Find top DEXes by volume, identify Uniswap V3 pools

---

#### 3. Advanced Pool Filtering (Multi-chain) ⭐ MOST IMPORTANT
**Purpose:** Search and filter pools across multiple chains with advanced criteria  
**Endpoint:** `GET /pools/search`  

**Parameters:**
- `chains` (query): Comma-separated chain IDs (e.g., `ethereum,arbitrum,polygon`) - optional, defaults to all
- `limit` (query, default 10, max 100): Results per page
- `cursor` (query): Pagination cursor from previous page (requires API key)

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

**Example:** Find high-volume Uniswap V3 pools on Ethereum with min $1M liquidity
```
GET /pools/search?chains=ethereum&dex_name=uniswap_v3&liquidity_usd_min=1000000&limit=20&order_by=volume_usd_24h&sort=desc
```

**Response:** Paginated array of pool results with prices and volumes

```json
{
  "results": [
    {
      "id": "0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b",
      "dex_id": "uniswap_v3",
      "dex_name": "Uniswap V3",
      "chain": "ethereum",
      "created_at_block_number": 12345678,
      "created_at": "2023-09-15T10:30:00Z",
      "volume_usd_24h": 5000000.50,
      "transactions_24h": 1250,
      "price_usd": 2340.50,
      "price_change_percentage_5m": 0.5,
      "price_change_percentage_1h": -1.2,
      "price_change_percentage_6h": 2.3,
      "price_change_percentage_24h": 5.7,
      "price_change_percentage_48h": 8.1,
      "fee": 0.3,
      "volume_usd_7d": 35000000,
      "volume_usd_30d": 120000000,
      "liquidity_usd": 85000000,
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
      ]
    }
  ],
  "has_next_page": true,
  "next_cursor": "eyJpZCI6IjEyMzQ1In0",
  "query": {...}
}
```

**Use case:** **Pool discovery and screening** - find pools matching criteria (volume, liquidity, price momentum)

---

#### 4. Pool Details by Address ⭐ ESSENTIAL
**Purpose:** Get detailed snapshot of a specific pool  
**Endpoint:** `GET /networks/{network}/pools/{pool_address}`  

**Parameters:**
- `network` (path): e.g., `ethereum`, `arbitrum`
- `pool_address` (path): On-chain pool address (e.g., `0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b`)
- `inversed` (query, default false): Flip price ratio (token1/token0 instead of token0/token1)

**Response:** Complete pool snapshot with tokens and time-series metrics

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
  "last_price": 2340.50,
  "last_price_usd": 2340.50,
  "fee": 0.3,
  "price_time": "2026-10-28T14:30:00Z",
  "last_updated": "2026-10-28T14:30:05Z",
  
  // Time-series metrics (key for analysis)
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

**Use case:** **Pool analysis** - get complete snapshot for investment decision

---

#### 5. OHLCV Historical Data ⭐ CRITICAL FOR FORECASTING
**Purpose:** Get historical candle data (Open-High-Low-Close-Volume)  
**Endpoint:** `GET /networks/{network}/pools/{pool_address}/ohlcv`  

**Parameters:**
- `network` (path): e.g., `ethereum`, `arbitrum`
- `pool_address` (path): Pool address
- `start` (query, REQUIRED): Start time - relative (`-24h`, `-7d`) or absolute (Unix timestamp, RFC3339)
- `end` (query, optional): End time (defaults to now)
- `limit` (query, default 10, max 1000): Number of candles
- `interval` (query, default 24h): Candle interval - `1m`, `5m`, `10m`, `15m`, `30m`, `1h`, `6h`, `12h`, `24h`

**Plan Limits:**
| Plan | Intervals | History |
|------|-----------|---------|
| Keyless | 1h, 6h, 12h, 24h | Last 24 hours |
| Free key | 10m+ | Last 7 days |
| Dev | All | Last 30 days |
| Pro/Enterprise | All | Unlimited |

**Example:** Get last 50 hourly candles
```
GET /networks/ethereum/pools/0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b/ohlcv?start=-50h&interval=1h&limit=50
```

**Response:** Array of OHLCV candles (oldest first)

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

**Use case:** **Technical analysis and forecasting** - price history for indicators

---

#### 6. Technical Indicators ⭐ AUTOMATED ANALYSIS
**Purpose:** Get server-computed technical indicators (no manual calculation)  
**Endpoint:** `GET /networks/{network}/pools/{pool_address}/indicators`  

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
- **Indicator-specific:**
  - `period` (query, default 14): Window for RSI, EMA, BBands, VWAP (1-200)
  - `fast_period` (query, default 12): Fast EMA for MACD (1-200, must be < slow_period)
  - `slow_period` (query, default 26): Slow EMA for MACD (2-200)
  - `signal_period` (query, default 9): Signal line for MACD (1-200)
  - `std_dev` (query, default 2): Std dev for BBands (0 < x ≤ 10)

**Example:** Get RSI (14-period) hourly
```
GET /networks/ethereum/pools/0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b/indicators?indicator=rsi&interval=1h&limit=50
```

**Example:** Get MACD with custom periods
```
GET /networks/ethereum/pools/0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b/indicators?indicator=macd&interval=1h&period=12,26,9
```

**Response:** Indicator values (oldest first)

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

**Indicator Response Shapes:**
- **RSI:** `{ timestamp, value }` - 30 = oversold, 70 = overbought
- **EMA:** `{ timestamp, value }` - smoothed moving average
- **MACD:** `{ timestamp, macd, signal, histogram }` - trend momentum
- **BBands:** `{ timestamp, upper, middle, lower }` - volatility bands
- **VWAP:** `{ timestamp, value }` - volume-weighted average

**Use case:** **Automated technical analysis** - get RSI, MACD, Bollinger Bands without manual calculation

---

#### 7. Token Details
**Purpose:** Get token metadata and summary metrics  
**Endpoint:** `GET /networks/{network}/tokens/{token_address}`  

**Parameters:**
- `network` (path): e.g., `ethereum`, `arbitrum`
- `token_address` (path): Token contract address

**Response:** Token with summary metrics

```json
{
  "id": "0xc02aaa39b223fe8d0a0e5c4f27ead9083c756cc2",
  "name": "Wrapped Ether",
  "symbol": "WETH",
  "chain": "ethereum",
  "decimals": 18,
  "total_supply": 32000000000000000000000000,
  "description": "...",
  "website": "https://...",
  "explorer": "https://etherscan.io/token/...",
  "added_at": "2017-12-20T00:00:00Z",
  "fdv": 45000000000,
  "last_updated": "2026-10-28T14:30:05Z",
  
  "summary": {
    "price_usd": 2340.50,
    "fdv": 45000000000,
    "liquidity_usd": 85000000,
    "pools": 1250,
    
    "24h": {
      "volume": 5000000,
      "volume_usd": 11700000,
      "buy_usd": 5850000,
      "sell_usd": 5850000,
      "sells": 625,
      "buys": 625,
      "txns": 1250,
      "last_price_usd_change": 5.7
    },
    "6h": { ... },
    "1h": { ... },
    "30m": { ... },
    "15m": { ... },
    "5m": { ... }
  }
}
```

**Use case:** Token metadata, FDV, liquidity summary

---

#### 8. Batch Token Prices (Optimization)
**Purpose:** Get prices for up to 10 tokens in one request  
**Endpoint:** `GET /networks/{network}/multi/prices`  

**Parameters:**
- `network` (path): e.g., `ethereum`
- `tokens` (query, REQUIRED): Comma-separated list of addresses (max 10)

**Example:**
```
GET /networks/ethereum/multi/prices?tokens=0xc02aaa39b223fe8d0a0e5c4f27ead9083c756cc2,0xa0b86991c6218b36c1d19d4a2e9eb0ce3606eb48
```

**Response:** Array of price objects (unknown tokens omitted)

```json
[
  {
    "id": "0xc02aaa39b223fe8d0a0e5c4f27ead9083c756cc2",
    "chain": "ethereum",
    "price_usd": 2340.50,
    "last_updated": "2026-10-28T14:30:05Z"
  },
  {
    "id": "0xa0b86991c6218b36c1d19d4a2e9eb0ce3606eb48",
    "chain": "ethereum",
    "price_usd": 1.00,
    "last_updated": "2026-10-28T14:30:05Z"
  }
]
```

**Use case:** **Performance optimization** - batch price lookups for pool pairs

---

#### 9. Token Search & Filtering
**Purpose:** Search and filter tokens by criteria  
**Endpoint:** `GET /networks/{network}/tokens/search`  

**Parameters:**
- `network` (path): e.g., `ethereum`, `arbitrum`
- `limit` (query, default 10, max 100)
- `cursor` (query): Pagination cursor

**FILTERS:**
- `volume_usd_24h_min/max`, `volume_usd_7d_min/max`, `volume_usd_30d_min/max`
- `liquidity_usd_min/max`
- `txns_24h_min/max`
- `price_usd_min/max`
- `price_change_percentage_24h_min/max`
- `fdv_usd_min/max`
- `created_after/before`

**SORT:** `volume_usd_24h`, `liquidity_usd`, `txns_24h`, `price_change_percentage_24h`, `created_at`, `fdv_usd`

**Use case:** Token screening, find tokens by volume/liquidity criteria

---

#### 10. Multi-chain Pool Search
**Purpose:** Search pools across multiple chains  
**Endpoint:** `GET /pools/search`  

**Parameters:**
- `chains` (query): Comma-separated chain IDs (optional, defaults to all)
- All other filters from #3 apply

**Use case:** Cross-chain pool discovery

---

#### 11. Token-Pool Relationship
**Purpose:** Find all pools a token trades in  
**Method:** Use `/networks/{network}/pools/search?token_address={address}`  

**Parameters:**
- `network` (path)
- `token_address` (query): Token contract address

**Use case:** Discover where a token is listed, analyze pool diversity

---

#### 12. Pool Transactions (Paid Only)
**Purpose:** Get swap/add/remove transactions  
**Endpoint:** `GET /networks/{network}/pools/{pool_address}/transactions`  

**Note:** Requires Dev/Pro/Enterprise key. Supports pagination up to 100 pages.

---

### 🎯 DexPaprika API Workflow for Pool Analysis

```
1. GET /networks → List available chains
   ↓
2. GET /pools/search?chains=ethereum,arbitrum&dex_name=uniswap_v3&liquidity_usd_min=1000000&order_by=volume_usd_24h&sort=desc
   ↓ (get promising pool addresses)
3. GET /networks/{network}/pools/{pool_address} → Pool snapshot
   ↓
4. GET /networks/{network}/pools/{pool_address}/ohlcv?start=-7d&interval=1h → Historical data
   ↓
5. GET /networks/{network}/pools/{pool_address}/indicators?indicator=rsi&interval=1h → RSI
   GET .../indicators?indicator=macd&interval=1h → MACD
   GET .../indicators?indicator=bbands&interval=1h → Bollinger Bands
   ↓
6. Analyze and generate investment recommendation
```

---

## 🌊 SECONDARY SOURCE: GeckoTerminal / CoinGecko API

### Base URL
```
https://api.geckoterminal.com/api/v2
```

### Header Required
```
accept: application/json;version=20230302
```

### Rate Limit
- **~5-7 requests per minute** on free tier
- On 429: `wait(65)` then retry
- History limited to **180 days** via `before_timestamp` parameter

---

### 🔍 CORE ENDPOINTS

#### 1. Networks List
**Endpoint:** `GET /networks?page=1`  
**Response:** JSON:API format with `data[].id`, `attributes.name`

```json
{
  "data": [
    {
      "id": "eth",
      "type": "network",
      "attributes": {
        "name": "Ethereum"
      }
    },
    {
      "id": "arbitrum",
      "type": "network",
      "attributes": {
        "name": "Arbitrum One"
      }
    }
  ]
}
```

**Use case:** Get network IDs (e.g., `eth`, `arbitrum`, `base`, `bsc`, `polygon_pos`, `optimism`, `avax`, `solana`)

---

#### 2. DEXes on a Network
**Endpoint:** `GET /networks/{network}/dexes?page=1`  

**Response:** List of DEX IDs like `uniswap_v3_arbitrum`, `curve_arbitrum`

```json
{
  "data": [
    {
      "id": "uniswap_v3_arbitrum",
      "type": "dex",
      "attributes": {
        "name": "Uniswap V3"
      }
    },
    {
      "id": "curve_arbitrum",
      "type": "dex",
      "attributes": {
        "name": "Curve"
      }
    }
  ]
}
```

**Use case:** Get DEX IDs for pool queries

---

#### 3. Trending Pools (All Networks)
**Endpoint:** `GET /networks/trending_pools?page=1&duration=24h`  
**Duration options:** `5m`, `1h`, `6h`, `24h`  

**Parameters:**
- `page` (query): Page number
- `duration` (query): Time window

**Use case:** Discover hot pools by trending volume

---

#### 4. Trending Pools (One Network)
**Endpoint:** `GET /networks/{network}/trending_pools?page=1&duration=24h`  

**Use case:** Network-specific trending pools

---

#### 5. Pool Snapshot ⭐
**Endpoint:** `GET /networks/{network}/pools/{pool}?include=base_token,quote_token,dex,network&include_volume_breakdown=true&include_composition=true`  

**Response fields in `data.attributes`:**
- `name`: e.g., "USDC / WETH 0.05%"
- `pool_name`, `pool_fee_percentage` (e.g., `0.05`)
- `address`, `pool_created_at`
- `base_token_price_usd`, `quote_token_price_usd`
- `base_token_liquidity_usd`, `quote_token_liquidity_usd`
- `reserve_in_usd` (**TVL**)
- `fdv_usd`, `market_cap_usd`
- `locked_liquidity_percentage`
- `price_change_percentage.{m5,m15,m30,h1,h6,h24}`
- `volume_usd.{m5…h24}`
- `buy_volume_usd`, `sell_volume_usd`, `net_buy_volume_usd`
- `transactions.{m5…h24}.{buys,sells,buyers,sellers}`

**Use case:** Complete pool snapshot with all metrics

---

#### 6. Multiple Pools Snapshot
**Endpoint:** `GET /networks/{network}/pools/multi/{addr1,addr2,...}`  

**Use case:** Get snapshots for multiple pools in one request (optimization)

---

#### 7. Top Pools by Network
**Endpoint:** `GET /networks/{network}/pools?page=1&sort=h24_volume_usd_desc`  
**Sort options:** `h24_volume_usd_desc`, `h24_tx_count_desc`  

**Use case:** Find highest-volume pools on a chain

---

#### 8. Top Pools by DEX
**Endpoint:** `GET /networks/{network}/dexes/{dex}/pools?page=1&sort=...`  

**Use case:** Top pools within a specific DEX

---

#### 9. New Pools
**Endpoints:** 
- `GET /networks/{network}/new_pools?page=1`
- `GET /networks/new_pools?page=1`

**Use case:** Discover newly created pools (early opportunities)

---

#### 10. Search Pools
**Endpoint:** `GET /search/pools?query={pool_address|token_address|symbol}&network={id}&page=1`  

**Use case:** Find pools by address, token, or symbol

---

#### 11. OHLCV Candles ⭐
**Endpoint:** `GET /networks/{network}/pools/{pool}/ohlcv/{timeframe}?aggregate=1&limit=1000&currency=usd&token=base|quote&before_timestamp={unix}`  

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
  - Token address - custom token

**Critical Note:** If base token is a stablecoin (USDC, USDT), its price line is flat at $1.00. Use `token=quote` to chart the volatile token.

**Response:** `data.attributes.ohlcv_list` = array of `[timestamp, open, high, low, close, volume]`, **newest first**

**Pagination:** Repeat with `before_timestamp` = oldest timestamp from previous page until empty or HTTP 401. Consecutive pages overlap by one candle; drop duplicates.

**Use case:** Historical price data for technical analysis

---

#### 12. Token USD Prices (Batch)
**Endpoint:** `GET /simple/networks/{network}/token_price/{addr1,addr2,...}`  

**Parameters:**
- Up to **30 addresses** in one request
- Unknown tokens are skipped

**Use case:** Batch price lookups for multiple tokens

---

### 🎯 GeckoTerminal Workflow

```
1. GET /networks → Get network IDs (eth, arbitrum, etc.)
   ↓
2. GET /networks/{network}/dexes → Get DEX IDs (uniswap_v3_arbitrum)
   ↓
3. GET /search/pools?query={token_address}&network={id} → Find pool addresses
   ↓
4. GET /networks/{network}/pools/{pool}?include=... → Pool snapshot
   ↓
5. GET /networks/{network}/pools/{pool}/ohlcv/day?aggregate=1&limit=365 → Daily candles
   ↓
6. Analyze and forecast
```

---

## 🐋 TERTIARY SOURCE: DefiLlama API

### Base URL
```
https://api.llama.fi
```

### Key Endpoints (verified)

#### 1. Protocols TVL
**Endpoint:** `GET /protocols`  
**Response:** Array of protocol objects with TVL, change percentages

```json
[
  {
    "chain": "Ethereum",
    "name": "Uniswap V3",
    "tvl": 4500000000,
    "change_1h": 0.12,
    "change_1d": 2.34,
    "change_1w": -1.23
  }
]
```

**Use case:** Protocol-level TVL and trends (context for pool selection)

---

#### 2. Chain Statistics
**Endpoint:** `GET /chains`  
**Response:** Array of chain objects with TVL, protocols count

```json
[
  {
    "chain": "Ethereum",
    "tvl": 45000000000,
    "protocols": 850
  },
  {
    "chain": "Arbitrum",
    "tvl": 3200000000,
    "protocols": 120
  }
]
```

**Use case:** Chain-level TVL comparison, identify high-activity chains

---

#### 3. Historical Chain TVL
**Endpoint:** `GET /v2/historicalChainTvl`  
**Response:** Historical TVL data per chain

**Use case:** Track TVL trends across chains (macro context)

---

### ⚠️ DefiLlama Limitations for Pool Analysis
- **No individual pool data** - only protocol/chain level
- **Limited endpoints** compared to DexPaprika/GeckoTerminal
- **Best used for:** Macro context, TVL trends, not micro pool analysis

---

## 📋 COMPLETE API CALL CATALOG FOR POOL ANALYSIS

### Phase 1: Discovery & Screening

| Goal | Primary Source | Endpoint | Key Filters |
|------|----------------|----------|-------------|
| List all chains | DexPaprika | `/networks` | - |
| Find top DEXes | DexPaprika | `/networks/{chain}/dexes` | Sort by volume |
| Screen pools by criteria | DexPaprika | `/pools/search` | volume, liquidity, price change, chain, DEX |
| Find trending pools | GeckoTerminal | `/networks/trending_pools` | duration (5m/1h/6h/24h) |
| Find new pools | GeckoTerminal | `/networks/{chain}/new_pools` | - |
| Search by token | DexPaprika | `/networks/{chain}/pools/search?token_address={addr}` | - |

---

### Phase 2: Pool Snapshot & Metrics

| Goal | Primary Source | Endpoint | Key Fields |
|------|----------------|----------|------------|
| Get pool snapshot | DexPaprika | `/networks/{chain}/pools/{pool}` | price, liquidity, volume_24h/7d/30d, fee, tokens |
| Get pool snapshot (batch) | GeckoTerminal | `/networks/{chain}/pools/multi/{addr1,addr2,...}` | - |
| Get detailed metrics | DexPaprika | Same as above + `detailed=true` | Enriched data with intervals |

**Critical Pool Metrics:**
- **Liquidity (TVL):** `liquidity_usd` - risk buffer
- **Volume:** `volume_usd_24h`, `volume_usd_7d`, `volume_usd_30d` - activity level
- **Price momentum:** `price_change_percentage_5m/1h/6h/24h/48h` - trend direction
- **Fee tier:** `fee` (e.g., 0.05, 0.3, 1.0) - profitability potential
- **Token pair:** Token symbols and FDV - quality assessment

---

### Phase 3: Technical Analysis

| Goal | Primary Source | Endpoint | Indicator | Use Case |
|------|----------------|----------|-----------|----------|
| Get OHLCV history | DexPaprika | `/networks/{chain}/pools/{pool}/ohlcv` | RSI, MACD, BBands, VWAP | Trend identification |
| Get RSI | DexPaprika | `.../indicators?indicator=rsi&interval=1h` | 30=oversold, 70=overbought | Entry/exit signals |
| Get MACD | DexPaprika | `.../indicators?indicator=macd&interval=1h` | macd, signal, histogram | Trend momentum |
| Get Bollinger Bands | DexPaprika | `.../indicators?indicator=bbands&interval=1h` | upper, middle, lower | Volatility, breakouts |
| Get VWAP | DexPaprika | `.../indicators?indicator=vwap&interval=1h` | value | Institutional reference |
| Get EMA | DexPaprika | `.../indicators?indicator=ema&interval=1h` | value | Trend smoothing |

**Recommended Indicator Combinations:**
- **Trend + Momentum:** RSI (14) + MACD (12,26,9)
- **Volatility + Entry:** BBands (std_dev=2) + RSI
- **Volume Context:** VWAP + Volume analysis

---

### Phase 4: Forecasting & Decision

| Goal | Data Source | Analysis Method |
|------|-------------|-----------------|
| Price trend | OHLCV candles | Moving averages, trend lines |
| Volatility | BBands width, high-low ranges | Risk assessment |
| Momentum | RSI, MACD histogram | Buy/sell signals |
| Volume confirmation | Volume vs MA volume | Signal strength |
| Support/Resistance | BBands levels, prior highs/lows | Entry/exit zones |

---

## 🎯 RECOMMENDED WORKFLOW FOR INVESTMENT ANALYSIS

### Step 1: Chain Selection
```bash
GET /networks
# Filter by: volume_usd_24h (top chains: ethereum, arbitrum, solana, base)
```

### Step 2: DEX Selection
```bash
GET /networks/{chain}/dexes?sort=volume_usd_24h&order_by=desc
# Focus on: uniswap_v3 (primary), curve (secondary for stablecoins)
```

### Step 3: Pool Screening
```bash
GET /pools/search?chains=ethereum,arbitrum,base&dex_name=uniswap_v3&liquidity_usd_min=1000000&volume_usd_24h_min=500000&order_by=volume_usd_24h&sort=desc&limit=50
```

**Screening criteria for quality pools:**
- **Liquidity:** $1M+ (reduces slippage risk)
- **Volume:** $500K+ 24h (sufficient activity)
- **Price change:** -10% to +50% 24h (avoid dead or parabolic pools)
- **Fee tier:** 0.05% (blue-chip), 0.3% (mid-cap), 1.0% (volatile pairs)

### Step 4: Pool Deep Dive
```bash
# For each promising pool address:
GET /networks/{chain}/pools/{pool_address}
GET /networks/{chain}/pools/{pool_address}/ohlcv?start=-7d&interval=1h&limit=168
GET /networks/{chain}/pools/{pool_address}/indicators?indicator=rsi&interval=1h
GET /networks/{chain}/pools/{pool_address}/indicators?indicator=macd&interval=1h
GET /networks/{chain}/pools/{pool_address}/indicators?indicator=bbands&interval=1h
```

### Step 5: Analysis & Scoring

**Pool Quality Score (0-100):**
| Metric | Weight | Good Range |
|--------|--------|------------|
| Liquidity ($M) | 25% | >$5M = 100, $1-5M = 75, <$1M = 50 |
| Volume/TVL ratio | 20% | 5-20% = 100, 1-5% = 75, <1% = 50 |
| Price momentum (24h) | 15% | +5 to +30% = 100, -10 to +5% = 75 |
| RSI (14) | 20% | 40-60 = 100, <40 or >60 = 75 |
| MACD signal | 10% | Bullish crossover = 100, bearish = 50 |
| BBands position | 10% | Near middle = 100, near upper/lower = 50 |

### Step 6: Investment Recommendation

**Buy Signal (Score > 70):**
- RSI 40-60 (neutral zone)
- MACD bullish or histogram turning positive
- Price above VWAP and middle BBands
- Volume increasing

**Hold Signal (Score 50-70):**
- Mixed indicators
- Wait for clearer signals

**Sell/Avoid Signal (Score < 50):**
- RSI > 70 (overbought) or < 30 (oversold but weak)
- MACD bearish with negative histogram
- Price below VWAP and lower BBands
- Volume declining

---

## 📊 DATA MODEL FOR POOL ANALYSIS

```json
{
  "pool": {
    "address": "0xc7bbec68d12a0d1830360f8ec58fa599ba1b0e9b",
    "name": "WETH / USDC 0.3%",
    "chain": "ethereum",
    "dex": "uniswap_v3",
    "fee_tier": 0.3,
    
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
    
    "tokens": [
      {
        "symbol": "WETH",
        "name": "Wrapped Ether",
        "fdv_usd": 45000000000,
        "decimals": 18
      },
      {
        "symbol": "USDC",
        "name": "USD Coin",
        "fdv_usd": 75000000000,
        "decimals": 6
      }
    ],
    
    "indicators": {
      "rsi_14": {
        "current": 58.21,
        "trend": "neutral"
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
        "width_pct": 9.4
      },
      "vwap_24h": {
        "value": 2325.00,
        "price_vs_vwap_pct": 0.67
      }
    },
    
    "ohlcv_summary": {
      "trend": "uptrend",
      "volatility_14d": 12.5,
      "support_levels": [2230, 2180, 2100],
      "resistance_levels": [2450, 2500, 2600]
    },
    
    "recommendation": {
      "score": 78,
      "action": "BUY",
      "entry_zone_usd": [2230, 2300],
      "stop_loss_usd": 2180,
      "take_profit_1_usd": 2450,
      "take_profit_2_usd": 2600,
      "risk_level": "medium",
      "rationale": [
        "RSI neutral (58) - room to grow",
        "MACD bullish crossover",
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

### DexPaprika
- **Keyless:** Limited rate, use for discovery and spot checks
- **Free key:** Register at `console.dexpaprika.com` - recommended for production
- **Batch requests:** Use `/multi/prices` for up to 10 tokens
- **Pagination:** Respect `has_next_page` and `next_cursor`

### GeckoTerminal
- **~5-7 requests/minute** on free tier
- On 429: `wait(65)` then retry same call
- OHLCV limited to 180 days via `before_timestamp`
- Use `/pools/multi` for batch pool snapshots

### General
```python
# Rate limiter example (Python)
import time
import requests

class DexPaprikaRateLimiter:
    def __init__(self):
        self.last_request_time = 0
    
    def request(self, url, **kwargs):
        now = time.time()
        if now - self.last_request_time < 1.0:  # 1 second between requests
            time.sleep(1.0)
        self.last_request_time = now
        
        response = requests.get(url, **kwargs)
        
        if response.status_code == 429:
            retry_after = int(response.headers.get('Retry-After', 65))
            time.sleep(retry_after)
            return self.request(url, **kwargs)
        
        return response

# For GeckoTerminal
class GeckoTerminalRateLimiter:
    def __init__(self):
        self.last_request_time = 0
    
    def request(self, url, **kwargs):
        now = time.time()
        if now - self.last_request_time < 65.0:  # 65 seconds between requests
            time.sleep(65.0)
        self.last_request_time = now
        
        response = requests.get(url, **kwargs)
        
        if response.status_code == 429:
            retry_after = int(response.headers.get('Retry-After', 65))
            time.sleep(retry_after)
            return self.request(url, **kwargs)
        
        return response
```

---

## 📈 SUMMARY: API SOURCE COMPARISON

| Feature | DexPaprika | GeckoTerminal | DefiLlama |
|---------|------------|---------------|-----------|
| **Pool snapshots** | ✅ Full details | ✅ Full details | ❌ No |
| **OHLCV candles** | ✅ 1m-24h, up to 30d | ✅ 1m-15m, 180d limit | ❌ No |
| **Technical indicators** | ✅ RSI/EMA/MACD/BBands/VWAP (server-computed) | ❌ Raw data only | ❌ No |
| **Pool filtering** | ✅ Advanced (volume, liquidity, price, chain, DEX) | ✅ Basic (trending, new, top) | ❌ No |
| **Token search** | ✅ By name/symbol/address | ✅ Basic | ❌ Limited |
| **Batch prices** | ✅ Up to 10 tokens | ✅ Up to 30 tokens | ❌ No |
| **Transaction history** | ✅ (paid plans) | ❌ No | ❌ No |
| **Chain coverage** | 36 chains | 20+ chains | 30+ chains |
| **Best for** | **Pool analysis & indicators** | OHLCV + pool data | Macro TVL context |

---

## 🎯 FINAL RECOMMENDATION

### Primary Source: DexPaprika API
- **Why:** Server-computed technical indicators (RSI, MACD, BBands, VWAP) save calculation time and ensure consistency
- **Use for:** Pool discovery, screening, snapshots, OHLCV, indicators, token analysis
- **Cost:** Free key recommended (`console.dexpaprika.com`)

### Secondary Source: GeckoTerminal / CoinGecko
- **Why:** Deep Uniswap v3/v4 coverage, alternative OHLCV source
- **Use for:** Cross-validation of price data, additional historical depth
- **Cost:** Free (5-7 req/min)

### Tertiary Source: DefiLlama
- **Why:** Protocol/chain TVL context
- **Use for:** Macro analysis, chain selection, protocol trends
- **Cost:** Limited free endpoints

---

## 🚀 NEXT STEPS FOR SKILL DEVELOPMENT

1. **Implement DexPaprika client** with rate limiting and caching
2. **Build pool screener** using `/pools/search` with customizable filters
3. **Create indicator calculator** (or use DexPaprika's server-computed indicators)
4. **Develop forecasting model** based on OHLCV + indicators
5. **Generate investment recommendations** with scoring system
6. **Add DefiLlama TVL context** for chain-level analysis

---

*This reference consolidates verified APIs from multiple sources for comprehensive DeFi pool analysis.*
