#!/usr/bin/env python3
"""Unit tests for scripts/promote_play_release.py."""

from __future__ import annotations

import json
import subprocess
import unittest
from pathlib import Path
import sys

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent))
import promote_play_release as ppr  # noqa: E402


def _base_env(**overrides: str) -> dict[str, str]:
    env = {
        "FROM_TRACK": "internal",
        "PROMOTE_TRACK": "alpha",
        "RELEASE_STATUS": "completed",
        "USER_FRACTION": "",
        "VERSION_CODE": "",
        "PUBLISH_GITHUB_RELEASE": "false",
        "ANDROID_PUBLISHER_CREDENTIALS": '{"type":"service_account"}',
    }
    env.update(overrides)
    return env


class ParseConfigTests(unittest.TestCase):
    def test_valid_internal_to_alpha_completed(self) -> None:
        cfg = ppr.parse_config(_base_env())
        self.assertEqual(cfg.from_track, "internal")
        self.assertEqual(cfg.promote_track, "alpha")
        self.assertEqual(cfg.release_status, "completed")
        self.assertIsNone(cfg.user_fraction)
        self.assertIsNone(cfg.version_code)
        self.assertFalse(cfg.publish_github_release)

    def test_valid_staged_rollout_with_version_code_and_github_release(self) -> None:
        cfg = ppr.parse_config(
            _base_env(
                FROM_TRACK="beta",
                PROMOTE_TRACK="production",
                RELEASE_STATUS="inProgress",
                USER_FRACTION="0.1",
                VERSION_CODE="270",
                PUBLISH_GITHUB_RELEASE="true",
            )
        )
        self.assertEqual(cfg.user_fraction, "0.1")
        self.assertEqual(cfg.version_code, 270)
        self.assertEqual(cfg.github_tag, "v270")
        self.assertTrue(cfg.publish_github_release)

    def test_valid_in_place_rollout_update_and_halt(self) -> None:
        cfg_bump = ppr.parse_config(
            _base_env(
                FROM_TRACK="production",
                PROMOTE_TRACK="production",
                RELEASE_STATUS="inProgress",
                USER_FRACTION="0.5",
            )
        )
        self.assertEqual(cfg_bump.from_track, "production")
        self.assertEqual(cfg_bump.promote_track, "production")
        self.assertEqual(cfg_bump.user_fraction, "0.5")

        cfg_halt = ppr.parse_config(
            _base_env(
                FROM_TRACK="production",
                PROMOTE_TRACK="production",
                RELEASE_STATUS="halted",
            )
        )
        self.assertEqual(cfg_halt.release_status, "halted")

    def test_rejects_demotion_across_tracks(self) -> None:
        with self.assertRaisesRegex(ppr.PromotionError, "Cannot demote"):
            ppr.parse_config(_base_env(FROM_TRACK="beta", PROMOTE_TRACK="alpha"))
        with self.assertRaisesRegex(ppr.PromotionError, "Cannot demote"):
            ppr.parse_config(_base_env(FROM_TRACK="production", PROMOTE_TRACK="beta"))

    def test_rejects_unknown_track_or_status(self) -> None:
        with self.assertRaisesRegex(ppr.PromotionError, "Invalid FROM_TRACK"):
            ppr.parse_config(_base_env(FROM_TRACK="nightly"))
        with self.assertRaisesRegex(ppr.PromotionError, "Invalid PROMOTE_TRACK"):
            ppr.parse_config(_base_env(PROMOTE_TRACK="internal"))
        with self.assertRaisesRegex(ppr.PromotionError, "Invalid RELEASE_STATUS"):
            ppr.parse_config(_base_env(RELEASE_STATUS="paused"))

    def test_rejects_halted_across_different_tracks(self) -> None:
        with self.assertRaisesRegex(ppr.PromotionError, "same track"):
            ppr.parse_config(
                _base_env(
                    FROM_TRACK="beta",
                    PROMOTE_TRACK="production",
                    RELEASE_STATUS="halted",
                )
            )

    def test_user_fraction_required_for_in_progress(self) -> None:
        with self.assertRaisesRegex(ppr.PromotionError, "USER_FRACTION is required"):
            ppr.parse_config(
                _base_env(RELEASE_STATUS="inProgress", USER_FRACTION="")
            )

    def test_user_fraction_rejects_out_of_range_and_malformed_values(self) -> None:
        for bad in ("0", "0.0", "0.00", "1", "1.0", "-0.1", "1e-1", "0.99999999999999999999", "abc"):
            with self.subTest(bad=bad):
                with self.assertRaisesRegex(ppr.PromotionError, "Invalid USER_FRACTION"):
                    ppr.parse_config(
                        _base_env(RELEASE_STATUS="inProgress", USER_FRACTION=bad)
                    )

    def test_user_fraction_rejected_when_not_in_progress(self) -> None:
        for status in ("completed", "draft"):
            with self.subTest(status=status):
                with self.assertRaisesRegex(ppr.PromotionError, "must be blank"):
                    ppr.parse_config(
                        _base_env(RELEASE_STATUS=status, USER_FRACTION="0.1")
                    )

    def test_version_code_validation(self) -> None:
        for bad in ("0", "-1", "270.0", "v270", "270;rm", "012"):
            with self.subTest(bad=bad):
                with self.assertRaisesRegex(ppr.PromotionError, "Invalid VERSION_CODE"):
                    ppr.parse_config(_base_env(VERSION_CODE=bad))

        with self.assertRaisesRegex(ppr.PromotionError, "maximum"):
            ppr.parse_config(_base_env(VERSION_CODE="2100000001"))

    def test_publish_github_release_constraints(self) -> None:
        with self.assertRaisesRegex(ppr.PromotionError, "Invalid PUBLISH_GITHUB_RELEASE"):
            ppr.parse_config(_base_env(PUBLISH_GITHUB_RELEASE="yes"))

        with self.assertRaisesRegex(ppr.PromotionError, "production"):
            ppr.parse_config(
                _base_env(
                    PROMOTE_TRACK="beta",
                    VERSION_CODE="270",
                    PUBLISH_GITHUB_RELEASE="true",
                )
            )

        with self.assertRaisesRegex(ppr.PromotionError, "RELEASE_STATUS"):
            ppr.parse_config(
                _base_env(
                    PROMOTE_TRACK="production",
                    RELEASE_STATUS="draft",
                    VERSION_CODE="270",
                    PUBLISH_GITHUB_RELEASE="true",
                )
            )

        with self.assertRaisesRegex(ppr.PromotionError, "RELEASE_STATUS"):
            ppr.parse_config(
                _base_env(
                    FROM_TRACK="production",
                    PROMOTE_TRACK="production",
                    RELEASE_STATUS="halted",
                    VERSION_CODE="270",
                    PUBLISH_GITHUB_RELEASE="true",
                )
            )

        with self.assertRaisesRegex(ppr.PromotionError, "VERSION_CODE is required"):
            ppr.parse_config(
                _base_env(
                    PROMOTE_TRACK="production",
                    RELEASE_STATUS="completed",
                    VERSION_CODE="",
                    PUBLISH_GITHUB_RELEASE="true",
                )
            )


