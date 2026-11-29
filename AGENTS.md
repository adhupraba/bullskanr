# BullSkanr: guide for agents and contributors

Personal Android app for NSE stocks. It reads public data (NSE filings, results, insider trades, shareholding,
news, world events), has a language model tag the news, scores every tracked stock with explainable rules, and
suggests Buy / Add / Hold / Trim / Sell / Watch / Avoid.

## Non-negotiable rules

- **Privacy:** the portfolio, holdings and decisions never leave the phone. A hosted model only ever receives
  public news text and company names. API keys are stored per provider, encrypted with the Android Keystore
  (`data/SecretStore`), never logged or shown again.
- **Formatting is automatic and enforced.** Never hand-format; run the formatter (below). `./gradlew check` fails on
  unformatted code.
- **Every DB schema change** bumps `AppDatabase.version`, adds a migration (prefer `AutoMigration`), and keeps the
  exported schema in `app/schemas/`. Never use destructive fallback for v3+.
- **Versions live only in `gradle/libs.versions.toml`.** Build files reference `libs.*`.
- Not investment advice: keep wording to "suggestions".

## Commands

| What | Command |
|---|---|
| Format everything | `./gradlew spotlessApply` |
| Format some files (fast, no Gradle) | `scripts/ktlint.sh --format path/to/File.kt` |
| Everything that must pass | `scripts/check.sh` (`--fix` formats first) |
| Unit tests only | `./gradlew :core:test :tools:test :app:testDebugUnitTest` |
| Install the dev app on the USB phone (keeps its data) | `scripts/install.sh` |
| Drive the phone (dump, tap, screenshot) | `scripts/device/ui.py` |

`scripts/env.sh` picks the JDK: this machine's `~/.gradle/gradle.properties` may point at a removed Android Studio
JBR, so plain `./gradlew` can fail; the scripts pass `-Dorg.gradle.java.home=/snap/android-studio/current/jbr`.
Claude Code formats every Kotlin file it edits through the hook in `.claude/settings.json`.

## Modules

| Module | What | Rule |
|---|---|---|
| `:core` | Pure Kotlin/JVM: scoring engine, parsers, prompts, taggers, hosted engine, evaluators | No Android imports. Put logic here when it can be unit-tested without a device. |
| `:app` | Android: Room, WorkManager, Compose UI, on-device LiteRT-LM engine, data sources | Thin glue over `:core`. |
| `:tools` | Laptop-only: history download, backtest, weight tuning | Never shipped. |

## Where things are (`:app`, package `dev.bullskanr`)

```
BullSkanrApp, AppGraph      app start; AppGraph = lazy manual DI (db, settings, config, secrets, engines)
MainActivity                setContent { BullSkanrTheme { AppScaffold() } }
data/                       Settings (prefs), SecretStore (keys), StockRows (joined rows for the UI)
  db/                       Room: *Entities.kt and *Daos.kt grouped by domain, AppDatabase (version, migrations)
  sources/news, nse, net/   public data clients (Google News, outlet RSS, NSE API, shared OkHttp)
ml/engine, ml/models        on-device Gemma (LiteRT-LM), model catalog and downloads
pipeline/                   one analysis run
  AnalysisPipeline          orchestrates a run (modes: FULL, CATCH_UP, WATCH), run log, lock
  NewsFetcher               news + filings → stories (web searches parallel, NSE sequential)
  CompanyFilings            insider trades, ownership/pledges, quarterly results (XBRL)
  MarketData                prices, indices, FII/DII flows
  TaggingService            reads stories: hosted model in batches, switches to the phone mid-run when usage runs out
  ScoringService            scores every stock, stores signals, alerts
  Rescorer                  re-evaluates latest verdicts from stored data after holding/horizon/sector edits
  EngineProvider            builds the chosen hosted/on-device engine; per-provider keys and models
work/                       WorkManager: RunScheduler (alarms, periodic jobs), AnalysisWorker, Notifier,
                            WorkProgress (progress keys), WorkStatus (run/job status flows for the UI)
ui/                         AppScaffold (tabs + detail navigation)
  theme/ components/ format/  shared theme, layout pieces (ScreenList, SectionCard, Hint…), text formatting/labels
  stocks/ detail/ schedule/ model/   one package per screen: <Name>Screen + ViewModel(s) + one file per card
```

