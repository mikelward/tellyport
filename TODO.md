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
- [ ] Move UI strings into `strings.xml`.
- [x] Screenshot tests for each screen, recorded in CI.
- [x] Dashboard header: logo and name in a top bar pinned on every form factor, the status
      chips together on the next row (icons in place of "VPN:" and "Location:"), then
      Apps, Cities and Setup.
- [ ] Show a profile's apps by their icons rather than names, with a flag for the country
      as Type Launcher's country badge does, so same-named apps (Paramount+ US and UK) are
      told apart at a glance.

## Integrations and reliability

- [x] Allow longer for the VPN to connect in the first minutes after boot, and count down
      the wait on the main screen.
- [ ] Keep the TV overlay banner up, with the step it's on, for the whole of a long VPN
      wait (it currently disappears after 3.5 s), without spamming toasts where the
      overlay isn't available.
- [x] Decide what happens when `api.country.is` is down: the app still opens, unless
      "Keep the app closed if the check fails" is on (off by default).
- [ ] Spare tunnels per profile: let a profile list several WG Tunnel tunnels (say, two
      Mullvad servers in one city) and try the next when one doesn't connect or the
      egress check reports the wrong country, before launching the app.
- [x] Persistent on-device log and bug-report export via mikelward/androidlog ("Send bug
      report" in Setup, or "Download a bug report" on the phone page).
- [x] Move profiles between TVs without the clipboard: Setup's "Send from phone" page
      (a phone scans the TV's code and sends a backup, key or configs).

## Later

- [ ] Physical Google TV verification of Built-in Tailscale.
- [ ] Native SOCKS5 / WireGuard `VpnService` for `SOCKS_WRAPPER` (embedded `tun2socks` or
      userspace WireGuard), so no external VPN app is needed.
- [ ] DNS-leak verification alongside the exit-country check.
- [ ] Release hardening: split release signing, verify R8 keep rules for
      `kotlinx.serialization`, Shizuku and the gomobile AAR, and Android TV emulator
      instrumentation tests.

## Code

- [x] Split `AppConfiguratorScreen.kt` and `ProfileActivationCoordinator.kt`.
- [ ] Unit tests occasionally fail with `UncaughtExceptionsBeforeTest`: `TellyportApplication`'s
  cold-start check reads the network on `Dispatchers.Default` while a later test uses
  Robolectric's `ConnectivityManager`. Let tests run the application scope on a test dispatcher.

## Decisions needing review

- Auto-switch is now an optional setup step: apps open from their profile's card, or from a
  shortcut on phones and tablets, without Accessibility. Setup shows it under Optional.

- "Turn off when you close the app" shares the Home setting's wait. A force stop turns the
  profile off at once. Going Home or into an app without a profile turns it off after the
  wait, so a sign-in page or quick hop doesn't end it.

- Shizuku stays optional (the maintainer can't use it), so the "let Tellyport grant
  itself WRITE_SECURE_SETTINGS through Shizuku" idea was dropped.
- The main screen lost its tagline and the Open Tailscale button (Tailscale opens from
  Setup); New profile sits beside the Profiles heading.
