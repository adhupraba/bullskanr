# Scoring validation, 28 Nov 2026

Walk-forward backtest (`tools backtest`, `tools tune`) on the Nifty 200, monthly rebalance, Dec 2023 – Nov 2026
(6,455 stock-months). News and macro are not in the backtest (no historical tagged news); every other component is,
using only data public before each date. Rank IC = Spearman of score vs next-period return over the Nifty 50.

## What holds up

These t-stats are the original plain ones, about √3 to √6 too large on overlapping horizons; see "Tool fixes" at
the end for Newey-West t-stats on the current config, where only the 3-month combined score stays above 2.

| Signal | 3-month IC | 6-month IC | Notes |
|---|---|---|---|
| Combined score | 0.048 (t 3.2) | 0.062 (t 3.2) | Top quintile +7.8% vs index over 6 months |
| Ownership component | 0.039 | 0.045 (t 3.7) | Positive in both halves |
| Insider component | 0.005 | 0.064 (t 2.2) | Net insider selling preceded underperformance in both halves |
| Revenue growth (feature) | 0.042 | 0.062 (t 3.3) | Positive in both halves |

The walk-forward tuner kept the hand-set weights: tuned weights scored worse out of sample (IC 0.040 vs 0.049).

## What does not

- **Momentum** (12-1, 6-1, 3-month): negative or unstable, so it was not added.
- **The negative side of the score.** Over 6 months, Avoid stocks beat Watch stocks (+5.1% vs +2.1%) in both halves.
  Weak-growth and pledge-driven Avoids did not underperform; only insider selling did. Changing the loss penalty
  and requiring two negative sources were each tested on both halves and did not help consistently, so the scorer was
  left as it was. Treat Avoid, Trim and Sell as caution flags, and track them live (IMPROVEMENT_PLAN phase 7).
- **Signal strength depends on the period.** Dec 2023 – May 2025 had almost no edge (6-month IC 0.01); Jun 2025 –
  Nov 2026 had a strong one (IC 0.14, quintiles 2.0% → 12.9%).

## Decision-rule changes made (config v1-decision-rules; scores unchanged)

- Concentration trims only when the outlook is negative; otherwise it is a "large position" note. Weights are
  measured against the holdings entered in the app, often only part of someone's savings.
- Trim and Avoid need minConfidence, like Buy, Add and Sell.
- Hysteresis: an existing verdict keeps its cut-off loosened by 0.05, so verdicts don't flip (and notify) on noise.
- Verdicts are re-evaluated from stored data right after a holding, horizon or sector edit (`pipeline/Rescorer`).

## Macro fix (config v2-macro-per-force)

The macro component summed every world-news story of the last 30 days, then squashed the total with tanh. Several
articles about one move (an RBI hike) counted several times, so on a busy news day every sector pinned at ±1 and the
sector exposures stopped mattering (on the phone, 6 of 7 stocks sat at the cap). Now each force counts once: its
move is the reliability-weighted average of its reports, and its strength comes from the most reliable report. One
report per force scores exactly as before. Not backtested (no macro history); the weight is unchanged.

## Review fixes (config v4-review-fixes, 28 Nov 2026)

Batch 6 of `docs/REVIEW_ISSUES.md`. Combined-score rank IC, 1 / 3 / 6 months (t in brackets):

| Config | 1 month | 3 months | 6 months |
|---|---|---|---|
| v3-news-trust (before) | 0.026 (1.86) | 0.048 (3.19) | 0.062 (3.17) |
| v4-review-fixes | 0.027 (1.96) | 0.047 (3.09) | 0.055 (2.86) |

Two review fixes were adjusted after testing them here:

- **Ownership change (SCORE-02).** Year on year, as the review suggested, turned the ownership component negative
  (6-month IC −0.036, t −2.1). Comparing with about two years back (the 8 quarters the app keeps; anything older
  than 27 months is ignored) keeps most of the signal: 6-month IC +0.024 (t 2.0). The old rule compared with the oldest
  row ever stored (IC +0.045 here, where history goes back years), which also scored a sale from years ago for ever.
- **Insider modes (SCORE-08).** Market Purchase / Market Sale only left insider data on 9 of 25 dates and a negative
  IC. NSE files many trades with mode "Others" or "-": counting those as market trades restores the signal (6-month
  IC +0.049 over 19 dates). Pledges, ESOPs, preferential allotments, conversions, gifts, transfers and mergers stay out;
  adding preferential/conversion/rights back did not help.

The rest of the 6-month gap is the bounded ownership window. News and macro are not in the backtest, so the news-trust
rule (v3) and the news date fix are not measured here.

## Tool fixes (batch 8, 28 Nov 2026; config v4-review-fixes)

Batch 8 of `docs/REVIEW_ISSUES.md` fixed the tools themselves. ICs barely move; the significance does:

| Signal | 1 month | 3 months | 6 months |
|---|---|---|---|
| Combined score | 0.026 (t 1.9) | 0.046 (t 2.3) | 0.054 (t 1.7) |
| Ownership component | 0.018 (t 1.0) | 0.036 (t 1.5) | 0.024 (t 1.4) |
| Revenue growth (feature) | 0.009 (t 0.5) | 0.041 (t 1.9) | 0.061 (t 2.0) |

- **t-stats** now use Newey-West standard errors over the months that overlap (2 lags at 3 months, 5 at 6 months).
  The plain ones counted overlapping months as independent. Only the 3-month combined score is clearly
  significant; the 6-month edge is real in size (top quintile +3.6% over the index) but not proven.
- **Price history:** a 404 for a recent day is no longer cached for ever, and a drop is only read as a split when no
  trading day is missing in between (a missing day's move had looked like one).
- **Insider dates:** a trade without a disclosure date is assumed public a week later, not on the trade date.
- **Tuner:** training stops 3 months before each test window (no forward return overlaps it), and only weights that
  were themselves tested out of sample (the last window's pick) can ship, with a 0.005 IC margin overall and in the
  last window. Result unchanged: keep the hand-set weights (tuned 0.042 vs current 0.049 out of sample).
- **Not fixed: survivorship bias (TOOLS-02).** The universe is today's Nifty 200 for every date. Fixing it needs
  the historical constituent lists and filings for stocks that left the index, which need a long download from NSE.
  Every report now says so; read the ICs as upper bounds.
