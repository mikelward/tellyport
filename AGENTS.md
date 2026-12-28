---
trigger: always_on
alwaysApply: true
last_modified: 2026-12-28
---

# Tellyport

An Android & Android TV app (`tv.tellyport`, Kotlin, Jetpack Compose + Compose for TV, single
`:app` module) for zero-touch regional streaming automation: intercepting mapped app launches,
force-stopping cached app state via Shizuku, switching VPN + mock GPS coordinates, and
relaunching cleanly. `SPEC.md` holds the decisions, `TODO.md` the plan, `README.md` setup
and usage.

## Fleet conventions

Shared by every mikelward repo and the user-level agent config; canonical in mikelward/conf
`agents/AGENTS.md`. A repo's Project section overrides it.

### This file

- **Session start**. At the start of every session, print the full absolute path of the
  `AGENTS.md` you loaded and its `last_modified` date.
- **Canonical**. AGENTS.md is canonical; `CLAUDE.md` and `GEMINI.md` point to it. Keep it
  brief, generic to all agents (noting per-agent exceptions), and under 22,000 bytes.
  Bump `last_modified` whenever you edit this file.

### Talking to the user

- **Questions**. One at a time; wait for the answer.
- **Messages**. Send one only for a question, a blocker, something to act on, or a change
  of plan. No progress reports or narrating events.
- **Claude Code**. It reliably shows only a turn's last message; put everything there.
- **Replies**. Short, key point first, ending with open PR links and any pending
  question.
- **Commands and URLs**. Give ones that work as pasted, never placeholders: find each
  value in the repo first, and ask only for those it lacks.
- **Network access**. If you want access to a host and you can't access it or a mirror,
  ask the user to allowlist the domain(s) along with the purpose.

### Git

- **Branches**. `<agent>/<topic>` off a fresh `origin/main` (fetch by refspec). Never
  commit to `main`.
- **Your branches**. Push, force-push with lease, and delete them freely. Ask before
  touching others', `main`, settings, secrets or paid services.
- **Commits**. One per logical change; fold in review fixes.
- **Subjects**. Changelog lines: imperative, the user-visible change, ≤ 70 chars. PR
  titles match.
- **Prefixes**. `docs:`, `test:`, `build:`, `refactor:` mark what users won't notice. No
  `feat:` or `fix:`.
- **After a merge**. Branch afresh.
- **Shallow clones**. Unshallow before trusting history or calculating a version code.
- **Language**. US English everywhere.

### Pull requests

- **Opening**. Open the PR unasked; update its title and body before each push.
- **Descriptions**. Scope, rationale and test plan, plus the change's privacy,
  reliability and cost impact (say "none" where there is none).
- **TODO.md**. Tick an item off in the PR that implements it, not a follow-up. Don't
  spend a CI run on trivia.
- **Watching**. PR events plus one scheduled check (events miss CI success and Codex's
  👍).
- **Auto-merge**. Enable it on PRs that target `main`; stack dependent ones.
- **Base moved**. After a merge, tell open PRs on that base whose body ends with a session
  URL.
- **Merge or close**. Answer remaining threads and stop watching.

### Reviews

- **Codex**. It reviews automatically. Fix, decline with a reason, or defer to `TODO.md`
  every comment; reply citing the commit, then resolve (use `minimizeComment` with
  `classifier: RESOLVED` for PR-level `codex-code-review-finding` issue comments).
- **Merit**. Codex over-reads rules, privacy especially: quote and decline rather than
  cripple the code. Design changes are the user's call.
- **Verdict**. 👍 is clean, 👀 is reviewing. Only the code review gates merging: its
  findings (review comments, PR comments, reviews) block it. Security reviews often
  hang; don't wait on them.
- **Hung review**. `@codex review` after five quiet minutes, again an hour later, then
  tell the user.
- **After a 👍**. Ask before unneeded changes.
- **Reports**. Give each review's findings in your next message.

### Autonomy

- **Fix proactively**. Lint, test, presubmit, CI and review failures, unasked.
- **Proactive refactors**. Repeated bugs in one area, duplicated code, or a change with
  twins elsewhere: suggest the redesigned or shared version.
