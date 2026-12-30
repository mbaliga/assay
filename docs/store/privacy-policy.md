# Privacy Policy — Assay

> **Draft for owner review.** Working copy of the hosted page. It describes what the
> source of PR #37 does for version 1.4.0 (versionCode 5), read on 22 December 2026. It
> is not a statement about a release build, which has not been made or run. Re-check it
> against the release you publish and against `play-console.md` (the Data safety answers
> must agree with this page).
>
> Proposed hosted URL: **https://asystemofcells.com/assay/privacy** (a proposal; confirm
> before the page goes live).

**Last updated: 22 December 2026**

Assay is an Android app (package `com.asoc.assay`) made by **A System of Cells**. It is a
release check for your own Android apps: before you ship, it tells you whether anything in an app's
GitHub repository should stop the release, from security scanners that run in that repository's
own GitHub Actions.

## The short version

A System of Cells receives nothing from the app. We run no server that the app talks to.
The app has no accounts of ours, no advertising, no analytics and no tracking.

The app talks to two services. **GitHub**, using a personal access token that you create,
only when you tap a button that uses GitHub; it does not sync, poll or refresh in the
background. And **Google Play**, through the Play Store app on your phone, to sell and
confirm the one optional purchase, Assay Pro.

## What we collect

**Nothing.** No data from the app is sent to A System of Cells or to any server we run.
Everything the app sends goes to GitHub or Google Play, as listed below, or stays on your
phone.

## Your GitHub token

To start audits and read their results, the app needs a fine-grained personal access token
that you create on GitHub. The app links to GitHub's token form with a name and the
permissions it uses already chosen: Contents, Pull requests, Workflows, Actions and Issues
(write) and Metadata (read). You can change them on GitHub.

- The token is stored on your phone, encrypted with a key held in the Android Keystore
  (AES-256-GCM, a key that cannot be exported).
- It is sent only to `api.github.com`, as an authorisation header, over HTTPS. The app
  refuses to follow redirects or paging links that lead anywhere else.
- It is never written to a log, never sent to us and never sent to an AI provider.
- Clear token in Settings removes it and deletes the key. Revoke it on GitHub as well if
  you want it to stop working.

The app turns off Android cloud backup and excludes its data from phone-to-phone transfer
in its data-extraction rules, so the token and the app's other stored data are not copied
to your Google account by Android Auto Backup.

## The services the app contacts

| Service | When | What is sent |
|---|---|---|
| GitHub API (`api.github.com`) | Only after you tap a button that uses GitHub: Check token, Pick apps, Check now or Check all apps, Run a release check, Load history, Check, Add workflow, Run audit now, Refresh, Load findings, Load candidates, Approve or Reject, Propose a fix, Open pull request, Accept this risk, Create issue | Your token; the repository names you added (`owner/repo`) and branch names; and, depending on the action, the request itself (see below) |
| Google Play, through the Play Store app on your phone (Google Play Billing Library) | When the app starts, to ask whether you own Assay Pro and its price; and when you tap Buy Assay Pro or Restore purchase | A request for the price of Assay Pro and for your purchases of this app, made by the Play Store app under the Google account signed in to it. The app sends nothing of yours: no token, no repository, no finding |

What each action sends to GitHub:

- **Check token:** a request for your GitHub account. The app shows your login and keeps
  it in memory to name you on decisions.
- **Pick repositories:** a request for the repositories your token can see.
- **Add workflow:** a new branch and a pull request that adds `.github/workflows/assay.yml`
  to the repository you chose. The workflow refers to a reusable workflow in the public
  repository `mbaliga/assay` at a fixed commit. It also runs an audit on a weekly schedule
  after you merge it.
- **Run audit now, Propose a fix, Approve or Reject:** a workflow dispatch with its inputs:
  the branch name, the scanners chosen, whether to build an APK, and for a decision the
  candidate identifier and revision, or for a proposed fix the finding's identifier and the
  model choice. Your reason for rejecting a fix is **not** sent; it is kept only on your
  phone.
- **Check now, Check all apps, Load history:** read-only requests for whether the
  repository is private (the free version checks one public app), its latest workflow
  run, and the results published on the output branch, for the latest run or for the
  last ten runs.
- **Run a release check:** a workflow dispatch with every scanner and the release APK
  build turned on.
- **Refresh, Load findings, Load candidates, Load diff:** read-only requests for run
  status, files on the output branch (`.assay/` results, and the candidates record on
  `assay/candidates`), commits, and the changed files of a fix branch.
- **Open pull request for a fix:** a pull request from the fix branch, with a title and body
  the app writes.
- **Accept risk:** a branch and pull request that adds an entry to
  `.assay-accepted-risk.json` in your repository. The entry holds the finding's identifier,
  the **reason you typed**, your GitHub login, and its start and expiry dates.
- **Create issue:** an issue whose title and body the app drafts from a finding's rule,
  file path and location. You see the draft first, and the app says whether the repository
  is public. Secret findings never get an issue.

GitHub's own terms and privacy statement apply to what GitHub does with these requests.

