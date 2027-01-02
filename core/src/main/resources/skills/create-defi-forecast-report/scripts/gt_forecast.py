#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
gt_forecast.py - GeckoTerminal pool tools for the create-defi-forecast-report skill (Obsidian vault, Research/DeFi/Forecast).

Standard library only, Python 3.8+. It talks to the free GeckoTerminal API (no key, ~5-7 requests/min),
fetches as many OHLCV candles as the free tier allows, runs the statistics, a walk-forward backtest and a
Monte-Carlo forecast, and prints ready-to-paste Markdown. It never writes any file: the skill saves the
report with the vault note tools.

Commands (run `python3 gt_forecast.py <command> --help` for the options):
  networks                         list network ids
  dexes   --network N              list dex ids of a network
  top     --network N [--dex D]    top pools by 24h volume (use it to offer pool choices)
  trending --network N             trending pools
  new     --network N              newest pools
  search  --query Q [--network N]  find pools by token symbol / token address / pool address
  snapshot --network N --pool A --horizon 30d --date YYYY-MM-DD --started ISO
                                   pool snapshot: the facts, the title for `rpt.py new`, the report's properties block (standard) and its first lines
  analyze --network N --pool A --horizon 30d
                                   full analysis (candles, statistics, backtest, forecast, charts); prints KEY_NUMBERS and part 1
  part    --n 2|3                  the next part of the analysis, ready to append to the report note;
                                   withheld until the previous part is really in the note (given by --note on analyze)
