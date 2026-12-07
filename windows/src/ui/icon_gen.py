"""Generates the sleek dark-velvet Nexus icon image (Pillow) for System Tray & EXE."""

from __future__ import annotations

from pathlib import Path
from PIL import Image, ImageDraw


def create_nexus_icon_image(size: int = 256) -> Image.Image:
    """Render a crisp dark-velvet + magenta/amber Nexus 'N' emblem."""
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)

    # Rounded dark-velvet square background
    pad = int(size * 0.04)
    radius = int(size * 0.22)
    draw.rounded_rectangle(
        [pad, pad, size - pad, size - pad],
        radius=radius,
        fill=(21, 20, 33, 255),
        outline=(54, 52, 78, 255),
        width=max(2, size // 64),
    )

    # Subtle orbital ring
    ring_pad = int(size * 0.14)
    draw.ellipse(
        [ring_pad, ring_pad, size - ring_pad, size - ring_pad],
        outline=(64, 46, 88, 200),
        width=max(2, size // 80),
    )

    # Geometric Nexus 'N' strokes (left pillar, diagonal bridge, right pillar)
    lx = int(size * 0.30)
    rx = int(size * 0.70)
    ty = int(size * 0.27)
    by = int(size * 0.73)
    stroke = max(4, int(size * 0.095))

    # Left vertical pillar (Magenta)
    draw.line([(lx, by), (lx, ty)], fill=(225, 29, 143, 255), width=stroke)
    # Diagonal bridge (Crimson-Rose)
    draw.line([(lx, ty), (rx, by)], fill=(244, 63, 94, 255), width=stroke)
    # Right vertical pillar (Warm Amber)
    draw.line([(rx, by), (rx, ty)], fill=(245, 158, 11, 255), width=stroke)

    # Glowing corner nodes
    node_r = max(3, int(size * 0.068))
    draw.ellipse([lx - node_r, by - node_r, lx + node_r, by + node_r], fill=(244, 114, 182, 255))
    draw.ellipse([lx - node_r, ty - node_r, lx + node_r, ty + node_r], fill=(225, 29, 143, 255))
    draw.ellipse([rx - node_r, by - node_r, rx + node_r, by + node_r], fill=(244, 63, 94, 255))
    draw.ellipse([rx - node_r, ty - node_r, rx + node_r, ty + node_r], fill=(251, 191, 36, 255))

    return img


def save_ico(path: Path) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    img = create_nexus_icon_image(256)
    img.save(path, format="ICO", sizes=[(256, 256), (128, 128), (64, 64), (48, 48), (32, 32), (16, 16)])
    return path
