# Tellyport (`tv.tellyport`)

[![CI (main)](https://github.com/mikelward/tellyport/actions/workflows/ci.yml/badge.svg?branch=main&event=push)](https://github.com/mikelward/tellyport/actions/workflows/ci.yml?query=branch%3Amain+event%3Apush)
· [Main CI](https://github.com/mikelward/tellyport/actions/workflows/ci.yml?query=branch%3Amain+event%3Apush)
· [Play deploys](https://github.com/mikelward/tellyport/deployments/production)
· [Releases](https://github.com/mikelward/tellyport/releases)

**Watch TV anywhere.** Tellyport is a zero-touch Kotlin Android & Android TV application (targeting Google TV Streamer on Android 14 / API 34, `minSdk = 28`) built with Jetpack Compose and Compose for TV (`androidx.tv:tv-material`).

When anyone in the household opens a mapped streaming app from the standard Google TV home screen, Tellyport displays a brief on-screen TV banner, force-stops cached app state (via Shizuku), switches VPN + mock GPS to the matching regional profile (**New York**, **London**, **Sydney**, or any of 1M+ offline cities), verifies the VPN exit country, and relaunches the app cleanly—plus recovers Wireless Debugging & Shizuku automatically after device reboots.

## Architecture

- **`tv.tellyport.data`**: `RegionalProfile`, `VpnBackend` (`UNCONFIGURED`, `TAILSCALE_EMBEDDED`, `TAILSCALE`, `WG_TUNNEL`, `SOCKS_WRAPPER`, `NONE`), agnostic pre-seeded profiles (**New York**, **London**, **Sydney**) with default app mappings, single-external-Tailscale repository constraint (unlimited Built-in Tailscale profiles), secret-free JSON profile backup (`ProfileBackupCodec`), and Jetpack DataStore persistence for profiles, `ActiveVpnSession`, Home Auto-Disconnect settings, egress verification toggle, WG Tunnel key, and boot recovery diagnostics.
- **`tailscale-engine/` & `tv.tellyport.vpn`**:
  - **Built-in Multi-Exit-Node Tailscale (`TAILSCALE_EMBEDDED`)**: Go 1.24 / `tailscale.com` userspace engine (`ipnlocal.LocalBackend` + `wgengine` + `swappableTun` + `VpnService.protect(fd)`) compiled via `gomobile bind` (`scripts/build-tailscale-aar.sh`) into `app/libs/tellyport-tailscale.aar` and hosted by foreground `TellyportTailscaleVpnService` (`foregroundServiceType="specialUse"`). Switches directly between own and shared tailnet exit nodes in-place without tearing down the VPN.
  - **`VpnBackendHeuristic` & `VpnNetworkMonitor`**: observes `ConnectivityManager.NetworkCallback` (`TRANSPORT_VPN`) and inspects `LinkProperties` (`100.64.0.0/10` IPv4 or `100.100.100.100` MagicDNS) to infer Tailscale without relying on redacted Android 14 `ownerUid`.
  - **`EgressCountryVerifier`**: opt-out VPN exit-country check via `https://api.country.is/` (no-logs, sends no profile data or keys) before launching mapped apps, skipping launch on a region mismatch.
  - **`VpnController` & `ProfileActivationCoordinator`**: orchestrates Built-in Tailscale, external Tailscale (`IPNReceiver`), authenticated WG Tunnel (`RemoteControlReceiver`), `SOCKS_WRAPPER`, and direct `NONE` profiles with dual-backend conflict teardown and clean relaunch (`FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_CLEAR_TASK`).
- **`tv.tellyport.accessibility`**: `AppLaunchAccessibilityService` (`TYPE_WINDOW_STATE_CHANGED` only, `canRetrieveWindowContent="false"`), `AppLaunchInterceptionEngine` (filtering, mutex/debounce, Home Launcher auto-disconnect grace timer), and `TvOverlayBannerController` (non-focusable `TYPE_ACCESSIBILITY_OVERLAY` top-center pill banner with automatic `Toast` fallback).
- **`tv.tellyport.shizuku` & `tv.tellyport.boot`**: `ShizukuForceStopper` (Shizuku AIDL `ForceStopUserService` with `ActivityManager.killBackgroundProcesses` fallback), `BootRecoveryReceiver` (`BOOT_COMPLETED`), and `ShizukuBootHelper`.
- **`tv.tellyport.location` & `tv.tellyport.service`**: `MockLocationService` (`foregroundServiceType="location"`) pushing 1Hz `GPS_PROVIDER` + `NETWORK_PROVIDER` fixes with fresh timestamps and <2m jitter. Android marks these fixes as mock (`Location.isMock()`), so an app that checks for that will ignore the spoofed position.
- **`tv.tellyport.ui`**: D-Pad-first dark Google TV `DashboardScreen`, `SetupScreen` (a setup checklist with live status, VPN consent prompt, scannable Tailscale sign-in QR code, profile JSON backup/restore, and a collapsed developer-info section), `AppConfiguratorScreen`, `WorldCityPickerScreen`, and `ProfileEditorScreen` (with discovered Tailscale exit-node picker).

See [SPEC.md](SPEC.md) for product decisions and [TODO.md](TODO.md) for open work.

## Build & Test

### Full build with Built-in Tailscale native engine (requires Go 1.24+, `ANDROID_HOME`, and Android NDK)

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

1. Open **Tellyport → Setup → Built-in Tailscale**.
2. Select **Allow VPN** and approve Android's one-time VPN consent dialog.
3. Select **Sign in** and scan the on-screen QR code with your phone (or paste an optional Tailscale Auth Key for headless setup).
4. Edit each regional profile (**London**, **Sydney**, etc.), choose **Built-in Tailscale**, and pick any discovered exit node on your tailnet—including family exit nodes shared from another Tailscale account.

### Sharing a family member's Apple TV exit node (from their own Tailscale account)

1. On their Apple TV, install **Tailscale**, sign in with their account, and enable **Run as Exit Node**.
2. In their Tailscale Admin Console (**Machines**), approve the Apple TV as an exit node, then click **Share…** on that machine and send you an invite link.
3. Accept the share link in your Tailscale account—the Apple TV automatically appears in Tellyport's exit-node picker alongside your own exit nodes.

## One-Time Google TV Streamer Setup (Android 14 / API 34)

Debug builds install as `tv.tellyport.debug` so they can sit beside a signed release build (`tv.tellyport`). For a release/Play install, substitute `tv.tellyport` for `tv.tellyport.debug` below (keeping the service class name `tv.tellyport.accessibility.AppLaunchAccessibilityService`).

```bash
# 1. Install Tellyport (debug build -> tv.tellyport.debug)
adb install -r app/build/outputs/apk/debug/app-debug.apk

# 2. Grant Mock Location AppOps
adb shell appops set tv.tellyport.debug android:mock_location allow

# 3. Grant Runtime Location Permission
adb shell pm grant tv.tellyport.debug android.permission.ACCESS_FINE_LOCATION

# 4. Enable Accessibility App Launch Interceptor
adb shell settings put secure enabled_accessibility_services tv.tellyport.debug/tv.tellyport.accessibility.AppLaunchAccessibilityService
adb shell settings put secure accessibility_enabled 1

# 5. Grant WRITE_SECURE_SETTINGS so Tellyport can restart Shizuku after a reboot (Wireless Debugging is turned on only while Shizuku starts)
adb shell pm grant tv.tellyport.debug android.permission.WRITE_SECURE_SETTINGS
```

6. Open **Tellyport → Setup** and work through its checklist: it shows which of the steps above are done, with buttons for the ones you can do on the TV. Optionally authorize **Shizuku** (cleaner force-stops; everything works without it), sign in to **Built-in Tailscale** (or configure your **WG Tunnel Remote Control Key**), and assign a VPN backend to each city profile. The checklist's ADB commands match the installed build's package ID.