The report itself is named, checked and indexed by the report kit (rpt.py: new, check --kind forecast, index), not by this script.
"""
import argparse
import itertools
import json
import math
import os
import random
import re
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

BASE = "https://api.geckoterminal.com/api/v2"
HEADERS = {
    "accept": "application/json;version=20230302",
    "user-agent": "arcana-create-defi-forecast-report-skill/1.0",
}
MIN_GAP = 12.5  # seconds between calls = ~5 requests / minute (the real free limit is 5-7, not the documented 30)
_last_call = [0.0]
SKILL_LINK = "create-defi-forecast-report"  # plain name: the skill lives outside the vault, so a [[link]] would be dead
REPORTS_FOLDER = "Research/DeFi/Reports"  # where the reports live, outside the skill folder (this script never writes a file)
CACHE = Path(tempfile.gettempdir()) / "gt_forecast_last_analysis.json"  # the analysis waiting to be handed over part by part
def _vault_root():
    """The vault: the folder that holds `.arcana/` (ARCANA_VAULT first: the skill now lives in ~/.config/arcana/skills/; an older layout kept it in <vault>/.arcana/skills/) or `.obsidian/` (the older <vault>/Skills/... layout)."""
    here = Path(__file__).resolve()
    if os.environ.get("ARCANA_VAULT"):  # Arcana sets it: the skill may live outside the vault (~/.config/arcana/skills)
        return Path(os.environ["ARCANA_VAULT"]).expanduser()
    for p in here.parents:
        if p.name == ".arcana":
            return p.parent
        if (p / ".obsidian").is_dir():
            return p
    return here.parents[3]


VAULT_ROOT = _vault_root()
NAN = float("nan")

STABLES = {
    "USDC", "USDT", "DAI", "FRAX", "USDE", "FDUSD", "TUSD", "USDP", "LUSD", "GUSD", "PYUSD", "USDS",
    "CRVUSD", "GHO", "USDBC", "USDT0", "BUSD", "SUSD", "USD1", "RLUSD", "USDD", "USDX", "USDB",
}


# ----------------------------------------------------------------------------------------------
# HTTP
# ----------------------------------------------------------------------------------------------
class ApiError(Exception):
    def __init__(self, code, body, url):
        Exception.__init__(self, "HTTP %s from %s: %s" % (code, url, body))
        self.code = code
        self.body = body
        self.url = url


def eprint(*a):
    print(*a, file=sys.stderr)
    sys.stderr.flush()


def api(path, params=None, retries=3):
    url = BASE + path + ("?" + urllib.parse.urlencode(params) if params else "")
    for attempt in range(retries + 1):
        wait = MIN_GAP - (time.time() - _last_call[0])
        if wait > 0:
            time.sleep(wait)
        _last_call[0] = time.time()
        try:
            req = urllib.request.Request(url, headers=HEADERS)
            with urllib.request.urlopen(req, timeout=40) as r:
                return json.loads(r.read().decode("utf-8"))
        except urllib.error.HTTPError as e:
            body = e.read().decode("utf-8", "replace")[:400]
            if e.code == 429 and attempt < retries:
                eprint("429 rate limit - waiting 65 s for the minute window to reset (retry %d/%d)" % (attempt + 1, retries))
                time.sleep(65)
                continue
            raise ApiError(e.code, body, url)
        except (urllib.error.URLError, TimeoutError, OSError) as e:
            if attempt < retries:
                time.sleep(3)
                continue
            raise ApiError(0, str(e), url)
    raise ApiError(0, "no response", url)


def q(value):
    return urllib.parse.quote(str(value), safe="")


# ----------------------------------------------------------------------------------------------
# small helpers
# ----------------------------------------------------------------------------------------------
def fnum(x):
    try:
        v = float(x)
        return v if math.isfinite(v) else None
    except (TypeError, ValueError):
        return None


def mean(x):
    return sum(x) / len(x) if x else NAN


def stdev(x):
    n = len(x)
    if n < 2:
        return NAN
    m = mean(x)
    return math.sqrt(sum((v - m) ** 2 for v in x) / (n - 1))


def quantile(sorted_x, p):
    if not sorted_x:
        return NAN
    pos = p * (len(sorted_x) - 1)
    lo = int(math.floor(pos))
    hi = min(lo + 1, len(sorted_x) - 1)
    f = pos - lo
    return sorted_x[lo] * (1 - f) + sorted_x[hi] * f


def clamp(v, lo, hi):
    return max(lo, min(hi, v))


def isnan(v):
    return v is None or (isinstance(v, float) and math.isnan(v))


def norm_cdf(x):
    return 0.5 * (1.0 + math.erf(x / math.sqrt(2.0)))


def fmt_usd(x):
    if isnan(x):
        return "n/a"
    a = abs(x)
    if a >= 1e9:
        return "$%.2fB" % (x / 1e9)
    if a >= 1e6:
        return "$%.2fM" % (x / 1e6)
    if a >= 1e4:
        return "$%.1fK" % (x / 1e3)
    return "$%s" % fmt_num(x)


def fmt_num(x):
    if isnan(x):
        return "n/a"
    a = abs(x)
    if a >= 1000:
        return "%.2f" % x
    if a >= 1:
        return "%.4f" % x
    if a == 0:
        return "0"
    return "%.6g" % x


def fmt_price(x):
    return "$" + fmt_num(x)


def pct(x, d=2):
    return "n/a" if isnan(x) else "%.*f%%" % (d, x * 100)


def spct(x, d=2):
    return "n/a" if isnan(x) else "%+.*f%%" % (d, x * 100)


def f2(x, d=2):
    return "n/a" if isnan(x) else "%.*f" % (d, x)


def utc(ts):
    return datetime.fromtimestamp(ts, tz=timezone.utc).strftime("%Y-%m-%d %H:%M")


def short_addr(addr):
    a = addr.strip()
    if a.lower().startswith("0x") and len(a) > 12:
        a = a.lower()
        return a[:6] + "-" + a[-4:]
    if len(a) > 10:
        return a[:4] + "-" + a[-4:]
    return a


def slug(text, keep_case=True):
    s = text.replace("%", "").replace("/", " ").replace(":", "-")
    s = re.sub(r"\s+", "-", s.strip())
    s = re.sub(r"[^A-Za-z0-9._-]", "", s)
    s = re.sub(r"-{2,}", "-", s).strip("-._")
    return s if keep_case else s.lower()


def yq(text):
    return '"' + str(text).replace("\\", "\\\\").replace('"', '\\"') + '"'


def parse_horizon(text):
    m = re.match(r"^\s*(\d+)\s*([dh])\s*$", str(text).lower())
    if not m:
        raise ValueError("horizon must look like 1d, 7d, 30d, 90d or 12h (got %r)" % text)
    n = int(m.group(1))
    if n < 1:
        raise ValueError("horizon must be at least 1")
    seconds = n * (86400 if m.group(2) == "d" else 3600)
    if seconds > 365 * 86400:
        raise ValueError("horizon is longer than 365d - the free API history (180 days back) cannot support that")
    return seconds, "%d%s" % (n, m.group(2))


def check_network(n):
    if not re.match(r"^[a-z0-9_\-]{2,40}$", n or ""):
        raise ValueError("networkId %r is not valid - use the id from `networks` (e.g. eth, arbitrum, base, solana)" % n)


def dex_short(dex_id, network):
    d = dex_id or ""
    for suffix in ("_" + network, "-" + network):
        if d.endswith(suffix):
            d = d[: -len(suffix)]
    return d or "dex"


def stable_symbol(sym, price):
    s = (sym or "").upper().replace(".E", "").replace("_", "")
    if s in STABLES:
        return True
    return "USD" in s and price is not None and 0.97 <= price <= 1.03


# ----------------------------------------------------------------------------------------------
# pool snapshot (Call A)
# ----------------------------------------------------------------------------------------------
def load_pool(network, pool):
    d = api("/networks/%s/pools/%s" % (q(network), q(pool)), {
        "include": "base_token,quote_token,dex,network",
        "include_volume_breakdown": "true",
        "include_composition": "true",
    })
    data = d["data"]
    a = data["attributes"]
    rel = data.get("relationships", {})
    inc = {i["id"]: i.get("attributes", {}) for i in d.get("included", [])}

    def rel_id(key):
        try:
            return rel[key]["data"]["id"]
        except (KeyError, TypeError):
            return None

    base = inc.get(rel_id("base_token"), {})
    quote = inc.get(rel_id("quote_token"), {})
    name = a.get("name") or "pool"
    pool_name = a.get("pool_name") or re.sub(r"\s+\d+(\.\d+)?%$", "", name)
    fee = fnum(a.get("pool_fee_percentage"))
    if fee is None:
        m = re.search(r"(\d+(?:\.\d+)?)%\s*$", name)
        fee = float(m.group(1)) if m else None
    bsym = base.get("symbol") or pool_name.split("/")[0].strip()
    qsym = quote.get("symbol") or (pool_name.split("/")[1].strip() if "/" in pool_name else "QUOTE")
    dex_id = rel_id("dex") or ""
    info = {
        "network": network,
        "pool_address": a.get("address") or pool,
        "name": name,
        "pool_name": pool_name,
        "fee_pct": fee,
        "dex_id": dex_id,
        "dex": dex_short(dex_id, network),
        "dex_name": inc.get(dex_id, {}).get("name", dex_id),
        "created_at": a.get("pool_created_at"),
        "base_symbol": bsym,
        "quote_symbol": qsym,
        "base_name": base.get("name", bsym),
        "quote_name": quote.get("name", qsym),
        "base_price": fnum(a.get("base_token_price_usd")),
        "quote_price": fnum(a.get("quote_token_price_usd")),
        "base_liq": fnum(a.get("base_token_liquidity_usd")),
        "quote_liq": fnum(a.get("quote_token_liquidity_usd")),
        "tvl": fnum(a.get("reserve_in_usd")),
        "fdv": fnum(a.get("fdv_usd")),
        "mcap": fnum(a.get("market_cap_usd")),
        "locked_liq_pct": fnum(a.get("locked_liquidity_percentage")),
        "price_change": a.get("price_change_percentage") or {},
        "volume": a.get("volume_usd") or {},
        "buy_volume": a.get("buy_volume_usd") or {},
        "sell_volume": a.get("sell_volume_usd") or {},
        "net_buy_volume": a.get("net_buy_volume_usd") or {},
        "tx": a.get("transactions") or {},
    }
    info["base_stable"] = stable_symbol(bsym, info["base_price"])
    info["quote_stable"] = stable_symbol(qsym, info["quote_price"])
    return info


def pick_token(info, wanted):
    """Which side of the pool do we forecast? A pegged stablecoin has a flat price, so forecast the other one."""
    if wanted in ("base", "quote"):
        side = wanted
        why = "chosen by the caller"
    elif info["base_stable"] and not info["quote_stable"]:
        side = "quote"
        why = "base token %s is a stablecoin (flat price) - forecasting the quote token" % info["base_symbol"]
    else:
        side = "base"
        why = "base token is the moving asset" if not info["base_stable"] else "both tokens look stable - forecasting the base"
    sym = info["base_symbol"] if side == "base" else info["quote_symbol"]
    price = info["base_price"] if side == "base" else info["quote_price"]
    return side, sym, price, why


def tag_list(info, network):
    raw = ["forecast", "defi", network, info["base_symbol"], info["quote_symbol"], info["dex"]]
    tags = []
    for t in raw:
        t = re.sub(r"[^a-z0-9_/\-]", "", t.lower().replace(" ", "_"))
        if t and not t.isdigit() and t not in tags:
            tags.append(t)
    return tags


def cmd_snapshot(args):
    check_network(args.network)
    seconds, hz = parse_horizon(args.horizon)
    info = load_pool(args.network, args.pool)
    side, sym, price, why = pick_token(info, args.token)
    now = datetime.now()
    date = args.date or now.strftime("%Y-%m-%d")
    if not re.match(r"^\d{4}-\d{2}-\d{2}$", date):
        raise ValueError("--date must be YYYY-MM-DD (use the DATE that rpt.py new printed)")
    started = args.started or now.strftime("%Y-%m-%dT%H:%M:%S")
    tags = tag_list(info, args.network)
    title = re.sub(r"\s+", " ", re.sub(r'[\\/:*?"<>|#^\[\]]', " ", "%s %s forecast %s" % (info["name"], args.network, hz))).strip()

    print("@@ META @@")
    for k, v in [
        ("network", args.network), ("pool_address", info["pool_address"]), ("pool_name", info["name"]),
        ("dex", info["dex"]), ("dex_id", info["dex_id"]), ("fee_pct", info["fee_pct"]),
        ("base_symbol", info["base_symbol"]), ("quote_symbol", info["quote_symbol"]),
        ("base_price_usd", info["base_price"]), ("quote_price_usd", info["quote_price"]),
        ("forecast_token_side", side), ("forecast_token", sym), ("forecast_reason", why),
        ("horizon", hz), ("address_short", short_addr(info["pool_address"])),
        ("tvl_usd", info["tvl"]), ("volume_24h_usd", info["volume"].get("h24")),
        ("pool_created_at", info["created_at"]),
    ]:
        print("%s=%s" % (k, v))
    print("@@ TITLE_FOR_NEW @@")
    print(title)
    print("@@ PROPERTIES @@")
    print("---")
    print("type: report")
    print("topic: defi-forecast")
    print("kind: forecast")
    print("skill: %s" % yq(SKILL_LINK))
    print("date: %s" % date)
    print("year: %s" % date[:4])
    print("folder: %s" % REPORTS_FOLDER)
    print("status: incomplete")
    print('summary: ""')
    print("network: %s" % args.network)
    print("pool_name: %s" % yq(info["name"]))
    print("pool_address: %s" % yq(info["pool_address"]))
    print("dex: %s" % info["dex"])
    print("horizon: %s" % hz)
    print("forecast_token: %s" % sym)
    print("started: %s" % started)
    print("tags: [report, %s]" % ", ".join(tags))
    print("---")
    print("@@ FACTS @@")
    print("- **Pool:** %s on **%s** (%s)" % (info["name"], args.network, info["dex_name"]))
    print("- **Pool address:** `%s`" % info["pool_address"])
    print("- **Horizon:** %s - **Forecast token:** %s (%s)" % (hz, sym, why))
    print("- **Started:** %s" % started)
    print("@@ END @@")
    print("NEXT: run `rpt.py new --folder %s --title \"%s\" --date %s` if you have not yet; the report note is the PROPERTIES block, a blank line, `# <TITLE>`, a blank line and the FACTS lines." % (REPORTS_FOLDER, title, date))


# ----------------------------------------------------------------------------------------------
# OHLCV (Call B) - as many candles as the free tier gives
# ----------------------------------------------------------------------------------------------
def fetch_ohlcv(network, pool, tf, agg, side, max_pages):
    bars = {}
    before = None
    notes = []
    pages = 0
    for _ in range(max_pages):
        params = {"aggregate": agg, "limit": 1000, "currency": "usd", "token": side}
        if before:
            params["before_timestamp"] = before
        try:
            d = api("/networks/%s/pools/%s/ohlcv/%s" % (q(network), q(pool), tf), params)
        except ApiError as e:
            if e.code == 401 and bars:
                notes.append("Stopped at page %d: the free public API only serves the last 180 days (HTTP 401)." % (pages + 1))
                break
            raise
        lst = d["data"]["attributes"]["ohlcv_list"]
        pages += 1
        if not lst:
            break
        new = 0
        for row in lst:
            ts = int(row[0])
            if ts not in bars:
                vals = [fnum(v) for v in row[1:6]]
                if None in vals:
                    continue
                bars[ts] = vals
                new += 1
        before = min(int(r[0]) for r in lst)
        if new == 0:
            break
    out = []
    for ts in sorted(bars):
        o, h, l, c, v = bars[ts]
        if c > 0 and h >= l > 0 and v >= 0:
            out.append([ts, o, h, l, c, v])
    return out, pages, notes


# ----------------------------------------------------------------------------------------------
# statistics
# ----------------------------------------------------------------------------------------------
def log_returns(closes):
    return [math.log(closes[i] / closes[i - 1]) for i in range(1, len(closes))]


def ema(values, n):
    k = 2.0 / (n + 1)
    e = values[0]
    for v in values[1:]:
        e = v * k + e * (1 - k)
    return e


def rsi(closes, n=14):
    if len(closes) <= n:
        return NAN
    gains, losses = [], []
    for i in range(1, len(closes)):
        d = closes[i] - closes[i - 1]
        gains.append(max(d, 0.0))
        losses.append(max(-d, 0.0))
    ag, al = mean(gains[:n]), mean(losses[:n])
    for i in range(n, len(gains)):
        ag = (ag * (n - 1) + gains[i]) / n
        al = (al * (n - 1) + losses[i]) / n
    if al == 0:
        return 100.0
    return 100.0 - 100.0 / (1.0 + ag / al)


def atr(bars, n=14):
    if len(bars) <= n:
        return NAN
    tr = []
    for i in range(1, len(bars)):
        h, l, pc = bars[i][2], bars[i][3], bars[i - 1][4]
        tr.append(max(h - l, abs(h - pc), abs(l - pc)))
    a = mean(tr[:n])
    for i in range(n, len(tr)):
        a = (a * (n - 1) + tr[i]) / n
    return a


def parkinson(bars):
    vals = [(math.log(b[2] / b[3])) ** 2 for b in bars if b[3] > 0 and b[2] >= b[3]]
    return math.sqrt(mean(vals) / (4 * math.log(2))) if vals else NAN


def moments(x):
    n = len(x)
    if n < 4:
        return NAN, NAN
    m = mean(x)
    s = math.sqrt(sum((v - m) ** 2 for v in x) / n)
    if s == 0:
        return 0.0, 0.0
    return mean([((v - m) / s) ** 3 for v in x]), mean([((v - m) / s) ** 4 for v in x]) - 3.0


def linreg(y):
    n = len(y)
    if n < 3:
        return NAN, NAN
    xm, ym = (n - 1) / 2.0, mean(y)
    sxx = sum((i - xm) ** 2 for i in range(n))
    sxy = sum((i - xm) * (y[i] - ym) for i in range(n))
    slope = sxy / sxx
    ss_tot = sum((v - ym) ** 2 for v in y)
    ss_res = sum((y[i] - (ym + slope * (i - xm))) ** 2 for i in range(n))
    return slope, (1 - ss_res / ss_tot) if ss_tot > 0 else 0.0


def acf1(r):
    if len(r) < 10:
        return NAN
    m = mean(r)
    den = sum((v - m) ** 2 for v in r)
    return sum((r[i] - m) * (r[i - 1] - m) for i in range(1, len(r))) / den if den > 0 else NAN


def variance_ratio(r, k=5):
    if len(r) < 8 * k:
        return NAN
    v1 = stdev(r) ** 2
    rk = [sum(r[i:i + k]) for i in range(len(r) - k + 1)]
    return stdev(rk) ** 2 / (k * v1) if v1 > 0 else NAN


def drawdown(closes):
    peak, peak_i, mdd, cur_peak_i = closes[0], 0, 0.0, 0
    for i, c in enumerate(closes):
        if c > peak:
            peak, peak_i = c, i
        dd = c / peak - 1
        if dd < mdd:
            mdd = dd
    return mdd, closes[-1] / peak - 1, len(closes) - 1 - peak_i


def ewma_states(r, lam=0.94):
    """states[k] = EWMA variance forecast after processing the first k returns (states[0] = seed)."""
    seed_part = r[:30]
    v = stdev(seed_part) ** 2 if len(seed_part) >= 5 else (r[0] ** 2 if r else 0.0)
    states = [v]
    for x in r:
        v = lam * v + (1 - lam) * x * x
        states.append(v)
    return states


def sigma_estimate(states, r, i):
    """The one volatility estimator used everywhere (forecast and backtest): half EWMA, half 60-step std."""
    window = r[max(0, i - 60):i]
    s60 = stdev(window) if len(window) >= 10 else NAN
    se = math.sqrt(max(states[i], 0.0))
    return se if isnan(s60) else 0.5 * se + 0.5 * s60


def backtest(closes, r, H):
    states = ewma_states(r)
    n = len(closes)
    z0, z1, e_naive, e_drift, hits, hit_n = [], [], [], [], 0, 0
    start = 40
    for i in range(start, n - H):
        sig = sigma_estimate(states, r, i)
        if isnan(sig) or sig <= 0:
            continue
        x = math.log(closes[i + H] / closes[i])
        w = r[max(0, i - 90):i]
        mu = 0.25 * mean(w) if w else 0.0
        z0.append(x / (sig * math.sqrt(H)))
        z1.append((x - mu * H) / (sig * math.sqrt(H)))
        e_naive.append(abs(x))
        e_drift.append(abs(x - mu * H))
        if abs(mu) > 1e-12:
            hit_n += 1
            hits += 1 if (x > 0) == (mu > 0) else 0
    return {
        "n": len(z0), "z0": z0, "z1": z1,
        "mae_naive": mean(e_naive), "mae_drift": mean(e_drift),
        "dir_hit": (hits / hit_n) if hit_n else NAN,
    }


def coverage(z, k):
    return sum(1 for v in z if abs(v) <= k) / len(z) if z else NAN


Z90, Z50 = 1.6448536, 0.6744898
Z_Q = {"p5": -Z90, "p25": -Z50, "p50": 0.0, "p75": Z50, "p95": Z90}



# ----------------------------------------------------------------------------------------------
# anomalies and concentrated-liquidity (Uniswap v3 style) range simulation
# ----------------------------------------------------------------------------------------------
def mad_z(x):
    """Robust z-scores: distance from the median in units of 1.4826 * MAD (immune to the outliers it hunts)."""
    med = quantile(sorted(x), 0.5)
    mad = quantile(sorted(abs(v - med) for v in x), 0.5) * 1.4826
    if mad <= 0:
        return [0.0] * len(x), med
    return [(v - med) / mad for v in x], med


def anomaly_scan(bars, r, bpd, accel):
    n = len(r)
    zr, _ = mad_z(r)
    zv, medv = mad_z([math.log(b[5] + 1.0) for b in bars[1:]])
    med_vol = math.exp(medv) - 1.0
    recent = max(10, min(n, int(14 * bpd)))
    div_win = max(5, int(7 * bpd))
    n_r = n_v = 0
    div = False
    events = []
    for i in range(n - recent, n):
        big_r, big_v = abs(zr[i]) > 4, zv[i] > 3.5
        n_r += 1 if big_r else 0
        n_v += 1 if big_v else 0
        if i >= n - div_win and abs(zr[i]) > 3 and zv[i] < 0:
            div = True
        if big_r or big_v:
            b = bars[i + 1]
            events.append((max(abs(zr[i]), zv[i]), b[0], math.exp(r[i]) - 1, b[5] / med_vol if med_vol > 0 else NAN, zr[i], zv[i]))
    events.sort(reverse=True)
    a1 = min(1.0, (n_r / float(recent)) / 0.10)
    a2 = min(1.0, (n_v / float(recent)) / 0.10)
    a3 = 1.0 if div else 0.0
    a4 = 0.0 if isnan(accel) else min(1.0, max(0.0, accel - 3.0) / 7.0)
    score = 100.0 * (0.35 * a1 + 0.30 * a2 + 0.20 * a3 + 0.15 * a4)
    label = "CALM" if score < 25 else ("ELEVATED" if score < 50 else "ABNORMAL")
    return {"score": score, "label": label, "n_r": n_r, "n_v": n_v, "recent": recent, "div": div,
            "accel": accel, "events": events[:5], "n_total_r": sum(1 for z in zr if abs(z) > 4)}


def v3_efficiency(pa, pb):
    """How much more fee a dollar earns in range [pa, pb] than in a full-range position (at the geometric centre)."""
    return 1.0 / (1.0 - (pa / pb) ** 0.25)


def v3_value(p, p0, pa, pb):
    """USD value of a v3 position worth 1.0 at price p0, now at price p; and the value of just holding the starting tokens."""
    sa, sb, s0 = math.sqrt(pa), math.sqrt(pb), math.sqrt(p0)
    liq = 1.0 / ((1.0 / s0 - 1.0 / sb) * p0 + (s0 - sa))
    x0, y0 = liq * (1.0 / s0 - 1.0 / sb), liq * (s0 - sa)
    sp = min(max(math.sqrt(p), sa), sb)
    return (liq * (1.0 / sp - 1.0 / sb)) * p + liq * (sp - sa), x0 * p + y0


def lp_simulation(p0, H, mu, sig, resid, paths, sig_h, a_step, ref_width, seed=11):
    mults = [0.5, 1.0, 1.5, 2.0, 3.0]
    ref_eff = v3_efficiency(p0 * (1 - ref_width), p0 * (1 + ref_width))
    cands = []
    for m in mults:
        w = m * sig_h
        pa, pb = p0 * math.exp(-w), p0 * math.exp(w)
        cands.append({"m": m, "pa": pa, "pb": pb, "width": math.exp(w) - 1, "mult": clamp(v3_efficiency(pa, pb) / ref_eff, 0.05, 25.0),
                      "stay": 0, "inr": [], "end_in": 0, "fees": [], "il": [], "net": [], "tot": []})
    rnd = random.Random(seed)
    for _ in range(paths):
        prices = [p0 * math.exp(c) for c in itertools.accumulate(mu + sig * e for e in rnd.choices(resid, k=H))]
        for cd in cands:
            inr = sum(1 for p in prices if cd["pa"] <= p <= cd["pb"])
            val, hodl = v3_value(prices[-1], p0, cd["pa"], cd["pb"])
            fees = a_step * cd["mult"] * inr
            cd["stay"] += 1 if inr == H else 0
            cd["end_in"] += 1 if cd["pa"] <= prices[-1] <= cd["pb"] else 0
            cd["inr"].append(inr / float(H))
            cd["fees"].append(fees)
            cd["il"].append(val - hodl)
            cd["net"].append(val - hodl + fees)
            cd["tot"].append(val - 1.0 + fees)
    for cd in cands:
        net, tot = sorted(cd["net"]), sorted(cd["tot"])
        cd.update({
            "p_stay": cd["stay"] / float(paths), "p_end": cd["end_in"] / float(paths), "time_in": mean(cd["inr"]),
            "e_fees": mean(cd["fees"]), "e_il": mean(cd["il"]), "e_net": mean(cd["net"]), "p5_net": quantile(net, 0.05),
            "p_net_pos": sum(1 for v in cd["net"] if v > 0) / float(paths), "e_tot": mean(cd["tot"]), "p5_tot": quantile(tot, 0.05),
        })
        cd["score"] = cd["e_net"] + 0.5 * cd["p5_net"]
    best = max(cands, key=lambda c: c["score"])
    return cands, best, ref_eff

# ----------------------------------------------------------------------------------------------
# the analysis
# ----------------------------------------------------------------------------------------------
NOTE_HINT = "Give the path create_note printed (for example Research/DeFi/Reports/<title>.md); the bare title works too."


def analyze(args):
    note_path = None
    if args.note:
        note_path = resolve_note(args.note)
        if note_path is None:
            print("ERROR: note not found: %s. %s Nothing was fetched; run the same command again with the right --note." % (args.note, NOTE_HINT))
            sys.exit(2)
    check_network(args.network)
    h_seconds, hz = parse_horizon(args.horizon)
    info = load_pool(args.network, args.pool)
    side, sym, snap_price, why = pick_token(info, args.token)
    warnings = []

    tf = args.tf
    if tf == "auto":
        tf = "hour" if h_seconds <= 2 * 86400 else "day"
    step = 3600 if tf == "hour" else 86400
    bpd = 86400.0 / step
    bars, pages, fnotes = fetch_ohlcv(args.network, args.pool, tf, 1, side, args.max_pages)
    warnings += fnotes
    if tf == "day" and args.tf == "auto" and len(bars) < 45:
        hb, hp, hn = fetch_ohlcv(args.network, args.pool, "hour", 1, side, args.max_pages)
        if len(hb) >= 100:
            warnings.append("Only %d daily candles (young or thin pool) - switched to hourly candles (%d)." % (len(bars), len(hb)))
            bars, pages, tf, step, bpd = hb, hp, "hour", 3600, 24.0
            warnings += hn
    n = len(bars)
    if n < 20:
        print("ERROR: INSUFFICIENT_HISTORY - only %d candles (need at least 20). The pool is too new or too thin to forecast." % n)
        sys.exit(3)

    H = max(1, int(round(h_seconds / step)))
    closes = [b[4] for b in bars]
    r = log_returns(closes)
    p0 = closes[-1]
    first_ts, last_ts = bars[0][0], bars[-1][0]
    expected = (last_ts - first_ts) / step + 1
    gap_ratio = max(0.0, 1.0 - n / expected)
    if gap_ratio > 0.10:
        warnings.append("%.0f%% of the expected candles are missing (no trades in those periods) - volatility may be understated." % (gap_ratio * 100))
    if snap_price and abs(p0 / snap_price - 1) > 0.10:
        warnings.append("Last candle close %s differs >10%% from the snapshot price %s - check the forecast token side." % (fmt_price(p0), fmt_price(snap_price)))
    if H > n / 2:
        warnings.append("Horizon (%d bars) is longer than half of the history (%d bars) - treat the forecast as very rough." % (H, n))
    if info["base_stable"] and info["quote_stable"]:
        warnings.append("Both tokens look like stablecoins - the price is a peg ratio; the forecast is only a depeg-risk view.")

    # --- basic statistics -----------------------------------------------------------------
    states = ewma_states(r)
    sig_ewma = math.sqrt(states[-1])
    sig_full = stdev(r)
    sig_60 = stdev(r[-60:])
    sig_park30 = parkinson(bars[-30:])
    sig_est = sigma_estimate(states, r, len(r))
    skew, kurt = moments(r)
    bars_per_year = 365.0 * bpd
    ann_vol = sig_est * math.sqrt(bars_per_year)
    a14 = atr(bars, 14)
    rsi14 = rsi(closes, 14)
    ema20 = ema(closes, 20)
    ema50 = ema(closes, 50) if n >= 50 else NAN
    sma20 = mean(closes[-20:])
    sd20 = math.sqrt(sum((c - sma20) ** 2 for c in closes[-20:]) / 20)
    bb_lo, bb_hi = sma20 - 2 * sd20, sma20 + 2 * sd20
    pct_b = (p0 - bb_lo) / (bb_hi - bb_lo) if bb_hi > bb_lo else NAN
    bandwidth = (bb_hi - bb_lo) / sma20 if sma20 else NAN
    m_reg = min(n, int(90 * bpd))
    slope, r2 = linreg([math.log(c) for c in closes[-m_reg:]])
    slope_day = (math.exp(slope * bpd) - 1) if not isnan(slope) else NAN
    mdd, cur_dd, since_peak = drawdown(closes)
    srt = sorted(r)
    var95 = quantile(srt, 0.05)
    cvar95 = mean([v for v in srt if v <= var95]) if srt else NAN
    best_bar, worst_bar = max(r), min(r)
    ac1 = acf1(r)
    vr5 = variance_ratio(r, 5)

    def ret_over(bars_back):
        return closes[-1] / closes[-1 - bars_back] - 1 if n > bars_back else NAN

    ret1d, ret7d, ret30d, ret90d = ret_over(int(1 * bpd)), ret_over(int(7 * bpd)), ret_over(int(30 * bpd)), ret_over(int(90 * bpd))
    roll = [stdev(r[i - 20:i]) for i in range(20, len(r) + 1)]
    vol_rank = (sum(1 for v in roll if v <= roll[-1]) / len(roll)) if roll else NAN

    vols = [b[5] for b in bars]

    def vol_per_day(days):
        k = int(days * bpd)
        return sum(vols[-k:]) / (len(vols[-k:]) / bpd) if len(vols) >= k and k > 0 else NAN

    v7, v30, v90, vall = vol_per_day(7), vol_per_day(30), vol_per_day(90), (sum(vols) / (n / bpd))
    vol_trend = v7 / v30 if (not isnan(v7) and not isnan(v30) and v30 > 0) else NAN

    # --- backtest (walk-forward, no look-ahead) -------------------------------------------
    bt = backtest(closes, r, H)
    use_drift = False
    k_cal = 1.0
    bt_note = ""
    if bt["n"] >= 30:
        use_drift = bt["mae_drift"] < 0.98 * bt["mae_naive"]
        zs = bt["z1"] if use_drift else bt["z0"]
        k_cal = clamp(quantile(sorted(abs(v) for v in zs), 0.90) / Z90, 0.85, 1.6)
    else:
        bt_note = "too few non-overlapping-ish origins (%d) - no calibration applied, drift off" % bt["n"]
    sig_use = sig_est * k_cal
    mu = 0.0
    if use_drift:
        w = r[-int(90 * bpd):]
        mu = clamp(0.25 * mean(w), -0.5 * sig_use, 0.5 * sig_use)

    # --- Monte-Carlo bootstrap ------------------------------------------------------------
    resid = [(v - mean(r)) / sig_full for v in r] if sig_full and not isnan(sig_full) and sig_full > 0 else [0.0]
    paths = 4000 if H <= 120 else (2000 if H <= 400 else 1000)
    marks = {1, H, max(1, int(round(H / 4))), max(1, int(round(H / 2))), max(1, int(round(3 * H / 4)))}
    m_pts = 20
    g = H / float(m_pts) if H > m_pts else 1.0
    steps_pts = int(math.ceil(H / g))
    for j in range(1, steps_pts + 1):
        marks.add(min(H, int(round(g * j))))
    marks = sorted(marks)
    rnd = random.Random(7)
    store = {t: [] for t in marks}
    for _ in range(paths):
        cum = list(itertools.accumulate(mu + sig_use * e for e in rnd.choices(resid, k=H)))
        for t in marks:
            store[t].append(cum[t - 1])
    quant = {}
    for t in marks:
        arr = sorted(store[t])
        quant[t] = {key: p0 * math.exp(quantile(arr, p)) for key, p in (("p5", .05), ("p25", .25), ("p50", .5), ("p75", .75), ("p95", .95))}
    final = sorted(store[H])
    p_up = sum(1 for v in final if v > 0) / len(final)
    h_days = h_seconds / 86400.0
    thr = [0.02, 0.05, 0.10] if h_days < 3 else [0.05, 0.10, 0.20]
    p_below = {t: sum(1 for v in final if math.exp(v) < 1 - t) / len(final) for t in thr}
    p_above = {t: sum(1 for v in final if math.exp(v) > 1 + t) / len(final) for t in thr}
    an = {key: p0 * math.exp(mu * H + z * sig_use * math.sqrt(H)) for key, z in Z_Q.items()}

    # --- pool state -------------------------------------------------------------------------
    unit = "d" if tf == "day" else "h"
    tvl = info["tvl"]
    fee = (info["fee_pct"] or 0.0) / 100.0
    vol24 = fnum(info["volume"].get("h24"))
    turnover = vol24 / tvl if (vol24 is not None and tvl) else NAN

    def apr(vpd):
        return vpd * fee / tvl * 365 if (tvl and not isnan(vpd) and fee) else NAN

    apr24, apr7, apr30, apr90 = apr(vol24 if vol24 is not None else NAN), apr(v7), apr(v30), apr(v90)
    sig_h = sig_use * math.sqrt(H)
    il_h = sig_h ** 2 / 8.0
    fee_h = (apr30 if not isnan(apr30) else apr24) * h_days / 365.0 if not isnan(apr30 if not isnan(apr30) else apr24) else NAN
    buy24, sell24 = fnum(info["buy_volume"].get("h24")), fnum(info["sell_volume"].get("h24"))
    buy_share = buy24 / (buy24 + sell24) if (buy24 is not None and sell24 is not None and buy24 + sell24 > 0) else NAN
    tx24 = info["tx"].get("h24") or {}
    buys, sells, buyers, sellers = tx24.get("buys"), tx24.get("sells"), tx24.get("buyers"), tx24.get("sellers")
    tx_buy_share = buys / (buys + sells) if (buys is not None and sells is not None and buys + sells > 0) else NAN
    uniq = buyers / buys if (buyers is not None and buys) else NAN
    liq_total = (info["base_liq"] or 0) + (info["quote_liq"] or 0)
    base_liq_share = info["base_liq"] / liq_total if liq_total > 0 and info["base_liq"] is not None else NAN
    age_days = NAN
    if info["created_at"]:
        try:
            created = datetime.strptime(info["created_at"], "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
            age_days = (datetime.now(timezone.utc) - created).total_seconds() / 86400.0
        except ValueError:
            pass

    score_up = (1 if p0 > ema20 else 0) + (1 if (not isnan(ema50) and p0 > ema50) else 0) + (1 if (not isnan(slope) and slope > 0) else 0)
    trend = {3: "UPTREND", 0: "DOWNTREND"}.get(score_up, "SIDEWAYS / MIXED")
    strength = "strong" if (not isnan(r2) and r2 >= 0.6) else ("moderate" if (not isnan(r2) and r2 >= 0.3) else "weak")
    vol_label = "HIGH" if vol_rank >= 0.75 else ("LOW" if vol_rank <= 0.25 else "NORMAL")
    act_label = "RISING" if (not isnan(vol_trend) and vol_trend > 1.3) else ("FALLING" if (not isnan(vol_trend) and vol_trend < 0.7) else "STEADY")
    flags = []
    if not isnan(rsi14) and rsi14 >= 70:
        flags.append("RSI %.0f - overbought" % rsi14)
    if not isnan(rsi14) and rsi14 <= 30:
        flags.append("RSI %.0f - oversold" % rsi14)
    if not isnan(kurt) and kurt > 3:
        flags.append("fat tails (excess kurtosis %.1f) - big moves are more likely than a bell curve says" % kurt)
    if not isnan(turnover) and turnover < 0.05:
        flags.append("thin trading: 24h volume is only %s of TVL" % pct(turnover, 1))
    if not isnan(turnover) and turnover > 3:
        flags.append("very hot trading: 24h volume is %.1fx TVL" % turnover)
    if not isnan(age_days) and age_days < 14:
        flags.append("pool is only %.0f days old" % age_days)
    if tvl is not None and tvl < 100000:
        flags.append("TVL below $100K - easy to move, high slippage")
    if not isnan(base_liq_share) and (base_liq_share < 0.2 or base_liq_share > 0.8):
        flags.append("liquidity is one-sided (%.0f%% base token)" % (base_liq_share * 100))
    if not isnan(cur_dd) and cur_dd < -0.3:
        flags.append("price is %.0f%% below its peak in this window" % (cur_dd * -100))


    # --- anomalies, range strategy, verdict -------------------------------------------------------
    v24 = vol24 if vol24 is not None else NAN
    v1h = fnum(info["volume"].get("h1"))
    accel = (v1h / (v24 / 24.0)) if (v1h is not None and not isnan(v24) and v24 > 0) else NAN
    anom = anomaly_scan(bars, r, bpd, accel)

    a_base = apr30 if not isnan(apr30) else apr24
    lp_ok = (info["base_stable"] != info["quote_stable"]) and not isnan(a_base) and a_base > 0
    lp_skip = ""
    cands, best, ref_eff = [], None, NAN
    if not lp_ok:
        lp_skip = ("range analysis needs exactly one stablecoin side (the price must be quoted in a stable token)" if info["base_stable"] == info["quote_stable"]
                   else "no TVL / volume data to estimate fees")
    else:
        a_step = a_base / bars_per_year
        cands, best, ref_eff = lp_simulation(p0, H, mu, sig_use, resid, 1500 if H <= 120 else 800, sig_h, a_step, args.ref_width)

    score_rows = []

    def band(value, table):
        for limit, points in table:
            if value >= limit:
                return points
        return 0

    score_rows.append(("Liquidity depth (TVL)", band(tvl if tvl is not None else 0, [(2e7, 15), (5e6, 12), (1e6, 9), (2.5e5, 5), (5e4, 2)]), 15))
    t30 = (v30 / tvl) if (tvl and not isnan(v30)) else NAN
    act_pts = 2 if isnan(t30) else (15 if 0.2 <= t30 <= 5 else (10 if 5 < t30 <= 15 else (8 if 0.05 <= t30 < 0.2 else 2)))
    score_rows.append(("Trading activity (30d volume / TVL = %s)" % f2(t30, 2), act_pts, 15))
    score_rows.append(("Fee yield (30d fee APR %s)" % pct(a_base, 1), 0 if isnan(a_base) else band(a_base, [(0.20, 15), (0.10, 12), (0.05, 8), (0.02, 4)]), 15))
    if lp_ok:
        eco = int(round(25 * clamp((best["p_net_pos"] - 0.3) / 0.4, 0, 1))) if best["e_net"] > 0 else 0
        score_rows.append(("Best range beats just holding (P=%s, mean %s)" % (pct(best["p_net_pos"], 0), spct(best["e_net"], 2)), eco, 25))
    score_rows.append(("Calm market (anomaly score %.0f)" % anom["score"], int(round(15 * (1 - anom["score"] / 100.0))), 15))
    score_rows.append(("Pool history (%s days old)" % f2(age_days, 0), 0 if isnan(age_days) else band(age_days, [(180, 10), (60, 7), (14, 4)]), 10))
    score_rows.append(("Volatility regime %s" % vol_label, 1 if vol_label == "HIGH" else 5, 5))
    got = sum(p_[1] for p_ in score_rows)
    top = sum(p_[2] for p_ in score_rows)
    inv_score = int(round(100.0 * got / top))
    verdict = "GOOD" if inv_score >= 70 else ("OK_WITH_CAUTION" if inv_score >= 50 else ("WEAK" if inv_score >= 35 else "AVOID"))
    beats_hold = bool(best) and best["e_net"] > 0
    cap_note = ""
    if lp_ok and not beats_hold:
        order = ["AVOID", "WEAK", "OK_WITH_CAUTION", "GOOD"]
        cap = "OK_WITH_CAUTION" if best["e_net"] > -0.003 else "WEAK"
        if order.index(verdict) > order.index(cap):
            verdict = cap
            cap_note = "capped: in every simulated range the expected fees fall short of impermanent loss versus simply holding"
    if not lp_ok and verdict == "GOOD":
        verdict = "OK_WITH_CAUTION"
        cap_note = "capped: the range economics (fees vs impermanent loss) could not be tested for this pool"
    best_label = "BEST" if beats_hold else "LEAST BAD"
    best_txt = ("%s - %s (+-%.1f%%)" % (fmt_price(best["pa"]), fmt_price(best["pb"]), best["width"] * 100)) if best else "n/a"

    # --- render -------------------------------------------------------------------------------
    L = []
    add = L.append
    drift_txt = ("on (shrunk momentum %s per %s)" % (spct(mu), unit)) if use_drift else "off (backtest shows no edge or too little data)"
    add("## TL;DR")
    add("")
    add("- **%s / %s** on **%s**, forecast token **%s** (%s)." % (info["base_symbol"], info["quote_symbol"], args.network, sym, why))
    add("- Price now **%s**; in **%s** the **median is %s**, the **90%% range is %s - %s**, the 50%% range %s - %s." % (
        fmt_price(p0), hz, fmt_price(quant[H]["p50"]), fmt_price(quant[H]["p5"]), fmt_price(quant[H]["p95"]),
        fmt_price(quant[H]["p25"]), fmt_price(quant[H]["p75"])))
    add("- Chance it is higher than now at the horizon: **%s** (a coin flip is 50%%; a number near 50%% means no directional edge)." % pct(p_up, 0))
    add("- State: trend **%s** (%s), volatility **%s**, activity **%s**." % (trend, strength, vol_label, act_label))
    add("- **Verdict for a liquidity provider: %s (score %d/100)**; anomaly scan **%s**; best range for %s: **%s**%s." % (
        verdict, inv_score, anom["label"], hz, best_txt,
        (" (P stays in range the whole time %s, expected net vs holding %s%s)" % (pct(best["p_stay"], 0), spct(best["e_net"], 2), "" if beats_hold else " - LP is expected to lose to simply holding")) if best else ""))
    add("- Candles used: **%d %s candles** (%s -> %s UTC)." % (n, tf, utc(first_ts), utc(last_ts)))
    add("")
    add("## Pool snapshot (now)")
    add("")
    add("| Item | Value |")
    add("|---|---|")
    add("| Pool | %s (`%s`) |" % (info["name"], info["pool_address"]))
    add("| DEX / fee | %s / %s |" % (info["dex_name"], ("%s%%" % info["fee_pct"]) if info["fee_pct"] is not None else "n/a"))
    add("| Created | %s (%s days old) |" % (info["created_at"] or "n/a", f2(age_days, 0)))
    add("| TVL (reserve) | %s |" % fmt_usd(tvl))
    add("| Volume 1h / 6h / 24h | %s / %s / %s |" % (fmt_usd(fnum(info["volume"].get("h1"))), fmt_usd(fnum(info["volume"].get("h6"))), fmt_usd(vol24)))
    add("| 24h turnover (volume / TVL) | %s |" % f2(turnover, 2))
    add("| %s price | %s |" % (info["base_symbol"], fmt_price(info["base_price"]) if info["base_price"] is not None else "n/a"))
    add("| %s price | %s |" % (info["quote_symbol"], fmt_price(info["quote_price"]) if info["quote_price"] is not None else "n/a"))
    add("| Price change 1h / 6h / 24h | %s / %s / %s |" % tuple(
        ("%s%%" % info["price_change"].get(k)) if info["price_change"].get(k) is not None else "n/a" for k in ("h1", "h6", "h24")))
    add("| 24h buy volume share | %s |" % pct(buy_share, 1))
    add("| 24h buys / sells (tx) | %s / %s (buy share %s) |" % (buys, sells, pct(tx_buy_share, 1)))
    add("| 24h buyers / sellers (unique) | %s / %s (buyers per buy %s; low = router / bot driven) |" % (buyers, sellers, f2(uniq, 2)))
    add("| Liquidity split %s / %s | %s / %s |" % (info["base_symbol"], info["quote_symbol"], fmt_usd(info["base_liq"]) if info["base_liq"] is not None else "n/a", fmt_usd(info["quote_liq"]) if info["quote_liq"] is not None else "n/a"))
    add("| FDV / market cap | %s / %s |" % (fmt_usd(info["fdv"]) if info["fdv"] is not None else "n/a", fmt_usd(info["mcap"]) if info["mcap"] is not None else "n/a"))
    add("")
    add("## Statistics from the candle history (%s %s candles)" % (n, tf))
    add("")
    add("| Measure | Value | How to read it |")
    add("|---|---|---|")
    add("| Returns 1d / 7d / 30d / 90d | %s / %s / %s / %s | simple price change |" % (spct(ret1d), spct(ret7d), spct(ret30d), spct(ret90d)))
    add("| Volatility per %s (forecast estimator) | %s | blend of EWMA(0.94) and 60-bar std of log returns |" % (unit, pct(sig_est)))
    add("| EWMA / 60-bar / full-sample sigma | %s / %s / %s | recent vs long-run volatility |" % (pct(sig_ewma), pct(sig_60), pct(sig_full)))
    add("| Parkinson sigma (last 30 bars) | %s | range-based volatility (uses high/low) |" % pct(sig_park30))
    add("| Annualized volatility | %s | sigma x sqrt(bars per year) |" % pct(ann_vol, 1))
    add("| ATR(14) | %s (%s of price) | average true range |" % (fmt_price(a14), pct(a14 / p0 if not isnan(a14) else NAN)))
    add("| Volatility percentile | %s | today vs all rolling-20 windows; %s |" % (pct(vol_rank, 0), vol_label))
    add("| RSI(14) | %s | >70 overbought, <30 oversold |" % f2(rsi14, 1))
    add("| EMA20 / EMA50 | %s / %s | price above both = uptrend |" % (fmt_price(ema20), fmt_price(ema50) if not isnan(ema50) else "n/a"))
    add("| Bollinger(20,2) %%B / width | %s / %s | %%B>1 above band, <0 below |" % (f2(pct_b, 2), pct(bandwidth, 1)))
    add("| Trend slope (log-regression, last %d bars) | %s per day, R2 %s | R2 near 1 = clean trend |" % (m_reg, spct(slope_day), f2(r2, 2)))
    add("| Max drawdown / current drawdown | %s / %s | %d %s since the peak |" % (pct(mdd, 1), pct(cur_dd, 1), since_peak, unit))
    add("| 1-bar VaR95 / CVaR95 | %s / %s | worst 5%% of bars (log return) |" % (pct(var95), pct(cvar95)))
    add("| Best / worst bar | %s / %s | single-bar log return |" % (spct(best_bar), spct(worst_bar)))
    add("| Skew / excess kurtosis | %s / %s | kurtosis >3 = fat tails |" % (f2(skew, 2), f2(kurt, 2)))
    add("| Autocorrelation lag-1 / variance ratio(5) | %s / %s | >0 and >1 = momentum, <0 and <1 = mean reversion |" % (f2(ac1, 2), f2(vr5, 2)))
    add("| Avg volume per day 7d / 30d / 90d / all | %s / %s / %s / %s | 7d vs 30d = %s (%s) |" % (fmt_usd(v7), fmt_usd(v30), fmt_usd(v90), fmt_usd(vall), f2(vol_trend, 2), act_label))
    add("")
    add("## Pool state")
    add("")
    add("- **Trend:** %s (%s; price vs EMA20/EMA50 and regression slope)." % (trend, strength))
    add("- **Volatility regime:** %s (today is at percentile %s of this pool's own history)." % (vol_label, pct(vol_rank, 0)))
    add("- **Activity:** %s (7-day volume %s the 30-day average)." % (act_label, "x" + f2(vol_trend, 2) + " of"))
    add("- **Buy / sell pressure (24h):** buy volume share %s, buy tx share %s." % (pct(buy_share, 1), pct(tx_buy_share, 1)))
    if flags:
        for fl in flags:
            add("- **Flag:** %s." % fl)
    else:
        add("- **Flags:** none raised.")
    add("")
    add("## Anomaly scan")
    add("")
    add("- **Anomaly score: %.0f / 100 - %s** (0-24 calm, 25-49 elevated, 50+ abnormal)." % (anom["score"], anom["label"]))
    add("- Last %d bars: **%d** price-move outliers (robust z > 4), **%d** volume spikes (robust z > 3.5); whole history: %d price-move outliers." % (anom["recent"], anom["n_r"], anom["n_v"], anom["n_total_r"]))
    add("- Price moves on thin volume in the last 7 days (manipulation / thin-liquidity sign): **%s**." % ("YES" if anom["div"] else "no"))
    add("- Volume surge now (last hour vs 24h average): **x%s**." % f2(anom["accel"], 1))
    if anom["events"]:
        add("")
        add("| Bar (UTC) | Price move | Volume vs normal | Move z | Volume z |")
        add("|---|---|---|---|---|")
        for ev in anom["events"]:
            add("| %s | %s | x%s | %s | %s |" % (utc(ev[1]), spct(ev[2]), f2(ev[3], 1), f2(ev[4], 1), f2(ev[5], 1)))
    add("")
    L.append("@@ PART 2 @@")
    add("## LP economics (rough)")
    add("")
    add("| Item | Value |")
    add("|---|---|")
    add("| Fee APR from 24h / 7d / 30d / 90d volume | %s / %s / %s / %s |" % (pct(apr24, 1), pct(apr7, 1), pct(apr30, 1), pct(apr90, 1)))
    add("| Expected fee yield over %s | %s |" % (hz, pct(fee_h, 2)))
    add("| Expected impermanent loss over %s (full-range 50/50 approx. sigma_H^2/8) | %s |" % (hz, pct(il_h, 2)))
    add("| Fees minus IL | %s |" % spct(fee_h - il_h if not isnan(fee_h) else NAN))
    add("")
    add("Fee APR assumes today's TVL stayed constant. A concentrated (v3) position earns more fees but suffers a larger IL than this full-range estimate, and drops out of range if the price leaves it.")
    add("")
    add("## Forecast - %s over %s" % (sym, hz))
    add("")
    add("Method: %d-path bootstrap of this pool's own standardized returns, volatility %s per %s (= estimator %s x calibration %.2f), drift %s." % (
        paths, pct(sig_use), unit, pct(sig_est), k_cal, drift_txt))
    add("")
    add("| Step (%s ahead) | p5 | p25 | **median** | p75 | p95 |" % unit)
    add("|---|---|---|---|---|---|")
    table_marks = sorted({1, max(1, int(round(H / 4))), max(1, int(round(H / 2))), max(1, int(round(3 * H / 4))), H})
    for t in table_marks:
        qt = quant[t]
        add("| +%d%s | %s | %s | **%s** | %s | %s |" % (t, unit, fmt_price(qt["p5"]), fmt_price(qt["p25"]), fmt_price(qt["p50"]), fmt_price(qt["p75"]), fmt_price(qt["p95"])))
    add("")
    add("Normal-distribution cross-check at +%d%s: p5 %s, median %s, p95 %s." % (H, unit, fmt_price(an["p5"]), fmt_price(an["p50"]), fmt_price(an["p95"])))
    add("")
    add("| Event at +%d%s | Probability |" % (H, unit))
    add("|---|---|")
    add("| Higher than now | %s |" % pct(p_up, 1))
    for t in thr:
        add("| Down more than %d%% | %s |" % (round(t * 100), pct(p_below[t], 1)))
    for t in thr:
        add("| Up more than %d%% | %s |" % (round(t * 100), pct(p_above[t], 1)))
    add("")

    # chart: history tail + forecast fan on one numeric x-axis (0 = last candle)
    tail = min(n - 1, max(20, H), 180)
    gg = g if H > m_pts else 1.0
    k_hist = int(tail / gg)

    def interp(points, x):
        xs = sorted(points)
        if x <= xs[0]:
            return points[xs[0]]
        for a_, b_ in zip(xs, xs[1:]):
            if a_ <= x <= b_:
                f = (x - a_) / float(b_ - a_)
                return points[a_] * (1 - f) + points[b_] * f
        return points[xs[-1]]

    def hist_at(back):
        pos = (n - 1) - back
        lo = int(math.floor(pos))
        hi = min(lo + 1, n - 1)
        f = pos - lo
        return closes[lo] * (1 - f) + closes[hi] * f

    series = {key: [] for key in ("p95", "p75", "p50", "p25", "p5")}
    for kk in range(k_hist, 0, -1):
        v = hist_at(kk * gg)
        for key in series:
            series[key].append(v)
    for key in series:
        series[key].append(p0)
    for key in series:
        pts = {0: p0}
        pts.update({t: quant[t][key] for t in marks})
        for j in range(1, int(math.ceil(H / gg)) + 1):
            series[key].append(interp(pts, min(H, gg * j)))
    allv = [v for s in series.values() for v in s]
    lo_y, hi_y = min(allv), max(allv)
    pad = (hi_y - lo_y) * 0.04 or hi_y * 0.01
    ymin, ymax = float("%.3g" % (lo_y - pad)), float("%.3g" % (hi_y + pad))
    if ymin >= lo_y:
        ymin = lo_y - pad
    if ymax <= hi_y:
        ymax = hi_y + pad
    xmin = -k_hist * gg
    # ASCII fan chart: the same data drawn with characters, so it shows in any viewer (terminal chat, plain text), not only in Obsidian
    cols_total = 66
    hist_cols = int(clamp(round(cols_total * tail / float(tail + H)), 12, cols_total - 12))
    fc_cols = cols_total - hist_cols
    rows = 17
    qpts = {key: dict([(0, p0)] + [(t, quant[t][key]) for t in marks]) for key in ("p5", "p25", "p50", "p75", "p95")}
    cols = []
    for c in range(hist_cols):  # the last history column is "now"
        cols.append(("h", hist_at((hist_cols - 1 - c) * tail / float(max(1, hist_cols - 1)))))
    for c in range(1, fc_cols + 1):
        t = H * c / float(fc_cols)
        cols.append(("f", dict((k, interp(qpts[k], t)) for k in qpts)))
    vals = [v for kind, v in cols if kind == "h"] + [v["p5"] for kind, v in cols if kind == "f"] + [v["p95"] for kind, v in cols if kind == "f"]
    a_lo, a_hi = min(vals), max(vals)
    a_pad = (a_hi - a_lo) * 0.03 or a_hi * 0.01
    a_lo, a_hi = a_lo - a_pad, a_hi + a_pad

    def row_of(v):
        return int(clamp(round((v - a_lo) / (a_hi - a_lo) * (rows - 1)), 0, rows - 1))

    grid = [[" "] * cols_total for _ in range(rows)]
    for c, (kind, v) in enumerate(cols):
        if kind == "h":
            grid[row_of(v)][c] = "\u2022"
        else:
            for r in range(row_of(v["p5"]), row_of(v["p95"]) + 1):
                grid[r][c] = "\u2591"
            for r in range(row_of(v["p25"]), row_of(v["p75"]) + 1):
                grid[r][c] = "\u2592"
            grid[row_of(v["p50"])][c] = "\u2501"
    now_c = hist_cols - 1
    for r in range(rows):
        if grid[r][now_c] == " ":
            grid[r][now_c] = "\u2506"
    grid[row_of(p0)][now_c] = "\u25c6"
    labels = {}
    for r in range(rows):
        if r % 4 == 0 or r == rows - 1:
            labels[r] = fmt_num(a_lo + (a_hi - a_lo) * r / (rows - 1))
    lw = max(len(v) for v in labels.values())
    xline = [" "] * cols_total
    for pos, txt in ((0, "-%d%s" % (int(round(tail)), unit)), (max(0, now_c - 1), "now"), (cols_total - len("+%d%s" % (H, unit)), "+%d%s" % (H, unit))):
        for i_, ch_ in enumerate(txt):
            if 0 <= pos + i_ < cols_total:
                xline[pos + i_] = ch_
    add("```text")
    add("%s %s forecast, %s ahead (USD)" % (" " * lw, sym, hz))
    for r in range(rows - 1, -1, -1):
        add("%s \u2524%s" % (labels.get(r, "").rjust(lw), "".join(grid[r])))
    add("%s \u2514%s" % (" " * lw, "\u2500" * cols_total))
    add("%s  %s" % (" " * lw, "".join(xline)))
    add("")
    add("\u2022 history   \u25c6 now   \u2501 median   \u2592 50%% range (p25-p75)   \u2591 90%% range (p5-p95)" % ())
    add("```")
    add("")
    add("```mermaid")
    add("xychart-beta")
    add('    title "%s forecast %s (USD) - left of 0 = history, right = forecast"' % (sym, hz))
    add('    x-axis "%s from the last candle" %s --> %s' % ("days" if tf == "day" else "hours", ("%.4g" % xmin), ("%.4g" % H)))
    add('    y-axis "USD" %s --> %s' % ("%.5g" % ymin, "%.5g" % ymax))
    for key in ("p95", "p75", "p50", "p25", "p5"):
        add("    line [%s]" % ", ".join("%.5g" % v for v in series[key]))
    add("```")
    add("")
    add("Obsidian chart (renders only in Obsidian) - lines from top to bottom: p95, p75, **median**, p25, p5. Where all five coincide it is the real price history; from 0 onward they fan out into the forecast.")
    add("")
    L.append("@@ PART 3 @@")
    add("## Concentrated-liquidity range strategy (Uniswap v3 style, %s)" % hz)
    add("")
    if not lp_ok:
        add("Skipped: %s." % lp_skip)
        add("")
    else:
        add("Each row is a symmetric range around today's price %s, sized in multiples of the expected %s move (sigma_H = %s). %d simulated price paths; fees are earned **only while the price is inside the range**." % (
            fmt_price(p0), hz, pct(sig_h), 1500 if H <= 120 else 800))
        add("")
        add("| Range | Price range | P(stays in range whole time) | Avg time in range | Fee boost vs avg LP | Exp. fees | Exp. IL vs holding | **Exp. net vs holding** | p5 net | P(net > 0) | Mean / p5 total value change |")
        add("|---|---|---|---|---|---|---|---|---|---|---|")
        for cd in cands:
            add("| %s+-%.0f%% (%.1f sigma) | %s - %s | %s | %s | x%s | %s | %s | **%s** | %s | %s | %s / %s |" % (
                ("**%s** " % best_label) if cd is best else "", cd["width"] * 100, cd["m"], fmt_price(cd["pa"]), fmt_price(cd["pb"]),
                pct(cd["p_stay"], 0), pct(cd["time_in"], 0), f2(cd["mult"], 1), spct(cd["e_fees"], 2), spct(cd["e_il"], 2),
                spct(cd["e_net"], 2), spct(cd["p5_net"], 2), pct(cd["p_net_pos"], 0), spct(cd["e_tot"], 1), spct(cd["p5_tot"], 1)))
        add("")
        add("- **%s range (highest expected net + half of the p5 downside):** %s for %s. Re-centre when the price gets within ~10%% of an edge; leaving the range means earning no fees and holding 100%% of the weaker side." % (best_label.capitalize(), best_txt, hz))
        add("- Assumptions: fee APR %s (30d volume / today's TVL, fee tier %s%%) is what an *average* liquidity position earns, which is taken to behave like a +-%d%% range (`--ref-width`); a tighter range earns proportionally more per dollar while in range. Volume and TVL stay as they are now. The API does not expose the pool's liquidity map, so real fee income can differ a lot." % (pct(a_base, 1), info["fee_pct"], round(args.ref_width * 100)))
        add("- *Net vs holding* = fees minus impermanent loss compared with simply keeping the starting tokens; *total value change* also includes the price move of %s." % sym)
        add("")
    add("## Investment verdict (screening score, not advice)")
    add("")
    add("**%s - %d / 100**" % (verdict, inv_score))
    add("")
    add("| Factor | Points |")
    add("|---|---|")
    for label_, got_, max_ in score_rows:
        add("| %s | %d / %d |" % (label_, got_, max_))
    add("")
    if lp_ok:
        if cap_note:
            add("- **Verdict %s.**" % cap_note)
        add("- **Reading:** %s" % {
            "GOOD": "healthy depth, fees and calm conditions: providing liquidity in the %s range above looks reasonable for %s." % (best_label, hz),
            "OK_WITH_CAUTION": "acceptable but with weak spots (see the lowest rows); use a wider range, size the position small and re-check often.",
            "WEAK": "the economics or the conditions are poor; fees probably do not pay for the impermanent loss and price risk.",
            "AVOID": "too thin, too young, too abnormal or fees too low: not suitable for providing liquidity now."}[verdict])
    else:
        if cap_note:
            add("- **Verdict %s.**" % cap_note)
        add("- **Reading:** the range model was skipped, so the score covers only the other factors. Reason: %s." % lp_skip)
    add("- **Re-check or leave when:** the price leaves the range or nears an edge; the volatility percentile goes above 85%; the anomaly score reaches 50; TVL falls by a third or more; 24h turnover drops below 0.05.")
    add("- This is a mechanical screen built from public candle data and today's snapshot. It cannot see smart-contract risk, token risk, the liquidity map, MEV or news.")
    add("")
    add("## Backtest - can the bands be trusted?")
    add("")
    if bt["n"] >= 10:
        add("- Walk-forward test on this pool's own history: **%d origins**, each predicting %d %s ahead using only earlier data (windows overlap, so treat as indicative)." % (bt["n"], H, tf))
        add("- 90%% band contained the real outcome **%s** of the time (ideal 90%%); 50%% band **%s** (ideal 50%%)." % (pct(coverage(bt["z0"], Z90), 0), pct(coverage(bt["z0"], Z50), 0)))
        zc = bt["z1"] if use_drift else bt["z0"]
        add("- Calibration factor applied to the volatility: **%.2f** (1.00 = raw bands were right; >1 = they were too narrow). With it the 90%% band would have held **%s** of the time.%s" % (k_cal, pct(coverage(zc, Z90 * k_cal), 0), (" " + bt_note) if bt_note else ""))
        add("- Median-path error vs plain 'price stays flat': drift model %s, flat %s (log units); direction hit rate of the drift sign %s -> drift **%s**." % (f2(bt["mae_drift"], 4), f2(bt["mae_naive"], 4), pct(bt["dir_hit"], 0), "used" if use_drift else "not used"))
    else:
        add("- Not enough history for a walk-forward test at this horizon (only %d origins). The bands are uncalibrated." % bt["n"])
    add("")
    today = datetime.now(timezone.utc).strftime("%Y-%m-%d")
    add("## Sources")
    add("")
    add("- [Pool data](%s/networks/%s/pools/%s) - GeckoTerminal public API: the pool snapshot (TVL, volume, fee, tokens), fetched %s UTC." % (BASE, q(args.network), q(args.pool), today))
    add("- [Candle history](%s/networks/%s/pools/%s/ohlcv/%s?aggregate=1&currency=usd&token=%s) - %d page(s) of %s candles in USD (token side `%s`), %s -> %s UTC, fetched %s UTC." % (
        BASE, q(args.network), q(args.pool), tf, side, pages, tf, side, utc(first_ts), utc(last_ts), today))
    add("- GeckoTerminal API Reference - the endpoints and their limits · Forecast Math Reference - what every number in this report means (both in the skill's `reference/` folder, outside the vault)")
    add("")
    add("## Method and gaps")
    add("")
    add("- Source: GeckoTerminal public API (OHLCV in USD, token side `%s`), %d page(s) fetched; the free tier only serves the last 180 days of history." % (side, pages))
    if warnings:
        for w in warnings:
            add("- WARNING: %s" % w)
    add("- This is a statistical range from past volatility, not a prediction of direction and not financial advice. Sudden news, depegs, hacks or liquidity removal are not in the data.")

    # the report is handed over in 3 small parts, one at a time: a small model copies a few KB reliably, not 11 KB from far back
    parts, cur = [], []
    for line in L:
        if line in ("@@ PART 2 @@", "@@ PART 3 @@"):
            parts.append("\n".join(cur).strip("\n"))
            cur = []
        else:
            cur.append(line)
    parts.append("\n".join(cur).strip("\n"))
    key_numbers = (
        "price_now=%s median=%s p5=%s p95=%s p_up=%.3f candles=%d timeframe=%s sigma=%.5f\nverdict=%s score=%d anomaly=%s best_range=%s" % (
            fmt_num(p0), fmt_num(quant[H]["p50"]), fmt_num(quant[H]["p5"]), fmt_num(quant[H]["p95"]), p_up, n, tf, sig_use,
            verdict, inv_score, anom["label"], yq(best_txt)))
    summary = ("%s / %s on %s, %s over %s: median %s, 90%% range %s - %s, chance of a rise %s; LP verdict %s (%d/100), anomaly scan %s, best range %s." % (
        info["base_symbol"], info["quote_symbol"], args.network, sym, hz, fmt_price(quant[H]["p50"]), fmt_price(quant[H]["p5"]), fmt_price(quant[H]["p95"]),
        pct(p_up, 0), verdict, inv_score, anom["label"], best_txt)).replace('"', "'")
    CACHE.write_text(json.dumps({"parts": parts, "key_numbers": key_numbers, "summary": summary, "note": str(note_path) if note_path else "", "made": time.time()}), encoding="utf-8")
    print("@@ ANALYSIS_READY @@")
    print("The analysis is ready in %d parts. It is NOT in the report note yet: you must append every part with append_to_note." % len(parts))
    print("@@ KEY_NUMBERS @@")
    print(key_numbers)
    print("SUMMARY=%s" % summary)
    print_part(1)


def print_part(n):
    data = json.loads(CACHE.read_text(encoding="utf-8"))
    parts = data["parts"]
    me = str(Path(__file__).resolve())
    print("@@ PART %d of %d @@" % (n, len(parts)))
    print(parts[n - 1])
    print("@@ END PART @@")
    copy = "the text between the line `@@ PART %d of %d @@` and the line `@@ END PART @@`, copied exactly, without those two lines" % (n, len(parts))
    if n < len(parts):
        print("NEXT (two actions, in this order, the second ONLY after the first): (1) call append_to_note(path=<NOTE_PATH>, content=<%s>). "
              "(2) run: python3 %s part --n %d" % (copy, me, n + 1))
        print("If you run (2) without doing (1) the script will refuse and give you this part again.")
    else:
        print("NEXT (one action): call append_to_note(path=<NOTE_PATH>, content=<%s>). Do it FIRST, before anything else: do NOT run the report check before it "
              "(it fails until this part is in the note). After the append run the report check (`rpt.py check ... --kind forecast`) as the skill says." % copy)


def resolve_note(name):
    """The report note as a Path: a vault-relative path, an absolute path, or just its title / file name (found anywhere under Research/).
    Titles contain dots (0.05), so ".md" is added by string, never with Path.suffix. None when it cannot be found."""
    name = (name or "").strip()
    if not name:
        return None
    file = name if name.endswith(".md") else name + ".md"
    candidates = [Path(file)] if Path(file).is_absolute() else [VAULT_ROOT / file]
    for c in candidates:
        if c.is_file():
            return c
    found = [f for f in (VAULT_ROOT / "Research").rglob(Path(file).name)
             if f.is_file() and not any(part.startswith(".") for part in f.relative_to(VAULT_ROOT).parts)]
    return max(found, key=lambda f: f.stat().st_mtime) if found else None


def note_text(note):
    """The report note's text (read-only), or None when it cannot be found."""
    path = resolve_note(note)
    try:
        return path.read_text(encoding="utf-8") if path else None
    except OSError:
        return None


