# Release check: what Assay checks before you ship an Android app

Assay's release check answers one question per app: **is anything here that should stop this build
from shipping?** It reads only what the four scanners (Gitleaks, Semgrep, OSV-Scanner, MobSF) report;
nothing in this document creates a finding.

| Verdict | Meaning |
|---|---|
| Ready | For the latest commit on the repository's default branch (a release branch or tag is not what the app reads): every pass ran completely, all four scanners (Gitleaks, Semgrep, OSV-Scanner, MobSF on the release APK) ran as `runs/<id>/scanners.v1.json` records, and nothing is SEV1 or SEV2. |
| Not ready | At least one SEV1 or SEV2 finding. Every library advisory blocks too, whatever its CVSS score: a score of 9.0 or more is SEV1, anything lower (moderate and low advisories included) SEV2, until you update the library or accept it with a reason. Every secret blocks: a provider-format key is SEV1, a low-confidence match (`generic-api-key`) SEV2 until a person marks it not a secret (docs/ACCEPTED-RISK.md). |
| Not checked | A pass did not run completely (PARTIAL or FAILED), one of the four scanners did not run, or the run does not record which ran. A check that could not run never reads as ready. |

A finding with a live acceptance in the app's `.assay-accepted-risk.json` (docs/ACCEPTED-RISK.md)
does not block: the scanner still reports it, the summary lists it and counts it as accepted, and it
blocks again the day the acceptance expires. A deliberate choice such as `cleartextTrafficPermitted`
for a user-configured LAN server belongs there, with its reason. Each finding's fingerprint is in the
summary's JSON.

## The two passes

**Source pass** (Gitleaks, Semgrep, OSV-Scanner) on the repository's own files. When the build needs
submodules (`submodules: true`), they are checked out to resolve dependencies and build, then left out
of the scan (`scan_submodules: false`, the default): a submodule is a separate repository with its own
audit. What it contributes to the app is still checked, because its runtime dependencies are in the
app's lockfile and its compiled code is in the APK that MobSF scans (MobSF reads the APK's code rules, its manifest and the provider keys in its strings; Gitleaks and Assay's Semgrep rules do not see the submodule's source). Set `scan_submodules: true` to
scan their files as part of this app. The workflow the Assay app installs has `submodules: false`; set it to `true` there
(the app keeps it when it updates the file). The checkout uses the workflow's own token, so a private
submodule in another repository can't be read: such an app reads Not checked.

**APK pass** (MobSF) on the **release** APK. It is built in the audit's own job from the
repository alone: no secrets, no `local.properties`, no CI variables, and a throwaway signing key. A
key your real release build adds from `local.properties`, the Secrets Gradle Plugin or a CI secret is
therefore in neither the scanned source nor the scanned APK, and Assay does not check it.

### Where the Gradle build is

The whole repository is always scanned. The build runs at the repository root, or in `android/` when
only that folder holds a Gradle build (React Native, Flutter, Capacitor). For any other layout (a
monorepo with the app in `mobile/`, say), set `gradle_dir` in `.github/workflows/assay.yml`; the Assay
app keeps it when it updates the file. Don't use `target_dir` for this: it narrows what is scanned. The build
job has Java and the Android SDK only. A build that also needs Node or the Flutter SDK fails there, and
the result says the APK and dependencies were not checked.

### Dependencies without a lockfile

OSV-Scanner reads Gradle dependencies from `gradle.lockfile` files. Most apps commit none, so their
Android dependencies would never be checked. A `gradle/verification-metadata.xml` is read too, but it
does not count as coverage on its own: it can trust a whole group by its signing key and list none of
the versions that ship. A Gradle build whose modules have no lockfile reads Not checked even when that
file is committed.

