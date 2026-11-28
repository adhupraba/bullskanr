# BullSkanr: Improvement Plan (accuracy first)

_Written 2026-11-26. Owner: personal project. Status: proposed._

## 0. Goal and non-negotiables

**Goal:** the most accurate Buy / Add / Hold / Trim / Sell signals and stock rankings possible for the user's NSE watchlist and portfolio, including reactions to company, sector, macro and geopolitical events.

**Non-negotiables**
1. **The phone decides.** Scoring, portfolio rules and buy/sell decisions always run on the phone.
   - News can be read either by on-device Gemma or by a user-chosen **OpenAI-compatible hosted model** with the user's own API key (added 2026-11-27 after on-device reading proved too slow and hot). Default preset: Cloudflare Workers AI · `@cf/openai/gpt-oss-120b`.
   - Only public news text and company names are sent to the provider, never holdings.
   - Laptop tooling is for development only (backtests, evaluation).
2. **Accuracy beats speed.** A speed-up may change *when* an item is read, never *whether* it counts.
3. **Measured, not guessed.** Every weight, threshold and model choice must be justified by an out-of-sample measurement (gold set or backtest). Until then it's labelled a prior.
4. **Explainable.** Every signal decomposes into named components with source links.
5. **No silent regressions.** Deterministic inference plus snapshot tests: a change that alters outputs must be intentional and documented.

Not investment advice; for personal decision support.

---

## 1. Baseline (measured on Pixel 7 Pro, Nov 2026)

| Area | Today |
|---|---|
| Sources | NSE filings, results XBRL, insider (PIT), shareholding + pledge, bhavcopy prices, Google News per company, 11 outlet RSS feeds, 2 optional keyed APIs |
| Volume | 390 items over 3 runs for 3 stocks (Google News 340, NSE filings 39, outlet RSS 11) |
| Tagging coverage | **70 of 390 items (18%)** read by the model; cap 40 items per run |
| Model | Gemma 4 E4B (GPU): 19/20 event, 17/20 direction on 20 *synthetic* items; ~18.6 s/item with summary, ~11 s/item expected without. E2B: ~6 s/item but only 10/20 valid outputs |
| Scoring | Fundamentals 40%, News 30%, Insider 15%, Ownership 15%: **unvalidated priors** |
| Thresholds | BUY ≥ 0.35, TRIM ≤ −0.25, SELL ≤ −0.45, caps 15%/25%: **unvalidated priors** |

### Gaps (ranked by impact on accuracy)
| # | Gap | Impact |
|---|---|---|
| G1 | **Macro / geopolitical blind spot**: news that doesn't name the company is discarded | Misses oil shocks, tariffs, wars, RBI moves |
| G2 | **Weights and thresholds are guesses** | Ranking quality unknown |
| G3 | **Low news coverage (18%)** | News component built on a fraction of the evidence |
| G4 | **Duplicate stories counted many times** | Viral stories over-weighted |
| G5 | **No market context**: no momentum, India VIX, Nifty trend, or "already reacted" check | Late or contrarian-blind signals |
| G6 | **Only synthetic accuracy test** | Real-world tagging accuracy unknown |
| G7 | **Headline + snippet only** | Model may miss nuance in the article body |
| G8 | **EPS not adjusted for bonus/split** (e.g. HDFC Bank 2025 bonus) | Distorted EPS trend and P/E history |
| G9 | **No per-stock horizon** | Long-term holdings react to short-term noise |
| G10 | **No signal-vs-outcome tracking** | Can't detect drift or prove value |
| G11 | **No breaking-event detection** between scheduled runs | Up to ~12 h latency on major events |
| G12 | **No sector classification stored** | Needed for macro exposure and sector-relative features |

---

## 2. Phases at a glance

