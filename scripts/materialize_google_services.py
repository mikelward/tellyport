#!/usr/bin/env python3
"""Validate, materialize, and verify Firebase config for CI release builds.

Writes the raw google-services.json to the target path with 0600 permissions
and reports which Tellyport package IDs (tv.tellyport, tv.tellyport.debug) are
present via GITHUB_OUTPUT, or verifies with --verify-bundle that a packaged AAB
or APK retained Firebase sync resources after resource shrinking, without
printing any secret contents.
"""

from __future__ import annotations

import json
import os
import pathlib
import sys
import zipfile
from typing import Any

RELEASE_PACKAGE = "tv.tellyport"
DEBUG_PACKAGE = "tv.tellyport.debug"
TELLYPORT_PACKAGES = (RELEASE_PACKAGE, DEBUG_PACKAGE)


class GoogleServicesError(ValueError):
    """Raised when GOOGLE_SERVICES_JSON is invalid or incomplete."""


def _find_web_oauth_client_id(client: dict[str, Any]) -> str | None:
    oauth_clients = client.get("oauth_client")
    if not isinstance(oauth_clients, list):
        return None
    for entry in oauth_clients:
        if not isinstance(entry, dict):
            continue
        if entry.get("client_type") == 3 and isinstance(entry.get("client_id"), str) and entry["client_id"].strip():
            return entry["client_id"].strip()
    return None


def _has_web_oauth_client(client: dict[str, Any]) -> bool:
    return _find_web_oauth_client_id(client) is not None


def _find_clients(data: dict[str, Any]) -> dict[str, dict[str, Any]]:
    clients = data.get("client")
    if not isinstance(clients, list) or not clients:
        raise GoogleServicesError("google-services.json has no Android app clients.")
    found: dict[str, dict[str, Any]] = {}
    for client in clients:
        if not isinstance(client, dict):
            continue
        info = client.get("client_info")
        if not isinstance(info, dict):
            continue
        android_info = info.get("android_client_info")
        if not isinstance(android_info, dict):
            continue
        pkg = android_info.get("package_name")
        if pkg in TELLYPORT_PACKAGES:
            found[pkg] = client
    return found


def validate_config(raw_text: str) -> tuple[bytes, dict[str, bool]]:
    """Validate plain-text google-services.json and return (utf8_bytes, package_presence)."""
    trimmed = raw_text.strip()
    if not trimmed:
        raise GoogleServicesError("GOOGLE_SERVICES_JSON is empty.")

    try:
        data = json.loads(trimmed)
    except json.JSONDecodeError as exc:
        raise GoogleServicesError("GOOGLE_SERVICES_JSON is not valid JSON.") from exc

    if not isinstance(data, dict) or not isinstance(data.get("project_info"), dict):
        raise GoogleServicesError("google-services.json is missing a project_info object.")

    found = _find_clients(data)
    if not found:
        raise GoogleServicesError(
            "google-services.json contains neither tv.tellyport nor tv.tellyport.debug."
        )

    missing_web = [pkg for pkg in TELLYPORT_PACKAGES if pkg in found and not _has_web_oauth_client(found[pkg])]
    if missing_web:
        joined = ", ".join(missing_web)
        raise GoogleServicesError(
            f"google-services.json client(s) for {joined} lack a Web OAuth client (client_type 3). "
            "Enable Authentication -> Sign-in method -> Google in Firebase Console and re-download google-services.json."
        )

    return raw_text.encode("utf-8"), {
        "has_release": RELEASE_PACKAGE in found,
        "has_debug": DEBUG_PACKAGE in found,
    }


def _contains_text(blob: bytes, value: str) -> bool:
    return value.encode("utf-8") in blob or value.encode("utf-16-le") in blob


