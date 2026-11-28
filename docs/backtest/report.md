# Backtest report

Observations: 6455 stock-months, 35 rebalance dates, 199 stocks.

Rank IC = Spearman correlation between the signal and the next-period return in excess of the Nifty 50, per date, averaged. |t| > 2 ≈ statistically meaningful.

## Horizon 21 trading days

| Signal | mean IC | t-stat | dates | % dates IC>0 | top-minus-bottom quintile |
|---|---|---|---|---|---|
| **combined score** | 0.026 | 1.86 | 35 | 63% | +0.79% |
| component: fundamentals | 0.010 | 0.57 | 35 | 57% | +0.63% |
| component: insider | -0.024 | -0.55 | 25 | 40% | +0.17% |
| component: ownership | 0.021 | 0.98 | 35 | 54% | -0.07% |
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
| mean excess | +0.61% | +0.47% | +0.55% | +0.72% | +1.30% |

| Avoid driven by | n | mean excess | hit rate |
|---|---|---|---|
| loss-making latest quarter | 100 | +2.21% | 56% |
| weak growth, profitable (fundamentals < -0.25) | 677 | +0.21% | 49% |
| promoter pledge (ownership <= -0.4) | 321 | +0.10% | 48% |
| insider net selling | 59 | -0.70% | 37% |
| falling promoter holding | 163 | +0.15% | 51% |
| one negative source only | 321 | +0.84% | 53% |
| two or more negative sources | 500 | +0.36% | 48% |

| Action | n | mean excess return | hit rate (excess > 0) |
|---|---|---|---|
| AVOID | 821 | +0.55% | 50% |
| BUY | 2139 | +0.71% | 51% |
| WATCH | 3495 | +0.73% | 51% |

## Horizon 63 trading days

| Signal | mean IC | t-stat | dates | % dates IC>0 | top-minus-bottom quintile |
|---|---|---|---|---|---|
| **combined score** | 0.048 | 3.19 | 33 | 76% | +2.62% |
| component: fundamentals | 0.029 | 1.53 | 33 | 70% | +1.53% |
| component: insider | 0.005 | 0.12 | 25 | 48% | +4.03% |
| component: ownership | 0.039 | 2.19 | 33 | 61% | +0.79% |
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
| mean excess | +1.77% | +1.24% | +1.50% | +1.79% | +4.39% |

| Avoid driven by | n | mean excess | hit rate |
|---|---|---|---|
| loss-making latest quarter | 88 | +7.90% | 65% |
| weak growth, profitable (fundamentals < -0.25) | 637 | +1.66% | 50% |
| promoter pledge (ownership <= -0.4) | 296 | +2.82% | 53% |
| insider net selling | 59 | -1.14% | 37% |
| falling promoter holding | 153 | -0.34% | 52% |
| one negative source only | 308 | +3.26% | 50% |
| two or more negative sources | 458 | +1.96% | 52% |

| Action | n | mean excess return | hit rate (excess > 0) |
|---|---|---|---|
| AVOID | 766 | +2.49% | 51% |
| BUY | 1959 | +2.88% | 54% |
| WATCH | 3333 | +1.53% | 51% |

## Horizon 126 trading days

| Signal | mean IC | t-stat | dates | % dates IC>0 | top-minus-bottom quintile |
|---|---|---|---|---|---|
| **combined score** | 0.062 | 3.17 | 30 | 70% | +4.02% |
| component: fundamentals | 0.041 | 2.08 | 30 | 63% | +2.08% |
| component: insider | 0.064 | 2.15 | 25 | 64% | +11.09% |
| component: ownership | 0.045 | 3.74 | 30 | 80% | +1.75% |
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
| mean excess | +3.84% | +0.99% | +2.16% | +3.63% | +7.76% |

| Avoid driven by | n | mean excess | hit rate |
|---|---|---|---|
| loss-making latest quarter | 75 | +17.52% | 68% |
| weak growth, profitable (fundamentals < -0.25) | 588 | +3.49% | 53% |
| promoter pledge (ownership <= -0.4) | 264 | +5.30% | 55% |
| insider net selling | 59 | -5.75% | 42% |
| falling promoter holding | 142 | -0.52% | 51% |
| one negative source only | 277 | +7.23% | 56% |
| two or more negative sources | 423 | +3.66% | 53% |

| Action | n | mean excess return | hit rate (excess > 0) |
|---|---|---|---|
| AVOID | 700 | +5.08% | 54% |
| BUY | 1710 | +5.81% | 56% |
| WATCH | 3058 | +2.11% | 50% |


Config: v1-decision-rules
