#!/usr/bin/env python3
"""Build the Google Play graphics for Shieldra from real device screenshots.

Owner order (2026-11-29): eight store images with a generated background and one
short line each, in English and Arabic, plus the 512 px icon and the 1024x500
feature graphic.

Nothing here invents a screen: every phone image is a screenshot taken on the
installed build, cropped to the app area (status bar and system navigation bar
removed) and framed. The one edit inside a screenshot is the Telegram chat ID on
the alert-channels page, replaced with a placeholder so the owner's own account
is not published.

Run:  python scripts/store/make_store_graphics.py
Out:  docs/store/graphics/{en,ar}/NN-*.png, icon-512.png, feature-graphic-{en,ar}.png
"""

from __future__ import annotations

import math
import os
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

try:  # Arabic shaping; both are installed in the build environment.
    import arabic_reshaper
    from bidi.algorithm import get_display
except ImportError:  # pragma: no cover - Arabic output needs them
    arabic_reshaper = None
    get_display = None

ROOT = Path(__file__).resolve().parents[2]
SHOTS = Path(os.environ.get("SHIELDRA_SHOTS", Path(os.environ["TEMP"]) / "shieldra-shots"))
OUT = ROOT / "docs" / "store" / "graphics"

W, H = 1080, 1920
TEAL = (0, 212, 170)
INK = (5, 9, 15)
WHITE = (238, 245, 248)
MUTED = (138, 158, 170)

FONT_BOLD = r"C:\Windows\Fonts\segoeuib.ttf"
FONT_REG = r"C:\Windows\Fonts\segoeui.ttf"


def font(size: int, bold: bool = True) -> ImageFont.FreeTypeFont:
    return ImageFont.truetype(FONT_BOLD if bold else FONT_REG, size)


def shape(text: str) -> str:
    """Arabic needs joining + bidi reordering before PIL draws it."""
    if arabic_reshaper is None:
        return text
    return get_display(arabic_reshaper.reshape(text))


# --------------------------------------------------------------------------- #
# Background
# --------------------------------------------------------------------------- #
def _radial(w: int, h: int, cx: float, cy: float, radius: float, strength: float) -> np.ndarray:
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    d = np.sqrt((xx - cx) ** 2 + (yy - cy) ** 2) / radius
    return np.clip(1.0 - d, 0.0, 1.0) ** 2 * strength


def make_background(variant: int = 0, w: int = W, h: int = H) -> Image.Image:
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    # Base: near-black with a cold blue lift at the top.
    t = yy / h
    base = np.zeros((h, w, 3), np.float32)
    base[..., 0] = 5 + 3 * (1 - t)
    base[..., 1] = 9 + 5 * (1 - t)
    base[..., 2] = 15 + 9 * (1 - t)

    glow = _radial(w, h, w * 0.5, h * 0.34, w * 0.95, 1.0) * 0.55
    if variant % 2 == 1:
        glow += _radial(w, h, w * 0.12, h * 0.86, w * 0.7, 0.55)
        glow += _radial(w, h, w * 0.92, h * 0.78, w * 0.6, 0.35)
    else:
        glow += _radial(w, h, w * 0.5, h * 0.78, w * 0.75, 0.25)
    base[..., 0] += glow * 0.0
    base[..., 1] += glow * 118
    base[..., 2] += glow * 96

    img = Image.fromarray(np.clip(base, 0, 255).astype(np.uint8), "RGB")

    # Radar rings: faint, wide, anchored behind the phone.
    rings = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    rd = ImageDraw.Draw(rings)
    cx, cy = w * 0.5, h * 0.46
    for i, r in enumerate((300, 470, 660, 860)):
        alpha = max(6, 26 - i * 6)
        rd.ellipse((cx - r, cy - r * 0.92, cx + r, cy + r * 0.92),
                   outline=(0, 212, 170, alpha), width=2)
    img = Image.alpha_composite(img.convert("RGBA"), rings)

    # Dot grid, barely there.
    grid = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    gd = ImageDraw.Draw(grid)
    for gy in range(80, h, 56):
        for gx in range(40, w, 56):
            gd.ellipse((gx, gy, gx + 2, gy + 2), fill=(120, 200, 190, 12))
    img = Image.alpha_composite(img, grid)

    # Diagonal light streaks.
    streak = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    sd = ImageDraw.Draw(streak)
    for off, alpha in ((-260, 10), (120, 7), (520, 5)):
        sd.polygon([(off, h), (off + 380, h), (off + 980, 0), (off + 620, 0)],
                   fill=(0, 212, 170, alpha))
    streak = streak.filter(ImageFilter.GaussianBlur(40))
    img = Image.alpha_composite(img, streak)

    # Vignette.
    vign = Image.new("L", (w, h), 0)
    vd = ImageDraw.Draw(vign)
    vd.ellipse((-w * 0.25, -h * 0.18, w * 1.25, h * 1.12), fill=255)
    vign = vign.filter(ImageFilter.GaussianBlur(180))
    black = Image.new("RGBA", (w, h), (0, 0, 0, 255))
    img = Image.composite(img, black, vign)

    # Fine grain so gradients do not band on Play's compressor.
    rng = np.random.default_rng(7 + variant)
    noise = rng.normal(0, 2.1, (h, w, 1)).repeat(3, axis=2)
    arr = np.clip(np.asarray(img.convert("RGB"), np.float32) + noise, 0, 255)
    return Image.fromarray(arr.astype(np.uint8), "RGB")


