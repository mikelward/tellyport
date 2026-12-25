#!/usr/bin/env python3
"""Validate and materialize GOOGLE_SERVICES_JSON for CI release builds.

Writes the raw google-services.json to the target path with 0600 permissions
and reports which Tellyport package IDs (tv.tellyport, tv.tellyport.debug) are
present via GITHUB_OUTPUT, without printing any secret contents.
"""

from __future__ import annotations

import json
import os
import pathlib
import sys
from typing import Any

RELEASE_PACKAGE = "tv.tellyport"
DEBUG_PACKAGE = "tv.tellyport.debug"
TELLYPORT_PACKAGES = (RELEASE_PACKAGE, DEBUG_PACKAGE)


class GoogleServicesError(ValueError):
    """Raised when GOOGLE_SERVICES_JSON is invalid or incomplete."""


def _has_web_oauth_client(client: dict[str, Any]) -> bool:
    oauth_clients = client.get("oauth_client")
    if not isinstance(oauth_clients, list):
        return False
    for entry in oauth_clients:
        if not isinstance(entry, dict):
            continue
        if entry.get("client_type") == 3 and isinstance(entry.get("client_id"), str) and entry["client_id"].strip():
            return True
    return False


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
    if len(argv) != 2:
        print(f"Usage: {argv[0]} <output-path>", file=sys.stderr)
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
