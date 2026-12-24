#!/usr/bin/env python3
"""Generate Android launcher & adaptive icons (mdpi..xxxhdpi) for NBA Widget APK.

Usage:
  1. Upload your logo to assets/app_icon.png (or .jpg / .jpeg / .webp), then run:
       python3 scripts/generate_app_icons.py
  2. Or specify a local path or URL:
       python3 scripts/generate_app_icons.py --source /path/to/logo.jpg
       python3 scripts/generate_app_icons.py --source https://raw.githubusercontent.com/.../app_icon.jpg
  3. If no logo exists yet, create a clean placeholder and generate all icons:
       python3 scripts/generate_app_icons.py --create-placeholder

All generated adaptive icons use a dark #0B0B0F background and place the logo
strictly inside a 62% safe-zone so launchers like Infinix XOS never clip edges.
"""

from __future__ import annotations

import argparse
import io
import math
import sys
import urllib.request
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

ROOT_DIR = Path(__file__).resolve().parent.parent
ASSETS_DIR = ROOT_DIR / "assets"
RES_DIR = ROOT_DIR / "app" / "src" / "main" / "res"

BG_HEX = "#0B0B0F"
BG_RGBA = (11, 11, 15, 255)

DEFAULT_CANDIDATES = [
    ASSETS_DIR / "app_icon.jpg",
    ASSETS_DIR / "app_icon.jpeg",
    ASSETS_DIR / "app_icon.png",
    ASSETS_DIR / "app_icon.webp",
]

LEGACY_SIZES = {
    "mdpi": 48,
    "hdpi": 72,
    "xhdpi": 96,
    "xxhdpi": 144,
    "xxxhdpi": 192,
}

# Adaptive icon canvas is 108dp across densities
ADAPTIVE_SIZES = {
    "mdpi": 108,
    "hdpi": 162,
    "xhdpi": 216,
    "xxhdpi": 324,
    "xxxhdpi": 432,
}


def create_placeholder_logo(target: Path, size: int = 1024) -> Image.Image:
    """Create a sleek dark NBA Widget placeholder logo (1024x1024)."""
    target.parent.mkdir(parents=True, exist_ok=True)
    img = Image.new("RGBA", (size, size), BG_RGBA)

    # Subtle radial purple glow behind the basketball
    glow = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    gdraw = ImageDraw.Draw(glow)
    cx, cy = size // 2, size // 2
    gdraw.ellipse((cx - 390, cy - 390, cx + 390, cy + 390), fill=(124, 58, 237, 90))
    gdraw.ellipse((cx - 280, cy - 280, cx + 280, cy + 280), fill=(50, 240, 114, 48))
    glow = glow.filter(ImageFilter.GaussianBlur(70))
    img = Image.alpha_composite(img, glow)

    draw = ImageDraw.Draw(img)

    # Outer accent ring
    ring_r = 356
    draw.ellipse(
        (cx - ring_r, cy - ring_r, cx + ring_r, cy + ring_r),
        outline=(156, 107, 255, 220),
        width=18,
    )

    # Basketball gradient sphere drawn onto a masked layer
    ball_r = 282
    ball = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    bdraw = ImageDraw.Draw(ball)
    for y in range(cy - ball_r, cy + ball_r):
        t = (y - (cy - ball_r)) / max(1, 2 * ball_r)
        r = int(255 - 65 * t)
        g = int(146 - 84 * t)
        b = int(52 - 32 * t)
        dx = int(math.sqrt(max(0.0, ball_r * ball_r - (y - cy) * (y - cy))))
        bdraw.line((cx - dx, y, cx + dx, y), fill=(r, g, b, 255))

    # Gloss highlight
    gloss = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    gldraw = ImageDraw.Draw(gloss)
    gldraw.ellipse((cx - 170, cy - 220, cx + 90, cy - 20), fill=(255, 255, 255, 58))
    gloss = gloss.filter(ImageFilter.GaussianBlur(28))

    ball_mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(ball_mask).ellipse((cx - ball_r, cy - ball_r, cx + ball_r, cy + ball_r), fill=255)
    ball = Image.composite(Image.alpha_composite(ball, gloss), Image.new("RGBA", (size, size), (0, 0, 0, 0)), ball_mask)

    # Seams clipped inside the basketball
    seams = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    sdraw = ImageDraw.Draw(seams)
    seam_col = (18, 12, 26, 235)
    seam_w = 24
    sdraw.line((cx - ball_r, cy, cx + ball_r, cy), fill=seam_col, width=seam_w)
    sdraw.line((cx, cy - ball_r, cx, cy + ball_r), fill=seam_col, width=seam_w)
    sdraw.arc((cx - 430, cy - 300, cx - 80, cy + 300), start=300, end=60, fill=seam_col, width=seam_w)
    sdraw.arc((cx + 80, cy - 300, cx + 430, cy + 300), start=120, end=240, fill=seam_col, width=seam_w)
    sdraw.ellipse((cx - ball_r, cy - ball_r, cx + ball_r, cy + ball_r), outline=seam_col, width=22)

    seams_clipped = Image.composite(seams, Image.new("RGBA", (size, size), (0, 0, 0, 0)), ball_mask)
    img = Image.alpha_composite(img, ball)
    img = Image.alpha_composite(img, seams_clipped)

    # Bright green live star accent in upper-right corner
    sx, sy = cx + 235, cy - 235
    outer_r, inner_r = 68, 28
    pts = []
    for i in range(10):
        ang = math.radians(-90 + i * 36)
        rad = outer_r if i % 2 == 0 else inner_r
        pts.append((sx + rad * math.cos(ang), sy + rad * math.sin(ang)))
    ImageDraw.Draw(img).polygon(pts, fill=(50, 240, 114, 255))

    img.save(target, format="PNG")
    return img