# --------------------------------------------------------------------------- #
# Phone mock
# --------------------------------------------------------------------------- #
def rounded_mask(size: tuple[int, int], radius: int) -> Image.Image:
    m = Image.new("L", size, 0)
    ImageDraw.Draw(m).rounded_rectangle((0, 0, size[0] - 1, size[1] - 1), radius, fill=255)
    return m


def phone_mock(shot: Image.Image, height: int, radius: int = 46) -> Image.Image:
    """Scale a device screenshot, round it, add a thin bezel and a soft shadow."""
    w = round(shot.width * height / shot.height)
    body = shot.resize((w, height), Image.LANCZOS).convert("RGBA")
    body.putalpha(rounded_mask((w, height), radius))

    bezel = 7
    canvas = Image.new("RGBA", (w + bezel * 2, height + bezel * 2), (0, 0, 0, 0))
    edge = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    ImageDraw.Draw(edge).rounded_rectangle(
        (0, 0, canvas.width - 1, canvas.height - 1), radius + bezel, fill=(22, 48, 58, 255)
    )
    canvas = Image.alpha_composite(canvas, edge)
    canvas.paste(body, (bezel, bezel), body)

    glow = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    ImageDraw.Draw(glow).rounded_rectangle(
        (0, 0, canvas.width - 1, canvas.height - 1), radius + bezel, outline=(0, 212, 170, 90), width=3
    )
    glow = glow.filter(ImageFilter.GaussianBlur(16))
    return Image.alpha_composite(glow, canvas)


def drop_shadow(size: tuple[int, int], radius: int, blur: int = 60) -> Image.Image:
    sh = Image.new("RGBA", size, (0, 0, 0, 0))
    ImageDraw.Draw(sh).rounded_rectangle((0, 0, size[0] - 1, size[1] - 1), radius, fill=(0, 0, 0, 190))
    return sh.filter(ImageFilter.GaussianBlur(blur))


# --------------------------------------------------------------------------- #
# Text
# --------------------------------------------------------------------------- #
def draw_centered(draw: ImageDraw.ImageDraw, text: str, y: int, f, fill, width: int = 940) -> int:
    """Draw a possibly multi-line centred block; returns the y after it."""
    for line in text.split("\n"):
        bbox = draw.textbbox((0, 0), line, font=f)
        draw.text(((width - (bbox[2] - bbox[0])) / 2, y), line, font=f, fill=fill)
        y += round((bbox[3] - bbox[1]) * 1.32)
    return y


def kicker(draw: ImageDraw.ImageDraw, text: str, y: int, rtl: bool, width: int = 940) -> None:
    f = font(30, bold=True)
    # Arabic is already reshaped+bidi; letter-spacing would break the joined glyphs.
    spaced = text if rtl else "  ".join(text)
    bbox = draw.textbbox((0, 0), spaced, font=f)
    x = (width - (bbox[2] - bbox[0])) / 2
    draw.text((x, y), spaced, font=f, fill=TEAL)
    # short rule under the kicker
    cx = width / 2
    draw.line((cx - 34, y + 52, cx + 34, y + 52), fill=(0, 212, 170, 160), width=3)