`:core` packages: `domain/` (scoring, decisions, dates, sectors, news clustering, macro), `domain/engine/`
(SignalEngine, ScoringConfig), `ml/engine/` (LlmEngine; OpenAiCompatEngine with ChatCompletions wire format, HostedErrors, WireCaps; Providers, HostedModels),
`ml/tagger/` (prompts, schemas, parsers, batch/item/macro taggers), `eval/` and `lab/` (gold set, metrics).
Scoring parameters: `core/src/main/resources/scoring_config.json` (versioned).

## Data flow

```
RunScheduler (alarm / Analyse now / periodic) → AnalysisWorker → AnalysisPipeline
  → NewsFetcher, CompanyFilings, MarketData → Room
  → TaggingService (hosted model → phone fallback) → Room
  → ScoringService → signals in Room → Notifier
Room Flows → ViewModel StateFlows → Compose screens
AnalysisWorker progress (step + model in use) → WorkManager → WorkStatus → Stocks status strip, Schedule tab
```

## Code conventions

- **Screens:** `XScreen(…, modifier, vm: XViewModel = viewModel())` collects state once and passes plain values
  and callbacks down. Cards never take a ViewModel; when a card needs many callbacks it takes an interface the
  ViewModel implements (see `HostedModelActions`). Composables take a `modifier` and are `internal` unless shared.
- **ViewModels:** expose `StateFlow`s built with `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), …)`;
  sort, filter and join in the ViewModel (off the main thread for heavy work), not in composition.
- **Motion:** use the tokens and transitions in `ui/theme/Motion.kt` (`Motion.sharedAxisX`, `tabSlide`,
  `rememberReveal`). Animate only what answers a user action or shows a change, and keep `animationsOff()` (system
  "Remove animations") instant. Hero (shared-element) transitions use `Modifier.heroContainer` / `heroText` with
  `HeroKeys` (`ui/components/Hero.kt`); the same key must appear on both screens. Back from the stock page is
  handled by AppScaffold's `PredictiveBackHandler`, so screens under it must not add their own `BackHandler`.
- **Coroutines:** network and disk work is suspend + `Dispatchers.IO` inside the client; never block the main thread.
  Bound parallelism with a `Semaphore`. NSE requests stay sequential (it paces clients).
- **Readability:** imports instead of fully-qualified names; named constants instead of magic numbers; KDoc on
  every public class and non-obvious function, saying why as well as what; one concern per file; files under ~300 lines.
- **Errors in a run:** wrap each data source in `RunLog.attempt("label") { … }` so one failing source becomes a
  warning, not a failed run.
- **Regex on Android:** always escape literal `{` and `}` (`\{`, `\}`). Android's ICU regex engine rejects an
  unescaped `}` that the desktop JVM accepts, so unit tests pass and the app crashes.
- **Tests:** pure logic goes in `:core` with unit tests (`core/src/test`); fixtures for provider replies are
  one-line JSON strings.

## Validating on the phone

The user validates on a USB-connected Pixel; install the dev app yourself with `scripts/install.sh` and drive it with
`adb` (`uiautomator dump`, `screencap`, `input tap/text`). Two separate apps exist, each with its own data:

| | App id | Name | Signed with | Built by |
|---|---|---|---|---|
| Prod | `dev.bullskanr` | BullSkanr | release key (GitHub secrets) | GitHub Release workflow (`release` build type) |
| Dev | `dev.bullskanr.dev` | BullSkanr Dev | this laptop's debug key | `scripts/install.sh` (`dev` build type; `debug` and `profiling` use the dev id too) |

The dev build is optimised like release and is not debuggable (no `run-as`). Never install a local build as
`dev.bullskanr`: a different key there blocks every GitHub Release update until the prod app is uninstalled.
The phone holds the user's real data and settings: note the Model tab state first and restore anything you change.
Run logs (Schedule → Recent runs → Show steps; "Show technical log" for raw text) are the evidence for pipeline
changes. Helpers: `scripts/device/ui.py` (dump, tap, swipe, screenshots) and `scripts/device/frames.py`
(frame-by-frame view of an animation).
