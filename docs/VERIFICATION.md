# Verification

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