def load_source_image(source_arg: str | None, create_placeholder: bool) -> tuple[Image.Image, str]:
    if source_arg:
        if source_arg.startswith(("http://", "https://")):
            req = urllib.request.Request(source_arg, headers={"User-Agent": "NBA-Widget-IconGen/1.0"})
            with urllib.request.urlopen(req, timeout=20) as resp:
                raw = resp.read()
            return Image.open(io.BytesIO(raw)).convert("RGBA"), source_arg
        path = Path(source_arg)
        if not path.exists():
            raise FileNotFoundError(f"Source logo not found: {path}")
        return Image.open(path).convert("RGBA"), str(path)

    for candidate in DEFAULT_CANDIDATES:
        if candidate.exists():
            return Image.open(candidate).convert("RGBA"), str(candidate.relative_to(ROOT_DIR))

    if create_placeholder:
        placeholder = ASSETS_DIR / "app_icon.png"
        img = create_placeholder_logo(placeholder)
        return img, str(placeholder.relative_to(ROOT_DIR))

    raise FileNotFoundError(
        "No logo found in assets/app_icon.{jpg,jpeg,png,webp}. "
        "Upload your logo or run with --create-placeholder."
    )


def fit_centered(img: Image.Image, canvas_size: int, content_ratio: float, bg: tuple[int, int, int, int]) -> Image.Image:
    """Fit source image proportionally inside a square canvas at content_ratio."""
    canvas = Image.new("RGBA", (canvas_size, canvas_size), bg)
    target = max(1, int(round(canvas_size * content_ratio)))

    # Center-crop/fit preserving full logo so nothing gets clipped
    w, h = img.size
    scale = min(target / max(1, w), target / max(1, h))
    new_w = max(1, int(round(w * scale)))
    new_h = max(1, int(round(h * scale)))
    resized = img.resize((new_w, new_h), Image.Resampling.LANCZOS)

    x = (canvas_size - new_w) // 2
    y = (canvas_size - new_h) // 2
    canvas.alpha_composite(resized, dest=(x, y))
    return canvas


def apply_rounded_rect_mask(img: Image.Image, radius_ratio: float = 0.20) -> Image.Image:
    size = img.size[0]
    radius = int(round(size * radius_ratio))
    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, size - 1, size - 1), radius=radius, fill=255)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(img, (0, 0), mask)
    return out


def apply_circle_mask(img: Image.Image) -> Image.Image:
    size = img.size[0]
    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, size - 1, size - 1), fill=255)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(img, (0, 0), mask)
    return out


def generate_icons(src: Image.Image) -> None:
    # 1. Adaptive foregrounds inside mipmap-* (62% safe zone for Infinix XOS masks)
    for density, size in ADAPTIVE_SIZES.items():
        out_dir = RES_DIR / f"mipmap-{density}"
        out_dir.mkdir(parents=True, exist_ok=True)
        fg = fit_centered(src, size, content_ratio=0.62, bg=(0, 0, 0, 0))
        fg.save(out_dir / "ic_launcher_foreground.png", format="PNG", optimize=True)

    # 2. Legacy & round launcher icons inside mipmap-* on dark #0B0B0F background
    for density, size in LEGACY_SIZES.items():
        out_dir = RES_DIR / f"mipmap-{density}"
        out_dir.mkdir(parents=True, exist_ok=True)

        sq_raw = fit_centered(src, size, content_ratio=0.80, bg=BG_RGBA)
        sq = apply_rounded_rect_mask(sq_raw, radius_ratio=0.22)
        sq.save(out_dir / "ic_launcher.png", format="PNG", optimize=True)

        rd_raw = fit_centered(src, size, content_ratio=0.72, bg=BG_RGBA)
        rd = apply_circle_mask(rd_raw)
        rd.save(out_dir / "ic_launcher_round.png", format="PNG", optimize=True)

    # 3. Ensure adaptive icon XML references dark #0B0B0F background & PNG foreground
    anydpi_dir = RES_DIR / "mipmap-anydpi-v26"
    anydpi_dir.mkdir(parents=True, exist_ok=True)
    adaptive_xml = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
</adaptive-icon>
"""
    (anydpi_dir / "ic_launcher.xml").write_text(adaptive_xml, encoding="utf-8")
    (anydpi_dir / "ic_launcher_round.xml").write_text(adaptive_xml, encoding="utf-8")

    bg_xml = f"""<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android"
    android:shape="rectangle">
    <solid android:color="{BG_HEX}" />
</shape>
"""
    (RES_DIR / "drawable" / "ic_launcher_background.xml").write_text(bg_xml, encoding="utf-8")

    print(f"[OK] Generated mdpi..xxxhdpi ic_launcher, ic_launcher_round, and adaptive foregrounds (bg={BG_HEX}).")


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate Android mipmap & adaptive icons for NBA Widget.")
    parser.add_argument("--source", type=str, default=None, help="Path or URL to source logo image.")
    parser.add_argument(
        "--create-placeholder",
        action="store_true",
        help="Generate assets/app_icon.png placeholder if no logo is uploaded yet.",
    )
    args = parser.parse_args()

    src, origin = load_source_image(args.source, args.create_placeholder)
    print(f"[INFO] Using source logo: {origin} ({src.size[0]}x{src.size[1]})")
    generate_icons(src)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
