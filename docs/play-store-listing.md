# Google Play Store Listing & Console Forms

Tellyport's Play Store listing text and graphics live in `app/src/main/play/` and are published automatically via **Gradle Play Publisher** (`com.github.triplet.play`) using the existing `PLAY_SERVICE_ACCOUNT_JSON` secret in the `production` GitHub Actions environment.

## Automated listing updates

- **Workflow**: `.github/workflows/publish-play-listing.yml` runs `./gradlew :app:publishReleaseListing` whenever `app/src/main/play/**` changes on `main`, or when triggered manually via **Actions → Publish Play Store listing → Run workflow**.
- **Regenerating graphics & screenshots** (after updating icons or Roborazzi snapshots):
  ```sh
  python3 scripts/generate-play-assets.py
  ```
- **Running locally**:
  ```sh
  ANDROID_PUBLISHER_CREDENTIALS="$(cat /path/to/play-service-account.json)" \
    ./gradlew :app:publishReleaseListing
  ```

> **Note**: Google Play requires the first AAB/APK to be uploaded once manually in Play Console to register `tv.tellyport` (already done for the Internal testing track). After that, CI updates internal releases (`ci.yml`) and the store listing (`publish-play-listing.yml`), and `.github/workflows/promote-play-release.yml` promotes builds across `alpha` (Closed), `beta` (Open), and `production` tracks (see [`docs/play-store-internal-track.md`](play-store-internal-track.md#promoting-releases-beyond-internal-testing)).
>
> **Store contact details**: `app/src/main/play/default-language.txt`, `contact-website.txt`, and `contact-email.txt` are synced together as Google Play `AppDetails`. Keep `contact-email.txt` present whenever any other top-level detail file exists, because Gradle Play Publisher replaces all `AppDetails` fields at once and Play rejects commits with an empty contact email.

---

## One-time Play Console form answers

Google Play does not expose App Content declarations through the Publisher API. Fill these in once in **Play Console → Policy and programs → App content**:

### 1. Privacy policy
- **URL**: `https://mikelward.github.io/tellyport/privacy.html`

### 2. Data safety
- Without `GOOGLE_SERVICES_JSON`, answer **Does your app collect or share any of the required user data types?** → **No** (one-click answer; no per-data-type rows needed).
- Rationale: Tellyport collects no data for the developer and shares no user data with third parties. Optional calls to `api.country.is` and `api.github.com` send no user identifiers, and Mullvad / NordVPN / Tailscale calls happen only when the user signs in to their own account with those VPN providers.
- **If Play builds include `GOOGLE_SERVICES_JSON`** (optional Firebase Auth + Cloud Firestore sync): declare optional **Personal info → User IDs / Email address** (Firebase Auth) and **App info / user settings** and, for the optional Friends list, **Personal info → Name / Other info** (friends' names, places and notes the user types) synced to Firestore (`users/{uid}/settings/tellyport` and opt-in `users/{uid}/settings/tellyport_secrets`), marked as optional, encrypted in transit, and not shared for advertising. Users can delete synced cloud data and their Firebase Auth account in-app under **Settings → Phone and backup → Delete cloud data**, or via the **Delete account URL** `https://mikelward.github.io/tellyport/privacy.html#data-and-account-deletion`.

### 3. Ads
- **Does your app contain ads?** → **No**.

### 4. App access
- **All functionality is available without special access** (no developer-owned login wall; Mullvad and Tailscale are optional user-brought VPN services).

### 5. Content rating (IARC)
- Category: **Utility, Productivity, Communication, or Other**
- Violence / Sexuality / Language / Controlled Substances / Gambling / User-generated content / Location sharing / Digital purchases: **No** to all.
- Expected rating: **Everyone** / **PEGI 3**.

### 6. Target audience and content
- **Target age group**: **18 and over** (or **13–15, 16–17, 18 and over**; do **not** select under-13).
- **Could your store listing unintentionally appeal to children?** → **No**.

### 7. News, COVID-19, Health, Government, Financial features
- **No** / **Not applicable** to all.

### 8. Android TV form factor
- **Release → Setup → Advanced settings → Form factors → Add form factor → Android TV**.
- The `1280×720` TV banner and 5 `1920×1080` TV screenshots are uploaded automatically by `publishReleaseListing`.

---

## Sensitive permission declarations (if ever moving beyond Internal testing)

Internal testing does not require public Play policy review. If you ever promote to Closed/Open/Production, Play Console will ask for declarations for the permissions in `AndroidManifest.xml`:

- **VpnService (`TellyportTailscaleVpnService` + WireGuard `GoBackend.VpnService`)**:
  - Core purpose: regional VPN routing per streaming app (built-in WireGuard/Mullvad and Built-in Tailscale).
  - Encrypted device-to-tunnel endpoint using WireGuard; no ad manipulation, traffic monetization, or third-party data collection.
- **Foreground service — `FOREGROUND_SERVICE_LOCATION` (`MockLocationService`)**:
  - Keeps user-configured mock GPS injection running while a regional streaming app is open, with a persistent notification and one-tap **Stop** action.
  - Video shot list (15–30 s): open Tellyport → activate a profile → show the persistent location notification → tap **Stop** to confirm it ends.
- **Foreground service — `FOREGROUND_SERVICE_SPECIAL_USE` (`TellyportTailscaleVpnService`)**:
  - Keeps the built-in Tailscale `VpnService` active during playback; no standard foreground-service type covers VPN services.
- **Accessibility API (`AppLaunchAccessibilityService`)**:
  - Disabled for now: `AppLaunchAccessibilityService` is unregistered in `AndroidManifest.xml` (source code kept in `tv.tellyport.accessibility`), so no `BIND_ACCESSIBILITY_SERVICE` permission or Play Accessibility API declaration is required. Users open mapped apps from Tellyport, phone shortcuts, Tellypad, or Type Launcher.
