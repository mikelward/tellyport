#!/usr/bin/env python3
"""Unit tests for scripts/materialize_google_services.py."""

import json
import os
import pathlib
import stat
import subprocess
import sys
import tempfile
import unittest
import zipfile

SCRIPT = pathlib.Path(__file__).resolve().parent / "materialize_google_services.py"
sys.path.insert(0, str(SCRIPT.parent))
import materialize_google_services as mgs  # noqa: E402


def make_client(package_name: str, *, web_oauth: str = "oauth_client") -> dict:
    client: dict = {
        "client_info": {
            "mobilesdk_app_id": "1:123456:android:abcdef",
            "android_client_info": {"package_name": package_name},
        },
        "oauth_client": [],
        "api_key": [{"current_key": "fake-key"}],
    }
    if web_oauth == "oauth_client":
        client["oauth_client"].append({"client_id": "123456-web.apps.googleusercontent.com", "client_type": 3})
    elif web_oauth == "appinvite":
        client["services"] = {
            "appinvite_service": {
                "other_platform_oauth_client": [
                    {"client_id": "123456-web.apps.googleusercontent.com", "client_type": 3}
                ]
            }
        }
    return client


def make_config(*clients: dict) -> str:
    return json.dumps({"project_info": {"project_id": "tellyport-example"}, "client": list(clients)}, indent=2) + "\n"


def write_zip(path: pathlib.Path, entries: dict[str, bytes]) -> None:
    with zipfile.ZipFile(path, "w") as archive:
        for name, data in entries.items():
            archive.writestr(name, data)


