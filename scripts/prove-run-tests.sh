#!/usr/bin/env bash
# Runs one proving test several times in a tree and records, per attempt, the command's exit code and the
# structured JUnit XML it produced. It does not judge anything: `assay prove-assemble` reads these files
# and ProofGate decides. The caller runs this with the network off.
#
#   prove-run-tests.sh <phase: before|after> <attempts-dir> <count> <junit-dir> -- <command...>
#
# <junit-dir> is relative to the current directory and is cleared before each attempt, so a result from a
# previous attempt can never be mistaken for this one. The command is untrusted: in prove.yml it runs through
# scripts/prove-isolated.sh, as another user, so it cannot write the exit code this script records.
set -uo pipefail

phase="${1:?phase}"; attempts="${2:?attempts dir}"; count="${3:?count}"; junit="${4:?junit dir}"; shift 4
[[ "${1:-}" == "--" ]] || { echo "expected -- before the command" >&2; exit 64; }
shift
[[ "$phase" == "before" || "$phase" == "after" ]] || { echo "phase must be before or after" >&2; exit 64; }
[[ "$count" =~ ^[0-9]+$ && "$count" -ge 2 ]] || { echo "count must be at least 2" >&2; exit 64; }
[[ "$junit" != /* && "$junit" != *..* ]] || { echo "junit dir must be relative and inside the tree" >&2; exit 64; }

for n in $(seq 1 "$count"); do
  out="$attempts/$phase-$n"
  rm -rf "$out"
  rm -rf "$junit" 2>/dev/null || true
  mkdir -p "$out/junit"
  "$@" > "$out/log.txt" 2>&1
  echo "$?" > "$out/exit"
  if [[ -d "$junit" ]]; then
    # Regular files only: a link the test planted must not copy a file from outside the tree.
    find "$junit" -maxdepth 1 -name '*.xml' -type f -exec cp {} "$out/junit/" \;
  fi
done