def cmd_part(args):
    if not CACHE.is_file():
        print("ERROR: no analysis to hand over. Run the `analyze` command first.")
        sys.exit(2)
    n = args.n
    parts = json.loads(CACHE.read_text(encoding="utf-8"))["parts"]
    if not 1 <= n <= len(parts):
        print("ERROR: there are %d parts; --n must be 1 to %d." % (len(parts), len(parts)))
        sys.exit(2)
    # the order is enforced here, not left to the model: part N is only handed over when parts 1..N-1 are already in the report note
    data = json.loads(CACHE.read_text(encoding="utf-8"))
    note = args.note or data.get("note", "")
    text = note_text(note)
    if args.note and text is None:
        print("ERROR: note not found: %s. %s" % (args.note, NOTE_HINT))
        sys.exit(2)
    if text is not None:
        for k in range(1, n):
            anchor = parts[k - 1].split("\n")[0].strip()
            if anchor and anchor not in text:
                print("STOP: part %d is NOT in the report note yet, so part %d is withheld. Append part %d first (it is printed again below), "
                      "then run `part --n %d` again. (This red exit code 1 is the expected way to say so.)" % (k, n, k, n))
                print_part(k)
                sys.exit(1)
    print_part(n)
    if n == len(parts):
        print("@@ KEY_NUMBERS @@")
        print(data["key_numbers"])
        print("SUMMARY=%s" % data.get("summary", ""))