class CommandAndExecutionTests(unittest.TestCase):
    def test_build_gradle_command_with_all_options(self) -> None:
        cfg = ppr.parse_config(
            _base_env(
                FROM_TRACK="internal",
                PROMOTE_TRACK="production",
                RELEASE_STATUS="inProgress",
                USER_FRACTION="0.2",
                VERSION_CODE="270",
            )
        )
        self.assertEqual(
            ppr.build_gradle_command(cfg),
            [
                "./gradlew",
                ":app:promoteReleaseArtifact",
                "--from-track",
                "internal",
                "--promote-track",
                "production",
                "--release-status",
                "inProgress",
                "--user-fraction",
                "0.2",
                "--version-code",
                "270",
            ],
        )

    def test_cross_track_draft_retains_existing_rollout(self) -> None:
        cfg = ppr.parse_config(
            _base_env(
                FROM_TRACK="internal",
                PROMOTE_TRACK="production",
                RELEASE_STATUS="draft",
                VERSION_CODE="271",
            )
        )
        self.assertEqual(
            ppr.build_gradle_command(cfg),
            [
                "./gradlew",
                ":app:promoteReleaseArtifact",
                "--from-track",
                "internal",
                "--promote-track",
                "production",
                "--release-status",
                "draft",
                "--version-code",
                "271",
                "--retain-existing-rollout",
            ],
        )

    def test_same_track_draft_omits_retain_existing_rollout(self) -> None:
        cfg = ppr.parse_config(
            _base_env(
                FROM_TRACK="production",
                PROMOTE_TRACK="production",
                RELEASE_STATUS="draft",
            )
        )
        self.assertNotIn("--retain-existing-rollout", ppr.build_gradle_command(cfg))

    def test_run_play_promotion_requires_credentials(self) -> None:
        calls: list[list[str]] = []

        def fake_run(cmd: list[str], **_: object) -> subprocess.CompletedProcess[str]:
            calls.append(cmd)
            return subprocess.CompletedProcess(cmd, 0)

        with self.assertRaisesRegex(ppr.PromotionError, "PLAY_SERVICE_ACCOUNT_JSON"):
            ppr.run_play_promotion(
                _base_env(ANDROID_PUBLISHER_CREDENTIALS=""),
                run=fake_run,
            )
        self.assertEqual(calls, [])

    def test_run_play_promotion_checks_github_release_before_gradle(self) -> None:
        calls: list[list[str]] = []

        def fake_run(cmd: list[str], **_: object) -> subprocess.CompletedProcess[str]:
            calls.append(cmd)
            if cmd[:3] == ["gh", "release", "view"]:
                return subprocess.CompletedProcess(cmd, 1, stdout="", stderr="release not found")
            return subprocess.CompletedProcess(cmd, 0)

        with self.assertRaisesRegex(ppr.PromotionError, "could not be read"):
            ppr.run_play_promotion(
                _base_env(
                    PROMOTE_TRACK="production",
                    VERSION_CODE="270",
                    PUBLISH_GITHUB_RELEASE="true",
                ),
                run=fake_run,
            )
        # Gradle must never run if preflight GitHub release lookup failed.
        self.assertEqual(
            calls,
            [["gh", "release", "view", "v270", "--json", "tagName,isDraft"]],
        )

    def test_run_play_promotion_rejects_draft_github_release(self) -> None:
        calls: list[list[str]] = []

        def fake_run(cmd: list[str], **_: object) -> subprocess.CompletedProcess[str]:
            calls.append(cmd)
            if cmd[:3] == ["gh", "release", "view"]:
                return subprocess.CompletedProcess(
                    cmd,
                    0,
                    stdout=json.dumps({"tagName": "v270", "isDraft": True}),
                    stderr="",
                )
            return subprocess.CompletedProcess(cmd, 0)

        with self.assertRaisesRegex(ppr.PromotionError, "still a draft"):
            ppr.run_play_promotion(
                _base_env(
                    PROMOTE_TRACK="production",
                    VERSION_CODE="270",
                    PUBLISH_GITHUB_RELEASE="true",
                ),
                run=fake_run,
            )
        self.assertEqual(len(calls), 1)

    def test_run_play_promotion_invokes_gradle_after_preflight(self) -> None:
        calls: list[list[str]] = []

        def fake_run(cmd: list[str], **_: object) -> subprocess.CompletedProcess[str]:
            calls.append(cmd)
            if cmd[:3] == ["gh", "release", "view"]:
                return subprocess.CompletedProcess(
                    cmd,
                    0,
                    stdout=json.dumps({"tagName": "v270", "isDraft": False}),
                    stderr="",
                )
            return subprocess.CompletedProcess(cmd, 0)

        rc = ppr.run_play_promotion(
            _base_env(
                PROMOTE_TRACK="production",
                VERSION_CODE="270",
                PUBLISH_GITHUB_RELEASE="true",
            ),
            run=fake_run,
        )
        self.assertEqual(rc, 0)
        self.assertEqual(
            calls,
            [
                ["gh", "release", "view", "v270", "--json", "tagName,isDraft"],
                [
                    "./gradlew",
                    ":app:promoteReleaseArtifact",
                    "--from-track",
                    "internal",
                    "--promote-track",
                    "production",
                    "--release-status",
                    "completed",
                    "--version-code",
                    "270",
                ],
            ],
        )

    def test_run_github_promotion_skips_when_disabled(self) -> None:
        calls: list[list[str]] = []

        def fake_run(cmd: list[str], **_: object) -> subprocess.CompletedProcess[str]:
            calls.append(cmd)
            return subprocess.CompletedProcess(cmd, 0)

        rc = ppr.run_github_promotion(_base_env(), run=fake_run)
        self.assertEqual(rc, 0)
        self.assertEqual(calls, [])

    def test_run_github_promotion_edits_release(self) -> None:
        calls: list[list[str]] = []

        def fake_run(cmd: list[str], **_: object) -> subprocess.CompletedProcess[str]:
            calls.append(cmd)
            if cmd[:3] == ["gh", "release", "view"]:
                return subprocess.CompletedProcess(
                    cmd,
                    0,
                    stdout=json.dumps({"tagName": "v270", "isDraft": False}),
                    stderr="",
                )
            return subprocess.CompletedProcess(cmd, 0)

        rc = ppr.run_github_promotion(
            _base_env(
                PROMOTE_TRACK="production",
                VERSION_CODE="270",
                PUBLISH_GITHUB_RELEASE="true",
            ),
            run=fake_run,
        )
        self.assertEqual(rc, 0)
        self.assertEqual(
            calls,
            [
                ["gh", "release", "view", "v270", "--json", "tagName,isDraft"],
                ["gh", "release", "edit", "v270", "--prerelease=false", "--latest"],
            ],
        )

    def test_rejects_non_main_ref_in_github_actions(self) -> None:
        calls: list[list[str]] = []

        def fake_run(cmd: list[str], **_: object) -> subprocess.CompletedProcess[str]:
            calls.append(cmd)
            return subprocess.CompletedProcess(cmd, 0)

        with self.assertRaisesRegex(ppr.PromotionError, "refs/heads/main"):
            ppr.run_play_promotion(
                _base_env(GITHUB_ACTIONS="true", GITHUB_REF="refs/heads/feature"),
                run=fake_run,
            )
        with self.assertRaisesRegex(ppr.PromotionError, "refs/heads/main"):
            ppr.run_github_promotion(
                _base_env(
                    GITHUB_ACTIONS="true",
                    GITHUB_REF="refs/heads/feature",
                    PROMOTE_TRACK="production",
                    VERSION_CODE="270",
                    PUBLISH_GITHUB_RELEASE="true",
                ),
                run=fake_run,
            )
        self.assertEqual(calls, [])

    def test_propagates_gradle_and_gh_exit_codes(self) -> None:
        def failing_run(cmd: list[str], **_: object) -> subprocess.CompletedProcess[str]:
            if cmd[:3] == ["gh", "release", "view"]:
                return subprocess.CompletedProcess(
                    cmd,
                    0,
                    stdout=json.dumps({"tagName": "v270", "isDraft": False}),
                    stderr="",
                )
            return subprocess.CompletedProcess(cmd, 42)

        self.assertEqual(
            ppr.run_play_promotion(_base_env(), run=failing_run),
            42,
        )
        self.assertEqual(
            ppr.run_github_promotion(
                _base_env(
                    PROMOTE_TRACK="production",
                    VERSION_CODE="270",
                    PUBLISH_GITHUB_RELEASE="true",
                ),
                run=failing_run,
            ),
            42,
        )

    def test_main_rejects_invalid_arguments(self) -> None:
        self.assertEqual(ppr.main([]), 2)
        self.assertEqual(ppr.main(["unknown"]), 2)


if __name__ == "__main__":
    unittest.main()
