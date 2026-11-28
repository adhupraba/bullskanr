# Portfolio-aware decisions: improvement plan

_Written 2026-11-27. Status: proposed. Extends Phase 6 of [IMPROVEMENT_PLAN.md](IMPROVEMENT_PLAN.md)._

## Goal

Give someone **new to the stock market** the best decision the app can justify for each stock: what to do, **how much**, and **why**. It should account for current trends, company news, world events, and the user's holdings (which may be empty). Every rule must stay explainable and, where possible, be measured by the backtest and the live track record.

Not investment advice. The app is personal decision support and should say so where it suggests amounts.

---

## 1. How it works today

The **outlook score** (results, news, world events, market mood, insider trades, ownership) is identical whether or not the user owns the stock. Holdings only change the **final action**:

| Situation | Rule (scoring config `v0-priors`, long-term horizon) |
|---|---|
| Not held | **Buy** if score ≥ 0.35 (higher in a risk-off market) and confidence ≥ 35%; **Avoid** if ≤ −0.25; otherwise **Watch** |
| Held | **Sell** if score ≤ −0.45 (confident); **Trim** if ≤ −0.25; **Add** if ≥ buy threshold (confident); otherwise **Hold** |
| Held, ≥ 15% of portfolio | Add becomes Hold |
| Held, ≥ 25% of portfolio and not strongly bullish | Hold becomes Trim |
| Big move already happened since the event (long-term horizon) | Sell→Trim, Trim→Hold, Buy→Watch, Add→Hold |
| Buy date known | Note on short-term (20%) vs long-term (12.5% above ₹1.25 lakh) capital-gains tax, and days until long-term |

Data used per holding: **number of shares, average buy price, first-bought date.**

## 2. Gaps for a beginner

| Gap | Effect today | Needed |
|---|---|---|
| No position sizing | "Buy" with no amount, the riskiest form of advice for a beginner | available cash or monthly investable amount |
| One risk level for everyone | Same thresholds and caps for a cautious saver and an adventurous trader | risk profile (short questionnaire) |
| Portfolio = only stocks entered in the app | Weights and caps can be badly wrong (other stocks, mutual funds, cash missing) | optional "invested elsewhere" amount, cash |
| Sector concentration ignored | Three IT stocks count as three independent bets | sector caps (sector already known per stock) |
| Single buy date per stock | Wrong long-term countdown and tax when bought in several lots | tax lots (date, qty, price) |
| No "is stock-picking worth it?" check | Low-confidence calls still produce Buy/Watch | index-fund comparison and nudge |
| No behavioural guardrails | Nothing stops panic selling or letting a winner grow into a huge position | explicit rules for both |
| No portfolio view | User can't see total value, mix or risk | portfolio screen |

## 3. What to collect (and what not to)

**Once, at onboarding (about 2 minutes; every answer editable later):**

| Question | Answers | Used for |
|---|---|---|
| How long can this money stay invested? | < 1 year / 1–3 years / 3–7 years / 7+ years | default horizon, thresholds |
| If your stocks fell 20% in a month, you would… | sell to stop the loss / wait / buy more | risk profile |
| What is this money for? | short-term goal / long-term wealth / learning with a small amount | risk profile, caps |
| How much have you invested in stocks before? | none / some / a lot | wording, guardrail strictness |
| Cash available for stocks now, and/or monthly amount | ₹ amounts | sizing |
| Invested elsewhere (stocks/funds not in this app) | ₹ amount, optional | true portfolio weights |
| Long-term gains already booked this financial year | ₹ amount, optional | tax notes near the ₹1.25 lakh exemption |

Answers map to **Cautious / Balanced / Adventurous**. The user sees and can override the result.

**Per holding:** lots (date, quantity, price), entered by hand or imported from a broker CSV. Number of shares and average price are derived from the lots.

**Deliberately not collected:** income, age, PAN, bank details, broker logins or API access. A read-only CSV import gives the precision without any of these.

**Privacy:** all portfolio data stays on the phone, as today. A hosted news model only ever receives public news text and company names.

## 4. Decision design

### 4.1 Risk profile → rules