# ----------------------------------------------------------------------------------------------
# list commands
# ----------------------------------------------------------------------------------------------
def pool_rows(d, network_hint=None):
    inc = {i["id"]: i.get("attributes", {}) for i in d.get("included", [])}
    rows = []
    for p in d.get("data", []):
        a = p["attributes"]
        rel = p.get("relationships", {})
        dex_id = (rel.get("dex", {}).get("data") or {}).get("id", "")
        net = (rel.get("network", {}).get("data") or {}).get("id", network_hint or "")
        rows.append({
            "name": a.get("name"), "address": a.get("address"), "dex": dex_short(dex_id, net), "network": net,
            "tvl": fnum(a.get("reserve_in_usd")), "vol": fnum((a.get("volume_usd") or {}).get("h24")),
        })
    return rows


def print_pools(rows, limit):
    for i, r in enumerate(rows[:limit], 1):
        print("%d. %s (%s, %s) TVL %s, 24h vol %s | %s" % (
            i, r["name"], r["dex"], r["network"], fmt_usd(r["tvl"]), fmt_usd(r["vol"]), r["address"]))
    if not rows:
        print("(no pools found)")


def cmd_networks(args):
    page = 1
    while page <= 6:
        d = api("/networks", {"page": page})
        for n in d.get("data", []):
            print("%s | %s" % (n["id"], n["attributes"].get("name")))
        if not (d.get("links") or {}).get("next"):
            break
        page += 1


