# Backtest report

Observations: 6455 stock-months, 35 rebalance dates, 199 stocks.

Rank IC = Spearman correlation between the signal and the next-period return in excess of the Nifty 50, per date, averaged. t-stats use Newey-West standard errors (overlapping horizons); |t| > 2 ≈ statistically meaningful.

**Universe caveat:** today's Nifty 200 is applied to every past date, so stocks that left the index are missing and those that joined by rising are in from the start (survivorship bias). This flatters momentum and quality signals; read the ICs as upper bounds.

## Horizon 21 trading days

| Signal | mean IC | t-stat | dates | % dates IC>0 | top-minus-bottom quintile |
|---|---|---|---|---|---|
| **combined score** | 0.026 | 1.93 | 35 | 63% | +0.69% |
| component: fundamentals | 0.009 | 0.51 | 35 | 57% | +0.62% |
| component: insider | -0.055 | -0.91 | 19 | 32% | NaN% |
| component: ownership | 0.018 | 0.96 | 35 | 57% | +0.11% |
| component: regime | NaN | NaN | 0 | NaN% | -0.55% |
| feature: earnings_trend_pos | 0.007 | 0.59 | 35 | 66% | -0.73% |
| feature: low_vol_60 | -0.031 | -0.94 | 35 | 43% | -1.30% |
| feature: mom_12_1 | 0.003 | 0.11 | 35 | 54% | -0.65% |
| feature: mom_3 | -0.001 | -0.02 | 35 | 51% | +0.06% |
| feature: mom_6_1 | 0.000 | 0.00 | 35 | 57% | -0.38% |
| feature: near_52w_high | -0.002 | -0.08 | 35 | 51% | -1.03% |
| feature: profit_growth_accel | 0.014 | 0.79 | 35 | 43% | +1.21% |
| feature: profit_yoy | 0.014 | 0.76 | 35 | 66% | +0.55% |
| feature: rev_1m | -0.010 | -0.38 | 35 | 49% | +0.06% |
| feature: revenue_yoy | 0.009 | 0.51 | 35 | 51% | +0.53% |

| Score quintile | Q1 (lowest) | Q2 | Q3 | Q4 | Q5 (highest) |
|---|---|---|---|---|---|
| mean excess | +0.60% | +0.54% | +0.44% | +0.72% | +1.33% |

| Avoid driven by | n | mean excess | hit rate |
|---|---|---|---|
| loss-making latest quarter | 117 | +2.36% | 58% |
| weak growth, profitable (fundamentals < -0.25) | 826 | +0.19% | 50% |
| promoter pledge (ownership <= -0.4) | 320 | +0.51% | 49% |
| insider net selling | 56 | -0.05% | 41% |
| falling promoter holding | 184 | +0.20% | 52% |
| one negative source only | 445 | +0.62% | 53% |
| two or more negative sources | 535 | +0.52% | 49% |

| Action | n | mean excess return | hit rate (excess > 0) |
|---|---|---|---|
| AVOID | 980 | +0.56% | 51% |
| BUY | 2621 | +0.87% | 52% |
| WATCH | 2854 | +0.58% | 51% |

## Horizon 63 trading days

| Signal | mean IC | t-stat | dates | % dates IC>0 | top-minus-bottom quintile |
|---|---|---|---|---|---|
| **combined score** | 0.046 | 2.33 | 33 | 76% | +2.37% |
| component: fundamentals | 0.028 | 1.21 | 33 | 70% | +1.50% |
| component: insider | -0.018 | -0.30 | 19 | 42% | NaN% |
| component: ownership | 0.036 | 1.46 | 33 | 61% | +1.48% |
| component: regime | NaN | NaN | 0 | NaN% | -1.58% |
| feature: earnings_trend_pos | -0.013 | -0.73 | 33 | 42% | -1.92% |
| feature: low_vol_60 | -0.015 | -0.31 | 33 | 48% | -2.61% |
| feature: mom_12_1 | -0.018 | -0.50 | 33 | 45% | -1.69% |
| feature: mom_3 | -0.042 | -1.07 | 33 | 39% | -2.11% |
| feature: mom_6_1 | -0.021 | -0.61 | 33 | 45% | -2.45% |
| feature: near_52w_high | -0.012 | -0.36 | 33 | 45% | -2.43% |
| feature: profit_growth_accel | 0.007 | 0.41 | 33 | 52% | +1.46% |
| feature: profit_yoy | 0.034 | 1.52 | 33 | 73% | +0.68% |
| feature: rev_1m | 0.029 | 1.17 | 33 | 48% | +1.06% |
| feature: revenue_yoy | 0.041 | 1.92 | 33 | 61% | +2.00% |

