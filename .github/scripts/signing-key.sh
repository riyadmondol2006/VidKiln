#!/usr/bin/env bash
# Decides whether this run can publish, and proves that the four secrets fit together before the long build.
set -euo pipefail
no() { echo "ready=false" >> "$GITHUB_OUTPUT"; echo "::notice title=No release::$1"; echo "No release was published: $1" >> "$GITHUB_STEP_SUMMARY"; exit 0; }
[ "$GITHUB_REF" = refs/heads/main ] && [ "$GITHUB_EVENT_NAME" != pull_request ] || no "only main is released."

missing=(); for n in KEYSTORE_BASE64 KEYSTORE_PASSWORD KEY_ALIAS KEY_PASSWORD; do [ -n "${!n}" ] || missing+=("$n"); done
[ ${#missing[@]} -eq 0 ] || no "add these repository secrets first: ${missing[*]}. See docs/RELEASING.md."

bad() { echo "::error title=Signing key::$1"; exit 1; }
# Pasting often adds a space or a line break at the end. The Gradle build trims the values in the same way.
trim() { local v="$1"; v="${v#"${v%%[![:space:]]*}"}"; printf '%s' "${v%"${v##*[![:space:]]}"}"; }
for n in KEYSTORE_PASSWORD KEY_ALIAS KEY_PASSWORD; do
  export "$n=$(trim "${!n}")"
  [[ ! "${!n}" =~ ^(storePassword|keyAlias|keyPassword|storeFile)[[:space:]]*= ]] || bad "$n starts with a name from keystore.properties. Paste only the part after the = sign."
done

key="$RUNNER_TEMP/release.jks"; umask 077
tr -d '[:space:]' <<< "$KEYSTORE_BASE64" | base64 -d > "$key" 2>/dev/null || bad "KEYSTORE_BASE64 is not valid base64. Make it with: base64 -w0 your-key.jks"
# A PKCS12 file states its own length in bytes 3 and 4, which shows a paste that was cut off.
if [ "$(od -An -tx1 -N2 "$key" | tr -d ' \n')" = 3082 ]; then
  read -r a b <<< "$(od -An -tu1 -j2 -N2 "$key")"; want=$(( a * 256 + b + 4 )); have=$(stat -c %s "$key")
  [ "$want" -eq "$have" ] || bad "KEYSTORE_BASE64 is not complete: the keystore has $want bytes, the secret holds $have. Copy the whole line again."
elif [ "$(od -An -tx1 -N4 "$key" | tr -d ' \n')" != feedfeed ]; then bad "KEYSTORE_BASE64 is not a keystore. Make it with: base64 -w0 your-key.jks"; fi
keytool -list -keystore "$key" -storepass:env KEYSTORE_PASSWORD > /dev/null 2>&1 || bad "KEYSTORE_PASSWORD is not the password of this keystore."
keytool -list -keystore "$key" -storepass:env KEYSTORE_PASSWORD -alias "$KEY_ALIAS" > /dev/null 2>&1 || bad "KEY_ALIAS is not the name of a key in this keystore."
probe="$(mktemp -d)"; echo ok > "$probe/ok"; (cd "$probe" && jar cf ok.jar ok)
jarsigner -keystore "$key" -storepass:env KEYSTORE_PASSWORD -keypass:env KEY_PASSWORD "$probe/ok.jar" "$KEY_ALIAS" > /dev/null 2>&1 || bad "KEY_PASSWORD is not the password of this key."
rm -rf "$probe"; echo "ready=true" >> "$GITHUB_OUTPUT"; echo "All four secrets are set and the key signs."
