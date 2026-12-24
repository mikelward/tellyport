#!/usr/bin/env python3
"""Runs scripts/setup-tv.sh against a fake `adb` on PATH.

The fake records every call and answers from a small state file, so these
assert what the script asks the TV to do: the grants for the installed
build, that it adds to the enabled Accessibility services instead of
replacing them, that WireGuard configs land in Download, and that it
stops with a clear message when Tellyport isn't installed.

Standard library only. Run it directly: python3 scripts/setup_tv_test.py
"""

import json
import os
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
SCRIPT = REPO / "scripts" / "setup-tv.sh"

FAKE_ADB = r'''#!/usr/bin/env python3
import json, os, sys
state_path = os.environ["FAKE_ADB_STATE"]
with open(state_path) as f:
    state = json.load(f)
args = sys.argv[1:]
with open(os.environ["FAKE_ADB_LOG"], "a") as log:
    log.write(json.dumps(args) + "\n")
if args[:1] == ["connect"]:
    print("connected to " + args[1] if state.get("reachable", True) else "failed to connect")
    sys.exit(0)
if args[:1] == ["-s"]:
    args = args[2:]
if args[:1] == ["push"]:
    print("1 file pushed")
    sys.exit(0)
if args[:1] != ["shell"]:
    sys.exit(1)
cmd = args[1:]
if cmd[:3] == ["pm", "list", "packages"]:
    for p in state["packages"]:
        print("package:" + p)
elif cmd[:2] == ["getprop", "ro.build.version.sdk"]:
    print(state.get("sdk", 34))
elif cmd[:4] == ["settings", "get", "secure", "enabled_accessibility_services"]:
    print(state.get("services", "null"))
elif cmd[:4] == ["settings", "put", "secure", "enabled_accessibility_services"]:
    state["services"] = cmd[4]
    with open(state_path, "w") as f:
        json.dump(state, f)
sys.exit(0)
'''


class SetupTvTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)
        adb = self.dir / "adb"
        adb.write_text(FAKE_ADB)
        adb.chmod(adb.stat().st_mode | stat.S_IEXEC)
        self.state = self.dir / "state.json"
        self.log = self.dir / "log.jsonl"

    def tearDown(self):
        self.tmp.cleanup()

    def run_script(self, state, *args):
        self.state.write_text(json.dumps(state))
        env = {
            **os.environ,
            "PATH": f"{self.dir}{os.pathsep}{os.environ['PATH']}",
            "FAKE_ADB_STATE": str(self.state),
            "FAKE_ADB_LOG": str(self.log),
        }
        result = subprocess.run(
            ["bash", str(SCRIPT), *args], env=env, capture_output=True, text=True
        )
        calls = []
        if self.log.exists():
            calls = [json.loads(line) for line in self.log.read_text().splitlines()]
        return result, calls

    def shell_calls(self, calls):
        return [c[3:] for c in calls if c[:1] == ["-s"] and c[2] == "shell"]

    def test_grants_everything_for_the_installed_build(self):
        result, calls = self.run_script({"packages": ["tv.tellyport.debug"]}, "192.0.2.10")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(calls[0], ["connect", "192.0.2.10:5555"])
        shell = self.shell_calls(calls)
        pkg = "tv.tellyport.debug"
        self.assertIn(["appops", "set", pkg, "android:mock_location", "allow"], shell)
        self.assertIn(["pm", "grant", pkg, "android.permission.ACCESS_FINE_LOCATION"], shell)
        self.assertIn(["pm", "grant", pkg, "android.permission.POST_NOTIFICATIONS"], shell)
        self.assertIn(["pm", "grant", pkg, "android.permission.WRITE_SECURE_SETTINGS"], shell)
        self.assertIn(
            ["settings", "put", "secure", "enabled_accessibility_services",
             f"{pkg}/tv.tellyport.accessibility.AppLaunchAccessibilityService"],
            shell,
        )
        self.assertIn(["settings", "put", "secure", "accessibility_enabled", "1"], shell)

    def test_prefers_the_release_build_and_keeps_a_given_port(self):
        result, calls = self.run_script(
            {"packages": ["tv.tellyport", "tv.tellyport.debug"]}, "192.0.2.10:40123"
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(calls[0], ["connect", "192.0.2.10:40123"])
        self.assertIn(
            ["appops", "set", "tv.tellyport", "android:mock_location", "allow"],
            self.shell_calls(calls),
        )

    def test_adds_to_existing_accessibility_services(self):
        other = "com.example.reader/com.example.reader.Service"
        result, _ = self.run_script(
            {"packages": ["tv.tellyport"], "services": other}, "192.0.2.10"
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        services = json.loads(self.state.read_text())["services"]
        self.assertEqual(
            services,
            f"{other}:tv.tellyport/tv.tellyport.accessibility.AppLaunchAccessibilityService",
        )

    def test_does_not_add_the_service_twice(self):
        mine = "tv.tellyport/tv.tellyport.accessibility.AppLaunchAccessibilityService"
        other = "com.example.reader/com.example.reader.Service"
        result, _ = self.run_script(
            {"packages": ["tv.tellyport"], "services": f"{other}:{mine}"}, "192.0.2.10"
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(self.state.read_text())["services"], f"{other}:{mine}")

    def test_skips_notifications_before_android_13(self):
        result, calls = self.run_script(
            {"packages": ["tv.tellyport"], "sdk": 29}, "192.0.2.10"
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        grants = [c for c in self.shell_calls(calls) if "android.permission.POST_NOTIFICATIONS" in c]
        self.assertEqual(grants, [])
        self.assertIn("Not needed before Android 13", result.stdout)

    def test_points_wireguard_configs_to_the_phone(self):
        conf = self.dir / "gb-lon-wg-001.conf"
        conf.write_text("[Interface]\n")
        result, calls = self.run_script({"packages": ["tv.tellyport"]}, "192.0.2.10", str(conf))
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Send from phone", result.stderr)
        self.assertFalse(any("push" in c for c in calls))
        self.assertFalse(any("grant" in c for c in self.shell_calls(calls)))

    def test_fails_clearly_when_tellyport_is_not_installed(self):
        result, calls = self.run_script({"packages": ["com.example.other"]}, "192.0.2.10")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Tellyport isn't installed", result.stderr)
        self.assertFalse(any("grant" in c for c in self.shell_calls(calls)))

    def test_fails_when_the_tv_cannot_be_reached(self):
        result, _ = self.run_script({"packages": [], "reachable": False}, "192.0.2.10")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("couldn't connect", result.stderr)

    def test_fails_on_a_missing_config_before_touching_the_tv(self):
        result, calls = self.run_script(
            {"packages": ["tv.tellyport"]}, "192.0.2.10", str(self.dir / "missing.conf")
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(calls, [])


if __name__ == "__main__":
    unittest.main()
