# BullSkanr

A personal Android app for NSE stocks. For the stocks you hold or watch, it reads public data (NSE filings,
quarterly results, insider trades, shareholding and pledges, news and world events), has a language model tag the
news, scores each stock with explainable rules, and suggests Buy / Add / Hold / Trim / Sell / Watch / Avoid.
Suggestions are decision support, not investment advice.

- **News reading:** Gemma 4 E4B on the phone (LiteRT-LM), or a hosted OpenAI-compatible model with your own key
  (Cloudflare Workers AI, Groq, Gemini, OpenRouter, Mistral, OpenAI, or a custom URL). If the hosted model's usage
  runs out mid-run, the phone reads the rest.
- **Privacy:** holdings and decisions never leave the phone; a hosted model only receives public news text.
  Keys are stored per provider, encrypted with the Android Keystore.
- **Runs:** at scheduled times, on "Analyse now", hourly for breaking news, and a backlog catch-up while charging.

## Build, test, install

```sh
scripts/check.sh      # format check, unit tests, release build
scripts/install.sh    # build and install the release APK on the USB-connected phone (keeps data)
./gradlew spotlessApply   # format all code
```

Code layout, conventions and rules for contributors and coding agents: [AGENTS.md](AGENTS.md).
Plans: [docs/IMPROVEMENT_PLAN.md](docs/IMPROVEMENT_PLAN.md), [docs/PORTFOLIO_PLAN.md](docs/PORTFOLIO_PLAN.md).
Open bugs and security gaps from the full review, worked in batches: [docs/REVIEW_ISSUES.md](docs/REVIEW_ISSUES.md).

## On-device model

Download it from the **Model** tab (Hugging Face, no account; about 3 GB, Wi-Fi only by default), or copy a
`.litertlm` file to the phone and use **Import .litertlm file**, or push it over USB:

```sh
adb push gemma-4-E4B-it-gpu.litertlm /sdcard/Android/data/dev.bullskanr/files/models/
```

Then tap **Rescan** on the Model tab. A file with a catalog name (like the one above) must be the official file: it
is checked against the catalog's SHA-256 once, before its first load. Any other file is only used after you select it
on the Model tab. The GPU backend is fastest; its first load compiles kernels and is slow.
The Model tab also has optional benchmarks (synthetic fixtures, live headlines, a labelled gold set).
