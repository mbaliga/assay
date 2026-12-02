#!/bin/sh
# Installs the Assay CLI and the self-hosted runner files from an extracted tarball.
#
#   ./install.sh [--prefix DIR] [--destdir DIR] [--with-systemd] [--create-user]
#                [--skip-checks] [--dry-run] [--uninstall]
#
# Defaults to /opt/assay, which is where the shipped systemd units expect it. Nothing is downloaded here: the
# scanners are installed separately by scripts/install-tools.sh, which verifies each against its pinned SHA-256.
set -eu

here=$(cd "$(dirname "$0")" && pwd)
PREFIX=/opt/assay
DESTDIR=${DESTDIR:-}
WITH_SYSTEMD=0
CREATE_USER=0
SKIP_CHECKS=0
DRY=0
UNINSTALL=0

usage() { sed -n '2,9p' "$0" | sed 's/^# \{0,1\}//'; }

while [ $# -gt 0 ]; do
  case "$1" in
    --prefix) PREFIX=${2:?--prefix needs a directory}; shift 2 ;;
    --destdir) DESTDIR=${2:?--destdir needs a directory}; shift 2 ;;
    --with-systemd) WITH_SYSTEMD=1; shift ;;
    --create-user) CREATE_USER=1; shift ;;
    --skip-checks) SKIP_CHECKS=1; shift ;;
    --dry-run) DRY=1; shift ;;
    --uninstall) UNINSTALL=1; shift ;;
    -h|--help) usage; exit 0 ;;
    *) echo "unknown option: $1" >&2; usage >&2; exit 64 ;;
  esac
done

case "$PREFIX" in /*) ;; *) echo "--prefix must be an absolute path" >&2; exit 64 ;; esac
case "$PREFIX" in */..*|*/./*) echo "--prefix must not contain . or .. segments" >&2; exit 64 ;; esac
[ "$PREFIX" != "/" ] || { echo "refusing to install into /" >&2; exit 64; }

target="$DESTDIR$PREFIX"
unit_dir="$DESTDIR/etc/systemd/system"
tmpfiles_dir="$DESTDIR/etc/tmpfiles.d"

run() {
  if [ "$DRY" = 1 ]; then echo "+ $*"; else "$@"; fi
}

if [ "$UNINSTALL" = 1 ]; then
  for item in bin lib rules docs scripts ops VERSION LICENSE README-LINUX.md; do
    [ ! -e "$target/$item" ] || run rm -rf "$target/$item"
  done
  for unit in assay-runner-preflight.service assay-actions-runner.service.d; do
    [ ! -e "$unit_dir/$unit" ] || run rm -rf "$unit_dir/$unit"
  done
  [ ! -e "$tmpfiles_dir/assay.conf" ] || run rm -f "$tmpfiles_dir/assay.conf"
  echo "Removed the installed files. Left in place on purpose: $target/tools, $target/tool-lock.json and /var/lib/assay (scanner binaries, their lock, and run data)."
  exit 0
fi

if [ "$SKIP_CHECKS" = 0 ]; then
  command -v git >/dev/null 2>&1 || { echo "git is required" >&2; exit 69; }
  command -v java >/dev/null 2>&1 || { echo "a Java 17 or newer runtime is required (java was not found)" >&2; exit 69; }
  major=$(java -version 2>&1 | sed -n '1s/.*version "\([0-9]*\).*/\1/p')
  [ "${major:-0}" -ge 17 ] 2>/dev/null || { echo "Java 17 or newer is required (found ${major:-unknown})" >&2; exit 69; }
fi

for required in bin/assay lib scripts/install-tools.sh scripts/tool-pins.env VERSION; do
  [ -e "$here/$required" ] || { echo "this directory is not an Assay tarball (missing $required)" >&2; exit 66; }
done

run mkdir -p "$target"
for item in bin lib rules docs scripts ops; do
  [ ! -e "$here/$item" ] || { run rm -rf "$target/$item"; run cp -R "$here/$item" "$target/$item"; }
done
for item in VERSION LICENSE README-LINUX.md; do
  [ ! -e "$here/$item" ] || run cp "$here/$item" "$target/$item"
done
run chmod 0755 "$target/bin/assay" "$target/bin/runner-preflight.sh" "$target/scripts/install-tools.sh"
# Root-owned and not writable by the runner account (docs/RUNNER-OPERATIONS.md), when installing as root.
if [ "$(id -u)" = 0 ] && [ -z "$DESTDIR" ]; then run chown -R root:root "$target"; fi

if [ "$CREATE_USER" = 1 ]; then
  [ "$(id -u)" = 0 ] || { echo "--create-user needs root" >&2; exit 77; }
  if id assay >/dev/null 2>&1; then
    echo "account 'assay' already exists"
  else
    run useradd --system --home-dir /var/lib/assay --shell /usr/sbin/nologin --user-group assay
  fi
fi

if [ "$WITH_SYSTEMD" = 1 ]; then
  run mkdir -p "$unit_dir" "$tmpfiles_dir"
  for unit in assay-runner-preflight.service assay-actions-runner.service.d; do
    run rm -rf "$unit_dir/$unit"
    run cp -R "$here/ops/systemd/$unit" "$unit_dir/$unit"
  done
  run cp "$here/ops/tmpfiles.d/assay.conf" "$tmpfiles_dir/assay.conf"
  # The shipped units name /opt/assay. Point them at the prefix that was actually used.
  if [ "$PREFIX" != "/opt/assay" ] && [ "$DRY" = 0 ]; then
    find "$unit_dir/assay-runner-preflight.service" "$unit_dir/assay-actions-runner.service.d" -type f -exec sed -i "s#/opt/assay#$PREFIX#g" {} +
  fi
fi

echo "Installed Assay $(cat "$here/VERSION") into $target."
echo "Next:"
echo "  1. Install the pinned scanners:  $PREFIX/scripts/install-tools.sh --prefix $PREFIX"
echo "  2. Check the host:               $PREFIX/bin/runner-preflight.sh   (see $PREFIX/docs/RUNNER-OPERATIONS.md)"
echo "  3. Run an audit:                 $PREFIX/bin/assay audit --help"
