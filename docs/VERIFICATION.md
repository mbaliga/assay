# Verification matrix

Verification is split into three levels:

- **implemented** — code and contracts exist in this repository;
- **mechanically verified** — repository-controlled acceptance or CI evidence exists;
- **environment-certified** — the capability has also been exercised in the actual deployment environment.

No row may be promoted by prose. Promotion requires the named mechanical or deployment evidence.

## Capability matrix

| Capability | Current evidence | Status |
|---|---|---|
| Pure-JVM core and packaged CLI | GitHub `gradle check` and `installDist` | mechanically verified |
| Canonical SARIF, severity, redaction, bus, proof and candidate model | deterministic acceptance suites | mechanically verified |
| Gitleaks, Semgrep and OSV command, version and digest enforcement | acceptance suites plus live scanner-contract workflow | mechanically verified |
| Gitleaks, Semgrep and OSV real CLI contract | pinned binaries exercised by `scanner-contracts.yml` | mechanically verified |
| MobSF API lifecycle | fake HTTP server verifies upload, scan, report, error and delete cleanup | mechanically verified against API contract |
| Pinned MobSF container scanning a real APK | actual pinned container and APK required | implemented; environment certification pending |
| Local atomic audit directory | acceptance tests | mechanically verified |
| Remote `assay/audit` disconnected publication | real local bare Git remote verifies orphan history and stale lease rejection | mechanically verified locally |
| Hosted `assay/audit` publication | production Git credentials and remote required | implemented; environment certification pending |
| Candidate JSON persistence and locking | round-trip, tamper, stale revision, symlink and concurrent-process tests | mechanically verified |
| Git fix branch and application contract | temporary real Git repositories | mechanically verified |
| End-to-end candidate CLI lifecycle | real temporary Git worktree and packaged-command tests | mechanically verified |
| Fonebrew proposal gateway | integration acceptance tests | mechanically verified at file/CLI boundary |
| Orrery status projection | integration acceptance tests | mechanically verified at file/CLI boundary |
| Optional ASOM explanation boundary | read-only integration acceptance tests | mechanically verified at type boundary |
| Dell/self-hosted runner preflight | fake-tool and environment acceptance tests | mechanically verified; Dell certification pending |
| Android 1.1 first-run home | APK assembly and lint workflow | mechanically verified |
| Android local APK quick check | compiler/lint verification of bounded private-copy inspection, API guards and cleanup path | mechanically verified in build; physical-device smoke test pending |
| Android verified snapshot parser and review UI | strict parser implementation plus APK assembly/lint | mechanically verified in build; physical-device smoke test pending |
| Android sample project | built-in clearly labelled sample data plus APK assembly/lint | mechanically verified |
| Android no-network posture | manifest and lint verification; no Internet permission | mechanically verified in build |
| Android release signing and distribution | stable release credentials and physical device required | pending |
| Product definition: promise, IA, personas, journeys and v2 roadmap | repository documentation review | implemented; user-research validation pending |

## CI evidence policy

Exact current-head workflow run IDs belong in the pull-request description and GitHub Actions history, not in this committed file.

Reason: editing this file creates a new commit and therefore immediately makes any embedded “current head” SHA obsolete. The PR description can be updated without changing the branch head and is the authoritative exact-head verification record for the active PR.

For an exact release or deployment record, capture:

- commit SHA;
- workflow name and run ID;
- workflow conclusion;
- artifact ID and artifact digest;
- extracted APK/CLI digest when distributed;
- signing identity for a release build;
- date and responsible human/operator.

Repository-controlled verification lanes:

1. **CI** — JVM acceptance suites and packaged CLI.
2. **Scanner contracts** — real pinned Gitleaks, Semgrep and OSV execution contracts.
3. **Android console** — Android APK assembly, lint and artifact publication.

A release tag or deployment certification record should reference one exact commit for which all required lanes passed.

## Android physical-device certification

Before calling Android 1.1 device-certified, record evidence for:

1. Install the intended APK on at least one supported physical device.
2. Confirm the home screen exposes **Scan an APK**, **Open verified audit** and **Explore a sample project**.
3. Run **Scan an APK** against a valid debug APK.
4. Run it against a valid release APK.
5. Confirm malformed, empty and non-APK files fail without a clean-looking result.
6. Confirm an oversized-file path is rejected or safely bounded.
7. Confirm the temporary APK is not retained after success or failure.
8. Confirm the report is labelled **Local quick check**.
9. Confirm the app makes no network request and has no Internet permission.
10. Open a real valid runner snapshot.
11. Reject a tampered, oversized and schema-incompatible snapshot.
12. Confirm the sample project is always labelled **Sample data**.
13. Test TalkBack, text scaling, dark/light appearance, long content and scrolling.
14. Confirm copyable decision commands retain placeholders and do not execute in-app.
15. Record device model, Android version, APK digest, result and tester identity.

## Remaining deployment certification

Before calling a deployment fully certified, record evidence for all applicable items:

