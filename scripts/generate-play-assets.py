#!/usr/bin/env python3
"""Generate Google Play Store graphics and screenshots from Tellyport's brand and snapshot assets."""

from pathlib import Path
from PIL import Image

REPO_ROOT = Path(__file__).resolve().parent.parent
RES_DIR = REPO_ROOT / "app" / "src" / "main" / "res"
SNAPSHOTS_DIR = REPO_ROOT / "app" / "src" / "test" / "snapshots" / "images"
GRAPHICS_DIR = REPO_ROOT / "app" / "src" / "main" / "play" / "listings" / "en-US" / "graphics"

ICON_BG = (0x1A, 0x26, 0x36)
TV_SIZE = (1920, 1080)
PHONE_SIZE = (1233, 2192)  # 9:16 portrait, within Play's [320..3840] constraint

TV_SCREENSHOTS = [
    ("1-dashboard.png", "dashboard-active.png"),
    ("2-apps.png", "apps.png"),
    ("3-profile-editor.png", "profile-editor-mullvad.png"),
    ("4-vpn-settings.png", "settings-vpn-signed-in.png"),
    ("5-city-picker.png", "world-city-picker.png"),
]

PHONE_SCREENSHOTS = [
    ("1-dashboard.png", "phone-dashboard.png"),
    ("2-apps.png", "phone-apps.png"),
    ("3-profile-editor.png", "phone-profile-editor.png"),
    ("4-vpn-settings.png", "phone-settings-vpn.png"),
    ("5-city-picker.png", "phone-world-city-picker.png"),
]


def save_rgb_png(img: Image.Image, dest: Path) -> None:
    dest.parent.mkdir(parents=True, exist_ok=True)
    img.convert("RGB").save(dest, format="PNG", optimize=True)


def generate_icon() -> None:
    fg = Image.open(RES_DIR / "drawable-xxxhdpi" / "ic_launcher_foreground.png").convert("RGBA")
    fg_resized = fg.resize((512, 512), Image.Resampling.LANCZOS)
    canvas = Image.new("RGBA", (512, 512), ICON_BG + (255,))
    canvas.alpha_composite(fg_resized)
    save_rgb_png(canvas, GRAPHICS_DIR / "icon" / "1.png")


def generate_banners() -> None:
    banner = Image.open(RES_DIR / "drawable-xhdpi" / "tv_banner.png").convert("RGB")
    # 1280x720 Android TV banner (exact 2x upscale of 640x360).
    tv_banner = banner.resize((1280, 720), Image.Resampling.LANCZOS)
    save_rgb_png(tv_banner, GRAPHICS_DIR / "tv-banner" / "1.png")

    # 1024x500 feature graphic (scale width to 1024 -> 1024x576, center-crop vertically to 500).
    scaled_w, scaled_h = 1024, round(banner.height * (1024 / banner.width))
    scaled = banner.resize((scaled_w, scaled_h), Image.Resampling.LANCZOS)
    top = (scaled_h - 500) // 2
    feature = scaled.crop((0, top, 1024, top + 500))
    save_rgb_png(feature, GRAPHICS_DIR / "feature-graphic" / "1.png")


def crop_screenshot(src_name: str, dest: Path, target_size: tuple[int, int]) -> None:
    img = Image.open(SNAPSHOTS_DIR / src_name).convert("RGB")
    target_w, target_h = target_size
    if img.width != target_w:
        new_h = round(img.height * (target_w / img.width))
        img = img.resize((target_w, new_h), Image.Resampling.LANCZOS)
    if img.height > target_h:
        img = img.crop((0, 0, target_w, target_h))
    save_rgb_png(img, dest)


def main() -> None:
    generate_icon()
    generate_banners()
    for out_name, src_name in TV_SCREENSHOTS:
        crop_screenshot(src_name, GRAPHICS_DIR / "tv-screenshots" / out_name, TV_SIZE)
    for out_name, src_name in PHONE_SCREENSHOTS:
        crop_screenshot(src_name, GRAPHICS_DIR / "phone-screenshots" / out_name, PHONE_SIZE)
    print(f"Generated Play Store assets in {GRAPHICS_DIR.relative_to(REPO_ROOT)}")


if __name__ == "__main__":
    main()
