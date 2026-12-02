#!/usr/bin/env bash
# Exercises the Linux tarball end to end without touching the host: integrity, contents and modes, dry run, a staged
# install (DESTDIR), systemd path rewriting, the Java check, the pinned scanner installer (offline, including a
# tampered download), and uninstall.
#
#   scripts/test-linux-package.sh build/distributions/assay-<version>-linux.tar.gz
set -euo pipefail

tarball=${1:?usage: test-linux-package.sh <tarball>}
[[ -f "$tarball" && -f "$tarball.sha256" ]] || { echo "missing $tarball or its .sha256" >&2; exit 2; }
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
passed=0
pass() { passed=$((passed + 1)); echo "PASS $1"; }
fail() { echo "FAIL $1" >&2; exit 1; }
expect_fail() { # description expected-exit command...
  local what=$1 want=$2; shift 2
  set +e; "$@" >"$work/out.txt" 2>&1; local got=$?; set -e
  [[ $got -eq $want ]] || { cat "$work/out.txt" >&2; fail "$what (exit $got, wanted $want)"; }
}

( cd "$(dirname "$tarball")" && sha256sum -c "$(basename "$tarball").sha256" >/dev/null ) || fail "the checksum does not verify"
pass "the published checksum verifies"
tampered="$work/tampered"; mkdir "$tampered"; cp "$tarball" "$tarball.sha256" "$tampered/"; printf 'x' >> "$tampered/$(basename "$tarball")"
( cd "$tampered" && ! sha256sum -c "$(basename "$tarball").sha256" >/dev/null 2>&1 ) || fail "a changed tarball still verifies"
pass "a changed tarball fails its checksum"

mkdir "$work/x"; tar -xzf "$tarball" -C "$work/x"
pkg=$(echo "$work"/x/assay-*-linux)
for f in install.sh README-LINUX.md VERSION LICENSE bin/assay bin/runner-preflight.sh lib scripts/install-tools.sh scripts/tool-pins.env \
         ops/systemd/assay-runner-preflight.service ops/tmpfiles.d/assay.conf rules/android-baseline.yml docs/RUNNER-OPERATIONS.md; do
  [[ -e "$pkg/$f" ]] || fail "the tarball lacks $f"
done
[[ ! -e "$pkg/bin/assay.bat" ]] || fail "the Windows launcher is shipped"
for x in install.sh bin/assay bin/runner-preflight.sh scripts/install-tools.sh; do [[ -x "$pkg/$x" ]] || fail "$x is not executable"; done
[[ ! -w "$pkg/ops/tmpfiles.d/assay.conf" || "$(stat -c %a "$pkg/ops/tmpfiles.d/assay.conf")" == 644 ]] || fail "data files have odd modes"
grep -q "^GITLEAKS_SHA256=[0-9a-f]\{64\}$" "$pkg/scripts/tool-pins.env" || fail "the pins file is not well formed"
pass "the tarball has every file, with the right modes, and no Windows launcher"

# ---- installer ----
root="$work/root"
"$pkg/install.sh" --dry-run --destdir "$root" --with-systemd --skip-checks >"$work/dry.txt"
[[ ! -e "$root" ]] || fail "a dry run wrote files"
grep -q "^+ cp -R" "$work/dry.txt" || fail "a dry run did not say what it would do"
pass "a dry run says what it would do and writes nothing"

"$pkg/install.sh" --destdir "$root" --with-systemd --skip-checks >/dev/null
[[ -x "$root/opt/assay/bin/assay" && -f "$root/opt/assay/lib/assay-$(cat "$pkg/VERSION").jar" ]] || fail "the CLI was not installed"
[[ -f "$root/etc/systemd/system/assay-runner-preflight.service" && -f "$root/etc/tmpfiles.d/assay.conf" ]] || fail "the units were not installed"
grep -q "/opt/assay/bin/runner-preflight.sh" "$root/etc/systemd/system/assay-runner-preflight.service" || fail "the default unit paths changed"
"$root/opt/assay/bin/assay" 2>&1 | grep -q "^Assay v$(cat "$pkg/VERSION")" || fail "the installed CLI does not run"
pass "a staged install runs the CLI and installs the units with their default paths"

"$pkg/install.sh" --destdir "$root" --with-systemd --skip-checks >/dev/null
pass "installing again over an existing install works"

root2="$work/root2"
"$pkg/install.sh" --destdir "$root2" --prefix /srv/assay --with-systemd --skip-checks >/dev/null
grep -q "/srv/assay/bin/runner-preflight.sh" "$root2/etc/systemd/system/assay-runner-preflight.service" || fail "unit paths were not rewritten"
! grep -rq "/opt/assay" "$root2/etc/systemd/system/assay-runner-preflight.service" "$root2/etc/systemd/system/assay-actions-runner.service.d" || fail "a unit still names /opt/assay"
pass "a custom prefix rewrites the unit paths"

