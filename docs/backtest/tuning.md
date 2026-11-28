# Walk-forward weight tuning (horizon 63 trading days)

Search space: 220 weight mixes over [fundamentals, insider, ownership, regime] (news/macro keep their prior share).

| Test window | best train IC | weights (fund/insider/own/regime) | OOS IC tuned | OOS IC prior |
|---|---|---|---|---|
| 2024-12-02 … 2025-05-02 | 0.073 | 0.9/0.0/0.1/0.0 | -0.054 | -0.046 |
| 2025-06-02 … 2025-11-03 | 0.030 | 0.9/0.0/0.1/0.0 | 0.069 | 0.086 |
| 2025-12-01 … 2026-05-04 | 0.042 | 0.7/0.0/0.3/0.0 | 0.094 | 0.095 |
| 2026-06-01 … 2026-10-01 | 0.052 | 0.8/0.0/0.2/0.0 | 0.053 | 0.060 |

**Out-of-sample mean IC:** tuned 0.040 vs prior 0.049 over 4 test windows.

Full-sample best weights: fundamentals 0.6, insider 0.2, ownership 0.2, regime 0.0.

Recommendation: **keep priors** (tuned weights did not beat them out of sample).
