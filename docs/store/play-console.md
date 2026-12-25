# Assay — Play Console answer sheet

> Read from source on 2026-12-05 (`android-console/` at `main`) and updated on 2026-12-22 for
> version 1.4.0 (PR #37: the release check, Assay Pro through Google Play): the app manifest,
> `build.gradle.kts`, `GitHubClient.kt`, `TokenStore.kt`, the stores, `ConsoleViewModel.kt`,
> the screens, `NetworkPolicyTest.kt` and the docs named in each row. Nothing here comes from
> a release build, a merged release manifest or a device. No release build exists, and
> on-device behaviour is **NEEDS-DEVICE-VALIDATION**. Items that code alone cannot settle are
> marked **OWNER CHECK**.

| | |
|---|---|
| applicationId | `com.asoc.assay` (cannot change after the first public release; `docs/RELEASE.md`). Debug builds add `.debug`. |
| Kotlin namespace | `dev.assay` (internal only) |
| Publisher | A System of Cells |
| Version | `1.4.0` (versionCode `5`) |
| Price | **Free to install, with one in-app product** (`assay_pro`, see "In-app product" below) |
| minSdk / targetSdk / compileSdk | `31` / `36` / `36` |
| Contact email | `assay@asystemofcells.com` |
| Website | **OWNER CHECK.** Proposed `https://asystemofcells.com/assay`; nothing in the repo shows it exists |
| Privacy policy | Proposed `https://asystemofcells.com/assay/privacy` (working copy: `privacy-policy.md`). **OWNER CHECK:** host it and confirm it loads for a logged-out reader |
| Default language | English (United States), `en-US` only (`strings.xml` is English-only; lint is set to expect that) |

## Store listing files

| File | Limit | Chars (`wc -m`) |
|---|---|---|
| `fastlane/metadata/android/en-US/title.txt` | 30 | 28 |
| `.../short_description.txt` | 80 | 79 |
| `.../full_description.txt` | 4000 | 3378 |
| `.../changelogs/5.txt` | 500 | 413 |
| `.../changelogs/4.txt` (1.3.0, kept for history) | 500 | 470 |

The files have no trailing newline, so `wc -m` equals the Play character count.

## In-app product (Assay Pro)

The app sells one **one-time product** (Play Console: Monetize > Products > One-time products):

| Field | Value |
|---|---|
| Product ID | `assay_pro` (exactly; the app asks Play for this ID, `PRO_PRODUCT_ID` in `Billing.kt`) |
| Type | One-time product, **non-consumable** (bought once, kept; the app acknowledges it and never consumes it) |
| Name | Assay Pro |
| Description | Every app in the release check, private repositories, and the history of each app's last 10 checks. |
| Default price | **USD 39.00** (owner decision, 2026-12-22). Let Play convert local prices, or set them. The app never shows a price of its own: it shows the localized price Play returns (`ProductDetails`), and "Price unavailable" with Play's reason when there is none. |
| Purchase option | One "buy" purchase option; no offers are needed. |

What the app does with it (code: `Billing.kt`, `PlayBillingGateway.kt`, `ConsoleViewModel.onBillingEvent`; tests:
`BillingTest`, all against a fake gateway): asks Play for the price and every purchase when it starts (restore on
start) and on Restore purchase; unlocks Pro only for a purchase Play reports as PURCHASED; never for a PENDING one;
acknowledges a purchased one; keeps "Pro confirmed at <time>" on the phone and re-checks it with Play on every start,
so a refund turns Pro off. No server, so no server-side verification. **NEEDS-DEVICE-VALIDATION**: a real purchase
needs the product to be active, an app build uploaded to a testing track, and a licence tester account. On an
emulator without the Play Store the app says billing is unavailable (see `docs/screenshots/console-journey/`).

**OWNER CHECK:** create the product with exactly that ID and activate it; add yourself as a licence tester (Setup >
License testing) and buy it once on a phone from the internal track; refund it from Order management and check that
Pro turns off at the next start.

Every sentence in the listing was matched to code or a repo doc (below). The public text
never says anything "works on device". Where a sentence rests on a screen or text I read but
did not run, that is covered by the NEEDS-DEVICE-VALIDATION line in the Listing gate.

## Category and tags

- **Category: Tools** (alternative: Business, which the sibling Ping sheet used). It is a
  developer utility. **OWNER CHECK:** pick one in Console.
- **Tags:** Play offers a fixed list, shown only in Console. Look for the closest of:
  Developer tools, Security, Productivity. **OWNER CHECK:** choose up to five that exist.

## App access

Choose **All or some functionality is restricted**, because the GitHub features need a token
that Assay cannot supply to a reviewer.

| To see | Needs |
|---|---|
| First-run screens, Explore the sample (a release check of three made-up apps: Ready, Not ready, Not checked; and a sample proposed fix with its proof view), Settings, the Assay Pro screen | Nothing. The sample opens from every first-run screen and from the release check. |
| Scan an APK (Local quick check) | Any APK on the phone, picked with the system file picker |
| Open verified audit | A snapshot JSON from `assay console-snapshot` (not bundled; `fixtures/` may have a usable one, **OWNER CHECK**) |
| Everything that uses GitHub (the release check of a real app, add repositories, Add workflow, Run a release check, findings, candidates, decisions) | A **fine-grained GitHub token** for a throwaway GitHub account that owns a small test repository, with the permissions listed in `TokenGuide` (Contents, Pull requests, Workflows, Actions, Issues: write; Metadata: read). The pre-filled link sets a 90-day expiry. |

Do not give a reviewer a token for your real account or repositories. **OWNER CHECK:**
create the throwaway account and repository, create the token, and make sure at least one
audit has already run there so the reviewer can see a Complete run and some findings
without waiting for GitHub Actions. Whether a reviewer can finish an audit depends on
GitHub Actions minutes and the hosted workflow at the pinned commit; the repo does not show
this being exercised from a phone.

## Ads, audience and policy declarations

| Question | Answer |
|---|---|
| Contains ads | **No.** No ad SDK appears in `build.gradle.kts`. |
| Target audience | **18 and over.** Not designed for children. |
| News app / COVID-19 / Government / Financial features / Health | **No** to each |
| Advertising ID | **No** (no use; `AD_ID` is not in the app manifest) |
| Data safety form | See below |
| App category for content rating | **Utility, Productivity, Communication, or Other** |

## Content rating (IARC questionnaire)

All content questions **No**: violence, sexuality, language, controlled substances,
gambling, scary content, and the first-person simulated-purchase questions.

- **Digital purchases:** **Yes** (Assay Pro, one in-app product through Google Play).
- **User-generated content / user interaction / sharing of user location:** **No.** The app has no posting, messaging or user-to-user features.
  It can create a GitHub issue or pull request in the user's own repository, after the user
  confirms; that is the user publishing on their own repository, not a UGC feature.
  **OWNER CHECK:** judgement call, as on the sibling Ping sheet; Google's UGC policy also
  reaches "clients to direct users to a UGC platform".
- **Unrestricted internet access / web browsing:** **No.** The app opens only
  `https://github.com` links, after a tap, in the user's browser (`openGitHubUrl`).
- **AI-generated content:** the app displays AI-written explanations and proposed fixes
  produced by the user's own workflow. They are labelled with where they came from
  (on-device or cloud shape plus a word). There is no in-app report or flag UI.
  **OWNER CHECK:** read what Console asks about generative AI; I found no declaration to
  answer here.
- Expect an Everyone-level rating; the rating is IARC's output, so do not promise it.

## Data safety

What the code does (each point is checked against source):

- **Google Play billing.** The Play Billing Library talks to the Play Store app, which
  handles the purchase under the user's Google account. The app receives a purchase record
  (state, acknowledged, Play's purchase token), keeps only "Pro confirmed at <time>" on the
  phone, and sends nothing to the developer. Google's own processing of the payment is
  covered by Google's policies; Play's guidance is that purchase data handled only by
  Google Play billing need not be declared by the app. **OWNER CHECK:** read the live
  Data safety help for "Purchase history" and decide; the conservative answer would be
  Financial info > Purchase history, not collected by the developer.
- **Results kept on the phone.** The release-check results last read from GitHub are
  cached in the app's no-backup storage (`FileResultCache`), with when they were read,
  so they show offline and after a restart. They never leave the phone.
- The developer receives **nothing**. There is no Assay server, no analytics, no
  crash-reporting service and no ad SDK. Telemetry is a hard repo rule (`CLAUDE.md` rule 5).
  The crash-recovery library is described in `AssayApplication.kt` as local-only
  (see OWNER CHECK 2).
- The only network code is `GitHubClient` (`HttpURLConnection`), reached only from
  functions marked `@NetworkAction` that a button starts. `NetworkPolicyTest` is the test
  that is meant to fail the build if one is reachable from a lifecycle callback, `init`,
  Compose effect or scheduler. The base URL must be https (loopback http only for tests);
  redirects are not followed; paging links are followed only on the API host.
  `usesCleartextTraffic=false`.
- The one declared permission is `INTERNET`. The manifest has no services, receivers,
  providers or `WorkManager`; the app does no background network work.
- Data sent to GitHub: the user's token (authorisation header), `owner/repo` and branch
  names, workflow-dispatch inputs (branch, scanners, build_apk, decision, candidate id and
  revision, finding fingerprint, model choice), and content the user chooses to create: the
  accepted-risk reason (typed, 10 to 500 chars) with the user's GitHub login in a pull
  request, the drafted issue title and body (rule, file path and location of a non-secret
  finding), and the fix pull request text. The reject reason is stored locally only and is
  not sent.
- Data read from GitHub (held in memory, not persisted): the user's login, repository list,
  run status, `.assay/` results, candidates and fix diffs.
- Data stored on the device: the Keystore-encrypted token (AES-256-GCM,
  `assay_secure` prefs), repository list, hidden finding fingerprints, bookmarks, snoozes,
  reject notes, model choice, appearance choices, first-run flag. `allowBackup=false` and the
  data-extraction rules exclude everything from cloud backup and device transfer.
- AI: the app sends no finding or code to any model and holds no model key. It only tells
  the user's own workflow which provider to use (`ai` input). The workflow, in the user's
  repository, makes the model call with a secret the user stores on GitHub.
- The APK picked for the Local quick check is copied to the private cache, inspected on the
  phone and deleted in a `finally` block. It is not uploaded.

Recommended form answers:

| Question | Answer |
|---|---|
| Does the app collect or share any of the required user data types? | **OWNER CHECK, see below.** My reading: **Yes, conservatively.** |
| Data types | **Other user-generated content** (the accepted-risk reason and the drafted issue text the user chooses to send to GitHub). Optionally also **User IDs** (the token and GitHub login are sent to or read from GitHub; Google's list has no "authentication credentials" type). The repository names are app-configuration the user types and are not a listed type. |
| Collected (sent to the developer) | **No.** Nothing reaches A System of Cells. |
| Shared (transferred to a third party) | **Recommend declaring the GitHub transfer** with purpose **App functionality**, because the transfer is to GitHub, a third party, even though the user directs it. The Play help text treats a user-initiated transfer to a service the user chose as outside "sharing" in some cases. **OWNER CHECK:** read the live Console wording and decide; the sibling Ping sheet chose the conservative answer for the same reason. |
| Is processing ephemeral | **Do not claim it.** |
| Is data collection required or optional | **Optional.** The user chooses to connect GitHub; Assay's offline paths work without it. |
| Encrypted in transit | **Yes.** HTTPS only to `api.github.com`; cleartext is off. |
| Can users request deletion | There is **no account** and the developer holds no data. Describe the in-app removal (Clear token, remove repository) and Android Clear storage or uninstall. Pull requests, branches, issues and workflow runs created in the user's repositories belong to GitHub and are not removed by the app. **OWNER CHECK:** which deletion option Console offers for a no-account app. |
| Independent security review / Play Families / committed to Play Families policy | No |

## Permissions

| Permission | Source | Why |
|---|---|---|
| `INTERNET` | app manifest | GitHub API requests that a button starts |
| `com.android.vending.BILLING` | Google Play Billing Library (merged manifest) | Asking the Play Store app about Assay Pro |

- A normal permission: no declaration form and no demo video.
- No location, contacts, storage, camera, microphone, phone, notifications, foreground
  service, exact alarm, `QUERY_ALL_PACKAGES`, install-packages or `AD_ID` appear in the app
  manifest. APKs and snapshots are read only through the system document picker
  (`ActivityResultContracts.OpenDocument`), which needs no storage permission.
- Haptics use Compose's feedback; no `VIBRATE` permission is declared.
- **OWNER CHECK:** nobody has built a release AAB, so the merged manifest is unchecked.
  AndroidX normally adds a signature-level `com.asoc.assay.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`;
  confirm it is the only extra entry and that no `AD_ID` or other permission appears.
  The only exported component declared by the app is the launcher `AssayHomeActivity`.
  `ui-tooling` and `ui-test-manifest` are debug-only.
- No sensitive-permission, background-location, Accessibility, VPN or SMS declarations
  apply.

## Policy notes

- **Security-tool category.** The Local quick check reads an APK the user picks and reports
  package facts; it neither modifies nor installs anything. No special Play declaration
  applies that I can find. **OWNER CHECK:** read the Console's questions for anything about
  security or malware-analysis tools.
- **Hand-off text.** The two share buttons open Android's chooser with a short line naming
  the repository and run state; nothing else leaves the app by sharing.
- **Third-party workflow reference.** The workflow the app proposes calls reusable workflows
  in `mbaliga/assay` at the pinned commit `b41d86cfeb5104cd939c0c4a65fd98e112e9e766` (engine
  1.15.0, PR #39; re-pin `ASSAY_REF` to its merge commit after
  merging; results from an older engine read Not checked and offer "Update the workflow"), and
  carries a weekly schedule. **OWNER CHECK:** that repository must be public for the
  workflow to run in other people's repositories (it is not stated in this repo), and the
  privacy policy names it. Decide whether the store text and policy should name the
  publisher's GitHub account.

## Release notes (versionCode 5, versionName 1.4.0)

`fastlane/metadata/android/en-US/changelogs/5.txt` (413 characters). It names the release check, the first-run
guide, the connection messages and Assay Pro. Add for internal testers: "Please report anything on a real device:
Android version, phone model, what you tapped and what you saw. Nothing has been verified on a device by the
developer."

## Internal-testing release notes (versionCode 4, versionName 1.3.0, earlier)

Internal testing, English (en-US):

```
First internal build of Assay. Connect GitHub with a token you create, add a repository
and open a pull request that adds the audit workflow. Run an audit on GitHub's runners and
read findings on the phone. Propose a fix, then approve or reject it after its proof has
passed. Also: Local quick check of an APK, snapshot import, sample data, dark and light
themes. Please report anything on a real device: Android version, phone model, what you
tapped and what you saw. Nothing has been verified on a device by the developer.
```

(About 470 characters; Play's limit for release notes is 500.)

## Listing gate: claim to evidence

All CI/test evidence below is from `docs/STATUS.md` and the test names; none is device
behaviour. Do not upload until the owner has run the app on a phone.

| Listing claim | Where it comes from |
|---|---|
| One answer per app: Ready, Not ready, Not checked; a check that could not run is never ready | `ReleaseVerdict.kt`, `ReleaseVerdictTest`, `docs/RELEASE-CHECK.md` |
| What it checks (secrets, 49 Android rules: 23 for Kotlin, 11 for Java, 15 for build, manifest and config files; Gradle dependencies without a lockfile, release APK with a throwaway key) | `docs/RELEASE-CHECK.md` (engine, PR #36), `CallerWorkflow.kt` (resolve_dependencies, release APK) |
| Blocking, to review, accepted risks (who, why, until), not checked in the engine's words | `ReleaseScreens.kt`, `ReleaseVerdict.kt` |
| Token rejected, missing permission, rate limit, offline: said plainly, results kept with when they were read | `Connection.kt`, `RobustnessTest` |
| Free: one public app, sample, Scan an APK; Pro: every app, private repositories, history; one purchase, no subscription | `ProGate` in `ReleaseVerdict.kt`, `Billing.kt`, `BillingTest` |
| Token stored encrypted in the Keystore, out of backups | `TokenStore.kt`, manifest, `data_extraction_rules.xml`, `NetworkPolicyTest` (asserts backups off) |
| Add workflow opens a PR, never merges | `proposeCallerWorkflow`, `docs/ANDROID-CONSOLE.md` |
| Scanners run in GitHub Actions; weekly schedule | `CallerWorkflow.kt` template (cron `23 4 * * 1`), `FirstRunScreen.kt` |
| Four scanners, MobSF optional | `FirstRunScreen.kt`; `docs/RUNNER-ACTIONS.md` |
| Run states and Complete only on matching index | `docs/ANDROID-CONSOLE.md`, `RunDisplay.kt`, `RunDisplayTest` |
| Findings worst first, filters, hide, snooze, links to line | `FindingsScreens.kt`, `Findings.kt` (`FindingLinks`), `LocalMarks.kt` |
| Propose a fix, approve or reject only after proof; Approve by hold; Reject needs a reason; named as `human:<login>` | `ConsoleViewModel.kt`, `CandidateScreens.kt` |
| Open PR for approved fix, no merge | `openFixPr` |
| Accept risk via PR, expiring | `confirmAccept`, `docs/ACCEPTED-RISK.md` |
| Issue only after the draft, never for secrets | `requestIssue`, `confirmIssue` |
| Model choice list, keys never entered in the app, host shown | `ModelPrefs.kt`, `ModelsScreen.kt` |
| Local quick check, snapshot import, sample | `LocalApkAudit.kt`, `docs/ANDROID-CONSOLE.md` |
| Themes, density, guidance, haptics, immersive | `Appearance.kt`, `SettingsScreens.kt` |
| No analytics; developer receives nothing | `CLAUDE.md` rule 5, source, `NetworkPolicyTest` |

## Store assets still needed

None exists in the repo (`fastlane/.../images/` is absent, and `app/src/test/screenshots/`
holds Robolectric/Roborazzi test renders, not store art).

- **512 x 512 icon** (PNG, 32-bit, up to 1 MB). The launcher icon is vector
  (`ic_assay_foreground.xml`, `ic_assay_monochrome.xml`); a 512 px render has to be made.
- **Feature graphic 1024 x 500** (PNG or JPEG, no alpha).
- **Phone screenshots**, at least 2 (up to 8), 16:9 or 9:16, 320 to 3840 px per side. Suggested
  set, each from the sample project so no real repository appears: the Bench, a finding
  with its line link, a candidate in the proof view, the Approve hold, the Models screen
  with its cloud / local marks, Settings.
- Optional tablet screenshots (7- and 10-inch) if tablets are targeted.
- The test renders in `app/src/test/screenshots/` could be a starting point but are
  Robolectric output, not device captures; take real captures on a phone.
- **No real repository names, tokens, usernames or finding text** in any screenshot.

## OWNER CHECK list

1. **Hosting.** Privacy policy URL and website do not exist in the repo; confirm the URLs and
   that `assay@asystemofcells.com` delivers.
2. **Crash-recovery library.** `android-console/shared-libraries` is an unchecked-out
   submodule here (pinned `6da7796`), so I could not read the library. The policy says
   reports stay local and leave only if the user shares them, based on the comment in
   `AssayApplication.kt`, and lists contents from the sibling Ping sheet (same library,
   possibly a different version). Check the pinned version's report contents, share
   options and system-log writes before publishing.
3. **Data safety "shared" answer** for the GitHub transfer (above).
4. **Deletion option** for a no-account app.
5. **Merged release manifest.** No release build has been made. Verify permissions, exported
   components and that debug-only entries are absent.
6. **R8 / release build.** `build.gradle.kts` enables minify and shrink for release and
   signing reads `ASSAY_KEYSTORE_*` from the environment (`docs/RELEASE.md`); no release
   artifact or upload key is in the repo (`STATUS.md` lists the keystore as not supplied).
   Release builds produce an APK on a tag in `release.yml`; there is **no AAB lane** in the
   repo, and Play requires an AAB. **OWNER CHECK:** add `:app:bundleRelease`.
7. **Account type** (personal vs organisation) and any closed-test requirement for
   production access. Not recorded in the repo. Internal testing is optional.
8. **Documentation drift in the repo (not changed here).** `README.md` still says "The app
   requests no Internet permission" and `docs/ANDROID-CONSOLE.md` says "No Internet
   permission" in "Local APK handling" and package `dev.assay`; the manifest declares
   `INTERNET`, and the app id is `com.asoc.assay`. The store text follows the manifest.
9. **Throwaway GitHub account, test repository and token** for App access, with a finished
   audit already present.
10. **Pinned workflow reference** `mbaliga/assay@efafff4...`: confirm it is public and that
    the pinned commit is the one you want to keep recommending.
11. **Tags and category** (Console's fixed list).
12. **Generative-AI declaration** and security-tool questions, if Console asks.
13. **Device behaviour.** Nothing was run on a device. On-device behaviour of every screen,
    the Keystore, the file picker, the share sheet, haptics, immersive navigation and the
    actual GitHub round-trips is **NEEDS-DEVICE-VALIDATION**.
14. **Target API.** `targetSdk 36` is believed to meet Play's current rule; re-check at
    submit time.
15. **Run-state names** in the description (Queued to No run yet) match the
    docs; re-read them against the live app once.

## Pre-submit checklist

- [ ] Create the upload keystore and set the four `ASSAY_KEYSTORE_*` secrets; produce a signed release AAB
- [ ] Inspect the merged release manifest and R8 output
- [ ] Run the app on a phone; walk the full description against what you see; cut anything you cannot confirm
- [ ] Host the privacy policy; fill the Data safety form to match it
- [ ] Make the 512 px icon, feature graphic and screenshots (sample data only)
- [ ] Create the reviewer GitHub account, repository and token; fill App access
- [ ] Upload `title.txt`, `short_description.txt`, `full_description.txt` and the release notes for versionCode 4
