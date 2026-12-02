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

`assay audit` reads the file from the audited repository, matches fingerprints and writes `runs/<run-id>/accepted-risk.v1.json` beside the evidence. It lists `accepted` (live), `expired` (the finding counts as open again), `unmatched` (the finding is gone, so the entry can be deleted) and `refused`. A committed secret (a Gitleaks finding) is always refused: it must be rotated, not accepted. An entry dated in the future is refused. The audit prints a one-line summary.

## On the phone

Finding detail shows who accepted it, when, why and until when, and says the scanner still reports it. The findings list hides accepted risks by default with a visible count and a switch to show them; Home counts exclude them and say how many were not counted. An expired acceptance is shown as open again.

"Accept this risk" (signed in, non-secret findings only) opens a pull request that adds the entry in your name, dated today, expiring after 30, 90, 180 or 365 days, with the reason you typed. It changes nothing until it is merged and the next audit runs.