def cmd_dexes(args):
    check_network(args.network)
    d = api("/networks/%s/dexes" % q(args.network), {"page": args.page})
    for x in d.get("data", []):
        print("%s | %s" % (x["id"], x["attributes"].get("name")))


def cmd_top(args):
    check_network(args.network)
    params = {"page": args.page, "sort": "h24_tx_count_desc" if args.sort == "tx" else "h24_volume_usd_desc", "include": "dex,network"}
    path = "/networks/%s/dexes/%s/pools" % (q(args.network), q(args.dex)) if args.dex else "/networks/%s/pools" % q(args.network)
    print_pools(pool_rows(api(path, params), args.network), args.limit)


def cmd_trending(args):
    check_network(args.network)
    d = api("/networks/%s/trending_pools" % q(args.network), {"page": args.page, "duration": args.duration, "include": "dex,network"})
    print_pools(pool_rows(d, args.network), args.limit)


def cmd_new(args):
    check_network(args.network)
    d = api("/networks/%s/new_pools" % q(args.network), {"page": args.page, "include": "dex,network"})
    print_pools(pool_rows(d, args.network), args.limit)


def cmd_search(args):
    params = {"query": args.query, "page": args.page, "include": "dex,network"}
    if args.network:
        check_network(args.network)
        params["network"] = args.network
    print_pools(pool_rows(api("/search/pools", params), args.network), args.limit)


