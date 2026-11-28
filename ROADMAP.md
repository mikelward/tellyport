# Tellyport Roadmap

This document tracks planned enhancements beyond the core zero-touch Google TV Streamer automation release.

## Near-Term Enhancements
- **Embedded `libtailscale` (`gomobile` `.aar`) Multi-Exit-Node Client:**
  - Phase 1 implemented: `VpnBackend.TAILSCALE_EMBEDDED`, `TellyportTailscaleVpnService`, `EmbeddedTailscaleBackend` abstraction, fast exit-node switching in `ProfileActivationCoordinator`, and sign-in/exit-node picker UI in Setup & Diagnostics and Profile Editor (unlimited built-in Tailscale profiles).
  - Phase 2 implemented: `tailscale-engine/` Go module (`tailscale.com` `ipnlocal.LocalBackend` + `wgengine` + `swappableTun` + Android socket protection), `scripts/build-tailscale-aar.sh` (`gomobile bind`) wired into GitHub Actions PR & release builds, and reflection-backed `LibtailscaleBackend` + foreground `TellyportTailscaleVpnService` TUN wiring; remaining: in-app VPN consent prompt (`VpnService.prepare`) and physical Google TV verification.
- **Native SOCKS5 / WireGuard `VpnService` Wrapper:**
  - Pair `VpnBackend.SOCKS_WRAPPER` with an embedded local `tun2socks` / WireGuard userspace tunnel for zero-external-app regional routing.
- **Per-Profile DNS & Geo-Leak Verification:**
  - Opt-out egress country verification via `api.country.is` runs after `TRANSPORT_VPN` stabilization and blocks app launch on a mismatch; DNS-leak verification remains future work.

## Household & Quality-of-Life Features
- **On-Screen Minimal TV Toast / Overlay Indicator:**
  - Display a brief non-intrusive Google TV banner (*"Tellyport → Switching to London..."*) during zero-touch interception so household members see clear progress while the app relaunches.
- **Profile Backup & Sync:**
  - JSON export/import of regional profiles and app mappings (excluding secret keys) is available in Setup & Diagnostics; LAN or QR code transfer for multi-TV households remains future work.
- **Play Store & Release Hardening:**
  - Split release signing, R8 shrinking verification with `kotlinx.serialization` and Shizuku reflection keep rules, and automated Android TV emulator instrumentation tests.
