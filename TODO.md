# TODO

One item per PR, in rough order.

## UI

- [x] Drop the dashboard tagline and trim the header buttons (Open Tailscale App moves to
      Setup; New Profile joins the profile grid). Sentence-case the copy.
- [x] First-run setup checklist: each step with live status and a button that fixes it,
      shown until the essentials are done. Shizuku is an optional step.
- [x] Split Setup & Diagnostics into a plain-language Setup screen and a collapsed
      Developer info section.
- [x] Put spacing on the 4dp grid and sizes on a typography scale.
- [x] Move UI strings into `strings.xml`.
- [x] Screenshot tests for each screen, recorded in CI.
- [x] Dashboard header: logo and name in a top bar pinned on every form factor, the status
      chips together on the next row (icons in place of "VPN:" and "Location:"), then
      Apps, Cities and Setup.
- [x] A Settings screen: a tile for each setting, each opening its page, with Apps and Setup
      moved off the main screen and cities only in the profile editor.
- [x] Show a profile's apps by their icons rather than names, with a flag for the country
      as Type Launcher's country badge does, so same-named apps (Paramount+ US and UK) are
      told apart at a glance.

## Integrations and reliability

- [x] Allow longer for the VPN to connect in the first minutes after boot, and count down
      the wait on the main screen.
- [x] Keep the TV overlay banner up, with the step it's on, for the whole of a long VPN
      wait (it currently disappears after 3.5 s), without spamming toasts where the
      overlay isn't available.
- [x] Decide what happens when `api.country.is` is down: the app still opens, unless
      "Keep the app closed if the check fails" is on (off by default).
- [x] Spare servers per profile: a WireGuard profile lists several configs, and the phone
      page's multi-config import puts a city's configs in one profile.
- [x] Fall back automatically when a server doesn't connect: Tellyport tries the WireGuard
      profile's next one before launching the app.
- [x] Fall back to the next server when the egress check reports the wrong country.
- [x] "Try another server" on the top bar: Tellyport can't see a streaming app's "VPN
      detected" error, so the user taps it when a stream is blocked; it switches to the
      profile's next server and reopens the app.
- [x] Remember what worked: a WireGuard profile starts from the last server that connected.
- [x] Show each server's provider (from the egress check, e.g. Tzulo or M247) in the
      editor, so spares can come from different providers (streaming services block by
      provider).