With `resolve_dependencies: true` the reusable audit runs the target's build in a separate `build`
job, together with the APK build. That job has a token with no permissions, no secrets, no Assay CLI
and no scanners, and writes and restores no Gradle cache. Only files leave it: lockfiles, the
dependency report and the APKs, which the `audit` job treats as untrusted data (a lockfile is placed
only at a path inside its own clean checkout). The `audit` job builds the CLI and installs the
scanners on a machine where the target's code never ran. On GitHub-hosted runners each job is its own
VM. A self-hosted runner that is reused would keep what the target's build leaves behind for the
job that later holds the push token, so on a self-hosted runner the build runs only when the caller
sets `ephemeral_runner: true` (a runner that takes one job and is then destroyed). Otherwise the
target is not built, and the result says its APK and resolved dependencies were not checked. Every
job that builds the Assay CLI uses a fresh Gradle home and no Actions cache. The step applies `rules/gradle/assay-lockfiles.init.gradle`, which turns on
dependency locking for the runtime classpaths that ship (release variants of Android modules,
`runtimeClasspath` of JVM and Kotlin Multiplatform modules; never test, debug, benchmark, lint or
annotation-processor classpaths) and resolves their dependency graphs with `--write-locks`. Only the
graph is resolved; nothing is compiled. In a build with an application module only the application
and dynamic-feature modules are resolved: their graphs already hold every library module they ship,
so each advisory is reported once, not once per module.

- The lockfiles exist only in that job's workspace. They are never committed or pushed.
- A committed lockfile is kept as it is, and what the build resolved is added to it, so a dependency in
  either is checked. The build can add entries but never remove a committed one.
- Every configuration is reported as resolved, unresolved or failed. **Unresolved or failed
  configurations make the run PARTIAL**, and the explanation names them.
- A Gradle build with no lockfile at all (the step was off, or it wrote nothing) is also PARTIAL:
  "the Gradle dependencies were not checked".

### The release APK

`assembleRelease` runs with two changes, both stated in the run:

