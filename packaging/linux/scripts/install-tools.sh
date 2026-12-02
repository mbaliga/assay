#!/bin/sh
# Installs the pinned scanners next to the CLI and writes the tool lock the CLI verifies them against.
#
#   install-tools.sh [--prefix DIR] [--only gitleaks,osv,semgrep] [--offline-dir DIR] [--dry-run]
#
# Gitleaks and OSV-Scanner are downloaded and checked against their pinned SHA-256 before they are installed.
# Semgrep is installed into a private virtualenv at its pinned version (PyPI publishes no per-wheel pin here, so
# the tool lock records the hash of what was installed). --offline-dir uses already downloaded release files
# (named as on the release page) instead of the network. The pins come from tool-pins.env (override with
# ASSAY_TOOL_PINS), which the build copies from the audit workflow.
set -eu

here=$(cd "$(dirname "$0")" && pwd)
PREFIX=/opt/assay
ONLY="gitleaks,osv,semgrep"
OFFLINE=""
DRY=0

while [ $# -gt 0 ]; do
  case "$1" in
    --prefix) PREFIX=${2:?--prefix needs a directory}; shift 2 ;;
    --only) ONLY=${2:?--only needs a list}; shift 2 ;;
    --offline-dir) OFFLINE=${2:?--offline-dir needs a directory}; shift 2 ;;
    --dry-run) DRY=1; shift ;;
    -h|--help) sed -n '2,11p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "unknown option: $1" >&2; exit 64 ;;
  esac
done

pins=${ASSAY_TOOL_PINS:-$here/tool-pins.env}
[ -r "$pins" ] || { echo "pins file not found: $pins" >&2; exit 66; }
pin() { sed -n "s/^$1=//p" "$pins" | head -n 1; }
for key in GITLEAKS_VERSION GITLEAKS_SHA256 OSV_VERSION OSV_SHA256 SEMGREP_VERSION; do
  [ -n "$(pin "$key")" ] || { echo "$key is missing from $pins" >&2; exit 65; }
done
GITLEAKS_VERSION=$(pin GITLEAKS_VERSION); GITLEAKS_SHA256=$(pin GITLEAKS_SHA256)
OSV_VERSION=$(pin OSV_VERSION); OSV_SHA256=$(pin OSV_SHA256); SEMGREP_VERSION=$(pin SEMGREP_VERSION)

case "$ONLY" in *[!a-z,]*) echo "--only takes gitleaks, osv and semgrep" >&2; exit 64 ;; esac
wants() { case ",$ONLY," in *",$1,"*) return 0 ;; *) return 1 ;; esac; }

tools="$PREFIX/tools"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

run() { if [ "$DRY" = 1 ]; then echo "+ $*"; else "$@"; fi; }

fetch() { # url file
  if [ -n "$OFFLINE" ]; then
    src="$OFFLINE/$(basename "$1")"
    [ -r "$src" ] || { echo "offline file not found: $src" >&2; exit 66; }
    run cp "$src" "$2"
  else
    run curl -fsSL "$1" -o "$2"
  fi
}

verify() { # sha256 file
  if [ "$DRY" = 1 ]; then echo "+ verify sha256 $1 $2"; return 0; fi
  actual=$(sha256sum "$2" | cut -d' ' -f1)
  [ "$actual" = "$1" ] || { echo "SHA-256 mismatch for $(basename "$2"): expected $1, got $actual. Nothing was installed." >&2; exit 70; }
}

run mkdir -p "$tools"

if wants gitleaks; then
  file="gitleaks_${GITLEAKS_VERSION}_linux_x64.tar.gz"
  fetch "https://github.com/gitleaks/gitleaks/releases/download/v${GITLEAKS_VERSION}/$file" "$tmp/$file"
  verify "$GITLEAKS_SHA256" "$tmp/$file"
  run tar -xzf "$tmp/$file" -C "$tools" gitleaks
  run chmod 0755 "$tools/gitleaks"
fi

if wants osv; then
  fetch "https://github.com/google/osv-scanner/releases/download/v${OSV_VERSION}/osv-scanner_linux_amd64" "$tmp/osv-scanner"
  verify "$OSV_SHA256" "$tmp/osv-scanner"
  run cp "$tmp/osv-scanner" "$tools/osv-scanner"
  run chmod 0755 "$tools/osv-scanner"
fi

if wants semgrep; then
  if [ -n "$OFFLINE" ]; then
    echo "semgrep is installed from PyPI and cannot be taken from --offline-dir; skipping it" >&2
  else
    command -v python3 >/dev/null 2>&1 || { echo "python3 is required for semgrep" >&2; exit 69; }
    run python3 -m venv "$PREFIX/semgrep-venv"
    run "$PREFIX/semgrep-venv/bin/pip" install --disable-pip-version-check "semgrep==${SEMGREP_VERSION}"
    run ln -sf "$PREFIX/semgrep-venv/bin/semgrep" "$tools/semgrep"
  fi
fi

if [ "$DRY" = 1 ]; then echo "+ write $PREFIX/tool-lock.json"; exit 0; fi
command -v python3 >/dev/null 2>&1 || { echo "python3 is required to write the tool lock" >&2; exit 69; }
TOOLS="$tools" LOCK="$PREFIX/tool-lock.json" G="$GITLEAKS_VERSION" S="$SEMGREP_VERSION" O="$OSV_VERSION" python3 - <<'PY'
import hashlib, json, os, pathlib
tools = pathlib.Path(os.environ['TOOLS'])
pins = {'gitleaks': ('gitleaks', os.environ['G']), 'semgrep': ('semgrep', os.environ['S']), 'osv': ('osv-scanner', os.environ['O'])}
out = {}
for wire, (binary, version) in pins.items():
    path = tools / binary
    if path.exists():
        out[wire] = {'version': version, 'sha256': hashlib.sha256(path.resolve().read_bytes()).hexdigest()}
pathlib.Path(os.environ['LOCK']).write_text(json.dumps({'schemaVersion': '1.0.0', 'tools': out}, sort_keys=True))
print('tool lock written with: ' + ', '.join(sorted(out)))
PY