1. Dell runner installed under a dedicated non-root account.
2. Runner preflight succeeds against installed tools and private work directories.
3. Cancellation and restart leave no source, APK, credential or temporary evidence behind.
4. Pinned MobSF container scans a representative APK and deletes the uploaded sample.
5. Production credentials publish and re-read the hosted `assay/audit` branch with a correct lease.
6. Android physical-device certification above is complete.
7. Release signing, retention and distribution procedures are recorded.
8. Installed Fonebrew and Orrery transports preserve source identity and authority boundaries.
9. Optional ASOM is exercised only where an actual provider is configured.
10. Product personas and comprehension assumptions are validated with real users before being treated as research findings.

## Certification record template

```text
Capability:
Environment:
Repository/commit:
Workflow or command:
Artifact/image/tool digest:
Expected result:
Observed result:
Evidence location:
Operator/tester:
Date/timezone:
Limitations or follow-up:
```

A failed or partial result remains failed or partial. It must not be summarized as certified.

## Owner checks: phone readiness (NEEDS-DEVICE-VALIDATION)

Added from `docs/EXECUTION_BRIEF.md` section 5. Each item stays NEEDS-DEVICE-VALIDATION until the owner reports a result.

1. Install the debug APK on the phone; the first-run screen appears.
2. Paste a fine-grained PAT; your login shows.
3. "Add from GitHub" lists your repos; pick two public ones; two PRs appear on GitHub.
4. Merge one PR, tap Run; state moves queued -> running -> complete.
5. Fleet home shows counts; open the list; open one finding; "Open on GitHub" lands on the right line.
6. Run again; "new since last run" is empty.
7. Rotate, background and return mid-run; state is still correct.
8. Force-stop and reopen; token and repos persist.

Stage 1 additions (NEEDS-DEVICE-VALIDATION): the Add-from-GitHub list scrolls and "Load more" works with more than 30 repositories; selecting a private repository with the self-hosted switch on writes that runner label into its pull request, and a public repository never does; the weekly schedule produces a run on a merged repository.

Stage 2 additions (NEEDS-DEVICE-VALIDATION): after a real audit run, Home shows that run's state and counts; Open findings lists them worst first; the finding detail's "Open on GitHub" lands on the audited commit at the right line; Hide removes a finding from the counts and the hidden count shows; "Create issue" is absent on a Gitleaks finding and, on a public repository, asks for confirmation that says the issue will be public.

Stage 3 additions (NEEDS-DEVICE-VALIDATION): on a fresh install the three steps appear instead of Home; "Create the token on GitHub (pre-filled)" opens GitHub's token form with the name and the permissions already set; after saving a token the path stays open until a repository is added; "Scan an APK" and "Explore the sample" work from it and return to it; after "Go to Home" a force-stop and reopen goes to Home.

Stage 4 additions (NEEDS-DEVICE-VALIDATION): with TalkBack on, every switch reads its label, then "switch" and its state, and findings rows read "Open finding"; the installed debug build is `com.asoc.assay.debug` and does not replace an old `dev.assay` build; once a tag has produced a signed APK, a second signed build installs over the first as an upgrade, and `apksigner verify --print-certs` shows the owner's certificate.

WP4a additions (NEEDS-DEVICE-VALIDATION): run the audit workflow with `ai: fake`, then on the phone open a non-secret finding and tap "Show AI explanation": it shows a line saying it is a FAKE test provider and not a scanner result; a Gitleaks finding offers no explanation; with `ai: cloud:<provider>` and the `ASSAY_MODEL_KEY` secret set, the explanation names the cloud provider and model and carries the cloud note.

WP5 additions (NEEDS-DEVICE-VALIDATION): with a candidate on `assay/candidates` in `proof_passed`, open it from Candidates, tap Load changes (files and totals appear), tap Approve, read the confirmation (it names you and the revision), confirm, then after a minute tap Load candidates: the candidate shows `approved` and "approved by a person". The run in GitHub shows `Recorded approve ... as human:<your login>`. Open pull request creates a pull request from `assay/fix/<id>` and does not merge it. On a repository with the older `assay.yml`, a decision shows the "older Assay workflow" explanation.

WP5b additions (NEEDS-DEVICE-VALIDATION and NEEDS-OWNER-VALIDATION): after a COMPLETE audit, open a non-secret finding, tap "Propose a fix", read the confirmation (it names the model and what is sent), confirm. In GitHub, the run shows `propose`, `prove` and `record` jobs; with `fake` selected (the owner may need to pick it, since the default is `cloud:anthropic`) it proposes a placeholder patch to a README. When it finishes, Candidates, Load candidates shows a `proof passed` candidate for that finding. This is the first time the three workflows run on a real repository, so expect to read their logs.

Accepted-risk additions (NEEDS-DEVICE-VALIDATION): open a non-secret finding, tap "Accept this risk", type a reason, pick a period, confirm: a pull request appears adding `.assay-accepted-risk.json` with your login. Merge it, run an audit, reload findings: the finding is hidden from the list and counts, Home says "1 accepted risk not counted", the "Show the 1 accepted risk" switch brings it back labelled `ACCEPTED RISK until <date>`, and its detail shows who, why and until when. A Gitleaks finding offers no Accept button.

