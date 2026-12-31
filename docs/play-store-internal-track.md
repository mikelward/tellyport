# Play Store Internal Track & GitHub Prerelease Pipeline

Every qualifying push to `main` builds a signed Android App Bundle (`app-release.aab`),
archives it as a 30-day workflow artifact (`app-release-aab`), publishes a durable GitHub
prerelease (`v<versionCode>`) via `scripts/publish-github-release.sh`, and — once
`PLAY_SERVICE_ACCOUNT_JSON` is configured — uploads it to Google Play's **Internal testing**
track with release notes built from every qualifying commit subject since the last published
release. Store listing text, graphics, and Play Console form answers are managed separately
in [`docs/play-store-listing.md`](play-store-listing.md).

## Generating the upload keystore

Keep this keystore safe. It is only the upload credential — Play App Signing holds the
app-signing key that actually reaches devices — so losing it never bricks the listing or
blocks users from updating.

```sh
KEYSTORE_PASSWORD=$(openssl rand -hex 24)
keytool -genkeypair \
  -keystore release.keystore \
  -alias tellyport \
  -storetype PKCS12 \
  -storepass "$KEYSTORE_PASSWORD" \
  -keypass "$KEYSTORE_PASSWORD" \
  -dname "CN=Tellyport Release, O=Tellyport, C=US" \
  -validity 36500 \
  -keyalg RSA \
  -keysize 2048
base64 -w0 release.keystore > release.keystore.b64
echo "Password: $KEYSTORE_PASSWORD"
```

Store `release.keystore` and its password in a password manager before deleting anything.
GitHub secrets are write-only, so once pasted they cannot be read back out. Delete both
`release.keystore` and `release.keystore.b64` locally once uploaded (`.gitignore` excludes
them only as defense in depth).

## Required secrets (`production` environment)

Add these in repo **Settings → Environments → `production`** (restrict its deployment
branches to `main`). **Environment scope only — never as repository secrets.**

| Secret | Description |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | Base64-encoded PKCS12 keystore bytes (`base64 -w0 release.keystore`). |
| `RELEASE_KEYSTORE_PASSWORD` | Random hex password set when generating the keystore. |
| `RELEASE_KEY_PASSWORD` | Same value as `RELEASE_KEYSTORE_PASSWORD` (PKCS12 convention). |
| `RELEASE_KEY_ALIAS` | Key alias inside the keystore (`tellyport`). |
| `PLAY_SERVICE_ACCOUNT_JSON` | Optional. Full JSON contents of the Google Play service account key. Adding this turns on automatic uploads to the Play `internal` track for `tv.tellyport`. |
| `GOOGLE_SERVICES_JSON` | Optional. Full plain-text contents of Firebase's `google-services.json` (with `tv.tellyport` and Google Sign-In enabled so `oauth_client` contains a `client_type: 3` Web OAuth client). Enables optional Google sign-in + Firestore sync in Play builds; `ci.yml` verifies `default_web_client_id` and Firebase init metadata survive resource shrinking in the release AAB. |

If `GOOGLE_SERVICES_JSON` is configured, publish Firestore rules restricting each signed-in user to their own `tellyport` and `tellyport_secrets` documents:

```javascript
rules_version = '2';
service cloud.firestore {
  match /databases/{database}/documents {
    match /users/{uid}/settings/{doc} {
      allow read, write: if request.auth != null
        && request.auth.uid == uid
        && (doc == 'tellyport' || doc == 'tellyport_secrets');
    }
  }
}
```

## Release notes & `versionCode`

- **`versionCode`** derives monotonically from `git rev-list --count HEAD` (`app/build.gradle.kts`).
  CI checks out with `fetch-depth: 0` and enforces `checkReleaseVersionDerivation` on every
  release build so a shallow clone can never publish a truncated version code.
- **Release notes** collect every qualifying commit subject since the last successful Play
  upload (excluding `ci:`, `docs:`, `internal:`, `refactor:`, `test:`/`tests:` prefixes and
  pure `.md`/root-dotfile housekeeping commits), formatted as a `• ` bulleted list capped at
  Play's 500-character limit and 50 distinct subjects.
- If a push has no qualifying commits queued, `RELEASE_NOTES_SKIP=true` skips publishing so
  no redundant release is created. If a newer push already published a higher `versionCode`,
  `scripts/publish-github-release.sh` sets `RELEASE_SUPERSEDED=true` so neither GitHub
  Releases nor Play receives a stale bundle.

## Promoting releases beyond Internal testing

Once the one-time Play Console **App content** forms in
[`docs/play-store-listing.md`](play-store-listing.md) are completed and the service account
behind `PLAY_SERVICE_ACCOUNT_JSON` has the required track permissions in **Play Console →
Users and permissions** (**Release to production, exclude devices, and use Play App Signing**
for `production`, or **Release apps to testing tracks** for `alpha`/`beta`), promote an
existing build without opening Play Console via **Actions → `promote-play-release` → Run
workflow** (`.github/workflows/promote-play-release.yml`, backed by
`scripts/promote_play_release.py`):

- **`from_track`** (`internal`, `alpha`, `beta`, `production`) → **`promote_track`**
  (`alpha` = Closed testing, `beta` = Open testing, `production` = Public). Passing the same
  track for both updates an ongoing staged rollout in place (for example, raising
  `user_fraction` from `0.1` to `0.5`, completing to `100%`, or setting `halted`).
- **`release_status`**: `completed`, `draft` (cross-track drafts pass
  `--retain-existing-rollout` so an ongoing staged rollout on the destination track is not
  halted), `inProgress` (requires `user_fraction` strictly between `0` and `1`, e.g. `0.1`
  for 10%), or `halted` (same track only).
- **`version_code`**: optional specific `versionCode` on `from_track` (blank promotes the
  latest release on `from_track`; required when `publish_github_release` is checked).
- **`publish_github_release`**: optional (`production` + `completed`/`inProgress` + explicit
  `version_code` only) — after Play promotion succeeds, marks the matching GitHub
  `v<version_code>` prerelease as the latest full release.
- Existing "What's new" release notes attached to the release on `from_track` carry over to
  the destination track automatically.
