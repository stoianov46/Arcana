---
created: 2026-10-26
updated: 2026-10-26
generator: claude-code
tags: [defi, reference, math, forecast]
type: reference
---

# Forecast Math Reference

What `gt_forecast.py` computes. Used by [[create-defi-forecast-report.skill]]; endpoints in [[GeckoTerminal API Reference]]; the reports it feeds are in `Research/DeFi/Reports/` ([[DeFi Reports Index]]).

## 1. Which token is analysed
If the base token is a stablecoin (symbol in USDC, USDT, DAI, FRAX, …, or contains `USD` with price 0.97–1.03) and the quote token is not, **the quote token is analysed** (`token=quote`). Otherwise the base token. Everything downstream (candles, last price, forecast, chart, ranges, report text) uses that one token. A sanity check warns if the last candle differs by more than 10% from the snapshot price of that token.

## 2. Statistics (per candle step; day or hour)
- Log return `r = ln(C_t / C_(t-1))`. Volatility estimator **sigma_est = 0.5 · EWMA(0.94) + 0.5 · std of the last 60 returns**.
- Annualized volatility `sigma_est · sqrt(steps per year)`. ATR(14) (Wilder), RSI(14) (Wilder), EMA20/EMA50, Bollinger(20, 2σ) %B and width.
- Trend: log-price regression on the last 90 days (slope per day, R²). Max drawdown, current drawdown, VaR95/CVaR95 of one step, skew, excess kurtosis, lag-1 autocorrelation, variance ratio(5) (above 1 = momentum, below 1 = mean reversion).
- Volume: average USD per day over 7/30/90 days and all; 7d ÷ 30d trend; fee APR = `volume/day × fee / TVL × 365`.

## 3. Forecast
1. **Backtest (walk-forward, no look-ahead):** for every origin i, predict `H` steps ahead using only data before i; compare with the real outcome. Coverage of the 90% and 50% bands is reported.
2. **Calibration:** `k = clamp(quantile90(|z|) / 1.645, 0.85, 1.6)` where z = outcome ÷ (sigma · √H). Final `sigma_use = sigma_est · k`.
3. **Drift** is used only if the backtest shows the drift model beats "price stays flat" by at least 2% (it almost never does); otherwise the median stays at today's price.
4. **Bootstrap:** residuals `(r − mean)/std` of the pool's own history are resampled; path log-return = `H·drift + sigma_use · Σ residuals`; 800–4000 paths; fixed seed. Quantiles p5/p25/p50/p75/p95 at each step; the normal-distribution band is printed as a cross-check; P(up), P(move > ±x%) come from the final prices.
5. **Charts:** the script draws the history and the p5/p25/median/p75/p95 fan twice: as an ASCII chart (66 columns × 17 rows, `•` history, `◆` now, `━` median, `▒` 50% band, `░` 90% band; works in any viewer) and as a Mermaid `xychart-beta` (Obsidian only).
6. The result is a **range, not a direction**. A P(up) near 50% means no edge.

## 4. Anomaly scan (0–100)
Robust z-score `(x − median)/(1.4826·MAD)` of returns and of log-volume. In the last 14 days: share of bars with |move z| > 4 (weight 35%), share with volume z > 3.5 (30%), a move with |z| > 3 on below-median volume in the last 7 days (20%, "thin-liquidity move"), and the last-hour volume vs the 24h average above 3× (15%). Score < 25 calm, 25–49 elevated, ≥ 50 abnormal.

## 5. Concentrated-liquidity range study (needs exactly one stable side)
- Candidate ranges: `[p0·e^(−m·σ_H), p0·e^(+m·σ_H)]` for m = 0.5, 1, 1.5, 2, 3 where `σ_H = sigma_use · √H`.
- Uniswap v3 math for a position worth 1.0 at p0 in `[pa, pb]`: `L = 1 / ((1/√p0 − 1/√pb)·p0 + (√p0 − √pa))`; at price p (clamped to the range): `x = L(1/√p − 1/√pb)`, `y = L(√p − √pa)`, value `= x·p + y`. Holding value of the starting tokens: `x0·p + y0`. **IL vs holding** = value − holding.
- Fees: an average LP is assumed to behave like a ±20% range (`--ref-width`) and earns the pool's fee APR; a range earns `efficiency(range)/efficiency(ref)` times that **only while in range**, with `efficiency = 1/(1 − (pa/pb)^(1/4))`. Per step `fee = APR/steps per year × boost`.
- Per range: P(stays in range the whole horizon), average time in range, expected fees, expected IL, **net = fees + IL vs holding** (mean and p5), P(net > 0), total value change (includes the price move). "Best" = highest `mean net + 0.5·p5 net`. If the best net is ≤ 0 it is labelled **LEAST BAD** and the verdict is capped.
- Limits: the liquidity map and future volume are unknown; the fee boost is an assumption.

## 6. Verdict score (0–100, screening only)
Points: liquidity depth (TVL) 15 · trading activity (30d volume/TVL) 15 · fee yield 15 · best range beats holding 25 (needs the range study) · calm market 15 · pool age 10 · volatility regime 5. If the range study is skipped the score is rescaled to the other factors. **Caps:** best net ≤ 0 → at most OK_WITH_CAUTION (WEAK if worse than −0.3%); range study impossible → at most OK_WITH_CAUTION. Labels: ≥ 70 GOOD · 50–69 OK_WITH_CAUTION · 35–49 WEAK · < 35 AVOID.
