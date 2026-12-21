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

## Integrations and reliability

- [x] Allow longer for the VPN to connect in the first minutes after boot, and count down
      the wait on the main screen.
- [ ] Keep the TV overlay banner up, with the step it's on, for the whole of a long VPN
      wait (it currently disappears after 3.5 s), without spamming toasts where the
      overlay isn't available.
- [ ] Decide what happens when `api.country.is` is down: a second provider (changes what
      leaves the device) or an explicit "launch anyway?" choice. Currently every verified
      launch is skipped.
- [ ] Persistent on-device log and bug-report export via mikelward/androidlog. Blocked:
      its Android module needs minSdk 31 and Tellyport supports 28.
- [ ] Move profiles between TVs without the clipboard. A QR code doesn't work (a TV
      can't scan one); try a phone scanning the TV's code, or a LAN transfer.

## Later

- [ ] Physical Google TV verification of Built-in Tailscale.
- [ ] Native SOCKS5 / WireGuard `VpnService` for `SOCKS_WRAPPER` (embedded `tun2socks` or
      userspace WireGuard), so no external VPN app is needed.
- [ ] DNS-leak verification alongside the exit-country check.
- [ ] Release hardening: split release signing, verify R8 keep rules for
      `kotlinx.serialization`, Shizuku and the gomobile AAR, and Android TV emulator
      instrumentation tests.

## Code

- [ ] Split `AppConfiguratorScreen.kt` and `ProfileActivationCoordinator.kt`.

## Decisions needing review

- Shizuku stays optional (the maintainer can't use it), so the "let Tellyport grant
  itself WRITE_SECURE_SETTINGS through Shizuku" idea was dropped.
- The main screen lost its tagline and the Open Tailscale button (Tailscale opens from
  Setup); New profile sits beside the Profiles heading.