| Phase | Theme | Fixes | Changes predictions? | Est. effort |
|---|---|---|---|---|
| 1 | Lossless pipeline + full coverage | G3, G4 | Only the intended de-duplication fix | 1–2 days |
| 2 | Macro & geopolitical layer + market context | G1, G5, G11, G12 | Yes: new components | 2–3 days |
| 3 | Gold set: choose model and prompt by accuracy | G6, G7 | Yes: better tagging | 1–2 days + ~1.5 h of label review by the user |
| 4 | Backtest + walk-forward calibration | G2, G8 | Yes: tuned weights and thresholds | 4–6 days |
| 5 | New predictive features (only if they pass the backtest) | n/a | Yes, gated | 2–3 days |
| 6 | Decision & ranking layer | G9 | Yes | 2 days |
| 7 | Live tracking + drift monitoring | G10 | No (measurement) | 1–2 days |

Order: **1 → 2 → 3 → 4 → 5 → 6 → 7**. Phase 3 needs Phase 2's macro tagger to exist so macro items can be evaluated. Phase 4 needs Phase 3's chosen model to tag historical news.

---

## Phase 1: Lossless pipeline and full coverage

**Rule:** after this phase, given the same input data, signals must be identical to today's except for the documented de-duplication change.

### 1.1 Story clustering (G4)
- **New `stories` table:** `id, symbol, firstSeen, lastSeen, coverageCount, sourceTiers, representativeItemId, tag fields`. Items get a `storyId`.
- **Clustering:**
  - Normalise the title: lowercase, strip the " - Source" suffix, drop stop words and numbers' formatting.
  - Compute word-3-gram shingles and Jaccard similarity.
  - Join a story if Jaccard ≥ 0.6 against any member within ±72 h for the same symbol. A canonical URL match always joins.
- **Representative:** the member from the highest source tier (tie → longest body). The model reads only the representative, and its tag applies to the whole story.
- **Scoring change (intended):** news is scored per story, with weight × `min(1 + log2(coverage), 3)`. This replaces per-item counting, which over-weighted viral stories.

### 1.2 Priority queue (order only, nothing dropped)
`priority = tier(source) × eventBoost × relevance × coverageBoost × recency`
- **tier:** NSE filing 1.0; Reuters/ET/Mint/BS/BusinessLine/CNBC-TV18/Business Today/Moneycontrol 0.8; other news 0.5; aggregators/blogs (MarketsMojo, Kalkine, TradingKey, …) 0.3.
- **eventBoost:** ×2 for results / profit / order / acquisition / SEBI / pledge / upgrade / downgrade / guidance / buyback / dividend / promoter / resignation / fraud / default; ×0.5 for price-move narration ("shares rise x%", "outperforms market", options-activity posts).
- **relevance:** 1.0 if the company is named in the title, 0.5 otherwise (still read, just later).
- **coverageBoost:** `1 + log2(coverage)`. **recency:** `0.5^(ageHours/72)`.
- Important filings always go first. Macro stories (Phase 2) share the queue.

### 1.3 Throughput guarantee
- Scheduled runs get a **time budget** (default 12 min of tagging) instead of a fixed count.
- **Catch-up worker:** WorkManager with constraints charging + idle + battery-not-low. It drains the queue completely, typically overnight, and loads the model only once.
- The tagging window stays at 14 days, and the scoring window at 30 days.

### 1.4 Coverage awareness
- Per stock: `newsCoverage = taggedStories / storiesInWindow`.
- Confidence is multiplied by `0.5 + 0.5 × newsCoverage`.
- The UI shows "News read: 85%" on stock cards and the detail page.

### 1.5 Determinism and regression safety
- Greedy decoding (topK = 1, temperature 0, fixed seed) everywhere outside the Lab.
- **Snapshot tests:** recorded fixtures for 3 stocks (NSE JSON, XBRL, RSS, recorded model outputs) produce an expected signals JSON. CI (`./gradlew test`) fails on any diff.

### Acceptance
- ≥ 95% of in-window stories tagged within 24 h for 10 stocks.
- Snapshot tests green.
- The de-duplication delta is documented.

---

## Phase 2: Macro, geopolitical and market-context layer

