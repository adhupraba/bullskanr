# Changelog

All notable changes to BullSkanr are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.0.1] - 2026-11-30

### Added

- Separate dev app for local builds: "BullSkanr Dev" (`dev.bullskanr.dev`, signed with the debug key) installs beside the prod app with its own data; `scripts/install.sh` builds and installs it.

### Changed

- Prod builds (`dev.bullskanr`) are signed only with the release key; local builds can no longer use the prod app id.
- `scripts/install.sh` installs for the phone's current user only, so no copy lingers in other users after an uninstall.

### Fixed

- GitHub Release APKs failing to install (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`) over a locally built, debug-signed copy of the app, including one left installed in another user on the phone.

## [1.0.0] - 2026-11-29

### Added

- NSE public data ingestion pipeline for corporate filings, XBRL quarterly results, insider trades, shareholding and pledge updates, market prices, benchmark indices, FII/DII flows, and stock/macro news.
- Privacy-first dual-mode news tagging: on-device Gemma 4 E4B / E2B (LiteRT-LM GPU/CPU) with Hugging Face SHA-256 verification and local `.litertlm` import, plus optional hosted OpenAI-compatible providers (Cloudflare Workers AI, Groq, Google Gemini, OpenRouter, Mistral, OpenAI, custom URL) with automatic mid-run phone fallback when usage runs out.
- Explainable deterministic scoring engine (`Buy` / `Add` / `Hold` / `Trim` / `Sell` / `Watch` / `Avoid`) with configurable horizon profiles, factor breakdown, and stored-data rescoring after holding edits.
- Material 3 Jetpack Compose UI covering `Stocks`, stock detail with multi-range (`1M` / `3M` / `1Y`) price charts and high-impact news markers, `Schedule` run logs, and `Model` setup & benchmarks.
- Hardware-backed Android Keystore encryption for provider API keys; holdings and suggestions never leave the device.
- Lean release builds with `arm64-v8a`, `x86_64`, and `universal` APKs, ART Baseline Profiles, R8 shrinking/obfuscation, and CI/GitHub Release workflows.
- Open-source [MIT License](LICENSE).

[Unreleased]: https://github.com/adhupraba/bullskanr/compare/v1.0.1...HEAD
[1.0.1]: https://github.com/adhupraba/bullskanr/compare/v1.0.0...v1.0.1
[1.0.0]: https://github.com/adhupraba/bullskanr/releases/tag/v1.0.0