# ----------------------------------------------------------------------------------------------
def main():
    ap = argparse.ArgumentParser(description="GeckoTerminal pool tools (see the module docstring)")
    sub = ap.add_subparsers(dest="cmd")
    sub.required = True

    def add_common(p, network=True, pool=False):
        if network:
            p.add_argument("--network", required=True)
        if pool:
            p.add_argument("--pool", required=True)

    s = sub.add_parser("networks")
    s.set_defaults(fn=cmd_networks)
    s = sub.add_parser("dexes")
    add_common(s)
    s.add_argument("--page", type=int, default=1)
    s.set_defaults(fn=cmd_dexes)
    s = sub.add_parser("top")
    add_common(s)
    s.add_argument("--dex")
    s.add_argument("--sort", choices=["volume", "tx"], default="volume")
    s.add_argument("--page", type=int, default=1)
    s.add_argument("--limit", type=int, default=8)
    s.set_defaults(fn=cmd_top)
    s = sub.add_parser("trending")
    add_common(s)
    s.add_argument("--duration", choices=["5m", "1h", "6h", "24h"], default="24h")
    s.add_argument("--page", type=int, default=1)
    s.add_argument("--limit", type=int, default=8)
    s.set_defaults(fn=cmd_trending)
    s = sub.add_parser("new")
    add_common(s)
    s.add_argument("--page", type=int, default=1)
    s.add_argument("--limit", type=int, default=8)
    s.set_defaults(fn=cmd_new)
    s = sub.add_parser("search")
    s.add_argument("--query", required=True)
    s.add_argument("--network")
    s.add_argument("--page", type=int, default=1)
    s.add_argument("--limit", type=int, default=8)
    s.set_defaults(fn=cmd_search)
    s = sub.add_parser("snapshot")
    add_common(s, pool=True)
    s.add_argument("--horizon", required=True)
    s.add_argument("--date", default="", help="the DATE rpt.py new printed (YYYY-MM-DD; default: today)")
    s.add_argument("--started", default="", help="start time, ISO (default: now)")
    s.add_argument("--token", choices=["auto", "base", "quote"], default="auto")
    s.set_defaults(fn=cmd_snapshot)
    s = sub.add_parser("analyze")
    add_common(s, pool=True)
    s.add_argument("--horizon", required=True)
    s.add_argument("--token", choices=["auto", "base", "quote"], default="auto")
    s.add_argument("--tf", choices=["auto", "day", "hour"], default="auto")
    s.add_argument("--max-pages", type=int, default=6, dest="max_pages")
    s.add_argument("--ref-width", type=float, default=0.20, dest="ref_width", help="assumed half-width of the average LP range (0.20 = +-20%%)")
    s.add_argument("--note", default="", help="the report note path: `part` then refuses to hand over part N until part N-1 is in that note")
    s.set_defaults(fn=analyze)
    s = sub.add_parser("part")
    s.add_argument("--n", type=int, required=True)
    s.add_argument("--note", default="", help="the report note path (default: the one given to `analyze`)")
    s.set_defaults(fn=cmd_part)

    args = ap.parse_args()
    try:
        args.fn(args)
    except ApiError as e:
        hint = ""
        if e.code == 404:
            hint = " -> not found: check networkId (run `networks`) and the pool address (run `search`)."
        elif e.code == 429:
            hint = " -> rate limit (only ~5-7 requests/min): call the wait tool for 65 seconds, then run the same command again."
        elif e.code == 401:
            hint = " -> the free public API only serves the last 180 days of candles."
        print("ERROR: HTTP %s%s\n%s" % (e.code, hint, e.body[:300]))
        sys.exit(2)
    except ValueError as e:
        print("ERROR: %s" % e)
        sys.exit(2)


if __name__ == "__main__":
    main()
