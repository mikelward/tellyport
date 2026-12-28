# Tellyport Privacy Policy

_Last updated: 2026-12-27_

Tellyport is an open-source Android and Android TV app for switching VPN connections and mock GPS locations per streaming app. Tellyport has **no ads, no analytics, no telemetry, and no developer-operated servers**.

## Data stored on your device

All of the following stay on your device by default (stored in app-private storage with Android cloud backup disabled) unless you turn on optional cloud sync below, and are never sent to the developer:

- Regional profiles, app mappings, and preferences
- Your Friends list: the names, places, notes and invitation dates you enter, which connection is whose, when each last worked or failed, and the city and country it came out in. A profile backup you save includes what you entered, but not how the connections did
- Imported WireGuard configurations (including private keys)
- Mullvad account number and device WireGuard private key (when signed in)
- Built-in Tailscale credentials (when signed in)
- Installed app list (used locally so you can pick which apps map to each profile)
- Saved/current Wi-Fi network names (used locally for Wi-Fi profiles and the phone-entry page)
- Mock GPS coordinates (selected from an offline city catalog bundled in the app)
- On-device diagnostic logs (only shared if you explicitly choose **Send bug report** or download a report over your local network; secrets, Wi-Fi names, and exit locations are excluded)

## Outbound network requests

Tellyport only contacts external services for the following purposes:

1. **Exit-country check (`https://api.country.is/`, with fallbacks `https://ifconfig.co/json` and `https://1.1.1.1/cdn-cgi/trace`)** — optional (on by default; can be turned off in **Settings → Country check**). Used to verify that your VPN or Wi-Fi exits in the profile's country before opening a streaming app, and to show the exit metro area, postcode, and network provider on the main screen (falling back when a DNS filter blocks `api.country.is` or an endpoint is rate-limited). If your connection may use both IPv4 and IPv6, Cloudflare's page is also asked over the other one (`https://[2606:4700:4700::1111]/cdn-cgi/trace` for IPv6), because apps can use either. No profile data or identifiers are sent.
2. **Local IP reputation & streaming lists (`https://raw.githubusercontent.com/stamparm/ipsum/...` and `https://raw.githubusercontent.com/X4BNet/lists_vpn/...`)** — downloaded at most once every 24 hours and cached on your device when the exit-country check is enabled. Used locally to classify the exit IP's abuse reputation (`stamparm/ipsum`, Unlicense) and VPN/datacenter streaming risk (`X4BNet/lists_vpn`, MIT; upstream IPLocate ASN data under CC BY-SA 4.0). Whether the exit IP is on a home provider's network is checked against a list built into the app. By default, your IP is never sent to any reputation API.
3. **Optional `ipapi.is` IP lookup (`https://api.ipapi.is/`)** — off by default; only used if you enter a personal `ipapi.is` API key under **Settings → Country check**. When configured, Tellyport sends your current public IP address (the VPN exit IP while connected, or your direct/home IP when no VPN is on) along with your key in an `Authorization: Bearer` header. Your key stays on-device and is never logged, synced, or included in backups.
4. **On-demand speed test (`https://speed.cloudflare.com/`)** — strictly on-demand; only contacted when you press **Run speed test** on the **Connection details** screen. Downloads and uploads test payloads over your current connection to measure ping, jitter, download, and upload speeds. Sends no profile data, keys, or device identifiers.
5. **App update check (`https://api.github.com/repos/mikelward/tellyport/releases`)** — optional (on by default; can be turned off in **Settings → About**). Checks whether a newer release is available. Sends no profile data, keys, or device identifiers.
6. **Mullvad API (`https://api.mullvad.net/`)** — only if you sign in to Mullvad. Sends your Mullvad account number and this device's WireGuard public key to register the device, downloads Mullvad's public server list, and deletes the device on sign-out. Your WireGuard private key never leaves the device.
7. **Tailscale** — only if you sign in to Built-in Tailscale, to authenticate your device and route traffic through your tailnet's exit nodes.
8. **Optional Firebase Authentication & Cloud Firestore (Settings → Phone and backup → Sync settings)** — only in builds configured with `app/google-services.json`, and only if you choose **Sign in with Google**. By default this syncs only your secret-free profiles, app mappings, preferences, public Mullvad/NordVPN server ratings, and Friends list (as described above, without WireGuard configs, WireGuard server names, or IP addresses) to your own Firestore document (`users/{uid}/settings/tellyport`). Tellyport then asks whether to sync VPN sign-ins too. If you say yes, on any of your devices, imported WireGuard configs, WireGuard server ratings, your NordVPN WireGuard private key and Dedicated IP server IDs, and your Mullvad account number (not per-device Mullvad private keys or Tailscale keys) are also synced to `users/{uid}/settings/tellyport_secrets` from every device signed in to that Google account. They aren't end-to-end encrypted: whoever runs the Firebase project can read them. Turning **Sync VPN sign-ins** off on any device deletes `tellyport_secrets` from Firestore.

When you use **Send from your phone**, Tellyport starts a temporary web server on your local Wi-Fi network only so your phone can send configs, a Mullvad account number, or a profile backup directly to your TV.

## Permissions

- **Location (`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` / `ACCESS_MOCK_LOCATION`)**: used to inject the mock GPS coordinates you choose for each profile, and to read the current Wi-Fi name for Wi-Fi profiles. Your real location is never transmitted by Tellyport.
- **VPN (`BIND_VPN_SERVICE`)**: used to run Tellyport's built-in WireGuard / Mullvad and Built-in Tailscale tunnels.
- **Accessibility (`BIND_ACCESSIBILITY_SERVICE`)**: optional. When enabled, listens only for foreground app window changes (`TYPE_WINDOW_STATE_CHANGED`) so Tellyport can automatically switch VPN and location when you open a mapped streaming app from the TV home screen. Tellyport does not read screen content, text, or keystrokes.
- **Notifications (`POST_NOTIFICATIONS`)**: used for the ongoing foreground-service notification while mock location or the built-in VPN is active.

## Data deletion

Uninstalling Tellyport (or clearing app storage in Android Settings) deletes all locally stored profiles, keys, and logs. If you signed in to Mullvad, sign out in **Settings → VPN** first to also remove the device from your Mullvad account. If you enabled **Sync VPN sign-ins**, turn that switch off in **Settings → Phone and backup** to delete `tellyport_secrets` from Firestore, and sign out to stop syncing. Deleting a friend in **Settings → Friends** also removes them from Firestore at the next sync.

## Contact

Questions or issues: https://github.com/mikelward/tellyport/issues

## Website

The [Set up sharing](https://mikelward.github.io/tellyport/set-up-sharing.html) page asks `https://api.country.is/` where your connection is and, if that answers with an IPv6 address or not at all, `https://ipv4.icanhazip.com` for your IPv4 address. Both see your internet address. What you enter on the page isn't sent or saved. The website is hosted by GitHub Pages.