1. It is signed with a **throwaway key** made in the job (AGP's injected-signing properties). The app's
   real release key is never available to an audit and must never be. Nothing in the app's own signing
   configuration is read or changed.
2. Release lint-vital checks are skipped (`rules/gradle/assay-release-scan.init.gradle`). They gate the
   app's own release process and do not change the APK. A fatal lint issue, such as a hard-coded
   `android:debuggable`, would otherwise stop the build and leave MobSF nothing to scan; MobSF and
   Semgrep report those issues instead.

If the release build fails, the debug APK is scanned instead. Every MobSF finding then carries
`assay.apkVariant = debug`, and MobSF's `app_is_debuggable` (which every debug build raises) carries
`assay.expectedInDebugBuild = true` and is kept as **SEV4**, with the reason in
`assay.severityReason`. It is never dropped. On a release APK the same finding is a real, blocking
problem.

A debug APK says nothing about the build that ships, so the audit then records a coverage gap
(`mobsf: MobSF scanned the debug APK, not the release APK, ...`), the run is PARTIAL and the release
check reads **Not checked**, never Ready. The same happens when MobSF ran without `--apk-variant`.

A build can make more than one APK that ships: a second app module (a Wear OS app) or product flavours
(free and paid). MobSF scans one per run: the app module's, or the one the workflow's `apk` input
names (a path pattern relative to `target_dir`, such as `app/build/outputs/apk/prod/release/*.apk`).
Several files in one output folder are ABI splits of the same APK, and the universal one is taken. Every
other APK is named in a coverage gap (`mobsf: the build made more than one APK ...`), so the run is
PARTIAL. Set `apk` only when that one APK is the only one that ships (the other flavours are for
development or testing): the others are then not reported. When more than one APK ships (a phone app
and a Wear OS app, or free and paid flavours), leave `apk` empty: Assay scans one APK per run, so the
result reads Not checked and names the others. Don't run one caller job per APK against the same output
branch: each job's result replaces the last, so the branch would show only one APK's result.

## Fewer false alarms, without hiding real secrets

### Gitleaks (`rules/gitleaks.toml`)

Extends Gitleaks' default rules (all of them still run) and is passed with `--config`, so a scanned
repository's own `.gitleaks.toml` is never used.

| Rule | Change | Why |
|---|---|---|
| `generic-api-key` (low confidence) | Not reported in test source sets (`src/test`, `src/androidTest`, `src/jvmTest`, `src/commonTest`, `src/iosTest`, `src/screenshotTest`, `src/integrationTest`, …) | Test doubles hold fake credentials by design. Provider-specific rules (AWS, GCP, GitHub, Stripe, JWT, private keys, …) still run on test code. |
| `generic-api-key` | Not reported when the value is exactly `Type.MEMBER` with an upper-case type (`ShortcutKey.F2`, `AesKeyStrength.KEY_STRENGTH_256`) | That is a Kotlin/Java reference, not a credential. JWTs, which also contain dots, are caught by Gitleaks' own `jwt` rule. |
| `private-key` (high confidence) | Requires a key body: 40+ base64 characters within 200 characters of the BEGIN header | The default pattern also matched a file that only lists PEM header strings (a file-format catalogue). Every real PEM key has a body; still runs everywhere, test code included. |
| `gcp-api-key` in `google-services.json` | Blocks (SEV2) until a person marks it "not a secret" with a reason, bound to its value | Firebase puts this key in every APK and documents it as an identifier, so rotating it would not help. Restrict it in Google Cloud before marking it. Anywhere else an `AIza…` key is a provider key, SEV1, and must be rotated. |
| Assay's own Android key rules (low confidence) | A random-looking value next to a key, secret, token, password or app id name, in any file: assigned (`ENCRYPTION_KEY = "…"`, `maps.key=…`, `key: …` in YAML, `"key": "…"` in JSON), in a header (`@Headers("X-Api-Key: …")`), passed to a key-named setter or builder (`setApiKey("…")`, `.apiKey("…")`), returned from a key-named getter (`get() = "…"`, `return "…"` a line or two below), a fallback (`System.getenv("API_KEY") ?: "…"`, `.ifEmpty { "…" }`), `extra["apiKey"] = "…"`, `resValue`, `mapOf("appid" to "…")`, a URL query, a password of 6 characters or more under a password, `pass` or PIN name (`DB_PASSWORD`, `SMTP_PASS`, `dbPass`, `ADMIN_PIN`, `"password" to "…"`, `setProperty("mail.smtp.password", "…")`, `<string name="admin_password">`, `smtp.password=…`, `SMTP_PASS=…` or `ADMIN_PIN=…` in a properties, `.env` or YAML file, Windows line endings included), word-like ones such as `Sunshine2024` and ones holding `$` included, a password passed by position to JavaMail (`PasswordAuthentication(user, "…")`, `Transport.connect(host, user, "…")`), an FTP `login(user, "…")`, `KeyStore.load` or `getKey`, Firebase `signInWithEmailAndPassword`, JDBC `getConnection`, SQLCipher (`SupportOpenHelperFactory`, `SupportFactory`, `getBytes`, `openOrCreateDatabase`), Ktor `basicAuth`, sshj `authPassword`, jcifs `NtlmPasswordAuthenticator`, a `user:password` literal for HTTP basic auth (`"Basic " + Base64.encodeToString("admin:…")`, `CREDS = "admin:…"`), zip4j `ZipFile`, `setPassword("…")`, or a login request or credentials object (`LoginRequest("admin", "…")`, `BasicAuthCredentials(…)`), any value in a `buildConfigField` that mixes letters and digits, whatever the field is called, a key of 8 to 15 letters and digits under an API key, access key, client secret or token name (`OMDB_API_KEY = "…"`, `@Query("apikey") key: String = "…"`), a Google app password (16 lower-case letters, plain or in four groups) on a line about a password or mail, a string resource named like a key (`<string>` or `<item type="string">`), a key returned from NDK C or C++ code through `NewStringUTF("…")`, a Remote Config defaults entry (`<key>…api_key</key>` with its `<value>`), a lower-case provider key with a fixed prefix (DeepSeek `sk-`, OpenRouter `sk-or-v1-`, ElevenLabs `sk_`, Cerebras `csk-`, Mailgun `key-`, Brevo `xkeysib-`, Groq `gsk_`, Resend `re_`) whatever it is called, a password given to HiveMQ's `.password(…)`, Wi-Fi `setWpa2Passphrase`/`preSharedKey` or a form field (`add("pass", "…")`), `SecretKeySpec("…")`. In Kotlin, Java and Gradle code, and in properties, `.env`, JSON, YAML and TOML files, also a 32-character hex string, or a 32 to 128 character random mix of upper case, lower case and digits, with no name near it (in those config files the mix may not hold `/` or `-`, which paths and names do). In an Android string resource, whatever it is called, a 32 to 64 character hex value or a 20 to 128 character random mix. Every one of these is also found inside an escaped string (`buildConfigField("String", "NEWS_API", "\"…\"")`, a JSON body written as `"{\"api_key\":\"…\"}"`). Block (SEV2) until a person marks one not a secret | Gitleaks' generic rule wants more randomness than many real keys have and needs the name and value joined by `=` or `:`. A value made only of words (up to 12 letters each), short numbers and separators (a route like `settings/change-password`, `refresh_token_2fa_enabled`), a cryptography algorithm name (`PBKDF2WithHmacSHA256`), a certificate pin, a public key, a MIME type, an AdMob app or ad unit id (`ca-app-pub-…`), a password field's capitalised label in any language, made of letters and punctuation only (`Passwort`, `Contraseña`) and a password field's UI state (`passwordVisibility = "hidden"`) is left out. A placeholder written where a key would go (six or more x's or asterisks, `your_api_key`, `<key>`, `replace_me`) is left out by every rule, provider rules included, so ordinary names do not block. Prose files and minified `.min.js` files are skipped by the broadest rule. |
| Telegram bot tokens, Discord webhook URLs, FCM legacy server keys, base64 private keys with no PEM lines (high confidence) | Found whatever the constant around them is called | Gitleaks' own Telegram rule needs the word "telegram" on the line; a bare `MII…` private key has no BEGIN line for the `private-key` rule. |
| `assay-committed-truststore`, `assay-committed-debug-keystore` (low confidence) | A `.bks` file or a keystore named `trust…`, and a keystore named `…debug…` (`debug.keystore` included), block (SEV2) until a person marks one not a secret. The mark is bound to the whole file, so a different keystore put at the same path blocks again. Any other committed keystore is SEV1 and must be removed. A signing password inside a `debug` signing config is not reported | A truststore usually holds only public certificates for pinning, and a team's shared debug keystore signs only debug builds. Either may still hold a private key, so you decide, with a reason. |
| `assay-url-credentials` (low confidence) | A password in a URL's user part (`https://user:password@host`, `mqtt://…`, `jdbc:…://…`) blocks (SEV2) until a person marks it not a secret. A placeholder (`password`, `***`, `${VAR}`, `<pass>`) is left out | No other rule names such a password, so it was never found. |
| `facebook-secret`, `mapbox-api-token`, `algolia-api-key` (low confidence) | Block (SEV2) until a person marks one not a secret | These rules also match keys made to ship in apps: a Facebook client token, a Mapbox public `pk.` token, an Algolia search-only key. Gitleaks cannot tell them from an app secret, a secret `sk.` token or an admin key, so you decide, with a reason. |
| `jwt` holding a Supabase `anon` key | Blocks (SEV2) until a person marks it not a secret. The role is read from the line in the checked-out file, because Gitleaks' report never holds the key. A line that also holds any other JWT stays a key to rotate. | Supabase requires the anon key in the client; it is protected by row-level security. A `service_role` key is SEV1. |

