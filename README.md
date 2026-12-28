# Tellyport (`tv.tellyport`)

[![CI (main)](https://github.com/mikelward/tellyport/actions/workflows/ci.yml/badge.svg?branch=main&event=push)](https://github.com/mikelward/tellyport/actions/workflows/ci.yml?query=branch%3Amain+event%3Apush)
· [Main CI](https://github.com/mikelward/tellyport/actions/workflows/ci.yml?query=branch%3Amain+event%3Apush)
· [Play deploys](https://github.com/mikelward/tellyport/deployments/production)
· [Releases](https://github.com/mikelward/tellyport/releases)
· [Website](https://mikelward.github.io/tellyport/)

**Watch TV anywhere.** Tellyport is a zero-touch Kotlin Android & Android TV application (targeting Google TV Streamer on Android 14 / API 34, `minSdk = 28`) built with Jetpack Compose and Compose for TV (`androidx.tv:tv-material`).

When anyone in the household opens a mapped streaming app from the standard Google TV home screen, Tellyport displays a brief on-screen TV banner, force-stops cached app state (via Shizuku), switches VPN + mock GPS to the matching regional profile (**New York**, **London**, **Sydney**, or any of 1M+ offline cities), verifies the VPN exit country, and relaunches the app cleanly—plus recovers Wireless Debugging & Shizuku automatically after device reboots. Where Accessibility can't be turned on (a work policy, say), open the app from its profile's card in Tellyport, or from its shortcut on a phone or tablet: Tellyport switches first, then opens it. A launcher you allow, such as Type Launcher, can do the same whenever you open a mapped app from it.

## Architecture

- **`tv.tellyport.data`**: `RegionalProfile`, `VpnBackend` (`UNCONFIGURED`, `MULLVAD`, `NORDVPN`, `TAILSCALE_EMBEDDED`, `TAILSCALE`, `WIREGUARD`, `SOCKS_WRAPPER`, `WIFI`, `NONE`), agnostic pre-seeded profiles (**New York**, **London**, **Sydney**) with default app mappings, single-external-Tailscale repository constraint (unlimited Built-in Tailscale profiles), secret-free JSON profile backup (`ProfileBackupCodec`), and Jetpack DataStore persistence for profiles, `ActiveVpnSession`, auto-disconnect settings (after a while on Home, or when you close the app), egress verification toggle, Mullvad and NordVPN sign-ins, and boot recovery diagnostics.
- **`tailscale-engine/` & `tv.tellyport.vpn`**:
  - **Built-in Multi-Exit-Node Tailscale (`TAILSCALE_EMBEDDED`)**: Go 1.26 / `tailscale.com` userspace engine (`ipnlocal.LocalBackend` + `wgengine` + `swappableTun` + `VpnService.protect(fd)`) compiled via `gomobile bind` (`scripts/build-tailscale-aar.sh`) into `app/libs/tellyport-tailscale.aar` and hosted by foreground `TellyportTailscaleVpnService` (`foregroundServiceType="specialUse"`). Switches directly between own and shared tailnet exit nodes in-place without tearing down the VPN.
  - **`VpnBackendHeuristic` & `VpnNetworkMonitor`**: observes `ConnectivityManager.NetworkCallback` (`TRANSPORT_VPN`) and inspects `LinkProperties` (`100.64.0.0/10` IPv4 or `100.100.100.100` MagicDNS) to infer Tailscale without relying on redacted Android 14 `ownerUid`.
  - **`EgressCountryVerifier`, `CachedIpReputationLookup` & `IpApiIsReputationLookup`**: opt-out VPN exit-country check via `https://api.country.is/` (falling back to `https://ifconfig.co/json` then `https://1.1.1.1/cdn-cgi/trace` if blocked or rate-limited, and asking Cloudflare for the other of IPv4 and IPv6 when there may be both; logs no successful request; sends no profile data or keys) before launching mapped apps, plus local IP **Reputation** (`stamparm/ipsum`, Unlicense) and **Streaming** (`X4BNet/lists_vpn`, MIT; upstream IPLocate ASN data under CC BY-SA 4.0) classification against daily lists cached for 24 hours from `raw.githubusercontent.com`, or optional `https://api.ipapi.is/` lookups when the user configures a personal API key under **Settings → Country check** (falling back to the local lists when unset, rate-limited, or unreachable; the key stays on-device). Streaming is green only on a home or mobile provider's network, from a bundled list (`ipverse/as-metadata`, CC0) that `scripts/generate-home-networks.py` refreshes. Shows the IP, location, provider, and Reputation/Streaming indicators at the top of the main screen and in the foreground notification, skips launch on a region mismatch, and automatically skips servers with poor reputation (configurable under Settings → Country check).
  - **`VpnController` & `ProfileActivationCoordinator`**: orchestrates Built-in Tailscale, external Tailscale (`IPNReceiver`), built-in WireGuard (`GoBackend`, trying a profile's servers in turn, for Mullvad, NordVPN, and imported configs), `SOCKS_WRAPPER`, and direct `NONE` profiles with dual-backend conflict teardown and clean relaunch (`FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_CLEAR_TASK`).
- **`tv.tellyport.accessibility`**: `AppLaunchAccessibilityService` (`TYPE_WINDOW_STATE_CHANGED` only, `canRetrieveWindowContent="false"`), `AppLaunchInterceptionEngine` (filtering, mutex/debounce, the auto-disconnect wait on Home or in an app without a profile, and turning off when the profile's app is force stopped), and `TvOverlayBannerController` (non-focusable `TYPE_ACCESSIBILITY_OVERLAY` top-center pill banner with automatic `Toast` fallback).
- **`tv.tellyport.apps`**: opening a mapped app from Tellyport without auto-switch: `AppShortcuts` (a dynamic shortcut per mapped app on phones and tablets), the non-exported `OpenAppActivity` they land on, `LauncherOpenAppActivity` and `MappedAppsProvider` (for a launcher holding the `OPEN_APPS` permission, which Android asks the user about: which apps have a profile, and opening one in its region, behind `SwitchPanel`, which shows the steps and Cancel over the launcher; `MainActivity` also takes `tv.tellyport.action.APP_SETTINGS` to show the Apps page at one app), and `AppCloseTurnOff` (turning the profile off when its app is force stopped, with or without auto-switch), and `HomeWait` (without auto-switch, turning it off after a while on the Home screen of a launcher that says when it's showing, such as Tellypad).
- **`tv.tellyport.tile`**: `TellyportTileService`, an optional Android Quick Settings tile for phones and tablets using Tellyport's monochrome app icon that reflects active profile status and opens the main screen to choose or stop a profile.
- **`tv.tellyport.shizuku` & `tv.tellyport.boot`**: `ShizukuForceStopper` (Shizuku AIDL `ForceStopUserService` with `ActivityManager.killBackgroundProcesses` fallback), `BootRecoveryReceiver` (`BOOT_COMPLETED`), and `ShizukuBootHelper`.
- **`tv.tellyport.location` & `tv.tellyport.service`**: `MockLocationService` (`foregroundServiceType="location"`) pushing 1Hz `GPS_PROVIDER` + `NETWORK_PROVIDER` fixes with fresh timestamps and <2m jitter. Android marks these fixes as mock (`Location.isMock()`), so an app that checks for that will ignore the spoofed position. For such an app, turn off a profile's **Set location** to switch only the VPN and keep the real location; a profile for the same country and tunnel that does set it shares the same VPN session, so switching between them keeps the VPN up.
- **`tv.tellyport.update`**: `PlayUpdateChecker` (opt-out GitHub Releases `v<versionCode>` check — toggleable under **Settings → About** — showing a dismissible dashboard banner and direct Google Play Store launcher across TV, phones, and tablets).
- **`tv.tellyport.ui`**: D-Pad-first dark Google TV `DashboardScreen`, `ConnectionDetailsScreen` (reachable from **Details** in the top connection/connected banner, showing IPv4/IPv6 exit addresses, ASN, full reputation/streaming breakdown, on-device DNS/leak info, and an on-demand Cloudflare speed test with HD/4K/8K readiness), `SettingsScreen` (a tile for each setting, opening its page: a setup checklist with live status, the VPN sign-ins with a scannable Tailscale QR code, turning off, the country check, the main screen, the phone page and backup, and updates with a collapsed developer-info section), `AppsScreen` (apps grouped by the profile they open with, same-name apps told apart by country, as in Type Launcher), `WorldCityPickerScreen`, and `ProfileEditorScreen` (with discovered Tailscale exit-node picker).

See [SPEC.md](SPEC.md) for product decisions and [TODO.md](TODO.md) for open work.

## Build & Test

### Full build with Built-in Tailscale native engine (requires Go 1.26+, `ANDROID_HOME`, and Android NDK)

```bash
./scripts/build-tailscale-aar.sh
./gradlew testDebugUnitTest assembleDebug
```

### Fast JVM build without Android NDK (Built-in Tailscale falls back cleanly to unbundled mode)

```bash
./gradlew testDebugUnitTest assembleDebug
```

Screenshot tests render every screen at Google TV size into `app/src/test/snapshots/images/`. After a UI change, re-record them with `./gradlew testDebugUnitTest -Proborazzi.test.record=true` and commit the PNGs; CI re-records and fails if any pixel differs.

Debug APK output: `app/build/outputs/apk/debug/app-debug.apk` (signed with your local Android debug keystore so upgrades preserve app data). For signed release builds published via GitHub Actions and Google Play internal testing, see [docs/play-store-internal-track.md](docs/play-store-internal-track.md).

## Built-in Tailscale (Multi-Exit-Node) Setup

1. Open **Tellyport → Settings → Setup**, select **Allow** under **Allow VPN**, and approve
   Android's one-time VPN consent dialog.
2. Open **Tellyport → Settings → VPN** and select **Sign in** under **Built-in Tailscale**. On a
   TV, scan the QR code with your phone; on a phone or tablet, Tailscale's sign-in page opens in
   the browser. **Other ways to sign in** offers an auth key, and on a phone the QR code, for
   signing in from another device.
3. Your exit nodes are listed, offline ones marked. **Add a profile for each exit node** makes
   a profile for every node Tailscale knows the place of, filling in a profile for that country
   that has no VPN yet; **Add profile** beside any other node opens a new profile for it.
   You can also edit any profile, choose **Built-in Tailscale**, and pick an exit node.
4. Tellyport shows when the sign-in expires, and warns on the main screen two weeks before.
   Sign in again, or turn off key expiry for the TV in the Tailscale admin console.

With no exit nodes yet, the VPN page shows a QR code for
[a guide to send a friend or relative](https://mikelward.github.io/tellyport/share-an-exit-node.html) who'd share one.

### Using a friend's or relative's connection

Send them [the guide](https://mikelward.github.io/tellyport/share-an-exit-node.html). [Set up sharing](https://mikelward.github.io/tellyport/set-up-sharing.html) shows them just the steps
for what they have. The guide covers sharing an always-on device, such as
an Apple TV or home server, from their own Tailscale account, or a router with a WireGuard server,
such as UniFi or GL.iNet.

- **Tailscale:** accept their share link in your Tailscale account, and the device appears in
  Tellyport's exit-node list beside your own.
- **Router:** add the `.conf` file they send you as in [WireGuard configs](#wireguard-configs).

**Settings → Friends** keeps track of who you've invited and whose connection is working. Once a
friend's server or exit node is in a profile, open the friend and choose it under **Their
connection**; **Test** then checks it. The list syncs with your profiles if you
[sync settings](#sync-settings-across-devices).

If they have nothing suitable, you can send them a device: the guide
[lists cheap ones](https://mikelward.github.io/tellyport/share-an-exit-node.html#nothing-suitable-at-home). For a Raspberry Pi, set it
up before you post it:

1. Install Tailscale signed in to **your** account, so there's nothing for them to set up or
   share. Follow the Linux steps in the guide, and turn off key expiry.
2. Run `sudo tailscale set --ssh`, so you can update and fix it from home.
3. Test it on another connection, such as a phone hotspot, then unplug it and plug it back in to
   check it comes back by itself.
4. Send it with a network cable and a power supply that fits their sockets. They plug it into
   their router.

Tell them you can sign in to it remotely, so it could reach their home network. If they'd rather
it couldn't, they can plug it into a guest network, or unplug it at any time.

## A Wi-Fi network instead of a VPN

If you have a Wi-Fi network that already comes out in another country, a profile can use it: edit the profile, choose **Wi-Fi network** and pick or type its name. With Shizuku running, Tellyport joins the network by itself (connect to it once in Android's settings first, so it's saved) and goes back to your usual one when you select **Stop**. Without Shizuku, Tellyport opens Android's Wi-Fi list for you to pick it. A TV on a network cable has to be unplugged first.

## Mullvad

Allow Tellyport's VPN once in **Settings → Setup**, then in **Settings → VPN**, type or paste your
Mullvad account number and choose **Sign in**. Tellyport makes a WireGuard key on the TV and adds it
to your account as a device (it uses one of Mullvad's five). Then in each profile's **Edit**, choose
**Mullvad** and a city (which also prefills the mock location and metro profile name), and optionally
a server company. Tellyport picks a working server there and tries another if one doesn't answer.
**Sign out** removes the device from your account. For WireGuard configs, Tailscale exit nodes, and
Wi-Fi profiles, Tellyport automatically detects the exit metro when setting up a new profile (with a
**Detect location** button next to **Find city** to re-detect or override).

Signing in sends your account number and the TV's public key to `api.mullvad.net`, and
Tellyport downloads Mullvad's server list from there at most once a day. The account number
and private key stay on the TV.

## NordVPN

Allow Tellyport's VPN once in **Settings → Setup**, then generate an **Access token** in your
Nord Account dashboard under **NordVPN → Manual setup → Access tokens**. In **Settings → VPN**
(or via **Send from phone**), paste the token and choose **Sign in**. Tellyport exchanges the
token at `api.nordvpn.com/v1/users/services/credentials` for your account's NordLynx WireGuard
private key, discards the token, and downloads NordVPN's public WireGuard server list from
`api.nordvpn.com/v1/servers` at most once a day. The private key is never logged or
backed up, and stays on the TV unless you [sync VPN sign-ins](#sync-settings-across-devices).

In each profile's **Edit**, choose **NordVPN** and a city (or one of your account's Dedicated IP
servers, if you have the Dedicated IP add-on). Tellyport tries the last working server first and
falls back across lightly loaded standard servers in that city. **Sign out** stops any active
NordVPN tunnel and forgets the key.

## WireGuard configs

Tellyport can run WireGuard itself, with no other VPN app. Allow Tellyport's VPN once in
**Settings → Setup**, then download a `.conf` for each server
from your VPN provider (for Mullvad, under **WireGuard configuration**: one key works for every
server). In **Settings → Phone and backup**, choose **Send from phone** and pick the files, or a
zip, on your phone: each config goes to the profile for the country in its name
(`gb-lon-wg-001` is London), several to a profile, and a new profile is added for a city that
has none. Or in a profile's **Edit**, choose **WireGuard** and **Paste config**. Tellyport tries the
server that worked last
first, then the others. If a streaming app says you're using a VPN, mark the server **Bad**
(thumbs down) to skip it and switch automatically, mark working servers **Good** (thumbs up) so
they're preferred first, or press **Next server** at the top of the main screen. Rated servers can
be changed or cleared in a profile's **Edit** screen or **Settings → VPN**.

For Proton VPN, create a config for each server you want under **Downloads → WireGuard
configuration**, then send them the same way. For Windscribe, download configs from
`windscribe.com/getconfig/wireguard` and send them from your phone — Tellyport matches
`Windscribe-<City>-<Server>.conf` files to the profile for their country automatically.

## Send from your phone

Typing a long account number or token with a TV remote is slow. In **Settings → Phone and backup**, choose **Send from phone**: the TV shows a QR code and a link. Scan it with a phone on the same Wi-Fi to open a page where you can type or paste your Mullvad account number or NordVPN access token (the TV signs in with it), pick WireGuard `.conf` files (added to the profiles for their countries), or restore a profile backup. A backup replaces the TV's profiles only after you confirm on the TV. The page also downloads a backup of the TV's profiles (no keys) and lists the adb commands setup still needs, ready to copy on a computer.

The page only works while the TV shows the code, needs the one-time code in the link, and closes when you leave that page or after 10 minutes. It won't load on Wi-Fi that keeps devices apart, such as many guest networks.

## Sync settings across devices

In builds configured with `app/google-services.json`, fresh devices offer **Sign in with Google** (Firebase Auth + Cloud Firestore) on the main screen and at the top of **Settings → Setup** before prompting to pick or set up a VPN — or anytime under **Settings → Phone and backup** — to keep your profiles, app mappings, friends list, and preferences in sync across TVs and phones (`users/{uid}/settings/tellyport`), keeping WireGuard configs and VPN sign-ins on each device unless you say yes to syncing them.

After the first sync, Tellyport asks once whether to **sync VPN sign-ins too** (also offered right in Setup when synced profiles still lack them): imported WireGuard configs, your NordVPN key and your Mullvad account number (`users/{uid}/settings/tellyport_secrets`). The answer applies to every device signed in to that Google account, and the **Sync VPN sign-ins** switch changes it for all of them; turning it off deletes `tellyport_secrets` from Firestore. Each device registers its own Mullvad key, using one of Mullvad's five devices. Mullvad private keys and Tailscale node keys never leave the device. Whoever runs the Firebase project can read what's synced.

## Bug reports

In **Settings → About**, **Send bug report** opens the share sheet with a report and copies it to the clipboard. A TV often has nothing to share to, so the phone page (**Send from phone**) also has a **Download a bug report** link. The report holds Setup's state as yes/no answers and counts, and Tellyport's debug log, which never records profiles, coordinates, keys, tunnel names or installed apps.

## One-Time Google TV Streamer Setup (Android 14 / API 34)

Turn on **Developer options** and **Network debugging** (or **Wireless debugging**) on the TV, install Tellyport, then from a computer with `adb`:

```bash
scripts/setup-tv.sh 192.168.1.50    # your TV's address
```

It finds the installed build (`tv.tellyport`, or `tv.tellyport.debug` for a debug build) and grants mock location, location, notifications, auto-switch (Tellyport's Accessibility service, added to any already on) and `WRITE_SECURE_SETTINGS` (so Tellyport can restart Shizuku after a reboot, turning Wireless Debugging on only while Shizuku starts). Send WireGuard configs from your phone instead (below).

Then open **Tellyport → Settings → Setup** and work through its checklist: it shows which steps are done, with buttons for the ones you can do on the TV, including approving **Allow VPN** once before configuring a VPN provider and profiles. Optionally authorize **Shizuku** (cleaner force-stops; everything works without it). The checklist's ADB commands match the installed build's package ID.