### 2.1 Sources
- Keep the outlet-feed headlines that don't match any stock as **macro candidates** (about 500 per run, already fetched).
- **Google News macro queries** (India edition, last 2 days): Sensex Nifty; RBI policy; crude oil price; rupee dollar; US tariff India; H-1B visa; China economy; war / attack / conflict; sanctions; Union Budget / GST; monsoon; FII selling.
- **Official:** RBI press releases RSS.
- **NSE:**
  - India VIX and Nifty 50 / sector indices from `api/allIndices`.
  - FII/DII daily flows from `api/fiidiiTradeReact`.
  - All to be verified for reachability first, like the other NSE endpoints.
- **Sector per stock (G12):** the `smIndustry` field from announcements or `industry` from results, stored on `StockEntity`. The user can edit it.

### 2.2 Macro tagger (one model call per macro story)
Constrained JSON:
```json
{"factors":[{"factor":"crude_oil","direction":1,"magnitude":0.8}],
 "persistence":"transient|lasting","credibility":0.0-1.0,"india_relevance":0.0-1.0}
```
Factor enum (v1):
- `crude_oil`, `inr_usd`, `rates_india`, `rates_us`, `us_trade_policy`, `us_visa_policy`, `china_demand`
- `war_conflict`, `global_risk`, `domestic_policy_<sector>`, `commodity_metals`, `commodity_agri_monsoon`, `fii_flows`

### 2.3 Exposure table
- **Shape:** sector × factor sensitivity in [−1, 1], shipped as versioned JSON (`exposures_v1.json`). Per-stock overrides are allowed.
- **v1 values are documented priors**, e.g.:
  - IT: inr_usd −0.6 (a weaker rupee helps), us_visa −0.7, us_trade −0.5
  - Oil marketing companies: crude −0.8
  - Paints: crude −0.6
  - Airlines: crude −0.9
  - Defence: war +0.7
  - Banks: rates_india ±, global_risk −0.4
  - Metals: china_demand +0.7
- Phase 4 tunes these values from event studies.

### 2.4 Macro component per stock
`macro = Σ_factor exposure[sector, factor] × Σ_story shock(story, factor) × decay(age)`
- **Half-life:** transient 3 days, lasting 20 days.
- **Explanation:** "▼ crude +8% on Gulf strikes (Reuters, 6 h ago) → paints input costs".

### 2.5 Market regime component
- India VIX level and 5-day change, Nifty 50 drawdown from its 52-week high, 20-day Nifty trend, 5-day FII net flow.
- The result scales risk: in a risk-off regime, Buy needs a higher score and Trim/Sell a lower bar.

### 2.6 "Already reacted" check
- Stock return since the event vs its 60-day volatility.
- If the move is beyond 2σ in the event's direction, add the note "price already down 9% since event". The decision engine damps the Sell impulse for long-horizon holdings.

### 2.7 Breaking-event watcher
- Hourly WorkManager periodic job, with a network constraint and **no model**: fetch macro and company headlines and match against watch words (war, attack, missile, sanctions, tariff, ban, emergency rate, crash, fraud, raid, default, SEBI order).
- On a hit, start an expedited targeted run (tag only those stories, re-score the affected stocks) and send an alert if a holding's exposure-weighted shock passes the threshold.
- Battery budget: < 1% per day for the watcher.

### Acceptance
- Macro gold-set factor accuracy ≥ 80% (Phase 3).
- Alert latency ≤ 1 h.
- Exposure signs confirmed by the Phase 4 event study.

---

## Phase 3: Gold set (choose model and prompt by measured accuracy)

### 3.1 Dataset (about 200 real items, stored in `app/src/test/resources/gold/`)
- 110 company news items, a deliberate mix: results, orders, ratings, management, promoter actions, noise and price-narration, irrelevant mentions.
- 40 NSE filings, important and routine.
- 50 macro/geopolitical items.
- Collected with the app's own fetchers.
- **Labels:** direction (−1/0/+1), event type, materiality bucket (low/med/high), about-this-company (yes/no), and for macro items the factor(s) and direction. Drafted at development time by Claude from the article facts, then **reviewed and corrected by the user** (about 1.5 h). The reviewed version is the ground truth.

