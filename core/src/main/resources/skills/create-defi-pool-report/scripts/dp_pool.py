#!/usr/bin/env python3
"""Helper for the Arcana skill create-defi-pool-report, version 2: from a TOKEN PAIR to a group report (standard library only, Python 3.9+).

All HTTP and all math live here; the model only calls the commands and copies the text they print.

  compare  --query "eth/usd" [--horizon 7d] [--chains ethereum,arbitrum,base,optimism,polygon,bsc,avalanche] [--top 5] [--min-liquidity 500000]
           finds every pool of the pair on those chains (DexPaprika), ranks them, analyses the market for the pair (GeckoTerminal candles),
           and saves everything for the report. Takes up to a few minutes: run it with timeout_seconds 600.
  part     --n 1|2|3|4 --query "eth/usd" [--note NOTE]       the text of one report part (copy it exactly); part 4 ends with Sources and Method and gaps
  verify   --query "eth/usd" --note NOTE                     checks that the saved note carries the script's numbers (DATA_MATCH=yes / no);
                                                             the report's structure, status and index belong to the report kit (rpt.py check / index)

The pair may be written any way: ETH/USD, eth-usdc, USDT BTC, WBTC:WETH, ETHUSDT, or two token addresses. ETH means WETH, BTC means WBTC/cbBTC/BTCB,
USD means USDC/USDT/DAI. Pools are compared by fee yield, depth, volume consistency, age and venue; the pair's price gives the forecast and the ranges.
"""
import argparse
import datetime
import json
import math
import os
import re
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

DP = "https://api.dexpaprika.com"
GT = "https://api.geckoterminal.com/api/v2"
GT_NET = {"ethereum": "eth", "polygon": "polygon_pos", "avalanche": "avax", "bsc": "bsc", "arbitrum": "arbitrum",
          "base": "base", "optimism": "optimism", "solana": "solana"}
DEFAULT_CHAINS = "ethereum,arbitrum,base,optimism,polygon,bsc,avalanche"
CACHE = os.path.join(tempfile.gettempdir(), "arcana-defi-pool")
STABLE = {"USDC", "USDT", "DAI", "FRAX", "USDE", "LUSD", "GUSD", "TUSD", "USDS", "PYUSD", "FDUSD", "CRVUSD", "USDC.E", "USD"}
HEADINGS = ["## TL;DR", "## Pools compared", "## Market and forecast", "## Liquidity ranges"]
DISCLAIMER = "Screening aid, not financial advice."
BLUE_DEX = ("uniswap", "pancake", "sushi", "curve", "aerodrome", "velodrome", "camelot", "balancer", "trader joe", "maverick")
TOP_CHAINS = {"ethereum", "arbitrum", "base", "optimism"}
SEPARATORS = r"[\s/\\\-_:,;|+]+|\bvs\.?\b|\band\b"

# well-known tokens per chain (checked against DexPaprika); anything else is looked up by symbol
ALIAS = {"ETH": ["WETH"], "WETH": ["WETH"], "BTC": ["WBTC", "CBBTC", "BTCB"], "WBTC": ["WBTC"], "CBBTC": ["CBBTC"], "USD": ["USDC", "USDT", "DAI"],
         "BNB": ["WBNB"], "MATIC": ["WPOL"], "POL": ["WPOL"], "AVAX": ["WAVAX"]}
TOKENS = {
    "ethereum": {"WETH": "0xc02aaa39b223fe8d0a0e5c4f27ead9083c756cc2", "USDC": "0xa0b86991c6218b36c1d19d4a2e9eb0ce3606eb48", "USDT": "0xdac17f958d2ee523a2206206994597c13d831ec7",
                 "DAI": "0x6b175474e89094c727e92ac9a1e01e4c4be5dc2f", "WBTC": "0x2260fac5e5542a773aa44fbcfedf7c193bc2c599", "CBBTC": "0xcbb7c0000ab88b473b1f5afd9ef808440eed33bf"},
    "arbitrum": {"WETH": "0x82af49447d8a07e3bd95bd0d56f35241523fbab1", "USDC": "0xaf88d065e77c8cc2239327c5edb3a432268e5831", "USDT": "0xfd086bc7cd5c481dcc9c85ebe478a1c0b69fcbb9",
                 "DAI": "0xda10009cbd5d07dd0cecc66161fc93d7c9000da1", "WBTC": "0x2f2a2543b76a4166549f7aab2e75bef0aefc5b0f"},
    "base": {"WETH": "0x4200000000000000000000000000000000000006", "USDC": "0x833589fcd6edb6e08f4c7c32d4f71b54bda02913", "CBBTC": "0xcbb7c0000ab88b473b1f5afd9ef808440eed33bf",
             "DAI": "0x50c5725949a6f0c72e6c4a641f24049a917db0cb"},
    "optimism": {"WETH": "0x4200000000000000000000000000000000000006", "USDC": "0x0b2c639c533813f4aa9d7837caf62653d097ff85", "USDT": "0x94b008aa00579c1307b0ef2c499ad98a8ce58e58",
                 "DAI": "0xda10009cbd5d07dd0cecc66161fc93d7c9000da1", "WBTC": "0x68f180fcce6836688e9084f035309e29bf0a2095"},
    "polygon": {"WETH": "0x7ceb23fd6bc0add59e62ac25578270cff1b9f619", "USDC": "0x3c499c542cef5e3811e1192ce70d8cc03d5c3359", "USDT": "0xc2132d05d31c914a87c6611c10748aeb04b58e8f",
                "DAI": "0x8f3cf7ad23cd3cadbd9735aff958023239c6a063", "WBTC": "0x1bfd67037b42cf73acf2047067bd4f2c47d9bfd6", "WPOL": "0x0d500b1d8e8ef31e21c99d1db9a6444d3adf1270"},
    "bsc": {"WBNB": "0xbb4cdb9cbd36b01bd1cbaebf2de08d9173bc095c", "USDT": "0x55d398326f99059ff775485246999027b3197955", "USDC": "0x8ac76a51cc950d9822d68b83fe1ad97b32cd580d",
            "WETH": "0x2170ed0880ac9a755fd29b2688956bd959f933f8", "BTCB": "0x7130d2a12b9bcbfae4f2634d864a1ee1ce3ead9c", "DAI": "0x1af3f329e8be154074d8769d1ffa4ee058b1dbc3"},
    "avalanche": {"WAVAX": "0xb31f66aa3c1e785363f0875a1b74e27b85fd66c7", "USDC": "0xb97ef9ef8734c71904d8002f8b6bc66dd9c48a6e", "USDT": "0x9702230a8ea53601f5cd2dc00fdbc13d4df4a8c7",
                  "WETH": "0x49d5c2bdffac6ce2bfdb6640f4f80f226bc10bab", "WBTC": "0x50b7545627a5162f82a992c33b87adc75187b218"},
}


def die(text, code=1):
    print(text)
    sys.exit(code)


_last_gt = [0.0]


