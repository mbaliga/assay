# Releasing the Android console

Release builds are minified and shrunk. Signing comes only from the environment, so no key material is ever committed (`*.jks`, `*.keystore` and `*.p12` are git-ignored).

## One-time setup (owner)
1. Create a release keystore and keep it somewhere safe. Losing it means installs can no longer be upgraded in place:
   `keytool -genkeypair -keystore assay-release.jks -alias assay -keyalg RSA -keysize 4096 -validity 10000`
2. Create an environment named `play-upload` (Settings, Environments). Under "Deployment branches and
   tags", choose "Selected branches and tags" and allow the tag pattern `v*` and the branch `main`.
   Optionally add yourself as a required reviewer, so every signing waits for your approval.
3. Add four **environment** secrets to `play-upload` (not repository secrets, which any workflow run can read):
   - `ASSAY_KEYSTORE_BASE64`: `base64 -w0 assay-release.jks`
   - `ASSAY_KEYSTORE_PASSWORD`, `ASSAY_KEY_ALIAS`, `ASSAY_KEY_PASSWORD`

## Cutting a release
1. The tag must equal `v` plus `versionName` in `android-console/app/build.gradle.kts` (currently `v1.4.0`); the workflow refuses a mismatch.
2. Push the tag. `.github/workflows/release.yml` builds the minified release APK and the Google Play bundle (AAB), unsigned, and uploads them with the AAB checksum as `assay-release-<tag>-UNSIGNED`. The upload key never reaches a Gradle build.
3. `.github/workflows/signed-release.yml` does the same for Play on `v*` tags and on a manual run from `main`: one job builds the AAB and APK with no secrets, and a second job, on a fresh machine and in the `play-upload` environment, signs those files with `jarsigner` and `apksigner` using the four secrets. A pull request or another branch runs only the build; names the secret to fix when one is wrong, refuses a debug-signed output, and uploads `assay-release-signed` (or `assay-release-UNSIGNED` without the secrets). Nothing uploads to Play: upload the AAB in Play Console.
4. Debug APKs are uploaded on every push to `main` (artifact `assay-android-console-debug`). They use a CI-generated debug key, so they cannot upgrade a release install.

## Application ID
`applicationId` is `com.asoc.assay` (owner decision D1, 2026-11-29, spelling confirmed 2026-12-02). It cannot change after the first public release. The Kotlin namespace stays `dev.assay`. An earlier `dev.assay` debug build installs separately; uninstall it first.

## Local check without the real key
`ASSAY_KEYSTORE_FILE=/path/throwaway.jks ASSAY_KEYSTORE_PASSWORD=... ASSAY_KEY_ALIAS=... ASSAY_KEY_PASSWORD=... gradle -p android-console :app:assembleRelease`, then `apksigner verify --print-certs` on the APK.

## Google Play: Assay Pro
The app sells one non-consumable in-app product, `assay_pro` (USD 39, owner decision 2026-12-22). Create it in Play Console before the first release that ships billing (1.4.0); `docs/store/play-console.md`, "In-app product", lists the fields and the test purchase to make with a licence tester. Without an active product the Pro screen says "Price unavailable" with Play's reason and nothing can be bought.