# --------------------------------------------------------------------------- #
# Compositions
# --------------------------------------------------------------------------- #
CAPTIONS = {
    "en": [
        ("ANTI-THEFT GUARD", "Your phone,\nguarded silently."),
        ("ONE SWITCH", "Arm every guard\nat once."),
        ("PROOF, NOT PROMISES", "See that every\nguard really works."),
        ("ALERTS", "They reach you.\nOnly you."),
        ("LOCATION", "Where it is.\nWhere it's safe."),
        ("EVIDENCE", "Every guard leaves\na record."),
        ("SHIELDRA PRO", "Photos, audio and\nremote commands."),
        ("PRIVACY", "Your data stays\non your phone."),
    ],
    "ar": [
        ("حارس ضد السرقة", "هاتفك،\nمحروس بصمت."),
        ("مفتاح واحد", "سلّح كل الحراس\nدفعة واحدة."),
        ("دليل لا وعود", "تأكّد أن كل حارس\nيعمل فعلاً."),
        ("التنبيهات", "تصلك أنت.\nوحدك."),
        ("الموقع", "أين هو.\nوأين يكون آمناً."),
        ("الأدلة", "كل حارس\nيترك سجلاً."),
        ("Shieldra Pro", "صور وصوت\nوأوامر عن بُعد."),
        ("الخصوصية", "بياناتك تبقى\nعلى هاتفك."),
    ],
}

# (source file, crop bottom in source pixels or None for the full app area)
PLAN = [
    ("06-home-full.png", None),
    ("05-protection.png", None),
    ("06-health.png", None),
    ("04-alerts.png", None),
    ("02-location.png", None),
    ("03-history.png", None),
    ("07-pro.png", 1130),
    ("08-settings-privacy.png", None),
]


def redact_chat_id(shot: Image.Image) -> Image.Image:
    """Replace the owner's Telegram chat ID with a placeholder before publishing."""
    if shot.width != 720:
        return shot
    d = ImageDraw.Draw(shot)
    d.rounded_rectangle((74, 884, 316, 950), radius=10, fill=(14, 25, 34))
    d.text((96, 896), "123456789", font=font(38, bold=False), fill=(226, 236, 242))
    return shot


def compose(bg: Image.Image, shot: Image.Image, cap, rtl: bool, out: Path) -> None:
    canvas = bg.copy().convert("RGBA")
    draw = ImageDraw.Draw(canvas)

    k, headline = cap
    y = 118
    kicker(draw, shape(k) if rtl else k, y, rtl)
    f = font(66 if not rtl else 62, bold=True)
    draw_centered(draw, shape(headline) if rtl else headline, y + 92, f, WHITE)

    phone = phone_mock(shot, 1280)
    px = (W - phone.width) // 2
    py = 470
    canvas.alpha_composite(drop_shadow((phone.width, phone.height), 52), (px, py + 26))
    canvas.alpha_composite(phone, (px, py))

    # Footer wordmark keeps the set recognisable in a search result row.
    foot = font(28, bold=False)
    label = "Shieldra" if not rtl else "Shieldra"
    bbox = draw.textbbox((0, 0), label, font=foot)
    draw.text(((W - (bbox[2] - bbox[0])) / 2, 1812), label, font=foot, fill=MUTED)

    canvas.convert("RGB").save(out, "PNG", optimize=True)


# --------------------------------------------------------------------------- #
# Icon + feature graphic
# --------------------------------------------------------------------------- #
def bezier(points, steps=64):
    """Cubic bezier sampler for the shield outline used by the launcher icon."""
    out = []
    p0, p1, p2, p3 = points
    for i in range(steps + 1):
        t = i / steps
        x = (1 - t) ** 3 * p0[0] + 3 * (1 - t) ** 2 * t * p1[0] + 3 * (1 - t) * t ** 2 * p2[0] + t ** 3 * p3[0]
        y = (1 - t) ** 3 * p0[1] + 3 * (1 - t) ** 2 * t * p1[1] + 3 * (1 - t) * t ** 2 * p2[1] + t ** 3 * p3[1]
        out.append((x, y))
    return out


