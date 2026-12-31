#!/usr/bin/env python3
"""Validates inputs and promotes a Google Play release across tracks.

Called from `.github/workflows/promote-play-release.yml` in two phases:
  - `play`: validates inputs, optionally verifies the matching GitHub release
    tag exists, and invokes `./gradlew :app:promoteReleaseArtifact`.
  - `github`: re-validates inputs and marks the matching `v<versionCode>`
    GitHub prerelease as a full latest release.

Keeping the logic in a Python script rather than inline workflow shell lets
`scripts/promote_play_release_test.py` exercise every validation rule and
command invocation in CI on pull requests even though the workflow itself only
runs on manual `workflow_dispatch` from `main`.
"""

from __future__ import annotations

from dataclasses import dataclass
from decimal import Decimal, InvalidOperation
import json
import os
import re
import subprocess
import sys
from typing import Callable, Mapping, Sequence

TRACK_ORDER: dict[str, int] = {
    "internal": 0,
    "alpha": 1,
    "beta": 2,
    "production": 3,
}
VALID_FROM_TRACKS = frozenset(TRACK_ORDER.keys())
VALID_PROMOTE_TRACKS = frozenset(("alpha", "beta", "production"))
VALID_RELEASE_STATUSES = frozenset(("completed", "draft", "inProgress", "halted"))
MAX_PLAY_VERSION_CODE = 2_100_000_000

_FRACTION_RE = re.compile(r"^0\.[0-9]+$")
_VERSION_CODE_RE = re.compile(r"^[1-9][0-9]*$")


class PromotionError(ValueError):
    """Raised when promotion inputs or preconditions are invalid."""


@dataclass(frozen=True)
class PromoteConfig:
    from_track: str
    promote_track: str
    release_status: str
    user_fraction: str | None
    version_code: int | None
    publish_github_release: bool

    @property
    def github_tag(self) -> str | None:
        if self.version_code is None:
            return None
        return f"v{self.version_code}"


def _parse_bool(raw: str, name: str) -> bool:
    normalized = raw.strip().lower()
    if normalized in ("", "false"):
        return False
    if normalized == "true":
        return True
    raise PromotionError(
        f"Invalid {name} value {raw!r}; expected 'true' or 'false'."
    )