- **Drive to merge**. Once the details are agreed, see the change through unattended:
  implement it, open the PR, keep it mergeable (fix CI, answer reviews, rebase when it
  conflicts or falls behind), and merge once CI is green and Codex 👍s, or let
  auto-merge.
- **Drive**. Take `TODO.md` items one at a time and drive each to merge, until done or
  stopped.
- **Autopilot**. Drive without asking, logging guesses in `TODO.md` under *Decisions
  needing review*. Still ask before anything irreversible, outside this repo, or private.
- **Red baseline**. Fix existing failures first, in their own commit.
- **Fix fully**. Fix a reported problem's cause, everywhere it occurs (every platform,
  consumer and copy), not only the case reported.
- **Pilot first**. For fleet-wide changes, land and verify one repo (CI green and Codex 👍)
  before fanning out to the rest, so review findings are fixed once instead of across every
  PR.
- **Lasting fixes**. Fix the cause in a repo. Don't propose a step that lasts only this
  session (stopping a service, a setting in this container) or a hand edit to a dotfile:
  neither persists.

### Quality

- **Tests**. Every behavior change gets one; a bug fix's fails first. Assert behavior,
  not structure. No sleeps or retries; never disable a failing check.
- **Docs**. Keep `SPEC.md` and `README.md` current.
- **CI**. Wait for it before claiming success.
- **Errors**. Never swallow one silently: every catch logs it with context (no user
  data), cleans up what the `try` acquired, and handles the case explicitly. To ignore
  one on purpose, say why in a comment and still log it at debug level.
- **Logs**. Every process logs that it started, that it ended and how, and each error,
  where that outlasts it, a logout and a reboot: the journal, or a file under
  `~/.local/state`. Never only `/tmp`, a runtime directory or `/dev/null`.
- **Cost**. State the cost and reliability of new dependencies or services up front.
- **Privacy**. No user data (personal paths, hostnames, tokens, keys, private remotes)
  leaves this machine; use placeholders.
- **Portability**. Flag anything that won't run on Linux and macOS.
- **UI text**. Words a person would say, as few as do the job. Say what a setting does;
  leave out what works by default, what the screen already shows, and how it works.
- **Terminology**. Standard domain terms, never coined ones: "Text console layout is
  Dvorak", not "The text consoles type Dvorak"; "dimming inactive windows", not "the dim".

## Project

### Principles, in order

1. Never launch a mapped streaming app on the wrong region or with stale mock coordinates.
2. Never fail silently: show a clear toast or dashboard warning when VPN, mock location, or
   Shizuku cannot complete a switch.
3. Never lose the user's profiles, VPN sign-ins and configs, or app mappings across upgrades
   or restarts.
4. Keep household TV operation zero-touch, including automatic post-reboot recovery.
5. Keep every screen D-Pad-first on Google TV while remaining usable on phones and tablets.

### Rules

- **VPN reconciliation**. Never rely on `NetworkCapabilities.getOwnerUid()` (redacted on
  Android 14 for external VPNs). Reconcile live `TRANSPORT_VPN` state with `LinkProperties`
  (`100.64.0.0/10` / `100.100.100.100` for Tailscale) and `networkHandle`-verified persisted
  sessions in DataStore.
- **Single-Tailscale constraint**. At most one profile across the repository may use
  `VpnBackend.TAILSCALE`; enforce in both `ProfileRepository` and `ProfileEditorScreen`.
- **Single-profile app ownership**. Each package maps to at most one `RegionalProfile`.
- **Privileged force-stop**. Use the Shizuku `ForceStopUserService` (AIDL) with strict
  package-name validation, avoiding Android 12+ hidden-API client reflection, with
  `ActivityManager.killBackgroundProcesses` + `FLAG_ACTIVITY_CLEAR_TASK` fallback.