def shield_points(scale: float, ox: float, oy: float):
    """The launcher icon's shield path, sampled in 108-unit space."""
    top = (54, 23)
    right = bezier([(54, 23), (63, 26), (71, 29), (76, 33)])
    down = bezier([(76, 33), (76, 50), (76, 64), (54, 82)])
    left = bezier([(54, 82), (41, 76), (32, 64), (32, 50)])
    up = bezier([(32, 50), (32, 33), (37, 29), (54, 23)])
    pts = right + down[1:] + left[1:] + up[1:]
    return [(x * scale + ox, y * scale + oy) for x, y in pts]


def render_icon(size: int = 512) -> Image.Image:
    ss = 4  # supersample
    n = size * ss
    scale = n / 108.0
    img = Image.new("RGBA", (n, n), (0, 0, 0, 0))

    # Background: the same deep-space gradient as the launcher layer.
    yy, xx = np.mgrid[0:n, 0:n].astype(np.float32)
    t = yy / n
    base = np.zeros((n, n, 3), np.float32)
    base[..., 0] = 4 + 6 * (1 - t)
    base[..., 1] = 8 + 12 * (1 - t)
    base[..., 2] = 14 + 20 * (1 - t)
    glow = _radial(n, n, n * 0.5, n * 0.52, n * 0.62, 1.0)
    base[..., 1] += glow * 62
    base[..., 2] += glow * 50
    img = Image.fromarray(np.clip(base, 0, 255).astype(np.uint8), "RGB").convert("RGBA")
    img.putalpha(rounded_mask((n, n), int(n * 0.225)))

    d = ImageDraw.Draw(img, "RGBA")
    cx, cy = 54 * scale, 52 * scale
    for r, a in ((30, 60), (25, 40)):
        d.ellipse((cx - r * scale, cy - r * scale, cx + r * scale, cy + r * scale),
                  outline=(0, 212, 170, a), width=int(2 * scale))

    pts = shield_points(scale, 0, 0)
    d.polygon(pts, fill=(10, 17, 25, 255))
    d.line(pts + [pts[0]], fill=(0, 212, 170, 255), width=int(3.4 * scale), joint="curve")

    beat = [(39, 54), (46, 54), (49, 45), (53, 64), (57, 50), (60, 54), (69, 54)]
    d.line([(x * scale, y * scale) for x, y in beat], fill=(0, 212, 170, 255),
           width=int(2.7 * scale), joint="curve")

    return img.resize((size, size), Image.LANCZOS)


def feature_graphic(lang: str) -> Image.Image:
    w, h = 1024, 500
    bg = make_background(0, w, h)
    icon = render_icon(210)
    canvas = bg.convert("RGBA")
    canvas.alpha_composite(icon, (64, (h - icon.height) // 2))
    d = ImageDraw.Draw(canvas)
    if lang == "en":
        d.text((310, 150), "Shieldra", font=font(76), fill=WHITE)
        d.text((312, 258), "Anti-theft guard that alerts only you", font=font(30, False), fill=MUTED)
    else:
        d.text((310, 150), shape("Shieldra"), font=font(72), fill=WHITE)
        d.text((312, 260), shape("حماية من السرقة تنبّهك أنت وحدك"), font=font(30, False), fill=MUTED)
    return canvas.convert("RGB")


def main() -> None:
    for lang in ("en", "ar"):
        (OUT / lang).mkdir(parents=True, exist_ok=True)
        for i, (name, crop_bottom) in enumerate(PLAN, start=1):
            src = Image.open(SHOTS / name).convert("RGB")
            if crop_bottom:
                src = src.crop((0, 0, src.width, crop_bottom))
            src = redact_chat_id(src) if name == "04-alerts.png" else src
            # Drop the status bar (0-60) and the system navigation bar (last 96 px).
            bottom = src.height - 96 if crop_bottom is None else src.height
            app_area = src.crop((0, 60, src.width, bottom))
            bg = make_background(0 if i % 2 else 1)
            out = OUT / lang / f"{i:02d}-{name.replace('.png', '')}.png"
            compose(bg, app_area, CAPTIONS[lang][i - 1], lang == "ar", out)
            print(out.relative_to(ROOT), out.stat().st_size)

    icon = render_icon(512)
    icon.save(OUT / "icon-512.png", "PNG", optimize=True)
    for lang in ("en", "ar"):
        fg = feature_graphic(lang)
        fg.save(OUT / f"feature-graphic-{lang}.png", "PNG", optimize=True)
    print("done", OUT)


if __name__ == "__main__":
    main()