def http(url, headers=None, gt=False):
    """GET json. GeckoTerminal calls are spaced out and a 429 is waited out here (up to 3 times), so one command survives the free tier."""
    for attempt in range(4):
        if gt:
            wait = 3.0 - (time.time() - _last_gt[0])
            if wait > 0:
                time.sleep(wait)
            _last_gt[0] = time.time()
        req = urllib.request.Request(url, headers=dict({"User-Agent": "arcana-defi-pool/2", "accept": "application/json"}, **(headers or {})))
        try:
            with urllib.request.urlopen(req, timeout=25) as r:
                return json.loads(r.read().decode())
        except urllib.error.HTTPError as e:
            body = e.read().decode(errors="replace")[:300]
            if e.code == 429 and attempt < 3:
                print("  (rate limit from %s, waiting 25 s)" % url.split("/")[2], flush=True)
                time.sleep(25)
                continue
            if e.code == 429:
                die("RATE_LIMIT: HTTP 429 from %s again. Use the wait tool for 65 seconds, then run the SAME command again." % url.split("/")[2])
            if e.code in (402, 410) or "plan_required" in body:
                die("PLAN_LIMIT: %s refused this request (%s). Do not retry it." % (url.split("/")[2], body))
            if e.code == 404:
                return None
            die("HTTP_ERROR: %s %s: %s" % (e.code, url, body))
        except Exception as e:  # noqa: BLE001
            if attempt < 3:
                time.sleep(4)
                continue
            die("NETWORK_ERROR: %s: %s. Wait 10 seconds with the wait tool and run the same command once more." % (url, e))


def money(x):
    if x is None:
        return "n/a"
    x = float(x)
    for limit, suffix in ((1e9, "B"), (1e6, "M"), (1e3, "K")):
        if abs(x) >= limit:
            return "$%.2f%s" % (x / limit, suffix)
    return "$%.2f" % x


def price(x):
    x = float(x)
    return "%.2f" % x if x >= 1 else "%.6g" % x


def pct(x, digits=2):
    return "n/a" if x is None else ("%+." + str(digits) + "f%%") % x


def slug(query):
    return re.sub(r"[^a-z0-9]+", "-", query.lower()).strip("-") or "pair"


def cache_path(query):
    os.makedirs(CACHE, exist_ok=True)
    return os.path.join(CACHE, "pair-%s.json" % slug(query))


def load(query):
    p = cache_path(query)
    return json.load(open(p)) if os.path.exists(p) else {}


def save(query, data):
    json.dump(data, open(cache_path(query), "w"))


def norm_cdf(z):
    return 0.5 * (1 + math.erf(z / math.sqrt(2)))


# ---------------------------------------------------------------- the pair

def parse_pair(query):
    parts = [p for p in re.split(SEPARATORS, query.strip(), flags=re.I) if p]
    if len(parts) == 1 and not parts[0].lower().startswith("0x"):
        word = parts[0].upper()
        known = sorted(set(list(ALIAS) + ["USDT", "USDC", "USD", "DAI", "WETH", "WBTC", "ETH", "BTC", "BNB", "SOL", "ARB", "OP"]), key=len, reverse=True)
        for suffix in known:
            if word.endswith(suffix) and len(word) > len(suffix):
                parts = [word[:-len(suffix)], suffix]
                break
    if len(parts) != 2:
        die("BAD_PAIR: I need two tokens, for example ETH/USD or USDT-BTC (got: %s). Ask the user with ask_user." % query)
    return parts[0].upper() if not parts[0].lower().startswith("0x") else parts[0].lower(), parts[1].upper() if not parts[1].lower().startswith("0x") else parts[1].lower()


def token_ids(term, chain):
    """The token addresses on [chain] that [term] means: a given address, the well-known ones, else the best token of that symbol found by search."""
    if term.startswith("0x"):
        return [term]
    out = []
    for sym in ALIAS.get(term, [term]):
        addr = TOKENS.get(chain, {}).get(sym)
        if addr:
            out.append(addr)
    if out or term in ALIAS:
        return out
    cache = token_ids.__dict__.setdefault("cache", {})
    if term not in cache:
        found = http("%s/search?query=%s" % (DP, urllib.parse.quote(term))) or {}
        cache[term] = found.get("tokens", [])
    best = [t for t in cache[term] if t.get("chain") == chain and (t.get("symbol") or "").upper() == term and t.get("status", "visible") == "visible"]
    best.sort(key=lambda t: -(t.get("liquidity_usd") or 0))
    return [t["id"].lower() for t in best[:1]]


def find_pools(chains, a, b, min_liq):
    pools = {}
    for chain in chains:
        ids_a, ids_b = token_ids(a, chain), token_ids(b, chain)
        if not ids_a or not ids_b:
            continue
        wanted = set(x.lower() for x in ids_b)
        for ida in ids_a[:2]:
            q = urllib.parse.urlencode({"token_address": ida, "limit": 100, "order_by": "volume_usd_24h", "sort": "desc", "liquidity_usd_min": int(min_liq)})
            data = http("%s/networks/%s/pools/search?%s" % (DP, chain, q)) or {}
            for p in data.get("results", []):
                toks = [t["id"].lower() for t in p.get("tokens", [])]
                if len(toks) == 2 and ida.lower() in toks and any(t in wanted for t in toks) and toks[0] != toks[1]:
                    p["chain"] = chain
                    pools[(chain, p["id"].lower())] = p
    return list(pools.values())


# ---------------------------------------------------------------- maths

def stdev(v):
    if len(v) < 2:
        return 0.0
    m = sum(v) / len(v)
    return math.sqrt(sum((x - m) ** 2 for x in v) / (len(v) - 1))


def quantile(v, q):
    s = sorted(v)
    i = (len(s) - 1) * q
    lo, hi = int(math.floor(i)), int(math.ceil(i))
    return s[lo] + (s[hi] - s[lo]) * (i - lo)


def sma(v, n):
    return sum(v[-n:]) / min(n, len(v))


def ema_series(v, n):
    k = 2.0 / (n + 1)
    out = [v[0]]
    for x in v[1:]:
        out.append(x * k + out[-1] * (1 - k))
    return out


def rsi(closes, n=14):
    if len(closes) <= n:
        return None
    gains = losses = 0.0
    for i in range(1, n + 1):
        d = closes[i] - closes[i - 1]
        gains += max(d, 0)
        losses += max(-d, 0)
    gains, losses = gains / n, losses / n
    for i in range(n + 1, len(closes)):
        d = closes[i] - closes[i - 1]
        gains = (gains * (n - 1) + max(d, 0)) / n
        losses = (losses * (n - 1) + max(-d, 0)) / n
    return 100.0 if losses == 0 else 100 - 100 / (1 + gains / losses)


def macd(closes):
    if len(closes) < 35:
        return None
    line = [a - b for a, b in zip(ema_series(closes, 12), ema_series(closes, 26))]
    sig = ema_series(line, 9)
    return [line[-1], sig[-1], line[-1] - sig[-1], line[-2] - sig[-2]]


def parse_horizon(h):
    m = re.fullmatch(r"(\d+)d", h.strip().lower())
    if not m or int(m.group(1)) not in (1, 7, 30, 90):
        die("BAD_HORIZON: use 1d, 7d, 30d or 90d.")
    return int(m.group(1))


