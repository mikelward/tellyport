# Share your internet connection with a friend or relative

Someone you know uses Tellyport to watch streaming services from other countries. You can help
by letting their TV use your home internet connection. It's free, and you can switch it off at
any time.

**[Set up sharing](set-up-sharing.md)** shows just the steps for what you have at home. This page is
the full guide.

<!-- set-up-sharing.md takes its steps from this page by heading: keep them the same in both. -->

## Before you start

- **Only do this for someone you trust.** What they do online appears to come from your
  address, so any complaint would come to you.
- **Agree what it's for:** official streaming apps, with their own accounts. No pirated streams
  or torrents.
- **Check your internet plan.** Your provider may not allow sharing. Streaming uses your
  upload speed (about 10 Mbps for HD, 25 Mbps for 4K) and counts toward any data limit.

## Pick a way to share

| You have | Use |
|---|---|
| A router with a WireGuard **server**, such as UniFi or GL.iNet, and a [public IP address](#do-you-have-a-public-ip-address) | [Your router](#share-from-your-router-wireguard) |
| A device that's always on at home: a home server, Raspberry Pi, PC, Mac or Apple TV | [Tailscale](#share-from-an-always-on-device-tailscale) |

### Do you have a public IP address?

Many internet providers now make customers share one, which is called CGNAT. A router's WireGuard
server doesn't work with that, but Tailscale does. To check:

1. On your home Wi-Fi, with any VPN turned off, open
   [ipv4.icanhazip.com](https://ipv4.icanhazip.com). It shows just your public address.
2. In your router's admin page or app, find its internet address, often called **WAN IP**.
3. Compare them:
   - **The same:** you have a public IP address, so you can use your router.
   - **Different, and the router's starts with 100.64 to 100.127:** you have CGNAT. Use Tailscale,
     or ask your provider for a public IP address. Some charge for it.
   - **Different, and the router's starts with 192.168, 10, or 172.16 to 172.31:** your router is
     probably plugged into another one, such as your provider's, so your friend couldn't reach it.
     Use Tailscale.
   - **Different in any other way:** use Tailscale.

An Android phone or Google TV isn't a good choice for sharing: Android stops apps running in
the background, so the connection drops.

### Nothing suitable at home?

A small device plugged into your router with a network cable works well. Rough US prices in
December 2026, before postage:

| Device | About | Good for |
|---|---|---|
| Raspberry Pi 4 (1 GB) with power supply, case and memory card | $60 | **Best choice.** Tailscale, HD and 4K. Often out of stock. |
| Used mini PC or thin client that runs Linux | $30-60 | Tailscale, HD and 4K. Bigger, and uses more power. |
| GL.iNet Mango 2 (GL-MG1300) | $40-50 | WireGuard only, as your main router with a public IP address. One owner got [just 6-8 Mbps with Tailscale](https://forum.gl-inet.com/t/mango-2-gl-mg1300-discussion-thread/72244), too slow for reliable HD. |
| GL.iNet Beryl AX (GL-MT3000) | $85-100 | WireGuard, or Tailscale on firmware 4.9 or later. |

Avoid the GL.iNet Opal (GL-SFT1200), the older Beryl (GL-MT1300) and the first Mango for
Tailscale: they can't share a connection with it, or are too slow.

## Share from your router (WireGuard)

Set up the server on your router, then [send your friend a file](#send-your-friend-a-file). Menu
names vary a little between versions. Other routers work the same way: add a WireGuard server,
and block it from your home network.

### UniFi

You need a UniFi gateway (Dream Machine, Dream Router or Cloud Gateway) with UniFi Network 9 or
later. UniFi Wi-Fi access points alone can't do this.

1. In UniFi Network, open **Settings → VPN → VPN Server** and create a **WireGuard** server.
2. If your internet address changes from time to time, set up dynamic DNS first. Then turn on
   **Use Alternate Address for Clients** and enter your dynamic DNS name.
3. **Keep your home network private.** VPN users can usually reach all of it until you block
   them. In **Settings → Policy Engine**, add two firewall policies, above any that allow the
   same traffic:
   - Block from **VPN** to **Internal**, for everything. If you've made other zones, block those
     too, but not **External**, which is the internet.
   - Block from **VPN** to **Gateway**, for TCP ports 22, 80 and 443, which are the router's own
     sign-in pages. Don't block all of **Gateway**: the VPN may need it to look up websites.

   These apply to everyone who uses your VPN. If you use it yourself to reach home, limit the
   policies to your friend's VPN address.

### GL.iNet

This works best when the GL.iNet is your main router. If it's plugged into another router, your
friend may be able to reach devices on that one, and you'd also have to forward the WireGuard
port to the GL.iNet. In that case, use Tailscale on another device instead.

1. In the router's admin page, open **VPN → WireGuard Server** and start the server.
2. If your internet address changes from time to time, turn on
   **Applications → Dynamic DNS**, and use that name when you export your friend's file.
3. **Keep your home network private.** In the server's **Options**, make sure **Allow Remote
   Access the LAN Subnet** is off. On older versions it's called **Remote Access LAN**, under the
   gear in **VPN → VPN Dashboard**.
4. Use a strong admin password: your friend may still be able to open the router's sign-in page.

### Send your friend a file

1. Add a client (GL.iNet calls it a profile or user) to the WireGuard server for each of your
   friend's TVs, download its configuration file, and apply the changes.
   Name each client and its file after your country and city, such as `us-boston-1` and
   `us-boston-2`, so Tellyport knows where they are.
2. Before sending a file, test it: import it into the WireGuard app on your phone, turn off
   Wi-Fi, and connect. Websites should open; other home devices shouldn't. Then delete it from
   your phone.
3. Send the file in an encrypted chat, such as Signal or WhatsApp. Anyone who has it can use
   your connection.

Your friend adds the file in Tellyport under **Settings → Phone and backup → Send from phone**.

**To stop sharing,** delete the client from the WireGuard server.

## Share from an always-on device (Tailscale)

[Tailscale](https://tailscale.com) is a private network that's free for personal use. It works
without a public IP address or any changes to your router.

Your friend can't reach the rest of your home network this way, but may be able to reach the
device you share, such as its shared folders or remote login. Make sure those need a strong
password, or turn them off.

1. Install Tailscale on the device and sign in with your own account (Google, Apple, Microsoft
   or GitHub).
2. Set the device to share its connection:
   - **Apple TV:** in the Tailscale app, open **Exit Node** and choose **Run as Exit Node**.
   - **Windows or Mac:** in Tailscale's menu, open **Exit nodes** and choose **Run exit node**.
   - **Linux or Raspberry Pi:**
     [turn on IP forwarding](https://tailscale.com/docs/features/exit-nodes?tab=linux), then run
     `sudo tailscale set --advertise-exit-node`.
3. Keep it reachable:
   - **Apple TV:** make it a home hub, so it answers while asleep. Use tvOS 18 or later, sign in
     to iCloud under **Settings → Users and Accounts**, then choose a room under
     **Settings → AirPlay and HomeKit**.
   - **Computers:** turn off sleep. On Windows, also turn on
     [**Run unattended**](https://tailscale.com/docs/how-to/run-unattended) in Tailscale's
     preferences.
4. On a phone or computer, open the
   [Tailscale admin console](https://login.tailscale.com/admin/machines). In the device's **⋯**
   menu:
   - Choose **Edit route settings** (some versions say **Set up exit node** or **Edit exit
     node**) and allow it as an exit node.
   - Choose **Disable key expiry**. Otherwise it stops working after about six months, until you
     sign in again.
   - Choose **Share…**, turn on **Allow use as an exit node**, and send your friend the link.

Your friend's Tellyport lists the device once they accept the link. If it's off, Tellyport tells
them it's offline.

**To stop sharing,** remove your friend from the device's **Share…** settings, or turn off the
exit node on the device.
