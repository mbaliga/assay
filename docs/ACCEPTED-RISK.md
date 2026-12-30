# Accepted risk

A person can record that they accept a finding for a while. This never hides, edits or re-scores the finding: the scanner still reports it, the ratified `.assay/` findings are unchanged, and the engine only publishes a separate report saying which findings carry a live acceptance.

## The file

`.assay-accepted-risk.json` at the root of the scanned repository, committed and reviewed like any other change:

```json
{
  "schemaVersion": "1.0.0",
  "accepted": [
    {
      "fingerprint": "<64 hex characters, shown on the finding>",
      "reason": "Only loads our own bundled pages (10 to 500 characters)",
      "acceptedBy": "human:octocat",
      "acceptedAt": "2026-12-02",
      "expires": "2027-03-02"
    }
  ]
}
```

Rules, enforced by the engine (`AcceptedRiskFile.parse`):

- exactly these fields, one entry per fingerprint, at most 1,000 entries, at most 512 KB;
- a reason that says why (10 to 500 characters) and a named person;
- an acceptance always expires, and never more than 366 days after it was made;
- the file is data: a symlink, an unknown field or a bad date makes the engine ignore the whole file and say so. A bad file can never hide a finding or fail a run.

## What the engine does

`assay audit` reads the file from the audited repository, matches fingerprints and writes `runs/<run-id>/accepted-risk.v1.json` beside the evidence. It lists `accepted` (live), `expired` (the finding counts as open again), `unmatched` (no finding has that fingerprint now: either it is gone, or the code at it changed, because a fingerprint is the scanner, the rule, the file and the code at the finding (not its line numbers), so a line added above an accepted finding leaves it accepted, while editing the accepted line, editing the code around a Semgrep finding (the 10 lines above it and the 5 below, compared without indentation or blank lines, so removing an `if (BuildConfig.DEBUG)` guard around it ends the acceptance), renaming the file or a different key on a marked line makes a new finding that blocks again; the same code twice in one file is one finding, covered by one entry; MobSF gives no code text for a finding in the APK, so its finding is the decompiled class and line instead, one per line, and a rebuild that moves the code (or renames the class, as R8 does) makes it a new finding to accept again; the app shows unmatched entries as no longer matching) and `refused`. A committed secret (a Gitleaks finding) is refused: it must be rotated, not accepted. The one exception is a low-confidence match (`generic-api-key`: a keyword next to a random-looking value) whose entry carries `"notASecret": true`, meaning a person says it is not a secret at all (a placeholder, a public identifier). That mark has a reason, a name and an expiry like any entry. A provider-format key (AWS, GitHub, Stripe, a private key and the rest) is refused even when marked, and `notASecret` on a non-secret finding is refused. An entry dated in the future is refused. The audit prints a one-line summary.

## On the phone

Finding detail shows who accepted it, when, why and until when, and says the scanner still reports it. The findings list hides accepted risks by default with a visible count and a switch to show them; Home counts exclude them and say how many were not counted. An expired acceptance is shown as open again.

"Accept this risk" (signed in, non-secret findings), or "Mark as not a secret" (low-confidence secret matches only), opens a pull request from the branch `assay/accepted-risk` that adds the entry in your name, dated today, expiring after 30, 90, 180 or 365 days, with the reason you typed. While that pull request is open, every further decision is committed to it (with its reason as a comment) instead of opening another, so decisions never conflict with each other; merge it once to record them all. It changes nothing until it is merged and the next audit runs.
