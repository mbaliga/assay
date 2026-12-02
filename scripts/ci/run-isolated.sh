#!/usr/bin/env bash
# Run a command with NO network, as the calling user:  scripts/ci/run-isolated.sh <command...>
#
# BUILD-SPEC 3.4: proving tests run with the network disabled (`unshare -n` fallback). The command
# gets a fresh network namespace with only loopback. This script fails closed: it first proves that a
# process in such a namespace cannot reach the internet, and refuses to run the command otherwise.
# It runs on an ephemeral CI VM that already grants the runner user passwordless sudo.
set -euo pipefail

if sudo -n unshare --net -- curl -sS -m 4 -o /dev/null https://example.com >/dev/null 2>&1; then
  echo "network isolation failed: a sandboxed process can reach the internet" >&2
  exit 97
fi

exec sudo -n unshare --net -- setpriv --reuid="$(id -u)" --regid="$(id -g)" --clear-groups \
  env "PATH=$PATH" "JAVA_HOME=${JAVA_HOME:-}" "HOME=${HOME:-/tmp}" "$@"