def verify_bundle(bundle_path: pathlib.Path, config_path: pathlib.Path, package_name: str) -> None:
    """Verify a packaged AAB or APK retained Firebase sync resources after resource shrinking."""
    try:
        data = json.loads(config_path.read_text(encoding="utf-8"))
    except (OSError, UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise GoogleServicesError(f"Could not read Firebase config {config_path.name}.") from exc

    if not isinstance(data, dict) or not isinstance(data.get("project_info"), dict):
        raise GoogleServicesError("google-services.json is missing a project_info object.")

    project_id = data["project_info"].get("project_id")
    if not isinstance(project_id, str) or not project_id.strip():
        raise GoogleServicesError("google-services.json is missing project_info.project_id.")
    project_id = project_id.strip()

    found = _find_clients(data)
    client = found.get(package_name)
    if client is None:
        raise GoogleServicesError(f"google-services.json has no client entry for {package_name}.")

    web_client_id = _find_web_oauth_client_id(client)
    if web_client_id is None:
        raise GoogleServicesError(f"google-services.json client for {package_name} lacks a Web OAuth client.")

    app_id = client.get("client_info", {}).get("mobilesdk_app_id")
    if not isinstance(app_id, str) or not app_id.strip():
        raise GoogleServicesError(f"google-services.json client for {package_name} lacks mobilesdk_app_id.")
    app_id = app_id.strip()

    try:
        with zipfile.ZipFile(bundle_path) as archive:
            names = set(archive.namelist())
            if "base/resources.pb" in names and "base/manifest/AndroidManifest.xml" in names:
                resources_blob = archive.read("base/resources.pb")
                manifest_blob = archive.read("base/manifest/AndroidManifest.xml")
            elif "resources.arsc" in names and "AndroidManifest.xml" in names:
                resources_blob = archive.read("resources.arsc")
                manifest_blob = archive.read("AndroidManifest.xml")
            else:
                raise GoogleServicesError(
                    f"{bundle_path.name} is neither a valid Android App Bundle nor APK (missing resource table or manifest)."
                )
    except (OSError, zipfile.BadZipFile) as exc:
        raise GoogleServicesError(f"Could not inspect {bundle_path.name}.") from exc

    missing: list[str] = []
    if not _contains_text(resources_blob, "default_web_client_id") or not _contains_text(resources_blob, web_client_id):
        missing.append("default_web_client_id")
    if not _contains_text(resources_blob, "google_app_id") or not _contains_text(resources_blob, app_id):
        missing.append("google_app_id")
    if not _contains_text(resources_blob, "project_id") or not _contains_text(resources_blob, project_id):
        missing.append("project_id")
    if not _contains_text(manifest_blob, "FirebaseInitProvider"):
        missing.append("FirebaseInitProvider")

    if missing:
        raise GoogleServicesError(
            f"{bundle_path.name} for {package_name} is missing required Firebase sync entries after packaging: "
            f"{', '.join(missing)}. Check app/src/main/res/raw/firebase_sync_keep.xml and google-services plugin wiring."
        )


def write_private_file(path: pathlib.Path, content: bytes) -> None:
    """Write content to path with owner-only (0600) permissions."""
    path.parent.mkdir(parents=True, exist_ok=True)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    handle = None
    try:
        os.chmod(fd, 0o600)
        handle = os.fdopen(fd, "wb")
        handle.write(content)
    finally:
        if handle is not None:
            handle.close()
        else:
            os.close(fd)


def main(argv: list[str]) -> int:
    if len(argv) == 5 and argv[1] == "--verify-bundle":
        bundle_path = pathlib.Path(argv[2])
        config_path = pathlib.Path(argv[3])
        package_name = argv[4]
        try:
            verify_bundle(bundle_path, config_path, package_name)
        except GoogleServicesError as exc:
            print(f"::error::{exc}", file=sys.stderr)
            return 1
        print(f"Verified Firebase sync resources in {bundle_path.name} for {package_name}")
        return 0

    if len(argv) != 2:
        print(
            f"Usage: {argv[0]} <output-path>\n"
            f"       {argv[0]} --verify-bundle <aab-or-apk> <google-services.json> <package-name>",
            file=sys.stderr,
        )
        return 2

    raw_text = os.environ.get("GOOGLE_SERVICES_JSON", "")
    try:
        raw_bytes, flags = validate_config(raw_text)
    except GoogleServicesError as exc:
        print(f"::error::{exc}", file=sys.stderr)
        return 1

    output_path = pathlib.Path(argv[1])
    write_private_file(output_path, raw_bytes)

    github_output = os.environ.get("GITHUB_OUTPUT")
    if github_output:
        with open(github_output, "a", encoding="utf-8") as out:
            for key, value in flags.items():
                out.write(f"{key}={'true' if value else 'false'}\n")

    enabled = [pkg for pkg, key in ((RELEASE_PACKAGE, "has_release"), (DEBUG_PACKAGE, "has_debug")) if flags[key]]
    print(f"Materialized google-services.json for: {', '.join(enabled)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