| Score quintile | Q1 (lowest) | Q2 | Q3 | Q4 | Q5 (highest) |
|---|---|---|---|---|---|
| mean excess | +1.75% | +1.39% | +1.44% | +2.03% | +4.03% |

| Avoid driven by | n | mean excess | hit rate |
|---|---|---|---|
| loss-making latest quarter | 105 | +7.57% | 66% |
| weak growth, profitable (fundamentals < -0.25) | 784 | +1.54% | 50% |
| promoter pledge (ownership <= -0.4) | 299 | +3.41% | 56% |
| insider net selling | 56 | -0.23% | 39% |
| falling promoter holding | 179 | +1.04% | 58% |
| one negative source only | 430 | +2.15% | 48% |
| two or more negative sources | 494 | +2.70% | 55% |

| Action | n | mean excess return | hit rate (excess > 0) |
|---|---|---|---|
| AVOID | 924 | +2.45% | 52% |
| BUY | 2431 | +2.86% | 54% |
| WATCH | 2703 | +1.25% | 50% |

## Horizon 126 trading days

| Signal | mean IC | t-stat | dates | % dates IC>0 | top-minus-bottom quintile |
|---|---|---|---|---|---|
| **combined score** | 0.054 | 1.67 | 30 | 70% | +3.55% |
| component: fundamentals | 0.040 | 1.28 | 30 | 63% | +1.90% |
| component: insider | 0.049 | 0.95 | 19 | 63% | NaN% |
| component: ownership | 0.024 | 1.40 | 30 | 60% | +1.32% |
| component: regime | NaN | NaN | 0 | NaN% | -3.04% |
| feature: earnings_trend_pos | -0.041 | -2.48 | 30 | 27% | -2.63% |
| feature: low_vol_60 | -0.003 | -0.05 | 30 | 57% | -4.86% |
| feature: mom_12_1 | -0.036 | -0.79 | 30 | 47% | -1.55% |
| feature: mom_3 | -0.038 | -1.40 | 30 | 33% | -4.68% |
| feature: mom_6_1 | -0.020 | -0.51 | 30 | 40% | -2.58% |
| feature: near_52w_high | 0.002 | 0.09 | 30 | 57% | -3.62% |
| feature: profit_growth_accel | -0.015 | -1.06 | 30 | 33% | -1.47% |
| feature: profit_yoy | 0.042 | 1.37 | 30 | 63% | +1.08% |
| feature: rev_1m | 0.017 | 0.80 | 30 | 63% | +1.77% |
| feature: revenue_yoy | 0.061 | 2.03 | 30 | 70% | +3.28% |

| Score quintile | Q1 (lowest) | Q2 | Q3 | Q4 | Q5 (highest) |
|---|---|---|---|---|---|
| mean excess | +3.94% | +1.08% | +1.84% | +4.03% | +7.36% |

| Avoid driven by | n | mean excess | hit rate |
|---|---|---|---|
| loss-making latest quarter | 91 | +16.07% | 67% |
| weak growth, profitable (fundamentals < -0.25) | 727 | +2.55% | 52% |
| promoter pledge (ownership <= -0.4) | 271 | +4.75% | 55% |
| insider net selling | 56 | -5.66% | 41% |
| falling promoter holding | 173 | +1.91% | 58% |
| one negative source only | 387 | +4.28% | 52% |
| two or more negative sources | 465 | +3.98% | 54% |

| Action | n | mean excess return | hit rate (excess > 0) |
|---|---|---|---|
| AVOID | 852 | +4.11% | 53% |
| BUY | 2131 | +5.67% | 55% |
| WATCH | 2485 | +1.71% | 49% |


Config: v4-review-fixes