expect_fail "an unknown option is refused" 64 "$pkg/install.sh" --bogus
expect_fail "a relative prefix is refused" 64 "$pkg/install.sh" --prefix relative/dir --skip-checks
expect_fail "installing into / is refused" 64 "$pkg/install.sh" --prefix / --skip-checks
expect_fail "a dot segment in the prefix is refused" 64 "$pkg/install.sh" --prefix /opt/../etc --skip-checks
pass "bad options and prefixes are refused"

mkdir "$work/fakejava"; printf '#!/bin/sh\necho "openjdk version \\"11.0.2\\"" >&2\n' > "$work/fakejava/java"; chmod +x "$work/fakejava/java"
PATH="$work/fakejava:$PATH" expect_fail "Java 11 is refused" 69 "$pkg/install.sh" --destdir "$work/root3"
[[ ! -e "$work/root3" ]] || fail "a refused install wrote files"
pass "an old Java is refused before anything is written"

"$pkg/install.sh" --uninstall --destdir "$root" >/dev/null
[[ ! -e "$root/opt/assay/bin" && ! -e "$root/etc/systemd/system/assay-runner-preflight.service" ]] || fail "uninstall left files"
pass "uninstall removes what was installed"

# ---- scanner installer, offline ----
fake="$work/offline"; mkdir "$fake"
printf '#!/bin/sh\necho gitleaks 9.9.9\n' > "$work/gitleaks"; chmod +x "$work/gitleaks"
tar -czf "$fake/gitleaks_9.9.9_linux_x64.tar.gz" -C "$work" gitleaks
printf '#!/bin/sh\necho osv-scanner 8.8.8\n' > "$fake/osv-scanner_linux_amd64"
gsum=$(sha256sum "$fake/gitleaks_9.9.9_linux_x64.tar.gz" | cut -d' ' -f1); osum=$(sha256sum "$fake/osv-scanner_linux_amd64" | cut -d' ' -f1)
pins="$work/pins.env"
printf 'GITLEAKS_VERSION=9.9.9\nGITLEAKS_SHA256=%s\nOSV_VERSION=8.8.8\nOSV_SHA256=%s\nSEMGREP_VERSION=1.0.0\n' "$gsum" "$osum" > "$pins"
ASSAY_TOOL_PINS="$pins" "$pkg/scripts/install-tools.sh" --prefix "$work/prefix" --only gitleaks,osv --offline-dir "$fake" >/dev/null
[[ -x "$work/prefix/tools/gitleaks" && -x "$work/prefix/tools/osv-scanner" ]] || fail "the scanners were not installed"
python3 - "$work/prefix/tool-lock.json" "$gsum" <<'PY' || fail "the tool lock is wrong"
import json, sys
lock = json.load(open(sys.argv[1]))
assert lock["schemaVersion"] == "1.0.0" and set(lock["tools"]) == {"gitleaks", "osv"}, lock
assert lock["tools"]["gitleaks"]["version"] == "9.9.9" and len(lock["tools"]["osv"]["sha256"]) == 64
PY
pass "pinned scanners install from verified files and the tool lock records them"

printf 'tampered' >> "$fake/osv-scanner_linux_amd64"
rm -rf "$work/prefix2"
ASSAY_TOOL_PINS="$pins" expect_fail "a tampered download is refused" 70 "$pkg/scripts/install-tools.sh" --prefix "$work/prefix2" --only osv --offline-dir "$fake"
[[ ! -e "$work/prefix2/tools/osv-scanner" && ! -e "$work/prefix2/tool-lock.json" ]] || fail "a tampered download was installed"
grep -q "SHA-256 mismatch" "$work/out.txt" || fail "the mismatch was not explained"
pass "a download that does not match its pin installs nothing"

printf 'GITLEAKS_VERSION=1\n' > "$work/bad.env"
ASSAY_TOOL_PINS="$work/bad.env" expect_fail "an incomplete pins file is refused" 65 "$pkg/scripts/install-tools.sh" --prefix "$work/prefix3" --dry-run
"$pkg/scripts/install-tools.sh" --prefix "$work/prefix4" --dry-run > "$work/tools-dry.txt"
grep -q "releases/download/v$(sed -n 's/^GITLEAKS_VERSION=//p' "$pkg/scripts/tool-pins.env")/" "$work/tools-dry.txt" || fail "the dry run does not name the pinned release"
[[ ! -e "$work/prefix4" ]] || fail "the scanner dry run wrote files"
pass "the shipped pins are used by default, and a dry run names the pinned releases and writes nothing"

echo "$passed packaging assertions passed"
