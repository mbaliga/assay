#!/usr/bin/env python3
"""Release check per app from downloaded fleet-audit artifacts.

Usage: fleet_summary.py DIR [--json]

DIR holds one folder per artifact (fleet-source-<app>, fleet-apk-<app>), each the .assay/ tree
the audit wrote. An app is NOT READY when any pass has a SEV1/SEV2 finding (Gitleaks floors every
secret to SEV1, or SEV2 for a low-confidence match) that is not a live accepted risk (runs/<id>/accepted-risk.v1.json); it is NOT CHECKED when a pass is missing or not COMPLETE, because a
release check that could not run must never read as ready (a Gradle app whose dependencies OSV could
not see is PARTIAL, so NOT CHECKED). The engine marks a MobSF finding that only a debug APK raises
(assay.expectedInDebugBuild, SEV4) when the release build could not be made; it is listed, not
blocking. Reads only; never invents or drops a finding: every finding is still counted.
"""
import json
import pathlib
import sys
from collections import Counter

BLOCKING = {"SEV1", "SEV2"}
ALL_SCANNERS = ("gitleaks", "semgrep", "osv", "mobsf")


def read_pass(folder: pathlib.Path):
    index_path = folder / "assay-index.v1.json"
    if not index_path.is_file():
        return {"state": "MISSING", "explanation": "no audit output (the job failed before writing it)", "results": []}
    index = json.loads(index_path.read_text())
    run_dir = folder / "runs" / str(index.get("runId", ""))
    # Live acceptances from the repository's .assay-accepted-risk.json (docs/ACCEPTED-RISK.md): the
    # finding is still listed, but an accepted risk does not block. Expired ones count as open.
    accepted = set()
    risk_path = (run_dir / "accepted-risk.v1.json").resolve()
    if folder.resolve() in risk_path.parents and risk_path.is_file():
        try:
            risk = json.loads(risk_path.read_text())
            accepted = {e.get("fingerprint") for e in risk.get("accepted", []) if isinstance(e, dict)}
        except (ValueError, AttributeError):
            accepted = set()
    results = []
    for ref in index.get("findingFiles", []):
        rel = ref.get("path", "") if isinstance(ref, dict) else str(ref)
        if not rel.endswith(".sarif"):
            continue
        # Paths are relative to runs/<runId>/ (assay-index.v1 FindingFileRef); ".." is refused.
        if ".." in pathlib.PurePosixPath(rel).parts:
            continue
        path = (folder / "runs" / str(index.get("runId", "")) / rel).resolve()
        if folder.resolve() not in path.parents or not path.is_file():
            continue
        sarif = json.loads(path.read_text())
        for run in sarif.get("runs", []):
            for r in run.get("results", []):
                props = r.get("properties", {})
                loc = ""
                try:
                    phys = r["locations"][0]["physicalLocation"]
                    loc = f'{phys["artifactLocation"]["uri"]}:{phys.get("region", {}).get("startLine", "")}'
                except (KeyError, IndexError):
                    pass
                fingerprint = (r.get("partialFingerprints") or {}).get("assayFingerprint/v1", "")
                item = {
                    "fingerprint": fingerprint,
                    "accepted": fingerprint in accepted,
                    "message": (r.get("message", {}).get("text") or "")[:160],
                    "scanner": props.get("scannerName", "?"),
                    "rule": props.get("ruleId", r.get("ruleId", "?")),
                    "severity": props.get("assaySeverity", "?"),
                    "where": loc,
                }
                for key, short in (("assay.apkVariant", "apkVariant"),
                                   ("assay.expectedInDebugBuild", "expectedInDebugBuild"),
                                   ("assay.severityReason", "severityReason"),
                                   ("assay.packageSource", "packageSource")):
                    if props.get(key):
                        item[short] = props[key][:240]
                results.append(item)
    # Which scanners ran (runs/<id>/scanners.v1.json). A release check is READY only when all four ran across
    # the passes; a pass that does not record it counts as having run none.
    ran = set()
    cov_path = (run_dir / "scanners.v1.json").resolve()
    if folder.resolve() in cov_path.parents and cov_path.is_file():
        try:
            states = json.loads(cov_path.read_text()).get("scanners", {})
            ran = {name for name, state in states.items() if state == "ran"} if isinstance(states, dict) else set()
        except (ValueError, AttributeError):
            ran = set()
    return {"state": index.get("completeness", "?"), "explanation": index.get("explanation") or "", "results": results, "ran": ran}


