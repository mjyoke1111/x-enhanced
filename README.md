<div align="center">

<img src="docs/brand/banner.png" alt="X Enhanced — Morphe patch bundle for X (Twitter)" width="100%" />

<br/>

<a href="https://github.com/mjyoke1111/x-enhanced/releases/latest"><img src="https://img.shields.io/github/v/release/mjyoke1111/x-enhanced?style=for-the-badge&label=release&color=22D3EE" alt="Latest release" /></a>
<a href="https://github.com/mjyoke1111/x-enhanced/releases"><img src="https://img.shields.io/github/downloads/mjyoke1111/x-enhanced/total?style=for-the-badge&label=downloads&color=34D399" alt="Total downloads" /></a>
<a href="https://github.com/mjyoke1111/x-enhanced/stargazers"><img src="https://img.shields.io/github/stars/mjyoke1111/x-enhanced?style=for-the-badge&color=FBBF24" alt="Stars" /></a>
<a href="https://github.com/mjyoke1111/x-enhanced/commits/main"><img src="https://img.shields.io/github/last-commit/mjyoke1111/x-enhanced/main?style=for-the-badge&color=60A5FA" alt="Last commit" /></a>
<a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-A78BFA?style=for-the-badge" alt="GPL-3.0 license" /></a>
<a href="https://github.com/crimera/piko"><img src="https://img.shields.io/badge/built%20on-Piko%20by%20crimera-34D399?style=for-the-badge" alt="Built on Piko" /></a>

<br/><br/>

**A focused, production-grade Morphe patch bundle for X (Twitter).**  
Tuned for **X `12.51.0-prod.01`** · 55 NewX patches · GPL-3.0

<a href="https://morphe.software/add-source?github=mjyoke1111/x-enhanced&name=X%20Enhanced">
  <img src="docs/brand/add-to-morphe.png" alt="Add to Morphe" height="56" />
</a>

<br/>

<a href="https://buymeacoffee.com/mjyoke1111"><img src="https://img.shields.io/badge/Buy%20me%20a%20coffee-FFDD00?style=for-the-badge&logo=buymeacoffee&logoColor=black" alt="Buy me a coffee" /></a>
<a href="https://github.com/mjyoke1111"><img src="https://img.shields.io/badge/GitHub-mjyoke1111-181717?style=for-the-badge&logo=github&logoColor=white" alt="GitHub" /></a>
<a href="https://github.com/mjyoke1111/mjyoke1111-morphe-patches"><img src="https://img.shields.io/badge/all%20patches-one%20source-7C3AED?style=for-the-badge" alt="MJYOKE1111 Morphe Patches" /></a>

</div>

<p align="center">
  <img src="docs/brand/poster.png" alt="X Enhanced at a glance" width="70%" />
</p>

---

## ✨ What is X Enhanced?

