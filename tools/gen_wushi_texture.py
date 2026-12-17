"""Hand-author the 16x16 skull texture for the 无视鬼 item.

Drawn on an exact 16x16 grid (one unit = one texture pixel), so the result is
crisp pixel art instead of a downscaled blurry screenshot.
"""
import os

from PIL import Image

BASE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT_DIR = os.path.join(BASE, "src", "main", "resources", "assets",
                       "existence_or_nothingness", "textures", "item")
os.makedirs(OUT_DIR, exist_ok=True)

S = 16
# palette
T = (0, 0, 0, 0)              # transparent
K = (32, 33, 38, 255)         # outline
D = (74, 77, 84, 255)         # dark shade
M = (124, 129, 137, 255)      # mid
L = (168, 173, 181, 255)      # light
W = (214, 219, 226, 255)      # highlight
O = (10, 10, 13, 255)         # eye socket / nasal cavity
G = (96, 100, 108, 255)       # gum line

# 16 rows, 16 columns. '.' == transparent
ART = [
    "................",
    ".....KKKKKK.....",
    "...KKMMMMMMKK...",
    "..KMMWWWWWWMMK..",
    "..KMWWWWWWWWMK..",
    ".KMWWWWWWWWWWMK.",
    ".KMMWOOOWWOOOWMK",
    ".KMMWOOOWWOOOWMK",
    ".KMMMWOOMMOOWMMK",
    ".KMMMMMOOOOMMMMK",
    ".KMMMMMOOOOMMMMK",
    "..KMMGKGKGKGMMK.",
    "..KMGMGMGMGMGMK.",
    "...KKKKKKKKKKK..",
    "....K......K....",
    "................",
]

CHARS = {'.': T, 'K': K, 'D': D, 'M': M, 'L': L, 'W': W, 'O': O, 'G': G}

img = Image.new("RGBA", (S, S), T)
px = img.load()
for y, row in enumerate(ART):
    assert len(row) == S, f"row {y} has {len(row)} chars"
    for x, ch in enumerate(row):
        px[x, y] = CHARS[ch]

out = os.path.join(OUT_DIR, "wushi_ghost.png")
img.save(out)
print("wrote", out, img.size)

preview = img.resize((S * 12, S * 12), Image.NEAREST)
preview.save(os.path.join(BASE, "tools", "wushi_ghost_preview.png"))
print("preview written")