| Parameter | Cautious | Balanced | Adventurous |
|---|---|---|---|
| Buy threshold (added to the config's value) | +0.10 | +0.00 | −0.05 |
| Trim / sell thresholds | trim earlier (+0.05) | config | config |
| Max per stock | 8% | 12% | 20% |
| Max per sector | 25% | 30% | 35% |
| First buy (share of the per-stock max) | 40% | 50% | 60% |
| Small or very volatile stocks | flagged, sized down 50% | sized down 25% | no change |

Values are priors. Phase E tunes them with portfolio simulations (see §6).

### 4.2 Portfolio value

`total = holdings at market price + cash available + invested elsewhere (if given)`

All caps and weights use this total, never just the stocks in the app.

### 4.3 Sizing

- **Buy (not held):**
  - `target% = max_per_stock × first_buy_share × strength × confidence_factor × volatility_factor`
  - `strength = clamp(0.5 + (score − buy_threshold) / (1 − buy_threshold), 0.5, 1)`
  - `confidence_factor = clamp(confidence / 0.7, 0.5, 1)`
  - `volatility_factor = clamp(median 60-day volatility of the watchlist / this stock's, 0.5, 1.2)`
  - `amount = min(target% × total, sector headroom, cash available)`, rounded down to whole shares. No suggestion below 1 share or ₹1,000.
- **Add:** same formula, minus what's already held, and never above the per-stock max.
- **Trim:** the amount that brings the stock back to its cap. If trimming on a bearish score, sell a third of the position (a configurable fraction).
- **Sell:** the whole position, with a lot-by-lot plan (§4.5).
- **Shown as:** "Buy about ₹15,000 (11 shares). Keeps RELIANCE at 9% and energy at 18% of your portfolio."

### 4.4 Beginner guardrails

| Rule | Behaviour |
|---|---|
| Low confidence (< 40%) or a weak edge | Message: "No clear edge. A Nifty 50 index fund is a simpler choice for this money." No Buy amount suggested. |
| Price fell a lot, fundamentals intact | Hold, with "Prices swing; the company's results are still solid." Never Sell on price alone. |
| Price fell and fundamentals worsened | Normal Trim/Sell logic, with the reasons listed. |
| Averaging down | Add only if results and news are not negative. Otherwise: "Don't add to a falling stock with weakening results." |
| Winner grew past its cap | Trim back to the cap ("lock in part of the gain, keep the rest"). |
| Many stocks in one sector | Portfolio warning, and Buy amounts reduced by sector headroom. |
| Onboarding | One-time reminder to keep emergency savings outside the market. |
| Not enough cash | Suggest the smallest sensible amount, or "wait for your next monthly amount". |

### 4.5 Tax-aware selling (lots)

- **Long-term lots first** when they're at a gain (12.5% vs 20%), within the remaining ₹1.25 lakh exemption for the year.
- **Short-term lots within 60 days of turning long-term:** suggest waiting if the outlook allows.
- **Loss-making lots:** note that selling them can offset other gains, with a reminder around January–March (tax-loss harvesting).
- **Rates** are kept in config so they can be updated when tax rules change.

## 5. Data model and UI changes

**Data**
- `holding_lots(id, symbol, date, qty, price, source, broker, importedAt)` replaces the single-row `holdings` (migration: one lot per existing holding).
- Sells from imported tradebooks reduce lots first-in-first-out.
- `profile` (settings): risk profile, horizon, cash, monthly amount, invested elsewhere, LTCG booked this year.
- Signal: add `suggestedQty`, `suggestedAmount`, `targetWeight`, `guardrail` (which rule fired).

**CSV import (read-only)**
- **Zerodha:** Console holdings export (symbol, quantity, average price) and tradebook (trade date, symbol, buy/sell, quantity, price). The tradebook gives the lots.
- **Groww and Upstox:** the same idea via a column-mapping screen that remembers the mapping.
- **Preview before saving,** with the differences from current holdings shown.

**Screens**
- **Onboarding:** five questions and a result card ("Balanced: max 12% per stock, 30% per sector"), skippable, editable in Settings.
- **Portfolio view (top of Stocks):**
  - total value, overall gain, today's move
  - sector mix bars, largest positions, cash
  - an overall risk level, and plain warnings ("62% of your money is in IT")
- **Stock detail:**
  - the verdict card shows the suggested amount and how it was sized ("why this amount")
  - the position card lists lots, with long-term countdowns per lot
- **Holding editor:** add/edit lots and import CSV.

## 6. Evaluation

- **Backtest (Phase 4 harness):** simulate a monthly-rebalanced portfolio for each risk profile from the same signals, starting from cash with monthly contributions. Report:
  - return vs a Nifty 50 index fund
  - worst drawdown
  - turnover
  - the share of time any cap is breached

  Tune the §4.1 priors on this, out of sample only.
- **Guardrail checks:** count how often each guardrail fired in the backtest, and whether those calls beat the alternative (e.g. "hold after a price drop with intact fundamentals" vs "sell").
- **Live track record (Phase 7):** add sizing outcomes to the existing hit rates: did suggested amounts keep caps, and how did suggested buys do vs the index?
- **Unit tests** for sizing, caps, lot accounting (FIFO), tax notes and CSV parsing (fixtures from each broker format).

## 7. Phases

| Phase | Scope | Depends on |
|---|---|---|
| **A** | Onboarding questionnaire, risk profile, cash and "invested elsewhere"; profile-adjusted thresholds and caps | — |
| **B** | Lots model + migration, manual lot editing, Zerodha/Groww/Upstox CSV import with preview | — |
| **C** | Sizing (§4.3), sector caps, suggested amounts on verdicts and notifications | A, B |
| **D** | Portfolio view, beginner guardrails (§4.4), index-fund nudge, tax-aware selling (§4.5) | C |
| **E** | Portfolio simulation in the backtest; tune profile parameters; sizing in the live track record | C, backtest harness |

Recommended order: **A → B → C → D → E**. A–C change the advice the most.

## 8. Open questions

1. **Minimum trade size:** is ₹1,000 / 1 share the right floor, or should it follow the user's monthly amount?
2. **Index-fund nudge:** name a generic "Nifty 50 index fund" only (recommended), or let the user pick their fund to compare against?
3. **Volatility sizing:** default on for every profile, or only Cautious and Balanced?
4. **Brokers to support first:** Zerodha only, or Zerodha, Groww and Upstox together?