def verdict(passes):
    findings = [f for p in passes.values() for f in p["results"]]
    expected = [f for f in findings if f.get("expectedInDebugBuild") == "true"]
    blocking = [f for f in findings if f["severity"] in BLOCKING and not f.get("accepted")]
    not_run = [k for k, p in passes.items() if p["state"] != "COMPLETE"]
    ran = set().union(*(p.get("ran", set()) for p in passes.values()))
    not_run += [f"{name} did not run" for name in ALL_SCANNERS if name not in ran]
    if blocking:
        state = "NOT READY"
    elif not_run:
        state = "NOT CHECKED"
    else:
        state = "READY"
    return state, findings, blocking, not_run, expected


def main(argv):
    root = pathlib.Path(argv[1])
    as_json = "--json" in argv
    apps = {}
    for folder in sorted(p for p in root.iterdir() if p.is_dir()) if root.is_dir() else []:
        name = folder.name
        for kind in ("source", "apk"):
            prefix = f"fleet-{kind}-"
            if name.startswith(prefix):
                apps.setdefault(name[len(prefix):], {})[kind] = read_pass(folder)
    for app in apps.values():
        for kind in ("source", "apk"):
            app.setdefault(kind, {"state": "MISSING", "explanation": "no artifact", "results": []})

    report = {}
    for app, passes in sorted(apps.items()):
        state, findings, blocking, not_run, expected = verdict(passes)
        report[app] = {
            "state": state,
            "passes": {k: {"state": p["state"], "explanation": p["explanation"][:300], "findings": len(p["results"])} for k, p in passes.items()},
            "bySeverity": dict(Counter(f["severity"] for f in findings)),
            "byScanner": dict(Counter(f["scanner"] for f in findings)),
            "topRules": Counter(f"{f['scanner']} {f['rule']}" for f in findings).most_common(8),
            "blocking": blocking[:20],
            "notChecked": not_run,
            "expectedInDebugBuild": len(expected),
            "acceptedRisks": sum(1 for f in findings if f.get("accepted")),
            "apkVariant": sorted({f["apkVariant"] for f in passes["apk"]["results"] if f.get("apkVariant")}),
            "findings": findings[:80],
        }
    if as_json:
        print(json.dumps(report, indent=2))
        return 0
    print("## Release check\n")
    if not report:
        print("No audit artifacts were found.")
        return 0
    print("| App | Release check | Findings | Blocking | Source pass | APK pass |")
    print("|---|---|---|---|---|---|")
    for app, r in report.items():
        mark = {"READY": "✓ Ready", "NOT READY": "✗ Not ready", "NOT CHECKED": "? Not checked"}[r["state"]]
        total = sum(r["bySeverity"].values())
        print(f"| {app} | {mark} | {total} | {len(r['blocking'])} | {r['passes']['source']['state']} | {r['passes']['apk']['state']} |")
    for app, r in report.items():
        print(f"\n### {app}\n")
        print("Severity: " + (", ".join(f"{k} {v}" for k, v in sorted(r["bySeverity"].items())) or "none"))
        print("\nScanners: " + (", ".join(f"{k} {v}" for k, v in sorted(r["byScanner"].items())) or "none"))
        for kind, p in r["passes"].items():
            if p["state"] != "COMPLETE":
                print(f"\n{kind} pass {p['state']}: {p['explanation']}")
        for line in (x for x in r["notChecked"] if x.endswith("did not run")):
            print(f"\nNot checked: {line}.")
        if r["topRules"]:
            print("\nMost frequent rules:")
            for rule, n in r["topRules"]:
                print(f"- {rule}: {n}")
        if r["expectedInDebugBuild"]:
            print(f"\n{r['expectedInDebugBuild']} finding(s) expected in a debug build (debuggable) are not blocking.")
        if r["acceptedRisks"]:
            print(f"\n{r['acceptedRisks']} finding(s) are accepted risks (still listed, not blocking).")
        if r["apkVariant"]:
            print(f"\nMobSF scanned the {', '.join(r['apkVariant'])} APK.")
        if r["blocking"]:
            print("\nBlocking findings:")
            for f in r["blocking"]:
                print(f"- {f['severity']} {f['scanner']} {f['rule']} at {f['where']}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
