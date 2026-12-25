#!/usr/bin/env bash
# Runs a command from a proposed fix (its build, its proving test) as the unprivileged user assay-test, so it
# cannot reach what records the proof: the attempts directory, Assay's own scripts and the runner's process.
# assay-test has no sudo, its environment is cleared, and with `nonet` it runs in a fresh network namespace
# with only loopback (the step fails if anything else is reachable). Needs passwordless sudo (GitHub-hosted
# runners have it).
#
#   prove-isolated.sh <net|nonet> [--clear <relative dir>] -- <command...>
#
# --clear removes that directory (relative to the current one) first, as assay-test, so a result left by an
# earlier attempt is never read as this one's.
set -euo pipefail
mode="${1:?net or nonet}"; shift
clear=""
if [[ "${1:-}" == "--clear" ]]; then clear="${2:?dir}"; shift 2; fi
[[ "${1:-}" == "--" ]] || { echo "expected -- before the command" >&2; exit 64; }
shift
[[ "$mode" == "net" || "$mode" == "nonet" ]] || { echo "mode must be net or nonet" >&2; exit 64; }
[[ -z "$clear" || ( "$clear" != /* && "$clear" != *..* ) ]] || { echo "--clear needs a relative path inside the tree" >&2; exit 64; }

U=assay-test
id "$U" >/dev/null 2>&1 || sudo -n useradd --create-home --shell /bin/bash "$U"
ENV=(env -i "PATH=$PATH" "HOME=/home/$U" "JAVA_HOME=${JAVA_HOME:-}" "LANG=C.UTF-8" "GRADLE_USER_HOME=/home/$U/.gradle")
DROP=(setpriv "--reuid=$U" "--regid=$U" --init-groups --)
# Nothing assay-test started earlier (a daemon left by the networked warm-up, a Gradle daemon) may keep running into
# an attempt: it would sit outside this attempt's network namespace and could write its results.
if [[ "$mode" == "nonet" ]]; then sudo -n pkill -KILL -u "$U" 2>/dev/null || true; fi
if [[ -n "$clear" ]]; then sudo -n -- "${DROP[@]}" rm -rf -- "$clear"; fi
if [[ "$mode" == "net" ]]; then
  exec sudo -n -- "${DROP[@]}" "${ENV[@]}" "$@"
fi
exec sudo -n -- unshare --net -- bash -c '
  ip link set lo up
  if timeout 5 bash -c "exec 3<>/dev/tcp/140.82.112.3/443" 2>/dev/null; then echo "network is reachable inside the isolated step" >&2; exit 97; fi
  exec "$@"' _ "${DROP[@]}" "${ENV[@]}" "$@"
