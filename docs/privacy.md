---
title: Privacy policy
description: How Tellyport handles your profiles, VPN credentials, network requests, and optional cloud sync.
---

# Tellyport Privacy Policy

_Last updated: 2026-12-31_

Tellyport (`tv.tellyport`) is an open-source Android and Android TV app for switching VPN connections and mock GPS locations per streaming app. Tellyport has **no ads, no analytics, no telemetry, and no developer-operated servers** (other than optional Firebase sync when enabled by the user).

## Data stored on your device

All of the following stay on your device by default (stored in app-private storage with Android cloud backup disabled) unless you turn on optional cloud sync below, and are never sent to the developer:

- Regional profiles, app mappings, and preferences
- Your Friends list: the names, places, notes and invitation dates you enter, which connection is whose, when each last worked or failed, and the city and country it came out in. A profile backup you save includes what you entered, but not how the connections did
- Imported WireGuard configurations (including private keys)
- Mullvad account number and device WireGuard private key (when signed in)
- NordVPN WireGuard private key and assigned Dedicated IP server IDs (when signed in; your NordVPN Access Token is used once during sign-in and discarded)
- Built-in Tailscale credentials (when signed in)
- Optional personal `ipapi.is` API key (never logged, synced, or included in backups)
- Installed app list (used locally so you can pick which apps map to each profile)
- Saved/current Wi-Fi network names (used locally for Wi-Fi profiles and the phone-entry page)
- Mock GPS coordinates (selected from an offline city catalog bundled in the app)
- On-device diagnostic logs (only shared if you explicitly choose **Send bug report** in **Settings → About** or download a report over your local network; secrets, Wi-Fi names, and exit locations are excluded)

## Outbound network requests

Tellyport only contacts external services for the following purposes:

1. **Exit-country check (`https://api.country.is/`, with fallbacks `https://ifconfig.co/json` and `https://1.1.1.1/cdn-cgi/trace`)** — optional (on by default; can be turned off in **Settings → Turning on**). Used to verify that your VPN or Wi-Fi exits in the profile's country before opening a streaming app, and to show the exit metro area, postcode, and network provider on the main screen (falling back when a DNS filter blocks `api.country.is` or an endpoint is rate-limited). If your connection may use both IPv4 and IPv6, Cloudflare's page is also asked over the other one (`https://[2606:4700:4700::1111]/cdn-cgi/trace` for IPv6), because apps can use either. No profile data or identifiers are sent.
2. **Local IP reputation & streaming lists (`https://raw.githubusercontent.com/stamparm/ipsum/...` and `https://raw.githubusercontent.com/X4BNet/lists_vpn/...`)** — downloaded at most once every 24 hours and cached on your device when the exit-country check is enabled. Used locally to classify the exit IP's abuse reputation (`stamparm/ipsum`, Unlicense) and VPN/datacenter streaming risk (`X4BNet/lists_vpn`, MIT; upstream IPLocate ASN data under CC BY-SA 4.0). Whether the exit IP is on a home provider's network is checked against a list built into the app. By default, your IP is never sent to any reputation API.
3. **Optional `ipapi.is` IP lookup (`https://api.ipapi.is/`)** — off by default; only used if you enter a personal `ipapi.is` API key under **Settings → Turning on**. When configured, Tellyport sends your current public IP address (the VPN exit IP while connected, or your direct/home IP when no VPN is on) along with your key in an `Authorization: Bearer` header. Your key stays on-device and is never logged, synced, or included in backups.
4. **On-demand speed test (`https://speed.cloudflare.com/`)** — strictly on-demand; only contacted when you press **Run speed test** on the **Connection details** screen. Downloads and uploads test payloads over your current connection to measure ping, jitter, download, and upload speeds. Sends no profile data, keys, or device identifiers.
5. **App update check (`https://api.github.com/repos/mikelward/tellyport/releases`)** — optional (on by default; can be turned off in **Settings → About**). Checks whether a newer release is available. Sends no profile data, keys, or device identifiers.
6. **Mullvad API (`https://api.mullvad.net/`)** — only if you sign in to Mullvad. Sends your Mullvad account number and this device's WireGuard public key to register the device, downloads Mullvad's public server list, and deletes the device on sign-out. Your WireGuard private key never leaves the device.
7. **NordVPN API (`https://api.nordvpn.com/`)** — only if you sign in to NordVPN. Sends your NordVPN Access Token once to fetch your NordLynx WireGuard private key and any active Dedicated IP server IDs, then discards the token; downloads NordVPN's public WireGuard server list and looks up assigned Dedicated IP servers. Your private key and Dedicated IP server IDs stay on your device unless you turn on **Sync VPN sign-ins** below.
8. **Tailscale** — only if you sign in to Built-in Tailscale, to authenticate your device and route traffic through your tailnet's exit nodes.
9. **Optional Firebase Authentication & Cloud Firestore (`Settings → Phone and backup → Sync settings`)** — only in builds configured with `app/google-services.json` (including Google Play builds), and only if you choose **Sign in with Google**. By default this syncs only your secret-free profiles (including a profile's chosen NordVPN Dedicated IP server hostname), app mappings, preferences, public Mullvad/NordVPN server ratings, and Friends list (as described above, without WireGuard configs, WireGuard server names, or IP addresses) to your own Firestore document (`users/{uid}/settings/tellyport`). Tellyport then asks whether to sync VPN sign-ins too. If you say yes, on any of your devices, imported WireGuard configs, WireGuard server ratings, your NordVPN WireGuard private key and assigned Dedicated IP server IDs, and your Mullvad account number (never per-device Mullvad private keys or Tailscale keys) are also synced to `users/{uid}/settings/tellyport_secrets` from every device signed in to that Google account. Data is encrypted in transit, is not shared for advertising, and is readable only by your signed-in account under Firestore security rules, but is not end-to-end encrypted (whoever runs the Firebase project can read it). Turning **Sync VPN sign-ins** off on any device deletes `tellyport_secrets` from Firestore.

When you use **Send from your phone** (in **Settings → Phone and backup**), Tellyport starts a temporary plain-HTTP web server on your local Wi-Fi network only so your phone can send WireGuard configs, a Mullvad account number, a NordVPN access token, or a profile backup directly to your TV. It stops when you leave that screen and sends nothing off your local network.

## Permissions

- **Location (`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` / `ACCESS_MOCK_LOCATION`)**: used to inject the mock GPS coordinates you choose for each profile, and to read the current Wi-Fi name for Wi-Fi profiles. Your real location is never transmitted by Tellyport.
- **VPN (`BIND_VPN_SERVICE`)**: used to run Tellyport's built-in WireGuard / Mullvad / NordVPN and Built-in Tailscale tunnels.
- **Accessibility (`BIND_ACCESSIBILITY_SERVICE`)**: optional. When enabled, listens only for foreground app window changes (`TYPE_WINDOW_STATE_CHANGED`) so Tellyport can automatically switch VPN and location when you open a mapped streaming app from the TV home screen. Tellyport does not read screen content, text, or keystrokes.
- **Notifications (`POST_NOTIFICATIONS`)**: used for the ongoing foreground-service notification while mock location or the built-in VPN is active.

## Data and account deletion

- **On-device data**: Uninstalling Tellyport (or clearing app storage in Android Settings) permanently deletes all locally stored profiles, keys, friends, and diagnostic logs.
- **VPN accounts**: Sign out in **Settings → VPN accounts** first if you want Tellyport to remove this device from your Mullvad account. Built-in Tailscale devices can also be removed from your Tailscale admin console.
- **Synced VPN secrets**: Turning **Sync VPN sign-ins** off in **Settings → Phone and backup** on any signed-in device immediately deletes `users/{uid}/settings/tellyport_secrets` from Cloud Firestore.
- **Synced Friends**: Deleting a friend in **Settings → Friends** removes them from Cloud Firestore on the next sync.
- **Cloud sync account & settings document**: Signing out in **Settings → Phone and backup** stops syncing on that device. To permanently delete your Firebase Authentication account and all synced Cloud Firestore documents (`users/{uid}/settings/tellyport` and `users/{uid}/settings/tellyport_secrets`), email [play@mikelward.com](mailto:play@mikelward.com) from the Google account email address you signed in with and request **Tellyport account deletion**. All cloud data associated with that account is deleted with no copies retained.

## Website

The Tellyport website (`https://mikelward.github.io/tellyport/`) is hosted by GitHub Pages. The [Set up sharing](set-up-sharing.md) page asks `https://api.country.is/` where your connection is and, if that answers with an IPv6 address or not at all, `https://ipv4.icanhazip.com` for your IPv4 address. Both see your internet address. What you enter on the page isn't sent or saved.

## Contact

- Email: [play@mikelward.com](mailto:play@mikelward.com)
- Issues and questions: <https://github.com/mikelward/tellyport/issues>