### npm packages installed from a non-registry tarball

Some vendors publish fixed versions only outside npm (SheetJS publishes `xlsx` on its own CDN). The
npm advisory then lists no patched npm version, so OSV-Scanner flags every version, including ones the
vendor fixed.

When an OSV finding sits in a `package-lock.json` (or `npm-shrinkwrap.json`) that installs a package
from a URL other than the npm registry, Assay runs the same pinned OSV-Scanner a second time on that
lockfile with JSON output (which carries the full advisory record; the SARIF does not) and keeps the
raw output as evidence. A finding is lowered to **SEV4** only when **all** of this holds:

- OSV ties the advisory to exactly one package in that lockfile, and the lockfile installs that package
  from a non-registry URL;
- the advisory's affected range for the package names no fixed version in the registry;
- the advisory itself states the last affected versions (`last_known_affected_version_range` of
  `< X` or `<= X`); and
- the installed version is numerically past that bound (pre-release versions are never reasoned about).

The finding keeps its location and fingerprint and gains `assay.packageSource`,
`assay.versionPastAdvisoryRange` and a plain-language `assay.severityReason`. Anything less keeps the
severity and adds `assay.packageSourceNote` saying why.

When several rules match the same line, the line is one finding: a provider-format rule wins over a
low-confidence one, and a specific rule over a broad one. Each key is its own finding, even beside another key
of the same kind in the same file.

