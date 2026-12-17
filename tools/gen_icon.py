"""Generate the mod icon for "Existence or Nothingness".

Theme: half of the icon is "existence" (light emerging), the other half is
"nothingness" (a void that swallows it). 128x128 PNG.
"""
import math
import os

from PIL import Image, ImageDraw

BASE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSET_DIR = os.path.join(BASE, "src", "main", "resources", "assets", "existence_or_nothingness")
os.makedirs(ASSET_DIR, exist_ok=True)

SIZE = 128
SS = 4  # supersampling
px = SIZE * SS

img = Image.new("RGBA", (px, px), (6, 6, 10, 255))
d = ImageDraw.Draw(img)
c = px / 2.0

# ---- background: radial vignette from deep indigo to near black ----
for r in range(int(c * 1.42), 0, -2):
    t = r / (c * 1.42)
    col = (
        int(24 * (1 - t) + 6),
        int(22 * (1 - t) + 6),
        int(48 * (1 - t) + 10),
        255,
    )
    d.ellipse([c - r, c - r, c + r, c + r], fill=col)

# ---- "existence": a bright arc of light on the left/upper side ----
glow = Image.new("RGBA", (px, px), (0, 0, 0, 0))
gd = ImageDraw.Draw(glow)
for w, a in ((int(0.20 * px), 26), (int(0.12 * px), 60), (int(0.06 * px), 130)):
    gd.arc(
        [c - c * 0.72, c - c * 0.72, c + c * 0.72, c + c * 0.72],
        start=110, end=280, fill=(210, 200, 255, a), width=w,
    )
img = Image.alpha_composite(img, glow)
d = ImageDraw.Draw(img)
d.arc(
    [c - c * 0.72, c - c * 0.72, c + c * 0.72, c + c * 0.72],
    start=110, end=280, fill=(245, 242, 255, 255), width=int(0.028 * px),
)

# ---- "nothingness": a dark sphere eating the right side ----
void_r = c * 0.50
d.ellipse([c - void_r, c - void_r, c + void_r, c + void_r], fill=(3, 3, 6, 255))

# event-horizon ring
ring_r = void_r * 1.10
d.ellipse(
    [c - ring_r, c - ring_r, c + ring_r, c + ring_r],
    outline=(150, 120, 255, 235), width=int(0.022 * px),
)

# a faint accretion wisp crossing the void
wisp = Image.new("RGBA", (px, px), (0, 0, 0, 0))
wd = ImageDraw.Draw(wisp)
wd.ellipse(
    [c - void_r * 1.9, c - void_r * 0.42, c + void_r * 1.9, c + void_r * 0.42],
    outline=(190, 170, 255, 120), width=int(0.018 * px),
)
img = Image.alpha_composite(img, wisp)

# ---- tiny mote of light drifting toward the void ----
d = ImageDraw.Draw(img)
d.ellipse([c - void_r * 1.62, c - 3.2 * SS, c - void_r * 1.62 + 6.4 * SS, c + 3.2 * SS],
          fill=(255, 255, 255, 240))

# ---- rounded mask so the icon looks deliberate ----
mask = Image.new("L", (px, px), 0)
ImageDraw.Draw(mask).rounded_rectangle([0, 0, px - 1, px - 1], radius=int(0.16 * px), fill=255)
img.putalpha(mask)

img = img.resize((SIZE, SIZE), Image.LANCZOS)
out = os.path.join(ASSET_DIR, "icon.png")
img.save(out)
print("wrote", out, img.size)
