#!/usr/bin/env python3
"""Renders the Android launcher icon: the Humset mark (two pills and a dot) as liquid glass.

Every surface is a signed distance field with a rounded edge. The edge bends what lies behind it,
a little more for red than for blue, and catches light from two opposite corners.

  python3 -m venv venv && venv/bin/pip install numpy pillow scipy
  venv/bin/python scripts/render-android-icon.py android/app/src/main/res/drawable-xxxhdpi
"""
import sys
from pathlib import Path

import numpy as np
from PIL import Image
from scipy.ndimage import gaussian_filter, map_coordinates

OUT = 432          # 108dp at the densest screens
SS = 3             # drawn larger, then averaged down
N = OUT * SS
U = 1536 / N       # the mark is drawn in the same 1536 units as the vector icon
OFF = 256
ZOOM = 1.12       # the mark a little larger than on the flat icon, since glass has soft edges

y, x = (((np.mgrid[0:N, 0:N].astype(np.float64) + 0.5) * U - OFF) - 512) / ZOOM + 512


def smooth(a, b, v):
    t = np.clip((v - a) / (b - a), 0, 1)
    return t * t * (3 - 2 * t)


def mix(a, b, t):
    return a * (1 - t[..., None]) + b * t[..., None]


def pill(cx, y0, y1, r):
    return np.hypot(x - cx, y - np.clip(y, y0, y1)) - r


def sample(img, dx, dy):
    row, col = np.mgrid[0:N, 0:N]
    return map_coordinates(img, [row + dy / U, col + dx / U], order=1, mode="nearest")


def glass(under, d, bevel, depth, tint, milk, shine=1.0, spread=0.10, soft=0.0):
    """Lays glass with outline [d] (negative inside) over the picture [under]."""
    f = gaussian_filter(d, 1.2)
    gy, gx = np.gradient(f)
    l = np.maximum(np.hypot(gx, gy), 1e-6)
    nx, ny = gx / l, gy / l
    t = np.clip(1 + d / bevel, 0, 1)                  # 0 on the flat, 1 at the rim
    slope = 1 - np.sqrt(np.clip(1 - t * t, 0, 1))
    seen = np.stack([gaussian_filter(under[..., c], soft / U) if soft else under[..., c] for c in range(3)], -1)
    out = np.empty_like(under)
    for c, k in enumerate((1 + spread, 1.0, 1 - spread)):
        out[..., c] = sample(seen[..., c], -nx * depth * slope * k, -ny * depth * slope * k)
    out = out * (1 - milk[..., None]) + tint * milk[..., None]
    # Light from the top left, and its echo from the bottom right.
    facing = nx * -0.5 + ny * -0.866
    key, echo = np.clip(facing, 0, 1) ** 2.2, np.clip(-facing, 0, 1) ** 2.6
    rim = np.exp(-((d + 4.5) / 4.2) ** 2)
    line = np.exp(-((d + 15) / 8) ** 2)
    band = np.exp(-((d + bevel * 0.52) / (bevel * 0.16)) ** 2)
    out *= (1 - line * (0.08 + 0.16 * np.abs(facing)))[..., None]
    out *= (1 - 0.16 * t ** 2 * np.clip(-facing, 0, 1))[..., None]
    out += (rim * (0.14 + 0.95 * key + 0.70 * echo) * shine)[..., None]
    out += (band * (0.22 * key + 0.16 * echo) * shine)[..., None]
    return np.clip(out, 0, 1)


def shadow(d, drop, blur, strength):
    a = gaussian_filter(np.clip(0.5 - d / U, 0, 1), blur / U)
    return np.roll(a, int(drop / U), axis=0) * strength


def light(img, cx, cy, r, color, k):
    a = np.exp(-(((x - cx) ** 2 + (y - cy) ** 2) / (r * r))) * k
    return 1 - (1 - img) * (1 - a[..., None] * color)


def backdrop():
    v = smooth(-256, 1280, y)
    img = mix(np.broadcast_to(np.array([0.112, 0.112, 0.124]), (N, N, 3)), np.array([0.030, 0.030, 0.036]), v)
    # A cool light from the top left, and the bead as the only lamp in the room.
    img = light(img, 60, -80, 760, np.array([0.55, 0.62, 0.80]), 0.20)
    img = light(img, 512, 530, 420, np.array([1.0, 0.24, 0.12]), 0.10)
    img = light(img, 512, 530, 215, np.array([1.0, 0.30, 0.13]), 0.37)
    return img


def render():
    """The background, and the glass over it with its shadow, as a picture with transparency."""
    pills = np.minimum(pill(322, 324, 700, 82), pill(702, 324, 700, 82))
    dot = np.hypot(x - 512, y - 512) - 82
    body = np.minimum(pills, dot)
    bg = backdrop()
    dark = shadow(body, 30, 30, 0.55)
    img = bg * (1 - dark[..., None])

    r = np.abs(x - 512)
    coral = 1 - smooth(70, 100, np.hypot(x - 512, (y - 512) * 0.9))
    # Milky at the top, clearer toward the bottom and beside the bead, whose light tints the glass.
    blush = np.exp(-(((r - 95) / 75) ** 2) - ((y - 520) / 150) ** 2) * 0.55
    near = np.exp(-((r - 110) / 120) ** 2 - ((y - 530) / 170) ** 2)
    clear = 0.95 - 0.55 * smooth(230, 800, y) - 0.38 * near * (r > 100)
    frost = mix(np.broadcast_to(np.array([1.0, 0.995, 0.985]), (N, N, 3)), np.array([1.0, 0.45, 0.28]), blush)
    bead = mix(np.broadcast_to(np.array([1.0, 0.27, 0.12]), (N, N, 3)), np.array([1.0, 0.56, 0.30]), np.clip((y - 420) / 180, 0, 1))
    top = glass(img, body, 70, 190, mix(frost, bead, coral), clear * (1 - coral) + 0.95 * coral, 1.0, 0.16, soft=5)

    cover = np.clip(0.5 - body / (U * ZOOM), 0, 1)
    alpha = cover + dark * (1 - cover)
    return bg, np.dstack([top * cover[..., None], alpha])      # premultiplied


def save(a, path):
    a = a.reshape(OUT, SS, OUT, SS, -1).mean((1, 3))
    if a.shape[-1] == 4:
        a = np.dstack([a[..., :3] / np.maximum(a[..., 3:], 1e-6), a[..., 3]])
    # A breath of noise keeps the dark gradient from banding.
    a[..., :3] += np.random.default_rng(1).uniform(-0.5, 0.5, a[..., :3].shape) / 255
    Image.fromarray((np.clip(a, 0, 1) * 255 + 0.5).astype(np.uint8)).save(path, quality=96, method=6)


if __name__ == "__main__":
    out = Path(sys.argv[1])
    out.mkdir(parents=True, exist_ok=True)
    bg, fg = render()
    save(bg, out / "ic_launcher_bg.webp")
    save(fg, out / "ic_launcher_fg.webp")