In the release APK, MobSF lists bundled key and certificate files by name. A keystore or `.key` file blocks; a
`.bks` or `trust…` truststore and a `.pem` are warnings (a `.pem` holding a private key is caught by its content
in the source pass); a `.cer`, `.crt`, `.der` or `.pub` file is informational. A cleartext `<domain-config>` is
reported with its domains, one finding per set of domains, so accepting cleartext to a LAN host never covers a
host added later.

## What the secret check does not cover

A password compared with what someone typed (`if (input == "…")`) is not found, nor one passed by position to a call not listed above. With no key-like name nearby, a key made only of lower-case letters and digits, or only of upper-case letters and digits, is found only when it is a 32-character hex string or has one of the provider prefixes above. Under a key name, a key shorter than 8 characters, or one of 8 to 15 characters made only of letters or only of digits, is not found. A key that sits nowhere near a key-like name can be missed when it is shorter than 32 characters, a UUID, or a
40 or 64 character hex string (those shapes are usually ids, commit ids and checksums, so they need a key name
beside them): for example `Sdk.init(this, "<24 characters>")`, a key passed through `String.format` into a URL,
or one split across several strings. Outside Kotlin, Java, Gradle, string resources and properties, `.env`, JSON,
YAML and TOML files (in Markdown, for example), such a key with no key-like name is not found, and in those config
files neither is one that holds `/` or `-`, or sits on a line that names a checksum, hash, commit or id.

Gitleaks scans the files of the commit being checked (`gitleaks dir`), not earlier commits. A key that
was committed and later deleted is still in Git history, and Assay does not find it there. Rotate any
key that was ever committed; deleting it from the code is not enough.

## The scanned app cannot silence the check

Every narrowing above is Assay's own and is pinned in this repository. Nothing in the scanned
repository can switch a scanner off or hide a finding:

- Gitleaks always runs with Assay's config (never the app's `.gitleaks.toml` or `GITLEAKS_CONFIG`),
  ignores inline `gitleaks:allow` comments, and reads no ignore file from the flag path. Gitleaks
  still honours a `.gitleaksignore` at the root it scans, so a repository that has one is a coverage
  gap: the run is PARTIAL and the release check reads Not checked until the file is deleted.
