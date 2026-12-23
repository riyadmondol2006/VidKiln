#!/usr/bin/env bash
# Checks the signed APKs, then writes out/ (APKs, checksums, update.json for the app) and notes.md.
set -euo pipefail
tools="$ANDROID_HOME/build-tools/37.0.0"; rm -rf out; mkdir out; certs=(); apks='{}'
for abi in arm64-v8a armeabi-v7a x86_64 universal; do
  f="app/build/outputs/apk/release/app-$abi-release.apk"; name="VidKiln-$VERSION-$abi.apk"
  badging="$("$tools/aapt2" dump badging "$f")"  # read whole: with pipefail, grep -q would end aapt2 early and fail
  [[ "$badging" == "package: name='com.riyadm.vidkiln' versionCode='$CODE' versionName='$VERSION'"* ]] || { echo "::error::$name does not carry version $VERSION ($CODE)"; exit 1; }
  "$tools/zipalign" -c -P 16 4 "$f" > /dev/null || { echo "::error::$name is not aligned to 16 KB pages"; exit 1; }
  signer="$("$tools/apksigner" verify --print-certs "$f" 2>/dev/null)"; [[ "$signer" =~ certificate\ SHA-256\ digest:\ ([0-9a-f]{64}) ]] || { echo "::error::$name is not signed"; exit 1; }
  certs+=("${BASH_REMATCH[1]}")
  cp "$f" "out/$name"; sha="$(sha256sum "$f" | cut -d' ' -f1)"
  apks="$(jq -c --arg abi "$abi" --arg file "$name" --arg sha "$sha" --argjson size "$(stat -c %s "$f")" '.[$abi] = {file: $file, sha256: $sha, size: $size}' <<< "$apks")"
done
cert="${certs[0]}"
for c in "${certs[@]}"; do [ "$c" = "$cert" ] || { echo "::error::The APKs are signed with different keys"; exit 1; }; done

# Android refuses an update that is signed with another key, so such a release would leave everybody stuck on the old one.
if [ -n "$PREVIOUS" ] && gh release download "$PREVIOUS" -p update.json -O previous.json 2>/dev/null; then
  was="$(jq -r '.certificate // empty' previous.json)"
  [ -z "$was" ] || [ "$was" = "$cert" ] || { echo "::error title=Different signing key::$PREVIOUS was signed with $was, this build with $cert. Phones would refuse the update. Put the original key back into the secrets."; exit 1; }
fi

# The first line of each commit since the last release. Leave a commit out by writing [skip notes] in it.
changes="$(git log -30 --no-merges --format='- %s' "${PREVIOUS:+$PREVIOUS..}HEAD" | grep -vF '[skip notes]' || true)"
[ -n "$PREVIOUS" ] || changes="- First public release"
[ -n "$changes" ] || changes="- Small fixes"
jq -n --arg v "$VERSION" --argjson c "$CODE" --arg n "$changes" --arg cert "$cert" --argjson apks "$apks" '{versionName: $v, versionCode: $c, minSdk: 26, notes: $n, certificate: $cert, apks: $apks}' > out/update.json
(cd out && sha256sum ./*.apk | sed 's# \./# #' > SHA256SUMS.txt)
mb() { echo "$(( $(stat -c %s "out/VidKiln-$VERSION-$1.apk") / 1000000 )) MB"; }
cat > notes.md <<N
## What's new

$changes

## Download

| Your phone | File | Size |
|---|---|---|
| **Almost every phone since 2017** | \`VidKiln-$VERSION-arm64-v8a.apk\` | $(mb arm64-v8a) |
| Older 32-bit phones | \`VidKiln-$VERSION-armeabi-v7a.apk\` | $(mb armeabi-v7a) |
| Chromebooks and emulators | \`VidKiln-$VERSION-x86_64.apk\` | $(mb x86_64) |
| Not sure | \`VidKiln-$VERSION-universal.apk\` | $(mb universal) |

Android 8.0 or newer. If VidKiln is already installed, it offers this update by itself.

Signing certificate SHA-256: \`$cert\`
N
cat out/update.json
