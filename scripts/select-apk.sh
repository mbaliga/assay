#!/usr/bin/env bash
# Chooses the APK MobSF scans and lists every other one the build made, for assay-audit.yml.
#   select-apk.sh <apk-root> <variant> <apk-pattern-or-empty> <out-dir>
# APKs land in build/outputs/apk/<variant>/ or, with product flavours, build/outputs/apk/<flavour>/<variant>/.
# One folder is one APK that ships (several files there are ABI splits: the universal one is taken). The app
# module's folder comes first. Writes <out-dir>/apk (the chosen path, as it is) and <out-dir>/not-scanned (every
# other folder's APK, comma-separated). No APK is ever left out of not-scanned: a character that cannot be passed
# safely (a comma, a colon, a newline, ...) is shown as '?', so the name is still reported as not checked.
set -euo pipefail
ROOT=$1 VARIANT=$2 PATTERN=$3 OUT=$4
mkdir -p "$OUT"; : > "$OUT/apk"; : > "$OUT/not-scanned"
CAND=()
if [[ -d "$ROOT" ]]; then
  while IFS= read -r -d '' c; do
    c=${c#./}
    # shellcheck disable=SC2053 # the apk input is a glob on purpose
    if [[ -z "$PATTERN" || "$c" == $PATTERN ]]; then CAND+=("$c"); fi
  done < <(cd "$ROOT" && find . -path '*/build/outputs/apk/*' -path "*/$VARIANT/*" -name '*.apk' -type f -print0 | LC_ALL=C sort -z)
fi
declare -A BEST=()
DIRS=()
for c in "${CAND[@]+"${CAND[@]}"}"; do
  d=$(dirname -- "$c")
  if [[ -z "${BEST[$d]+x}" ]]; then BEST[$d]=$c; DIRS+=("$d")
  elif [[ "$c" == *universal* && "${BEST[$d]}" != *universal* ]]; then BEST[$d]=$c; fi
done
ORDERED=()
for d in "${DIRS[@]+"${DIRS[@]}"}"; do [[ "$d" == app/* ]] && ORDERED+=("$d"); done
for d in "${DIRS[@]+"${DIRS[@]}"}"; do [[ "$d" == app/* ]] || ORDERED+=("$d"); done
(( ${#ORDERED[@]} > 0 )) || exit 0
printf '%s' "${BEST[${ORDERED[0]}]}" > "$OUT/apk"
OTHERS=()
for d in "${ORDERED[@]:1}"; do
  OTHERS+=("$(printf '%s' "${BEST[$d]}" | LC_ALL=C tr -c 'A-Za-z0-9._/+ ()\133\135-' '?')")
done
if (( ${#OTHERS[@]} > 0 )); then (IFS=,; printf '%s' "${OTHERS[*]}") > "$OUT/not-scanned"; fi
