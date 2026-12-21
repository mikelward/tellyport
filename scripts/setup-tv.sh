#!/usr/bin/env bash
# Sets up Tellyport on a TV from a computer, in one go, over adb.
#
# Usage: scripts/setup-tv.sh <tv-address[:port]> [wireguard.conf ...]
#
# Turn on Developer options and network (or Wireless) debugging on the TV first, and install
# Tellyport. The script connects to the TV, finds the installed Tellyport build, and grants
# what its Setup checklist asks for: mock location, location, notifications, auto-switch
# (Tellyport's Accessibility service) and WRITE_SECURE_SETTINGS. Any WireGuard .conf files
# given are copied to the TV's Download folder for WG Tunnel to import.
#
# Runs on Linux and macOS with bash 3.2+ and adb on PATH.

set -u

SERVICE_CLASS="tv.tellyport.accessibility.AppLaunchAccessibilityService"
DOWNLOAD_DIR="/sdcard/Download/"

say() { printf '%s\n' "$*"; }
fail() { printf 'setup-tv: %s\n' "$*" >&2; exit 1; }

if [ $# -lt 1 ] || [ "$1" = "-h" ] || [ "$1" = "--help" ]; then
    say "Usage: $0 <tv-address[:port]> [wireguard.conf ...]"
    [ $# -lt 1 ] && exit 2
    exit 0
fi

target=$1
shift
case "$target" in
    *:*) ;;
    *) target="$target:5555" ;;
esac

for conf in "$@"; do
    [ -f "$conf" ] || fail "no such file: $conf"
done

command -v adb >/dev/null 2>&1 || fail "adb isn't installed or isn't on PATH"

adb_shell() { adb -s "$target" shell "$@"; }

say "Connecting to $target..."
connect_out=$(adb connect "$target" 2>&1)
case "$connect_out" in
    *"connected to"*) ;;
    *) fail "couldn't connect to $target: $connect_out" ;;
esac

packages=$(adb_shell pm list packages tv.tellyport 2>&1) || fail "couldn't list packages: $packages"
pkg=""
for candidate in tv.tellyport tv.tellyport.debug; do
    if printf '%s\n' "$packages" | tr -d '\r' | grep -qx "package:$candidate"; then
        pkg=$candidate
        break
    fi
done
[ -n "$pkg" ] || fail "Tellyport isn't installed on $target (looked for tv.tellyport and tv.tellyport.debug)"
say "Found $pkg."

done_steps=()
skipped_steps=()

run_step() {
    # run_step <label> <command...>: runs it on the TV, stops the script if it fails.
    local label=$1
    shift
    say "- $label"
    local out
    if ! out=$(adb_shell "$@" 2>&1); then
        fail "$label failed: $out"
    fi
    case "$out" in
        *Exception*|*"Error:"*|*"error:"*) fail "$label failed: $out" ;;
    esac
    done_steps+=("$label")
}

run_step "Allow mock location" appops set "$pkg" android:mock_location allow
run_step "Allow location" pm grant "$pkg" android.permission.ACCESS_FINE_LOCATION

say "- Allow notifications"
sdk=$(adb_shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r[:space:]')
if [ -n "$sdk" ] && [ "$sdk" -lt 33 ] 2>/dev/null; then
    say "  Not needed before Android 13 (this TV is API $sdk)."
    skipped_steps+=("Allow notifications (not needed before Android 13)")
elif out=$(adb_shell pm grant "$pkg" android.permission.POST_NOTIFICATIONS 2>&1) &&
    ! printf '%s' "$out" | grep -q "Exception"; then
    done_steps+=("Allow notifications")
else
    say "  Couldn't grant it ($out); allow it in Tellyport's Setup instead."
    skipped_steps+=("Allow notifications (allow it in Setup)")
fi

say "- Turn on auto-switch"
component="$pkg/$SERVICE_CLASS"
existing=$(adb_shell settings get secure enabled_accessibility_services 2>/dev/null | tr -d '\r')
case "$existing" in
    ""|null) services=$component ;;
    *)
        if printf '%s\n' "$existing" | tr ':' '\n' | grep -qx "$component"; then
            services=$existing
        else
            services="$existing:$component"
        fi
        ;;
esac
out=$(adb_shell settings put secure enabled_accessibility_services "$services" 2>&1) ||
    fail "Turn on auto-switch failed: $out"
out=$(adb_shell settings put secure accessibility_enabled 1 2>&1) ||
    fail "Turn on auto-switch failed: $out"
done_steps+=("Turn on auto-switch")

run_step "Let Tellyport restart Shizuku after a reboot" \
    pm grant "$pkg" android.permission.WRITE_SECURE_SETTINGS

for conf in "$@"; do
    say "- Copy $(basename "$conf") to the TV's Download folder"
    out=$(adb -s "$target" push "$conf" "$DOWNLOAD_DIR" 2>&1) || fail "copying $conf failed: $out"
    done_steps+=("Copied $(basename "$conf")")
done

say ""
say "Done on $target ($pkg):"
for step in "${done_steps[@]}"; do say "  ✓ $step"; done
if [ ${#skipped_steps[@]} -gt 0 ]; then
    for step in "${skipped_steps[@]}"; do say "  - $step"; done
fi
if [ $# -gt 0 ]; then
    say "In WG Tunnel, import the tunnels from the Download folder."
fi
say "Open Tellyport's Setup to finish."
