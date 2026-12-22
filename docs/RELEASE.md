# Releasing the Android console

Release builds are minified and shrunk. Signing comes only from the environment, so no key material is ever committed (`*.jks`, `*.keystore` and `*.p12` are git-ignored).

## One-time setup (owner)
1. Create a release keystore and keep it somewhere safe. Losing it means installs can no longer be upgraded in place:
   `keytool -genkeypair -keystore assay-release.jks -alias assay -keyalg RSA -keysize 4096 -validity 10000`
2. Add four repository secrets in GitHub (Settings, Secrets and variables, Actions):
   - `ASSAY_KEYSTORE_BASE64`: `base64 -w0 assay-release.jks`
   - `ASSAY_KEYSTORE_PASSWORD`, `ASSAY_KEY_ALIAS`, `ASSAY_KEY_PASSWORD`

## Cutting a release
1. The tag must equal `v` plus `versionName` in `android-console/app/build.gradle.kts` (currently `v1.4.0`); the workflow refuses a mismatch.
2. Push the tag. `.github/workflows/release.yml` builds the minified release APK and the Google Play bundle (AAB). With all four secrets set it signs both, verifies the APK with `apksigner` and the AAB with `jarsigner` (rejecting a debug-signed bundle), and uploads them with the AAB checksum as the artifact `assay-release-<tag>`. Without them the signed step is skipped with a visible warning and the unsigned minified build still runs.
3. `.github/workflows/signed-release.yml` (brought in from PR #35) does the same for Play on `workflow_dispatch` and on `v*` tags: it builds the AAB and APK, signs them after Gradle with `jarsigner` and `apksigner` using the same four secrets, names the secret to fix when one is wrong, refuses a debug-signed output, and uploads `assay-release-signed` (or `assay-release-UNSIGNED` without the secrets). Nothing uploads to Play: upload the AAB in Play Console.
4. Debug APKs are uploaded on every push to `main` (artifact `assay-android-console-debug`). They use a CI-generated debug key, so they cannot upgrade a release install.

## Application ID
`applicationId` is `com.asoc.assay` (owner decision D1, 2026-11-29, spelling confirmed 2026-12-02). It cannot change after the first public release. The Kotlin namespace stays `dev.assay`. An earlier `dev.assay` debug build installs separately; uninstall it first.

## Local check without the real key
`ASSAY_KEYSTORE_FILE=/path/throwaway.jks ASSAY_KEYSTORE_PASSWORD=... ASSAY_KEY_ALIAS=... ASSAY_KEY_PASSWORD=... gradle -p android-console :app:assembleRelease`, then `apksigner verify --print-certs` on the APK.

## Google Play: Assay Pro
The app sells one non-consumable in-app product, `assay_pro` (USD 39, owner decision 2026-12-22). Create it in Play Console before the first release that ships billing (1.4.0); `docs/store/play-console.md`, "In-app product", lists the fields and the test purchase to make with a licence tester. Without an active product the Pro screen says "Price unavailable" with Play's reason and nothing can be bought.