X Enhanced is an independent, community-maintained distribution of the
[Piko](https://github.com/crimera/piko) Morphe patch set, packaged with an explicit target for
X `12.51.0-prod.01` and the NewX resolver updates needed for that build.

It is **not** a rewrite or a rebrand of someone else's work: every patch is upstream Piko code
(credited below and in [`CREDITS.md`](CREDITS.md)), compiled with the resolver fixes required for
the newest X release and verified end-to-end against the stock APK.

<table>
<tr>
<td width="50%" valign="top">

### 🧩 What's inside

- **55 NewX patches** compatible with `12.48.1` → `12.51.0`
- **204 patches** total (including legacy X and Instagram patch sets from Piko)
- **X 12.51.0-prod.01** target with `versionCode 312510001`
- Resolver updates for timeline models, drawer, reply bar, photo gallery, refresh, navbar, downloads
- Graceful degradation for `NewX: Hide post dividers` where the legacy reply-facepile renderer no longer exists

</td>
<td width="50%" valign="top">

### 🛡️ Verified

- ✅ **55 / 55 NewX patches** apply cleanly to stock X `12.51.0-prod.01`
- ✅ Patched APK signed and verified with `apksigner`
- ✅ `morphe-cli` resolves the bundle directly from this repo
- ✅ Checksums published with every release

</td>
</tr>
</table>

---

## 📸 Poster

<div align="center">
  <img src="docs/brand/poster.png" alt="X Enhanced poster" width="620" />
</div>

---

## 🚀 Install

### Option A — Morphe Manager (recommended)

1. Tap **Add to Morphe** above, or open:
   <https://morphe.software/add-source?github=mjyoke1111/x-enhanced&name=X%20Enhanced>
2. Download the stock **X `12.51.0-prod.01`** APK (APKMirror / APKPure). Do not split or modify it.
3. In Morphe Manager, select X and enable the patches you want.
4. Patch, install, and enjoy.

### Option B — Pre-patched APK

Download `X-12.51.0-prod.01-patched.apk` from the [latest release](https://github.com/mjyoke1111/x-enhanced/releases/latest).

> The pre-patched APK is signed with the standard Morphe test key (`CN=Morphe`). Uninstall any
> existing X installation signed with a different key first, or use **NewX: Clone** if you want
> to keep both.

### Option C — Morphe CLI

```bash
java -jar cli.jar patch \
  --patches patches-3.13.0-dev.3.mpp \
  X-12.51.0-prod.01.apk
```

Full instructions and troubleshooting: [`docs/INSTALL.md`](docs/INSTALL.md).

---

## 🧱 Patch catalog

Auto-generated from [`patches-list.json`](patches-list.json) on every release:

<!-- PATCHES_START -->
<!-- PATCHES_END -->

[`PATCHES.md`](PATCHES.md) also lists every patch with descriptions and target versions.

<details>
<summary><b>Highlights (55 NewX patches)</b></summary>

**Timeline & content**
- `NewX: Remove ads`, `NewX: Hide AI-generated posts`, `NewX: Filter posts by keyword`, `NewX: Filter For You by topic`
- `NewX: Hide Discover more`, `NewX: Hide Spaces bar`, `NewX: Hide Videos for you`, `NewX: Hide who to follow`
- `NewX: Hide post dividers`, `NewX: Hide post reply bar`, `NewX: Hide post author actions`, `NewX: Hide new posts pill`
- `NewX: Restore timeline position`, `NewX: Disable automatic timeline refresh`, `NewX: Hide timeline tabs bar`

**Navigation & layout**
- `NewX: Customize navigation bar`, `NewX: Customize drawer items`, `NewX: Customize profile tabs`
- `NewX: Customize timeline tabs`, `NewX: Customize inline actions`, `NewX: Customize post menu items`
- `NewX: Customize media menu items`, `NewX: Hide compose button`, `NewX: Set default media tab`

**Media & downloads**
- `NewX: Unlock downloads`, `NewX: Inline download button`, `NewX: Redirect downloads to chosen folder`
- `NewX: Gallery profile Photos tab`, `NewX: Disable video player scrolling`, `NewX: Set default reply sorting`

**Privacy, links & appearance**
- `NewX: Remove share tracking parameters`, `NewX: Permanent share links`, `NewX: Open canonical URLs`
- `NewX: Custom sharing domain`, `NewX: Native text selection menu`, `NewX: Theme`, `NewX: Custom font`
- `NewX: Unlock color customization`, `NewX: Disable blur effects`, `NewX: Restore Twitter branding`
- `NewX: Translator`, `NewX: Show poll results`, `NewX: Show sensitive media`, `NewX: Hide premium upsell`

</details>

---

## 📦 Release assets

Every release includes:

| Asset | Description |
|-------|-------------|
| `patches-<version>.mpp` | Morphe patch bundle |
| `X-12.51.0-prod.01-patched.apk` | Pre-patched stock X 12.51.0-prod.01 |
| `patches-bundle.json` | Morphe source manifest |
| `patches-list.json` | Machine-readable patch list |
| `SHA256SUMS` | Checksums for all assets |

Verify a download:

```bash
curl -fsSLO https://github.com/mjyoke1111/x-enhanced/releases/latest/download/SHA256SUMS
sha256sum -c SHA256SUMS
```

---

## 🏗️ Building from source

Requirements: JDK 17+, Android SDK (build-tools + platform), GitHub token with `packages:read`
access for the upstream Morphe/Piko Maven registries.

```bash
export ANDROID_HOME=/path/to/android-sdk
export GITHUB_ACTOR=<github-user>
export GITHUB_TOKEN=<token-with-packages-read>
./gradlew buildAndroid generatePatchesList
```

The bundle is written to `patches/build/libs/patches-<version>.mpp`.

More detail: [`docs/BUILDING.md`](docs/BUILDING.md).

---

## 🧪 Verification

This release was verified against the stock X `12.51.0-prod.01` APK:

- **Patching:** 55/55 NewX patches applied, 0 failures (84.2 s)
- **Bundle resolution:** `morphe-cli list-patches --patches https://github.com/mjyoke1111/x-enhanced`
- **APK signature:** `apksigner verify` → `CN=Morphe`
- **Manifest version:** `3.13.0-dev.3`

Details and reproduction steps: [`docs/VERIFICATION.md`](docs/VERIFICATION.md).

---

## 🙏 Credits & attribution

X Enhanced stands on the work of the **Piko** project and its contributors.

- **Piko** — <https://github.com/crimera/piko> (author: crimera, licensed GPL-3.0)
- **Morphe** — <https://github.com/MorpheApp> (patching framework, `morphe-patcher` 2.8.2)
- **material-color-utilities** — Apache-2.0 (see [`NOTICE`](NOTICE))

This project is a derivative work distributed under the **GNU General Public License v3.0**.
The original [`LICENSE`](LICENSE) and [`NOTICE`](NOTICE) are preserved verbatim. See
[`CREDITS.md`](CREDITS.md) for the full attribution statement.

> X Enhanced is an independent community project and is not affiliated with X Corp., Twitter,
> or the Piko maintainers.

---

## 📄 License

[GNU General Public License v3.0](LICENSE) or later.