### 3.2 Harness
- Model tab, "Gold set" run on the phone.
- The same run on the laptop through `litertlm-jvm` with the same `.litertlm` file. Results must agree (checks determinism).

### 3.3 Experiments
| Variable | Options |
|---|---|
| Model | E4B-gpu, E2B-gpu (fix E2B's output failures first) |
| Input | headline + snippet vs **full article text** (fetch, extract readable text, truncate to ~1.2k tokens) |
| Prompt | current vs few-shot (6 Indian-market examples) vs few-shot + reasoning-free checklist |
| Decoding | constrained vs unconstrained JSON |
| Backend | GPU vs CPU (speed only) |

### 3.4 Metrics and decision rule
- **Metrics:**
  - direction accuracy and macro-F1 on event type
  - materiality rank correlation (Spearman)
  - relevance precision/recall
  - macro factor accuracy
  - valid-output rate
  - seconds per item
- **Decision:** choose the most accurate configuration. If two are within 2 points, the faster one wins. If full text wins but is too slow, use it only for top-priority items (filings and high-priority news).

---

## Phase 4: Backtest and walk-forward calibration (biggest accuracy payoff)

### 4.1 Historical dataset builder (laptop, `:backtest` Kotlin JVM module that reuses `domain/`)
- **Universe:** Nifty 200 constituents as of each rebalance date (avoids survivorship bias), plus the user's watchlist.
- **History:** 3 years:
  - NSE daily bhavcopy, India VIX, Nifty and sector indices
  - results XBRL, PIT insider, shareholding/pledge
  - **corporate actions** (bonus/split adjustment, G8)
- **News:** Google News date-bounded queries (`after:` / `before:`) per stock per week plus the macro queries. Rate-limited and cached. Clustered the same way as Phase 1. Tagged on the laptop with the chosen model (cached; runs over several nights).
- **Point-in-time discipline:** a signal at date *t* only sees data broadcast or published before *t*: filing broadcast time, news pubDate, bhavcopy of *t−1*. No look-ahead.

### 4.2 Calibration
- **Tuned:** component weights, decay half-lives, the BUY/ADD/TRIM/SELL thresholds, insider/ownership scaling, exposure table values, regime scaling.
- **Method:** walk-forward. Train on 24 months, test on the next 6, roll forward. Bayesian or grid search with a small number of parameters and regularisation toward the priors. **Only out-of-sample numbers are reported.**
- **Event study (for the exposure table):** for each major macro event (oil shocks, tariff announcements, conflicts, RBI surprises), measure sector excess returns over 1/5/20 days and fit the sensitivities.

### 4.3 Metrics
- **Rank IC:** Spearman of score vs forward excess return over Nifty at 21/63/126 days, with mean and t-stat.
- **Quintile spread:** top-minus-bottom.
- **Buy / Sell hit rates:** Buy = positive excess return, Sell = negative.
- Turnover, and drawdown when following the signals.
- **Ablation table:** IC with and without each component (fundamentals, news, insider, ownership, macro, regime).

### 4.4 Output and acceptance
- Tuned parameters go into **`scoring_config_vN.json`**, bundled in the app and shown in the Model tab. Nothing is hard-coded. Rollback is just the previous version.
- **Acceptance:** out-of-sample IC > 0 with t-stat > 2 at the primary horizon, and Buy beats Sell. A component that doesn't add out-of-sample IC gets weight 0, not a guess.

---

## Phase 5: New predictive features (each must pass the backtest gate)
| Feature | Definition |
|---|---|
| Price momentum | 12-1, 6-1, 3-month returns; distance from 52-week high |
| Volatility | 60-day realised volatility (also used for the "already reacted" σ) |
| Valuation vs own history | P/E percentile within its own 5-year range (EPS adjusted for corporate actions) |
| Earnings trend | multi-quarter YoY growth acceleration; margin trend over 4 quarters |
| Results surprise proxy | this quarter's YoY growth vs the trailing 4-quarter average growth |
| Sector-relative strength | stock return minus its sector index return |
| Institutional flow | change in FII/DII holding % from the shareholding XBRL categories |

Each feature is added only if out-of-sample IC improves in an ablation run, and the result is documented in the config changelog.

---

## Phase 6: Decision and ranking layer

> Portfolio-aware decisions (risk profile, position sizing, tax lots, beginner guardrails) are detailed in [PORTFOLIO_PLAN.md](PORTFOLIO_PLAN.md).

- **Per-stock horizon:** long-term (default) or swing.
  - Each horizon has its own tuned weights and decays from Phase 4.
  - Long-term damps transient macro and news; swing amplifies it.
- **Ranking screen:**
  - Watchlist sorted by **expected excess return**: score mapped to expected return with isotonic regression from the backtest.
  - Shows a confidence band and the news-coverage %.
- **Explanation waterfall:** each component's contribution to the final score, top drivers with links, and macro drivers with their exposure path.
- **Portfolio rules:** concentration caps and STCG/LTCG timing stay as they are, but become configurable.
- **Alerts:**
  - action change
  - breaking event affecting a holding
  - new results filed for a holding
  - "already reacted" warnings

---

## Phase 7: Live tracking and drift control
- **Signal ledger:** every signal with its price and timestamp. Outcomes filled in at 1/3/6 months from bhavcopy.
- **"Track record" screen:** hit rates by action, IC on your own stocks, and a comparison against the backtest expectation.
- **Drift monitor:** if the rolling 6-month live IC falls below the backtest's lower confidence bound, the app flags it. Phase 4 is then re-run on the laptop (quarterly anyway) and a new config version ships.

---

## Cross-cutting

| Concern | Plan |
|---|---|
| Determinism | Greedy decoding, fixed seed, snapshot tests (Phase 1.5) |
| Battery / performance | Tagging while charging or idle; hourly watcher < 1%/day; scheduled run ≤ 15 min; release build with baseline profiles |
| Source health | Per-source success/failure counters on the Schedule tab; NSE endpoint changes surface as warnings, not silent gaps |
| Data correctness | Corporate-action adjustment; point-in-time timestamps; XBRL parser tests per filer type (bank, NBFC, insurer) |
| Privacy | On-device only; laptop tooling only fetches public data |
| Testing | Unit tests per scorer; migration tests; gold-set regression thresholds; backtest reproducibility (seeded) |

---

## Risks and mitigations
| Risk | Mitigation |
|---|---|
| Historical news is hard to get at scale (Google News rate limits, link rot) | Cache aggressively; weekly sampling plus story clustering; accept a smaller news history and let the backtest down-weight news if it adds no IC |
| Laptop tagging of historical news is slow (tens of thousands of stories) | Cluster first; tag only representatives; run over several nights; tag the smaller universe first |
| Overfitting during calibration | Few parameters, regularisation toward priors, walk-forward, out-of-sample-only reporting, ablations |
| Look-ahead bias | Strict point-in-time timestamps; unit tests that assert no future data is used |
| Wrong macro exposure priors | Event-study tuning; per-stock overrides; macro weight set by backtest (can be 0) |
| Small model misreads geopolitics | Gold-set macro accuracy gate; full-text input for top items; credibility and persistence fields; market-reaction check |
| NSE blocks or endpoints change | Isolated adapters, health counters, cached last-good data, user-visible warnings |
| Events are priced in before the app runs | Hourly watcher; "already reacted" check; horizon-aware damping. The app recognises and explains events; it doesn't foresee them |

---

## Decisions needed from the user
1. **Backtest universe:** Nifty 200 + watchlist (recommended, enough data for statistics) or watchlist only (too few stocks for reliable tuning).
2. **History length:** 3 years (recommended).
3. **Default horizon:** long-term (recommended) or swing.
4. **Gold-set review:** about 1.5 h to correct about 200 drafted labels.
5. **Laptop time:** OK to run historical tagging overnight on the dev laptop for a few nights.
