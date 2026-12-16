# Verification

## v3.18.0 (synced from X Enhanced v4.1.0 — 2026-12-17)

- **Bundle**: `patches-3.18.0.mpp` (`13,905,663` bytes), **227 patches total** (**79** NewX for `12.48.1–12.51.0-prod.01`, **77** legacy Twitter, **73** Instagram).
- **Synced NewX unit & lint verification (Colab)**:
  - `:extensions:newx:testDebugUnitTest`: **649 / 649 passed** (`78` classes, `0` failures, `0` errors, `0` skipped).
  - `:patches:test`: **154 / 154 passed** (in unified source prior to sync).
  - `:extensions:newx:lintRelease`, `:patches:animalsnifferMain`, `:patches:checkExtensionDescriptors` (`235` refs / `6,813` classes / `39,803` methods), and `:patches:lintNewxResolvers`: all passed.
- **Real Morphe Patcher (`validate = true`) against stock X `12.51.0-prod.01`**:
  - `main`: **73 / 73 applied**, `failed = 0`, 21 DEX files, `regErrors = 0`, `reachableUnpatched = 0`, `1,094 / 1,094` ARSC strings (`appInit = 1`, `detailInitial = 2`, `detailLabel = 1`, `videoCalls = 4`, `nestedCalls = 1`, `nestedGet = true`, `readAllEntities = true`).
  - `clone-xenhanced`: **75 / 75 applied**, `failed = 0`, 21 DEX files, `regErrors = 0`, `reachableUnpatched = 0`, `1,094 / 1,094` ARSC strings (`bakedUrl = true`).
  - `alt` (`NewX: Restore Twitter branding` + `NewX: Clone`): **2 / 2 applied**, `failed = 0`, 5 DEX files, `regErrors = 0`, `reachableUnpatched = 0`, `1,094 / 1,094` ARSC strings.
  - `mount`: **72 / 72 applied**, `failed = 0`, 20 DEX files, `regErrors = 0`, `reachableUnpatched = 0`, `1,094 / 1,094` ARSC strings.

## Historical record — v3.13.0-dev.3

This page records how the `v3.13.0-dev.3` release was verified against stock X `12.51.0-prod.01`.

## Build

- Command: `./gradlew buildAndroid generatePatchesList`
- Result: `BUILD SUCCESSFUL`
- Bundle: `patches-3.13.0-dev.3.mpp`
- Manifest: `Version: 3.13.0-dev.3`, `Patcher-Version: 2.8.2`

## Patch application

- Target: stock X `12.51.0-prod.01` (`versionCode 312510001`)
- Command: `morphe-cli patch --patches patches-3.13.0-dev.3.mpp X-12.51.0-prod.01.apk`
- Result: **55 / 55 NewX patches applied**, 0 failures, 84.2 seconds
- Patched APK: `X-12.51.0-prod.01-patched.apk`

## APK signature

```
apksigner verify --print-certs X-12.51.0-prod.01-patched.apk
Signer #1 certificate DN: CN=Morphe
Signer #1 certificate SHA-256 digest: 9c5a0219a3379de6081b1d2a68aee0bc517134f47dd81465041c182d5b1de929
```

## Bundle resolution

```
morphe-cli list-patches --patches https://github.com/mjyoke1111/x-enhanced
→ bundle (main) → v3.13.0-dev.3
→ Resolved patches (v3.13.0-dev.3)
```

## Checksums

See `SHA256SUMS` in the release assets.
