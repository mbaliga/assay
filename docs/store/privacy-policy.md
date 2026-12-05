# Privacy Policy — Assay

> **Draft for owner review.** Working copy of the hosted page. It describes what the
> source of `main` does for version 1.3.0 (versionCode 4), read on 5 December 2026. It
> is not a statement about a release build, which has not been made or run. Re-check it
> against the release you publish and against `play-console.md` (the Data safety answers
> must agree with this page).
>
> Proposed hosted URL: **https://asystemofcells.com/assay/privacy** (a proposal; confirm
> before the page goes live).

**Last updated: 5 December 2026**

Assay is an Android app (package `com.asoc.assay`) made by **A System of Cells**. It is a
console for security audits of your own GitHub repositories.

## The short version

A System of Cells receives nothing from the app. We run no server that the app talks to.
The app has no accounts of ours, no advertising, no analytics and no tracking.

The app talks to one service, **GitHub**, using a personal access token that you create.
It does so only when you tap a button that starts a GitHub action. It does not sync, poll
or refresh in the background.

## What we collect

**Nothing.** No data from the app is sent to A System of Cells or to any server we run.
Everything the app sends goes to GitHub, as listed below, or stays on your phone.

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

## The only service the app contacts

| Service | When | What is sent |
|---|---|---|
| GitHub API (`api.github.com`) | Only after you tap a button that says it uses GitHub: Check token, Pick repositories, Check, Add workflow, Run audit now, Refresh, Load findings, Load candidates, Approve or Reject, Propose a fix, Open pull request, Accept risk, Create issue | Your token; the repository names you added (`owner/repo`) and branch names; and, depending on the action, the request itself (see below) |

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

Links the app opens (to a run, a pull request, an issue or a line of code) open
`github.com` in your browser, only after you tap them. The app opens no other links.

## Where the audits and AI run

The scanners (Gitleaks, Semgrep, OSV-Scanner and optionally MobSF) run in **your
repository's GitHub Actions**, on GitHub's runners or on a self-hosted runner you name,
never on your phone and never on a server of ours.

AI is optional. It only writes explanations and proposed fixes. **The app does not send
any code, finding or AI request to a model.** In Settings you choose which model your
repository's workflow should use: Anthropic, OpenAI, DeepSeek, Grok (xAI), Gemini (Google),
ASOM on a self-hosted runner, or a test provider that is not a model. If you choose a
cloud provider, **your workflow** calls it, using a key you store as a GitHub Actions
secret on your repository. The app never asks for or holds that key. According to the
app's own description, a model sees, for a proposed fix, the rule, the file path, the line,
the message with secrets redacted and the content of that file (up to 12,000 characters),
and for an explanation the same without the file; never a secret finding, never the rest of
the repository and never your token. What the provider does with that text is governed by
its own terms.

## Things that stay on your phone

In the app's private storage:

- Your encrypted token.
- The repositories and output branches you added, and which one is selected.
- Findings you hid, candidates you bookmarked, lines you snoozed and the reason you gave
  for a rejection.
- Your choices: model, theme, guidance level, density, immersive mode, haptics, and
  whether you finished the first-run steps.

Audit results, findings and candidates that the app reads from GitHub are held in memory
while you use the app. The app does not write them to storage.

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

The app shows no notifications, runs no background work and does not ask for location,
contacts, storage, camera, microphone or phone permissions. It reads an APK or a snapshot
only through Android's file picker, and only the file you choose.

## Keeping and deleting

There is no account and A System of Cells holds no data about you, so there is nothing for
us to delete. On your phone, you can remove your token (Settings) and any repository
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
