# Installing X Enhanced

## Requirements

- Android device running Android 12+ (X `12.51.0-prod.01` requires `minSdk 32`)
- [Morphe Manager](https://morphe.software) installed
- Stock **X `12.51.0-prod.01`** APK (from APKMirror or APKPure)

## Option A — Morphe Manager

1. Add X Enhanced as a patch source:

   <https://morphe.software/add-source?github=mjyoke1111/x-enhanced&name=X%20Enhanced>

2. Open Morphe Manager and tap the **X** app icon.
3. Select the stock X `12.51.0-prod.01` APK when prompted.
4. Enable the patches you want. The 55 NewX patches are compatible with `12.51.0-prod.01`.
5. Tap **Patch** and wait for completion.
6. Install the patched APK.

> Do not split, unpack, or modify the APK before patching. Morphe patches APKM/APK directly.

## Option B — Pre-patched APK

1. Download `X-12.51.0-prod.01-patched.apk` from the
   [latest release](https://github.com/mjyoke1111/x-enhanced/releases/latest).
2. Verify the checksum (see below).
3. Uninstall any existing X installation signed with a different key, then install the APK.
   If you want to keep both, enable **NewX: Clone** when patching.

### Verify checksums

```bash
curl -fsSLO https://github.com/mjyoke1111/x-enhanced/releases/latest/download/SHA256SUMS
curl -fsSLO https://github.com/mjyoke1111/x-enhanced/releases/latest/download/X-12.51.0-prod.01-patched.apk
sha256sum -c SHA256SUMS
```

## Option C — Morphe CLI

```bash
java -jar cli.jar patch \
  --patches patches-3.13.0-dev.3.mpp \
  X-12.51.0-prod.01.apk
```

## Troubleshooting

- **Signature mismatch on install:** uninstall the previous X build, or patch with
  **NewX: Clone** enabled.
- **Patch source not resolving:** confirm the repository is reachable and that
  `patches-bundle.json` is on `main`.
- **Patch fails on a different X version:** X Enhanced targets `12.51.0-prod.01`. Other versions
  may work but are not verified by this repository.