def market(closes, H):
    rets = [math.log(closes[i] / closes[i - 1]) for i in range(1, len(closes)) if closes[i - 1] > 0 and closes[i] > 0]
    last = closes[-1]
    vol_d = stdev(rets[-30:])
    sigma_h = vol_d * math.sqrt(H)
    peak, mdd = closes[0], 0.0
    for c in closes:
        peak = max(peak, c)
        mdd = min(mdd, c / peak - 1)
    n = min(30, len(closes))
    ys = [math.log(c) for c in closes[-n:]]
    xs = list(range(n))
    mx, my = sum(xs) / n, sum(ys) / n
    slope = sum((x - mx) * (y - my) for x, y in zip(xs, ys)) / sum((x - mx) ** 2 for x in xs)
    r2 = 1 - sum((y - (my + slope * (x - mx))) ** 2 for x, y in zip(xs, ys)) / max(sum((y - my) ** 2 for y in ys), 1e-12)
    trend = "uptrend" if slope * 100 > 0.3 and r2 > 0.3 else "downtrend" if slope * 100 < -0.3 and r2 > 0.3 else "sideways"
    mid, sd = sma(closes, 20), stdev(closes[-20:])
    z = {"p10": -1.2816, "p25": -0.6745, "p50": 0.0, "p75": 0.6745, "p90": 1.2816}
    hits = total = 0
    for t in range(30, len(closes) - H):
        sg = stdev([math.log(closes[i] / closes[i - 1]) for i in range(t - 29, t + 1)]) * math.sqrt(H)
        ratio = closes[t + H] / closes[t]
        total += 1
        hits += 1 if math.exp(-1.2816 * sg) <= ratio <= math.exp(1.2816 * sg) else 0
    ranges = []
    for k in (1.0, 2.0):
        lo_r, hi_r = math.exp(-k * sigma_h), math.exp(k * sigma_h)
        inside = sum(1 for t in range(0, len(closes) - H) if all(lo_r <= closes[j] / closes[t] <= hi_r for j in range(t, t + H + 1)))
        ranges.append({"k": k, "low": last * lo_r, "high": last * hi_r, "width_pct": (hi_r / lo_r - 1) * 100, "p_end_inside": (norm_cdf(k) - norm_cdf(-k)) * 100,
                       "p_stay_inside_hist": inside / max(len(closes) - H, 1) * 100, "capital_eff": 1 / (1 - (lo_r / hi_r) ** 0.25)})
    fc = {k: last * math.exp(zz * sigma_h) for k, zz in z.items()}
    il = lambda r: (2 * math.sqrt(r) / (1 + r) - 1) * 100  # noqa: E731
    return {
        "days": len(closes), "last": last, "vol_daily": vol_d, "vol_annual": vol_d * math.sqrt(365), "sigma_h": sigma_h, "horizon": H,
        "change_1d": (last / closes[-2] - 1) * 100, "change_7d": (last / closes[-8] - 1) * 100 if len(closes) > 8 else None,
        "change_30d": (last / closes[-31] - 1) * 100 if len(closes) > 31 else None, "max_drawdown_pct": mdd * 100, "trend": trend,
        "slope_pct_day": slope * 100, "r2": r2, "rsi14": rsi(closes), "macd": macd(closes), "bb": [mid - 2 * sd, mid, mid + 2 * sd],
        "bb_pos": (closes[-1] - (mid - 2 * sd)) / (4 * sd) * 100 if sd > 0 else 50.0, "ema20": ema_series(closes, 20)[-1],
        "support": quantile([c for c in closes[-30:]], 0.10), "resistance": quantile([c for c in closes[-30:]], 0.90), "forecast": fc,
        "coverage": hits / total * 100 if total else None, "windows": total, "ranges": ranges, "il_p10": il(fc["p10"] / last), "il_p90": il(fc["p90"] / last),
        "spark": closes[-30:],
    }


# ---------------------------------------------------------------- scoring pools

def lerp(x, points):
    """Piecewise linear: points = [(x0, y0), (x1, y1), ...] sorted by x."""
    if x <= points[0][0]:
        return points[0][1]
    for (x0, y0), (x1, y1) in zip(points, points[1:]):
        if x <= x1:
            return y0 + (y1 - y0) * (x - x0) / (x1 - x0)
    return points[-1][1]


def age_days(created):
    try:
        import datetime
        t = datetime.datetime.strptime(created[:19], "%Y-%m-%dT%H:%M:%S")
        return max((datetime.datetime.utcnow() - t).days, 0)
    except Exception:  # noqa: BLE001
        return None


def score_pool(p, fee):
    tvl, v24 = float(p.get("liquidity_usd") or 0), float(p.get("volume_usd_24h") or 0)
    v7, v30 = p.get("volume_usd_7d"), p.get("volume_usd_30d")
    apr = (v24 * fee / 100 * 365 / tvl * 100) if fee is not None and tvl else None
    cons_ratio = ((v7 / 7) / (v30 / 30)) if v7 and v30 else None
    age = age_days(p.get("created_at") or "")
    dex = (p.get("dex_name") or "").lower()
    parts = {
        "yield": 50 if apr is None else lerp(apr, [(0, 0), (5, 40), (15, 70), (30, 90), (50, 100)]),
        "depth": lerp(tvl, [(0, 10), (5e5, 40), (2e6, 65), (1e7, 85), (5e7, 100)]),
        "consistency": 50 if cons_ratio is None else 100 if 0.7 <= cons_ratio <= 1.5 else 70 if 0.4 <= cons_ratio < 0.7 or 1.5 < cons_ratio <= 2.5 else 40,
        "age": 40 if age is None else lerp(age, [(0, 20), (30, 50), (90, 75), (365, 100)]),
        "venue": (100 if any(b in dex for b in BLUE_DEX) else 60) * 0.7 + (100 if p["chain"] in TOP_CHAINS else 80) * 0.3,
    }
    score = round(0.30 * parts["yield"] + 0.25 * parts["depth"] + 0.20 * parts["consistency"] + 0.10 * parts["age"] + 0.15 * parts["venue"])
    return {"score": score, "parts": parts, "apr": apr, "cons_ratio": cons_ratio, "age": age}


# ---------------------------------------------------------------- yield, impermanent loss, confidence

def mean(v):
    return sum(v) / len(v) if v else 0.0


def il_pct(r):
    """Impermanent loss of a full-range position when the price ratio moves by r (a positive number: the loss)."""
    return (1 - 2 * math.sqrt(r) / (1 + r)) * 100


def expected_il(sigma_h, clip=None):
    """The average impermanent loss (percent) over a lognormal price move with horizon volatility sigma_h; moves beyond +/-clip sigmas count as clip (a position that left its range stops losing)."""
    from statistics import NormalDist
    nd = NormalDist()
    grid = [nd.inv_cdf((i + 0.5) / 60) for i in range(60)]
    if clip is not None:
        grid = [max(-clip, min(clip, z)) for z in grid]
    return mean([il_pct(math.exp(sigma_h * z)) for z in grid])