- Semgrep ignores the app's `.semgrepignore` files and inline `nosemgrep` comments. It leaves out
  only `.gradle` and `node_modules` folders (Gradle's cache and installed packages). A folder named
  `build` is scanned: the audit's checkout holds no build output, and a package named `build` is source.
- OSV-Scanner always runs with Assay's own empty config, which overrides every `osv-scanner.toml`.

To live with a finding, record it in `.assay-accepted-risk.json` (docs/ACCEPTED-RISK.md): dated, with
a reason and a name, expiring, and visible in the result.

## The Android rule pack (`rules/android-baseline.yml`)

49 rules, all Assay's own (Semgrep's registry rules are licensed for internal use only and are not
bundled). ERROR maps to SEV2 (blocks), WARNING to SEV3, INFO to SEV4. (Semgrep writes a rule's
severity only on the rule, as SARIF `defaultConfiguration.level`; until 2026-12-22 Assay read only a
result's own `level`, so every Semgrep finding was SEV3 and none could block. The SARIF reader now
falls back to the rule's level, as SARIF 2.1.0 §3.27.10 specifies.) Every rule has a deliberately
insecure example under `fixtures/sample-repo/` (most under `kotlin-fixture/`, outside the Gradle
build) and `sample-e2e.yml` asserts that every rule matches and that the nearby safe examples do not.
Each was run against three real Kotlin apps and tuned until ordinary code stayed quiet.

| Area | Rules |
|---|---|
| Release build (Gradle, `.kts` and Groovy) | release `isDebuggable = true` (ERROR); release `isMinifyEnabled = false` (WARNING); signing passwords written into a build file (ERROR; `android`, the public debug-keystore password, is exempt) or into a committed `gradle.properties` (ERROR); release signed with the debug key (WARNING) |
| Network security config | cleartext allowed for every host in `base-config` (WARNING; record a deliberate choice as an accepted risk); user-installed CAs trusted outside `debug-overrides` (ERROR) |
| Manifest | debuggable (ERROR), cleartext traffic (WARNING), allowBackup (INFO), exported provider without a permission (ERROR), exported service without a permission (WARNING), `testOnly` (WARNING) |
| WebView | JavaScript enabled, JavaScript interface, file-URL access, a URL taken from an incoming Intent (taint), mixed content always allowed, `onReceivedSslError` calling `proceed()` |
| TLS and crypto | trust-all `checkServerTrusted`, hostname verifier returning true, ECB/DES/RC4, explicit SSL or TLS 1.0/1.1 |
| Intents and code loading | mutable `PendingIntent` wrapping an implicit Intent; `DexClassLoader` |
| Data | world-readable files; SQL with a value spliced in by `+` or a template (identifiers such as table names are not flagged); passwords or tokens written to `Log`/Timber; `Random`/`Math.random` used for a token, nonce, salt or password; a hard-coded `http://` address used as an endpoint (local and emulator hosts exempt) |
| Backend keys shipped in the app | a Supabase `service_role` JWT (ERROR); a Google service-account key file (ERROR); a value named as a service-role/admin/server secret key (ERROR; a name made only of words, such as `pref_secret_key_alias`, and test source sets, `commonTest` and `iosTest` included, are left out) |

## What the result trusts

Assay is a check of your own app, run by your own workflow. Two things are trusted, and the app says
so rather than calling its results tamper-proof:

- **Write access to the repository.** The app reads the results from a branch of the repository
  and checks that they are complete and consistent (digests, counts, the engine version, the commit
  they are for). It cannot tell who wrote them. Anyone or anything that can push to the repository
  (a person, a release bot, another workflow with `contents: write`) could publish a result that
  reads Ready. Keep write access to people and workflows you trust; branch protection on the output
  branch helps.
- **The app's own build, for what it hands over.** The lockfiles, the list of modules that ship
  and the APK come from running the app's Gradle build, in a job of its own with no token. If the
  build itself is compromised (a malicious Gradle plugin, for example), it could hand over lockfiles
  or an APK that leave the compromise out. Assay checks only where those files may go, not what
  they say. A committed `gradle.lockfile` is kept, and the build can only add to it, so committing
lockfiles and reviewing changes to them is the stronger check: what you reviewed is always checked.

Jars and AARs added as files (`files("libs/x.jar")`, `fileTree(...)`) are in no lockfile, so no
advisory check reads them. When the lockfile step finds them on a shipping classpath, the run is
PARTIAL and names the modules.

## Reading the result

`scripts/fleet_summary.py` (used by `fleet-audit.yml`) prints one line per app and, in `--json`,
each finding with the properties above. Properties an app or console may show:

| Property | On | Meaning |
|---|---|---|
| `assay.apkVariant` | MobSF findings | `release` or `debug`: which APK was scanned |
| `assay.expectedInDebugBuild` | MobSF `app_is_debuggable` from a debug APK | `true`; kept as SEV4 |
| `assay.packageSource` | OSV findings on non-registry npm packages | where the package was installed from |
| `assay.versionPastAdvisoryRange` | same | `true` when lowered to SEV4 |
| `assay.severityReason` | any lowered finding | why, in a sentence |
| `assay.packageSourceNote` | same, when not lowered | why the severity was kept |

A run's explanation names every scanner that failed and every part of the build that was not checked
(for example, `osv: Gradle dependencies of :feature:ai releaseRuntimeClasspath could not be resolved,
so they were not checked`).
