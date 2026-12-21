#!/usr/bin/env python3
"""MRTube logo: violet->cyan gradient rounded square, white M, lime play.
Generates legacy mipmaps + adaptive-icon foreground layers."""
import os
from PIL import Image, ImageDraw

ROOT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res")
STOPS = [(0.0, (0x4c, 0x1d, 0x95)), (0.45, (0x7c, 0x3a, 0xed)), (1.0, (0x06, 0xb6, 0xd4))]
WHITE = (255, 255, 255, 255)
LIME = (0xa3, 0xe6, 0x35, 255)


def grad_color(t):
    for i in range(len(STOPS) - 1):
        t0, c0 = STOPS[i]
        t1, c1 = STOPS[i + 1]
        if t0 <= t <= t1:
            f = (t - t0) / (t1 - t0)
            return tuple(int(c0[k] + (c1[k] - c0[k]) * f) for k in range(3)) + (255,)
    return STOPS[-1][1]


def gradient(size):
    img = Image.new("RGBA", (size, size))
    px = img.load()
    for y in range(size):
        for x in range(size):
            px[x, y] = grad_color((x + y) / (2 * (size - 1)))
    return img


def draw_mark(draw, size, scale=1.0):
    """White M + lime play triangle, 100x100 design space."""
    off = (1 - scale) / 2 * 100

    def P(x, y):
        return ((off + x * scale) / 100 * size, (off + y * scale) / 100 * size)

    def line(pts, color, w):
        wpx = max(2, int(w * scale / 100 * size))
        draw.line([P(*p) for p in pts], fill=color, width=wpx, joint="curve")
        r = wpx / 2
        for p in pts:
            cx, cy = P(*p)
            draw.ellipse([cx - r, cy - r, cx + r, cy + r], fill=color)

    # M (left-weighted so the play triangle sits in its right valley)
    line([(12, 80), (12, 22), (34, 52), (48, 32), (62, 52), (84, 22), (84, 80)],
         WHITE, 11)
    # Lime play triangle, centre-low
    draw.polygon([P(40, 58), P(40, 86), P(66, 72)], fill=LIME)


def legacy(size, round_icon=False):
    SS = 4
    img = gradient(size * SS)
    draw_mark(ImageDraw.Draw(img), size * SS, 0.92)
    mask = Image.new("L", (size * SS, size * SS), 0)
    d = ImageDraw.Draw(mask)
    if round_icon:
        d.ellipse([0, 0, size * SS - 1, size * SS - 1], fill=255)
    else:
        d.rounded_rectangle([0, 0, size * SS - 1, size * SS - 1],
                            radius=int(size * SS * 0.22), fill=255)
    out = Image.new("RGBA", (size * SS, size * SS), (0, 0, 0, 0))
    out.paste(img, (0, 0), mask)
    return out.resize((size, size), Image.LANCZOS)


def foreground(size):
    SS = 4
    img = Image.new("RGBA", (size * SS, size * SS), (0, 0, 0, 0))
    draw_mark(ImageDraw.Draw(img), size * SS, 0.62)
    return img.resize((size, size), Image.LANCZOS)


DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
for name, size in DENSITIES.items():
    folder = os.path.join(ROOT, f"mipmap-{name}")
    os.makedirs(folder, exist_ok=True)
    legacy(size).save(os.path.join(folder, "ic_launcher.png"))
    legacy(size, round_icon=True).save(os.path.join(folder, "ic_launcher_round.png"))
    foreground(size * 108 // 48).save(
        os.path.join(folder, "ic_launcher_foreground.png"))

# Preview for the README / delivery
preview = legacy(512)
preview.save(os.path.join(os.path.dirname(__file__), "..", "logo-preview-512.png"))
print("icons done")
