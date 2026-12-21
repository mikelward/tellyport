# TODO

One item per PR, in rough order.

## UI

- [ ] Drop the dashboard tagline and trim the header buttons (Open Tailscale App moves to
      Setup; New Profile joins the profile grid). Sentence-case the copy.
- [ ] First-run setup checklist: each step with live status and a button that fixes it,
      shown until the essentials are done. Shizuku is an optional step.
- [ ] Split Setup & Diagnostics into a plain-language Setup screen and a collapsed
      Developer info section.
- [ ] Put spacing on the 4dp grid and sizes on a typography scale.
- [ ] Move UI strings into `strings.xml`.
- [ ] Screenshot tests for each screen, recorded in CI.

## Integrations and reliability

- [ ] Allow longer for the VPN to connect on the first activation after boot, and show
      the wait in the banner instead of silently skipping the launch.
- [ ] Decide what happens when `api.country.is` is down: a second provider (changes what
      leaves the device) or an explicit "launch anyway?" choice. Currently every verified
      launch is skipped.
- [ ] Persistent on-device log and bug-report export via mikelward/androidlog.
- [ ] Transfer profiles between TVs with a QR code instead of the clipboard.

## Later

- [ ] Physical Google TV verification of Built-in Tailscale.
- [ ] Native SOCKS5 / WireGuard `VpnService` for `SOCKS_WRAPPER` (embedded `tun2socks` or
      userspace WireGuard), so no external VPN app is needed.
- [ ] DNS-leak verification alongside the exit-country check.
- [ ] Release hardening: split release signing, verify R8 keep rules for
      `kotlinx.serialization`, Shizuku and the gomobile AAR, and Android TV emulator
      instrumentation tests.

## Code

- [ ] Split `AppConfiguratorScreen.kt`, `ProfileActivationCoordinator.kt` and
      `DiagnosticsScreen.kt`.

## Decisions needing review