- **Privacy**. Profiles, WireGuard configs, the Mullvad
  account number and private key, installed app lists, and mock coordinates stay on-device by
  default (offline 1M+ city catalog is bundled in the APK). The only outbound requests are the
  opt-out VPN exit-country check (`https://api.country.is/`, falling back to
  `https://ifconfig.co/json` then `https://1.1.1.1/cdn-cgi/trace`, and asking that or `https://[2606:4700:4700::1111]/cdn-cgi/trace`
  for the other of IPv4 and IPv6; logs no successful request),
  the daily static IP reputation/streaming list downloads (`https://raw.githubusercontent.com/stamparm/ipsum/...`
  and `https://raw.githubusercontent.com/X4BNet/lists_vpn/...`, cached 24h when the exit check is on;
  no exit IP is sent), optional `https://api.ipapi.is/` lookups only when the user enters a personal
  API key under **Settings → Country check** (sends the current public IP — VPN exit, or direct/home
  connection when no VPN is on — and the key in `Authorization: Bearer`; the key stays on-device and
  is never logged, synced, or backed up), strictly on-demand speed tests against
  `https://speed.cloudflare.com/` when the user starts one on **Connection details** (sends no
  profile data, keys, or device identifiers), the
  opt-out app update check (`https://api.github.com/repos/mikelward/tellyport/releases`,
  sends no profile data, keys, or device identifiers), once the user signs in to Mullvad,
  `https://api.mullvad.net/` (the account number and the device's public key to sign in, the
  server list, and removing the device on sign-out), once the user signs in to NordVPN,
  `https://api.nordvpn.com/` (the Access Token to fetch the NordLynx private key and any active
  Dedicated IP server IDs on sign-in, and the public WireGuard server list plus assigned Dedicated
  IP server lookups; the token is discarded and the private key and server IDs leave the
  device only with **Sync VPN sign-ins** on), and in builds configured with
  `app/google-services.json`, optional Firebase Auth + Cloud Firestore sync when signed in to
  Google (`users/{uid}/settings/tellyport` for secret-free profiles/preferences — including a
  profile's chosen NordVPN Dedicated IP server hostname and public Mullvad/NordVPN server ratings —
  and the Friends list (names, places, notes, and how their connections last did) by default,
  and `users/{uid}/settings/tellyport_secrets` for imported WireGuard configs, WireGuard server
  ratings, the NordVPN private key and assigned server IDs, and the Mullvad account number only
  when the account said yes to **Sync VPN sign-ins**; per-device Mullvad private keys and
  Tailscale keys never leave the device). Anything else leaving the
  device is a product decision.
- **Build**. `./gradlew test`, `./gradlew lint`, and `./gradlew assembleRelease`;
  `.claude/hooks/session-start.sh` sets up the SDK. Real VPN switching, Shizuku binding,
  Accessibility interception, and mock GPS require a real Android TV device: say what you
  couldn't verify.
- **What's new**. Title every commit and PR like a changelog line: an imperative verb, then
  the feature in the user's words, sentence case, ≤ ~70 chars, e.g. `Fix …`, `Improve …`,
  `Add …`, an optional parenthetical for how (scenario, mechanism, symbols: the body). Each
  subject ships in the GitHub prerelease and Play "What's new"
  (`docs/play-store-internal-track.md`) as a `• ` bullet, oldest first (repeats once).
- **Prefixes**. Prefix a subject with no user-visible effect, overriding the fleet's list:
  `ci:`, `docs:`, `internal:`, `refactor:`, `test:`/`tests:`. Never `build:`: CI doesn't
  filter it, so it ships. A shipped dependency is bare (a test/build-only bump you write
  keeps its prefix). Commits touching only `.md` or root dot-paths never ship a bullet;
  prefix them anyway.
- **500 characters**. Play caps "What's new" there (plus a 50-distinct-subject cap), so
  squash supporting commits. The range base is the last run that published — don't
  hand-re-push notes.
- **After a merge**. Report the versionCode (`git rev-list --count origin/main` after an
  unshallowed refspec fetch): `Need versionCode 72 (b81c23d) or higher to test PR #52's
  fix`.
- **Release notes since N**. Up to five `• ` bullets worded as titles in one code block,
  for commits N+1..`origin/main` (fetched and unshallowed; offline, only from a complete
  local `main`, saying it may be behind). One per feature (a reworked one by its final
  state; read bodies where unclear), ranked by what the user risks without it: broken or
  wrong first, polish last. Skip prefixed/docs/CI commits, dependency bumps unless nothing
  else changed (then one bullet: libraries were updated) and anything the range undid;
  range above, omissions below.
- **UI**. 4dp grid, short copy, standard Material icons, visible D-Pad focus rings.
- **Shared script**. `scripts/publish-github-release.sh` is identical across the Android
  apps: change them all.