- [x] Persistent on-device log and bug-report export via mikelward/androidlog ("Send bug
      report" in Setup, or "Download a bug report" on the phone page).
- [x] Move profiles between TVs without the clipboard: Setup's "Send from phone" page
      (a phone scans the TV's code and sends a backup, a Mullvad account number or configs).

## Later

- [x] Make Built-in Tailscale setup easier: exit nodes into profiles, a guide for friends with
  none, offline and sign-in expiry warnings, and browser sign-in on phones.
- [ ] Physical Google TV verification of Built-in Tailscale.
- [ ] Decide whether to keep both kinds of Tailscale or only Built-in Tailscale, once the
  maintainer has tried the Tailscale app flow. Built-in lets every profile pick its own exit
  node; the app allows one profile, with its exit node chosen in Tailscale. Dropping the app
  would move its profile to Built-in, keeping the exit node.
- [ ] Verify Wi-Fi profiles on a real Google TV and phone, with Shizuku and without.
- [x] Built-in WireGuard `VpnService` (the official WireGuard library), so a WireGuard VPN
      needs no other app.
- [ ] Native SOCKS5 `VpnService` for `SOCKS_WRAPPER` (embedded `tun2socks`).
- [ ] Verify built-in WireGuard on a real Google TV: the VPN permission, connecting, and
      falling back to the next server.
- [ ] Follow `docs/share-an-exit-node.md` on a real UniFi gateway and GL.iNet router, and on an
      Apple TV or home server: the menu names, that the home network stays private, and that
      Tellyport connects with the `.conf` each router makes.
- [x] Keep track of friends who share: who's been invited, how each connection is doing, and a
      Test button, synced across devices.
- [ ] Verify Friends on real devices: a change on the phone reaches the TV, **Test** goes back to
      what was on, and a friend's Tailscale device shows as offline when it's unplugged.
- [ ] Check IPv6 on a real Google TV with Proton: with **Use IPv6** off, apps open without a delay and
      Reputation shows; with it on, the bar shows both addresses.
- [ ] Verify Mullvad on a real Google TV: signing in, the server list, connecting to a city,
      and signing out removing the device.
- [x] Nord as a second built-in provider: like Mullvad, sign in, then pick a city and let
      Tellyport choose a server.
- [ ] Windscribe as a built-in provider: re-add sign-in and server discovery if Windscribe
      offers a documented public account API (their current consumer API requires an
      obfuscated first-party shared key; uploaded Windscribe `.conf` files work via WireGuard).
- [x] Remove WG Tunnel: Tellyport runs WireGuard itself, and Mullvad comes first.
- [x] DNS-leak verification alongside the exit-country check (on-device `LinkProperties` check).
- [ ] Optional on-demand active DNS-leak test (e.g. via `dnsleaktest.org` v1 on user action) to
      catch VPN servers or friend routers forwarding DNS to another country.
- [x] Optional `ipapi.is` IP reputation/streaming lookup with a user-supplied API key (falling back to the offline local lists when unset or rate-limited).
- [x] On-demand connection speed test (download/upload/latency) from the Connection Details screen.
- [x] Release hardening: split release signing and verify R8 keep rules for
      `kotlinx.serialization`, Shizuku and the gomobile AAR.
- [ ] Android TV emulator instrumentation tests.
- [ ] Consider public Play Store options: replacing `BIND_ACCESSIBILITY_SERVICE` with a
      Shizuku task-stack listener and/or `UsageStatsManager` (Usage Access), or shipping a
      Play-safe flavor without Accessibility while keeping it in GitHub builds.
- [ ] Add an in-app **Delete cloud data and account** option under **Settings → Phone and backup**
      so Firebase-enabled Play builds satisfy Google Play's Account Deletion policy alongside the
      web request path in `docs/privacy.md`.

## Code

- [x] Split `AppConfiguratorScreen.kt` (since replaced by `AppsScreen.kt`) and `ProfileActivationCoordinator.kt`.
- [x] Unit tests occasionally fail with `UncaughtExceptionsBeforeTest`: `TellyportApplication`'s
  cold-start check reads the network on `Dispatchers.Default` while a later test uses
  Robolectric's `ConnectivityManager`. Let tests run the application scope on a test dispatcher.

## Decisions needing review

- Built-in Tailscale: "Add a profile for each exit node" only adds nodes Tailscale places
  (usually Mullvad add-on nodes, rarely friends'); a node in a city it can't match gets its
  country's biggest city. Others have their own "Add profile", named after the node. The
  sign-in warning starts 14 days ahead and only shows while a profile uses Built-in
  Tailscale. "Sign in again" asks Tailscale for a new sign-in while staying signed in.

- A Wi-Fi profile waits 30 seconds for the network with Shizuku, and three minutes for the user
  to pick it without. Going back uses the network from before, not a fixed "home" one.

- "Open apps by tapping them" (Settings, Main screen) is on by default: without auto-switch,
  tapping an app on its profile's card is how it gets opened in the right region. Off, the
  icons only show what each profile is for, and Activate still opens the first app.

- Auto-switch is now an optional setup step: apps open from their profile's card, or from a
  shortcut on phones and tablets, without Accessibility. Setup shows it under Optional.

- "Turn off when you close the app" shares the Home setting's wait. A force stop turns the
  profile off at once. Going Home or into an app without a profile turns it off after the
  wait, so a sign-in page or quick hop doesn't end it.
  Without auto-switch, only a launcher that says when its Home is showing (Tellypad) starts
  that wait; not yet tried on a real TV.

- Shizuku stays optional (the maintainer can't use it), so the "let Tellyport grant
  itself WRITE_SECURE_SETTINGS through Shizuku" idea was dropped.
- "Set location now" went with the Cities screen: setting a location takes a profile. Location
  only, without a VPN, isn't possible any more.
- "Open apps by tapping them" sits with the top bar's details under Settings, Main screen, and
  Reset profiles under Phone and backup.
- The Apps page has no Edit profile button: profiles are edited from the main screen.
- Which country an app is suggested for: Paramount+, Hulu, YouTube TV, Tubi, Disney+ and HBO Max
  for the US, and Prime Video for the US and UK, though some work in more countries. Tubi also
  joins the built-in New York profile, for new installs and Reset profiles only. Germany,
  Austria, Switzerland, France, Croatia, Hungary, Belgium, the Netherlands and Luxembourg have
  their broadcasters' apps, and so does Canada. Canal+ is suggested for France only.

- The main screen lost its tagline and the Open Tailscale button (Tailscale opens from
  Settings); New profile sits beside the Profiles heading.
