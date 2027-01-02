# Tellyport spec

What Tellyport does and why. `README.md` covers setup and usage; `TODO.md` the open work.

## Product

Someone in the household opens a mapped streaming app from the Google TV home screen.
Tellyport shows an overlay banner with the current step while switching (falling back to a
single toast if the overlay isn't available), closes the app, switches the VPN and the mock
location to that app's regional profile, checks the VPN's exit country, and reopens the app.
Nobody has to open Tellyport to watch.

## Decisions

- **Zero-touch first.** Everything after setup happens without opening Tellyport, including
  after a reboot. Setup is a one-time job for whoever owns the TV.
- **Sign in and sync before VPN setup** (maintainer, 2026-12-28). On a fresh device in builds
  configured with `app/google-services.json`, both the main screen and **Settings → Setup**
  offer **Sign in with Google** (or **Set up without syncing**) before showing **Which VPN do
  you use?**, **Allow VPN**, or **Set up a VPN**. That pulls synced profiles before local
  first-run choices can overwrite them, skips **Allow VPN** and **Set up a VPN** when synced
  profiles don't need them, and offers one-tap **Sync VPN sign-ins** when synced WireGuard,
  Mullvad, or NordVPN profiles still lack local configs or credentials.
- **Allow VPN is its own setup step.** Android's one-time VPN permission sits in Setup before
  configuring VPN providers and profiles, rather than repeated inside each provider card
  (maintainer, 2026-12-25). Profiles that only use Wi-Fi, an external VPN app, or no VPN don't
  require it.
- **D-Pad first.** Every screen works with a remote alone on Google TV, and stays usable by
  touch on phones and tablets. Every button, chip and row answers a tap, a mouse click, a
  keyboard's Enter or Space, a game controller's A button and TalkBack, not only a D-Pad:
  Compose for TV's own buttons and surfaces take no touch, so Tellyport uses its own. On a
  phone's width, rows and panels stack rather than squeeze their text.
- **Never launch on the wrong region.** If the VPN doesn't connect, the exit country doesn't
  match, or the mock location never produces a fix, the app isn't reopened and the banner
  says why. If the exit-country check can't be reached the app stays closed by default
  (**Keep the app closed if the check fails**, on by default now that three independent
  fallback endpoints are checked; maintainer, 2026-12-26). Turning it off lets the app open
  when all check endpoints are down. Under **Settings → Turning on**,
  **Close other countries' apps when switching** (off by default) stops installed apps mapped to
  other countries before switching to a profile (or falling back to the local connection in the
  target country), so background streaming apps don't keep running on an incompatible country's
  network (maintainer, 2026-12-25). **Request location after connecting** (on by default,
  maintainer, 2026-12-28) asks Android's `LocationManager` for a single bounded location fix after
  connecting and before opening the app, prompting Android's automatic time-zone detection to
  update the system time zone before providers read it. **Set time zone with Shizuku** (off by
  default, maintainer, 2026-12-28) sets the device's system time zone to match the profile's
  region via Shizuku's privileged shell process before opening the app, saving the original time
  zone in DataStore and restoring it when the profile turns off or returns to the local connection.
- **Skip in same country.** Under Settings → Turning on, **Skip in same country** (on by
  default, shown while the country check is on) lets a mapped app open on the local connection
  without starting its profile's VPN or mock location when the direct connection is already in
  that profile's country (maintainer, 2026-12-25). If another region's VPN or mock location is
  active, Tellyport turns it off first. The direct connection's country is cached per network
  handle and cleared when the network changes; if the lookup can't be reached, Tellyport falls
  back to connecting the VPN. This also opens the apps of a profile that has no VPN chosen yet;
  Tellyport asks for one only when the connection is somewhere else. Manually pressing **Activate** on a profile card still connects
  that profile's VPN and mock location.
- **Never open over another app.** If the user goes Home and opens an app that needs no
  switch while one is running, the switch finishes but the earlier app isn't opened.
- **Shizuku is optional.** It gives a cleaner force-stop, but not every TV can run it.
  Everything works without it: force-stop falls back to closing background processes.
- **Wireless Debugging only to start Shizuku.** After a reboot Tellyport turns Wireless
  Debugging on only when Shizuku is installed and not running, and turns it back off once
  Shizuku is up or has had a minute to start. A Wireless Debugging setting the user turned
  on themselves is left alone.
- **New version.** The main screen shows a banner, and Settings a dot. Dismissing the banner
  leaves the dot, so the update isn't forgotten (maintainer, 2026-12-25).
- **What leaves the device.** Only the opt-out exit-country check to `api.country.is` (falling
  back to `ifconfig.co/json` then `1.1.1.1/cdn-cgi/trace` when blocked by DNS filters or
  rate-limited; maintainer, 2026-12-25), plus the same Cloudflare page over the other of IPv4
  (`1.1.1.1`) and IPv6 (`2606:4700:4700::1111`) when the connection may have both (maintainer, 2026-12-26), the
  opt-out app update check to `api.github.com/repos/mikelward/tellyport/releases` (can be
  turned off under Settings → About), optional `api.ipapi.is` IP lookups only when the user saves
  a personal API key under Settings → Turning on (sending the current public IP — VPN exit, or
  direct/home connection when no VPN is on — with `Authorization: Bearer`), strictly on-demand
  speed tests to `speed.cloudflare.com` when the user presses **Run speed test** on **Connection
  details**, a bug report when the
  user chooses to send one, and,
  once the user signs in to Mullvad, requests to `api.mullvad.net` (maintainer, 2026-12-24):
  the account number with this device's public WireGuard key to sign in, Mullvad's server
  list (at most once a day), and removing the device on sign-out. Apart from that sign-in,
  none carry profile data, keys, app lists, coordinates, or device identifiers; those stay on
  the device. A launcher the user allows reads which apps have a profile, on the device. Anything else leaving it is a product decision.
- **The bar shows where the VPN comes out.** The exit-country check asks `api.country.is`
  (falling back to `ifconfig.co/json` for full details, or `1.1.1.1/cdn-cgi/trace` for country
  and IP alone) for the public IP it sees, with its approximate place (city, postcode and rough
  coordinates) and its network provider, in the same request. The city shown is the metro area: the nearest
  city in the built-in list, in the same country, within 60 km of those coordinates, else the
  lookup's own name. IP geolocation rarely gets the suburb right (a North London line shows as
  Kensington), so the bar says `London W8`, not `Kensington W8`; the postcode is the finer
  detail (maintainer, 2026-12-24). The bar at the top shows them while that VPN is on, in two lines: the
  tunnel's name and the IP (`us-nyc-wg-806 203.0.113.5`), then the place and the provider
  without its company type (`New York 10118 tzulo`, not `tzulo, inc.`), so a server a stream
  blocks can be named (maintainer, 2026-12-23). Settings' Main screen page picks which of the
  name, IP, suburb, city, postcode, country, provider, reputation and streaming indicators it shows;
  all but suburb and country by default (`Kensington London W8 United Kingdom` with both on). They're kept on the device, never logged or put
  in a bug report or backup. With the check off, there's nothing to show. The city is often only where the VPN's
  data center is. VPN configs that carry most of IPv4, whether as `0.0.0.0/0` or in pieces
  (WireGuard or Built-in Tailscale), also route `::/0` into the tunnel so IPv6 never leaks out the home Wi-Fi, and egress checks send
  `Connection: close` so keep-alive sockets are never reused across VPN switches.
