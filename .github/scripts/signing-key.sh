#!/usr/bin/env bash
# Decides whether this run can publish, and proves that the four secrets fit together before the long build.
set -euo pipefail
no() { echo "ready=false" >> "$GITHUB_OUTPUT"; echo "::notice title=No release::$1"; echo "No release was published: $1" >> "$GITHUB_STEP_SUMMARY"; exit 0; }
[ "$GITHUB_REF" = refs/heads/main ] && [ "$GITHUB_EVENT_NAME" != pull_request ] || no "only main is released."

missing=(); for n in KEYSTORE_BASE64 KEYSTORE_PASSWORD KEY_ALIAS KEY_PASSWORD; do [ -n "${!n}" ] || missing+=("$n"); done
[ ${#missing[@]} -eq 0 ] || no "add these repository secrets first: ${missing[*]}. See docs/RELEASING.md."

bad() { echo "::error title=Signing key::$1"; exit 1; }
key="$RUNNER_TEMP/release.jks"; umask 077
tr -d '[:space:]' <<< "$KEYSTORE_BASE64" | base64 -d > "$key" 2>/dev/null || bad "KEYSTORE_BASE64 is not valid base64. Make it with: base64 -w0 your-key.jks"
probe="$(mktemp -d)"; echo ok > "$probe/ok"; (cd "$probe" && jar cf ok.jar ok)
jarsigner -keystore "$key" -storepass:env KEYSTORE_PASSWORD -keypass:env KEY_PASSWORD "$probe/ok.jar" "$KEY_ALIAS" > /dev/null 2>&1 || bad "The key could not sign. KEYSTORE_PASSWORD, KEY_ALIAS or KEY_PASSWORD does not fit the keystore."
rm -rf "$probe"; echo "ready=true" >> "$GITHUB_OUTPUT"; echo "All four secrets are set and the key signs."