class MaterializeGoogleServicesTest(unittest.TestCase):
    def test_both_packages_valid_and_writes_private_file_and_outputs(self) -> None:
        raw_json = make_config(
            make_client("tv.tellyport"),
            make_client("tv.tellyport.debug"),
        )
        with tempfile.TemporaryDirectory() as tmp:
            out_file = pathlib.Path(tmp) / "google-services.json"
            gh_output = pathlib.Path(tmp) / "github-output.txt"
            env = {
                **os.environ,
                "GOOGLE_SERVICES_JSON": raw_json,
                "GITHUB_OUTPUT": str(gh_output),
            }
            proc = subprocess.run([sys.executable, str(SCRIPT), str(out_file)], env=env, capture_output=True, text=True)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertTrue(out_file.is_file())
            self.assertEqual(stat.S_IMODE(out_file.stat().st_mode), 0o600)
            self.assertEqual(out_file.read_text(encoding="utf-8"), raw_json)
            self.assertNotIn("fake-key", proc.stdout + proc.stderr)
            self.assertEqual(
                gh_output.read_text(encoding="utf-8").splitlines(),
                ["has_release=true", "has_debug=true"],
            )

    def test_release_only_reports_has_debug_false(self) -> None:
        _, flags = mgs.validate_config(make_config(make_client("tv.tellyport")))
        self.assertEqual(flags, {"has_release": True, "has_debug": False})

    def test_debug_only_reports_has_release_false(self) -> None:
        _, flags = mgs.validate_config(make_config(make_client("tv.tellyport.debug")))
        self.assertEqual(flags, {"has_release": False, "has_debug": True})

    def test_rejects_invalid_json_without_leaking_secret(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            out_file = pathlib.Path(tmp) / "google-services.json"
            env = {**os.environ, "GOOGLE_SERVICES_JSON": "{bad json SUPERSECRET"}
            proc = subprocess.run([sys.executable, str(SCRIPT), str(out_file)], env=env, capture_output=True, text=True)
            self.assertEqual(proc.returncode, 1)
            self.assertFalse(out_file.exists())
            self.assertNotIn("SUPERSECRET", proc.stdout + proc.stderr)

    def test_rejects_empty_config(self) -> None:
        with self.assertRaisesRegex(mgs.GoogleServicesError, "empty"):
            mgs.validate_config("   \n  ")

    def test_rejects_unrelated_package(self) -> None:
        with self.assertRaisesRegex(mgs.GoogleServicesError, "neither tv.tellyport nor tv.tellyport.debug"):
            mgs.validate_config(make_config(make_client("com.example.other")))

    def test_rejects_missing_web_oauth_client(self) -> None:
        with self.assertRaisesRegex(mgs.GoogleServicesError, "client_type 3"):
            mgs.validate_config(make_config(make_client("tv.tellyport", web_oauth="none")))

    def test_rejects_appinvite_only_web_oauth_client(self) -> None:
        with self.assertRaisesRegex(mgs.GoogleServicesError, "client_type 3"):
            mgs.validate_config(make_config(make_client("tv.tellyport", web_oauth="appinvite")))

    def test_verify_bundle_accepts_aab_with_all_firebase_resources(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cfg = pathlib.Path(tmp) / "google-services.json"
            cfg.write_text(make_config(make_client("tv.tellyport")), encoding="utf-8")
            aab = pathlib.Path(tmp) / "app-release.aab"
            write_zip(
                aab,
                {
                    "base/resources.pb": (
                        b"default_web_client_id\0"
                        b"123456-web.apps.googleusercontent.com\0"
                        b"google_app_id\0"
                        b"1:123456:android:abcdef\0"
                        b"project_id\0"
                        b"tellyport-example\0"
                    ),
                    "base/manifest/AndroidManifest.xml": b"com.google.firebase.provider.FirebaseInitProvider",
                },
            )
            proc = subprocess.run(
                [sys.executable, str(SCRIPT), "--verify-bundle", str(aab), str(cfg), "tv.tellyport"],
                capture_output=True,
                text=True,
            )
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertIn("Verified Firebase sync resources", proc.stdout)
            self.assertNotIn("123456-web.apps.googleusercontent.com", proc.stdout + proc.stderr)

    def test_verify_bundle_accepts_apk_with_utf16_strings(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cfg = pathlib.Path(tmp) / "google-services.json"
            cfg.write_text(make_config(make_client("tv.tellyport.debug")), encoding="utf-8")
            apk = pathlib.Path(tmp) / "app-debug.apk"
            resources = (
                "default_web_client_id\0"
                "123456-web.apps.googleusercontent.com\0"
                "google_app_id\0"
                "1:123456:android:abcdef\0"
                "project_id\0"
                "tellyport-example"
            ).encode("utf-16-le")
            manifest = "com.google.firebase.provider.FirebaseInitProvider".encode("utf-16-le")
            write_zip(apk, {"resources.arsc": resources, "AndroidManifest.xml": manifest})
            mgs.verify_bundle(apk, cfg, "tv.tellyport.debug")

    def test_verify_bundle_rejects_stripped_web_client_id_without_leaking_secret(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cfg = pathlib.Path(tmp) / "google-services.json"
            cfg.write_text(make_config(make_client("tv.tellyport")), encoding="utf-8")
            aab = pathlib.Path(tmp) / "app-release.aab"
            write_zip(
                aab,
                {
                    "base/resources.pb": (
                        b"google_app_id\0"
                        b"1:123456:android:abcdef\0"
                        b"project_id\0"
                        b"tellyport-example\0"
                    ),
                    "base/manifest/AndroidManifest.xml": b"FirebaseInitProvider",
                },
            )
            proc = subprocess.run(
                [sys.executable, str(SCRIPT), "--verify-bundle", str(aab), str(cfg), "tv.tellyport"],
                capture_output=True,
                text=True,
            )
            self.assertEqual(proc.returncode, 1)
            self.assertIn("default_web_client_id", proc.stderr)
            self.assertNotIn("123456-web.apps.googleusercontent.com", proc.stdout + proc.stderr)

    def test_verify_bundle_rejects_missing_firebase_init_provider(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cfg = pathlib.Path(tmp) / "google-services.json"
            cfg.write_text(make_config(make_client("tv.tellyport")), encoding="utf-8")
            aab = pathlib.Path(tmp) / "app-release.aab"
            write_zip(
                aab,
                {
                    "base/resources.pb": (
                        b"default_web_client_id\0"
                        b"123456-web.apps.googleusercontent.com\0"
                        b"google_app_id\0"
                        b"1:123456:android:abcdef\0"
                        b"project_id\0"
                        b"tellyport-example\0"
                    ),
                    "base/manifest/AndroidManifest.xml": b"<manifest/>",
                },
            )
            with self.assertRaisesRegex(mgs.GoogleServicesError, "FirebaseInitProvider"):
                mgs.verify_bundle(aab, cfg, "tv.tellyport")


if __name__ == "__main__":
    unittest.main()
