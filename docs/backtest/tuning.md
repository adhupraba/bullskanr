# Walk-forward weight tuning (horizon 63 trading days)

Search space: 220 weight mixes over [fundamentals, insider, ownership, regime] (news/macro keep their prior share).

| Test window | best train IC | weights (fund/insider/own/regime) | OOS IC tuned | OOS IC prior |
|---|---|---|---|---|
| 2024-12-02 … 2025-05-02 | 0.093 | 0.9/0.0/0.1/0.0 | -0.052 | -0.047 |
| 2025-06-02 … 2025-11-03 | 0.038 | 0.9/0.0/0.1/0.0 | 0.062 | 0.069 |
| 2025-12-01 … 2026-05-04 | 0.037 | 0.9/0.0/0.1/0.0 | 0.094 | 0.090 |
| 2026-06-01 … 2026-10-01 | 0.040 | 0.9/0.0/0.1/0.0 | 0.063 | 0.083 |

**Out-of-sample mean IC:** tuned 0.042 vs prior 0.049 over 4 test windows (training stops 3 months before each test window, so no forward return overlaps it).

Weights that would ship (last window's pick, tested out of sample): fundamentals 0.9, insider 0.0, ownership 0.1, regime 0.0.

Recommendation: **keep priors** (tuned weights did not beat them by 0.005 out of sample, overall and in the last window).
