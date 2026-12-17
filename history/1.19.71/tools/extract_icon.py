"""Extract the skull icon from the reference screenshot into a 16x16 item texture.

The reference is a scaled GUI-slot screenshot.  Colour analysis of it:
  * `S` = blue-tinted grey  -> skull shading
  * `K` = near-black        -> eye sockets / teeth / outer skull outline
  * `.` = flat grey (139)   -> empty slot background
The skull occupies x 8..41, y 9..47.  Inside that box every S or K pixel belongs
to the skull, so the alpha mask is trivial once the box is known.
"""
import os

from PIL import Image

SRC = r"C:\Users\30265\.dsh\attachments\v1\objects\75\75320b480b1f8742330fd45edbe31ffec3abe882688fef1b41b05c234b097ded"
BASE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT_DIR = os.path.join(BASE, "src", "main", "resources", "assets",
                       "existence_or_nothingness", "textures", "item")
os.makedirs(OUT_DIR, exist_ok=True)

BOX = (8, 9, 41, 47)          # x0, y0, x1, y1  (inclusive)
TARGET = 16

# palette: true black first so the sockets never collapse into grey
PALETTE = [
    (10, 10, 12),       # eye sockets / teeth
    (55, 58, 62),       # outline
    (105, 109, 113),    # mid skull
    (145, 149, 153),    # light
    (200, 203, 206),    # highlight
]
PAL_LUMA = [0.299 * c[0] + 0.587 * c[1] + 0.114 * c[2] for c in PALETTE]


def classify(r, g, b):
    """Return (rgba, alpha_hint) for one source pixel inside the box."""
    if (b - r) >= 3:                       # S: skull shading
        return (r, g, b, 255)
    if r < 70 and g < 70 and b < 70:       # K: sockets / teeth / outline
        return (min(r, 30), min(g, 30), min(b, 34), 255)
    return (0, 0, 0, 0)                    # . : background


im = Image.open(SRC).convert("RGB")
px = im.load()
x0, y0, x1, y1 = BOX
cw, ch = x1 - x0 + 1, y1 - y0 + 1

crop = Image.new("RGBA", (cw, ch), (0, 0, 0, 0))
cp = crop.load()
for y in range(ch):
    for x in range(cw):
        cp[x, y] = classify(*px[x0 + x, y0 + y])

# --- fit into 16x16, preserving aspect ---
scale = min(TARGET / cw, TARGET / ch)
nw, nh = max(1, round(cw * scale)), max(1, round(ch * scale))

# resize colour and alpha separately: PREMULTIPLY so transparent pixels
# don't bleed their black into the edges
small = crop.resize((nw, nh), Image.LANCZOS)

canvas = Image.new("RGBA", (TARGET, TARGET), (0, 0, 0, 0))
canvas.paste(small, ((TARGET - nw) // 2, (TARGET - nh) // 2))

# --- snap to the palette, keeping black black ---
out = Image.new("RGBA", (TARGET, TARGET), (0, 0, 0, 0))
op, sp = out.load(), canvas.load()
for y in range(TARGET):
    for x in range(TARGET):
        r, g, b, a = sp[x, y]
        if a < 120:
            continue
        lum = 0.299 * r + 0.587 * g + 0.114 * b
        # hard rule: anything genuinely dark stays in the black bucket
        if lum < 42:
            idx = 0
        else:
            idx = min(range(1, len(PALETTE)), key=lambda i: abs(PAL_LUMA[i] - lum))
        c = PALETTE[idx]
        op[x, y] = (c[0], c[1], c[2], 255 if a >= 200 else int(a))

path = os.path.join(OUT_DIR, "wushi_ghost_eye.png")
out.save(path)
print("wrote", path, out.size)

preview = out.resize((TARGET * 12, TARGET * 12), Image.NEAREST)
preview.save(os.path.join(BASE, "tools", "wushi_ghost_eye_preview.png"))
print("preview written")
