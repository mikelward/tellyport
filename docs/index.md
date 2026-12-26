---
title: Watch TV anywhere
---

# Watch TV anywhere

Tellyport is an app for Google TV and Android TV that lets you use streaming apps from different
countries on one TV. Open an app, and Tellyport first connects to the right country for it.

![Tellyport's main screen on a TV, with New York, London and Sydney profiles. London is on.](images/main-screen.png)

## How it works

1. **Make a profile for each place,** such as London or New York, and choose the apps that go with it.
2. **Open an app** from your TV's home screen, or from Tellyport.
3. **Tellyport does the rest:** it connects the VPN, sets the TV's location, checks that the
   connection comes out in the right country, and opens the app.

![Tellyport switching to London: connecting, setting the location, checking the country, then opening the app.](images/switching.png)

If the connection turns out to be in the wrong country, Tellyport tells you and doesn't open the app.

## Ways to connect

- **A friend's or relative's home internet,** through Tailscale or their router's WireGuard server.
  This works best, because streaming services often block commercial VPNs.
- **Mullvad or NordVPN,** with your own account.
- **Any VPN that gives you WireGuard files,** such as Proton VPN.
- **A Wi-Fi network** that already comes out in another country, such as a travel router's.

![Editing a profile: its place, VPN and apps.](images/profile.png)

## Did a friend send you here?

They'd like to watch TV through your home internet connection.
**[Set up sharing](set-up-sharing.md)** gives you the steps for what you have at home, or read
[the full guide](share-an-exit-node.md).

## Good to know

- Tellyport is for official streaming apps, with your own accounts. Check that each service's terms
  allow it.
- Your profiles and VPN details stay on your device, unless you turn on sync. See the
  [privacy policy](https://github.com/mikelward/tellyport/blob/main/PRIVACY.md).
- It also runs on Android phones and tablets.
- Tellyport is still being tested, so it isn't open to everyone on Google Play yet. The code and
  setup steps are [on GitHub](https://github.com/mikelward/tellyport).
