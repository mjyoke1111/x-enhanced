# Contributing to X Enhanced

Thanks for your interest in improving X Enhanced.

## Where to report what

- **X Enhanced packaging, 12.51 compatibility, release issues:** open an issue in this repository.
- **Patch behaviour or new features:** upstream Piko is the right place — <https://github.com/crimera/piko/issues>.
  If the issue is specific to the 12.51 target added here, include that in the report.

## Development workflow

1. Fork this repository and create a branch from `main`.
2. Make your change, keeping attribution and license headers intact.
3. Build and verify:

   ```bash
   ./gradlew buildAndroid generatePatchesList
   java -jar morphe-cli.jar list-versions --patches patches/build/libs/patches-*.mpp -f com.twitter.android
   ```

4. Open a pull request describing the change and the X version you tested against.

## License

By contributing, you agree that your contributions are licensed under the
GNU General Public License v3.0 (or later), consistent with the upstream Piko license.
