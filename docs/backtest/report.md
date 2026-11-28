# Backtest report

Observations: 6455 stock-months, 35 rebalance dates, 199 stocks.

Rank IC = Spearman correlation between the signal and the next-period return in excess of the Nifty 50, per date, averaged. |t| > 2 ≈ statistically meaningful.

## Horizon 21 trading days

| Signal | mean IC | t-stat | dates | % dates IC>0 | top-minus-bottom quintile |
|---|---|---|---|---|---|
| **combined score** | 0.027 | 1.96 | 35 | 63% | +0.70% |
| component: fundamentals | 0.010 | 0.57 | 35 | 57% | +0.63% |
| component: insider | -0.055 | -0.88 | 19 | 32% | NaN% |
| component: ownership | 0.018 | 0.92 | 35 | 57% | +0.11% |
| component: regime | NaN | NaN | 0 | NaN% | -0.53% |
| feature: earnings_trend_pos | 0.007 | 0.60 | 35 | 66% | -0.70% |
| feature: low_vol_60 | -0.032 | -0.96 | 35 | 37% | -1.32% |
| feature: mom_12_1 | 0.003 | 0.12 | 35 | 57% | -0.65% |
| feature: mom_3 | -0.000 | -0.00 | 35 | 54% | +0.12% |
| feature: mom_6_1 | 0.002 | 0.06 | 35 | 57% | -0.30% |
| feature: near_52w_high | -0.002 | -0.09 | 35 | 51% | -1.03% |
| feature: profit_growth_accel | 0.015 | 0.82 | 35 | 43% | +1.25% |
| feature: profit_yoy | 0.015 | 0.82 | 35 | 66% | +0.60% |
| feature: rev_1m | -0.010 | -0.38 | 35 | 49% | +0.05% |
| feature: revenue_yoy | 0.010 | 0.52 | 35 | 51% | +0.54% |

| Score quintile | Q1 (lowest) | Q2 | Q3 | Q4 | Q5 (highest) |
|---|---|---|---|---|---|
| mean excess | +0.60% | +0.54% | +0.44% | +0.74% | +1.34% |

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
| BUY | 2621 | +0.89% | 52% |
| WATCH | 2854 | +0.58% | 51% |

## Horizon 63 trading days

| Signal | mean IC | t-stat | dates | % dates IC>0 | top-minus-bottom quintile |
|---|---|---|---|---|---|
| **combined score** | 0.047 | 3.09 | 33 | 76% | +2.40% |
| component: fundamentals | 0.029 | 1.53 | 33 | 70% | +1.53% |
| component: insider | -0.018 | -0.36 | 19 | 42% | NaN% |
| component: ownership | 0.036 | 1.96 | 33 | 61% | +1.48% |
| component: regime | NaN | NaN | 0 | NaN% | -1.55% |
| feature: earnings_trend_pos | -0.013 | -0.95 | 33 | 42% | -1.88% |
| feature: low_vol_60 | -0.015 | -0.41 | 33 | 48% | -2.66% |
| feature: mom_12_1 | -0.018 | -0.70 | 33 | 48% | -1.70% |
| feature: mom_3 | -0.042 | -1.40 | 33 | 39% | -2.00% |
| feature: mom_6_1 | -0.020 | -0.77 | 33 | 45% | -2.29% |
| feature: near_52w_high | -0.012 | -0.49 | 33 | 45% | -2.44% |
| feature: profit_growth_accel | 0.007 | 0.47 | 33 | 52% | +1.57% |
| feature: profit_yoy | 0.034 | 1.85 | 33 | 73% | +0.78% |
| feature: rev_1m | 0.029 | 1.28 | 33 | 48% | +1.03% |
| feature: revenue_yoy | 0.042 | 2.39 | 33 | 61% | +2.03% |

| Score quintile | Q1 (lowest) | Q2 | Q3 | Q4 | Q5 (highest) |
|---|---|---|---|---|---|
| mean excess | +1.75% | +1.39% | +1.44% | +2.05% | +4.06% |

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
| BUY | 2431 | +2.89% | 54% |
| WATCH | 2703 | +1.25% | 50% |

## Horizon 126 trading days

| Signal | mean IC | t-stat | dates | % dates IC>0 | top-minus-bottom quintile |
|---|---|---|---|---|---|
| **combined score** | 0.055 | 2.86 | 30 | 70% | +3.64% |
| component: fundamentals | 0.041 | 2.08 | 30 | 63% | +2.08% |
| component: insider | 0.049 | 1.29 | 19 | 63% | NaN% |
| component: ownership | 0.024 | 2.03 | 30 | 60% | +1.32% |
| component: regime | NaN | NaN | 0 | NaN% | -3.01% |
| feature: earnings_trend_pos | -0.041 | -3.61 | 30 | 27% | -2.59% |
| feature: low_vol_60 | -0.004 | -0.11 | 30 | 57% | -4.98% |
| feature: mom_12_1 | -0.036 | -1.39 | 30 | 43% | -1.52% |
| feature: mom_3 | -0.037 | -1.53 | 30 | 33% | -4.56% |
| feature: mom_6_1 | -0.020 | -0.83 | 30 | 40% | -2.51% |
| feature: near_52w_high | 0.002 | 0.10 | 30 | 57% | -3.69% |
| feature: profit_growth_accel | -0.013 | -0.92 | 30 | 33% | -1.21% |
| feature: profit_yoy | 0.043 | 2.20 | 30 | 63% | +1.23% |
| feature: rev_1m | 0.016 | 0.63 | 30 | 63% | +1.73% |
| feature: revenue_yoy | 0.062 | 3.26 | 30 | 73% | +3.45% |

| Score quintile | Q1 (lowest) | Q2 | Q3 | Q4 | Q5 (highest) |
|---|---|---|---|---|---|
| mean excess | +3.94% | +1.08% | +1.84% | +4.06% | +7.45% |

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
| BUY | 2131 | +5.72% | 55% |
| WATCH | 2485 | +1.71% | 49% |


Config: v4-review-fixes