def yield_model(vols, fee, tvl, H):
    """What the pool paid per day, from its daily volume (fee yield on TVL, TVL taken as constant), and a calibrated band for the next H days.

    The band is built from the last 30 days; it is widened by k until it held about 80% of the time in the past, so the width itself tells how erratic the volume is.
    """
    if fee is None or not tvl or len(vols) < 40:
        return None
    dy = [max(v, 0.0) * fee / 100 / tvl for v in vols]
    lg = lambda xs: stdev([math.log(max(x, 1e-12)) for x in xs])  # noqa: E731

    def coverage(k):
        hit = n = 0
        for t in range(30, len(dy) - H + 1):
            window = dy[t - 30:t]
            sl = lg(window) / math.sqrt(H)
            mid = mean(window) * H
            lo, hi = mid * math.exp(-1.2816 * k * sl), mid * math.exp(1.2816 * k * sl)
            n += 1
            hit += 1 if lo <= sum(dy[t:t + H]) <= hi else 0
        return (hit / n * 100) if n else None, n

    best_k, best_cov, windows = 1.0, None, 0
    for step in range(2, 25):
        k = step * 0.25
        c, n = coverage(k)
        if c is None:
            break
        windows = n
        if best_cov is None or abs(c - 80) < abs(best_cov - 80) - 1e-9:
            best_k, best_cov = k, c
    last = dy[-30:]
    sl = lg(last) / math.sqrt(H)
    mid = mean(last) * H
    band = {"lo": mid * math.exp(-1.2816 * best_k * sl), "mid": mid, "hi": mid * math.exp(1.2816 * best_k * sl)}
    q = lambda xs, f: quantile(xs, f) * 365 * 100  # noqa: E731
    weekly = [mean(dy[i:i + 7]) * 365 * 100 for i in range(max(len(dy) - 84, 0), len(dy) - 6, 7)]
    cv = stdev(vols[-30:]) / mean(vols[-30:]) if mean(vols[-30:]) > 0 else 9.0
    return {"apr_median_90d": q(dy[-90:], 0.5), "apr_p10_90d": q(dy[-90:], 0.1), "apr_p90_90d": q(dy[-90:], 0.9), "apr_mean_30d": mean(last) * 365 * 100,
            "fee_ret_pct": {k: v * 100 for k, v in band.items()}, "k": best_k, "coverage": best_cov, "windows": windows, "weekly_apr": weekly, "volume_cv": cv, "days": len(dy)}


def confidence(row, mk, ym):
    """A 0-100 score for how far the numbers can be trusted, with the reason behind each part."""
    parts, notes = {}, []
    days = ym["days"] if ym else 0
    parts["history"] = 100 if days >= 100 else 80 if days >= 60 else 55 if days >= 30 else 30
    cov = mk["coverage"]
    parts["price band held"] = 50 if cov is None else 100 if 70 <= cov <= 90 else 70 if 60 <= cov < 70 or 90 < cov <= 95 else 40
    if ym is None:
        parts["fee band stable"], parts["volume steady"] = 30, 30
        notes.append("no fee yield forecast (fee or volume history missing)")
    else:
        parts["fee band stable"] = 100 if ym["k"] <= 1.5 else 70 if ym["k"] <= 2.5 else 40
        parts["volume steady"] = 100 if ym["volume_cv"] < 0.4 else 70 if ym["volume_cv"] < 0.8 else 40
    age = row.get("age")
    parts["pool age"] = 40 if age is None else 100 if age >= 180 else 70 if age >= 60 else 40
    parts["fee known"] = 100 if row.get("fee") is not None else 30
    parts["TVL assumed constant"] = 70
    weights = {"history": 20, "price band held": 20, "fee band stable": 20, "volume steady": 15, "pool age": 10, "fee known": 10, "TVL assumed constant": 5}
    score = round(sum(parts[k] * w for k, w in weights.items()) / 100)
    rating = "High" if score >= 75 else "Medium" if score >= 55 else "Low"
    weak = [k for k, v in sorted(parts.items(), key=lambda kv: kv[1]) if v < 70][:3]
    return {"score": score, "rating": rating, "parts": parts, "weights": weights, "weak": weak, "notes": notes}


def scenarios(row, mk, ym, H):
    """Net result of a full-range position over the horizon: fees minus impermanent loss in a bad, a typical and a good case (percent of the money in)."""
    if ym is None:
        return None
    f = ym["fee_ret_pct"]
    e_il = expected_il(mk["sigma_h"])
    bad_il = il_pct(math.exp(1.2816 * mk["sigma_h"]))
    return {"fees": f, "expected_il": e_il, "bad_il": bad_il, "bad": f["lo"] - bad_il, "typical": f["mid"] - e_il, "good": f["hi"],
            "typical_annual": (f["mid"] - e_il) * 365 / H}


# ---------------------------------------------------------------- ASCII art

def bar(value, top, width=24):
    n = 0 if top <= 0 else int(round(value / top * width))
    return "█" * n + "░" * (width - n)


