# Share an exit node with a friend or relative

Someone you know uses Tellyport to watch streaming services from home while they're away.
You can help by letting their TV use your internet connection through
[Tailscale](https://tailscale.com), a free private network. They see only what your
connection looks like to the internet; they can't see your devices or files.

## What you need

A device that stays on and connected at home, such as:

- an Apple TV (best: it stays on and is easy to set up)
- a Windows, Mac or Linux computer that doesn't sleep
- a Raspberry Pi or home server

An Android phone or Google TV isn't a good choice: Android stops apps running in the
background, so the connection drops.

## Set it up

1. Install Tailscale on the device and sign in with your own account (Google, Apple,
   Microsoft or GitHub). It's free for personal use.
2. Turn on **Run as exit node** (Apple TV: in the Tailscale app; computers: in Tailscale's menu
   or settings).
3. On a phone or computer, open the [Tailscale admin console](https://login.tailscale.com/admin/machines).
   Find the device, open its **⋯** menu, choose **Edit route settings**, and turn on
   **Use as exit node**.
4. In the same **⋯** menu, choose **Share…**, then send the link to the person who asked.

That's it. Their Tellyport lists your device once they accept the link. Leave the device on;
if it's off, Tellyport tells them it's offline.

## Turning it off

Stop sharing at any time from the device's **⋯** menu in the admin console, or turn off
**Run as exit node** on the device.