def parse_config(env: Mapping[str, str]) -> PromoteConfig:
    """Parse and validate promotion configuration from environment variables."""
    from_track = env.get("FROM_TRACK", "").strip()
    if from_track not in VALID_FROM_TRACKS:
        allowed = ", ".join(sorted(VALID_FROM_TRACKS, key=TRACK_ORDER.__getitem__))
        raise PromotionError(
            f"Invalid FROM_TRACK {from_track!r}; expected one of: {allowed}."
        )

    promote_track = env.get("PROMOTE_TRACK", "").strip()
    if promote_track not in VALID_PROMOTE_TRACKS:
        allowed = ", ".join(sorted(VALID_PROMOTE_TRACKS, key=TRACK_ORDER.__getitem__))
        raise PromotionError(
            f"Invalid PROMOTE_TRACK {promote_track!r}; expected one of: {allowed}."
        )

    if TRACK_ORDER[from_track] > TRACK_ORDER[promote_track]:
        raise PromotionError(
            f"Cannot demote from {from_track!r} to {promote_track!r}; "
            "PROMOTE_TRACK must be the same as or ahead of FROM_TRACK."
        )

    release_status = env.get("RELEASE_STATUS", "").strip()
    if release_status not in VALID_RELEASE_STATUSES:
        allowed = ", ".join(sorted(VALID_RELEASE_STATUSES))
        raise PromotionError(
            f"Invalid RELEASE_STATUS {release_status!r}; expected one of: {allowed}."
        )

    if release_status == "halted" and from_track != promote_track:
        raise PromotionError(
            "RELEASE_STATUS='halted' only applies when updating an existing rollout "
            f"on the same track (got FROM_TRACK={from_track!r}, "
            f"PROMOTE_TRACK={promote_track!r})."
        )

    raw_fraction = env.get("USER_FRACTION", "").strip()
    user_fraction: str | None = None
    if release_status == "inProgress":
        if not raw_fraction:
            raise PromotionError(
                "USER_FRACTION is required when RELEASE_STATUS is 'inProgress' "
                "(for example 0.1 for a 10% staged rollout)."
            )
        if not _FRACTION_RE.match(raw_fraction):
            raise PromotionError(
                f"Invalid USER_FRACTION {raw_fraction!r}; expected a decimal strictly "
                "between 0 and 1 (for example 0.1)."
            )
        try:
            decimal_fraction = Decimal(raw_fraction)
        except InvalidOperation as exc:
            raise PromotionError(
                f"Invalid USER_FRACTION {raw_fraction!r}: {exc}"
            ) from exc
        float_fraction = float(decimal_fraction)
        if not (
            Decimal("0") < decimal_fraction < Decimal("1")
            and 0.0 < float_fraction < 1.0
        ):
            raise PromotionError(
                f"Invalid USER_FRACTION {raw_fraction!r}; value must be strictly "
                "between 0 and 1."
            )
        user_fraction = raw_fraction
    elif raw_fraction:
        raise PromotionError(
            f"USER_FRACTION ({raw_fraction!r}) must be blank unless RELEASE_STATUS "
            f"is 'inProgress' (got {release_status!r}); refusing to proceed so a "
            "staged rollout is not accidentally shipped to 100%."
        )

    raw_version_code = env.get("VERSION_CODE", "").strip()
    version_code: int | None = None
    if raw_version_code:
        if not _VERSION_CODE_RE.match(raw_version_code):
            raise PromotionError(
                f"Invalid VERSION_CODE {raw_version_code!r}; expected a positive integer."
            )
        parsed_code = int(raw_version_code)
        if parsed_code > MAX_PLAY_VERSION_CODE:
            raise PromotionError(
                f"VERSION_CODE {parsed_code} exceeds Google Play's maximum "
                f"({MAX_PLAY_VERSION_CODE})."
            )
        version_code = parsed_code

    publish_github_release = _parse_bool(
        env.get("PUBLISH_GITHUB_RELEASE", "false"),
        "PUBLISH_GITHUB_RELEASE",
    )
    if publish_github_release:
        if promote_track != "production":
            raise PromotionError(
                "PUBLISH_GITHUB_RELEASE is only allowed when PROMOTE_TRACK is "
                f"'production' (got {promote_track!r})."
            )
        if release_status not in ("completed", "inProgress"):
            raise PromotionError(
                "PUBLISH_GITHUB_RELEASE requires RELEASE_STATUS to be 'completed' "
                f"or 'inProgress' (got {release_status!r})."
            )
        if version_code is None:
            raise PromotionError(
                "VERSION_CODE is required when PUBLISH_GITHUB_RELEASE is true so "
                "the exact GitHub release tag (v<version_code>) is promoted."
            )

    return PromoteConfig(
        from_track=from_track,
        promote_track=promote_track,
        release_status=release_status,
        user_fraction=user_fraction,
        version_code=version_code,
        publish_github_release=publish_github_release,
    )


def build_gradle_command(
    config: PromoteConfig,
    gradlew: str = "./gradlew",
) -> list[str]:
    """Build the Gradle Play Publisher command line for a validated config."""
    cmd = [
        gradlew,
        ":app:promoteReleaseArtifact",
        "--from-track",
        config.from_track,
        "--promote-track",
        config.promote_track,
        "--release-status",
        config.release_status,
    ]
    if config.user_fraction is not None:
        cmd.extend(["--user-fraction", config.user_fraction])
    if config.version_code is not None:
        cmd.extend(["--version-code", str(config.version_code)])
    if config.release_status == "draft" and config.from_track != config.promote_track:
        cmd.append("--retain-existing-rollout")
    return cmd


Runner = Callable[..., subprocess.CompletedProcess[str]]


