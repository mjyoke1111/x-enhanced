<div align="center">

<img src="docs/brand/banner.png" alt="X Enhanced — Morphe patch bundle for X (Twitter)" width="100%" />

# X Enhanced

**A production-grade Morphe patch set for X (Twitter).** Tuned for X `12.51.0-prod.01` and Instagram · 205 patches · built on [Piko](https://github.com/crimera/piko) · GPL-3.0

<p>
  <a href="https://github.com/mjyoke1111/x-enhanced/releases/latest"><img src="https://img.shields.io/github/v/release/mjyoke1111/x-enhanced?style=for-the-badge&label=release&color=22D3EE" alt="Latest release" /></a>
  <a href="https://github.com/mjyoke1111/x-enhanced/releases"><img src="https://img.shields.io/github/downloads/mjyoke1111/x-enhanced/total?style=for-the-badge&label=downloads&color=34D399" alt="Total downloads" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-A78BFA?style=for-the-badge" alt="GPL-3.0" /></a>
  <a href="https://github.com/mjyoke1111/x-enhanced/stargazers"><img src="https://img.shields.io/github/stars/mjyoke1111/x-enhanced?style=for-the-badge&color=FBBF24" alt="Stars" /></a>
</p>

<p>
  <a href="https://morphe.software/add-source?github=mjyoke1111/x-enhanced&name=X%20Enhanced">
    <img src="docs/brand/add-to-morphe.png" alt="Add X Enhanced to Morphe Manager" height="56" />
  </a>
</p>

<p>
  <a href="https://buymeacoffee.com/mjyoke1111"><img src="https://img.shields.io/badge/Buy%20me%20a%20coffee-FFDD00?style=for-the-badge&logo=buymeacoffee&logoColor=black" alt="Buy me a coffee" /></a>
  <a href="https://github.com/mjyoke1111/mjyoke-morphe-patches"><img src="https://img.shields.io/badge/all%20sets-one%20source-7C3AED?style=for-the-badge" alt="MJYOKE1111 Patches" /></a>
  <a href="https://github.com/mjyoke1111/x-enhanced/network/members"><img src="https://img.shields.io/github/forks/mjyoke1111/x-enhanced?style=for-the-badge&color=38BDF8&label=Forks" alt="GitHub Forks"></a>
</p>

</div>

## What it is

Every patch here is upstream Piko code, compiled with the resolver updates X `12.51.0-prod.01`
and Instagram need and verified against the stock APK. Nothing is rewritten or rebranded — see
[`CREDITS.md`](CREDITS.md).

## Install

Tap **Add to Morphe** above, or paste this into **Morphe Manager → Sources → Add remote**:

```
github.com/mjyoke1111/x-enhanced
```

Use the complete stock APK/APKM, enable the patches you want, then patch and install.
Full steps: [`docs/INSTALL.md`](docs/INSTALL.md).

## What you get

- **Timeline** — ads and promos removed, following-only feed, keyword and topic filters
- **Media** — inline downloads with format picker, GIF remux, gallery cache tools
- **Translation** — Google, FxTwitter, DeepL, LibreTranslate or your own OpenAI-compatible endpoint
- **Navigation** — drawer editor, tab customisation, bookmark folders, deep-link routing
- **Control** — feature-flag switches, vanity and handle tools, exportable settings
- **Settings screen** inside X, with backup and restore

Full list: [`PATCHES.md`](PATCHES.md).

## Performance & Reliability Hardening

- **Instagram hot-path & concurrency fixes**: Cached the reflective `A00(long)` `Method` handle in `DeveloperOptionsItem` and unboxed `paramId` (`Long.toString`) to eliminate per-flag-check reflection and boxing; replaced racy non-volatile `HashMap` fields in `HookFlags` with `volatile ConcurrentHashMap` snapshots plus an empty-map fast path; bounded `CustomFont.drawsTextCache` to `MAX_CACHED_SUBSTITUTIONS` (256) with `volatile` typeface state; capped `InstantsVaultActivity.fetch` reads at 16 MiB; guaranteed `HttpURLConnection.disconnect()`, UTF-8 encoding, and main-thread toasts in `InstaUtils.downloadFile`.
- **X / Twitter / NewX reliability & hot-path fixes**: Hoisted `Video.RESOLUTION_PATTERN` with null checks; moved `TweetInfoAPI.fetchStatusById` HTTP I/O off the global lock with a 256-entry bounded LRU cache and bounded interrupt-safe waits; added connect/read timeouts, UTF-8 decoding, try-with-resources stream closing, and `finally { disconnect(); }` in `FxTwitterTranslate`, `GTranslate`, `GTranslateV2`, `ReaderModeFragment`, and `ReaderModeUtils`; marked `UpdateFont` typefaces and `FxTwitterTranslate.PROVIDER_NAME` `volatile`; hardened `CustomCrashHandler` and `NewXCrashHandler` against re-entrancy, `Throwable` failures, and null/self handlers.
- **Verified benchmarks & JUnit tests** (**18 / 18** passing):
  - Instagram MobileConfig `DeveloperOptionsItem` resolution (200k lookups): **83.77 ms → 33.73 ms (2.48x)**
  - Twitter `Video.parseResolution` (200k lookups): **113.26 ms → 45.91 ms (2.47x)**

## Stock-first

Nothing changes until you switch it on, and every toggle reverts without reinstalling.

## Documentation

[Patch catalog](PATCHES.md) · [Changelog](CHANGELOG.md) · [Credits](CREDITS.md) ·
[Contributing](CONTRIBUTING.md) · [Issues](https://github.com/mjyoke1111/x-enhanced/issues)

## Patch catalog

Generated from [`patches-list.json`](patches-list.json) on every release.

<!-- PATCHES_START -->
<!-- PATCHES_END -->

## Support

<p align="center">
  If <strong>X Enhanced</strong> saves you time, consider supporting ongoing development:
</p>
<p align="center">
  <a href="https://buymeacoffee.com/mjyoke1111" target="_blank" rel="noopener noreferrer">
    <img src="https://cdn.buymeacoffee.com/buttons/v2/default-yellow.png" alt="Buy Me a Coffee" height="48">
  </a>
</p>
