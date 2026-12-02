#!/usr/bin/env bash
# Run a command with NO network and NO write access to the job's files:  scripts/ci/run-isolated.sh <command...>
#
# BUILD-SPEC 3.4: proving tests run with the network disabled (`unshare -n` fallback). The command runs in a
# fresh network namespace (loopback only), as the unprivileged `nobody` user, with a cleared environment. The
# caller must run it from a directory that `nobody` can read but not write (a read-only copy of the tree under
# /tmp), so a test cannot edit the candidate store, the .assay/ tree or the evidence the job records afterwards.
# It fails closed: it first proves that a process in such a namespace cannot reach the internet, and refuses to
# run the command otherwise. It runs on an ephemeral CI VM that already grants the runner user passwordless sudo.
set -euo pipefail

if sudo -n unshare --net -- curl -sS -m 4 -o /dev/null https://example.com >/dev/null 2>&1; then
  echo "network isolation failed: a sandboxed process can reach the internet" >&2
  exit 97
fi

exec sudo -n unshare --net -- setpriv --reuid=65534 --regid=65534 --clear-groups \
  env -i "PATH=$PATH" "JAVA_HOME=${JAVA_HOME:-}" "HOME=/nonexistent" "TMPDIR=/tmp" "$@"