def fan_chart(closes, mk, rows=12):
    """Thirty days of price (*) then the forecast band (░ between P10 and P90, - the median), one text picture."""
    past = closes[-30:]
    H = mk["horizon"]
    fut = max(8, min(H, 30))
    sd = mk["vol_daily"]
    last = past[-1]
    bands = []
    for j in range(1, fut + 1):
        f = max(H * j / fut, 0.2)
        bands.append((last * math.exp(-1.2816 * sd * math.sqrt(f)), last * math.exp(1.2816 * sd * math.sqrt(f))))
    lo = min(min(past), min(b[0] for b in bands))
    hi = max(max(past), max(b[1] for b in bands))
    if hi <= lo:
        hi = lo * 1.01
    row = lambda v: int(round((hi - v) / (hi - lo) * (rows - 1)))  # noqa: E731
    grid = [[" "] * (len(past) + 1 + fut) for _ in range(rows)]
    for i, c in enumerate(past):
        grid[row(c)][i] = "*"
    for r in range(rows):
        grid[r][len(past)] = "│"
    for j, (b_lo, b_hi) in enumerate(bands):
        for r in range(row(b_hi), row(b_lo) + 1):
            grid[r][len(past) + 1 + j] = "░"
        grid[row(last)][len(past) + 1 + j] = "-"
    lines = []
    for r in range(rows):
        label = price(hi - (hi - lo) * r / (rows - 1)) if r in (0, rows // 2, rows - 1) else ""
        lines.append("%10s ┤%s" % (label, "".join(grid[r])))
    lines.append(" " * 11 + "└" + "─" * len(past) + "┴" + "─" * fut)
    lines.append(" " * 12 + "30 days of price" + " " * max(len(past) - 16, 1) + "now  next %d day%s (░ = P10 to P90)" % (H, "" if H == 1 else "s"))
    return "\n".join(lines)


def range_ladder(mk, width=52):
    lo = min(r["low"] for r in mk["ranges"])
    hi = max(r["high"] for r in mk["ranges"])
    span = hi - lo
    pos = lambda v: int(round((v - lo) / span * (width - 1)))  # noqa: E731
    out = []
    for r in sorted(mk["ranges"], key=lambda r: -r["k"]):
        a, b = pos(r["low"]), pos(r["high"])
        out.append(" " * a + "├" + "─" * max(b - a - 1, 0) + "┤" + "  +/-%.0f sigma: $%s to $%s, stayed inside %.0f%%" % (r["k"], price(r["low"]), price(r["high"]), r["p_stay_inside_hist"]))
    out.append(" " * pos(mk["last"]) + "▲ now $%s" % price(mk["last"]))
    return "\n".join(out)


# ---------------------------------------------------------------- compare

def cmd_compare(a):
    H = parse_horizon(a.horizon)
    ta, tb = parse_pair(a.query)
    chains = [c.strip().lower() for c in a.chains.split(",") if c.strip()]
    bad = [c for c in chains if c not in GT_NET]
    if bad:
        die("NETWORK_UNSUPPORTED: %s (supported: %s)." % (", ".join(bad), ", ".join(sorted(GT_NET))))
    print("PAIR %s / %s on %s" % (ta, tb, ", ".join(chains)))
    found = find_pools(chains, ta, tb, a.min_liquidity)
    if not found:
        die("NO_POOLS: no pool of %s/%s with TVL above %s on those chains. Try other chains (--chains), a lower --min-liquidity, or ask the user for another pair." % (ta, tb, money(a.min_liquidity)))
    found.sort(key=lambda p: -(float(p.get("liquidity_usd") or 0) * 0.5 + float(p.get("volume_usd_24h") or 0) * 0.5))
    chosen = found[:max(a.top, 1) * 2]  # a few more than we show: fee data may reorder them
    print("found %d pool(s); reading fees for the best %d ..." % (len(found), len(chosen)), flush=True)
    gt_attrs = {}
    for chain in sorted(set(p["chain"] for p in chosen)):
        addrs = [p["id"] for p in chosen if p["chain"] == chain][:30]
        data = http("%s/networks/%s/pools/multi/%s" % (GT, GT_NET[chain], ",".join(addrs)), {"accept": "application/json;version=20230302"}, gt=True) or {}
        for item in data.get("data", []):
            gt_attrs[(chain, item["attributes"]["address"].lower())] = item["attributes"]
    rows = []
    for p in chosen:
        g = gt_attrs.get((p["chain"], p["id"].lower()), {})
        fee = p.get("fee") if p.get("fee") is not None else (float(g["pool_fee_percentage"]) if g.get("pool_fee_percentage") not in (None, "") else None)
        sc = score_pool(p, fee)
        rows.append({
            "chain": p["chain"], "address": p["id"], "dex": p.get("dex_name") or p.get("dex_id"), "name": g.get("name") or "/".join(t.get("symbol", "?") for t in p.get("tokens", [])),
            "fee": fee, "tvl": float(p.get("liquidity_usd") or 0), "vol24": float(p.get("volume_usd_24h") or 0), "vol7": p.get("volume_usd_7d"), "vol30": p.get("volume_usd_30d"),
            "txns24": p.get("transactions_24h"), "created": p.get("created_at"), "gt_net": GT_NET[p["chain"]],
            "base_usd": float(g["base_token_price_usd"]) if g.get("base_token_price_usd") else None, "quote_usd": float(g["quote_token_price_usd"]) if g.get("quote_token_price_usd") else None, **sc,
        })
    rows.sort(key=lambda r: -r["score"])
    rows = rows[:max(a.top, 1)]
    ref = max(rows, key=lambda r: r["tvl"])  # the deepest pool gives the price history of the pair
    name = ref["name"]
    syms = [s.strip().split(" ")[0] for s in name.split("/")[:2]] if "/" in name else ["base", "quote"]
    base_stable = syms[0].upper() in STABLE or (ref["base_usd"] is not None and abs(ref["base_usd"] - 1) < 0.03)
    quote_stable = syms[1].upper() in STABLE or (ref["quote_usd"] is not None and abs(ref["quote_usd"] - 1) < 0.03)
    if base_stable and quote_stable:
        mode, label = "stable", "%s/%s (both stable)" % (syms[0], syms[1])
    elif base_stable:
        mode, label = "quote", syms[1]
    elif quote_stable:
        mode, label = "base", syms[0]
    else:
        mode, label = "ratio", "%s priced in %s" % (syms[0], syms[1])
    print("price history from %s %s on %s (%s) ..." % (ref["dex"], name, ref["chain"], label), flush=True)
    cur = "token" if mode == "ratio" else "usd"
    tok = "quote" if mode == "quote" else "base"
    raw = (http("%s/networks/%s/pools/%s/ohlcv/day?aggregate=1&limit=120&currency=%s&token=%s" % (GT, ref["gt_net"], ref["address"], cur, tok), {"accept": "application/json;version=20230302"}, gt=True) or {}).get("data", {}).get("attributes", {}).get("ohlcv_list", [])
    closes = [float(c[4]) for c in sorted(raw, key=lambda c: c[0])]
    if len(closes) < 20:
        die("TOO_LITTLE_HISTORY: only %d daily candles for %s. The pair is too young for a forecast; say so, do not make one up." % (len(closes), name))
    mk = market(closes, H)
    ref_vols = [float(c[5]) for c in sorted(raw, key=lambda c: c[0])] if cur == "usd" else None
    print("reading the volume history of %d pool(s) for the yield forecast ..." % len(rows), flush=True)
    for r in rows:
        if r is ref and ref_vols is not None:
            vols = ref_vols
        else:
            rawv = (http("%s/networks/%s/pools/%s/ohlcv/day?aggregate=1&limit=120&currency=usd&token=base" % (GT, r["gt_net"], r["address"]), {"accept": "application/json;version=20230302"}, gt=True) or {}).get("data", {}).get("attributes", {}).get("ohlcv_list", [])
            vols = [float(c[5]) for c in sorted(rawv, key=lambda c: c[0])]
        r["ym"] = yield_model(vols, r["fee"], r["tvl"], H)
        r["conf"] = confidence(r, mk, r["ym"])
        r["scen"] = scenarios(r, mk, r["ym"], H)
        r["apr_med"] = r["ym"]["apr_median_90d"] if r["ym"] else None
    for r in rows:
        r["cl"] = []
        for rg in mk["ranges"]:
            r["cl"].append({"k": rg["k"], "apr_in_range": r["apr"] * rg["capital_eff"] if r["apr"] is not None else None,
                            "apr_guess": r["apr"] * min(rg["capital_eff"], 5.0) * rg["p_stay_inside_hist"] / 100 if r["apr"] is not None else None})
    pick = rows[0]
    data = {"query": a.query, "pair": [ta, tb], "horizon": H, "mode": mode, "label": "%s/%s (%s)" % (ta, tb, label), "found": len(found), "chains": chains, "rows": rows, "market": mk, "ref": ref["address"], "pick": pick["address"], "min_liquidity": a.min_liquidity}
    save(a.query, data)
    print("COMPARE_DONE: %d pools ranked, pick %s %s on %s (score %d, confidence %s %d/100), market %s, horizon %dd." % (len(rows), pick["dex"], pick["name"], pick["chain"], pick["score"], pick["conf"]["rating"], pick["conf"]["score"], mk["trend"], H))
    print("PAIR=%s / %s" % (ta, tb))
    print("SUMMARY=Pick %s %s on %s (score %d/100, confidence %s) for %s / %s over %d days; %d pools compared." % (pick["dex"], pick["name"], pick["chain"], pick["score"], pick["conf"]["rating"], ta, tb, H, len(rows)))
    print("NEXT: get the report's name with rpt.py new, create the note, then part --n 1 to 4 and append each.")


# ---------------------------------------------------------------- report parts

def need(query):
    d = load(query)
    if "rows" not in d:
        die("NO_COMPARE: run compare first for this exact --query.")
    return d


def why(d):
    rows, pick = d["rows"], d["rows"][0]
    lines = []
    second = rows[1] if len(rows) > 1 else None
    names = {"yield": "fee yield", "depth": "depth (TVL)", "consistency": "steady volume", "age": "age", "venue": "venue"}
    best = sorted(pick["parts"].items(), key=lambda kv: -kv[1])[:3]
    lines.append("- Strongest on: " + ", ".join("%s (%d/100)" % (names[k], v) for k, v in best) + ".")
    lines.append("- Pool-wide fee yield %s a year on %s TVL (24h volume %s, %.0f%% of TVL a day)." % ("n/a" if pick["apr"] is None else "%.1f%%" % pick["apr"], money(pick["tvl"]), money(pick["vol24"]), pick["vol24"] / pick["tvl"] * 100 if pick["tvl"] else 0))
    if second:
        lines.append("- Beats the runner-up (%s %s on %s, score %d) by %d points: TVL %s vs %s, yield %s vs %s." % (
            second["dex"], second["name"], second["chain"], second["score"], pick["score"] - second["score"], money(pick["tvl"]), money(second["tvl"]),
            "n/a" if pick["apr"] is None else "%.1f%%" % pick["apr"], "n/a" if second["apr"] is None else "%.1f%%" % second["apr"]))
    return lines


CONF_WHY = {
    "history": "days of price and volume history behind the numbers",
    "price band held": "how often the price band built this way held in the past (80% is ideal)",
    "fee band stable": "how much the fee band had to be widened to hold 80% of the time (erratic volume needs a wide band)",
    "volume steady": "how much the daily volume swings (std / mean over 30 days)",
    "pool age": "older pools have been tested by more market conditions",
    "fee known": "the fee tier is needed for every yield number",
    "TVL assumed constant": "TVL history is not available, so today's TVL is used for the past (a fixed, small penalty)",
}


def sgn(x):
    return "%+.1f%%" % x


def returns_line(pick, H):
    sc, ym = pick["scen"], pick["ym"]
    if sc is None:
        return "**Expected over %d days:** n/a (the pool's fee or volume history is missing)." % H
    f = sc["fees"]
    return ("**Expected over %d days (full range, per $100 in):** fees %s typical (band %s to %s), about %.0f%% a year; expected impermanent loss -%.2f%%; **net: bad %s, typical %s, good %s** (about %s a year at the typical case)." % (
        H, sgn(f["mid"]), sgn(f["lo"]), sgn(f["hi"]), f["mid"] * 365 / H, sc["expected_il"], sgn(sc["bad"]), sgn(sc["typical"]), sgn(sc["good"]), sgn(sc["typical_annual"])))


def conf_line(c):
    return "**Confidence: %s (%d/100)**" % (c["rating"], c["score"]) + (" - weakest: " + ", ".join(c["weak"]) if c["weak"] else " - no weak spot") + "."


def sources_and_method(d):
    """The closing sections of the report: what the data came from (links), and how it was made and what it cannot say."""
    today = datetime.date.today().isoformat()
    pick = d["rows"][0]
    ref = next((r for r in d["rows"] if r["address"] == d.get("ref")), pick)
    mk = d["market"]
    return [
        "## Sources", "",
        "- [DexPaprika: the pick's pool](%s/networks/%s/pools/%s) - TVL, volume, fee, age, price (seen %s)" % (DP, pick["chain"], pick["address"], today),
        "- [GeckoTerminal: candles of the reference pool](%s/networks/%s/pools/%s/ohlcv/day) - the pair's daily price and volume history (seen %s)" % (GT, ref["gt_net"], ref["address"], today),
        "- Vault note: `DeFi API Reference` - the APIs and their limits · API Notes (verified), in the skill's `reference/` folder", "",
        "## Method and gaps", "",
        "- **Pools:** every pool of the pair on %s with TVL of at least %s (DexPaprika), %d found, the best %d scored 0-100: fee yield 30%%, depth 25%%, steady volume 20%%, age 10%%, venue 15%%." % (
            ", ".join(d["chains"]), money(d.get("min_liquidity", 500000)), d["found"], len(d["rows"])),
        "- **Forecast:** a random walk with the last 30 days' volatility and no drift (%d days of candles); it shows how far the price can move, not which way. Calibration is in the market part." % len(mk["spark"]),
        "- **Not covered:** smart-contract, token and bridge risk, rebalancing costs and bots; TVL history is not available, so today's TVL stands in for the past (a fixed penalty in the confidence score).",
        "- %s" % DISCLAIMER, ""]


def part_text(n, d):
    mk, rows, pick = d["market"], d["rows"], d["rows"][0]
    f = mk["forecast"]
    pick = d["rows"][0]
    if n == 1:
        caution = []
        if mk["trend"] != "sideways" and mk["r2"] > 0.5:
            caution.append("the pair is in a clear %s (%+.2f%% a day): a narrow range will be left behind, prefer the wider range or wait" % (mk["trend"], mk["slope_pct_day"]))
        if mk["coverage"] is not None and mk["coverage"] < 65:
            caution.append("the price moved outside its usual band often in the past (%.0f%% instead of 80%%)" % mk["coverage"])
        weak = [r for r in rows[1:] if r["tvl"] < 1e6 or r["score"] < 50]
        if weak:
            caution.append("avoid: " + "; ".join("%s %s on %s (%s)" % (r["dex"], r["name"], r["chain"], "TVL under $1M" if r["tvl"] < 1e6 else "score %d" % r["score"]) for r in weak[:3]))
        if not caution:
            caution.append("no red flag in the data checked; smart-contract, token and market risks are not covered")
        return "\n".join([
            "## TL;DR", "",
            "**Pick: %s %s on %s (score %d/100)** (pool `%s`) for the pair %s, horizon %d days. %s" % (pick["dex"], pick["name"], pick["chain"], pick["score"], pick["address"], d["label"], d["horizon"], DISCLAIMER), "",
            "**Why this pool**", *why(d), "",
            returns_line(pick, d["horizon"]), "",
            conf_line(pick["conf"]), "",
            "**Market now:** %s over 30 days, price $%s, RSI %s, volatility %.0f%% a year; the %d-day P10-P90 range is $%s to $%s." % (
                mk["trend"], price(mk["last"]), "n/a" if mk["rsi14"] is None else "%.0f" % mk["rsi14"], mk["vol_annual"] * 100, d["horizon"], price(f["p10"]), price(f["p90"])), "",
            "**Watch out:** " + "; ".join(caution) + ".", "",
        ])
    if n == 2:
        lines = ["## Pools compared", "", "%d pool(s) of the pair were found on %s; the best %d are scored (fee yield 30%%, depth 25%%, steady volume 20%%, age 10%%, venue 15%%)." % (d["found"], ", ".join(d["chains"]), len(rows)), "",
                 "| # | Chain | DEX | Fee | TVL | Volume 24h | Vol/TVL | APR now | APR 90d median | Age | Score | Confidence |", "|---|---|---|---|---|---|---|---|---|---|---|---|"]
        for i, r in enumerate(rows, 1):
            lines.append("| %d | %s | %s | %s | %s | %s | %.0f%% | %s | %s | %s | %d | %s %d |" % (
                i, r["chain"], r["dex"], "n/a" if r["fee"] is None else "%s%%" % r["fee"], money(r["tvl"]), money(r["vol24"]), r["vol24"] / r["tvl"] * 100 if r["tvl"] else 0,
                "n/a" if r["apr"] is None else "%.1f%%" % r["apr"], "n/a" if r.get("apr_med") is None else "%.1f%%" % r["apr_med"], "n/a" if r["age"] is None else "%dd" % r["age"], r["score"], r["conf"]["rating"], r["conf"]["score"]))
        lines += ["", "```", "Score (0-100)"]
        top = max(r["score"] for r in rows)
        for i, r in enumerate(rows, 1):
            lines.append("%d %-12s %-10s %s %3d" % (i, r["dex"][:12], r["chain"][:10], bar(r["score"], 100), r["score"]))
        lines += ["", "TVL"]
        tmax = max(r["tvl"] for r in rows)
        for i, r in enumerate(rows, 1):
            lines.append("%d %-12s %-10s %s %s" % (i, r["dex"][:12], r["chain"][:10], bar(r["tvl"], tmax), money(r["tvl"])))
        lines += ["", "Fee yield a year (pool-wide, from 24h volume)"]
        amax = max([r["apr"] or 0 for r in rows] + [1])
        for i, r in enumerate(rows, 1):
            lines.append("%d %-12s %-10s %s %s" % (i, r["dex"][:12], r["chain"][:10], bar(r["apr"] or 0, amax), "n/a" if r["apr"] is None else "%.1f%%" % r["apr"]))
        lines += ["```", ""]
        ym = pick["ym"]
        if ym:
            lines += ["### Yield history of the pick", "",
                      "APR is what the pool paid its liquidity providers, from the daily volume, the fee tier and today's TVL (pool-wide, full range). The last 90 days: median %.1f%% a year, 10th to 90th percentile %.1f%% to %.1f%%." % (ym["apr_median_90d"], ym["apr_p10_90d"], ym["apr_p90_90d"]), "",
                      "```", "APR a year, one bar per week (oldest first)"]
            wk = ym["weekly_apr"]
            wmax = max(wk + [1])
            for i, v in enumerate(wk):
                lines.append("week %-3d %s %5.1f%%" % (i - len(wk) + 1, bar(v, wmax), v))
            lines += ["```", "",
                      "| Next %d days | Fee return (per $100 in) | Same as APR |" % d["horizon"], "|---|---|---|"]
            for label, key in (("Low (P10)", "lo"), ("Typical (P50)", "mid"), ("High (P90)", "hi")):
                v = ym["fee_ret_pct"][key]
                lines.append("| %s | %s | %.0f%% a year |" % (label, sgn(v), v * 365 / d["horizon"]))
            lines += ["", "The band is built from the last 30 days and widened %.2fx so that it held in %s of %d past windows (80%% is the aim); the wider it had to be, the less steady the volume is. TVL is taken as constant, because its history is not available." % (ym["k"], "n/a" if ym["coverage"] is None else "%.0f%%" % ym["coverage"], ym["windows"]), ""]
        c = pick["conf"]
        lines += ["### Confidence of the pick", "", conf_line(c), "",
                  "| Factor | Score | Weight | What it measures |", "|---|---|---|---|"]
        for k, v in c["parts"].items():
            lines.append("| %s | %d | %d%% | %s |" % (k, v, c["weights"][k], CONF_WHY[k]))
        lines += ["", "Confidence says how far the numbers can be trusted, not how good the pool is: a high score means the history is long and steady enough for the forecast bands to mean something.", ""]
        return "\n".join(lines)
    if n == 3:
        m = mk["macd"]
        return "\n".join([
            "## Market and forecast", "",
            "Price history of %s from the deepest pool; trend over 30 days: **%s** (%+.2f%% a day, R² %.2f). Horizon %d days." % (d["label"], mk["trend"], mk["slope_pct_day"], mk["r2"], d["horizon"]), "",
            "```", fan_chart(mk["spark"], mk), "```", "",
            "| Indicator | Value | Reading |", "|---|---|---|",
            "| RSI(14) | %s | %s |" % ("n/a" if mk["rsi14"] is None else "%.1f" % mk["rsi14"], "n/a" if mk["rsi14"] is None else "overbought" if mk["rsi14"] > 70 else "oversold" if mk["rsi14"] < 30 else "neutral"),
            "| MACD / signal / histogram | %s | %s |" % ("n/a" if m is None else "%.4g / %.4g / %.4g" % tuple(m[:3]), "n/a" if m is None else "bullish" if m[2] > 0 else "bearish"),
            "| Bollinger(20,2) low / mid / high | $%s / $%s / $%s | price at %.0f%% of the band |" % (price(mk["bb"][0]), price(mk["bb"][1]), price(mk["bb"][2]), mk["bb_pos"]),
            "| EMA(20) | $%s | price %s EMA |" % (price(mk["ema20"]), "above" if mk["last"] > mk["ema20"] else "below"),
            "| Support / resistance (30d) | $%s / $%s | 10th percentile of closes, 90th |" % (price(mk["support"]), price(mk["resistance"])),
            "| Volatility | %.2f%% a day, %.0f%% a year | |" % (mk["vol_daily"] * 100, mk["vol_annual"] * 100),
            "| Change 1d / 7d / 30d | %s / %s / %s | |" % (pct(mk["change_1d"]), pct(mk["change_7d"]), pct(mk["change_30d"])),
            "| Max drawdown in history | %.1f%% | |" % mk["max_drawdown_pct"], "",
            "| Quantile | Price | vs now |", "|---|---|---|",
            *["| %s | $%s | %s |" % (k.upper(), price(f[k]), pct((f[k] / mk["last"] - 1) * 100)) for k in ("p10", "p25", "p50", "p75", "p90")], "",
            "A random walk with the last 30 days' volatility and no drift: it says how far the price can plausibly move, not which way. Calibration: the P10-P90 band built this way held in %s of %d past windows (80%% would be ideal)." % ("n/a" if mk["coverage"] is None else "%.0f%%" % mk["coverage"], mk["windows"]), "",
        ])
    return "\n".join([
        "## Liquidity ranges", "",
        "For the pick (%s %s on %s) a concentrated position needs a price range. Ranges are sized in forecast sigmas around the price now:" % (pick["dex"], pick["name"], pick["chain"]), "",
        "```", range_ladder(mk), "```", "",
        "| Range | Low | High | Width | Ends inside | Stayed inside (history) | Capital efficiency | Fee yield ceiling | Rule of thumb |", "|---|---|---|---|---|---|---|---|---|",
        *["| +/-%.0f sigma | $%s | $%s | %.0f%% | %.0f%% | %.0f%% | %.1fx | %s | %s |" % (r["k"], price(r["low"]), price(r["high"]), r["width_pct"], r["p_end_inside"], r["p_stay_inside_hist"], r["capital_eff"],
                                                                                       "n/a" if c["apr_in_range"] is None else "%.0f%% a year" % c["apr_in_range"],
                                                                                       "n/a" if c["apr_guess"] is None else "%.0f%% a year" % c["apr_guess"]) for r, c in zip(mk["ranges"], pick["cl"])], "",
        "Fee yield ceiling = the pool-wide yield times the capital efficiency: a theory that nobody gets (bots, rebalancing costs, impermanent loss). Rule of thumb = the yield times the efficiency capped at 5x times the share of past windows the price stayed inside; it is a rough guide, not a forecast.", "",
        "Full-range impermanent loss if the price ends at P10 / P90: %.2f%% / %.2f%%." % (mk["il_p10"], mk["il_p90"]), "",
        *net_table(pick, mk, d["horizon"], d["mode"], d["label"]),
        "**How to use it:** open the pick; choose the +/-2 sigma range for less upkeep (it stayed in range %.0f%% of past windows) or +/-1 sigma for more fees and more rebalancing (%.0f%%). Re-check when the price leaves the range, when the pool's volume falls well below its TVL-based yield, or when the market regime changes." % (mk["ranges"][1]["p_stay_inside_hist"], mk["ranges"][0]["p_stay_inside_hist"]), "",
        "",
        *sources_and_method(d),
    ])


def net_table(pick, mk, H, mode="base", label=""):
    sc = pick["scen"]
    if sc is None:
        return ["Net result over the horizon: n/a (the pool's fee or volume history is missing).", ""]
    f = sc["fees"]
    lines = ["**Net result over %d days, per $100 in** (fees minus impermanent loss; bad = low fees and a large price move, typical, good = high fees and a small move):" % H, "",
             "| Position | Bad | Typical | Good | Typical, a year |", "|---|---|---|---|---|",
             "| Full range | %s | %s | %s | %s |" % (sgn(sc["bad"]), sgn(sc["typical"]), sgn(sc["good"]), sgn(sc["typical_annual"]))]
    for r, c in zip(mk["ranges"], pick["cl"]):
        eff_fee = min(r["capital_eff"], 5.0)  # fees: capped, a cautious guess
        eff_il = r["capital_eff"]  # impermanent loss grows with the full efficiency, up to the range edge
        stay = r["p_stay_inside_hist"] / 100
        bad = f["lo"] * eff_fee * stay - il_pct(math.exp(min(1.2816, r["k"]) * mk["sigma_h"])) * eff_il
        typ = f["mid"] * eff_fee * stay - expected_il(mk["sigma_h"], clip=r["k"]) * eff_il
        good = f["hi"] * eff_fee * stay
        lines.append("| +/-%.0f sigma (rough) | %s | %s | %s | %s |" % (r["k"], sgn(bad), sgn(typ), sgn(good), sgn(typ * 365 / H)))
    f10, f90 = mk["forecast"]["p10"] / mk["last"] - 1, mk["forecast"]["p90"] / mk["last"] - 1
    if mode in ("base", "quote"):
        lines += ["", "**This is measured against simply holding the same two tokens, so it leaves out the price risk of the token itself.** About half of a full-range position is in the volatile token: if the price ends at P10 / P90 (%s / %s) the position's value changes by about %s / %s on top of the table (before fees)." % (
            sgn(f10 * 100), sgn(f90 * 100), sgn(f10 * 50), sgn(f90 * 50))]
    elif mode == "ratio":
        lines += ["", "**This is measured against simply holding the same two tokens.** Both tokens are volatile: the value of the position follows their prices, and only the price of one in terms of the other (shown above) is what costs impermanent loss."]
    else:
        lines += ["", "Both tokens are stable: the figures above are almost all fees; the risk to watch is a depeg, which this report cannot measure."]
    lines += ["", "The ranges row is a rough guide: fees are multiplied by the capital efficiency capped at 5x (a cautious guess) and count only for the share of past windows the price stayed inside. Impermanent loss is multiplied by the full capital efficiency, up to the range edge. It ignores gas, rebalancing and what the position holds after leaving the range.", ""]
    return lines


def resolve_note(note):
    vault = os.environ.get("ARCANA_VAULT") or find_vault()
    for c in (os.path.join(vault, note), os.path.join(vault, note + ".md"), note, note + ".md"):
        if os.path.isfile(c):
            return c
    want = re.sub(r"\.md$", "", os.path.basename(note).lower())
    for root, _, files in os.walk(vault):
        if "/." in root.replace(vault, "", 1) and "/.arcana" not in root:
            continue
        for fn in files:
            if fn.lower() in (want + ".md", want):
                return os.path.join(root, fn)
    die("NOTE_NOT_FOUND: no note '%s' in the vault %s. Pass the vault path the create_note result gave." % (note, vault))


def find_vault():
    here = os.path.dirname(os.path.abspath(__file__))
    while here != os.path.dirname(here):
        if os.path.isdir(os.path.join(here, ".obsidian")):
            return here
        here = os.path.dirname(here)
    try:  # the skill may live outside the vault (~/.config/arcana/skills): the vault in Arcana's settings
        import json
        v = json.load(open(os.environ.get("ARCANA_CONFIG") or os.path.expanduser("~/.config/arcana/config.json"), encoding="utf-8")).get("vaultPath", "")
        if v:
            return os.path.expanduser(v)
    except Exception:
        pass
    return os.getcwd()


def cmd_part(a):
    d = need(a.query)
    if a.n > 1 and a.note:
        text = open(resolve_note(a.note), encoding="utf-8").read()
        if HEADINGS[a.n - 2] not in text:
            die("STOP: part %d is NOT in the note yet. Run part --n %d and append it first." % (a.n - 1, a.n - 1))
    print(part_text(a.n, d))
    if a.n < 4:
        print("NEXT: append_to_note with exactly the text above (starting with %s), then run part --n %d --note <the note>." % (HEADINGS[a.n - 1], a.n + 1))
    else:
        print("NEXT: run verify (the numbers), then the report kit check (the structure); fix what they list and run them again.")


def cmd_verify(a):
    """Does the saved note carry the script's numbers? Only the data is checked here; the structure, status and index belong to the report kit.
    The success token DATA_MATCH=yes is printed ONLY on success (a skill step matches it as text), so no failure line may contain it."""
    d = need(a.query)
    pick, mk = d["rows"][0], d["market"]
    text = open(resolve_note(a.note), encoding="utf-8").read()
    problems = []
    pos = [text.find(h) for h in HEADINGS]
    for h, p in zip(HEADINGS, pos):
        if p < 0:
            problems.append("the heading '%s' is missing" % h)
    if all(p >= 0 for p in pos) and pos != sorted(pos):
        problems.append("the four parts are not in the order TL;DR, Pools compared, Market and forecast, Liquidity ranges")
    for label, needle in (("the pick line", "**Pick: %s %s on %s (score %d/100)**" % (pick["dex"], pick["name"], pick["chain"], pick["score"])), ("the pick's pool address", pick["address"]),
                          ("the disclaimer", DISCLAIMER), ("the P90 price", "$%s" % price(mk["forecast"]["p90"])), ("the confidence line", conf_line(pick["conf"])), ("the score chart", "Score (0-100)")):
        if needle not in text:
            problems.append("%s from the script (%s) is not in the note: copy the part exactly" % (label, needle))
    if problems:
        print("DATA_MATCH=no")
        for p in problems:
            print("FIX: " + p)
        print("NEXT: append the missing part, or replace the wrong line with edit_file (run `part --n N` for the exact text), then run verify again.")
        sys.exit(1)
    print("DATA_MATCH=yes (pick %s on %s, score %d)" % (pick["dex"], pick["chain"], pick["score"]))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("compare")
    p.add_argument("--query", required=True, help="the pair in any format: eth/usd, USDT-BTC, WBTC:WETH ...")
    p.add_argument("--horizon", default="7d")
    p.add_argument("--chains", default=DEFAULT_CHAINS)
    p.add_argument("--top", type=int, default=5)
    p.add_argument("--min-liquidity", type=float, default=500_000)
    p = sub.add_parser("part")
    p.add_argument("--query", required=True)
    p.add_argument("--n", type=int, required=True, choices=[1, 2, 3, 4])
    p.add_argument("--note")
    p = sub.add_parser("verify")
    p.add_argument("--query", required=True)
    p.add_argument("--note", required=True)
    a = ap.parse_args()
    {"compare": cmd_compare, "part": cmd_part, "verify": cmd_verify}[a.cmd](a)


if __name__ == "__main__":
    main()