Links the app opens (to a run, a pull request, an issue, a line of code, or GitHub's
form for a new token) open `github.com` in your browser, only after you tap them. The app
opens no other links.

## Buying Assay Pro

Assay Pro is an optional one-time purchase sold through Google Play. Google Play shows the
price, takes the payment and keeps the record of it, under its own terms and privacy
policy. The app never sees your payment card, name or address. The app receives from
Google Play only a record of the purchase (whether it is complete or pending, whether it
has been acknowledged, and Google Play's purchase token), uses it on the phone to turn Pro
on, and tells Google Play the purchase was delivered (acknowledgement), as Google Play
requires. The app stores only whether Google Play last confirmed that you own Pro, and
when. There is no server of ours involved.

As for any app sold on Google Play, Google Play gives the developer reports about sales
(for example order numbers, the country and the amount) in the Play Console. They do not
come from the app.

## Where the audits and AI run

The scanners (Gitleaks, Semgrep, OSV-Scanner and optionally MobSF) run in **your
repository's GitHub Actions**, on GitHub's runners or on a self-hosted runner you name,
never on your phone and never on a server of ours. OSV-Scanner looks up known advisories at
osv.dev (Google's Open Source Vulnerabilities database): it sends the names and versions of the
libraries your app uses, never your code. This is a request your workflow makes, not the app.

AI is optional. It only writes explanations and proposed fixes. **The app does not send
any code, finding or AI request to a model.** In Settings you choose which model your
repository's workflow should use: Anthropic, OpenAI, DeepSeek, Grok (xAI), Gemini (Google),
ASOM on a self-hosted runner, or a test provider that is not a model. If you choose a
cloud provider, **your workflow** calls it, using a key you store as a GitHub Actions
secret on your repository. The app never asks for or holds that key. According to the
app's own description, a model sees, for a proposed fix, the rule, the file path, the line,
the message with secrets redacted and the content of that file (up to 12,000 characters),
and for an explanation the same without the file; never a secret finding, never a file in which
the audit found a secret, never the rest of the repository and never your token. What the provider does with that text is governed by
its own terms.

## Things that stay on your phone

In the app's private storage:

- Your encrypted token.
- The repositories and output branches you added, and which one is selected.
- Findings you hid, candidates you bookmarked, lines you snoozed and the reason you gave
  for a rejection.
- Your choices: model, theme, guidance level, density, immersive mode, haptics, and
  whether you finished the first-run steps.
- Whether Google Play last confirmed that you own Assay Pro, and when.
- For each app you added, the release-check results the app last read from GitHub (the
  run's identifiers, the findings as the scanners published them, accepted-risk entries
  and the latest workflow run), with when they were read, so the release check still
  shows them when you are offline and after a restart. They are kept in the app's
  no-backup storage and replaced at the next read; removing the repository removes them.

Candidates and history that the app reads from GitHub are held in memory while you use
the app.

**Local quick check.** If you choose Scan an APK, the app copies the APK you selected into
its private cache, inspects it on the phone, and deletes the copy when the check ends. The
report is kept in memory. The APK is not uploaded. **Open verified audit** reads the JSON
snapshot file you select, on the phone.

**Share to Fonebrew Audit** and **Share status to Orrery** open Android's share sheet with
a short line of text naming the repository, branch, run state and counts (it never holds a
token or a finding). The app you pick receives it. The app sends nothing itself.

## Crash reports

If the app crashes, a crash report is saved in the app's private storage and the next launch
shows a recovery screen. The app sends no crash report. A report leaves the phone only if
you choose to share it from that screen. It holds technical details such as the error and
its stack trace, the app version and package name, and your device model and Android
version. Separately, if your phone is set to share usage and diagnostics, Android and
Google Play may collect crash data about apps, including this one; the app does not control
that.

## Permissions

| Permission | Why |
|---|---|
| `INTERNET` | To reach GitHub, only for the actions listed above |
| `com.android.vending.BILLING` | Added by the Google Play Billing Library, so the app can ask the Play Store app about Assay Pro |

The app shows no notifications, runs no background work and does not ask for location,
contacts, storage, camera, microphone or phone permissions. It reads an APK or a snapshot
only through Android's file picker, and only the file you choose.

## Keeping and deleting

There is no account and A System of Cells holds no data about you, so there is nothing for
us to delete. Your purchase of Assay Pro is recorded by Google Play; refunds and purchase
history are handled in Google Play. On your phone, you can remove your token (Settings) and any repository
(Repos) inside the app. Everything else the app stores is removed by Android's Clear
storage for Assay, or by uninstalling. Pull requests, branches, issues, workflow runs and
files the app caused to be created in your repositories belong to your repositories on
GitHub and are not removed by either.

## Children

Assay is a developer tool and is not directed at children. A System of Cells collects no
personal information from anyone, including children.

## Changes

If this policy changes, the "Last updated" date above changes with it, and the revised
policy is published at this same URL.

## Contact

Assay is made by **A System of Cells**. Questions about this policy or the app:
assay@asystemofcells.com
