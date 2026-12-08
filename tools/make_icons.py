#!/usr/bin/env python3
"""Generate Android launcher icons and an in-app logo from design/applogo.png.

Usage:
    python3 tools/make_icons.py

The source artwork has an opaque white background. We flood-fill the background
that is connected to the image border so the inner white glyphs (the "f", the
tape stripes) are preserved. That lets the adaptive icon use a solid background
while the artwork keeps its detail.

Outputs into prototype/app/src/main/res:
  mipmap-*/ic_launcher.png             legacy square (white rounded tile)
  mipmap-*/ic_launcher_round.png       legacy round
  mipmap-*/ic_launcher_foreground.png  adaptive foreground (transparent)
  mipmap-anydpi-v26/ic_launcher.xml
  mipmap-anydpi-v26/ic_launcher_round.xml
  values/colors.xml                    ic_launcher_background
  drawable/logo.png                    in-app header logo
"""

from __future__ import annotations

import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw
from scipy import ndimage

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "prototype" / "design" / "applogo.png"
RES = ROOT / "prototype" / "app" / "src" / "main" / "res"

DENSITIES = {
    "mdpi": 1.0,
    "hdpi": 1.5,
    "xhdpi": 2.0,
    "xxhdpi": 3.0,
    "xxxhdpi": 4.0,
}

# Legacy launcher icon size is 48dp at mdpi.
LEGACY_DP = 48
# Adaptive foreground is 108dp, with the artwork kept inside the safe zone.
ADAPTIVE_DP = 108
ADAPTIVE_CONTENT = 0.60  # fraction of the canvas used by the artwork
LOGO_PX = 192


def remove_border_background(image: Image.Image) -> Image.Image:
    """Make the white background transparent, keeping enclosed white areas."""
    rgba = np.array(image.convert("RGBA"))
    rgb = rgba[:, :, :3].astype(np.int16)
    alpha = rgba[:, :, 3]

    # Nearly-white pixels are candidates for background.
    near_white = (rgb[:, :, 0] >= 245) & (rgb[:, :, 1] >= 245) & (rgb[:, :, 2] >= 245)

    labels, _ = ndimage.label(near_white, structure=np.ones((3, 3), dtype=int))
    border_labels = set(labels[0, :]) | set(labels[-1, :]) | set(labels[:, 0]) | set(labels[:, -1])
    border_labels.discard(0)

    background = np.isin(labels, list(border_labels))
    alpha = alpha.copy()
    alpha[background] = 0

    # Soften antialiased edges of the removed background: pixels that were
    # nearly white but not part of a labelled region get partial alpha.
    fringe = near_white & ~background
    alpha[fringe] = 0

    out = rgba.copy()
    out[:, :, 3] = alpha
    result = Image.fromarray(out, "RGBA")
    return result.crop(result.getbbox())


def fit(image: Image.Image, box: int) -> Image.Image:
    ratio = min(box / image.width, box / image.height)
    size = (max(1, round(image.width * ratio)), max(1, round(image.height * ratio)))
    return image.resize(size, Image.LANCZOS)


def rounded_tile(size: int, round_icon: bool) -> Image.Image:
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    draw = ImageDraw.Draw(canvas)
    if round_icon:
        draw.ellipse((0, 0, size - 1, size - 1), fill=(255, 255, 255, 255))
    else:
        radius = round(size * 0.22)
        draw.rounded_rectangle((0, 0, size - 1, size - 1), radius=radius, fill=(255, 255, 255, 255))
    return canvas


def make_legacy(art: Image.Image, size: int, round_icon: bool) -> Image.Image:
    tile = rounded_tile(size, round_icon)
    inner = round(size * 0.74)
    scaled = fit(art, inner)
    x = (size - scaled.width) // 2
    y = (size - scaled.height) // 2
    tile.alpha_composite(scaled, (x, y))
    return tile


def make_foreground(art: Image.Image, size: int) -> Image.Image:
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    inner = round(size * ADAPTIVE_CONTENT)
    scaled = fit(art, inner)
    x = (size - scaled.width) // 2
    y = (size - scaled.height) // 2
    canvas.alpha_composite(scaled, (x, y))
    return canvas


def write(path: Path, image: Image.Image) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    image.save(path, "PNG", optimize=True)


def main() -> int:
    if not SOURCE.exists():
        print(f"missing source artwork: {SOURCE}", file=sys.stderr)
        return 1

    art = remove_border_background(Image.open(SOURCE))

    for density, scale in DENSITIES.items():
        folder = RES / f"mipmap-{density}"
        legacy = round(LEGACY_DP * scale)
        adaptive = round(ADAPTIVE_DP * scale)
        write(folder / "ic_launcher.png", make_legacy(art, legacy, round_icon=False))
        write(folder / "ic_launcher_round.png", make_legacy(art, legacy, round_icon=True))
        write(folder / "ic_launcher_foreground.png", make_foreground(art, adaptive))

    anydpi = RES / "mipmap-anydpi-v26"
    adaptive_xml = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
</adaptive-icon>
"""
    anydpi.mkdir(parents=True, exist_ok=True)
    (anydpi / "ic_launcher.xml").write_text(adaptive_xml, encoding="utf-8")
    (anydpi / "ic_launcher_round.xml").write_text(adaptive_xml, encoding="utf-8")

    colors = RES / "values" / "colors.xml"
    colors.parent.mkdir(parents=True, exist_ok=True)
    colors.write_text(
        """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <color name="ic_launcher_background">#FFFFFF</color>
</resources>
""",
        encoding="utf-8",
    )

    write(RES / "drawable" / "logo.png", fit(art, LOGO_PX))

    print("wrote launcher icons to", RES)
    print("  source artwork bbox:", art.size)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
