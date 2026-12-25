#!/usr/bin/env python3
"""Verify Play Store listing text limits and graphic dimensions."""

import pathlib
import struct
import unittest

REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent
PLAY_DIR = REPO_ROOT / "app" / "src" / "main" / "play"
LISTING_DIR = PLAY_DIR / "listings" / "en-US"
GRAPHICS_DIR = LISTING_DIR / "graphics"

PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"
PNG_COLOR_TYPE_RGB = 2


def read_png_header(path: pathlib.Path) -> tuple[int, int, int]:
    """Return (width, height, color_type) from a PNG IHDR chunk without Pillow."""
    data = path.read_bytes()
    if len(data) < 26 or data[:8] != PNG_SIGNATURE or data[12:16] != b"IHDR":
        raise AssertionError(f"{path} is not a valid PNG file")
    width, height = struct.unpack(">II", data[16:24])
    color_type = data[25]
    return width, height, color_type


class PlayStoreAssetsTest(unittest.TestCase):
    def test_text_limits(self) -> None:
        title = (LISTING_DIR / "title.txt").read_text(encoding="utf-8").strip()
        short_desc = (LISTING_DIR / "short-description.txt").read_text(encoding="utf-8").strip()
        full_desc = (LISTING_DIR / "full-description.txt").read_text(encoding="utf-8").strip()

        self.assertGreater(len(title), 0)
        self.assertLessEqual(len(title), 30, f"title.txt exceeds 30 chars ({len(title)})")
        self.assertGreater(len(short_desc), 0)
        self.assertLessEqual(
            len(short_desc), 80, f"short-description.txt exceeds 80 chars ({len(short_desc)})"
        )
        self.assertGreater(len(full_desc), 0)
        self.assertLessEqual(
            len(full_desc), 4000, f"full-description.txt exceeds 4000 chars ({len(full_desc)})"
        )

    def test_required_metadata_files(self) -> None:
        default_lang = (PLAY_DIR / "default-language.txt").read_text(encoding="utf-8").strip()
        website = (PLAY_DIR / "contact-website.txt").read_text(encoding="utf-8").strip()
        email = (PLAY_DIR / "contact-email.txt").read_text(encoding="utf-8").strip()
        self.assertEqual(default_lang, "en-US")
        self.assertTrue(website.startswith("https://"), f"unexpected website URL: {website}")
        self.assertIn("@", email, f"unexpected contact email: {email}")

    def test_exact_graphic_dimensions(self) -> None:
        expected = {
            GRAPHICS_DIR / "icon" / "1.png": (512, 512),
            GRAPHICS_DIR / "feature-graphic" / "1.png": (1024, 500),
            GRAPHICS_DIR / "tv-banner" / "1.png": (1280, 720),
        }
        for path, (exp_w, exp_h) in expected.items():
            with self.subTest(path=path.name):
                self.assertTrue(path.is_file(), f"missing graphic: {path}")
                w, h, color_type = read_png_header(path)
                self.assertEqual((w, h), (exp_w, exp_h), f"{path} has size {w}x{h}")
                self.assertEqual(
                    color_type,
                    PNG_COLOR_TYPE_RGB,
                    f"{path} must be opaque RGB PNG (got color_type={color_type})",
                )

    def test_tv_screenshots(self) -> None:
        tv_shots = sorted((GRAPHICS_DIR / "tv-screenshots").glob("*.png"))
        self.assertGreaterEqual(len(tv_shots), 2, "Play Store requires at least 2 TV screenshots")
        self.assertLessEqual(len(tv_shots), 8, "Play Store allows at most 8 TV screenshots")
        for path in tv_shots:
            with self.subTest(path=path.name):
                w, h, color_type = read_png_header(path)
                self.assertEqual((w, h), (1920, 1080), f"{path} has size {w}x{h}")
                self.assertEqual(color_type, PNG_COLOR_TYPE_RGB)

    def test_phone_screenshots(self) -> None:
        phone_shots = sorted((GRAPHICS_DIR / "phone-screenshots").glob("*.png"))
        self.assertGreaterEqual(len(phone_shots), 2, "Play Store requires at least 2 phone screenshots")
        self.assertLessEqual(len(phone_shots), 8, "Play Store allows at most 8 phone screenshots")
        for path in phone_shots:
            with self.subTest(path=path.name):
                w, h, color_type = read_png_header(path)
                self.assertGreaterEqual(min(w, h), 320, f"{path} shorter side < 320px")
                self.assertLessEqual(max(w, h), 3840, f"{path} longer side > 3840px")
                self.assertLessEqual(max(w, h) / min(w, h), 2.0, f"{path} aspect ratio > 2:1")
                self.assertEqual(color_type, PNG_COLOR_TYPE_RGB)


if __name__ == "__main__":
    unittest.main()
