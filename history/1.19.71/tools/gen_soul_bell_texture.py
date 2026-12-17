"""Hand-author the 16x16 bell texture for the 「？？？」 item.

One unit = one texture pixel, so the result stays crisp pixel art.
"""
import os

from PIL import Image

BASE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT_DIR = os.path.join(BASE, "src", "main", "resources", "assets",
                       "existence_or_nothingness", "textures", "item")
os.makedirs(OUT_DIR, exist_ok=True)

S = 16
T = (0, 0, 0, 0)              # transparent
K = (26, 18, 12, 255)         # outline
D = (96, 58, 22, 255)         # dark bronze
G = (168, 108, 36, 255)       # mid bronze
L = (222, 166, 64, 255)       # light bronze
W = (255, 226, 150, 255)      # highlight
R = (150, 40, 40, 255)        # red string
C = (52, 44, 38, 255)         # clapper

ART = [
    "................",
    ".......KK.......",
    "......K..K......",
    "......KRRK......",
    ".....KKKKKK.....",
    "....KDDDDDDK....",
    "...KDDGGGGDDK...",
    "...KDGWLLGGDK...",
    "...KDGWLLLGDK...",
    "..KDDGLLLLGDDK..",
    "..KDDGGLLGGDDK..",
    "..KDDGGGGGGDDK..",
    ".KDDDGGGGGGDDDK.",
    ".KKKKKKKKKKKKKK.",
    ".......CC.......",
    "................",
]

CHARS = {'.': T, 'K': K, 'D': D, 'G': G, 'L': L, 'W': W, 'R': R, 'C': C}

img = Image.new("RGBA", (S, S), T)
px = img.load()
for y, row in enumerate(ART):
    assert len(row) == S, f"row {y} has {len(row)} chars"
    for x, ch in enumerate(row):
        px[x, y] = CHARS[ch]

out = os.path.join(OUT_DIR, "soul_bell.png")
img.save(out)
print("wrote", out, img.size)

preview = img.resize((S * 12, S * 12), Image.NEAREST)
preview.save(os.path.join(BASE, "tools", "soul_bell_preview.png"))
print("preview written")