- **IPv6 is off in Tellyport's own WireGuard VPNs** (maintainer, 2026-12-26), Mullvad and NordVPN
  included, unless **Settings → VPN accounts → Use IPv6** is on. Apps can use either address, a provider's
  IPv6 one can be in another country or on a blocklist, and there's no reputation list for IPv6, so
  with IPv4 alone the checks cover the address apps really use. The tunnel then has no IPv6
  address or DNS server. A config with one peer and `0.0.0.0/0` has no IPv6 routes either, so Android
  refuses IPv6 at once; others keep `::/0`, so IPv6 still never goes out over the home Wi-Fi. A config
  with only IPv6 addresses or DNS servers is left as it is. Changes apply the next time a profile
  connects. Tailscale is unchanged: its IPv6 is up to the exit node.
- **Both addresses are checked when there are two.** The bar shows both, IPv4 first. If either is
  in the wrong country, the app isn't opened; the reputation is the IPv4 address's, and the worse
  streaming signal counts. A home
  connection in two countries counts as neither, so it's never used in place of the VPN. If the other address can't be looked up, it's left out. Every Tailscale
  exit node is asked over IPv6, since the tunnel looks the same whether or not the node has it; one
  without can add up to 3 seconds to the check.
- **On-device DNS-leak check** (maintainer, 2026-12-26). Alongside the exit-country check,
  Tellyport inspects the VPN and underlying network `LinkProperties` locally (no outbound requests)
  and warns if the VPN has no DNS servers configured, lists an unrouted private/LAN DNS server
  shared with the home network (private DNS covered by a VPN route, such as a friend's router behind
  `0.0.0.0/0`, is not flagged), or Android strict Private DNS (a custom DoT hostname) is active
  (shown at most once per session so intentional Private DNS users aren't nagged on every switch).
  Public anycast DNS (e.g. `1.1.1.1`) and opportunistic Private DNS are not flagged.
- **Local IP reputation & streaming signals** (maintainer, 2026-12-26). When the exit-country check
  is on, Tellyport classifies the exit IP locally against daily open-source lists cached for 24 hours
  from `raw.githubusercontent.com`: `stamparm/ipsum` (Unlicense; levels 2 and 3 → yellow/red
  **Reputation**, IPv4-only) and `X4BNet/lists_vpn` (MIT; upstream IPLocate CC BY-SA 4.0;
  `output/vpn/` → red, `output/datacenter/` → yellow **Streaming**). Streaming services block data centers, and the lists
  miss some, so green takes proof: an unlisted address is green only when its network is a home or
  mobile provider's, yellow on any other network, and not shown when the check didn't learn the
  network (maintainer, 2026-12-26). The providers are a list in the app, from `ipverse/as-metadata`
  (CC0) with a few corrections. The bar at the top shows tinted
  icon + label indicators (green checkmark, yellow triangle, red no-entry sign) under the location
  line, and the foreground notification appends the matching line (`✅ Reputation   ⛔ Streaming`).
  Under **Settings → Turning on**, users can choose which levels automatically skip to the next
  spare server (`Off`, `Red`, `Yellow or red`): both **Skip servers with poor reputation** and
  **Skip servers flagged for streaming** default to `Red` (capped at 2 skips so launches stay
  bounded). If every server it can try is flagged, Tellyport disconnects, doesn't open the app and says
  why, with **Open anyway** (maintainer, 2026-12-27): over the launcher for an app opened there,
  auto-switch included, and on the main screen. That opens the app on the first server that connects,
  and its apps keep opening while that connection lasts. A profile turned on with no app to open
  stays on, with a notice. Users who want deeper checks can
  optionally enter a personal `ipapi.is` API key (including read-only `ro_…` keys; free tier is
  1,000 requests/day) under **Settings → Turning on**. When configured, Tellyport queries
  `https://api.ipapi.is/?q=<ip>` with `Authorization: Bearer <key>` for the current public IP
  (VPN exit, or direct/home connection when no VPN is on), caches answers in memory for 10 minutes,
  preserves the "green takes proof" streaming rule (only green on a known home/mobile ASN, yellow
  on hosting/non-home ASNs), and falls back to the offline local lists when no key is set, on HTTP
  429/402 (15-minute backoff), on HTTP 401/403 (until the key changes), or on any HTTP 5xx,
  timeout, network, or parse error (60-second backoff). The key stays on-device and is never
  logged, synced, or included in backups. Selecting **Details** in the top connected/connection
  banner opens the **Connection details** screen showing the active profile/tunnel, IPv4 and IPv6
  exit addresses and countries, ASN and network provider, full reputation/streaming check
  breakdown (source, `ipapi.is` flags/scores or local-list hits), on-device DNS servers, Private
  DNS, and local DNS-leak status, with a **Refresh** action and an on-demand **Speed test**
  against `https://speed.cloudflare.com/` (ping, jitter, download, upload, and **HD** ≥ 5 Mbps /
  **4K** ≥ 25 Mbps / **8K** ≥ 50 Mbps indicators). The last speed test result per server/connection
  is saved on-device (never synced or logged) with its timestamp, shown with its relative age on
  **Connection details**, and its best resolution (`8K`, `4K`, `HD`, or `Slow`) appears next to
  Reputation and Streaming in the top bar (on by default; toggleable under **Settings → Main
  screen**).
- **A profile can take its city from where it comes out.** While a profile is on, or its
  country check has just failed with the VPN still up, its editor offers **Use where it comes
  out: London**, filling in the same metro-area city (or the lookup's own point and name, with
  no big city near) as the profile's country and location. It reuses the check's answer, so
  nothing new leaves the device, and it's hidden with the check off (maintainer, 2026-12-24).
  It suits a relative's exit node, whose exact suburb the user may not know.
- **With no VPN on, the bar shows where the connection comes out.** The same check also runs
  when Tellyport opens or comes back to the front, and when the network changes, so the user
  can compare their own connection with a profile's (maintainer, 2026-12-23). The Wi-Fi's
  name takes the tunnel's place, read on the device and never logged. An old answer is
  dropped as soon as the network changes, never shown as the current one. With the check off,
  Tellyport asks nothing.
- **The debug log says what happened, not to whom.** Tellyport keeps a log on the device
  (mikelward/androidlog) with why the last runs ended. A line never records a profile, a
  coordinate, a key, a tunnel or exit-node name, or the installed apps, and an exception is
  recorded by its type and frames without its message, which can quote any of those. So a bug
  report can carry the log as written. The report adds Setup's state as yes/no answers and counts. It goes
  out through the share sheet, or as a download from the phone page, since a TV often has no
  app to share to.
- **Send from phone stays on the home network.** The phone page is served by the TV
  itself, only while the Settings page showing its code is open, under a one-time code, and closes when that page closes or 10
  minutes after it last accepted something. It keeps running while another app opened from
  there is in front, so several things can be sent one after another. It accepts a Mullvad
  account number (the TV signs in with it), WireGuard configs and a profile backup (applied only after confirming on the TV). It
  offers a profile backup and a bug report to download, and lists the adb commands setup still
  needs, since a TV's clipboard can't reach the computer that runs them. These go only to the
  phone holding the code, on the home network: nothing goes to the internet.
- **Tellyport runs WireGuard itself.** A WireGuard profile holds one or more `.conf` configs,
  pasted in the editor, sent from the phone on TV, or uploaded directly from local `.conf`/`.zip`
  files on phones, tablets, and desktops, and Tellyport connects with the official
  WireGuard library through Android's VPN permission, with no other VPN app. Connecting tries
  the server that worked last first, then the others in order, up to three; a server counts as
  working once it answers (a WireGuard handshake within 10 seconds, allowing one WireGuard rekey
  retry if the first packet is lost before socket protection). If the exit-country check reports
  the wrong country, Tellyport likewise moves on to the next untried server (up to two skips)
  without falling back to a wrong-country server. If none answers the tunnel
  is stopped and the app isn't opened. Once a server has been checked, the profile editor shows
  its network provider (e.g. `Tzulo` or `M247`) beside its name so spare servers can be picked
  from different providers. Configs hold a private key, so they stay on the device:
  never logged, and left out of backups and bug reports.
- **Next server and per-server Good/Bad ratings are the user's to press.** A streaming app doesn't
  tell Tellyport when it blocks a server, and services block some of a provider's servers but not
  others (maintainer, 2026-12-25, 2026-12-27). So while a built-in VPN profile (WireGuard, Mullvad,
  or NordVPN) is on, the top bar and Connection details offer **Bad** (`ThumbDown`), **Good**
  (`ThumbUp`), and **Next server** (`SkipNext`, when a non-skipped spare server exists). Good
  servers are preferred first and Bad servers are skipped automatically whenever any non-Bad server
  exists in the city (falling back to Bad only if every server is marked Bad). Marking the current
  server Bad immediately switches to another server when spares exist. If none of the three it
  tries answers, it goes back to the one that was on (even if just marked Bad). Once all have had a
  turn, it starts over. Rated servers can be reviewed, changed, or cleared in the profile editor
  (filtered to that profile's backend/city) and in **Settings → VPN accounts**. Public Mullvad/NordVPN
  ratings sync with Cloud Sync (`tellyport`) and JSON backups; WireGuard ratings stay on-device
  by default, sync alongside WireGuard configs in `tellyport_secrets` when **Sync VPN configs and
  Mullvad account** is enabled, and are pruned when servers or profiles are removed.
- **Tellypad stays outside a WireGuard VPN**, Mullvad's included. Android keeps the home network
  away from apps inside a VPN that carries everything, so a phone couldn't open Tellypad's page
  for typing keys. What Tellypad itself looks up then uses the home connection; the apps it
  opens still use the VPN. Tailscale keeps it inside, where it may reach a media server.
- **A Mullvad profile is just a city.** Signing in with a Mullvad account number makes a
  WireGuard key on the TV and adds it to the account as one of its devices; the account number
  and private key are kept on the device, never logged, backed up or put in a bug report.
  A profile then picks a Mullvad city in its country (the nearest to its place by default),
  and optionally one server company, since streaming services block by provider. Connecting
  takes the working servers there from Mullvad's list, the one that worked last first, then
  those Mullvad favors in random order so that not every TV picks the same one, and falls
  back like any WireGuard profile. Signing out turns off a Mullvad profile that's on and
  removes the device from the account, so it frees one of Mullvad's five.
- **A NordVPN profile is also just a city** (maintainer, 2026-12-26). Signing in with a NordVPN
  Access Token (typed, pasted, or sent from the phone) exchanges it at
  `api.nordvpn.com/v1/users/services/credentials` for the account's NordLynx WireGuard private
  key, checks `api.nordvpn.com/v1/users/services` for any active Dedicated IP server IDs assigned
  to the account, discards the token, and downloads NordVPN's public WireGuard server list from
  `api.nordvpn.com/v1/servers` (filtered to `legacy_standard` servers with online `wireguard_udp`,
  keeping up to 15 lowest-load servers per city so other accounts' Dedicated IP and multi-hop
  servers don't crowd out standard ones, plus any Dedicated IP servers assigned to the account).
  The private key and assigned server IDs stay on the device unless **Sync VPN sign-ins** is on, and
  are never logged, backed up, or put in a bug report. A profile picks a NordVPN city in its country (nearest by default), tries the last
  working server first and then lightly loaded servers in random order, and falls back like any
  WireGuard profile — or, when the account has a Dedicated IP in that country, can select that
  Dedicated IP server directly (that chosen hostname syncs with the profile when Google sync is
  on). Signing out stops any active NordVPN tunnel and forgets the key.
- **A config from the phone ends up in a profile.** Tellyport reads the city from the config's
  name, the way VPN providers name them (`gb-lon-wg-001` is London), and adds it as a server to
  that country's WireGuard profile, or to its profile that has no VPN yet, or to a new profile
  for the city, so a zip of a provider's servers fills every profile at once. Only a config
  whose name doesn't say where waits on the TV for a tap that opens the profile editor, with
  the server filled in. Proton's configs go by the server they name (`AT#106`), since the file is
  called whatever the user typed. From the editor itself, choosing WireGuard for a profile with no servers
  shows the phone's QR code there on a TV (maintainer, 2026-12-25), and what's sent goes to the
  profile being edited, whatever country its name says.
- **Apps with the same name are told apart.** Some apps come in regional versions under one
  name (Paramount+). Tellyport names them by the country in their package, as Type Launcher
  does ("Paramount+ (UK)"), and shows the package name only when nothing else differs.
- **A service's phone and TV apps count as one.** Some services publish a separate app for TVs
  (Paramount+, Prime Video, Hulu, YouTube TV, 9Now). A profile holds both, so it works on every
  device, and each device shows and opens the one it has. Moving either on the Apps page moves both.
- **Plain screens.** Cards show the country, not coordinates; a city fills in a profile's
  country code and coordinates, which stay under a collapsed section.
- **The main screen is for switching; everything else is in Settings.** The main screen has
  profiles, New profile and a Settings button, and points to setup only while it's unfinished
  (maintainer, 2026-12-23). Settings is a grid of tiles, each showing what it's set to now and
  opening a page: Apps, Turning on, Turning off, Friends, VPN accounts, Main screen, Setup, Phone
  and backup, About. Apps shows each app under the profile it opens with; every other tile shows
  its settings or status items on compact rows with status icons (maintainer, 2026-12-29).
- **Cities belong to profiles.** A city is only chosen while creating or editing a profile
  (maintainer, 2026-12-23); there's no setting a location without one. Cities of a million or more
  are offered, and a country with none has its capital and largest city. The full-screen world city
  picker uses the same alphabetical country/city drill-down and Up-to-filter fuzzy search as the VPN
  server picker, without displaying city populations.
- **A profile starts with its VPN.** The editor puts the VPN section first and prefills the mock
  location and metro profile name from it (maintainer, 2026-12-26). Picking a Mullvad or NordVPN
  city (inline via fuzzy search, or in the full-screen **All countries** country/city drill-down
  picker where the country chosen now comes first, focus starts on the first country, and pressing Up once focuses the fuzzy filter and
  opens the keyboard) fills in the nearest metro's coordinates and name immediately from the server
  list; choosing a WireGuard config, Tailscale exit node, Wi-Fi network, or No VPN on a new profile
  automatically connects briefly, looks up where it exits via GeoIP (when exit-country checks are
  on), snaps to the nearest metro, and reverts to the previous profile without changing mock
  location (unless the VPN it turned off belonged to a profile in the wrong country: then its
  location goes off too). **Detect location** sits next to **Find city** for re-detecting anytime
  or picking a city manually. The profile name follows the metro until changed by hand, and a new
  profile still needs a city before saving.
- **A profile's country suggests its apps.** The profile editor puts the popular apps of the
  chosen country first, with Select all, so replacing New York with Boston is quick
  (maintainer, 2026-12-23). Select all leaves apps another profile has. Every installed app
  is listed too, so none needs its package name typed, and Delete is at the top.
- **No WG Tunnel.** Tellyport used to drive the WG Tunnel app by its remote-control key; it
  now runs WireGuard itself, which needs no key copied between apps and can fall back between
  servers (maintainer, 2026-12-24). Profiles that used WG Tunnel need a VPN chosen again, and
  the saved key is dropped on upgrade.
- **Mullvad comes first.** VPN choices are offered as Mullvad, Tailscale, then WireGuard
  configs: signing in to Mullvad sets up every profile with a city each, while configs need
  downloading and sending per server.
- **One VPN for every profile to start.** While no profile has a VPN, the main screen asks
  which one the owner uses and gives it to every profile, filling in the nearest Mullvad city
  or an exit node in that country. The editor then offers only real choices: no "No VPN
  yet", Built-in Tailscale only in builds that have it, and the VPNs already set up first.
- **Built-in Tailscale signs in where it's easiest.** A TV shows the sign-in page as a QR code
  for a phone; a phone or tablet opens it in its own browser once Sign in is pressed, never
  unasked. An auth key, and a phone's QR code, are under "Other ways to sign in"
  (maintainer, 2026-12-24).
- **Exit nodes become profiles in one step.** Tailscale knows the country and city of some
  exit nodes; "Add a profile for each exit node" makes one profile per city, filling in a
  profile for that country that has no VPN yet. Others get a profile each, named after the
  node, for the user to place (most friends' nodes carry no location).
- **Tellyport says what will stop a switch before it happens.** An offline exit node is marked
  on its profile's card and in the lists, and the main screen warns two weeks before
  Built-in Tailscale's sign-in expires, while a profile uses it. With no exit nodes, the VPN
  page says what to ask for, with a QR code for a guide to send the friend
  (`docs/share-an-exit-node.md`, opened on GitHub Pages from their phone; nothing leaves the TV).
  The guide also covers a router's own WireGuard server, since many friends have a UniFi gateway
  and no Apple TV (maintainer, 2026-12-26).
- **The website helps friends set up sharing** (maintainer, 2026-12-26). `docs/set-up-sharing.md`
  looks up where they are, asks what they have, checks a router's WAN IP for CGNAT, and shows only
  those steps, taken from the guide so there's one copy. No sign-in, and nothing entered is sent or
  saved. Friends send their WireGuard file or Tailscale link by email or message, so there's no
  registration (maintainer, 2026-12-26).
- **Friends tracks invitations and connections** (maintainer, 2026-12-26). **Settings → Friends**
  lists who shares their connection and who's been asked. The user types the name, place, note and
  how far the invitation is, and says which WireGuard server or Tailscale exit node is theirs: one
  profile can hold several friends' servers. From then on the status is what Tellyport saw: a server
  that answers is working; one that doesn't isn't connecting, unless this device itself has no
  internet; a Built-in Tailscale device is online or offline as Tailscale says. The Tailscale app
  picks its own exit node, so its profiles can't be linked to a friend. **Test** connects to that
  friend alone, then goes back. Tellyport can't know when a friend opens an invitation, so it doesn't
  say.
- **Friends sync with the profiles** (maintainer, 2026-12-26), under the normal Google sync rather
  than the VPN configs switch. Each friend merges on its own, by last change. How a connection did is
  kept apart from what the user typed and merges by time, so a TV noting a result never undoes an
  edit on a phone. Results are saved at most hourly unless something changed.
- **A switch shows its stages.** Connecting the VPN, setting the location, checking the
  country and opening the app, each ticked off as it finishes.
- **The remote stays where it was.** Closing the editor puts focus back on the card that was
  edited, with the list scrolled as before.
- **The status comes back.** The status chips can't take focus, so moving up to the first row of
  profiles with a remote or keyboard scrolls the main screen back to its top.
- **Backups carry no secrets.** Profile backups include profiles, app mappings and what was
  entered in Friends, never the WireGuard configs, the Mullvad sign-in or Tailscale credentials.
  Restoring puts back the backup's friends and keeps any others. On TVs they are downloaded
  and restored from the phone page; on phones, tablets, and desktops **Settings → Phone and
  backup** saves and restores them directly via Android's file picker (`tellyport-backup.json`),
  confirming before replacing existing profiles. Restoring preserves existing WireGuard configs
  for profiles whose ID matches the backup, and warns when WireGuard profiles not in the backup
  would lose their configs.
- **Cloud sync is opt-in, and asks once about VPN sign-ins** (maintainer, 2026-12-25; asked once per
  account, with NordVPN, since 2026-12-28). In builds configured with `app/google-services.json`, **Settings → Phone and
  backup** offers optional **Sign in with Google** to sync secret-free profiles, app mappings, and
  preferences across devices via Firestore (`users/{uid}/settings/tellyport`), merging per-field by
  last-modified timestamp (with cloud winning ties, `profiles` kept atomic to preserve
  single-Tailscale and single-profile app ownership, and legacy pre-per-field stores inheriting
  their whole-bundle timestamp only for non-default/non-empty fields so a second device never
  overwrites cloud profiles with defaults) while preserving local WireGuard configs when
  pulling settings. The first device
  to sync then asks **Sync VPN sign-ins too?**, starting on Yes. The answer holds for every device
  on the Google account, and the **Sync VPN sign-ins** switch changes it for all of them. It syncs
  imported WireGuard configs (merged per profile ID), the NordVPN key and Dedicated IP server IDs
  (one key serves the whole NordVPN account) and the Mullvad account number in
  `users/{uid}/settings/tellyport_secrets`. Each device registers its own Mullvad key from that
  number, since two devices sharing a key on one server cut each other off; Mullvad private keys
  and Tailscale node keys stay on-device. A permanent Mullvad registration error (such as the
  5-device limit or an invalid account number) isn't retried automatically in the background until
  the user taps **Sync now**, signs in manually, toggles **Sync VPN sign-ins**, or the synced
  account changes. The answer is two timestamps, turned on and turned off:
  the later one holds. Turning it off deletes the cloud copy, at the next sync if offline, and
  leaves each device's own sign-ins. Signing out of NordVPN or Mullvad removes it from the cloud
  but doesn't sign out other devices. Signing out of Google forgets the answer on that device.
  Whoever runs the Firebase project can read the synced keys: there's no passphrase, which each TV
  would need typed.
  When profiles still lack a WireGuard config or VPN sign-in after a sync, the page says so and
  what to do about it, rather than only "Synced".
- **Mock location is visible to apps.** Android marks injected fixes as mock
  (`Location.isMock()`), and an app that checks it ignores the spoofed position. Tellyport
  can't hide that without root.
- **A profile can use a Wi-Fi network instead of a VPN.** Some homes have a network that already
  comes out in another country, such as a travel router's (maintainer, 2026-12-23). The profile
  holds the network's name. Android lets no ordinary app change the device's Wi-Fi, so with
  Shizuku Tellyport joins it by itself, and without it opens Android's Wi-Fi list for the user to
  pick it, then carries on. Only networks saved on the device are joined, so Tellyport never
  needs or stores a Wi-Fi password. The app opens only when traffic goes over that network and
  the exit country is right; a network cable would carry the traffic instead, so Tellyport asks
  to unplug it. Turning the profile off, or finding the wrong country, goes back to the Wi-Fi from
  before; without Shizuku it says to do that. A No VPN profile also goes back first, and stays
  closed until then. A network the user moves to themselves is left alone. Network names stay on
  the device, in the profile and its backup, and are never logged.
- **A profile can leave the location alone.** Its **Set location** switch, on by default, can
  be turned off: switching to that profile then stops any mock location, so apps see the
  device's real location, and switches only the VPN. That suits an app that rejects mock
  locations, beside another profile for the same city and tunnel that sets it. Two profiles
  for the same country on the same backend and tunnel share the VPN session, so switching
  between them never drops the VPN; only the location changes. The exit country is still
  checked before the app opens, as on every launch. Switching to a real-location profile waits
  until the mock location has stopped, and keeps the app closed if it doesn't.
- **Activate opens an app.** A profile's **Open an app when you activate** setting, off
  by default, opens its app after Activate on the main screen; with more than one, Tellyport asks
  which, or **Just switch** opens none. It used to be on by default, and asking on every Activate
  got in the way, so upgrading turns it off once.
- **Opening apps from Tellyport.** Accessibility auto-switch is currently disabled
  (`AccessibilityServiceState.isSupported = false`, `AppLaunchAccessibilityService` unregistered in
  `AndroidManifest.xml`, code retained in `tv.tellyport.accessibility`) so public Google Play
  builds don't declare `BIND_ACCESSIBILITY_SERVICE`. Instead, each profile's apps are buttons on
  its card, on phones and tablets also shortcuts on Tellyport's icon (long-press it, or drag one to
  the home screen; TV home screens don't show app shortcuts), and supported launchers (Tellypad and
  Type Launcher) switch before opening mapped apps. Either one switches to the profile, then opens
  the app. An app already in the right region opens as it is; otherwise it's closed first, so it
  doesn't keep the old region. Tellyport stays in front while it switches: Android may not let it
  open the app once you've left.
- **Quick Settings tile on phones and tablets.** An optional Android Quick Settings tile uses
  Tellyport's monochrome app icon and shows whether a profile is active, with the profile's
  flag or custom emoji and name in the subtitle (Android tints tile icons to a single color,
  while the subtitle renders full-color emoji). Tapping it unlocks if needed, collapses Quick
  Settings, and opens Tellyport's main screen to choose or stop a profile (Android TV has no
  Quick Settings tile panel).
- **Launchers can switch for you.** A launcher the user allows (Android asks before granting
  its *open apps with Tellyport* permission; Type Launcher and Tellypad use it) reads which
  apps have a profile — along with each mapping's region name, country, profile ID, and icon
  (custom emoji or country flag), and which region is active now — and opens those through
  Tellyport, optionally with a specific profile ID (any profile, even one without the app, as when
  the user picks another country in Tellypad; if it's gone, whichever profile has the app is used)
  and a deep link pinned to that app, which switches and opens them as its own buttons do. A
  link to a live Channel 4 channel always starts its app afresh, as they're reported not to play
  when it's already open. So auto-switch works without Accessibility. The launcher learns only those region names, countries,
  profile IDs, and icons, and Tellyport only which mapped app (or link into it) was opened; an app
  no profile has any more just opens. The switch shows as a panel over the launcher, not as
  Tellyport's main screen: the step under way with **Cancel** (or Back), which turns the region off
  and returns to the launcher, or why the app didn't open. An app whose region is already on opens
  with no panel. The panel is Tellyport's own, rather than steps sent to each launcher, because
  Android may refuse a location service or an app's opening to an app that isn't on screen.
- **A launcher can show an app's profile choice.** `tv.tellyport.action.APP_SETTINGS`, with the
  app's package in `Intent.EXTRA_PACKAGE_NAME`, opens the Apps page at that app, and Back returns to
  the launcher (Tellypad's **Tellyport settings**). It needs no permission: it changes nothing until
  the user picks a profile there.
- **Stop means the same everywhere.** Stop in the notification turns off the VPN and the set
  location, as Stop in the app does (maintainer, 2026-12-23). The active notification and the
  switching/turn-off banners show each profile's icon and name, and the notification shows the
  same connection details as the main screen's active banner (tunnel, IP, city, postcode, provider
  per the status-bar settings) rather than raw GPS coordinates.
- **Turning off by itself.**
  - **Turn off when opening another app** (on by default, maintainer, 2026-12-27) stops the VPN
    and set location right away and shows an overlay banner (`Turned off <profile>`) when you open
    an app that isn't assigned to a profile. It leaves a VPN no profile turned on alone.
    System/utility apps (Settings, SystemUI, permission/VPN dialogs, keyboards, Google Assistant,
    the screensaver, Tellyport, Tellypad, and VPN/Shizuku utilities) don't turn it off, and nor
    does a browser or Google Play opened straight from the profile's app, to sign in or subscribe.
  - **Turn off after a while on the Home screen** (off by default) stops the VPN and the set
    location after the configured wait on Home.
  - **Turn off when you close the app** (off by default, maintainer, 2026-12-29) requires Shizuku
    (grayed out with *Install Shizuku to enable this feature* when Shizuku isn't installed, or
    *Start Shizuku in Setup to enable this feature* when installed but not ready). When enabled and
    Shizuku is ready, Tellyport watches the active profile's app processes via Shizuku's shell
    service (`pidof`) as well as `ACTION_PACKAGE_RESTARTED`, and turns the profile off once the
    running app closes (unless Tellyport stopped it itself to relaunch it). It does not start the
    Home-screen wait timer.
  - Opening Tellyport, Settings or a VPN app pauses the Home-screen wait, and so does an app with
    a profile.
  - Without auto-switch, Tellyport can't see Home or other apps directly; a launcher the user
    allowed (Tellypad) says when its Home comes up and goes, which starts and stops the same
    Home-screen wait when **Turn off after a while on the Home screen** is on (maintainer,
    2026-12-25). Going straight from one app to another isn't seen.