def _verify_github_release_exists(
    tag: str,
    run: Runner,
) -> None:
    result = run(
        ["gh", "release", "view", tag, "--json", "tagName,isDraft"],
        capture_output=True,
        text=True,
        check=False,
    )
    if result.returncode != 0:
        detail = (result.stderr or result.stdout or "").strip()
        suffix = f" ({detail})" if detail else ""
        raise PromotionError(
            f"GitHub release {tag!r} could not be read before promotion{suffix}."
        )
    try:
        payload = json.loads(result.stdout)
    except json.JSONDecodeError as exc:
        raise PromotionError(
            f"GitHub release {tag!r} metadata could not be parsed: {exc}"
        ) from exc
    if not isinstance(payload, dict) or payload.get("tagName") != tag:
        raise PromotionError(
            f"GitHub release lookup returned unexpected metadata for {tag!r}."
        )
    if payload.get("isDraft") is True:
        raise PromotionError(
            f"GitHub release {tag!r} is still a draft; refusing to mark it latest."
        )


def _check_ci_ref(env: Mapping[str, str]) -> None:
    if env.get("GITHUB_ACTIONS") == "true":
        ref = env.get("GITHUB_REF", "")
        if ref != "refs/heads/main":
            raise PromotionError(
                f"Play release promotion only runs from refs/heads/main (got {ref!r})."
            )


def run_play_promotion(
    env: Mapping[str, str],
    run: Runner = subprocess.run,
    gradlew: str = "./gradlew",
) -> int:
    """Validate inputs and promote the release on Google Play."""
    _check_ci_ref(env)
    config = parse_config(env)

    if not env.get("ANDROID_PUBLISHER_CREDENTIALS", "").strip():
        raise PromotionError(
            "PLAY_SERVICE_ACCOUNT_JSON (ANDROID_PUBLISHER_CREDENTIALS) is not set "
            "in the production environment."
        )

    if config.publish_github_release:
        tag = config.github_tag
        if tag is None:
            raise PromotionError("VERSION_CODE is required to verify GitHub release.")
        print(f"Verifying GitHub release {tag} exists before Play promotion...")
        _verify_github_release_exists(tag, run)

    cmd = build_gradle_command(config, gradlew=gradlew)
    version_desc = f"versionCode {config.version_code}" if config.version_code else "latest release"
    fraction_desc = f" at {config.user_fraction} rollout" if config.user_fraction else ""
    print(
        f"Promoting {version_desc} from {config.from_track} to {config.promote_track} "
        f"(status={config.release_status}{fraction_desc})..."
    )
    result = run(cmd, check=False)
    if result.returncode != 0:
        print(
            f"Play promotion failed with exit code {result.returncode}.",
            file=sys.stderr,
        )
        return result.returncode

    print(
        f"Play promotion succeeded ({config.from_track} -> {config.promote_track}, "
        f"status={config.release_status}{fraction_desc})."
    )
    return 0


def run_github_promotion(
    env: Mapping[str, str],
    run: Runner = subprocess.run,
) -> int:
    """Re-validate inputs and mark the matching GitHub prerelease as latest."""
    _check_ci_ref(env)
    config = parse_config(env)
    if not config.publish_github_release:
        print("PUBLISH_GITHUB_RELEASE is false; leaving GitHub releases unchanged.")
        return 0

    tag = config.github_tag
    if tag is None:
        raise PromotionError("VERSION_CODE is required to promote GitHub release.")
    _verify_github_release_exists(tag, run)

    cmd = ["gh", "release", "edit", tag, "--prerelease=false", "--latest"]
    print(f"Marking GitHub release {tag} as full latest release...")
    result = run(cmd, check=False)
    if result.returncode != 0:
        print(
            f"GitHub release promotion failed with exit code {result.returncode}.",
            file=sys.stderr,
        )
        return result.returncode

    print(f"GitHub release {tag} is now marked as the latest release.")
    return 0


def main(argv: Sequence[str] | None = None) -> int:
    args = list(sys.argv[1:] if argv is None else argv)
    if len(args) != 1 or args[0] not in ("play", "github"):
        print("Usage: promote_play_release.py <play|github>", file=sys.stderr)
        return 2

    try:
        if args[0] == "play":
            return run_play_promotion(os.environ)
        return run_github_promotion(os.environ)
    except PromotionError as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
