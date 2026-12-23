# Releases

Every push to `main` runs [release.yml](../.github/workflows/release.yml). It runs the unit tests, builds the signed APKs and publishes them as a GitHub release. Installed copies of VidKiln then offer the update by themselves.

## Signing secrets

Set these once under **Settings > Secrets and variables > Actions > New repository secret**.

| Secret | Value |
|---|---|
| `KEYSTORE_BASE64` | The keystore as one line of text: `base64 -w0 your-key.jks` |
| `KEYSTORE_PASSWORD` | Password of the keystore |
| `KEY_ALIAS` | Name of the key inside the keystore |
| `KEY_PASSWORD` | Password of that key |

Until all four are set, the workflow only builds and tests. After adding them, start it with **Actions > Build and release > Run workflow**, or push a commit.

Always sign with the same key. Android refuses an update that was signed with another one, so the workflow stops if the key differs from the last release. The SHA-256 of the certificate is `e443c869aacc205d6c41c917f94a6a83be4c0053c24b0d246cc774ff75135197`. Keep a backup of the keystore and its passwords.

## Version numbers

- `version.properties` holds the first two numbers, for example `base=1.2`.
- The third number counts up by itself with every release: 1.2.0, 1.2.1, 1.2.2.
- The version code is made from the name: 1.2.7 becomes 1002007.
- For a bigger step, change `base` to 1.3 or 2.0. The count starts again at 0.

A push with several commits makes one release. Put `[skip ci]` in the newest commit message to publish nothing.

## What's new

The first line of every commit since the last release becomes the "What's new" list, on GitHub and in the app. Write it for the people who use VidKiln. Put `[skip notes]` in a first line to leave it out.

## How the app updates

Each release carries `update.json` with the version, the notes, and the name, size and SHA-256 of each APK. The app reads it once a day from `releases/latest/download/update.json`. It downloads the APK that fits the phone and installs it only if the checksum, app ID, version and signing certificate are right.

To try the updater without publishing, build with `-PupdateUrl=http://localhost:8765`, serve `latest/download/update.json` and `download/v<version>/<file>` from that port, and run `adb reverse tcp:8765 tcp:8765`.

## Signing on your own computer

Create `keystore.properties` in the project root. Git ignores it.

```properties
storeFile=release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Then run `./gradlew :app:assembleRelease`. Without that file the build is signed with the debug key: fine for testing, not for publishing.
