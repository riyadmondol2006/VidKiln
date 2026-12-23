#!/usr/bin/env bash
# major.minor comes from version.properties. The last number is one more than in the newest tag of that series.
set -euo pipefail
base="$(sed -n 's/^base=\([0-9]\{1,3\}\.[0-9]\{1,3\}\)[[:space:]]*$/\1/p' version.properties)"
[ -n "$base" ] || { echo "::error::version.properties needs a line like base=1.2"; exit 1; }
last="$(git tag -l "v$base.*" | sed -n "s/^v$base\.\([0-9]\{1,3\}\)$/\1/p" | sort -n | tail -1)"
patch=$(( ${last:--1} + 1 )); [ "$patch" -le 999 ] || { echo "::error::Raise base in version.properties, $base has no numbers left."; exit 1; }
code=$(( ${base%.*} * 1000000 + ${base#*.} * 1000 + patch ))
previous="$(git tag -l 'v*' | grep -E '^v[0-9]+\.[0-9]+\.[0-9]+$' | sort -V | tail -1 || true)"
if [ -n "$previous" ]; then IFS=. read -r a b c <<< "${previous#v}"; [ "$code" -gt $(( a * 1000000 + b * 1000 + c )) ] || { echo "::error::$base.$patch is not newer than $previous. Raise base in version.properties."; exit 1; }; fi
# Running the workflow again for a commit that already has its release changes nothing.
released=false; [ -z "$(git tag --points-at HEAD | grep -E '^v[0-9]+\.[0-9]+\.[0-9]+$')" ] || released=true
printf 'name=%s\npatch=%s\ncode=%s\nprevious=%s\nreleased=%s\n' "$base.$patch" "$patch" "$code" "$previous" "$released" | tee -a "$GITHUB_OUTPUT"