Models additions (NEEDS-DEVICE-VALIDATION): Settings, Choose a model lists five cloud providers, ASOM and the test provider, each cloud one naming its single host; selecting one shows "(selected)" and survives a force-stop; "Open secrets for <repo>" opens that repository's Actions secrets page; with ASOM or the test provider selected, "Propose a fix" confirmation names that choice. With ASOM selected on a self-hosted runner that runs ASOM, a proposal runs with no key.

Hyle and rooms additions (NEEDS-DEVICE-VALIDATION): the app uses Hyle's violet and surfaces in dark and light; the bottom bar shows five tabs (Repos, Runs, Bench, Candidates, Settings), the selected one with its name, and TalkBack reads every tab's name; the open room's tab is the raised one. From the Bench, swipe left to Candidates and right to Repos; swipe back to return; the system Back button from any room returns to the Bench. At 200 % font all five tabs are still reachable. Bench shows Needs you, Running and Recent where there is something to show.

## Owner checks: Linux tarball (NEEDS-OWNER-VALIDATION)
On a real Linux host with systemd and Java 17 or newer:
1. Download `assay-<version>-linux.tar.gz` and its `.sha256` from the CI artifact; `sha256sum -c` must pass.
2. Extract, then `./install.sh --dry-run --with-systemd`, then `sudo ./install.sh --with-systemd`.
3. `/opt/assay/bin/assay` prints its usage; `sudo /opt/assay/scripts/install-tools.sh` installs Gitleaks and OSV-Scanner (a checksum mismatch must install nothing) and writes `tool-lock.json`.
4. `systemctl status assay-runner-preflight.service` shows the unit loaded; run `assay audit` on a small repository.
5. `sudo ./install.sh --uninstall` removes what was installed.

## Owner checks: rooms (NEEDS-DEVICE-VALIDATION)
On a phone, with the debug or release build:
1. Bench: swipe left and right (Candidates, Repos), pull the Bench down (Runs) and up past its end (Settings). Ordinary scrolling must never change room. Back from any room returns to the Bench.
2. Bring two fingers together on the Bench (Portfolio) and spread them (back). The Zoom buttons do the same.
3. Candidates: open a proof-passed candidate. Hold Approve for about 0.6 s (the ring fills; letting go early must do nothing). With TalkBack on, the same action must be available as a long-click. Reject must refuse an empty reason.
4. Settings, Appearance: try each Guidance setting on the proof view, switch theme, turn Immersive mode on (system bars hide, the top margin shows the room and how many things need you, Show controls brings the bar back) and off again.
5. A hardware keyboard: Alt with the arrow keys and Esc.
6. TalkBack: the screen offers room and zoom actions; every control has a spoken label.
7. Haptics: a tick when a room settles, a confirm pulse when an approval hold completes, a reject pulse on rejecting. Turn the Haptics switch off and confirm silence.
8. Fresh install: the cell-growth loader plays once (under a second) and a tap skips it.
9. Runs: pull the room down from its top: the selected repository refreshes once (not while it is busy); Candidates likewise loads candidates. Pulling Runs up returns to the Bench. With two repositories choose each in the selector. "Earlier runs" lists up to four older runs, none called Complete without a matching index.
10. Runs: Share to Fonebrew Audit and Share status to Orrery open the system share sheet with a short plain-text message; confirm Fonebrew and Orrery appear as targets if installed and that no secret is in the text.
11. Bench: swipe a Needs you line left (it moves to Snoozed) and right (it opens). A swipe that starts in the top margin or on a Running line still changes room. Spread two fingers on a Needs you line or a candidate: it opens.
12. Settings, Appearance, Density: Compact fits visibly more lines; buttons stay easy to hit. A running mark pulses three times and stops; a failed mark contracts once. With the phone's animations off nothing moves.

## Owner checks: journeys on a real phone (NEEDS-DEVICE-VALIDATION)
J1 is proven on a CI emulator only. On a computer with a USB-connected phone (developer options and USB debugging on,
the computer's key accepted), with Maestro 2.13.0 installed and `adb devices` listing the phone as `device`:
1. Build the fixture: `cd fixtures/journey-app && ./gradlew assembleDebug`.
2. Run: `assay journeys-run --apk fixtures/journey-app/app/build/outputs/apk/debug/app-debug.apk --app-id dev.assayjourney --flows fixtures/journey-app/.maestro --out journeys-out`. Expect exit 1: greet PASSED, checkout-broken-on-purpose FAILED.
3. Open `journeys-out/runs/<run>/<device-key>/journey-report.v1.json`: the device is `physical`, with your phone's maker, model, Android version and screen size; the failure names the `assertCondition … Checkout` step; the report contains no device serial (compare with `adb devices`).
4. Open the screenshots: greet has two (`welcome`, `greeted`) at the phone's resolution; the checkout failure shot shows the screen at the moment the Checkout check failed. Note whether `playStoreReady` matches what Play Console accepts when you upload one.
5. With two phones connected, the run refuses without `--device <serial>`; with it, each phone gets its own `<device-key>` folder.
6. Watch network use during a run (for example with a firewall log): Maestro should make no calls beyond the phone and localhost.
