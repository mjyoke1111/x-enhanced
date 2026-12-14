# Credits & Attribution

X Enhanced is a derivative distribution of **Piko**, built on the work of its authors and
contributors. We are grateful for their effort and preserve their license and notices.

## Upstream project

| Project | Author | Link | License |
|---------|--------|------|---------|
| **Piko** | crimera and contributors | <https://github.com/crimera/piko> | GNU GPL-3.0 |
| **Morphe Patcher / Morphe Patches** | MorpheApp | <https://github.com/MorpheApp> | GNU GPL-3.0 |
| **material-color-utilities** | Google LLC | <https://github.com/material-foundation/material-color-utilities> | Apache-2.0 |

### What comes from Piko

- The patch implementations under `patches/` and extension code under `extensions/`
- The patch bundle structure, settings DSL integration, and resource overlays
- The original `LICENSE` (GPL-3.0) and `NOTICE` files, retained verbatim

### What X Enhanced changes

- Adds `12.51.0-prod.01` to the NewX compatibility target (`versionCode 312510001`, `minSdk 32`)
- Pulls in upstream `dev` resolver updates for timeline models, drawer, reply bar, photo gallery,
  timeline refresh, navigation bar, and downloads
- Makes `NewX: Hide post dividers` degrade gracefully when the legacy reply-facepile renderer is
  not present in 12.51
- Rebrands the repository homepage, release assets, and documentation as **X Enhanced**
- Adds build/verification documentation and release automation

## License compliance

X Enhanced is distributed under the **GNU General Public License v3.0** (or later). The full
license text is in [`LICENSE`](LICENSE). The upstream attribution notice is in [`NOTICE`](NOTICE)
and must be retained in all distributions.

## Trademarks

X, Twitter, and the X logo are trademarks of X Corp. This project is an independent community
project and is not affiliated with, endorsed by, or sponsored by X Corp. or the Piko maintainers.
