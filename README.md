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
scripts/install.sh    # build and install the dev app on the USB-connected phone (keeps its data)
./gradlew spotlessApply   # format all code
```

Local builds are a separate **dev app** ("BullSkanr Dev", `dev.bullskanr.dev`, signed with the debug key), installed
beside the **prod app** from GitHub Releases ("BullSkanr", `dev.bullskanr`, signed with the release key). Each has
its own data, and neither can update or replace the other.

Code layout, conventions and rules for contributors and coding agents: [AGENTS.md](AGENTS.md).
Release history: [CHANGELOG.md](CHANGELOG.md).
Plans: [docs/IMPROVEMENT_PLAN.md](docs/IMPROVEMENT_PLAN.md), [docs/PORTFOLIO_PLAN.md](docs/PORTFOLIO_PLAN.md).
Open bugs and security gaps from the full review, worked in batches: [docs/REVIEW_ISSUES.md](docs/REVIEW_ISSUES.md).

## Releases & CI

- **CI ([.github/workflows/ci.yml](.github/workflows/ci.yml))**: runs Spotless/ktlint formatting checks, unit tests across `:core`, `:tools`, and `:app`, Android Lint, and unsigned split release verification on pushes and PRs to `main`.
- **GitHub Releases ([.github/workflows/release.yml](.github/workflows/release.yml))**: triggered by `v*.*.*` tags (or manual dispatch). It verifies that `APP_VERSION_NAME` in [gradle.properties](gradle.properties) matches the tag, confirms [CHANGELOG.md](CHANGELOG.md) has non-empty release notes for that version, requires formatting, all tests, and lint to pass first, and only then builds, `apksigner`-verifies, and attaches signed `arm64-v8a`, `x86_64`, and `universal` APKs plus `SHA256SUMS.txt` using repository secrets:
  - `SIGNING_KEYSTORE_BASE64` — base64-encoded release `.jks`/`.keystore` (`base64 -w0 release.jks`)
  - `SIGNING_KEYSTORE_PASSWORD`
  - `SIGNING_KEY_ALIAS`
  - `SIGNING_KEY_PASSWORD`
- **Preparing a new version**: add notes under `## [Unreleased]` in [CHANGELOG.md](CHANGELOG.md), run `scripts/release.sh <semver>` (updates `CHANGELOG.md`, bumps `gradle.properties`, runs checks, commits, and tags), then push `main` and the `v<semver>` tag.

## On-device model

Download it from the **Model** tab (Hugging Face, no account; about 3 GB, Wi-Fi only by default), or copy a
`.litertlm` file to the phone and use **Import .litertlm file**, or push it over USB:

```sh
adb push gemma-4-E4B-it-gpu.litertlm /sdcard/Android/data/dev.bullskanr/files/models/
```

(For the dev app, use `/sdcard/Android/data/dev.bullskanr.dev/files/models/`.)

Then tap **Rescan** on the Model tab. A file with a catalog name (like the one above) must be the official file: it
is checked against the catalog's SHA-256 once, before its first load. Any other file is only used after you select it
on the Model tab. The GPU backend is fastest; its first load compiles kernels and is slow.
The Model tab also has optional benchmarks (synthetic fixtures, live headlines, a labelled gold set).

## License

Released under the [MIT License](LICENSE). You can freely use, modify, fork, distribute, and build on this project for personal or commercial purposes.

## License

Released under the [MIT License](LICENSE). You can freely use, modify, fork, distribute, and build on this project for personal or commercial purposes.
